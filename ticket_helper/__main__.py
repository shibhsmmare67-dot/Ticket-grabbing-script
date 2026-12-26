"""启动入口：python -m ticket_helper"""

from __future__ import annotations

import json
import sys
import urllib.request
import webbrowser
from pathlib import Path

from .app import App
from .web import APP_NAME, HOST, Server

PORTS = range(8306, 8316)
DATA_DIR = Path(__file__).resolve().parent.parent / "data"


def main() -> None:
    sys.stdout.reconfigure(errors="replace")
    for port in PORTS:
        address = f"http://{HOST}:{port}/"
        try:
            server = Server(port)
            break
        except OSError:
            if already_running(address):
                print("购票助手已经在运行，直接打开它的页面。")
                webbrowser.open(address)
                return
    else:
        sys.exit(f"{PORTS[0]}–{PORTS[-1]} 端口都被占用了，请关掉一些程序再试。")

    server.app = App(DATA_DIR)
    server.app.start()
    print(f"购票助手已启动：{address}\n使用期间请不要关闭这个窗口；按 Ctrl+C 退出。", flush=True)
    webbrowser.open(address)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n已退出。")


def already_running(address: str) -> bool:
    """占着端口的是不是另一个购票助手。重复启动会让查询频率翻倍，所以只留一个。"""
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(f"{address}api/ping", timeout=2) as response:
            return json.load(response).get("app") == APP_NAME
    except (OSError, ValueError, AttributeError):
        return False


if __name__ == "__main__":
    main()
