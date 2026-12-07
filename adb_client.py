"""Thin ADB helper and fallback capture/input backend."""

from __future__ import annotations

import io
import subprocess
import time
from typing import Optional

from PIL import Image


class ADBError(RuntimeError):
    """Raised when an ADB operation fails."""


class ADBClient:
    """Manages ADB connectivity and provides basic screencap/tap operations."""

    def __init__(
        self,
        device: str,
        fallback_device: Optional[str] = None,
        tap_delay_sec: float = 0.7,
    ) -> None:
        self.preferred_device = device
        self.fallback_device = fallback_device
        self.tap_delay_sec = tap_delay_sec
        self.serial: Optional[str] = None
        self.frame_seq: int = 0

    def _run(
        self,
        args: list[str],
        *,
        use_serial: bool = True,
        timeout: float = 15.0,
        binary: bool = False,
    ) -> subprocess.CompletedProcess:
        cmd = ["adb"]
        if use_serial:
            if not self.serial:
                raise ADBError("ADB device not connected. Call ensure_connected() first.")
            cmd += ["-s", self.serial]
        cmd += args
        return subprocess.run(
            cmd,
            capture_output=True,
            timeout=timeout,
            text=not binary,
        )

    def _list_online_devices(self) -> list[str]:
        res = self._run(["devices"], use_serial=False, timeout=8.0)
        devices: list[str] = []
        for line in res.stdout.splitlines()[1:]:
            parts = line.strip().split()
            if len(parts) >= 2 and parts[1] == "device":
                devices.append(parts[0])
        return devices

    def ensure_connected(self) -> str:
        """Ensure either the preferred Wi-Fi device or fallback USB device is online."""
        online = self._list_online_devices()
        if self.preferred_device in online:
            self.serial = self.preferred_device
            return self.serial

        # Attempt Wi-Fi reconnect if preferred looks like ip:port
        if ":" in self.preferred_device:
            self._run(["connect", self.preferred_device], use_serial=False, timeout=8.0)
            online = self._list_online_devices()
            if self.preferred_device in online:
                self.serial = self.preferred_device
                return self.serial

        if self.fallback_device and self.fallback_device in online:
            self.serial = self.fallback_device
            return self.serial

        if online:
            self.serial = online[0]
            return self.serial

        raise ADBError(
            f"Không tìm thấy thiết bị ADB nào (đã thử {self.preferred_device}"
            + (f" và {self.fallback_device}" if self.fallback_device else "")
            + ")."
        )

    def is_screen_on(self) -> bool:
        """Check whether the Android display is currently awake."""
        res = self._run(["shell", "dumpsys", "power"], timeout=8.0)
        for line in res.stdout.splitlines():
            if "mWakefulness=" in line:
                return "Awake" in line
            if "Display Power: state=" in line:
                return "ON" in line
        return True

    def start(self) -> None:
        self.ensure_connected()

    def close(self) -> None:
        pass

    def __enter__(self) -> "ADBClient":
        self.start()
        return self

    def __exit__(self, exc_type, exc, tb) -> None:
        self.close()

    def get_frame(self, wait_fresh: bool = True, timeout: float = 5.0) -> Image.Image:
        """Capture full-res PNG directly into memory via `adb exec-out screencap -p`."""
        res = self._run(["exec-out", "screencap", "-p"], timeout=max(timeout, 10.0), binary=True)
        if res.returncode != 0 or not res.stdout:
            raise ADBError(f"screencap failed (code={res.returncode})")
        self.frame_seq += 1
        return Image.open(io.BytesIO(res.stdout)).convert("RGB")

    def tap(self, x: int, y: int, hold_ms: int = 25) -> None:
        res = self._run(["shell", "input", "tap", str(int(x)), str(int(y))], timeout=8.0)
        if res.returncode != 0:
            raise ADBError(f"input tap failed: {res.stderr}")
        if self.tap_delay_sec > 0:
            time.sleep(self.tap_delay_sec)

    def swipe(
        self,
        x1: int,
        y1: int,
        x2: int,
        y2: int,
        duration_ms: int = 180,
        steps: int = 10,
    ) -> None:
        res = self._run(
            [
                "shell",
                "input",
                "swipe",
                str(int(x1)),
                str(int(y1)),
                str(int(x2)),
                str(int(y2)),
                str(int(duration_ms)),
            ],
            timeout=8.0,
        )
        if res.returncode != 0:
            raise ADBError(f"input swipe failed: {res.stderr}")
        if self.tap_delay_sec > 0:
            time.sleep(max(0.2, self.tap_delay_sec * 0.5))

    def forward(self, local_port: int, remote_socket: str) -> None:
        res = self._run(["forward", f"tcp:{local_port}", remote_socket], timeout=8.0)
        if res.returncode != 0:
            raise ADBError(f"adb forward failed: {res.stderr}")

    def remove_forward(self, local_port: int) -> None:
        self._run(["forward", "--remove", f"tcp:{local_port}"], timeout=5.0)

    def push(self, local_path: str, remote_path: str) -> None:
        res = self._run(["push", local_path, remote_path], timeout=20.0)
        if res.returncode != 0:
            raise ADBError(f"adb push failed: {res.stderr or res.stdout}")
