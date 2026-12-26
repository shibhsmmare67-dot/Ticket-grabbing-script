"""时钟、起售日计算、到点提醒。"""

import socket
import struct
import threading
import time
import unittest
from datetime import datetime
from unittest import mock

from ticket_helper import clock
from ticket_helper.clock import BEIJING, Clock, day_label, maintenance_ends, ntp_offset, sale_day, sale_opens
from ticket_helper.reminders import Reminder, Reminders


def beijing_time(text):
    return datetime.fromisoformat(text).replace(tzinfo=BEIJING).timestamp()


class 起售日(unittest.TestCase):
    def test_预售期含当天共15天(self):
        # 官网 2026-12-24 显示售至 2027-01-07；2027 年除夕是 2 月 5 日。
        self.assertEqual(sale_day("2027-01-07"), "2026-12-24")
        self.assertEqual(sale_day("2027-02-05"), "2027-01-22")

    def test_起售时刻按北京时间(self):
        self.assertEqual(sale_opens("2027-02-05", "14:30"), beijing_time("2027-01-22 14:30"))

    def test_日期显示(self):
        self.assertEqual(day_label("2027-02-05"), "2月5日 周五")

    def test_夜间维护(self):
        self.assertIsNone(maintenance_ends(beijing_time("2027-01-22 00:59:59")))
        self.assertIsNone(maintenance_ends(beijing_time("2027-01-22 05:00:00")))
        self.assertEqual(maintenance_ends(beijing_time("2027-01-22 01:00:00")), beijing_time("2027-01-22 05:00"))


class 校时(unittest.TestCase):
    def ntp_server(self, make_reply):
        server = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        server.bind(("127.0.0.1", 0))
        self.addCleanup(server.close)

        def serve():
            _, client = server.recvfrom(256)
            server.sendto(make_reply(), client)

        threading.Thread(target=serve, daemon=True).start()
        return server.getsockname()[1]

    @staticmethod
    def reply(ahead, first=0x24, stratum=2):
        now = time.time() + ahead + clock.NTP_EPOCH
        stamp = struct.pack("!II", int(now), int(now % 1 * 2**32))
        return bytes([first, stratum]) + bytes(30) + stamp + stamp

    def test_算出本机慢了多少(self):
        port = self.ntp_server(lambda: self.reply(5))
        self.assertAlmostEqual(ntp_offset("127.0.0.1", port), 5, delta=0.05)

    def test_不信无效回复(self):
        for bad in (b"short", self.reply(5, first=0x23), self.reply(5, stratum=0)):
            port = self.ntp_server(lambda: bad)
            with self.assertRaises(ValueError):
                ntp_offset("127.0.0.1", port)

    def test_一个服务器不通就换下一个(self):
        with mock.patch.object(clock, "ntp_offset", side_effect=[OSError, ValueError, 0.25]):
            calibrated = Clock()
            self.assertTrue(calibrated.sync())
        self.assertEqual((calibrated.offset, calibrated.source), (0.25, clock.NTP_SERVERS[2]))

    def test_都不通时用本机时间(self):
        with mock.patch.object(clock, "ntp_offset", side_effect=OSError):
            local = Clock()
            self.assertFalse(local.sync())
        self.assertAlmostEqual(local.now(), time.time(), delta=0.05)

    def wait_to_sync(self, jump):
        """用假时钟等 600 秒，第 5 秒时系统时间跳变 jump 秒；返回实际等了多久。"""
        steady = 0.0

        def sleep(seconds):
            nonlocal steady
            steady += seconds

        with mock.patch.multiple(
            clock.time,
            sleep=sleep,
            monotonic=lambda: steady,
            time=lambda: 10_000 + steady + (jump if steady >= 5 else 0),
        ):
            Clock().wait_to_sync(600)
        return steady

    def test_休眠醒来或系统时间被改动_马上重新校时(self):
        for jump in (8 * 3600, 1, -1):
            self.assertEqual(self.wait_to_sync(jump), 5)
        self.assertEqual(self.wait_to_sync(0), 600)


class 提醒(unittest.TestCase):
    def setUp(self):
        self.fired = []
        self.clock = mock.Mock(now=mock.Mock(return_value=10_000.0))
        self.reminders = Reminders(self.clock, lambda reminder, lead: self.fired.append(lead))

    def due_at(self, moment):
        self.clock.now.return_value = moment
        return [lead for _, lead in self.reminders._take_due()]

    def test_三个阶段依次触发且不重复(self):
        self.reminders.add(Reminder("车票", 11_000, "rail"))
        self.assertEqual([self.due_at(t) for t in (10_399, 10_400, 10_401, 10_940, 11_000, 11_001)],
                         [[], [600], [], [60], [0], []])
        self.assertEqual(self.reminders.list(), [])

    def test_休眠错过几个阶段只补最近一个(self):
        self.reminders.add(Reminder("车票", 11_000, "rail"))
        self.assertEqual(self.due_at(11_030), [0])

    def test_临近开售才设提醒_跳过已过的阶段(self):
        self.reminders.add(Reminder("车票", 10_030, "rail"))
        self.assertEqual([self.due_at(t) for t in (10_001, 10_030)], [[], [0]])

    def test_演出开售后还会提醒捡漏(self):
        self.reminders.add(Reminder("演出", 100_000, "show"))
        self.assertEqual([self.due_at(t) for t in (13_600, 99_400, 99_940, 100_000, 100_899, 100_900)],
                         [[86400], [600], [60], [0], [], [-900]])
        self.assertEqual(self.reminders.list(), [])

    def test_勾选准备清单不影响还没触发的阶段(self):
        self.reminders.add(Reminder("演出", 11_000, "show"))
        self.assertEqual(self.due_at(10_400), [600])
        reminder, = self.reminders.list()
        for item, done in [("login", True), ("pay", True), ("login", False), ("pay", True)]:
            self.reminders.set_ready(reminder["id"], item, done)
        self.assertEqual(self.reminders.get(reminder["id"]).ready, ["pay"])
        self.assertEqual([self.due_at(t) for t in (10_401, 10_940)], [[], [60]])
        with self.assertRaisesRegex(ValueError, "不在了"):
            self.reminders.set_ready("没有这条", "pay", True)

    def test_过去的时间不能设(self):
        with self.assertRaisesRegex(ValueError, "过去"):
            self.reminders.add(Reminder("车票", 9_999, "rail"))

    def test_同一提醒不会重复(self):
        for _ in range(2):
            self.reminders.add(Reminder("车票", 11_000, "rail"))
        reminder, = self.reminders.list()
        self.reminders.remove(reminder["id"])
        self.assertEqual(self.reminders.list(), [])

    def test_实际触发足够准(self):
        fired = threading.Event()
        moments = []
        reminders = Reminders(Clock(), lambda *_: (moments.append(time.time()), fired.set()))
        reminders.start()
        at = time.time() + 0.4
        reminders.add(Reminder("车票", at, "rail"))
        self.assertTrue(fired.wait(3))
        self.assertGreaterEqual(moments[0], at)
        self.assertLess(moments[0] - at, 0.1)


if __name__ == "__main__":
    unittest.main()
