"""到点提醒：开售前 10 分钟、前 1 分钟和开售那一刻各提醒一次。"""

from __future__ import annotations

import threading
import traceback
import zlib
from dataclasses import asdict, dataclass

# 提前多少秒 → 提醒标题
STAGES = {600: "还有 10 分钟开售", 60: "还有 1 分钟开售", 0: "开售了"}

ADVICE = {
    "rail": {
        600: "打开铁路12306 App，登录并预填好乘车人、车次和席别。",
        60: "停在提交页，听倒计时，到点马上提交。",
        0: "现在提交订单；没抢到就立刻提交候补。",
    },
    "other": {
        600: "打开官方购票页面，登录并填好信息。",
        60: "停在购买页，听倒计时，到点马上下单。",
        0: "现在下单。",
    },
}


@dataclass(frozen=True)
class Reminder:
    title: str
    at: float
    url: str
    kind: str  # rail：火车票；other：其他开售

    @property
    def id(self) -> str:
        """同一件事、同一时刻只会有一条提醒。"""
        return f"{int(self.at)}-{zlib.crc32(self.title.encode()):08x}"


class Reminders:
    """后台线程按校准后的时间触发提醒。on_fire(reminder, lead) 里的 lead 是提前的秒数。"""

    def __init__(self, clock, on_fire):
        self._clock = clock
        self._fire = on_fire
        self._changed = threading.Condition()
        self._pending: dict[str, tuple[Reminder, list[int]]] = {}  # id → (提醒, 还没触发的阶段)

    def start(self) -> None:
        threading.Thread(target=self._run, daemon=True).start()

    def add(self, reminder: Reminder) -> None:
        now = self._clock.now()
        leads = [lead for lead in STAGES if reminder.at - lead > now]
        if not leads:
            raise ValueError("这个时间已经过去了")
        with self._changed:
            self._pending[reminder.id] = (reminder, leads)
            self._changed.notify()

    def remove(self, reminder_id: str) -> None:
        with self._changed:
            self._pending.pop(reminder_id, None)
            self._changed.notify()

    def list(self) -> list[dict]:
        with self._changed:
            reminders = [reminder for reminder, _ in self._pending.values()]
        return [{"id": r.id, **asdict(r)} for r in sorted(reminders, key=lambda r: r.at)]

    def _run(self) -> None:
        while True:
            with self._changed:
                due = self._take_due()
                if not due:
                    self._changed.wait(self._delay())
            for reminder, lead in due:
                try:
                    self._fire(reminder, lead)
                except Exception:  # 一条提醒出错，不能连累后面的
                    traceback.print_exc()

    def _take_due(self) -> list[tuple[Reminder, int]]:
        """取出该触发的提醒。电脑休眠错过了几个阶段时，只补最近的一个。"""
        now = self._clock.now()
        due = []
        for reminder, leads in list(self._pending.values()):
            passed = [lead for lead in leads if reminder.at - lead <= now]
            if not passed:
                continue
            due.append((reminder, min(passed)))
            leads[:] = [lead for lead in leads if lead not in passed]
            if not leads:
                del self._pending[reminder.id]
        return due

    def _delay(self) -> float:
        """离下一次触发还有几秒。最多等 1 秒就重看一次钟，防止休眠或校时后错过。"""
        now = self._clock.now()
        moments = [r.at - lead for r, leads in self._pending.values() for lead in leads]
        return min([1.0, *(max(moment - now, 0.0) for moment in moments)])
