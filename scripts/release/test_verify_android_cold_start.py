import subprocess
import tempfile
import unittest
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

    def test_refuses_physical_adb_target(self) -> None:
        with patch.object(smoke, "adb") as adb, self.assertRaisesRegex(RuntimeError, "CI emulator"):
            smoke.verify_cold_starts("1717f03d", Path("."))
        adb.assert_not_called()


if __name__ == "__main__":
    unittest.main()
