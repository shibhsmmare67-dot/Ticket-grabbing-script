"""把真实的 App 和本地服务跑起来，接模拟的 12306。"""

import http.client
import json
import os
import queue
import tempfile
import threading
import time
import unittest
from datetime import timedelta
from pathlib import Path

from fake12306 import Fake12306, train_line
from ticket_helper.app import App
from ticket_helper.clock import Clock, at_beijing, beijing
from ticket_helper.railway import Railway
from ticket_helper.web import Server

BJP = {"code": "BJP", "name": "北京", "pinyin": "beijing"}
SHH = {"code": "SHH", "name": "上海", "pinyin": "shanghai"}


class 本地服务(unittest.TestCase):
    def setUp(self):
        self.fake = Fake12306()
        self.addCleanup(self.fake.close)
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.data = Path(folder.name)
        self.opened = queue.Queue()
        self.today = beijing(time.time()).date()
        # 固定从中午 12 点走起，免得半夜跑测试时碰上“夜间维护不查询”。
        self.offset = at_beijing(self.today.isoformat(), "12:00") - time.time()
        self.app = self.new_app()
        self.server = Server(0, self.app)
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        threading.Thread(target=self.server.serve_forever, args=(0.02,), daemon=True).start()
        self.host = f"127.0.0.1:{self.server.server_port}"

    def new_app(self):
        clock = Clock()
        clock.offset = self.offset
        app = App(self.data, Railway(self.fake.url, self.fake.url, min_gap=0), clock, self.opened.put)
        app.load_stations()
        return app

    def day(self, ahead):
        return (self.today + timedelta(days=ahead)).isoformat()

    def trip(self, **changes):
        return {"from": BJP, "to": SHH, "dates": [self.day(3)], "seats": ["二等座"], **changes}

    def request(self, method, path, body=None, **headers):
        connection = http.client.HTTPConnection(self.host, timeout=5)
        self.addCleanup(connection.close)
        if method == "POST":
            headers.setdefault("Content-Type", "application/json")
        connection.request(method, path, json.dumps(body or {}) if method == "POST" else None, headers)
        response = connection.getresponse()
        return response.status, response.read().decode(), response.headers

    def post(self, path, body=None):
        status, text, _ = self.request("POST", path, body)
        return status, json.loads(text)

    def events(self):
        """连上事件流，返回逐条产出 (事件名, 数据) 的迭代器。返回时已经连上，之后的通知不会漏。"""
        connection = http.client.HTTPConnection(self.host, timeout=5)
        self.addCleanup(connection.close)
        connection.request("GET", "/api/events")
        response = connection.getresponse()

        def read():
            while line := response.readline().decode().strip() or response.readline().decode().strip():
                if line.startswith("event: "):
                    yield line[7:], json.loads(response.readline().decode()[6:])

        return read()

    # ---- 安全 ----

    def test_只监听本机(self):
        self.assertEqual(self.server.server_address[0], "127.0.0.1")

    def test_挡掉其他网站的请求(self):
        port = self.server.server_port
        for method, path, headers in [
            ("GET", "/", {"Host": "evil.com"}),
            ("GET", "/api/events", {"Host": f"evil.com:{port}"}),
            ("GET", "/api/stations?q=bj", {"Origin": "https://evil.com"}),
            ("POST", "/api/stop", {"Origin": "https://evil.com"}),
            ("POST", "/api/stop", {"Origin": "null"}),
            ("POST", "/api/stop", {"Content-Type": "text/plain"}),
        ]:
            with self.subTest(method=method, path=path, headers=headers):
                self.assertEqual(self.request(method, path, **headers)[0], 403)
        self.assertEqual(self.request("POST", "/api/stop", Origin=f"http://{self.host}")[0], 200)

    def test_读不到程序目录里的其他文件(self):
        for path in ("/../data/config.json", "/%2e%2e/data/config.json", "/config.json", "/app.py"):
            self.assertEqual(self.request("GET", path)[0], 404)

    def test_页面有内容安全策略(self):
        status, body, headers = self.request("GET", "/")
        self.assertEqual(status, 200)
        self.assertIn("购票助手", body)
        self.assertIn("default-src 'none'", headers["Content-Security-Policy"])

    @unittest.skipIf(os.name == "nt", "Windows 没有这种文件权限")
    def test_配置文件只有本人能读(self):
        self.post("/api/settings", {"bark": "KEY"})
        self.assertEqual((self.data / "config.json").stat().st_mode & 0o777, 0o600)

    # ---- 功能 ----

    def test_填错时返回原因(self):
        self.assertEqual(self.post("/api/start", self.trip(seats=[])), (400, {"error": "请至少选择一种席别"}))
        self.assertEqual(self.post("/api/remind-sale", {"date": self.day(3)})[0], 400)
        self.assertEqual(self.request("POST", "/api/nothing")[0], 404)

    def test_其他开售只接受网页链接(self):
        event = {"title": "演出", "when": "2099-01-01T12:00"}
        for url in ("file://host/etc/passwd", "ftp://example.com/x", "javascript:alert(1)", "https://"):
            with self.subTest(url):
                self.assertEqual(self.post("/api/remind-other", {**event, "url": url})[0], 400)
        for url in ("https://example.com/show", ""):
            self.assertEqual(self.post("/api/remind-other", {**event, "url": url})[0], 200)

    def test_从开始监控到打开官网(self):
        day = self.day(3)
        self.fake.lines[day] = [train_line("G101", "06:20", "11:58", "05:38", 二等座="有")]
        events = self.events()
        self.assertEqual(next(events)[0], "state")
        self.assertEqual(self.post("/api/start", self.trip())[0], 200)
        notice = next(data for name, data in events if name == "notice")
        self.assertEqual(notice["kind"], "hit")
        self.assertIn("G101", notice["title"])
        self.assertIn(f"date={day}", self.opened.get(timeout=5))
        self.post("/api/stop")
        self.assertEqual(self.app.state()["monitor"]["phase"], "idle")

    def test_关掉自动打开就不打开(self):
        self.fake.lines[self.day(3)] = [train_line("G101", "06:20", "11:58", "05:38", 二等座="有")]
        self.post("/api/settings", {"auto_open": False})
        events = self.events()
        self.post("/api/start", self.trip())
        next(data for name, data in events if name == "notice")
        with self.assertRaises(queue.Empty):
            self.opened.get(timeout=0.2)

    def test_重启后保留行程_设置和提醒(self):
        later = self.day(30)
        self.post("/api/trip", self.trip(dates=[later], sale_time="14:30"))
        self.post("/api/settings", {"bark": " KEY ", "auto_open": True})
        self.assertEqual(self.post("/api/remind-sale", {"date": later})[0], 200)
        state = self.new_app().state()
        self.assertEqual((state["trip"]["dates"], state["settings"]["bark"]), ([later], "KEY"))
        reminder, = state["reminders"]
        plan, = state["plan"]
        self.assertEqual(reminder["title"], f"北京 → 上海 {plan['label']} 车票")
        self.assertEqual((reminder["id"], reminder["at"]), (plan["reminder_id"], plan["opens_at"]))
        self.post("/api/forget", {"id": reminder["id"]})
        self.assertEqual(self.new_app().state()["reminders"], [])

    def test_被拒绝后重启程序也要等(self):
        self.fake.mode = "blocked"
        events = self.events()
        self.post("/api/start", self.trip())
        notice = next(data for name, data in events if name == "notice")
        self.assertEqual(notice["kind"], "warning")
        deadline = time.time() + 5
        while json.loads((self.data / "config.json").read_text(encoding="utf-8"))["refused_at"] == 0:
            self.assertLess(time.time(), deadline)
            time.sleep(0.01)
        with self.assertRaisesRegex(ValueError, "请过 30 分钟再试"):
            self.new_app().start_monitor(self.trip())

    def test_改了条件会提示(self):
        self.post("/api/start", self.trip())
        self.assertFalse(self.app.state()["monitor"]["outdated"])
        self.post("/api/trip", self.trip(people=2))
        self.assertTrue(self.app.state()["monitor"]["outdated"])

    def test_退票日期只列将来的(self):
        self.post("/api/trip", self.trip(dates=[self.day(2)]))
        plan, = self.app.state()["plan"]
        self.assertEqual(len(plan["refund_days"]), 2)  # 48 小时和 24 小时；8 天前的已经过去

    def test_车站表用缓存_下载失败也能用旧的(self):
        before = len(self.fake.requests)
        self.assertGreater(self.new_app().state()["stations"]["count"], 0)
        self.assertEqual(len(self.fake.requests), before)
        old = time.time() - 30 * 86400
        os.utime(self.data / "stations.json", (old, old))
        app = App(self.data, Railway("http://127.0.0.1:9", "http://127.0.0.1:9", min_gap=0), Clock())
        app.load_stations()
        self.assertGreater(app.state()["stations"]["count"], 0)

    def test_配置文件坏了也能启动(self):
        (self.data / "config.json").write_text("{坏的", encoding="utf-8")
        self.assertEqual(self.new_app().state()["trip"]["dates"], [])


if __name__ == "__main__":
    unittest.main()
