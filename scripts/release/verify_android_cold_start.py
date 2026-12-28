#!/usr/bin/env python3
"""Exercise the real Debug Application and MainActivity outside instrumentation."""

from __future__ import annotations

import argparse
from contextlib import closing
import gzip
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import time
from uuid import uuid4
import xml.etree.ElementTree as ET


PACKAGE = "com.leyu.melora.debug"
ACTIVITY = PACKAGE + "/com.leyu.melora.MainActivity"
TRACK_TITLE = "Melora upgrade fixture"
HIERARCHY_PATH = "/data/local/tmp/melora-upgrade-window.xml"
ANIMATOR_SCALE = "animator_duration_scale"
STARTUP_TAG = "MeloraStartup"
STARTUP_LOG = re.compile(rf"^\S+ +\S+ +(\d+) +\d+ +I +{STARTUP_TAG} *: (.+)$", re.MULTILINE)
FIRST_FRAME_MESSAGES = {"应用内容首帧已提交", "应用内容首帧已绘制"}


def adb(serial: str, *args: str, timeout: float = 15) -> str:
    return subprocess.check_output(["adb", "-s", serial, *args], text=True, timeout=timeout)


def running_pid(serial: str) -> str:
    pid = adb(serial, "shell", "pidof", PACKAGE).strip()
    if not pid.isdecimal():
        raise RuntimeError(f"Expected one running {PACKAGE} process, got {pid!r}")
    return pid


def require_emulator(serial: str) -> None:
    if not re.fullmatch(r"emulator-\d+", serial):
        raise RuntimeError("Cold-start verification is restricted to the CI emulator")


def cold_launch(serial: str, log_path: Path, label: str, *, marker: str | None = None) -> str:
    adb(serial, "shell", "am", "force-stop", PACKAGE)
    if marker is not None:
        adb(serial, "shell", "log", "-p", "i", "-t", STARTUP_TAG, marker)
    launch = adb(serial, "shell", "am", "start", "-W", "-n", ACTIVITY, timeout=60)
    log_path.write_text(launch)
    properties = dict(line.split(": ", 1) for line in launch.splitlines() if ": " in line)
    # Android 8 不报告 LaunchState；由 PID 另行验证两次各为独立启动。
    if properties.get("Status") != "ok" or properties.get("LaunchState", "COLD") != "COLD":
        raise RuntimeError(f"{label} failed: {launch.strip()}")
    return running_pid(serial)


def verify_paused_queue(serial: str, pid: str, log_path: Path, *, wait_seconds: float = 20) -> None:
    deadline = time.monotonic() + wait_seconds
    while True:
        adb(serial, "shell", "rm", "-f", HIERARCHY_PATH)
        try:
            result = adb(serial, "shell", "uiautomator", "dump", HIERARCHY_PATH)
        except (subprocess.TimeoutExpired, subprocess.CalledProcessError) as error:
            # UI 探针可能单独退出；仍检查应用进程，并在本次等待期限内重读。
            result = str(error)
        log_path.write_text(result)
        if result.strip().endswith(f": {HIERARCHY_PATH}"):
            xml = adb(serial, "shell", "cat", HIERARCHY_PATH)
            log_path.write_text(xml)
            nodes = [node for node in ET.fromstring(xml).iter("node") if node.get("package") == PACKAGE]
            names = {node.get("content-desc") for node in nodes}
            if any(node.get("text") == TRACK_TITLE for node in nodes) and {"播放", "播放队列"} <= names:
                if "暂停" in names:
                    raise RuntimeError("Saved queue started playing automatically")
                if running_pid(serial) != pid:
                    raise RuntimeError("App process changed while restoring the saved queue")
                return
        if running_pid(serial) != pid:
            raise RuntimeError("App process changed before the saved queue appeared")
        if time.monotonic() >= deadline:
            raise RuntimeError("Saved queue did not appear in the paused mini player")
        time.sleep(1)


def upgrade_library() -> dict:
    songs = [dict(source="kw", songmid=str(i), name=f"Fixture{i}", singer="Test") for i in range(100, 136)]
    return dict(favorites=songs, recents=songs[12:17], searchHistory=["test1", "test2"],
                playlists=[dict(id="p", name="Gate list", songs=songs[:12])])


def check_library_slot(data: bytes, name: str) -> None:
    # 直接读两个 SQLite 槽，避免误把仍留在磁盘上的旧版回装 JSON 当成升级成功。
    with closing(sqlite3.connect(":memory:")) as db:
        db.deserialize(data)
        if db.execute("PRAGMA integrity_check").fetchall() != [("ok",)]:
            raise RuntimeError(f"Invalid upgraded library: {name}")
        sections = {}
        for section, span, blob in db.execute("SELECT section, span, data FROM items ORDER BY section, pos"):
            if span == 1:
                rows = [blob.decode() if section == "searchHistory" else json.loads(blob)]
            else:
                rows = json.loads(gzip.decompress(blob))
            if len(rows) != span:
                raise RuntimeError(f"Invalid block in {name}: {section}")
            sections.setdefault(section, []).extend(rows)
        for playlist in sections.get("playlists", []):
            playlist["songs"] = sections.pop("songs:" + playlist["id"], [])
        for section, expected in upgrade_library().items():
            if sections.get(section) != expected:
                raise RuntimeError(f"Upgrade changed {section} in {name}")


def seed_upgrade_queue(serial: str, log_dir: Path) -> None:
    require_emulator(serial)
    log_dir.mkdir(parents=True, exist_ok=True)
    adb(serial, "shell", "am", "force-stop", PACKAGE)
    adb(serial, "shell", "run-as", PACKAGE, "mkdir", "-p", "shared_prefs", "files")
    subprocess.run(
        ["adb", "-s", serial, "shell", "-T", "run-as", PACKAGE, "tee", "files/user-library.json"],
        input=json.dumps(upgrade_library()), text=True, stdout=subprocess.DEVNULL, check=True, timeout=15,
    )
    track = json.dumps([{"uid": "wy_upgrade_fixture", "title": TRACK_TITLE, "source": "wy"}])
    for name, body in {
        "melora-queue": f'<string name="queue">{track}</string><int name="index" value="0" />',
        "melora-settings": '<boolean name="basic.autoPlayOnStart" value="false" />'
                           '<string name="player.coverStyle">default</string>',
    }.items():
        subprocess.run(
            ["adb", "-s", serial, "shell", "-T", "run-as", PACKAGE, "tee", f"shared_prefs/{name}.xml"],
            input=f'<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map>{body}</map>',
            text=True, stdout=subprocess.DEVNULL, check=True, timeout=15,
        )
    pid = cold_launch(serial, log_dir / "upgrade-before-activity.log", "Previous-version cold start")
    verify_paused_queue(serial, pid, log_dir / "upgrade-before-window.xml")
    adb(serial, "shell", "am", "force-stop", PACKAGE)
    print("Verified previous-version Debug app restored the paused queue", flush=True)


def verify_upgraded_cold_starts(serial: str, log_dir: Path) -> None:
    require_emulator(serial)
    setting = ("shell", "settings")
    original = adb(serial, *setting, "get", "global", ANIMATOR_SCALE).strip()
    try:
        adb(serial, *setting, "put", "global", ANIMATOR_SCALE, "0.5")
        if adb(serial, *setting, "get", "global", ANIMATOR_SCALE).strip() != "0.5":
            raise RuntimeError("Could not set the animator duration scale to 0.5")
        verify_cold_starts(serial, log_dir, expect_queue=True)
        adb(serial, "shell", "am", "force-stop", PACKAGE)
        for name in ("user-library.db", "user-library.db.bak"):
            data = subprocess.check_output(
                ["adb", "-s", serial, "exec-out", "run-as", PACKAGE, "cat", f"files/{name}"], timeout=15,
            )
            check_library_slot(data, name)
        print("Verified favorites, recents, playlist order and search history in both SQLite slots", flush=True)
    finally:
        if original == "null":
            adb(serial, *setting, "delete", "global", ANIMATOR_SCALE)
        else:
            adb(serial, *setting, "put", "global", ANIMATOR_SCALE, original)


def has_first_app_frame(log: str, pid: str, marker: str) -> bool:
    marker_seen = False
    for log_pid, message in STARTUP_LOG.findall(log):
        if message == marker:
            marker_seen = True
        elif marker_seen and log_pid == pid and message in FIRST_FRAME_MESSAGES:
            return True
    return False


def verify_cold_starts(
    serial: str, log_dir: Path, *, frame_timeout: float = 30, settle_seconds: float = 5,
    expect_queue: bool = False,
) -> None:
    require_emulator(serial)
    log_dir.mkdir(parents=True, exist_ok=True)
    previous_pid = None
    for attempt in (1, 2):
        marker = f"melora-ci-cold-start-{uuid4().hex}"
        label = f"Cold start {attempt}"
        pid = cold_launch(serial, log_dir / f"cold-start-{attempt}-activity.log", label, marker=marker)
        if pid == previous_pid:
            raise RuntimeError(f"{label} reused process {pid}")
        previous_pid = pid

        # 直接读取设备日志，持续采集进程中断时仍可验证本轮启动。
        deadline = time.monotonic() + frame_timeout
        frames_path = log_dir / f"cold-start-{attempt}-frames.log"
        while (remaining := deadline - time.monotonic()) > 0:
            log = adb(serial, "logcat", "-d", "-b", "main", "-v", "threadtime", "-s", f"{STARTUP_TAG}:I",
                      timeout=min(15, remaining))
            frames_path.write_text(log)
            if has_first_app_frame(log, pid, marker):
                break
            if running_pid(serial) != pid:
                raise RuntimeError(f"{label} changed process before its first frame")
            time.sleep(max(0, min(1, deadline - time.monotonic())))
        else:
            raise RuntimeError(f"{label} did not capture the first-frame log for process {pid}")

        if expect_queue:
            verify_paused_queue(serial, pid, log_dir / f"cold-start-{attempt}-window.xml")

        # 首帧后的播放服务等仍在启动，短时观察同一进程，拦住绘制后立即崩溃。
        time.sleep(settle_seconds)
        if running_pid(serial) != pid:
            raise RuntimeError(f"{label} changed process after its first frame")
        print(f"Verified {label.lower()}: current process {pid} drew app content and stayed alive", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--seed-upgrade", dest="action", action="store_const", const=seed_upgrade_queue)
    modes.add_argument("--verify-upgrade", dest="action", action="store_const", const=verify_upgraded_cold_starts)
    parser.set_defaults(action=verify_cold_starts)
    parser.parse_args().action(os.environ["ANDROID_SERIAL"], Path(os.environ["DEVICE_LOG_DIR"]))
