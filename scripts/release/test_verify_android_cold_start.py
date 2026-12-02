import json
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest.mock import call, patch

import verify_android_cold_start as smoke


SERIAL = "emulator-5554"
LAUNCH = f"Status: ok\nLaunchState: COLD\nActivity: {smoke.ACTIVITY}\n"
LEGACY_LAUNCH = f"Status: ok\nActivity: {smoke.ACTIVITY}\nThisTime: 100\n"


def frame(pid: str, message: str = "应用内容首帧已提交") -> str:
    return f"11-30 20:44:05.385  {pid}  {pid} I MeloraStartup: {message}\n"


class StartupSmokeTest(unittest.TestCase):
    def run_smoke(self, outputs: list[str | Exception]) -> tuple[list, dict[str, str]]:
        with tempfile.TemporaryDirectory() as directory, patch.object(smoke, "adb", side_effect=outputs) as adb:
            log_dir = Path(directory)
            smoke.verify_cold_starts(SERIAL, log_dir, frame_timeout=0, settle_seconds=0)
            return adb.call_args_list, {file.name: file.read_text() for file in log_dir.iterdir()}

    def test_launches_twice_without_clearing_state_and_matches_process(self) -> None:
        calls, logs = self.run_smoke([
            "", LEGACY_LAUNCH, "1513\n", frame("1513"), "1513\n",
            "", LAUNCH, "1581\n", frame("1513") + frame("1581", "应用内容首帧已绘制"), "1581\n",
        ])
        expected_launch = [
            call(SERIAL, "shell", "am", "force-stop", smoke.PACKAGE),
            call(SERIAL, "shell", "am", "start", "-W", "-n", smoke.ACTIVITY, timeout=60),
            call(SERIAL, "shell", "pidof", smoke.PACKAGE),
            call(SERIAL, "shell", "logcat", "-b", "main", "-t", "1000",
                 "-v", "threadtime", "-s", "MeloraStartup:I", timeout=5),
            call(SERIAL, "shell", "pidof", smoke.PACKAGE),
        ]
        self.assertEqual(calls, expected_launch * 2)
        self.assertEqual(logs["cold-start-1-activity.log"], LEGACY_LAUNCH)
        self.assertIn("1581", logs["cold-start-2-frames.log"])

    def test_upgrade_checks_both_restored_queues_after_their_first_frames(self) -> None:
        with tempfile.TemporaryDirectory() as directory, patch.object(
            smoke, "adb", side_effect=[
                "", LAUNCH, "1513", frame("1513"), "1513",
                "", LAUNCH, "1581", frame("1581"), "1581",
            ],
        ), patch.object(smoke, "verify_paused_queue") as queue:
            log_dir = Path(directory)
            smoke.verify_cold_starts(SERIAL, log_dir, frame_timeout=0, settle_seconds=0, expect_queue=True)
            self.assertEqual(queue.call_args_list, [
                call(SERIAL, "1513", log_dir / "cold-start-1-window.xml"),
                call(SERIAL, "1581", log_dir / "cold-start-2-window.xml"),
            ])

    def test_retries_a_temporary_log_dump_timeout_while_process_is_alive(self) -> None:
        with tempfile.TemporaryDirectory() as directory, patch.object(smoke.time, "sleep"), patch.object(
            smoke, "adb", side_effect=[
                "", LAUNCH, "1513", subprocess.TimeoutExpired("adb shell logcat", 5), "1513", frame("1513"), "1513",
                "", LAUNCH, "1581", frame("1581"), "1581",
            ],
        ):
            smoke.verify_cold_starts(SERIAL, Path(directory), frame_timeout=1, settle_seconds=0)

    def test_rejects_frame_from_stale_process(self) -> None:
        with self.assertRaisesRegex(RuntimeError, "never drew an app frame in process 1513"):
            self.run_smoke(["", LAUNCH, "1513", frame("1499"), "1513"])

    def test_rejects_crash_after_first_frame(self) -> None:
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_smoke(["", LAUNCH, "1513", frame("1513"), subprocess.CalledProcessError(1, "pidof")])
        with self.assertRaisesRegex(RuntimeError, "changed process after its first frame"):
            self.run_smoke(["", LAUNCH, "1513", frame("1513"), "1514"])

    def test_rejects_timeout_or_warm_launch(self) -> None:
        for launch in ("Status: timeout\n", LAUNCH.replace("COLD", "HOT")):
            with self.subTest(launch=launch), self.assertRaisesRegex(RuntimeError, "Cold start 1 failed"):
                self.run_smoke(["", launch])

    def test_seed_installs_old_format_queue_and_checks_real_old_ui(self) -> None:
        with tempfile.TemporaryDirectory() as directory, patch.object(smoke, "adb") as adb, patch.object(
            smoke.subprocess, "run",
        ) as write, patch.object(smoke, "cold_launch", return_value="1513"), patch.object(
            smoke, "verify_paused_queue",
        ) as verify_queue:
            log_dir = Path(directory)
            smoke.seed_upgrade_queue(SERIAL, log_dir)
            self.assertEqual(adb.call_args_list, [
                call(SERIAL, "shell", "am", "force-stop", smoke.PACKAGE),
                call(SERIAL, "shell", "run-as", smoke.PACKAGE, "mkdir", "-p", "shared_prefs"),
                call(SERIAL, "shell", "am", "force-stop", smoke.PACKAGE),
            ])
            queue, settings = write.call_args_list
            self.assertEqual(queue.args[0][-1], "shared_prefs/melora-queue.xml")
            self.assertEqual(settings.args[0][-1], "shared_prefs/melora-settings.xml")
            saved_track = json.loads(ET.fromstring(queue.kwargs["input"]).find("string").text)[0]
            self.assertEqual(saved_track["title"], smoke.TRACK_TITLE)
            saved_settings = ET.fromstring(settings.kwargs["input"])
            self.assertEqual(saved_settings.find("boolean").get("value"), "false")
            self.assertEqual(saved_settings.find("string").text, "default")
            verify_queue.assert_called_once_with(SERIAL, "1513", log_dir / "upgrade-before-window.xml")

    def test_checks_paused_player_from_current_app_window(self) -> None:
        xml = f'<hierarchy><node package="{smoke.PACKAGE}" text="{smoke.TRACK_TITLE}" />'
        output = f"UI hierarchy dumped to: {smoke.HIERARCHY_PATH}\n"
        for controls, accepted in (("播放,播放队列", True), ("播放,播放队列,暂停", False), ("播放", False)):
            with self.subTest(controls=controls), tempfile.TemporaryDirectory() as directory:
                buttons = "".join(f'<node package="{smoke.PACKAGE}" content-desc="{name}" />'
                                  for name in controls.split(","))
                with patch.object(smoke, "adb", side_effect=["", output, xml + buttons + "</hierarchy>", "1513"]):
                    path = Path(directory) / "window.xml"
                    if accepted:
                        smoke.verify_paused_queue(SERIAL, "1513", path, wait_seconds=0)
                        self.assertIn(smoke.TRACK_TITLE, path.read_text())
                    else:
                        with self.assertRaisesRegex(RuntimeError, "automatically|did not appear"):
                            smoke.verify_paused_queue(SERIAL, "1513", path, wait_seconds=0)

    def test_retries_window_probe_failure_while_app_is_alive(self) -> None:
        xml = (f'<hierarchy><node package="{smoke.PACKAGE}" text="{smoke.TRACK_TITLE}"/>'
               f'<node package="{smoke.PACKAGE}" content-desc="播放"/>'
               f'<node package="{smoke.PACKAGE}" content-desc="播放队列"/></hierarchy>')
        results = ["", subprocess.CalledProcessError(137, "uiautomator"), "1513",
                   "", f"UI hierarchy dumped to: {smoke.HIERARCHY_PATH}", xml, "1513"]
        with tempfile.TemporaryDirectory() as directory, patch.object(smoke, "adb", side_effect=results), \
                patch.object(smoke.time, "sleep"):
            path = Path(directory) / "window.xml"
            smoke.verify_paused_queue(SERIAL, "1513", path)
            self.assertEqual(path.read_text(), xml)

    def test_nondefault_scale_is_restored_if_upgrade_fails(self) -> None:
        with patch.object(smoke, "adb", side_effect=["1.0", "", "0.5", ""]) as adb, patch.object(
            smoke, "verify_cold_starts", side_effect=RuntimeError("fixture failure"),
        ) as verify:
            with self.assertRaisesRegex(RuntimeError, "fixture failure"):
                smoke.verify_upgraded_cold_starts(SERIAL, Path("."))
            verify.assert_called_once_with(SERIAL, Path("."), expect_queue=True)
            self.assertEqual(adb.call_args_list, [
                call(SERIAL, "shell", "settings", "get", "global", "animator_duration_scale"),
                call(SERIAL, "shell", "settings", "put", "global", "animator_duration_scale", "0.5"),
                call(SERIAL, "shell", "settings", "get", "global", "animator_duration_scale"),
                call(SERIAL, "shell", "settings", "put", "global", "animator_duration_scale", "1.0"),
            ])

    def test_refuses_physical_adb_target(self) -> None:
        with patch.object(smoke, "adb") as adb, self.assertRaisesRegex(RuntimeError, "CI emulator"):
            smoke.verify_cold_starts("1717f03d", Path("."))
        adb.assert_not_called()


if __name__ == "__main__":
    unittest.main()
