"""余票监控：定时查询，出现符合条件的票就通知。

为了账号和网络安全，下面几条写死在代码里：
- 同一天的余票查到一次后，至少隔 MIN_INTERVAL 秒才再查，反复点“开始”也一样；
- 12306 明确拒绝时立刻停止，不换身份、不重试，COOLDOWN 秒内也不能再开始；
- 查询失败后间隔逐次翻倍，最长 MAX_BACKOFF 秒；
- 夜间维护时段和还没起售的日期不查询。
"""

from __future__ import annotations

import math
import re
import threading
import traceback
from dataclasses import asdict, dataclass
from datetime import date

from .clock import beijing, day_label, maintenance_ends, sale_opens
from .railway import KINDS, SEATS, Refused, Station, Train, Unavailable
from .railway import enough, kind_of, official_url

MIN_INTERVAL = 60
MAX_BACKOFF = 900
COOLDOWN = 1800
MAX_DATES = 5
MAX_PEOPLE = 5

# 没填起售时刻时，起售当天从维护结束后开始查。
DEFAULT_SALE_TIME = "05:00"

WAITLIST_ADVICE = "建议现在就去铁路12306 App 提交候补：提交越早、选的车次和日期越多，兑现机会越大。"


@dataclass(frozen=True)
class Watch:
    """一次监控的条件。"""

    origin: Station
    dest: Station
    dates: tuple
    seats: tuple
    kinds: tuple
    codes: tuple
    earliest: str
    latest: str
    people: int
    same_city: bool
    sale_time: str
    interval: int


def parse_watch(trip: dict, stations: dict[str, Station], today: str) -> Watch:
    """把界面填的行程变成监控条件；填得不对就抛 ValueError，内容直接给用户看。"""
    origin = stations.get((trip.get("from") or {}).get("code"))
    dest = stations.get((trip.get("to") or {}).get("code"))
    if not origin or not dest:
        raise ValueError("请从列表里选择出发站和到达站")
    if origin == dest:
        raise ValueError("出发站和到达站不能相同")

    dates = sorted({d for d in trip.get("dates") or [] if valid_day(d) and d >= today})
    if not dates:
        raise ValueError("请至少添加一个今天或以后的乘车日期")
    if len(dates) > MAX_DATES:
        raise ValueError(f"乘车日期最多 {MAX_DATES} 个")

    seats = tuple(seat for seat in SEATS if seat in (trip.get("seats") or []))
    if not seats:
        raise ValueError("请至少选择一种席别")

    earliest = trip.get("earliest") or "00:00"
    latest = trip.get("latest") or "23:59"
    if not valid_time(earliest) or not valid_time(latest) or earliest > latest:
        raise ValueError("出发时间段填得不对，开始时间要早于结束时间")

    sale_time = trip.get("sale_time") or ""
    if sale_time and not valid_time(sale_time):
        raise ValueError("起售时刻要写成 14:30 这样的格式")

    return Watch(
        origin=origin,
        dest=dest,
        dates=tuple(dates),
        seats=seats,
        kinds=tuple(kind for kind in KINDS if kind in (trip.get("kinds") or [])),
        codes=tuple(re.findall(r"[A-Z]?\d+", str(trip.get("codes") or "").upper())),
        earliest=earliest,
        latest=latest,
        people=min(max(whole(trip.get("people"), 1), 1), MAX_PEOPLE),
        same_city=bool(trip.get("same_city", True)),
        sale_time=sale_time,
        interval=max(whole(trip.get("interval"), MIN_INTERVAL), MIN_INTERVAL),
    )


def valid_day(text: object) -> bool:
    try:
        return date.fromisoformat(str(text)).isoformat() == text
    except ValueError:
        return False


def valid_time(text: object) -> bool:
    return bool(re.fullmatch(r"([01]\d|2[0-3]):[0-5]\d", str(text)))


def whole(value: object, default: int) -> int:
    return int(value) if str(value).isdecimal() else default


def fits(train: Train, watch: Watch) -> bool:
    """这趟车是不是用户想坐的，先不管有没有票。"""
    if not watch.same_city:
        if (train.from_code, train.to_code) != (watch.origin.code, watch.dest.code):
            return False
    if train.seats and not any(seat in train.seats for seat in watch.seats):
        return False
    if watch.codes:  # 指定了车次，就不再看车型和时间段
        return train.code in watch.codes
    if watch.kinds and kind_of(train.code) not in watch.kinds:
        return False
    return watch.earliest <= train.depart <= watch.latest


def buyable(train: Train, watch: Watch) -> list[str]:
    """这趟车现在能买到的、用户想要的席别。"""
    if not train.bookable or not fits(train, watch):
        return []
    return [seat for seat in watch.seats if enough(train.seats.get(seat, ""), watch.people)]


class Monitor:
    """在后台线程里循环查询。on_notice(kind, title, body, url) 发通知，on_change() 刷新界面。"""

    def __init__(self, railway, clock, on_notice, on_change, wait=threading.Event.wait):
        self._railway = railway
        self._clock = clock
        self._notice = on_notice
        self._change = on_change
        self._wait = wait
        self._lock = threading.Lock()
        self._stop = threading.Event()  # 每次监控各用一个，旧线程据此知道自己该退出
        self._status = {"phase": "idle", "message": "", "next_at": None}
        self._boards: dict[str, dict] = {}
        self._querying = threading.Lock()  # 一次只查一个日期；换条件重新开始时，先等旧的查完
        self._recent: dict[tuple, tuple] = {}  # （出发站，到达站，日期）→（查询时刻，车次）
        self.refused_at = 0.0  # 上次被 12306 拒绝的时刻

    def start(self, watch: Watch) -> None:
        left = self.refused_at + COOLDOWN - self._clock.now()
        if left > 0:
            raise ValueError(
                f"12306 刚拒绝过查询，为安全起见请过 {math.ceil(left / 60)} 分钟再试。"
                "现在请直接用铁路12306 App 购票或候补"
            )
        with self._lock:
            self._stop.set()
            self._stop = stop = threading.Event()
            self._boards = {}
            self._status = {"phase": "running", "message": "正在查询", "next_at": None}
        self._change()
        threading.Thread(target=self._run_safely, args=(watch, stop), daemon=True).start()

    def stop(self) -> None:
        with self._lock:
            self._stop.set()
            self._status = {"phase": "idle", "message": "", "next_at": None}
        self._change()

    def snapshot(self) -> dict:
        with self._lock:
            return {**self._status, "boards": [self._boards[day] for day in sorted(self._boards)]}

    def _set(self, stop: threading.Event, phase: str, message: str = "", next_at=None) -> None:
        with self._lock:
            if stop.is_set():  # 已停止，或已被新的监控取代
                return
            self._status = {"phase": phase, "message": message, "next_at": next_at}
        self._change()

    def _run_safely(self, watch: Watch, stop: threading.Event) -> None:
        """出了没料到的错也要告诉用户，不能让界面一直显示“监控中”。"""
        try:
            self._run(watch, stop)
        except Exception as error:
            traceback.print_exc()
            message = f"程序出错，监控已停止（{error!r}）"
            self._set(stop, "stopped", message)
            self._warn(stop, "监控已停止", message)

    def _run(self, watch: Watch, stop: threading.Event) -> None:
        known: dict[str, set] = {}  # 乘车日期 → 上一轮能买的（车次，席别）
        sold_out: list[str] = []  # 第一次查就没票、还没建议候补的日期
        failures = 0
        while not stop.is_set():
            now = self._clock.now()
            today = beijing(now).date().isoformat()
            opens = {
                day: sale_opens(day, watch.sale_time or DEFAULT_SALE_TIME)
                for day in watch.dates
                if day >= today
            }
            on_sale = [day for day, moment in opens.items() if moment <= now]
            upcoming = min((moment for moment in opens.values() if moment > now), default=None)

            if not opens:
                self._set(stop, "stopped", "乘车日期都已过去，监控结束")
                return
            next_at = maintenance_ends(now)
            if next_at:
                self._set(stop, "resting", "12306 夜间维护，5 点后继续", next_at)
            elif not on_sale:
                next_at = upcoming
                self._set(stop, "waiting", "还没起售，到点自动开始查询", next_at)
            else:
                try:
                    for day in on_sale:
                        first_time = day not in known
                        if self._check(watch, day, known, stop) and first_time:
                            sold_out.append(day_label(day))
                except Refused as error:
                    self.refused_at = self._clock.now()
                    message = f"{error}，监控已停止。请改用铁路12306 App 购票或候补"
                    self._set(stop, "stopped", message)
                    self._warn(stop, "监控已停止", message)
                    return
                except Unavailable as error:
                    failures += 1
                    next_at = self._clock.now() + min(watch.interval * 2**failures, MAX_BACKOFF)
                    self._set(stop, "retrying", str(error), next_at)
                    if failures == 3:
                        self._warn(stop, "连续 3 次查询失败", f"{error}。会继续降低频率重试")
                else:
                    failures = 0
                    if sold_out and not stop.is_set():
                        self._notice("tip", f"{'、'.join(sold_out)} 符合条件的车次都没票", WAITLIST_ADVICE, "")
                        sold_out.clear()
                    next_at = self._clock.now() + watch.interval
                    if upcoming:
                        next_at = min(next_at, upcoming)
                    self._set(stop, "running", "", next_at)

            # 分段等待：电脑休眠醒来后马上接着走；系统时间被往回调时也重新计算，不会一直干等。
            longest = next_at - self._clock.now()
            while not stop.is_set() and 0 < (left := next_at - self._clock.now()) <= longest:
                self._wait(stop, min(left, 30))

    def _check(self, watch: Watch, day: str, known: dict, stop: threading.Event) -> bool:
        """查一个日期，更新看板；有新出现的票就通知。返回是否全部无票、但可以候补。"""
        with self._querying:
            if stop.is_set():  # 排队时已经被停止
                return False
            checked_at, trains = self._trains(watch, day)
        url = official_url(watch.origin, watch.dest, day)
        rows = [
            {**asdict(t), "fits": fits(t, watch), "buyable": buyable(t, watch)} for t in trains
        ]
        with self._lock:
            if stop.is_set():
                return False
            self._boards[day] = {
                "date": day,
                "label": day_label(day),
                "url": url,
                "checked_at": checked_at,
                "seats": list(watch.seats),
                "rows": rows,
            }
        self._change()

        wanted = [row for row in rows if row["fits"]]
        current = {(row["code"], seat) for row in wanted for seat in row["buyable"]}
        fresh = current - known.get(day, set())
        known[day] = current
        if fresh:
            lines = [
                f"{row['code']} {row['from_name']} {row['depart']} → {row['to_name']} {row['arrive']}  "
                + "、".join(f"{seat} {tickets(row['seats'][seat])}" for seat in row["buyable"])
                for row in wanted
                if any((row["code"], seat) in fresh for seat in row["buyable"])
            ]
            codes = [line.split()[0] for line in lines]
            title = f"有票：{day_label(day)} {'、'.join(codes[:3])}"
            if len(codes) > 3:
                title += f" 等 {len(codes)} 趟"
            self._notice("hit", title, "\n".join(lines[:8]), url)
        return not current and any(row["waitlist"] for row in wanted)

    def _trains(self, watch: Watch, day: str) -> tuple[float, list[Train]]:
        """返回（查询时刻，车次）。MIN_INTERVAL 秒内查到过的，直接用上次的结果。"""
        key = (watch.origin.code, watch.dest.code, day)
        checked_at, trains = self._recent.get(key, (0.0, []))
        if not 0 <= self._clock.now() - checked_at < MIN_INTERVAL:
            trains = self._railway.trains(watch.origin, watch.dest, day)
            checked_at = self._clock.now()
            self._recent[key] = checked_at, trains
        return checked_at, trains

    def _warn(self, stop: threading.Event, title: str, body: str) -> None:
        if not stop.is_set():
            self._notice("warning", title, body, "")


def tickets(value: str) -> str:
    return f"{value} 张" if value.isdigit() else value
