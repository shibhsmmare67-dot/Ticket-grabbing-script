"""把各部分接起来：保存行程和设置、分发通知、给界面提供状态。"""

from __future__ import annotations

import json
import os
import queue
import threading
import time
import webbrowser
from collections import deque
from dataclasses import asdict, replace
from datetime import date, timedelta
from pathlib import Path

from .clock import PRESALE_DAYS, Clock, beijing, day_label, sale_day, sale_opens, valid_day, valid_time
from .monitor import MAX_DATES, MAX_PEOPLE, Monitor, parse_watch
from .notify import CHANNELS, PushFailed, push, targets
from .railway import KINDS, SEATS, Railway, Refused, Station, Unavailable
from .railway import official_url, search_stations
from .reminders import Reminder, Reminders
from .sales import CHECKLIST, PLACES, PLATFORMS, message, parse_event, read_link

DEFAULT_TRIP = {
    "from": None,
    "to": None,
    "dates": [],
    "seats": ["一等座", "二等座"],
    "kinds": [],
    "codes": "",
    "earliest": "00:00",
    "latest": "23:59",
    "people": 1,
    "same_city": True,
    "sale_time": "",
    "interval": 60,
}
DEFAULT_SETTINGS = {**dict.fromkeys(CHANNELS, ""), "auto_open": True}

STATIONS_MAX_AGE = 7 * 86400
SYNC_EVERY = 600
REOPEN_AFTER = 600  # 同一个官方页面，10 分钟内不重复打开


class Bus:
    """把事件发给所有打开着的界面。"""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._queues: set[queue.Queue] = set()

    def subscribe(self) -> queue.Queue:
        inbox: queue.Queue = queue.Queue(maxsize=200)
        with self._lock:
            self._queues.add(inbox)
        return inbox

    def unsubscribe(self, inbox: queue.Queue) -> None:
        with self._lock:
            self._queues.discard(inbox)

    def send(self, event: str, data: dict) -> None:
        with self._lock:
            for inbox in self._queues:
                try:
                    inbox.put_nowait((event, data))
                except queue.Full:
                    pass  # 页面卡住了；它恢复后会收到更新的状态


class App:
    def __init__(self, data_dir: Path, railway=None, clock=None, open_page=webbrowser.open):
        self._config_file = data_dir / "config.json"
        self._stations_file = data_dir / "stations.json"
        data_dir.mkdir(parents=True, exist_ok=True)

        self._lock = threading.RLock()
        self._open_page = open_page
        self._opened: dict[str, float] = {}
        self._log: deque = deque(maxlen=50)
        self._stations: list[Station] = []
        self._by_code: dict[str, Station] = {}
        self._stations_error = ""
        self._watching: dict | None = None  # 正在监控的行程，用来提示“条件已修改”

        config = read_json(self._config_file) or {}
        self._trip = {**DEFAULT_TRIP, **config.get("trip", {})}
        self._settings = {**DEFAULT_SETTINGS, **config.get("settings", {})}

        self.bus = Bus()
        self.clock = clock or Clock()
        self.railway = railway or Railway()
        self.monitor = Monitor(self.railway, self.clock, self.notice, self.refresh)
        self.monitor.refused_at = config.get("refused_at", 0.0)
        self.reminders = Reminders(self.clock, self._on_reminder)
        for saved in config.get("reminders", []):
            try:
                self.reminders.add(restore(saved))
            except (KeyError, TypeError, ValueError):
                pass  # 已经过期

    def start(self) -> None:
        self.reminders.start()
        threading.Thread(target=self._keep_time, daemon=True).start()
        threading.Thread(target=self.load_stations, daemon=True).start()

    # ---- 界面调用的操作；输入有问题时抛 ValueError ----

    def search(self, text: str) -> list[dict]:
        return [asdict(station) for station in search_stations(self._stations, text)]

    def save_trip(self, trip: dict) -> None:
        with self._lock:
            self._trip = {key: trip.get(key, default) for key, default in DEFAULT_TRIP.items()}
            self._save()
        self.refresh()

    def start_monitor(self, trip: dict) -> None:
        self.save_trip(trip)
        self.monitor.start(parse_watch(self._trip, self._by_code, self._today()))
        self._watching = self._trip
        self.refresh()

    def stop_monitor(self) -> None:
        self._watching = None
        self.monitor.stop()

    def remind_sale(self, day: str) -> None:
        """给行程里的某个乘车日期设起售提醒。"""
        row = next((row for row in self._plan() if row["date"] == day), None)
        if not row or not row["opens_at"]:
            raise ValueError("请先选好车站和日期，并填上起售时刻")
        self.reminders.add(Reminder(row["title"], row["opens_at"], "rail", [row["url"]], "铁路12306 App"))
        self._save()
        self.refresh()

    def remind_event(self, event: dict) -> None:
        """给演出、景点设开售提醒。event["replaces"] 是正在修改的那条提醒的 id。"""
        reminder = parse_event(event, self.clock.now())
        old = self.reminders.get(event.get("replaces") or reminder.id)
        self.reminders.add(replace(reminder, ready=old.ready) if old else reminder)
        if old and old.id != reminder.id:
            self.reminders.remove(old.id)
        self._save()
        self.refresh()

    def set_ready(self, reminder_id: str, item: str, done: bool) -> None:
        self.reminders.set_ready(reminder_id, item, done)
        self._save()
        self.refresh()

    def forget(self, reminder_id: str) -> None:
        self.reminders.remove(reminder_id)
        self._save()
        self.refresh()

    def save_settings(self, settings: dict) -> None:
        with self._lock:
            self._settings = {
                **{channel: str(settings.get(channel) or "").strip() for channel in CHANNELS},
                "auto_open": bool(settings.get("auto_open")),
            }
            self._save()
        self.refresh()

    def test_push(self, channel: str, text: str) -> None:
        phones = targets(text)
        if channel not in CHANNELS or not phones:
            raise ValueError("请先填写推送地址")
        for number, target in enumerate(phones, 1):
            try:
                push(channel, target, "测试推送", "能看到这条，说明手机推送已经设置好了。")
            except PushFailed as error:
                which = f"第 {number} 个：" if len(phones) > 1 else ""
                raise ValueError(f"{which}{error}") from error

    def load_stations(self) -> None:
        """优先用一周内的本地缓存；过期就重新下载，下载失败则继续用旧的。"""
        stations, age = self._cached_stations()
        error = ""
        if not stations or age > STATIONS_MAX_AGE:
            try:
                stations = self.railway.stations()
                write_json(self._stations_file, [asdict(station) for station in stations])
            except (Refused, Unavailable, OSError) as problem:
                error = str(problem)
        with self._lock:
            self._stations = stations
            self._by_code = {station.code: station for station in stations}
            self._stations_error = "" if stations else error
        self.refresh()

    def _cached_stations(self) -> tuple[list[Station], float]:
        try:
            age = time.time() - self._stations_file.stat().st_mtime
            return [Station(**fields) for fields in read_json(self._stations_file)], age
        except (OSError, TypeError):
            return [], 0.0

    # ---- 状态与通知 ----

    def state(self) -> dict:
        with self._lock:
            return {
                "now": self.clock.now(),
                "clock": {"source": self.clock.source, "offset": self.clock.offset},
                "stations": {"count": len(self._stations), "error": self._stations_error},
                "trip": self._trip,
                "settings": self._settings,
                "plan": self._plan(),
                "reminders": [
                    {**reminder, "sites": [read_link(link) for link in reminder["links"]]}
                    for reminder in self.reminders.list()
                ],
                "monitor": {
                    **self.monitor.snapshot(),
                    "outdated": self._watching not in (None, self._trip),
                },
                "log": list(self._log),
                "options": {
                    "seats": list(SEATS),
                    "kinds": KINDS,
                    "max_dates": MAX_DATES,
                    "max_people": MAX_PEOPLE,
                    "presale_days": PRESALE_DAYS,
                    "platforms": list(PLATFORMS),
                    "places": PLACES,
                    "checklist": CHECKLIST,
                },
            }

    # 取状态和发送要在同一把锁里，否则旧状态可能后到，盖住新的。

    def refresh(self) -> None:
        with self._lock:
            self.bus.send("state", self.state())

    def subscribe(self) -> queue.Queue:
        """一个页面连上来：先给它当前状态，之后有变化再推。"""
        with self._lock:
            inbox = self.bus.subscribe()
            inbox.put(("state", self.state()))
        return inbox

    def notice(self, kind: str, title: str, body: str, url: str = "", **extra) -> None:
        """发一条通知：界面、终端和手机。kind：hit 有票 / reminder 提醒 / tip 建议 / warning 警告。"""
        entry = {
            "at": self.clock.now(), "kind": kind, "title": title, "body": body, "url": url, **extra
        }
        with self._lock:
            self._log.appendleft(entry)
            phones = [(channel, target) for channel in CHANNELS for target in targets(self._settings[channel])]
        self.bus.send("notice", entry)
        self.refresh()
        if kind == "hit":
            self._show(url)
        if kind == "warning":
            self._save()  # 记下被拒绝的时刻，重启程序也不能马上再查
        urgent = kind == "hit" or extra.get("lead") == 60
        # 推送只能附一个可点的链接，同时在卖的其他平台写进正文。
        text = "\n".join([body, *(f"{link['site']}：{link['url']}" for link in extra.get("links", [])[1:])])
        for channel, target in phones:
            threading.Thread(
                target=self._push, args=(channel, target, title, text, url, urgent), daemon=True
            ).start()
        print(f"\n[{beijing(entry['at']):%H:%M:%S}] {title}\n{text}", flush=True)

    def _push(self, channel: str, target: str, title: str, body: str, url: str, urgent: bool) -> None:
        try:
            push(channel, target, title, body, url, urgent)
        except PushFailed as error:
            with self._lock:
                self._log.appendleft(
                    {"at": self.clock.now(), "kind": "warning", "title": str(error), "body": "", "url": ""}
                )
            self.refresh()

    def _show(self, url: str) -> None:
        """在电脑浏览器里打开官方页面，省去到点再找页面的时间。"""
        now = time.monotonic()
        with self._lock:
            recently = now - self._opened.get(url, -REOPEN_AFTER) < REOPEN_AFTER
            if not url or recently or not self._settings["auto_open"]:
                return
            self._opened[url] = now
        threading.Thread(target=self._open_page, args=(url,), daemon=True).start()

    def _on_reminder(self, reminder: Reminder, lead: int) -> None:
        title, body = message(reminder, lead, self.clock.now())
        self.notice(
            "reminder",
            title,
            body,
            reminder.links[0] if reminder.links else "",
            links=[read_link(link) for link in reminder.links],
            lead=lead,
            opens_at=reminder.at,
        )
        if lead in (60, 0):  # 到点再看一次，防备电脑刚从休眠醒来；已经打开的不会重复打开
            for link in reminder.links:
                self._show(link)
        self._save()

    def _plan(self) -> list[dict]:
        """每个乘车日期的起售安排。"""
        trip = self._trip
        origin = self._by_code.get((trip["from"] or {}).get("code"))
        dest = self._by_code.get((trip["to"] or {}).get("code"))
        sale_time = trip["sale_time"] if valid_time(trip["sale_time"]) else ""
        if not origin or not dest:
            return []
        reminded = {reminder["id"] for reminder in self.reminders.list()}
        today = self._today()
        rows = []
        for day in sorted(d for d in trip["dates"] if valid_day(d) and d >= today):
            opens_at = sale_opens(day, sale_time) if sale_time else None
            title = f"{origin.name} → {dest.name} {day_label(day)} 车票"
            url = official_url(origin, dest, day)
            reminder_id = Reminder(title, opens_at or 0, "rail").id
            rows.append(
                {
                    "date": day,
                    "label": day_label(day),
                    "title": title,
                    "url": url,
                    "sale_date": sale_day(day),
                    "sale_label": day_label(sale_day(day)),
                    "opens_at": opens_at,
                    "reminder_id": reminder_id if reminder_id in reminded else "",
                    # 退票费率在开车前 8 天、48 小时、24 小时变档，前后退票较多。
                    "refund_days": [
                        day_label(before.isoformat())
                        for before in (date.fromisoformat(day) - timedelta(days=n) for n in (8, 2, 1))
                        if before.isoformat() >= today
                    ],
                }
            )
        return rows

    def _today(self) -> str:
        return beijing(self.clock.now()).date().isoformat()

    def _keep_time(self) -> None:
        while True:
            synced = self.clock.sync()
            self.refresh()
            self.clock.wait_to_sync(SYNC_EVERY if synced else 60)

    def _save(self) -> None:
        with self._lock:
            reminders = [
                {key: value for key, value in reminder.items() if key != "id"}
                for reminder in self.reminders.list()
            ]
            write_json(
                self._config_file,
                {
                    "trip": self._trip,
                    "settings": self._settings,
                    "reminders": reminders,
                    "refused_at": self.monitor.refused_at,
                },
            )


def restore(saved: dict) -> Reminder:
    """读回保存过的提醒。第一版只存一个 url，演出的种类叫 other。"""
    if "url" in saved:
        url = saved.pop("url")
        saved.update(links=[url] if url else [], kind="rail" if saved["kind"] == "rail" else "show")
    return Reminder(**saved)


def read_json(path: Path):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def write_json(path: Path, data) -> None:
    """先写临时文件再替换，中途断电也不会留下半截文件；仅本人可读，因为里面有推送密钥。"""
    temporary = path.with_suffix(".tmp")
    with open(os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w", encoding="utf-8") as file:
        json.dump(data, file, ensure_ascii=False, indent=2)
    os.replace(temporary, path)
