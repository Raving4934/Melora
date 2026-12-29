#!/usr/bin/env python3
"""Dependency-free contract tests for the checked-in release workflows."""

from __future__ import annotations

import ast
from contextlib import redirect_stdout
import io
from itertools import product
import json
import os
from fnmatch import fnmatchcase
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from textwrap import dedent
import xml.etree.ElementTree as ET

from test_recover_android_test_transport import FAILURE as DEVICE_TRANSPORT_LOSS, REPORT as DEVICE_INTERRUPTED_REPORT

ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / ".github/workflows"
RELEASE_STEPS = (
    "校验公开全源码 baseline",
    "构建 R8 Release APK",
    "验证签名、包名、版本与非 Debug 属性",
    "创建、校验并发布同仓 Android Release",
)


def job(workflow: str, name: str) -> str:
    jobs = workflow.split("\njobs:\n", 1)[1]
    match = re.search(
        rf"(?ms)^  {re.escape(name)}:\n(.*?)(?=^  [\w-]+:\n|\Z)", jobs,
    )
    if match is None:
        raise AssertionError(f"Workflow job not found: {name}")
    return match.group(1)


def step(workflow: str, name: str) -> str:
    match = re.search(
        rf"(?ms)^      - name: {re.escape(name)}\n(.*?)(?=^      - |^  [\w-]+:\n|\Z)",
        workflow,
    )
    if match is None:
        raise AssertionError(f"Workflow step not found: {name}")
    return match.group(1)


def shell_script(step_body: str) -> str:
    marker = "        run: |\n"
    if marker not in step_body:
        raise AssertionError("Workflow step has no literal run script")
    return dedent(step_body.split(marker, 1)[1])


def tag_patterns(workflow: str) -> list[str]:
    match = re.search(r"(?m)^    tags:([^\n]*)(?:\n((?:      - .*\n)+))?", workflow)
    if match is None:
        return []
    return re.findall(r"['\"]([^'\"]+)['\"]", "\n".join(part or "" for part in match.groups()))


class ReleaseWorkflowTest(unittest.TestCase):
    def setUp(self) -> None:
        self.android = (WORKFLOWS / "android-ci.yml").read_text()
        self.web = (WORKFLOWS / "release.yml").read_text()

    def test_workflow_helpers_stop_at_the_next_step_and_job(self) -> None:
        verify = job(self.android, "verify")
        device = job(self.android, "device-regression")
        self.assertNotIn("device-regression:", verify)
        self.assertNotIn("release-build:", device)
        publish = step(self.android, RELEASE_STEPS[-1])
        self.assertIn("publish_android_release.py", publish)
        self.assertNotIn("android-ci-result:", publish)
        self.assertNotIn("needs.prepare.outputs.artifact-id", publish)

    def test_release_provenance_regression_is_part_of_android_verify(self) -> None:
        self.assertIn("python3 -B scripts/release/test_verify_android_release_run.py",
                      job(self.android, "verify"))
        self.assertIn("python3 -B android/quickjs-android/tests/test_jni_utf_resources.py",
                      job(self.android, "verify"))

    def test_baseline_tags_trigger_only_their_own_channel(self) -> None:
        for tag, android_expected, web_expected in (
            ("android-v0.1.0", True, False), ("v0.1.0", False, True), ("unrelated", False, False),
        ):
            with self.subTest(tag=tag):
                self.assertEqual(any(fnmatchcase(tag, rule) for rule in tag_patterns(self.android)), android_expected)
                self.assertEqual(any(fnmatchcase(tag, rule) for rule in tag_patterns(self.web)), web_expected)
        self.assertIn("  workflow_dispatch:\n", self.android)
        dispatch = self.android.split("  workflow_dispatch:\n", 1)[1].split("\npermissions:", 1)[0]
        self.assertIn("      tag:\n", dispatch)
        self.assertIn("        required: false\n", dispatch)
        self.assertIn("        default: ''\n", dispatch)
        self.assertIn("android-v*", self.android)

    def test_web_release_name_uses_all_channels_and_verified_version(self) -> None:
        publish = job(self.web, "publish")
        release = re.search(
            r"(?ms)^      - uses: softprops/action-gh-release@[^\n]+\n(.*?)(?=^      - |\Z)",
            publish,
        )
        self.assertIsNotNone(release)
        self.assertIn(
            "        with:\n"
            "          name: Melora Web / FPK / Docker v${{ needs.verify.outputs.version }}\n",
            release.group(1),
        )

    def run_prepare(self, *, event: str, ref_type: str, ref_name: str, sha: str,
                    input_tag: str = "", input_run: str = "") -> tuple[subprocess.CompletedProcess[str], dict[str, str]]:
        script = shell_script(step(self.android, "解析检查与发布目标"))
        with tempfile.TemporaryDirectory(prefix="melora-prepare-") as directory:
            output = Path(directory) / "github-output"
            result = subprocess.run(
                ["bash", "-euc", script], capture_output=True, text=True,
                env={
                    **os.environ,
                    "EVENT_NAME": event,
                    "REF_TYPE": ref_type,
                    "REF_NAME": ref_name,
                    "INPUT_TAG": input_tag,
                    "INPUT_PUBLISH_RUN": input_run,
                    "GITHUB_SHA": sha,
                    "GITHUB_OUTPUT": str(output),
                },
            )
            values = {}
            if output.exists():
                values = dict(line.split("=", 1) for line in output.read_text().splitlines())
        return result, values

    def test_prepare_shell_selects_ci_or_release_target_for_each_event(self) -> None:
        sha = "0123456789abcdef0123456789abcdef01234567"
        cases = (
            ("push", "branch", "feature/test", "", {"tag": "", "release": "false", "ref": sha}),
            ("pull_request", "", "42/merge", "", {"tag": "", "release": "false", "ref": sha}),
            ("workflow_dispatch", "branch", "main", "", {"tag": "", "release": "false", "ref": sha}),
            ("workflow_dispatch", "branch", "main", "android-v1.2.3",
             {"tag": "android-v1.2.3", "release": "true", "ref": "refs/tags/android-v1.2.3"}),
            ("push", "tag", "android-v1.2.3", "",
             {"tag": "android-v1.2.3", "release": "true", "ref": sha}),
        )
        for event, ref_type, ref_name, input_tag, expected in cases:
            with self.subTest(event=event, ref_name=ref_name, input_tag=input_tag):
                result, outputs = self.run_prepare(
                    event=event, ref_type=ref_type, ref_name=ref_name, sha=sha, input_tag=input_tag,
                )
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(outputs, {**expected, "reuse_run": ""})
        self.assertIn("if: needs.prepare.outputs.release == 'true'", job(self.android, "release-build"))
        for name in ("构建 Debug APK（仅 CI 验证，不用于发布）", "上传短期 Debug 诊断产物"):
            self.assertIn("if: needs.prepare.outputs.release != 'true'", step(self.android, name))

    def test_prepare_shell_rejects_invalid_and_injected_tags(self) -> None:
        for event, ref_type, ref_name, input_tag in (
            ("push", "tag", "v1.2.3", ""),
            ("workflow_dispatch", "branch", "main", "android-v1.2"),
            ("workflow_dispatch", "branch", "main", "../../android-v1.2.3"),
            ("workflow_dispatch", "branch", "main", "android-v1.2.3$(touch /tmp/melora-tag-injected)"),
            ("workflow_dispatch", "branch", "main", "android-v1.2.3\nrelease=false"),
        ):
            with self.subTest(event=event, ref_name=ref_name, input_tag=input_tag):
                result, _ = self.run_prepare(
                    event=event, ref_type=ref_type, ref_name=ref_name,
                    sha="0123456789abcdef0123456789abcdef01234567", input_tag=input_tag,
                )
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("Expected an existing android-v<semver> tag", result.stdout + result.stderr)

    def test_tag_and_non_tag_runs_have_isolated_concurrency_groups(self) -> None:
        concurrency = self.android.split("\nconcurrency:\n", 1)[1].split("\njobs:\n", 1)[0]
        self.assertIn(
            "group: android-${{ (github.event_name == 'push' && github.ref_type == 'tag' || "
            "github.event_name == 'workflow_dispatch' && inputs.tag != '') && "
            "format('release-{0}', inputs.tag || github.ref_name) || format('ci-{0}', github.ref) }}",
            concurrency,
        )
        self.assertIn(
            "cancel-in-progress: ${{ !(github.event_name == 'push' && github.ref_type == 'tag' || "
            "github.event_name == 'workflow_dispatch' && inputs.tag != '') }}",
            concurrency,
        )
        # A manual run with no selected tag must take ci-<ref>, not join/cancel release-<tag>.
        self.assertIn("inputs.tag != ''", concurrency)
        self.assertIn("format('release-{0}', inputs.tag || github.ref_name)", concurrency)
        self.assertIn("format('ci-{0}', github.ref)", concurrency)

    def test_builds_use_target_sha_and_publisher_uses_pinned_workflow_tools(self) -> None:
        prepare = job(self.android, "prepare")
        self.assertIn("ref: ${{ steps.target.outputs.ref }}", prepare)
        self.assertIn("sha: ${{ steps.commit.outputs.sha }}", prepare)
        self.assertIn('echo "sha=$(git rev-parse HEAD)" >> "$GITHUB_OUTPUT"', prepare)
        for name in ("verify", "device-regression", "release-build"):
            with self.subTest(job=name):
                body = job(self.android, name)
                self.assertEqual(body.count("uses: actions/checkout@"), 2 if name == "device-regression" else 1)
                self.assertIn("ref: ${{ needs.prepare.outputs.sha }}", body)
                self.assertNotIn("ref: ${{ github.sha }}", body)

        publish = job(self.android, "release")
        self.assertIn("ref: ${{ github.workflow_sha }}", publish)
        self.assertIn("EXPECTED_COMMIT: ${{ needs.prepare.outputs.sha }}", publish)
        self.assertNotIn("ref: main", publish)
        self.assertIn("ref: ${{ github.workflow_sha }}", prepare)

    def test_recovery_requires_manual_dispatch_tag_and_positive_source_run(self) -> None:
        result, output = self.run_prepare(event="workflow_dispatch", ref_type="branch", ref_name="main",
                                          sha="a" * 40, input_tag="android-v1.2.3", input_run="123")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(output, {"reuse_run": "123", "release": "true", "tag": "android-v1.2.3",
                                  "ref": "refs/tags/android-v1.2.3"})
        for event, tag, run in (("push", "android-v1.2.3", "123"), ("workflow_dispatch", "", "123"),
                                ("workflow_dispatch", "android-v1.2.3", "0"),
                                ("workflow_dispatch", "android-v1.2.3", "-1"),
                                ("workflow_dispatch", "android-v1.2.3", "123\nrelease=true")):
            with self.subTest(event=event, tag=tag, run=run):
                result, _ = self.run_prepare(event=event, ref_type="branch", ref_name="main", sha="a" * 40,
                                             input_tag=tag, input_run=run)
                self.assertNotEqual(result.returncode, 0)
        source = step(self.android, "核验恢复发布的来源运行")
        self.assertIn("steps.target.outputs.reuse_run != ''", source)
        self.assertIn("verify_android_release_run.py", source)
        self.assertIn('--expected-commit "$EXPECTED_COMMIT"', source)
        self.assertIn("EXPECTED_COMMIT: ${{ steps.commit.outputs.sha }}", source)
        self.assertIn("artifact-id: ${{ steps.source.outputs.artifact_id }}", job(self.android, "prepare"))

    def test_android_release_is_gated_and_uses_only_the_build_artifact(self) -> None:
        build = job(self.android, "release-build")
        release = job(self.android, "release")
        self.assertIn("    needs: [prepare, release-build, android-ci-result]\n", release)
        self.assertIn("needs.prepare.outputs.release == 'true'", release)
        self.assertIn("needs.android-ci-result.result == 'success'", release)
        self.assertIn("needs.release-build.result == 'success'", release)
        self.assertIn("artifact-id: ${{ steps.upload.outputs.artifact-id }}", build)
        self.assertIn("artifact-ids: ${{ needs.prepare.outputs.artifact-id || needs.release-build.outputs.artifact-id }}", release)
        self.assertIn("run-id: ${{ needs.prepare.outputs.reuse_run || github.run_id }}", release)
        self.assertIn("github-token: ${{ github.token }}", release)
        self.assertIn("actions/download-artifact@v8.0.2", release)
        self.assertNotIn("actions/download-artifact", build)

        publisher = step(self.android, RELEASE_STEPS[-1])
        self.assertIn('GITHUB_TOKEN: ${{ github.token }}', publisher)
        self.assertIn('--repository "$GITHUB_REPOSITORY"', publisher)
        self.assertIn('--expected-commit "$EXPECTED_COMMIT"', publisher)
        self.assertEqual(self.android.count('scripts/release/publish_android_release.py'), 1)
        for legacy in ("MELORA_DISTRIBUTION_TOKEN", "Melora-projects", "--require-private-repository",
                       "--mapping", "--signing-summary", "--ensure-public-tag"):
            self.assertNotIn(legacy, self.android)

        jobs = ("prepare", "verify", "device-regression", "release-build", "android-ci-result", "release")
        self.assertEqual(
            set(re.findall(r"(?m)^  ([\w-]+):$", self.android.split("\njobs:\n", 1)[1])),
            set(jobs),
        )
        writable = [name for name in jobs if "    permissions:\n" in job(self.android, name)
                    and "      contents: write\n" in job(self.android, name)]
        self.assertEqual(writable, ["release"])
        self.assertIn("  contents: read\n", self.android.split("\npermissions:\n", 1)[1].split("\nconcurrency:", 1)[0])

        expected_secrets = {
            "MELORA_KEYSTORE_BASE64", "MELORA_KEYSTORE_PASSWORD", "MELORA_KEY_ALIAS", "MELORA_KEY_PASSWORD",
        }
        self.assertEqual(set(re.findall(r"secrets\.([A-Z0-9_]+)", self.android)), expected_secrets)
        for name in jobs:
            if name != "release-build":
                self.assertIsNone(re.search(r"secrets\.(?:" + "|".join(expected_secrets) + r")", job(self.android, name)))
        self.assertNotRegex(release, r"MELORA_(?:KEYSTORE|KEY_ALIAS|KEY_PASSWORD)")

    def test_release_build_preserves_validation_and_does_not_repeat_ci_tests(self) -> None:
        verify = job(self.android, "verify")
        build = job(self.android, "release-build")
        quality = step(self.android, "执行 Android 单元测试与 lint")
        self.assertIn(":app:testDebugUnitTest", quality)
        self.assertIn(":app:lintDebug", quality)
        self.assertEqual(verify.count(":app:testDebugUnitTest"), 1)
        self.assertNotIn(":app:testDebugUnitTest", build)
        self.assertIn(":app:lintRelease", build)

        version = step(self.android, "校验 Android 标签格式")
        self.assertIn(r"^android-v([0-9]+\.[0-9]+\.[0-9]+([-+][0-9A-Za-z.-]+)?)$", version)
        self.assertIn("version_code", version)
        self.assertIn("^[1-9][0-9]*$", version)
        self.assertIn("scripts/release/verify-android-apk.sh", step(self.android, RELEASE_STEPS[2]))

    def run_release_version_check(
        self, tag: str, version_code: str = "42",
    ) -> tuple[subprocess.CompletedProcess[str], str]:
        script = shell_script(step(self.android, "校验 Android 标签格式"))
        with tempfile.TemporaryDirectory(prefix="melora-version-") as directory:
            root = Path(directory)
            (root / "android/app").mkdir(parents=True)
            (root / "android/app/build.gradle.kts").write_text(f"versionCode = {version_code}\n")
            output = root / "github-output"
            result = subprocess.run(
                ["bash", "-euc", script], cwd=root, capture_output=True, text=True,
                env={**os.environ, "RELEASE_TAG": tag, "GITHUB_OUTPUT": str(output)},
            )
            return result, output.read_text() if output.exists() else ""

    def test_release_version_shell_requires_valid_tag_and_unique_positive_version_code(self) -> None:
        valid, outputs = self.run_release_version_check("android-v1.2.3-rc.1")
        self.assertEqual(valid.returncode, 0, valid.stdout + valid.stderr)
        self.assertEqual(outputs, "version=1.2.3-rc.1\nversion_code=42\n")
        for tag in ("v1.2.3", "android-v1.2", "android-v1.2.3/extra", "android-v1.2.3;false"):
            with self.subTest(tag=tag):
                result, _ = self.run_release_version_check(tag)
                self.assertNotEqual(result.returncode, 0)
        for version_code in ("0", "missing"):
            with self.subTest(version_code=version_code):
                result, _ = self.run_release_version_check("android-v1.2.3", version_code)
                self.assertNotEqual(result.returncode, 0)

    def test_full_source_signed_r8_evidence_is_in_order_and_not_skippable(self) -> None:
        positions = [self.android.index(f"      - name: {name}\n") for name in RELEASE_STEPS]
        self.assertEqual(positions, sorted(positions))
        for name in RELEASE_STEPS:
            body = step(self.android, name)
            self.assertNotIn("continue-on-error:", body)
            self.assertNotIn("\n        if:", body)
        baseline = step(self.android, RELEASE_STEPS[0])
        for source in ("android/app/build.gradle.kts", "apps/server/go.mod", "apps/web/package.json"):
            self.assertIn(f"test -s {source}", baseline)
        self.assertIn("scripts/release/verify_public_repository.py", baseline)
        r8 = step(self.android, RELEASE_STEPS[1])
        self.assertIn(":app:assembleRelease", r8)
        self.assertIn("--build-cache --max-workers=2", r8)
        self.assertIn('-Dorg.gradle.jvmargs="$CI_GRADLE_JVM_ARGS"', r8)
        self.assertIn("test -s app/build/outputs/mapping/release/mapping.txt", r8)
        verify_apk = step(self.android, RELEASE_STEPS[2])
        self.assertIn("MELORA_EXPECTED_VERSION_CODE: ${{ steps.version.outputs.version_code }}", verify_apk)
        self.assertIn("scripts/release/verify-android-apk.sh", verify_apk)

    def test_android_jobs_use_bounded_cached_gradle_on_pinned_runner(self) -> None:
        for name in ("verify", "device-regression", "release-build"):
            with self.subTest(job=name):
                body = job(self.android, name)
                self.assertIn("runs-on: ubuntu-24.04", body)
                self.assertIn("cache: gradle", body)
                self.assertIn("cache-dependency-path:", body)
                self.assertIn("CI_GRADLE_JVM_ARGS: -Xmx4G", body)
                self.assertIn("--build-cache", body)
                self.assertIn("cmake;4.4.5", body)
        self.assertIn("cache: npm", job(self.android, "verify"))

    def test_public_asset_naming_and_diagnostic_mapping_are_separate(self) -> None:
        assets = step(self.android, "准备公库 Release 资产")
        self.assertIn('apk_name="melora-android-v${RELEASE_VERSION}-arm64-v8a.apk"', assets)
        self.assertIn('checksum_name="${apk_name}.sha256"', assets)
        self.assertNotIn("mapping.txt", assets)

        published = step(self.android, "上传已验证的发布资产")
        self.assertIn("id: upload", published)
        self.assertIn("android-release-assets-${{ github.run_id }}-${{ github.run_attempt }}", published)
        self.assertIn("${{ steps.artifacts.outputs.dir }}/", published)
        self.assertIn("retention-days: 30", published)
        self.assertNotIn("mapping.txt", published)
        self.assertEqual(len(re.findall(r"(?m)^\s+retention-days: 30$", self.android)), 1)

        identify = step(self.android, "关联正式 APK 校验和与 R8 映射")
        self.assertIn("APK_CHECKSUM: ${{ steps.artifacts.outputs.checksum }}", identify)
        self.assertIn('cp -- "$APK_CHECKSUM" android/app/build/outputs/mapping/release/apk.sha256', identify)
        diagnostic = step(self.android, "归档 Android Release 崩溃诊断映射")
        self.assertIn("android/app/build/outputs/mapping/release/mapping.txt", diagnostic)
        self.assertIn("android/app/build/outputs/mapping/release/apk.sha256", diagnostic)
        self.assertIn("retention-days: 90", diagnostic)
        self.assertIn("github.run_id }}-${{ github.run_attempt", diagnostic)
        self.assertIn("steps.version.outputs.version", diagnostic)
        for name in ("上传短期 Debug 诊断产物", "保留失败的单元测试与 Debug lint 诊断",
                     "保留失败的 Release lint 诊断", "上传设备回归诊断"):
            with self.subTest(diagnostic=name):
                self.assertIn("retention-days: 3", step(self.android, name))
        self.assertNotIn("mapping.txt", step(self.android, RELEASE_STEPS[-1]))

    def test_verify_and_release_build_failure_diagnostics_are_separate_and_retry_safe(self) -> None:
        verify = step(self.android, "保留失败的单元测试与 Debug lint 诊断")
        self.assertIn("if: failure()", verify)
        self.assertIn("actions/upload-artifact@v7.0.2", verify)
        self.assertIn("android-verify-failure-${{ github.run_id }}-${{ github.run_attempt }}", verify)
        for path in (
            "android/app/build/test-results/testDebugUnitTest/",
            "android/app/build/reports/tests/testDebugUnitTest/",
            "android/app/build/reports/lint-results-debug.*",
        ):
            self.assertIn(path, verify)
        self.assertIn("retention-days: 3", verify)

        release_lint = step(self.android, "保留失败的 Release lint 诊断")
        self.assertIn("if: failure()", release_lint)
        self.assertIn("actions/upload-artifact@v7.0.2", release_lint)
        self.assertIn("android-release-lint-failure-${{ github.run_id }}-${{ github.run_attempt }}", release_lint)
        self.assertIn("android/app/build/reports/lint-results-release.*", release_lint)
        self.assertNotIn("testDebugUnitTest", release_lint)
        self.assertNotIn("lint-results-debug", release_lint)
        self.assertIn("retention-days: 3", release_lint)

    def test_single_public_repository_has_no_legacy_storage_janitor(self) -> None:
        legacy_paths = (
            WORKFLOWS / "android-storage-cleanup.yml",
            ROOT / "scripts/release/cleanup_github_storage.py",
            ROOT / "scripts/release/test_cleanup_github_storage.py",
        )
        for path in legacy_paths:
            with self.subTest(path=path.name):
                self.assertFalse(path.exists())
        self.assertNotIn("android-storage-cleanup", self.android)
        self.assertNotIn("cleanup_github_storage", self.android)

    def test_guard_contracts_are_wired_into_each_active_ci_and_release_workflow(self) -> None:
        for filename in ("android-ci.yml", "ci.yml", "release.yml"):
            with self.subTest(workflow=filename):
                self.assertIn("scripts/release/test_release_workflows.py", (WORKFLOWS / filename).read_text())

    def test_general_ci_runs_only_for_web_server_and_shared_build_inputs(self) -> None:
        workflow = (WORKFLOWS / "ci.yml").read_text()
        triggers = workflow.split("\non:\n", 1)[1].split("\npermissions:", 1)[0]
        event_paths = []
        for event in ("push", "pull_request"):
            block = re.search(rf"^  {event}:\n((?:    .*\n)+)", triggers, re.MULTILINE)
            self.assertIsNotNone(block)
            self.assertIn("    paths:\n", block.group(1))
            self.assertNotIn("    paths-ignore:\n", block.group(1))
            paths = re.findall(r"^      - '([^']+)'$", block.group(1), re.MULTILINE)
            self.assertTrue(paths)
            event_paths.append(paths)
            for changed, expected in (
                (["CHANGELOG.md"], False),
                (["README.md", "README.zh-CN.md", "docs/guide.md"], False),
                (["assets/screenshots/preview-player.jpg"], False),
                (["android/app/src/main/AndroidManifest.xml"], False),
                (["android/tools/sdk/package-lock.json"], False),
                ([".github/workflows/android-ci.yml"], False),
                (["CHANGELOG.md", "android/app/build.gradle.kts"], False),
                (["android/app/build.gradle.kts", "apps/web/src/App.tsx"], True),
                (["android/app/build.gradle.kts", "apps/server/go.mod"], True),
                (["CHANGELOG.md", "scripts/release/test_release_workflows.py"], True),
                (["apps/web/tests/player.spec.ts"], True),
                (["apps/server/go.sum"], True),
                (["packaging/fpk/manifest.in"], True),
                (["packaging/tools/stage.py"], True),
                (["deploy/nginx.conf"], True),
                (["deploy/.env.example"], True),
                (["scripts/build-server.sh"], True),
                (["scripts/compress-web.mjs"], True),
                (["scripts/e2e-server.mjs"], True),
                (["scripts/release/verify_public_repository.py"], True),
                (["package.json"], True),
                (["package-lock.json"], True),
                (["Dockerfile"], True),
                ([".dockerignore"], True),
                (["docker-compose.yml"], True),
                ([".env.example"], True),
                ([".gitignore"], True),
                ([".prettierrc.json"], True),
                ([".prettierignore"], True),
                (["LICENSE"], True),
                (["THIRD_PARTY_NOTICES.md"], True),
                ([".github/workflows/ci.yml"], True),
                ([".github/workflows/release.yml"], True),
            ):
                with self.subTest(event=event, changed=changed):
                    self.assertEqual(any(fnmatchcase(path, rule) for path in changed for rule in paths), expected)
        self.assertEqual(event_paths[0], event_paths[1], "push/PR must share the same scope")

    def test_deleted_android_workflow_has_no_remaining_entry_point(self) -> None:
        self.assertFalse((WORKFLOWS / "android-release.yml").exists())
        active_workflows = "\n".join(path.read_text() for path in WORKFLOWS.glob("*.yml"))
        self.assertNotIn(".github/workflows/android-release.yml", active_workflows)
        self.assertNotIn("android-release.yml", active_workflows)

    def test_deleting_historical_tags_never_starts_a_new_release(self) -> None:
        self.assertIn("if: github.event.deleted != true", job(self.android, "prepare"))
        self.assertIn("if: github.event.deleted != true", job(self.web, "verify"))

    def test_device_network_preflight_is_real_and_precedes_tests(self) -> None:
        setup = step(self.android, "准备并验证非计费测试网络")
        script = shell_script(setup)
        self.assertIn("python3 -B scripts/release/prepare_android_network.py", script)
        self.assertIn('tee "$DEVICE_LOG_DIR/network-ready.log"', script)
        self.assertLess(self.android.index("name: 准备并验证非计费测试网络"),
                        self.android.index("name: 安装已构建的 Debug APK"))
        self.assertIn("python3 -B scripts/release/test_prepare_android_network.py", self.android)
        source = (ROOT / "scripts/release/prepare_android_network.py").read_text()
        self.assertIn("connectivity-before-tests.log", source)
        self.assertNotIn("multi_sim_data_call", source)
        self.assertNotIn("captive_portal_mode", source)
        self.assertNotIn("|| true", script)
        self.assertNotIn("assumeTrue", source)
        self.assertIn('os.environ["ANDROID_SERIAL"]', source)
        self.assertIn('prepare_android_network.py --host-dns', self.android)
        self.assertIn('-dns-server "$dns_servers"', self.android)
        self.assertIn('netsim_${stream}.log', self.android)
        self.assertIn('host-dns.log', self.android)

    def test_network_preflight_requires_capabilities_of_the_active_network(self) -> None:
        from prepare_android_network import ready_network as ready
        def network(identifier: int, capabilities: str) -> str:
            return (f"  NetworkAgentInfo{{network{{{identifier}}} ni{{WIFI CONNECTED}} "
                    f"nc{{[ Transports: WIFI Capabilities: {capabilities} ]}}}}")
        valid = "INTERNET&NOT_METERED&VALIDATED&TRUSTED"
        for capabilities in (valid, valid.replace("&", "|")):
            with self.subTest(capabilities=capabilities):
                current = network(100, capabilities)
                self.assertEqual(current.strip(), ready(
                    f"Active default network: 100\n\nCurrent Networks:\n{current}\n"))
        legacy = ("  NetworkAgentInfo{ ni{[type: WIFI[], state: CONNECTED/CONNECTED]} "
                  "network{100} nethandle{123} lp{} "
                  "nc{[ Transports: WIFI Capabilities: INTERNET&NOT_METERED&VALIDATED ]} Score{60} }")
        self.assertEqual(legacy.strip(), ready("Active default network: 100\nCurrent Networks:\n" + legacy))
        for transport in ("CELLULAR", "ETHERNET", "VPN"):
            with self.subTest(transport=transport):
                current = network(101, valid).replace("Transports: WIFI", f"Transports: {transport}")
                # 即使另一Wi-Fi和当前蜂窝都已验证且非计费，当前默认传输也必须是Wi-Fi。
                self.assertIsNone(ready("Active default network: 101\nCurrent Networks:\n" +
                                        network(100, valid) + "\n" + current))
        for capabilities in ("INTERNET&VALIDATED", "NOT_METERED&VALIDATED",
                             "INTERNET&NOT_METERED", "INTERNET&NOT_METERED&NOT_VALIDATED"):
            with self.subTest(capabilities=capabilities):
                self.assertIsNone(ready(
                    f"Active default network: 100\nCurrent Networks:\n{network(100, capabilities)}\n"))
        # 另一个Wi-Fi验证成功，并不代表当前计费默认网络符合前置条件。
        self.assertIsNone(ready("Active default network: 101\nCurrent Networks:\n" +
                                network(100, valid) + "\n\n" + network(101, "INTERNET&VALIDATED")))
        self.assertIsNotNone(ready("Active default network: 101\nCurrent Networks:\n" +
                                   network(100, "INTERNET") + "\n\n" + network(101, valid)))
        self.assertIsNone(ready("Active default network: none\nCurrent Networks:\n" + network(100, valid)))
        self.assertIsNone(ready("Active default network: 100\nNetwork history:\n" + network(100, valid)))
        self.assertIsNone(ready("Active default network: 100\nCurrent Networks:\n\nNetwork history:\n" +
                                network(100, valid)))

    def test_python_helpers_parse_without_import_side_effects(self) -> None:
        for path in (ROOT / "scripts/release").glob("*.py"):
            with self.subTest(path=path.name):
                ast.parse(path.read_text(), filename=str(path))

    def run_unit_test_summary(self, reports: dict[str, str]) -> subprocess.CompletedProcess[str]:
        body = step(self.android, "汇总 Android 单元测试结果")
        script = shell_script(body)
        with tempfile.TemporaryDirectory(prefix="melora-unit-results-") as directory:
            result_dir = Path(directory) / "android/app/build/test-results/testDebugUnitTest"
            result_dir.mkdir(parents=True)
            for name, xml in reports.items():
                (result_dir / name).write_text(xml)
            return subprocess.run(
                ["bash", "-euc", script], cwd=directory, capture_output=True, text=True,
                env=os.environ.copy(),
            )

    def test_shared_verify_unit_test_summary_requires_real_nonzero_results(self) -> None:
        checks = step(self.android, "执行 Android 单元测试与 lint")
        self.assertIn("        id: android_checks\n", checks)
        summary = step(self.android, "汇总 Android 单元测试结果")
        self.assertIn(
            "        if: >-\n"
            "          ${{ !cancelled() && (steps.android_checks.outcome == 'success' ||\n"
            "              (steps.android_checks.outcome == 'failure' && "
            "hashFiles('android/app/build/test-results/testDebugUnitTest/TEST-*.xml') != '')) }}\n",
            summary,
        )
        passed = self.run_unit_test_summary({
            "TEST-one.xml": '<testsuite tests="2" failures="0" errors="0" skipped="1"/>',
            "TEST-two.xml": '<testsuite tests="1" failures="0" errors="0" skipped="0"/>',
        })
        self.assertEqual(passed.returncode, 0, passed.stdout + passed.stderr)
        self.assertIn("suites=2", passed.stdout)
        for reports in (
            {},
            {"TEST-empty.xml": '<testsuite tests="0" failures="0" errors="0" skipped="0"/>'},
            {"TEST-failure.xml": '<testsuite tests="1" failures="1" errors="0" skipped="0"/>'},
            {"TEST-error.xml": '<testsuite tests="1" failures="0" errors="1" skipped="0"/>'},
            {"TEST-malformed.xml": "<testsuite"},
        ):
            with self.subTest(reports=reports):
                failed = self.run_unit_test_summary(reports)
                self.assertNotEqual(failed.returncode, 0)


class DeviceWorkflowTest(unittest.TestCase):
    def setUp(self) -> None:
        self.workflow = (WORKFLOWS / "android-ci.yml").read_text()
        self.job = job(self.workflow, "device-regression")

    def test_upgrade_picks_latest_reachable_release_even_on_a_merge_parent(self) -> None:
        script = shell_script(step(self.workflow, "检出上一个 Android 正式版作为升级基线"))
        with tempfile.TemporaryDirectory() as directory:
            def git(*args: str) -> str:
                return subprocess.check_output(
                    ["git", "-c", "user.name=Fixture", "-c", "user.email=test@example.invalid",
                     "-c", "tag.gpgSign=false", "-c", "commit.gpgSign=false", *args], cwd=directory, text=True,
                ).strip()

            git("init", "-q", "-b", "main")
            tree = git("write-tree")
            base = git("commit-tree", tree, "-m", "base")
            left = git("commit-tree", tree, "-p", base, "-m", "main")
            right = git("commit-tree", tree, "-p", base, "-m", "release")
            head = git("commit-tree", tree, "-p", left, "-p", right, "-m", "merge")
            git("update-ref", "refs/heads/main", head)
            git("tag", "android-v0.3.9", left)
            git("tag", "-a", "android-v0.3.10", "-m", "release", right)
            git("tag", "android-v0.4.0-rc.1", left)
            git("tag", "android-v0.4.0", head)
            git("tag", "android-v9.0.0", git("commit-tree", tree, "-m", "unrelated"))
            subprocess.run(["bash", "-c", script], cwd=directory, check=True, capture_output=True)
            self.assertEqual(git("-C", "upgrade-baseline", "rev-parse", "HEAD"), right)

    def test_api_matrix_requires_explicit_manual_opt_in(self) -> None:
        dispatch = self.workflow.split("  workflow_dispatch:\n", 1)[1].split("\npermissions:", 1)[0]
        self.assertIn("      api_matrix:\n", dispatch)
        self.assertIn("        type: boolean\n", dispatch)
        self.assertIn("        default: false\n", dispatch)
        choices = re.search(
            r"fromJSON\(github.event_name == 'workflow_dispatch' && inputs.api_matrix && '([^']+)' \|\| '([^']+)'\)",
            self.job,
        )
        self.assertIsNotNone(choices)
        self.assertEqual(json.loads(choices.group(1)), [26, 35, 37])
        self.assertEqual(json.loads(choices.group(2)), [35])
        self.assertIn("        shard: [0, 1, 2, 3, 4, 5]\n", self.job)
        self.assertIn("      TEST_SHARD_INDEX: ${{ matrix.shard }}\n", self.job)
        self.assertIn("      TEST_SHARD_COUNT: 6\n", self.job)
        self.assertIn("    needs: prepare\n", self.job)
        self.assertIn("    timeout-minutes: 60\n", self.job)
        self.assertIn("      fail-fast: false\n", self.job)
        self.assertNotIn("continue-on-error:", self.job)

    def test_parallel_jobs_depend_only_on_prepare_and_feed_required_summary(self) -> None:
        jobs = ("verify", "device-regression", "release-build")
        self.assertEqual(
            set(re.findall(r"(?m)^  ([\w-]+):$", self.workflow.split("\njobs:\n", 1)[1])),
            {"prepare", "verify", "device-regression", "release-build", "android-ci-result", "release"},
        )
        for name in jobs:
            with self.subTest(job=name):
                body = job(self.workflow, name)
                self.assertEqual(re.findall(r"(?m)^    needs:.*$", body), ["    needs: prepare"])
        self.assertIn("    if: needs.prepare.outputs.release == 'true' && needs.prepare.outputs.reuse_run == ''\n", job(self.workflow, "release-build"))
        self.assertIn("    if: needs.prepare.outputs.reuse_run == ''", job(self.workflow, "verify"))
        self.assertIn("    if: needs.prepare.outputs.reuse_run == ''", job(self.workflow, "device-regression"))

        summary = job(self.workflow, "android-ci-result")
        self.assertIn("    needs: [prepare, verify, device-regression, release-build]\n", summary)
        self.assertIn("    if: ${{ always() && github.event.deleted != true }}\n", summary)
        self.assertIn("    timeout-minutes: 5\n", summary)
        for variable, need in (
            ("PREPARE_RESULT", "prepare"), ("VERIFY_RESULT", "verify"),
            ("DEVICE_RESULT", "device-regression"), ("BUILD_RESULT", "release-build"),
        ):
            self.assertIn(f"{variable}: ${{{{ needs.{need}.result }}}}", summary)
        self.assertNotIn("continue-on-error:", self.workflow)

    def test_summary_shell_rejects_every_unsuccessful_required_result(self) -> None:
        script = shell_script(step(self.workflow, "汇总 Android CI 结果"))
        statuses = ("success", "failure", "cancelled", "skipped", "")
        variables = ("PREPARE_RESULT", "VERIFY_RESULT", "DEVICE_RESULT", "BUILD_RESULT")
        for release, results in product(("false", "true", ""), product(statuses, repeat=4)):
            with self.subTest(release=release, results=results):
                expected_build = "success" if release == "true" else "skipped"
                expected_success = (release in ("true", "false") and
                                    results[:3] == ("success",) * 3 and results[3] == expected_build)
                result = subprocess.run(
                    ["bash", "-euc", script], capture_output=True, text=True,
                    env={**os.environ, **dict(zip(variables, results)), "RELEASE": release, "REUSE_RUN": "", "SOURCE_ARTIFACT": ""},
                )
                self.assertEqual(result.returncode == 0, expected_success, result.stdout + result.stderr)
                self.assertIn("prepare=", result.stdout)
                self.assertIn("release-build=", result.stdout)

    def test_recovery_summary_only_accepts_verified_source_and_skipped_build_jobs(self) -> None:
        script = shell_script(step(self.workflow, "汇总 Android CI 结果"))
        statuses = ("success", "failure", "cancelled", "skipped", "")
        variables = ("PREPARE_RESULT", "VERIFY_RESULT", "DEVICE_RESULT", "BUILD_RESULT")
        for artifact, results in product(("123", "", "bad"), product(statuses, repeat=4)):
            expected = artifact == "123" and results == ("success", "skipped", "skipped", "skipped")
            result = subprocess.run(["bash", "-euc", script], capture_output=True, text=True,
                env={**os.environ, **dict(zip(variables, results)), "RELEASE": "true", "REUSE_RUN": "456",
                     "SOURCE_ARTIFACT": artifact})
            self.assertEqual(result.returncode == 0, expected, result.stdout + result.stderr)

    def test_device_paths_are_initialized_at_runtime_not_in_job_context(self) -> None:
        job_config = self.job.split("    steps:\n", 1)[0]
        self.assertNotIn("runner.", job_config)
        initialize = step(self.workflow, "初始化设备诊断目录")
        script = dedent(initialize.split("        run: |\n", 1)[1])
        with tempfile.TemporaryDirectory(prefix="melora workflow ") as directory:
            shard_paths = []
            for shard_index in range(6):
                env_file = Path(directory) / f"github-env-{shard_index}"
                subprocess.run(["bash", "-euc", script], check=True, env={
                    "RUNNER_TEMP": directory, "GITHUB_ENV": str(env_file),
                    "GITHUB_RUN_ID": "123", "GITHUB_RUN_ATTEMPT": "2", "API_LEVEL": "35",
                    "TEST_SHARD_INDEX": str(shard_index),
                })
                values = env_file.read_text().splitlines()
                self.assertEqual(values, [
                    f"ANDROID_AVD_HOME={directory}/melora-avd-123-2-35-{shard_index}",
                    f"DEVICE_LOG_DIR={directory}/melora-device-35-{shard_index}",
                ])
                shard_paths.append(tuple(values))
            self.assertEqual(len(set(shard_paths)), 6)
        self.assertLess(self.job.index("- name: 初始化设备诊断目录"), self.job.index("- uses:"))

    def test_native_avd_uses_official_images_and_fresh_writable_storage(self) -> None:
        prepare = step(self.workflow, "准备设备 SDK 与全新 AVD")
        self.assertIn("runs-on: ubuntu-24.04", self.job)
        self.assertIn("ANDROID_AVD_HOME=$RUNNER_TEMP/melora-avd-", self.job)
        self.assertIn("ANDROID_SERIAL: emulator-5554", self.job)
        self.assertIn('image="system-images;android-${image_api};google_apis;x86_64"', prepare)
        self.assertIn('if [[ "$API_LEVEL" == 37 ]]; then image_api=37.0; fi', prepare)
        self.assertIn("sdkmanager --list --channel=0", prepare)
        self.assertIn('python3 - "$DEVICE_LOG_DIR/sdk-packages.log" "$image"', prepare)
        self.assertIn('test ! -e "$ANDROID_AVD_HOME"', prepare)
        self.assertIn('mkdir "$ANDROID_AVD_HOME"', prepare)
        self.assertIn('avdmanager create avd --name melora-ci --package "$image"', prepare)
        self.assertIn('--path "$ANDROID_AVD_HOME/melora-ci.avd"', prepare)
        for unsafe in ("-read-only", "-initdata", " -data ", "userdata", "emulator-runner", "avd-cache"):
            self.assertNotIn(unsafe, self.job)
        self.assertEqual(set(re.findall(r"uses: ([^@\s]+)@", self.job)), {
            "actions/checkout", "actions/setup-java", "android-actions/setup-android", "actions/upload-artifact",
        })

    def run_sdk_package_preflight(
        self, listing: str, api: str = "35", list_exit: int = 0,
    ) -> subprocess.CompletedProcess:
        prepare = step(self.workflow, "准备设备 SDK 与全新 AVD")
        script = dedent(prepare.split("        run: |\n", 1)[1])
        # Execute the real preflight, replacing only the external SDK listing command.
        script = script.split("(set +o pipefail; yes | sdkmanager --licenses", 1)[0]
        with tempfile.TemporaryDirectory(prefix="melora sdk listing ") as directory:
            return subprocess.run(
                ["bash", "-euc", 'sdkmanager() { printf "%s\\n" "$SDK_PACKAGE_LIST"; return "$SDK_LIST_EXIT"; }\n' + script],
                env={**os.environ, "API_LEVEL": api, "DEVICE_LOG_DIR": directory,
                     "SDK_PACKAGE_LIST": listing, "SDK_LIST_EXIT": str(list_exit)}, capture_output=True, text=True, timeout=10,
            )

    def test_sdk_preflight_accepts_android_cli_slash_package_ids(self) -> None:
        result = self.run_sdk_package_preflight(
            "WARNING: The SDK Manager CLI tool (sdkmanager) is deprecated.\n"
            "Available packages:\n"
            "  system-images/android-35/google_apis/x86_64  9.0.0  Google APIs Intel x86_64 Atom System Image\n"
        )
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_sdk_preflight_accepts_both_formats_for_every_matrix_api(self) -> None:
        for api, image_api in (("26", "26"), ("35", "35"), ("37", "37.0")):
            for separator in (";", "/"):
                with self.subTest(api=api, separator=separator):
                    package = separator.join(("system-images", f"android-{image_api}", "google_apis", "x86_64"))
                    result = self.run_sdk_package_preflight(
                        f"Available packages:\n  {package} | 9 | Google APIs Intel x86_64 Atom System Image\n", api,
                    )
                    self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                    self.assertIn(package, result.stdout)

    def test_sdk_preflight_rejects_missing_and_inexact_packages(self) -> None:
        for listing in (
            "", "Available packages:\n",
            "system-images/android-35/google_apis/x86_64_extra 9 description\n",
            "system-images/android-35/google_apis/arm64-v8a 9 description\n",
            "system-images/android-35/google_apis_playstore/x86_64 9 description\n",
            "system-images/android-36/google_apis/x86_64 9 description\n",
            "other-package 9 description system-images;android-35;google_apis;x86_64\n",
        ):
            with self.subTest(listing=listing):
                result = self.run_sdk_package_preflight(listing)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("Required Android SDK package not found", result.stderr)

    def test_sdk_preflight_preserves_sdkmanager_failure(self) -> None:
        result = self.run_sdk_package_preflight(
            "system-images/android-35/google_apis/x86_64 9 description\n", list_exit=7,
        )
        self.assertEqual(result.returncode, 7)
        self.assertNotIn("Required Android SDK package not found", result.stderr)

    def run_sdk_install(
        self, attempts: list[tuple[int, str]], api: str = "35", *, license_exit: int = 0,
    ) -> tuple[subprocess.CompletedProcess[str], list[list[str]], list[str], dict[str, str]]:
        script = shell_script(step(self.workflow, "准备设备 SDK 与全新 AVD"))
        # 执行实际预检、许可和安装逻辑，在 KVM / AVD 操作之前停止。
        boundary = "\ntest -e /dev/kvm\n"
        self.assertIn(boundary, script)
        script = script.split(boundary, 1)[0]
        with tempfile.TemporaryDirectory(prefix="melora sdk install ") as directory:
            root = Path(directory)
            sdkmanager = root / "sdkmanager"
            sdkmanager.write_text(dedent("""\
                #!/usr/bin/env python3
                import json
                import os
                from pathlib import Path
                import sys

                if sys.argv[1:] == ["--list", "--channel=0"]:
                    for api in ("26", "35", "37.0"):
                        print(f"system-images;android-{api};google_apis;x86_64 | 9 | official image")
                elif sys.argv[1:] == ["--licenses"]:
                    print("Checking SDK licenses")
                    sys.exit(int(os.environ["SDK_LICENSE_EXIT"]))
                else:
                    calls = Path(os.environ["DEVICE_LOG_DIR"]) / "sdkmanager-calls.jsonl"
                    with calls.open("a") as output:
                        output.write(json.dumps(sys.argv[1:]) + "\\n")
                    attempt = len(calls.read_text().splitlines())
                    status, message = json.loads(os.environ["SDK_INSTALL_RESULTS"])[attempt - 1]
                    print(f"SDK install attempt {attempt}", flush=True)
                    print(message, file=sys.stderr)
                    sys.exit(status)
                """))
            sdkmanager.chmod(0o755)
            sleep = root / "sleep"
            sleep.write_text('#!/bin/bash\nprintf \'%s\\n\' "$@" >> "$DEVICE_LOG_DIR/sleep-calls.log"\n')
            sleep.chmod(0o755)
            result = subprocess.run(
                ["bash", "-euc", script], cwd=root, capture_output=True, text=True, timeout=10,
                env={**os.environ, "PATH": directory + os.pathsep + os.environ["PATH"],
                     "DEVICE_LOG_DIR": directory, "API_LEVEL": api,
                     "SDK_INSTALL_RESULTS": json.dumps(attempts), "SDK_LICENSE_EXIT": str(license_exit)},
            )
            calls = root / "sdkmanager-calls.jsonl"
            sleeps = root / "sleep-calls.log"
            return (
                result,
                [json.loads(line) for line in calls.read_text().splitlines()] if calls.exists() else [],
                sleeps.read_text().splitlines() if sleeps.exists() else [],
                {path.name: path.read_text() for path in root.glob("sdk-*.log")},
            )

    def test_sdk_install_succeeds_first_time_without_retry(self) -> None:
        result, calls, sleeps, logs = self.run_sdk_install([(0, "SDK installed")])
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(len(calls), 1)
        self.assertEqual(sleeps, [])
        self.assertEqual(set(logs), {"sdk-packages.log", "sdk-licenses.log", "sdk-install-attempt-1.log"})
        self.assertEqual(logs["sdk-install-attempt-1.log"], "SDK install attempt 1\nSDK installed\n")

    def test_sdk_install_retries_identified_network_errors_then_succeeds(self) -> None:
        for message in (
            "Failed to download package archive for system-images/android-35/google_apis/x86_64: "
            "Failed to read HTTP response: Peer disconnected",
            "java.net.SocketException: Connection reset",
            "Connection timed out",
            "java.net.SocketTimeoutException: Read timed out",
            "Temporary failure in name resolution",
            "HTTP Error 429: Too Many Requests",
            "Server returned HTTP response code: 503",
        ):
            with self.subTest(message=message):
                result, calls, sleeps, logs = self.run_sdk_install([(7, message), (0, "SDK installed")])
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(len(calls), 2)
                self.assertEqual(sleeps, ["5"])
                self.assertEqual(logs["sdk-install-attempt-1.log"], f"SDK install attempt 1\n{message}\n")
                self.assertEqual(logs["sdk-install-attempt-2.log"], "SDK install attempt 2\nSDK installed\n")
                self.assertNotIn("sdk-install-attempt-3.log", logs)

    def test_sdk_install_exhausts_three_attempts_and_preserves_last_failure(self) -> None:
        attempts = [(7, "Peer disconnected"), (23, "Connection reset"), (42, "Read timed out")]
        result, calls, sleeps, logs = self.run_sdk_install(attempts)
        self.assertEqual(result.returncode, 42, result.stdout + result.stderr)
        self.assertEqual(len(calls), 3)
        self.assertEqual(sleeps, ["5", "10"])
        self.assertEqual(len(logs), 5)
        for index, (_, message) in enumerate(attempts, 1):
            self.assertEqual(logs[f"sdk-install-attempt-{index}.log"],
                             f"SDK install attempt {index}\n{message}\n")

    def test_sdk_install_retries_archive_transfer_failures_without_transport_word_whitelist(self) -> None:
        # Replay the actual CLI failure: newer SDK clients may expose only "closed".
        prefix = ("https://dl.google.com/android/repository/sys-img/google_apis/x86_64-35_r09.zip..."
                  "Failed to download package archive for system-images/android-35/google_apis/x86_64: ")
        for reason in ("closed", "unexpected EOF", "stream terminated before completing the response"):
            with self.subTest(reason=reason):
                result, calls, sleeps, logs = self.run_sdk_install([(1, prefix + reason), (0, "SDK installed")])
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(len(calls), 2)
                self.assertEqual(sleeps, ["5"])
                self.assertIn(prefix + reason, logs["sdk-install-attempt-1.log"])

    def test_sdk_install_archive_transfer_retries_remain_bounded(self) -> None:
        message = "Failed to download package archive for system-images/android-35/google_apis/x86_64: closed"
        result, calls, sleeps, logs = self.run_sdk_install([(7, message), (23, message), (42, message)])
        self.assertEqual(result.returncode, 42, result.stdout + result.stderr)
        self.assertEqual(len(calls), 3)
        self.assertEqual(sleeps, ["5", "10"])
        self.assertIn(message, logs["sdk-install-attempt-3.log"])

    def test_sdk_install_does_not_retry_permanent_archive_failures(self) -> None:
        prefix = "Failed to download package archive for system-images/android-35/google_apis/x86_64: "
        for reason in (
            "HTTP Error 403: Forbidden", "HTTP 404: Not Found", "Server returned HTTP response code: 401",
            "certificate verify failed", "unable to find valid certification path",
            "certificate has expired", "No space left on device", "Permission denied",
            "SDK licenses have not been accepted", "Failed to find package 'missing'",
        ):
            with self.subTest(reason=reason):
                result, calls, sleeps, _ = self.run_sdk_install([(19, prefix + reason), (0, "SDK installed")])
                self.assertEqual(result.returncode, 19, result.stdout + result.stderr)
                self.assertEqual(len(calls), 1)
                self.assertEqual(sleeps, [])

    def test_sdk_install_does_not_retry_permanent_or_unclassified_errors(self) -> None:
        for message in (
            "License for package Android SDK Platform 37.2 not accepted.",
            "Some SDK licenses have not been accepted.",
            "No space left on device", "Not enough free disk space", "Insufficient disk space",
            "Permission denied", "Failed to find package 'unknown'", "Unknown package: missing",
            "Package missing not found", "Malformed repository XML", "Download failed",
            "Server returned HTTP response code: 403", "HTTP 5030",
            "SDK installation session closed", "Cannot load repository configuration: closed",
        ):
            with self.subTest(message=message):
                result, calls, sleeps, logs = self.run_sdk_install([(19, message), (0, "SDK installed")])
                self.assertEqual(result.returncode, 19, result.stdout + result.stderr)
                self.assertEqual(len(calls), 1)
                self.assertEqual(sleeps, [])
                self.assertNotIn("sdk-install-attempt-2.log", logs)

    def test_sdk_install_permanent_errors_override_network_messages(self) -> None:
        for message in ("SDK licenses have not been accepted", "No space left on device",
                        "Failed to find package 'missing'", "Permission denied"):
            with self.subTest(message=message):
                result, calls, sleeps, _ = self.run_sdk_install([(21, message + "\nPeer disconnected")])
                self.assertEqual(result.returncode, 21, result.stdout + result.stderr)
                self.assertEqual(len(calls), 1)
                self.assertEqual(sleeps, [])

    def test_sdk_install_license_failure_stops_before_install(self) -> None:
        result, calls, sleeps, logs = self.run_sdk_install([(0, "SDK installed")], license_exit=14)
        self.assertEqual(result.returncode, 14, result.stdout + result.stderr)
        self.assertEqual(calls, [])
        self.assertEqual(sleeps, [])
        self.assertEqual(set(logs), {"sdk-packages.log", "sdk-licenses.log"})

    def test_sdk_install_keeps_official_arguments_identical_across_attempts(self) -> None:
        for api, image_api in (("26", "26"), ("35", "35"), ("37", "37.0")):
            with self.subTest(api=api):
                result, calls, sleeps, _ = self.run_sdk_install(
                    [(1, "Peer disconnected"), (2, "Connection reset"), (0, "SDK installed")], api,
                )
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                expected = ["--channel=0", "platforms;android-37.2", "ndk;30.0.16248370",
                            "cmake;4.4.5", "emulator", f"system-images;android-{image_api};google_apis;x86_64"]
                self.assertEqual(calls, [expected] * 3)
                self.assertEqual(sleeps, ["5", "10"])

    def test_device_gate_is_ordered_bounded_and_has_no_test_selection(self) -> None:
        names = (
            "准备设备 SDK 与全新 AVD", "构建设备测试 APK", "启动并校验独立模拟器",
            "在上一正式版上准备暂停队列", "安装已构建的 Debug APK", "验证覆盖升级后的暂停队列",
            "验证真实 Android 应用冷启动", "为隔离测试预置 overlay 权限",
            "执行完整 Android 设备回归", "校验 Android 设备 JUnit 结果",
            "收集设备诊断并清理模拟器", "上传设备回归诊断",
        )
        positions = [self.job.index(f"      - name: {name}\n") for name in names]
        self.assertEqual(positions, sorted(positions))
        for name in ("构建设备测试 APK", "安装已构建的 Debug APK", "为隔离测试预置 overlay 权限", "执行完整 Android 设备回归"):
            self.assertNotRegex(step(self.workflow, name), r"(?m)^        if:")
        for name, task in (
            ("构建设备测试 APK", ":app:assembleDebugAndroidTest"),
            ("执行完整 Android 设备回归", ":app:connectedDebugAndroidTest"),
        ):
            body = step(self.workflow, name)
            for required in (task, "-Pmelora.debugAbi=x86_64", "--max-workers=1", "--build-cache", "set -euo pipefail", "| tee"):
                self.assertIn(required, body)
            self.assertNotIn("|| true", body)
        install = step(self.workflow, "安装已构建的 Debug APK")
        overlay = step(self.workflow, "为隔离测试预置 overlay 权限")
        self.assertIn('timeout 120 adb -s "$ANDROID_SERIAL" install -r app/build/outputs/apk/debug/app-debug.apk', install)
        self.assertNotIn("./gradlew", install)
        self.assertNotIn("|| true", install)
        self.assertIn("appops set --uid com.leyu.melora.debug SYSTEM_ALERT_WINDOW allow", overlay)
        self.assertIn("appops get com.leyu.melora.debug SYSTEM_ALERT_WINDOW", overlay)
        baseline = step(self.workflow, "检出上一个 Android 正式版作为升级基线")
        self.assertIn("fetch-depth: ${{ matrix.shard == 0 && '0' || '1' }}", self.job)
        self.assertIn("--merged HEAD", baseline)
        self.assertNotIn("--first-parent", baseline)
        self.assertIn('git worktree add --detach upgrade-baseline "refs/tags/$baseline"', baseline)
        smoke_script = step(self.workflow, "检出本次工作流的冷启动验证脚本")
        self.assertIn("ref: ${{ github.workflow_sha }}", smoke_script)
        self.assertIn("sparse-checkout: scripts/release/verify_android_cold_start.py", smoke_script)
        baseline_build = step(self.workflow, "构建同签名基线 Debug APK")
        self.assertIn("working-directory: upgrade-baseline/android", baseline_build)
        self.assertIn("-Pmelora.debugAbi=x86_64", baseline_build)
        self.assertIn(":app:assembleDebug", baseline_build)
        self.assertIn('--init-script "$GITHUB_WORKSPACE/scripts/release/android-ci-mirror.init.gradle"', baseline_build)
        self.assertIn("-Pmelora.upgradeBaseline=true", baseline_build)
        self.assertNotIn("-x ", baseline_build)
        seed = step(self.workflow, "在上一正式版上准备暂停队列")
        self.assertIn('install upgrade-baseline/android/app/build/outputs/apk/debug/app-debug.apk', seed)
        self.assertIn("upgrade-tools/scripts/release/verify_android_cold_start.py --seed-upgrade", seed)
        upgrade = step(self.workflow, "验证覆盖升级后的暂停队列")
        smoke = step(self.workflow, "验证真实 Android 应用冷启动")
        for upgrade_step in (baseline, smoke_script, baseline_build, seed, upgrade, smoke):
            self.assertIn("if: matrix.shard == 0", upgrade_step)
        for fixture_step in (seed, upgrade):
            self.assertIn('DEVICE_LOG_DIR="$DEVICE_LOG_DIR/upgrade"', fixture_step)
        self.assertIn("timeout-minutes: 4", upgrade)
        self.assertNotIn("ANDROID_DEVICE_LOGCAT", upgrade)
        self.assertIn("upgrade-tools/scripts/release/verify_android_cold_start.py --verify-upgrade", upgrade)
        self.assertLess(upgrade.index("--verify-upgrade"), upgrade.index("shell pm clear"))
        self.assertIn("shell pm clear com.leyu.melora.debug", upgrade)
        self.assertIn("upgrade-cleanup.log", upgrade)
        self.assertIn("timeout-minutes: 4", smoke)
        self.assertIn("upgrade-tools/scripts/release/verify_android_cold_start.py 2>&1", smoke)
        self.assertNotIn('DEVICE_LOG_DIR="$DEVICE_LOG_DIR/upgrade"', smoke)
        self.assertLess(smoke.index("verify_android_cold_start.py"), smoke.index("shell pm clear"))
        self.assertIn("shell pm clear com.leyu.melora.debug", smoke)
        self.assertIn("cold-start-cleanup.log", smoke)
        for selector in ("--tests", "am instrument", "pm grant"):
            self.assertNotIn(selector, self.job)
        self.assertEqual(
            set(re.findall(r"testInstrumentationRunnerArguments\.([A-Za-z]+)", self.job)),
            {"numShards", "shardIndex"},
        )
        self.assertEqual(self.job.count(":app:connectedDebugAndroidTest"), 1)
        connected = step(self.workflow, "执行完整 Android 设备回归")
        self.assertIn("rm -rf app/build/outputs/androidTest-results/connected", connected)
        self.assertIn("        timeout-minutes: 30", connected)
        self.assertIn('-Pandroid.testInstrumentationRunnerArguments.numShards="$TEST_SHARD_COUNT"', connected)
        self.assertIn('-Pandroid.testInstrumentationRunnerArguments.shardIndex="$TEST_SHARD_INDEX"', connected)

    def test_ci_mirror_scopes_baseline_and_runner_dependencies_separately(self) -> None:
        mirror = (ROOT / "scripts/release/android-ci-mirror.init.gradle").read_text()
        self.assertIn("https://maven-central.storage-download.googleapis.com/maven2/", mirror)
        self.assertIn("repositories.addFirst(mirror)", mirror)
        self.assertIn("projectProperties['melora.upgradeBaseline'] == 'true'", mirror)
        baseline, runner = mirror.split("} else {")
        self.assertIn("includeGroup('io.coil-kt.coil3')", baseline)
        compose = re.search(r"includeGroupByRegex\('([^']+)'\)", baseline).group(1)
        for group in ("animation", "foundation", "runtime", "ui"):
            self.assertIsNotNone(re.fullmatch(compose, f"org.jetbrains.compose.{group}"))
        self.assertIsNone(re.fullmatch(compose, "androidx.compose.ui"))
        self.assertNotIn("io.coil-kt.coil3", runner)
        self.assertIn("onlyForConfigurations('unified-test-platform-gradle-work-action')", runner)
        self.assertIn("includeGroup('org.junit.platform')", runner)
        for module in ("org.junit:junit-bom", "org.opentest4j:opentest4j", "org.apiguardian:apiguardian-api"):
            group, artifact = module.split(":")
            self.assertIn(f"includeModule('{group}', '{artifact}')", runner)

    def test_device_test_retry_is_limited_to_early_maven_rate_limits_and_adb_transport_loss(self) -> None:
        script = shell_script(step(self.workflow, "执行完整 Android 设备回归"))
        rate_limit = dedent("""\
            > Task :app:connectedDebugAndroidTest FAILED
            Execution failed for task ':app:connectedDebugAndroidTest' (registered by plugin 'com.android.internal.application').
            > Could not resolve all files for configuration ':app:unified-test-platform-gradle-work-action'.
               > Could not resolve org.junit.platform:junit-platform-engine:1.13.3.
                  > Could not GET 'https://repo.maven.apache.org/maven2/org/junit/platform/junit-platform-engine/1.13.3/junit-platform-engine-1.13.3.pom'.
                     > Received status code 429 from server: Too Many Requests
            """)
        success = (0, "Running tests on devices: melora-ci(AVD) - 15\nBUILD SUCCESSFUL\n", True)
        limited = (7, rate_limit, False)
        opentest = rate_limit.replace("org.junit.platform:junit-platform-engine:1.13.3", "org.opentest4j:opentest4j:1.3.0").replace(
            "org/junit/platform/junit-platform-engine/1.13.3/junit-platform-engine-1.13.3.pom",
            "org/opentest4j/opentest4j/1.3.0/opentest4j-1.3.0.pom")
        interrupted = (11, DEVICE_TRANSPORT_LOSS, DEVICE_INTERRUPTED_REPORT)
        for name, attempts, expected_exit, expected_waits in (
            ("success", [success], 0, []),
            ("recovery", [limited, success], 0, ["10"]),
            ("transitive dependency", [(7, opentest, False), success], 0, ["10"]),
            ("exhausted", [limited, limited, (23, rate_limit, False)], 23, ["10", "20"]),
            ("already started", [(11, "Running tests on devices: melora-ci(AVD) - 15\n" + rate_limit, False)], 11, []),
            ("reports exist", [(12, rate_limit, True)], 12, []),
            ("test assertion", [(13, "> There were failing tests. See the report at:\n" + rate_limit, False)], 13, []),
            ("test assertion after mirror switch", [limited, (13, "> There were failing tests.\n", True)], 13, ["10"]),
            ("different repository", [(14, rate_limit.replace("repo.maven.apache.org", "dl.google.com"), False)], 14, []),
            ("different configuration", [(15, rate_limit.replace("unified-test-platform-gradle-work-action", "debugRuntimeClasspath"), False)], 15, []),
            ("different task", [(16, rate_limit.replace(":app:connectedDebugAndroidTest", ":app:assembleDebug"), False)], 16, []),
            ("non-retryable HTTP error", [(17, rate_limit.replace("429", "404"), False)], 17, []),
            ("mixed HTTP errors", [(18, rate_limit + rate_limit.replace("429", "401"), False)], 18, []),
            ("ADB recovered", [interrupted, success], 0, []),
            ("ADB retry once", [interrupted, interrupted], 11, []),
            ("ADB with prior assertion", [(19, DEVICE_TRANSPORT_LOSS,
                 DEVICE_INTERRUPTED_REPORT.replace("Test failed with status -1", "AssertionError"))], 19, []),
            ("Maven retries and ADB recovery", [limited, limited, interrupted, success], 0, ["10", "20"]),
        ):
            with self.subTest(name=name), tempfile.TemporaryDirectory(prefix="melora connected tests ") as directory:
                root = Path(directory) / "android"
                root.mkdir()
                (root.parent / "scripts").symlink_to(ROOT / "scripts", target_is_directory=True)
                gradle = root / "gradlew"
                gradle.write_text(dedent("""\
                    #!/usr/bin/env python3
                    import json
                    import os
                    from pathlib import Path
                    import sys

                    calls = Path("gradle-calls.jsonl")
                    attempt = len(calls.read_text().splitlines()) if calls.exists() else 0
                    with calls.open("a") as output:
                        output.write(json.dumps(sys.argv[1:]) + "\\n")
                    status, message, report = json.loads(os.environ["GRADLE_RESULTS"])[attempt]
                    assert not Path("app/build/outputs/androidTest-results/connected").exists()
                    if report:
                        reports = Path("app/build/outputs/androidTest-results/connected/debug")
                        reports.mkdir(parents=True)
                        (reports / "TEST-device.xml").write_text(report if isinstance(report, str) else "<testsuite/>")
                    print(message, end="")
                    sys.exit(status)
                    """))
                gradle.chmod(0o755)
                sleep = root / "sleep"
                sleep.write_text('#!/bin/bash\nprintf \'%s\\n\' "$@" >> sleep-calls.log\n')
                sleep.chmod(0o755)
                adb = root / "adb"
                adb.write_text(dedent("""\
                    #!/usr/bin/env python3
                    from pathlib import Path
                    import sys

                    args = sys.argv[1:]
                    with Path("adb-calls.log").open("a") as calls:
                        calls.write(" ".join(args) + "\\n")
                    if args == ["devices", "-l"]:
                        attempts = Path("gradle-calls.jsonl")
                        transport = 1 + (len(attempts.read_text().splitlines()) if attempts.exists() else 0)
                        print(f"emulator-5554\\tdevice transport_id:{transport}")
                    elif args[-2:] == ["getprop", "ro.boot.qemu.avd_name"]:
                        print("melora-ci")
                    elif args[-3:] == ["pm", "clear", "com.leyu.melora.debug"]:
                        print("Success")
                    elif args[-3:] == ["get", "com.leyu.melora.debug", "SYSTEM_ALERT_WINDOW"]:
                        print("SYSTEM_ALERT_WINDOW: allow")
                    """))
                adb.chmod(0o755)
                result = subprocess.run(
                    ["bash", "-euc", script], cwd=root, capture_output=True, text=True, timeout=10,
                    env={**os.environ, "PATH": str(root) + os.pathsep + os.environ["PATH"],
                         "DEVICE_LOG_DIR": directory, "CI_GRADLE_JVM_ARGS": "-Xmx4G",
                         "TEST_SHARD_COUNT": "6", "TEST_SHARD_INDEX": "5",
                         "ANDROID_SERIAL": "emulator-5554", "GRADLE_RESULTS": json.dumps(attempts)},
                )
                self.assertEqual(result.returncode, expected_exit, result.stdout + result.stderr)
                calls = [json.loads(line) for line in (root / "gradle-calls.jsonl").read_text().splitlines()]
                self.assertEqual(len(calls), len(attempts))
                self.assertIn("-Pandroid.testInstrumentationRunnerArguments.numShards=6", calls[0])
                self.assertIn("-Pandroid.testInstrumentationRunnerArguments.shardIndex=5", calls[0])
                self.assertNotIn("--init-script", calls[0])
                if expected_waits:
                    retry = [*calls[0][:-1], "--init-script", "../scripts/release/android-ci-mirror.init.gradle", calls[0][-1]]
                    self.assertEqual(calls[1:], [retry] * (len(attempts) - 1))
                else:
                    self.assertEqual(calls, [calls[0]] * len(attempts))
                waits = root / "sleep-calls.log"
                self.assertEqual(waits.read_text().splitlines() if waits.exists() else [], expected_waits)
                should_recover = any(attempt == interrupted for attempt in attempts)
                archived = root.parent / "android-test-results-interrupted/debug/TEST-device.xml"
                self.assertEqual(archived.exists(), should_recover)
                restart_calls = (root / "adb-calls.log").read_text().count("wait-for-device")
                self.assertEqual(restart_calls, int(should_recover))
                for attempt, (_, message, _) in enumerate(attempts, start=1):
                    self.assertEqual((root.parent / f"connected-tests-attempt-{attempt}.log").read_text(), message)

    def test_prebuilt_install_propagates_adb_failure(self) -> None:
        script = shell_script(step(self.workflow, "安装已构建的 Debug APK"))
        with tempfile.TemporaryDirectory(prefix="melora install ") as directory:
            for install_exit in (0, 1):
                with self.subTest(install_exit=install_exit):
                    adb = Path(directory) / "adb"
                    adb.write_text(
                        "#!/bin/bash\n"
                        'echo "$*" >> "$DEVICE_LOG_DIR/adb-calls.log"\n'
                        'exit "$INSTALL_EXIT"\n'
                    )
                    adb.chmod(0o755)
                    calls = Path(directory) / "adb-calls.log"
                    calls.unlink(missing_ok=True)
                    result = subprocess.run(
                        ["bash", "-euc", script], capture_output=True, text=True,
                        env={**os.environ, "PATH": directory + os.pathsep + os.environ["PATH"],
                             "DEVICE_LOG_DIR": directory, "ANDROID_SERIAL": "emulator-5554",
                             "INSTALL_EXIT": str(install_exit)},
                    )
                    self.assertEqual(result.returncode == 0, install_exit == 0, result.stderr)
                    self.assertEqual(calls.read_text().splitlines(), [
                        "-s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk",
                    ])

    def test_emulator_boot_is_bounded_and_checks_runtime_api_and_abi(self) -> None:
        boot = step(self.workflow, "启动并校验独立模拟器")
        self.assertIn('adb -s "$ANDROID_SERIAL" shell settings put secure show_ime_with_hard_keyboard 1', boot)
        for required in ('if [[ "$API_LEVEL" == 35 ]]', 'set_sync_disabled_for_tests until_reboot',
                         'get_sync_disabled_for_tests', 'settings get secure show_ime_with_hard_keyboard',
                         'logcat -b main -b system -b crash -b events'):
            self.assertIn(required, boot)
        for required in ("timeout 360 bash -c", "-port 5554", "-no-snapshot", "-gpu swangle", "-accel on",
                         "getprop sys.boot_completed", "getprop ro.build.version.sdk", '= "$API_LEVEL"',
                         "getprop ro.product.cpu.abi", "= x86_64", 'adb -s "$ANDROID_SERIAL"',
                         'settings put global "$scale" 1'):
            self.assertIn(required, boot)
        for disabled_animation in (
            "settings put global window_animation_scale 0",
            "settings put global transition_animation_scale 0",
            "settings put global animator_duration_scale 0",
        ):
            self.assertNotIn(disabled_animation, self.job)
        self.assertIn('echo $! > "$DEVICE_LOG_DIR/emulator.pid"', boot)
        self.assertIn('command -v adb', boot)
        self.assertIn('$ANDROID_HOME/platform-tools/adb', boot)
        self.assertIn('ADB_TRACE=transport,auth adb start-server', boot)
        self.assertLess(boot.index('adb start-server'), boot.index('nohup "$ANDROID_HOME/emulator/emulator"'))

    def test_device_ui_is_ready_before_installing_or_running_app_tests(self) -> None:
        ready = step(self.workflow, "验证模拟器桌面窗口可交互")
        self.assertIn("timeout-minutes: 3", ready)
        self.assertIn("set -euo pipefail", ready)
        self.assertIn('python3 -B scripts/release/prepare_android_ui.py', ready)
        self.assertIn('tee "$DEVICE_LOG_DIR/ui-ready.log"', ready)
        self.assertNotIn("|| true", ready)
        self.assertNotIn("if: always()", ready)
        self.assertNotIn("input keyevent", self.job)
        self.assertLess(self.job.index("准备并验证非计费测试网络"),
                        self.job.index("验证模拟器桌面窗口可交互"))
        self.assertLess(self.job.index("验证模拟器桌面窗口可交互"),
                        self.job.index("安装已构建的 Debug APK"))
        self.assertIn("python3 -B scripts/release/test_prepare_android_ui.py",
                      job(self.workflow, "verify"))

    def test_result_check_diagnostics_and_pid_cleanup_always_run(self) -> None:
        for name in ("校验 Android 设备 JUnit 结果", "收集设备诊断并清理模拟器", "上传设备回归诊断"):
            self.assertIn("        if: always()\n", step(self.workflow, name))
        result = step(self.workflow, "校验 Android 设备 JUnit 结果")
        self.assertIn("set -euo pipefail", result)
        self.assertIn('tee "$DEVICE_LOG_DIR/junit-summary.log"', result)
        cleanup = step(self.workflow, "收集设备诊断并清理模拟器")
        for required in ('timeout 10 adb -s "$ANDROID_SERIAL" emu kill', 'logcat -d -v threadtime',
                         'kill "$pid"', 'kill -KILL "$pid"', 'rm -rf "$ANDROID_AVD_HOME"'):
            self.assertIn(required, cleanup)
        for required in ('adb-server.log', 'adb-server-final.log', 'devices-final.log',
                         'host-state.log', 'host-kernel.log', 'logcat -d -v threadtime -t 2000',
                         'window-final.log', 'input-final.log', 'ime-final.log', 'activities-final.log', 'screen-final.png'):
            self.assertIn(required, cleanup)
        upload = step(self.workflow, "上传设备回归诊断")
        artifact_name = re.search(r"(?m)^          name: (.+)$", upload)
        self.assertIsNotNone(artifact_name)
        template = artifact_name.group(1)
        self.assertIn("api${{ matrix.api }}", template)
        self.assertIn("-shard${{ matrix.shard }}", template)
        artifact_names = {
            template.replace("${{ matrix.api }}", "35").replace("${{ matrix.shard }}", str(shard))
            for shard in range(6)
        }
        self.assertEqual(len(artifact_names), 6)
        for required in ("${{ env.DEVICE_LOG_DIR }}/", "android/app/build/outputs/androidTest-results/connected/",
                         "android/app/build/reports/androidTests/connected/", "retention-days: 3",
                         "if-no-files-found: error", "api${{ matrix.api }}", "-shard${{ matrix.shard }}"):
            self.assertIn(required, upload)

    def run_result_checker(self, documents: list[str]) -> tuple[BaseException | None, str]:
        # 执行 workflow 内真正的门禁代码；仅用内存 XML，不建临时文件或启动设备。
        body = step(self.workflow, "校验 Android 设备 JUnit 结果")
        source = dedent(body.split("<<'PYTEST'", 1)[1].split("\n", 1)[1].split("\n          PYTEST", 1)[0])
        reports = {Path(f"TEST-{index}.xml"): xml for index, xml in enumerate(documents)}
        output = io.StringIO()
        failure = None
        with patch.object(Path, "rglob", return_value=list(reports)), \
             patch.object(ET, "parse", side_effect=lambda path: ET.ElementTree(ET.fromstring(reports[path]))), \
             redirect_stdout(output):
            try:
                exec(compile(source, "android-ci-device-results", "exec"), {})
            except (SystemExit, ET.ParseError) as error:
                failure = error
        return failure, output.getvalue()

    def test_result_gate_accepts_multiple_reports_and_expected_api_skips(self) -> None:
        failure, output = self.run_result_checker([
            '<testsuite tests="2"><testcase name="pass"/><testcase name="api29"><skipped/></testcase></testsuite>',
            '<testsuites><testsuite tests="1"><testcase name="alsoPass"/></testsuite></testsuites>',
        ])
        self.assertIsNone(failure)
        self.assertIn("reports=2, executed=2", output)
        self.assertIn("'tests': 3", output)
        self.assertIn("'skipped': 1", output)

    def test_result_gate_rejects_missing_empty_and_skipped_only_execution(self) -> None:
        for documents in ([], ['<testsuite tests="0"/>'], ['<testsuite tests="371"/>'],
                          ['<testsuite tests="1"><testcase name="skip"><skipped/></testcase></testsuite>']):
            with self.subTest(documents=documents):
                failure, output = self.run_result_checker(documents)
                self.assertIsInstance(failure, SystemExit)
                self.assertIn("executed=0", output)

    def test_result_gate_logs_method_failures_and_errors_even_with_zero_suite_counts(self) -> None:
        for tag in ("failure", "error"):
            with self.subTest(tag=tag):
                failure, output = self.run_result_checker([
                    f'<testsuite tests="1" failures="0" errors="0"><testcase classname="Fixture" name="broken">'
                    f'<{tag} message="bad result">stack detail</{tag}></testcase></testsuite>',
                ])
                self.assertIsInstance(failure, SystemExit)
                self.assertIn(f"{tag.upper()} Fixture#broken: bad result stack detail", output)

    def test_result_gate_rejects_suite_level_crashes_and_malformed_xml(self) -> None:
        for key in ("errors", "failures"):
            for document in (
                f'<testsuite tests="1" {key}="1"><testcase name="pass"/></testsuite>',
                f'<testsuites {key}="1"><testsuite tests="1"><testcase name="pass"/></testsuite></testsuites>',
            ):
                with self.subTest(document=document):
                    failure, output = self.run_result_checker([document])
                    self.assertIsInstance(failure, SystemExit)
                    self.assertIn("JUnit suite failure", output)
        failure, _ = self.run_result_checker(['<testsuite'])
        self.assertIsInstance(failure, ET.ParseError)


class DockerContextTests(unittest.TestCase):
    def test_android_and_private_source_are_not_sent_to_web_build_context(self):
        root = Path(__file__).resolve().parents[2]
        rules = set((root / '.dockerignore').read_text().splitlines())
        self.assertTrue({'android', '.superpowers', '.env', '.env.*', '**/*.jks',
                         '**/*.keystore', '**/*.p12', '**/*.apk', '**/*.aab'} <= rules)
        self.assertTrue(any(rule.endswith('.js') for rule in rules))


if __name__ == "__main__":
    unittest.main(verbosity=2)
