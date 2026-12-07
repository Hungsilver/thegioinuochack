"""High-speed headless scrcpy-server v3.x client (H.264 stream + 32B touch socket)."""

from __future__ import annotations

import logging
import os
import random
import shutil
import socket
import struct
import subprocess
import threading
import time
from pathlib import Path
from typing import Callable, Optional

import av
from PIL import Image

from adb_client import ADBClient, ADBError

logger = logging.getLogger(__name__)

SCRCPY_SERVER_REMOTE = "/data/local/tmp/scrcpy-server.jar"
SCRCPY_PROTOCOL_VERSION = "3.3.2"

# Control message constants (scrcpy v2/v3 protocol)
SC_CONTROL_MSG_TYPE_INJECT_TOUCH_EVENT = 2
AMOTION_EVENT_ACTION_DOWN = 0
AMOTION_EVENT_ACTION_UP = 1
AMOTION_EVENT_ACTION_MOVE = 2
POINTER_ID_GENERIC_FINGER = -2  # 0xFFFFFFFFFFFFFFFE

SC_PACKET_FLAG_CONFIG = 1 << 63
SC_PACKET_FLAG_KEY_FRAME = 1 << 62


def find_scrcpy_server_binary() -> Path:
    """Locate the scrcpy-server binary shipped alongside scrcpy.exe."""
    scrcpy_exe = shutil.which("scrcpy")
    if scrcpy_exe:
        candidate = Path(scrcpy_exe).resolve().parent / "scrcpy-server"
        if candidate.is_file():
            return candidate
    # Fallback search in standard WinGet installation directory
    local_app = os.environ.get("LOCALAPPDATA", "")
    if local_app:
        winget_root = Path(local_app) / "Microsoft" / "WinGet" / "Packages"
        for match in winget_root.glob("Genymobile.scrcpy_*/*/scrcpy-server"):
            if match.is_file():
                return match
    raise FileNotFoundError(
        "Không tìm thấy file 'scrcpy-server'. Hãy chắc chắn scrcpy đã được cài đặt."
    )


def _recv_exact(sock: socket.socket, n: int) -> bytes:
    """Read exactly n bytes from socket or raise EOFError."""
    buf = bytearray(n)
    view = memoryview(buf)
    received = 0
    while received < n:
        chunk = sock.recv_into(view[received:], n - received)
        if chunk == 0:
            raise EOFError(f"Socket closed while reading {n} bytes (got {received})")
        received += chunk
    return bytes(buf)


class ScrcpyClient:
    """Headless scrcpy-server v3.3.2 controller with continuous H.264 decoding."""

    def __init__(
        self,
        adb: ADBClient,
        *,
        port: int = 27183,
        max_fps: int = 15,
        bit_rate: int = 2_000_000,
        stay_awake: bool = True,
        tap_hold_ms: int = 25,
    ) -> None:
        self.adb = adb
        self.port = port
        self.max_fps = max_fps
        self.bit_rate = bit_rate
        self.stay_awake = stay_awake
        self.tap_hold_ms = tap_hold_ms

        self._scid: str = ""
        self._server_proc: Optional[subprocess.Popen] = None
        self._video_sock: Optional[socket.socket] = None
        self._control_sock: Optional[socket.socket] = None
        self._stop_event = threading.Event()
        self._video_thread: Optional[threading.Thread] = None
        self._control_thread: Optional[threading.Thread] = None
        self._frame_cond = threading.Condition()

        self._latest_frame: Optional[Image.Image] = None
        self.frame_seq: int = 0
        self.device_name: str = ""
        self.width: int = 1080
        self.height: int = 2340
        self._reader_error: Optional[BaseException] = None

    def start(self) -> None:
        self.adb.ensure_connected()
        server_bin = find_scrcpy_server_binary()

        # Push scrcpy-server jar onto device
        self.adb.push(str(server_bin), SCRCPY_SERVER_REMOTE)

        # Create unique 31-bit scid and ADB forward tunnel
        self._scid = f"{random.randint(1, 0x7FFFFFFF):08x}"
        remote_socket = f"localabstract:scrcpy_{self._scid}"
        self.adb.remove_forward(self.port)
        self.adb.forward(self.port, remote_socket)

        server_cmd = [
            "adb",
            "-s",
            self.adb.serial or "",
            "shell",
            f"CLASSPATH={SCRCPY_SERVER_REMOTE}",
            "app_process",
            "/",
            "com.genymobile.scrcpy.Server",
            SCRCPY_PROTOCOL_VERSION,
            f"scid={self._scid}",
            "log_level=warn",
            "video=true",
            "audio=false",
            "control=true",
            "video_codec=h264",
            f"max_fps={self.max_fps}",
            f"video_bit_rate={self.bit_rate}",
            "tunnel_forward=true",
            "send_device_meta=true",
            "send_codec_meta=true",
            "send_frame_meta=true",
            "send_dummy_byte=true",
            f"stay_awake={'true' if self.stay_awake else 'false'}",
            "cleanup=true",
        ]

        self._stop_event.clear()
        self._reader_error = None
        self._server_proc = subprocess.Popen(
            server_cmd,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
        )

        # Wait for video socket handshake (dummy byte = 0x00)
        self._video_sock = self._connect_video_socket(timeout=10.0)
        # Immediately connect control socket
        self._control_sock = socket.create_connection(("127.0.0.1", self.port), timeout=5.0)
        self._control_sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)

        # Parse device meta (64 bytes) and codec meta (12 bytes)
        raw_name = _recv_exact(self._video_sock, 64)
        self.device_name = raw_name.split(b"\x00", 1)[0].decode("utf-8", errors="replace")
        codec_id, width, height = struct.unpack(">4sII", _recv_exact(self._video_sock, 12))
        self.width = int(width)
        self.height = int(height)
        logger.info(
            "scrcpy connected: device=%s codec=%s size=%dx%d",
            self.device_name,
            codec_id.decode("ascii", errors="replace"),
            self.width,
            self.height,
        )

        self._video_sock.settimeout(2.0)
        self._control_sock.settimeout(2.0)

        self._video_thread = threading.Thread(target=self._video_loop, name="scrcpy-video", daemon=True)
        self._control_thread = threading.Thread(target=self._control_drain_loop, name="scrcpy-ctrl", daemon=True)
        self._video_thread.start()
        self._control_thread.start()

        # Wait for initial decoded frame
        self.get_frame(wait_fresh=False, timeout=5.0)

    def _connect_video_socket(self, timeout: float) -> socket.socket:
        deadline = time.monotonic() + timeout
        last_err: Optional[BaseException] = None
        while time.monotonic() < deadline:
            if self._server_proc and self._server_proc.poll() is not None:
                out = self._server_proc.stdout.read() if self._server_proc.stdout else ""
                raise ADBError(f"scrcpy-server exited prematurely: {out.strip()}")
            sock: Optional[socket.socket] = None
            try:
                sock = socket.create_connection(("127.0.0.1", self.port), timeout=1.0)
                sock.settimeout(1.0)
                dummy = sock.recv(1)
                if dummy == b"\x00":
                    sock.settimeout(5.0)
                    return sock
                sock.close()
            except OSError as exc:
                last_err = exc
                if sock:
                    try:
                        sock.close()
                    except OSError:
                        pass
            time.sleep(0.1)
        raise ADBError(f"Timeout waiting for scrcpy-server video socket: {last_err}")

    def _video_loop(self) -> None:
        codec = av.CodecContext.create("h264", "r")
        config_buf = b""
        try:
            while not self._stop_event.is_set():
                try:
                    header = _recv_exact(self._video_sock, 12)  # type: ignore[arg-type]
                except socket.timeout:
                    continue
                pts_flags, pkt_size = struct.unpack(">QI", header)
                if pkt_size == 0 or pkt_size > 20_000_000:
                    continue
                payload = _recv_exact(self._video_sock, pkt_size)  # type: ignore[arg-type]

                if pts_flags & SC_PACKET_FLAG_CONFIG:
                    config_buf = payload
                    continue

                if config_buf:
                    payload = config_buf + payload
                    config_buf = b""

                packet = av.Packet(payload)
                frames = codec.decode(packet)
                if frames:
                    img = frames[-1].to_image()
                    with self._frame_cond:
                        self._latest_frame = img
                        self.frame_seq += 1
                        self._frame_cond.notify_all()
        except BaseException as exc:
            if not self._stop_event.is_set():
                self._reader_error = exc
                logger.debug("scrcpy video loop stopped: %s", exc)
                with self._frame_cond:
                    self._frame_cond.notify_all()

    def _control_drain_loop(self) -> None:
        """Drain any device->client messages (e.g. clipboard) to keep TCP buffer clear."""
        while not self._stop_event.is_set() and self._control_sock is not None:
            try:
                data = self._control_sock.recv(4096)
                if not data:
                    break
            except socket.timeout:
                continue
            except OSError:
                break

    def get_frame(self, wait_fresh: bool = False, timeout: float = 2.0) -> Image.Image:
        """Return the latest decoded PIL RGB image.

        If `wait_fresh` is True, waits until at least one newer frame arrives (or timeout).
        """
        with self._frame_cond:
            target_seq = self.frame_seq + 1 if wait_fresh else max(1, self.frame_seq)
            deadline = time.monotonic() + timeout
            while self.frame_seq < target_seq:
                if self._reader_error is not None:
                    raise ADBError(f"scrcpy video stream error: {self._reader_error}")
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                self._frame_cond.wait(timeout=remaining)
            if self._latest_frame is None:
                raise ADBError("Chưa nhận được khung hình nào từ scrcpy-server.")
            return self._latest_frame.copy()

    def wait_until(
        self,
        predicate: Callable[[Image.Image], bool],
        *,
        timeout: float = 1.8,
        min_seq: Optional[int] = None,
    ) -> tuple[bool, Image.Image]:
        """Wait dynamically for a new frame matching `predicate` (no hard sleeps)."""
        start_seq = self.frame_seq if min_seq is None else min_seq
        deadline = time.monotonic() + timeout
        last_img = self.get_frame(wait_fresh=False, timeout=timeout)
        if self.frame_seq > start_seq and predicate(last_img):
            return True, last_img

        next_seq = max(start_seq + 1, self.frame_seq + 1)
        while time.monotonic() < deadline:
            remaining = deadline - time.monotonic()
            with self._frame_cond:
                if self.frame_seq < next_seq:
                    self._frame_cond.wait(timeout=min(remaining, 0.2))
                if self._latest_frame is not None and self.frame_seq >= next_seq:
                    last_img = self._latest_frame.copy()
                    next_seq = self.frame_seq + 1
                    if predicate(last_img):
                        return True, last_img
        return predicate(last_img), last_img

    def _send_touch(self, action: int, x: int, y: int, pressure: int) -> None:
        if self._control_sock is None:
            raise ADBError("Control socket is not connected.")
        msg = struct.pack(
            ">BBqiiHHHII",
            SC_CONTROL_MSG_TYPE_INJECT_TOUCH_EVENT,
            action,
            POINTER_ID_GENERIC_FINGER,
            int(x),
            int(y),
            self.width,
            self.height,
            pressure,
            0,  # action_button
            0,  # buttons
        )
        self._control_sock.sendall(msg)

    def tap(self, x: int, y: int, hold_ms: Optional[int] = None) -> None:
        """Inject a fast touch tap directly through scrcpy's control socket."""
        hold = self.tap_hold_ms if hold_ms is None else hold_ms
        self._send_touch(AMOTION_EVENT_ACTION_DOWN, x, y, 0xFFFF)
        time.sleep(max(0.01, hold / 1000.0))
        self._send_touch(AMOTION_EVENT_ACTION_UP, x, y, 0x0000)

    def swipe(
        self,
        x1: int,
        y1: int,
        x2: int,
        y2: int,
        duration_ms: int = 160,
        steps: int = 10,
        end_hold_ms: int = 18,
    ) -> None:
        """Inject a smooth touch drag/swipe directly through scrcpy's control socket."""
        max_x = max(0, self.width - 1)
        max_y = max(0, self.height - 1)
        sx = max(0, min(max_x, int(x1)))
        sy = max(0, min(max_y, int(y1)))
        ex = max(0, min(max_x, int(x2)))
        ey = max(0, min(max_y, int(y2)))

        steps = max(1, int(steps))
        step_delay = max(0.005, (duration_ms / 1000.0) / steps)

        self._send_touch(AMOTION_EVENT_ACTION_DOWN, sx, sy, 0xFFFF)
        for i in range(1, steps + 1):
            t = i / steps
            ix = max(0, min(max_x, round(sx + (ex - sx) * t)))
            iy = max(0, min(max_y, round(sy + (ey - sy) * t)))
            time.sleep(step_delay)
            self._send_touch(AMOTION_EVENT_ACTION_MOVE, ix, iy, 0xFFFF)
        if end_hold_ms > 0:
            time.sleep(end_hold_ms / 1000.0)
        self._send_touch(AMOTION_EVENT_ACTION_UP, ex, ey, 0x0000)

    def close(self) -> None:
        self._stop_event.set()
        for sock in (self._control_sock, self._video_sock):
            if sock is not None:
                try:
                    sock.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass
                try:
                    sock.close()
                except OSError:
                    pass
        self._control_sock = None
        self._video_sock = None

        if self._server_proc is not None:
            try:
                self._server_proc.terminate()
                self._server_proc.wait(timeout=2.0)
            except Exception:
                try:
                    self._server_proc.kill()
                except Exception:
                    pass
            self._server_proc = None

        try:
            self.adb.remove_forward(self.port)
        except Exception:
            pass

    def __enter__(self) -> "ScrcpyClient":
        self.start()
        return self

    def __exit__(self, exc_type, exc, tb) -> None:
        self.close()
