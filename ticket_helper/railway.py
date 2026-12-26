"""12306 余票查询（只读）。

走的是官网查询页自己用的公开接口：先打开查询页拿到会话和查询地址，再查余票。
不登录、不下单、不伪装成浏览器。12306 明确拒绝时抛出 Refused，由调用方停下来。
"""

from __future__ import annotations

import html
import http.client
import json
import re
import ssl
import threading
import time
import urllib.error
import urllib.request
from dataclasses import dataclass
from urllib.parse import quote, urlencode

KYFW = "https://kyfw.12306.cn"
WWW = "https://www.12306.cn"
USER_AGENT = "ticket-helper/1.0 (personal, low-frequency)"

# 任意两次请求之间至少间隔的秒数。
MIN_GAP = 3.0

# 席别 → 返回数据里的字段下标。官网合并显示的席别，取第一个有值的。
SEATS = {
    "商务座/特等座": (32, 25),
    "优选一等座": (20,),
    "一等座": (31,),
    "二等座": (30,),
    "高级软卧": (21,),
    "软卧/动卧": (23, 33),
    "硬卧": (28,),
    "软座": (24,),
    "硬座": (29,),
    "无座": (26,),
}

KINDS = {"G": "高铁/城际", "D": "动车", "Z": "直达", "T": "特快", "K": "快速", "O": "其他"}


class Refused(Exception):
    """12306 明确拒绝了查询。调用方必须停下，不能重试。"""


class Unavailable(Exception):
    """暂时查不了：断网、超时或 12306 繁忙。可以隔一段时间再试。"""


@dataclass(frozen=True)
class Station:
    name: str
    code: str
    pinyin: str
    abbr: str
    city: str


@dataclass(frozen=True)
class Train:
    date: str
    code: str
    from_code: str
    from_name: str
    to_code: str
    to_name: str
    depart: str
    arrive: str
    duration: str
    seats: dict  # 席别 → "有" / 张数 / "无"；这趟车没有的席别不列出
    bookable: bool  # 官网此刻能不能点“预订”
    waitlist: bool  # 是否支持候补
    note: str  # 官网按钮上的说明，如“1月22日14点30分起售”
    sale_time: str  # 起售时刻，如 "14:30"；官网没给就是空


def parse_stations(text: str) -> list[Station]:
    """解析官网车站表：'@bjb|北京北|VAP|beijingbei|bjb|0|0357|北京|||@…'"""
    stations = []
    for entry in text.split("@")[1:]:
        fields = entry.split("|")
        if len(fields) < 5:
            continue
        name = re.sub(r"\s+", "", fields[1])
        city = fields[7] if len(fields) > 7 and fields[7] else name
        stations.append(Station(name, fields[2], fields[3], fields[4], city))
    return stations


def search_stations(stations: list[Station], text: str, limit: int = 10) -> list[Station]:
    """按站名、全拼或拼音首字母找车站，最像的排前面。"""
    text = text.strip().lower().removesuffix("站")
    if not text:
        return []

    def rank(station: Station) -> int:
        if station.name == text:
            return 0
        if text in (station.abbr, station.pinyin):
            return 1
        if station.name.startswith(text):
            return 2
        if station.pinyin.startswith(text) or station.abbr.startswith(text):
            return 3
        return 4 if text in station.name else 5

    # sorted 是稳定排序：同等匹配保持官网顺序，大站本来就在前面。
    ranked = sorted((s for s in stations if rank(s) < 5), key=rank)
    return ranked[:limit]


def parse_trains(data: dict, date: str) -> list[Train]:
    """解析余票接口的 data 字段；每趟车是一行用 | 分隔的文本。"""
    names = data.get("map") or {}
    trains = []
    for line in data.get("result") or []:
        f = line.split("|")
        if len(f) < 38:
            raise Unavailable("12306 的数据格式变了，需要更新本工具")
        seats = {}
        for seat, columns in SEATS.items():
            value = next((f[i] for i in columns if f[i] not in ("", "--")), "")
            if value:
                seats[seat] = value
        sale = re.fullmatch(r"\d{8}([01]\d|2[0-3])([0-5]\d)", f[55]) if len(f) > 55 else None
        trains.append(
            Train(
                date=date,
                code=f[3],
                from_code=f[6],
                from_name=names.get(f[6], f[6]),
                to_code=f[7],
                to_name=names.get(f[7], f[7]),
                depart=f[8],
                arrive=f[9],
                duration=f[10],
                seats=seats,
                bookable=f[11] == "Y",
                waitlist=f[37] == "1",
                note=html.unescape(re.sub(r"<[^>]*>", "", f[1])).strip(),
                sale_time=f"{sale[1]}:{sale[2]}" if sale else "",
            )
        )
    return trains


def enough(value: str, people: int) -> bool:
    """余票够不够 people 个人。官网余票充足时显示“有”，紧张时显示具体张数。"""
    return value == "有" or (value.isdigit() and int(value) >= people)


def kind_of(code: str) -> str:
    """车次 → KINDS 的键。C 字头城际和 G 字头高铁算一类，纯数字等归“其他”。"""
    letter = code[:1].replace("C", "G")
    return letter if letter in KINDS else "O"


def official_url(origin: Station, dest: Station, date: str) -> str:
    """官网查询页的直达链接，出发地、目的地和日期已填好。"""
    return (
        f"{KYFW}/otn/leftTicket/init?linktypeid=dc"
        f"&fs={quote(origin.name)},{origin.code}&ts={quote(dest.name)},{dest.code}"
        f"&date={date}&flag=N,N,Y"
    )


class Railway:
    """12306 公开查询的客户端。所有请求排队执行，并强制限速。"""

    def __init__(self, kyfw: str = KYFW, www: str = WWW, min_gap: float = MIN_GAP):
        self._kyfw = kyfw
        self._www = www
        self._min_gap = min_gap
        self._lock = threading.RLock()
        self._free_at = 0.0
        self._path = ""  # 余票查询地址，官网不定期更换，从查询页里读
        self._opener = urllib.request.build_opener()

    def stations(self) -> list[Station]:
        with self._lock:
            home = self._get(f"{self._www}/index/")
            found = re.search(r"/script/core/common/station_name[\w.-]*\.js", home)
            if found:
                url = f"{self._www}/index{found[0]}"
            else:
                url = f"{self._kyfw}/otn/resources/js/framework/station_name.js"
            stations = parse_stations(self._get(url))
        if not stations:
            raise Unavailable("没有从 12306 读到车站表，可能正忙")
        return stations

    def trains(self, origin: Station, dest: Station, date: str) -> list[Train]:
        with self._lock:
            try:
                return parse_trains(self._fetch(origin, dest, date), date)
            except Unavailable:
                self._path = ""  # 下次从重新打开查询页开始
                raise

    def _fetch(self, origin: Station, dest: Station, date: str) -> dict:
        if not self._path:
            self._open_query_page()
        payload = self._query(origin, dest, date)
        if payload is None:  # 会话过期时官网回的是网页，重开一次查询页
            self._open_query_page()
            payload = self._query(origin, dest, date)
        elif re.fullmatch(r"leftTicket/\w+", str(payload.get("c_url") or "")):
            self._path = payload["c_url"]  # 官网换了查询地址
            payload = self._query(origin, dest, date)
        if payload is None:
            raise Unavailable("12306 没有返回余票数据，可能正忙")
        data = payload.get("data")
        if not isinstance(data, dict) or "result" not in data:
            messages = payload.get("messages") or "12306 没有返回余票数据"
            raise Unavailable(messages if isinstance(messages, str) else str(messages[0]))
        return data

    def _open_query_page(self) -> None:
        self._path = ""
        self._opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor())
        page = self._get(f"{self._kyfw}/otn/leftTicket/init?linktypeid=dc")
        found = re.search(r"CLeftTicketUrl\s*=\s*'(leftTicket/\w+)'", page)
        if not found:
            raise Unavailable("12306 查询页没有正常打开，可能正忙")
        self._path = found[1]

    def _query(self, origin: Station, dest: Station, date: str) -> dict | None:
        params = urlencode(
            {
                "leftTicketDTO.train_date": date,
                "leftTicketDTO.from_station": origin.code,
                "leftTicketDTO.to_station": dest.code,
                "purpose_codes": "ADULT",
            }
        )
        try:
            payload = json.loads(self._get(f"{self._kyfw}/otn/{self._path}?{params}"))
        except ValueError:
            return None
        return payload if isinstance(payload, dict) else None

    def _get(self, url: str) -> str:
        time.sleep(max(0.0, self._free_at - time.monotonic()))
        request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        try:
            with self._opener.open(request, timeout=10) as response:
                return response.read().decode("utf-8-sig", "replace")
        except urllib.error.HTTPError as error:
            if 400 <= error.code < 500 and error.code not in (404, 408):
                raise Refused(f"12306 拒绝了查询（HTTP {error.code}）") from error
            raise Unavailable(f"12306 暂时不可用（HTTP {error.code}）") from error
        except (OSError, http.client.HTTPException) as error:
            reason = getattr(error, "reason", error)
            if isinstance(reason, ssl.SSLCertVerificationError):
                raise Unavailable(
                    "证书校验失败。macOS 请先运行“应用程序/Python 3.x/Install Certificates.command”"
                ) from error
            raise Unavailable(f"连不上 12306，请检查网络（{reason}）") from error
        finally:
            self._free_at = time.monotonic() + self._min_gap
