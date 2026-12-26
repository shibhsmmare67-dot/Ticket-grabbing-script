"""北京时间、起售日计算和网络校时。"""

from __future__ import annotations

import re
import socket
import struct
import time
from datetime import date, datetime, time as clock_time, timedelta, timezone

BEIJING = timezone(timedelta(hours=8))

# 12306 的预售期，含乘车当天：2 月 5 日的票在 1 月 22 日起售。
PRESALE_DAYS = 15

# 12306 夜间维护，这段时间买不了票。各公开来源的说法不一，但都覆盖了 1 点到 5 点。
MAINTENANCE = (1, 5)

NTP_SERVERS = ("ntp.aliyun.com", "ntp.tencent.com", "ntp.ntsc.ac.cn")
NTP_EPOCH = 2208988800  # 1900-01-01 到 1970-01-01 的秒数


def beijing(timestamp: float) -> datetime:
    return datetime.fromtimestamp(timestamp, BEIJING)


def day_label(day: str) -> str:
    """'2027-02-05' → '2月5日 周五'"""
    d = date.fromisoformat(day)
    return f"{d.month}月{d.day}日 周{'一二三四五六日'[d.weekday()]}"


def valid_day(text: object) -> bool:
    try:
        return date.fromisoformat(str(text)).isoformat() == text
    except ValueError:
        return False


def valid_time(text: object) -> bool:
    return bool(re.fullmatch(r"([01]\d|2[0-3]):[0-5]\d", str(text)))


def sale_day(travel_day: str) -> str:
    """乘车日期对应的起售日期。"""
    return (date.fromisoformat(travel_day) - timedelta(days=PRESALE_DAYS - 1)).isoformat()


def sale_opens(travel_day: str, sale_time: str) -> float:
    """乘车日期的车票在哪一刻起售。"""
    return at_beijing(sale_day(travel_day), sale_time)


def at_beijing(day: str, hhmm: str) -> float:
    moment = datetime.combine(date.fromisoformat(day), clock_time.fromisoformat(hhmm), BEIJING)
    return moment.timestamp()


def maintenance_ends(timestamp: float) -> float | None:
    """正处于夜间维护时，返回维护结束的时刻；否则返回 None。"""
    now = beijing(timestamp)
    start, end = MAINTENANCE
    if not start <= now.hour < end:
        return None
    return now.replace(hour=end, minute=0, second=0, microsecond=0).timestamp()


def ntp_offset(host: str, port: int = 123, timeout: float = 2.0) -> float:
    """向 NTP 服务器问一次时间，返回本机时钟慢了多少秒（快了为负）。"""
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.settimeout(timeout)
        sock.connect((host, port))
        sent = time.time()
        sock.send(b"\x23" + bytes(47))  # NTPv4，客户端模式
        reply = sock.recv(256)
        received = time.time()
    if len(reply) < 48 or reply[0] & 7 != 4 or not 1 <= reply[1] <= 15:
        raise ValueError("NTP 服务器的回复无效")

    def timestamp(start: int) -> float:
        seconds, fraction = struct.unpack("!II", reply[start : start + 8])
        return seconds - NTP_EPOCH + fraction / 2**32

    arrived, replied = timestamp(32), timestamp(40)
    return ((arrived - sent) + (replied - received)) / 2


class Clock:
    """校准过的时钟。没连上 NTP 服务器时就用本机时间。"""

    def __init__(self) -> None:
        self.offset = 0.0
        self.source = ""

    def now(self) -> float:
        return time.time() + self.offset

    def sync(self) -> bool:
        for host in NTP_SERVERS:
            try:
                self.offset = ntp_offset(host)
            except (OSError, ValueError):
                continue
            self.source = host
            return True
        return False

    def wait_to_sync(self, seconds: float) -> None:
        """等这么久再校时；系统时间跳变（电脑刚从休眠醒来，或时间被改动）时提前返回。"""
        wall, steady = time.time(), time.monotonic()
        while (passed := time.monotonic() - steady) < seconds:
            if abs(time.time() - wall - passed) > 0.2:
                return
            time.sleep(1)
