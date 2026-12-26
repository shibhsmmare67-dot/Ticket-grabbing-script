"""到点提醒：开售前后分几个阶段触发。提醒的文案在 sales.py。"""

from __future__ import annotations

import threading
import traceback
import zlib
from dataclasses import asdict, dataclass, field, replace

DAY = 86400

# 种类 → 在哪几个阶段提醒：提前的秒数，负数是开售以后。
STAGES = {
    "rail": (600, 60, 0),
    # 大麦的条款写明一般 15 分钟内要付款，超时自动取消，所以那时再提醒一次捡漏。
    "show": (DAY, 600, 60, 0, -900),
    "place": (DAY, 600, 60, 0),
}


@dataclass(frozen=True)
class Reminder:
    title: str
    at: float
    kind: str  # rail 火车票 / show 演出赛事 / place 景点展馆
    links: list[str] = field(default_factory=list)  # 官方页面，第一个是主要的
    where: str = ""  # 去哪抢，如“大麦、猫眼”
    plan: str = ""  # 用户写的抢票方案
    ready: list[str] = field(default_factory=list)  # 准备清单里已经做完的事项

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
        leads = [lead for lead in STAGES[reminder.kind] if reminder.at - lead > now]
        if not leads:
            raise ValueError("这个时间已经过去了")
        with self._changed:
            self._pending[reminder.id] = (reminder, leads)
            self._changed.notify()

    def get(self, reminder_id: str) -> Reminder | None:
        with self._changed:
            reminder, _ = self._pending.get(reminder_id, (None, []))
        return reminder

    def remove(self, reminder_id: str) -> None:
        with self._changed:
            self._pending.pop(reminder_id, None)
            self._changed.notify()

    def set_ready(self, reminder_id: str, item: str, done: bool) -> None:
        """在准备清单里勾上或取消一项。"""
        with self._changed:
            if reminder_id not in self._pending:
                raise ValueError("这条提醒已经不在了")
            reminder, leads = self._pending[reminder_id]
            ready = [other for other in reminder.ready if other != item] + [item] * done
            self._pending[reminder_id] = (replace(reminder, ready=ready), leads)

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
