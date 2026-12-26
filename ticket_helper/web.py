"""本地网页服务：只监听本机，只接受本机页面发来的请求。"""

from __future__ import annotations

import json
import os
import queue
import socketserver
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from .app import App
from .ics import calendar
from .sales import read_share

HOST = "127.0.0.1"
APP_NAME = "ticket-helper"
STATIC = Path(__file__).parent / "static"
MAX_BODY = 64 * 1024

PAGES = {
    "/": ("index.html", "text/html; charset=utf-8"),
    "/style.css": ("style.css", "text/css; charset=utf-8"),
    "/app.js": ("app.js", "text/javascript; charset=utf-8"),
}

ACTIONS = {
    "/api/trip": lambda app, body: app.save_trip(body),
    "/api/start": lambda app, body: app.start_monitor(body),
    "/api/stop": lambda app, body: app.stop_monitor(),
    "/api/remind-sale": lambda app, body: app.remind_sale(body.get("date")),
    "/api/remind-event": lambda app, body: app.remind_event(body),
    "/api/ready": lambda app, body: app.set_ready(
        str(body.get("id")), str(body.get("item")), bool(body.get("done"))
    ),
    "/api/forget": lambda app, body: app.forget(body.get("id")),
    "/api/settings": lambda app, body: app.save_settings(body),
    "/api/test-push": lambda app, body: app.test_push(
        str(body.get("channel", "")), str(body.get("target", ""))
    ),
    "/api/stations": lambda app, body: app.load_stations(),
}


class Server(ThreadingHTTPServer):
    daemon_threads = True
    # Windows 上允许重用地址会让两个程序同时占住一个端口。
    allow_reuse_address = os.name != "nt"

    def __init__(self, port: int, app: App | None = None):
        super().__init__((HOST, port), Handler)
        self.app = app

    def server_bind(self) -> None:
        # 跳过 HTTPServer 对本机名的反向域名查询，有些网络下它会卡好几秒。
        socketserver.TCPServer.server_bind(self)
        self.server_name, self.server_port = self.server_address


class Handler(BaseHTTPRequestHandler):
    server: Server

    def do_GET(self) -> None:
        if not self._trusted():
            return
        url = urlsplit(self.path)
        query = parse_qs(url.query)
        if url.path in PAGES:
            name, content_type = PAGES[url.path]
            self._send(200, content_type, (STATIC / name).read_bytes())
        elif url.path == "/api/events":
            self._stream()
        elif url.path == "/api/stations":
            self._json(200, self.server.app.search(query.get("q", [""])[0]))
        elif url.path == "/api/share":
            self._json(200, read_share(query.get("text", [""])[0]))
        elif url.path == "/api/calendar":
            self._calendar(query.get("id", [""])[0])
        elif url.path == "/api/ping":
            self._json(200, {"app": APP_NAME})
        else:
            self._json(404, {"error": "没有这个地址"})

    def do_POST(self) -> None:
        if not self._trusted():
            return
        action = ACTIONS.get(self.path)
        length = int(self.headers.get("Content-Length") or 0)
        if not action or length > MAX_BODY:
            self._json(404 if not action else 413, {"error": "请求无效"})
            return
        try:
            body = json.loads(self.rfile.read(length) or b"{}")
            if not isinstance(body, dict):
                raise ValueError("请求无效")
            action(self.server.app, body)
        except ValueError as error:  # 用户填得不对，原因直接显示在界面上
            self._json(400, {"error": str(error)})
        else:
            self._json(200, {"ok": True})

    def _trusted(self) -> bool:
        """挡掉其他网站借用户浏览器发来的请求（跨站请求、DNS 重绑定）。"""
        host = self.headers.get("Host", "")
        port = self.server.server_port
        trusted = host in (f"{HOST}:{port}", f"localhost:{port}")
        trusted &= self.headers.get("Origin") in (None, f"http://{host}")
        if self.command == "POST":
            trusted &= self.headers.get("Content-Type") == "application/json"
        if not trusted:
            self._json(403, {"error": "只接受本机页面的请求"})
        return trusted

    def _calendar(self, reminder_id: str) -> None:
        reminder = self.server.app.reminders.get(reminder_id)
        if reminder:
            self._send(200, "text/calendar; charset=utf-8", calendar(reminder).encode())
        else:
            self._json(404, {"error": "这条提醒已经不在了"})

    def _stream(self) -> None:
        """用 Server-Sent Events 把状态和通知实时推给页面。"""
        inbox = self.server.app.subscribe()
        try:
            self._head(200, "text/event-stream; charset=utf-8")
            while True:
                try:
                    self._event(*inbox.get(timeout=15))
                except queue.Empty:
                    self.wfile.write(b": keep-alive\n\n")
        except ConnectionError:
            pass  # 页面关掉了
        finally:
            self.server.app.bus.unsubscribe(inbox)

    def _event(self, name: str, data: dict) -> None:
        self.wfile.write(f"event: {name}\ndata: {json.dumps(data)}\n\n".encode())

    def _json(self, status: int, data) -> None:
        self._send(status, "application/json; charset=utf-8", json.dumps(data).encode())

    def _send(self, status: int, content_type: str, body: bytes) -> None:
        self._head(status, content_type, len(body))
        self.wfile.write(body)

    def _head(self, status: int, content_type: str, length: int | None = None) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        if length is not None:
            self.send_header("Content-Length", str(length))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header(
            "Content-Security-Policy",
            "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; "
            "img-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
        )
        self.end_headers()

    def log_message(self, *args) -> None:
        pass  # 终端留给通知，不打印每个请求
