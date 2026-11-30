#!/usr/bin/env python3
"""Exercise the real Debug Application and MainActivity outside instrumentation."""

from __future__ import annotations

import os
from pathlib import Path
import re
import subprocess
import time


PACKAGE = "com.leyu.melora.debug"
ACTIVITY = PACKAGE + "/com.leyu.melora.MainActivity"
FRAME_LOG = re.compile(r"\s(\d+)\s+\d+\s+I\s+MeloraStartup\s*:\s+应用内容首帧已(?:提交|绘制)$", re.MULTILINE)


def adb(serial: str, *args: str, timeout: float = 15) -> str:
    return subprocess.check_output(["adb", "-s", serial, *args], text=True, timeout=timeout)


def running_pid(serial: str) -> str:
    pid = adb(serial, "shell", "pidof", PACKAGE).strip()
    if not pid.isdecimal():
        raise RuntimeError(f"Expected one running {PACKAGE} process, got {pid!r}")
    return pid


def verify_cold_starts(
    serial: str, log_dir: Path, *, frame_timeout: float = 30, settle_seconds: float = 5,
) -> None:
    if not re.fullmatch(r"emulator-\d+", serial):
        raise RuntimeError("Cold-start verification is restricted to the CI emulator")
    log_dir.mkdir(parents=True, exist_ok=True)
    previous_pid = None
    for attempt in (1, 2):
        # 保留应用数据，第二次启动加载第一次留下的状态。
        adb(serial, "shell", "am", "force-stop", PACKAGE)
        launch = adb(serial, "shell", "am", "start", "-W", "-n", ACTIVITY, timeout=60)
        (log_dir / f"cold-start-{attempt}-activity.log").write_text(launch)
        properties = dict(line.split(": ", 1) for line in launch.splitlines() if ": " in line)
        # Android 8 不报告 LaunchState；第二次的进程身份仍须与第一次不同。
        if properties.get("Status") != "ok" or properties.get("LaunchState", "COLD") != "COLD":
            raise RuntimeError(f"Cold start {attempt} failed: {launch.strip()}")
        pid = running_pid(serial)
        if pid == previous_pid:
            raise RuntimeError(f"Cold start {attempt} reused process {pid}")
        previous_pid = pid

        deadline = time.monotonic() + frame_timeout
        while True:
            # 只读有界的 main 缓冲，避免一次大日志转储阻塞整个冷启动检查。
            try:
                frames = adb(serial, "shell", "logcat", "-b", "main", "-t", "1000",
                             "-v", "threadtime", "-s", "MeloraStartup:I", timeout=5)
            except subprocess.TimeoutExpired:
                frames = "Timed out reading the main log buffer; will retry.\n"
            (log_dir / f"cold-start-{attempt}-frames.log").write_text(frames)
            if pid in FRAME_LOG.findall(frames):
                break
            if running_pid(serial) != pid:
                raise RuntimeError(f"Cold start {attempt} changed process before its first frame")
            if time.monotonic() >= deadline:
                raise RuntimeError(f"Cold start {attempt} never drew an app frame in process {pid}")
            time.sleep(1)

        # 首帧后的播放服务等仍在启动，短时观察同一进程，拦住绘制后立即崩溃。
        time.sleep(settle_seconds)
        if running_pid(serial) != pid:
            raise RuntimeError(f"Cold start {attempt} changed process after its first frame")
        print(f"Verified cold start {attempt}: current process {pid} drew app content and stayed alive", flush=True)


if __name__ == "__main__":
    verify_cold_starts(os.environ["ANDROID_SERIAL"], Path(os.environ["DEVICE_LOG_DIR"]))
