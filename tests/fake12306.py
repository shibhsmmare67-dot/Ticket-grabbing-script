"""模拟的 12306：按官网的真实数据格式回应，测试全程不访问真实站点。"""

from __future__ import annotations

import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

# 官网车站表的原始格式；万象那条多几个字段，真实数据里就有这种。
STATION_NAMES = (
    "var station_names ='@bjb|北京北|VAP|beijingbei|bjb|0|0357|北京|||"
    "@bji|北京|BJP|beijing|bj|2|0357|北京|||"
    "@bjn|北京南|VNP|beijingnan|bjn|3|0357|北京|||"
    "@bjx|北京西|BXP|beijingxi|bjx|4|0357|北京|||"
    "@sha|上海|SHH|shanghai|sh|20|0712|上海|||"
    "@shq|上海虹桥|AOH|shanghaihongqiao|shhq|22|0712|上海|||"
    "@wxi|万象|YTM|wanxiang|wx|28|9206|万象|lao|老挝|vientiane|"
    "@bji|宝鸡|BJY|baoji|bj|40|2901|宝鸡|||"
    "@cdd|成  都东|WEI|chengdudong|cdd||1707|成都|||"
    "@cdd|成都东|ICW|chengdudong|cdd|41|1707|成都|||';"
)
NAMES = {"BJP": "北京", "VNP": "北京南", "BXP": "北京西", "SHH": "上海", "AOH": "上海虹桥"}

# 各席别在余票数据里的位置，抄自官网脚本的字段顺序。
COLUMNS = {
    "商务座": 32, "特等座": 25, "一等座": 31, "二等座": 30, "软卧": 23, "动卧": 33,
    "硬卧": 28, "硬座": 29, "无座": 26,
}


def train_line(code, depart, arrive, duration, start="VNP", end="AOH",
               can_buy="Y", waitlist="1", button="预订", sale_time="", **seats):
    """拼一行官网格式的余票数据，seats 形如 二等座="有"。"""
    fields = [""] * 57
    fields[0] = "secret%2Bstring"
    fields[1] = button
    fields[2] = f"240000{code}0A"
    fields[3] = code
    fields[4], fields[5] = start, end
    fields[6], fields[7] = start, end
    fields[8], fields[9], fields[10] = depart, arrive, duration
    fields[11] = can_buy
    fields[37] = waitlist
    fields[55] = sale_time
    for seat, value in seats.items():
        fields[COLUMNS[seat]] = value
    return "|".join(fields)


class Fake12306:
    """mode：ok 正常 / busy 返回繁忙网页 / blocked 返回 403 / down 返回 502。"""

    def __init__(self):
        self.mode = "ok"
        self.query_path = "leftTicket/queryG"
        self.lines: dict[str, list[str]] = {}  # 乘车日期 → 余票数据
        self.requests: list[tuple[float, str, dict]] = []  # (时刻, 路径, 请求头)
        self.valid_session = "session-1"
        self._server = ThreadingHTTPServer(("127.0.0.1", 0), self._handler())
        self._server.daemon_threads = True
        self.url = f"http://127.0.0.1:{self._server.server_port}"
        threading.Thread(target=self._server.serve_forever, args=(0.02,), daemon=True).start()

    def close(self):
        self._server.shutdown()
        self._server.server_close()

    def paths(self):
        return [urlsplit(path).path for _, path, _ in self.requests]

    def respond(self, path, query, cookie):
        """返回 (状态码, 内容, 额外响应头)。"""
        if path == "/index/":
            return 200, '<script src="./script/core/common/station_name_v10149.js"></script>', {}
        if path == "/index/script/core/common/station_name_v10149.js":
            return 200, STATION_NAMES, {}
        if self.mode == "blocked":
            return 403, "Forbidden", {}
        if self.mode == "down":
            return 502, "Bad Gateway", {}
        if self.mode == "busy":
            return 200, "<html>网络可能存在问题，请您重试一下！</html>", {}
        if path == "/otn/leftTicket/init":
            page = f"<script> var CLeftTicketUrl = '{self.query_path}';</script>"
            return 200, page, {"Set-Cookie": f"JSESSIONID={self.valid_session}; Path=/otn"}
        if path.startswith("/otn/leftTicket/query"):
            if f"JSESSIONID={self.valid_session}" not in cookie:
                return 200, "<html>会话无效</html>", {}
            if path != f"/otn/{self.query_path}":
                moved = {"c_url": self.query_path, "c_name": "CLeftTicketUrl", "status": False}
                return 200, json.dumps(moved), {}
            day = query["leftTicketDTO.train_date"][0]
            data = {"result": self.lines.get(day, []), "flag": "1", "map": NAMES}
            reply = {"httpstatus": 200, "data": data, "messages": "", "status": True}
            return 200, json.dumps(reply), {}
        return 404, "", {}

    def _handler(self):
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                fake.requests.append((time.monotonic(), self.path, dict(self.headers)))
                url = urlsplit(self.path)
                status, body, headers = fake.respond(
                    url.path, parse_qs(url.query), self.headers.get("Cookie", "")
                )
                self.send_response(status)
                for name, value in headers.items():
                    self.send_header(name, value)
                self.end_headers()
                self.wfile.write(body.encode())

            def log_message(self, *args):
                pass

        return Handler
