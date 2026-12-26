import contextlib
import io
import threading
import unittest
from dataclasses import replace
from datetime import datetime

from fake12306 import NAMES, STATION_NAMES, train_line
from ticket_helper.clock import BEIJING
from ticket_helper.monitor import Monitor, buyable, fits, parse_watch
from ticket_helper.railway import Refused, Unavailable, parse_stations, parse_trains

STATIONS = {s.code: s for s in parse_stations(STATION_NAMES)}
TODAY = "2026-12-26"
DAY = "2026-12-30"
TRIP = {"from": {"code": "BJP"}, "to": {"code": "SHH"}, "dates": [DAY], "seats": ["二等座", "一等座"]}


def trains(*lines):
    return parse_trains({"result": list(lines), "map": NAMES}, DAY)


def g101(can_buy="Y", **seats):
    return train_line("G101", "06:20", "11:58", "05:38", can_buy=can_buy, **seats)


SOLD_OUT = trains(g101("N", 二等座="无"))
AVAILABLE = trains(g101(二等座="有"))


class FakeClock:
    def __init__(self, text):
        self.time = datetime.fromisoformat(text).replace(tzinfo=BEIJING).timestamp()

    def now(self):
        return self.time


class FakeRailway:
    """按顺序给出预设的结果，最后一个一直重复。"""

    def __init__(self, clock, *replies):
        self.clock, self.replies, self.calls = clock, list(replies), []

    def trains(self, origin, dest, day):
        self.calls.append((self.clock.now(), day))
        reply = self.replies.pop(0) if len(self.replies) > 1 else self.replies[0]
        if isinstance(reply, Exception):
            raise reply
        return reply


class 条件(unittest.TestCase):
    def watch(self, **changes):
        return parse_watch({**TRIP, **changes}, STATIONS, TODAY)

    def test_填错时说清楚原因(self):
        for changes, reason in [
            ({"from": None}, "选择出发站"),
            ({"to": {"code": "BJP"}}, "不能相同"),
            ({"dates": ["2026-12-25", "乱写"]}, "今天或以后"),
            ({"dates": [f"2027-01-0{n}" for n in range(1, 7)]}, "最多 5 个"),
            ({"seats": []}, "席别"),
            ({"earliest": "12:00", "latest": "08:00"}, "时间段"),
            ({"sale_time": "25:00"}, "起售时刻"),
        ]:
            with self.subTest(changes), self.assertRaisesRegex(ValueError, reason):
                self.watch(**changes)

    def test_查询间隔不能低于一分钟(self):
        for value in (1, 0, -5, None, "x"):
            self.assertEqual(self.watch(interval=value).interval, 60)
        self.assertEqual(self.watch(interval=300).interval, 300)

    def test_筛选车次(self):
        train, = AVAILABLE
        self.assertTrue(fits(train, self.watch()))
        self.assertTrue(fits(train, self.watch(kinds=["G"])))
        self.assertFalse(fits(train, self.watch(kinds=["D"])))
        self.assertFalse(fits(train, self.watch(earliest="07:00")))
        self.assertFalse(fits(train, self.watch(seats=["硬卧"])))  # 这趟车没有硬卧
        self.assertFalse(fits(train, self.watch(same_city=False)))  # 北京南不是北京站
        self.assertTrue(fits(train, self.watch(codes="g101，G103", kinds=["D"], earliest="07:00")))
        self.assertFalse(fits(train, self.watch(codes="G103")))

    def test_能不能买(self):
        train, = trains(g101(二等座="2", 一等座="有"))
        self.assertEqual(buyable(train, self.watch(people=2)), ["一等座", "二等座"])
        self.assertEqual(buyable(train, self.watch(people=3)), ["一等座"])
        self.assertEqual(buyable(replace(train, bookable=False), self.watch()), [])


class 循环(unittest.TestCase):
    def run_monitor(self, start, *replies, seconds=3600, **changes):
        """用假时钟同步跑完一段时间的监控。"""
        self.clock = FakeClock(start)
        self.railway = FakeRailway(self.clock, *replies)
        self.notices = []
        end = self.clock.time + seconds

        def wait(stop, timeout):
            self.clock.time += timeout
            if self.clock.time >= end:
                stop.set()

        self.monitor = Monitor(
            self.railway, self.clock, lambda *notice: self.notices.append(notice), lambda: None, wait
        )
        self.monitor._run(parse_watch({**TRIP, **changes}, STATIONS, TODAY), threading.Event())
        return [moment for moment, _ in self.railway.calls]

    def gaps(self, moments):
        return [round(b - a) for a, b in zip(moments, moments[1:])]

    def kinds(self):
        return [notice[0] for notice in self.notices]

    def test_固定间隔查询(self):
        moments = self.run_monitor("2026-12-26 10:00:00", SOLD_OUT)
        self.assertEqual(set(self.gaps(moments)), {60})
        self.assertEqual(len(moments), 60)

    def test_刚查过就换条件重新开始_不会多查(self):
        queried, = self.run_monitor("2026-12-26 10:00:00", AVAILABLE, seconds=1)
        again = parse_watch({**TRIP, "people": 2}, STATIONS, TODAY)
        for later, calls in [(1, 1), (30, 1), (59, 1), (60, 2)]:
            self.clock.time = queried + later
            self.monitor._run(again, threading.Event())
            self.assertEqual(len(self.railway.calls), calls)
        self.assertEqual(self.kinds(), ["hit"] * 5)  # 不多查，但每次都按新条件重新判断

    def test_系统时间往回调也不会干等(self):
        clock = FakeClock("2026-12-26 18:00:00")
        railway = FakeRailway(clock, SOLD_OUT)
        waits = []

        def wait(stop, timeout):
            waits.append(timeout)
            clock.time += timeout
            if len(waits) == 1:
                clock.time -= 8 * 3600  # 时区设错的电脑联网校正，正好差 8 小时
            if len(waits) == 4:
                stop.set()

        monitor = Monitor(railway, clock, lambda *notice: None, lambda: None, wait)
        monitor._run(parse_watch(TRIP, STATIONS, TODAY), threading.Event())
        self.assertEqual(len(railway.calls), 3)  # 开始、校正后、再过 60 秒

    def test_同一张票只通知一次_消失后再出现会再通知(self):
        self.run_monitor("2026-12-26 10:00:00", SOLD_OUT, AVAILABLE, AVAILABLE, SOLD_OUT, AVAILABLE)
        self.assertEqual(self.kinds(), ["tip", "hit", "hit"])
        _, title, body, url = self.notices[1]
        self.assertEqual(title, "有票：12月30日 周三 G101")
        self.assertIn("北京南 06:20 → 上海虹桥 11:58", body)
        self.assertIn("date=2026-12-30", url)

    def test_被拒绝后立刻停止并通知(self):
        moments = self.run_monitor("2026-12-26 10:00:00", Refused("12306 拒绝了查询（HTTP 403）"))
        self.assertEqual(len(moments), 1)
        self.assertEqual(self.monitor.snapshot()["phase"], "stopped")
        self.assertEqual(self.kinds(), ["warning"])

    def test_被拒绝后半小时内不能再开始(self):
        self.run_monitor("2026-12-26 10:00:00", Refused("12306 拒绝了查询（HTTP 403）"))
        watch = parse_watch(TRIP, STATIONS, TODAY)
        self.clock.time += 29 * 60
        with self.assertRaisesRegex(ValueError, "请过 1 分钟再试"):
            self.monitor.start(watch)
        self.assertEqual(len(self.railway.calls), 1)
        self.clock.time += 60
        self.monitor.start(watch)

    def test_失败时越查越慢(self):
        moments = self.run_monitor("2026-12-26 10:00:00", Unavailable("断网"), seconds=5000)
        self.assertEqual(self.gaps(moments), [120, 240, 480, 900, 900, 900, 900])
        self.assertEqual(self.kinds(), ["warning"])

    def test_恢复后回到正常间隔(self):
        moments = self.run_monitor("2026-12-26 10:00:00", Unavailable("断网"), SOLD_OUT, seconds=300)
        self.assertEqual(self.gaps(moments), [120, 60, 60])

    def test_夜间维护不查询(self):
        moments = self.run_monitor("2026-12-26 00:58:00", SOLD_OUT, seconds=5 * 3600)
        hours = {datetime.fromtimestamp(moment, BEIJING).hour for moment in moments}
        self.assertEqual(hours, {0, 5})

    def test_没起售不查询_到点马上开始(self):
        # 1 月 9 日的票在 12 月 26 日起售
        moments = self.run_monitor(
            "2026-12-26 10:00:00", AVAILABLE, seconds=3 * 3600, dates=["2027-01-09"], sale_time="12:30"
        )
        first = datetime.fromtimestamp(moments[0], BEIJING)
        self.assertEqual(f"{first:%H:%M:%S}", "12:30:00")

    def test_多个日期各自到点起查(self):
        self.run_monitor(
            "2026-12-26 12:29:30", SOLD_OUT, seconds=60, dates=[DAY, "2027-01-09"], sale_time="12:30"
        )
        start = self.railway.calls[0][0]
        self.assertEqual(
            [(round(moment - start), day) for moment, day in self.railway.calls],
            [(0, DAY), (30, "2027-01-09")],  # 30 秒前刚查过的 DAY 不重复查
        )

    def test_日期过了就结束(self):
        self.run_monitor("2026-12-26 23:59:00", SOLD_OUT, seconds=600, dates=["2026-12-26"])
        self.assertEqual(self.monitor.snapshot()["phase"], "stopped")

    def test_意外出错时如实显示已停止(self):
        clock = FakeClock("2026-12-26 10:00:00")
        warned = threading.Event()
        monitor = Monitor(
            FakeRailway(clock, KeyError("没料到")), clock, lambda *notice: warned.set(), lambda: None
        )
        with contextlib.redirect_stderr(io.StringIO()):
            monitor.start(parse_watch(TRIP, STATIONS, TODAY))
            self.assertTrue(warned.wait(5))
        self.assertEqual(monitor.snapshot()["phase"], "stopped")

    def test_停止后不再更新(self):
        clock = FakeClock("2026-12-26 10:00:00")
        entered, release = threading.Event(), threading.Event()

        class Slow(FakeRailway):
            def trains(self, *args):
                entered.set()
                release.wait(5)
                return super().trains(*args)

        notices = []
        monitor = Monitor(Slow(clock, AVAILABLE), clock, lambda *n: notices.append(n), lambda: None)
        before = set(threading.enumerate())
        monitor.start(parse_watch(TRIP, STATIONS, TODAY))
        worker, = set(threading.enumerate()) - before
        self.assertTrue(entered.wait(5))
        monitor.stop()  # 查询还没返回就点了停止
        release.set()
        worker.join(5)
        self.assertFalse(worker.is_alive())
        self.assertEqual((monitor.snapshot()["phase"], monitor.snapshot()["boards"], notices), ("idle", [], []))


if __name__ == "__main__":
    unittest.main()
