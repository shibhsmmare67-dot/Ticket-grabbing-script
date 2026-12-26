import unittest

from fake12306 import STATION_NAMES, Fake12306, train_line
from ticket_helper.railway import (
    Railway, Refused, Unavailable, enough, kind_of, official_url, parse_stations, parse_trains,
    search_stations,
)

STATIONS = {s.code: s for s in parse_stations(STATION_NAMES)}
BEIJING, SHANGHAI = STATIONS["BJP"], STATIONS["SHH"]
DAY = "2027-02-05"


class 解析(unittest.TestCase):
    def test_车站表(self):
        self.assertEqual((BEIJING.name, BEIJING.pinyin, BEIJING.city), ("北京", "beijing", "北京"))
        self.assertEqual(STATIONS["YTM"].name, "万象")  # 字段比别的站多
        self.assertEqual(STATIONS["WEI"].name, "成都东")  # 官网数据里站名带空格

    def test_搜索车站(self):
        def names(text):
            return [s.name for s in search_stations(list(STATIONS.values()), text)]

        self.assertEqual(names("北京")[0], "北京")
        self.assertEqual(names("北京站")[0], "北京")
        self.assertEqual(names("bj")[:2], ["北京", "宝鸡"])
        self.assertEqual(names("BEIJINGN"), ["北京南"])
        self.assertEqual(names("虹桥"), ["上海虹桥"])
        self.assertEqual(names(" "), [])

    def test_余票数据(self):
        line = train_line("G101", "06:20", "11:58", "05:38", 二等座="有", 一等座="3", 商务座="",
                          特等座="1", 动卧="--", sale_time="202701221230")
        train, = parse_trains({"result": [line], "map": {"VNP": "北京南", "AOH": "上海虹桥"}}, DAY)
        self.assertEqual(train.seats, {"商务座/特等座": "1", "一等座": "3", "二等座": "有"})
        self.assertEqual((train.from_name, train.to_name, train.sale_time), ("北京南", "上海虹桥", "12:30"))
        self.assertTrue(train.bookable and train.waitlist)

    def test_没起售的车不算可买(self):
        line = train_line("G101", "06:20", "11:58", "05:38", 二等座="有",
                          can_buy="IS_TIME_NOT_BUY", button="1月22日12点30分<br/>起售")
        train, = parse_trains({"result": [line], "map": {}}, DAY)
        self.assertFalse(train.bookable)
        self.assertEqual(train.note, "1月22日12点30分起售")

    def test_格式变了要明说(self):
        with self.assertRaisesRegex(Unavailable, "格式变了"):
            parse_trains({"result": ["a|b|c"], "map": {}}, DAY)

    def test_余票够不够(self):
        self.assertTrue(enough("有", 5) and enough("2", 2))
        self.assertFalse(enough("2", 3) or enough("无", 1) or enough("*", 1) or enough("", 1))

    def test_车型(self):
        self.assertEqual([kind_of(c) for c in ("G1", "C2001", "D701", "1461", "Y1")], list("GGDOO"))

    def test_官网直达链接(self):
        self.assertEqual(
            official_url(BEIJING, SHANGHAI, DAY),
            "https://kyfw.12306.cn/otn/leftTicket/init?linktypeid=dc&fs=%E5%8C%97%E4%BA%AC,BJP"
            "&ts=%E4%B8%8A%E6%B5%B7,SHH&date=2027-02-05&flag=N,N,Y",
        )


class 查询(unittest.TestCase):
    def setUp(self):
        self.fake = Fake12306()
        self.addCleanup(self.fake.close)
        self.fake.lines[DAY] = [train_line("G101", "06:20", "11:58", "05:38", 二等座="有")]
        self.railway = Railway(self.fake.url, self.fake.url, min_gap=0)

    def codes(self):
        return [train.code for train in self.railway.trains(BEIJING, SHANGHAI, DAY)]

    def test_车站表和余票(self):
        self.assertEqual(self.railway.stations()[1].name, "北京")
        self.assertEqual(self.codes(), ["G101"])

    def test_会话只开一次(self):
        self.codes(), self.codes()
        self.assertEqual(self.fake.paths().count("/otn/leftTicket/init"), 1)

    def test_会话过期后自动重开(self):
        self.codes()
        self.fake.valid_session = "session-2"
        self.assertEqual(self.codes(), ["G101"])

    def test_官网换了查询地址(self):
        self.codes()
        self.fake.query_path = "leftTicket/queryZ"
        self.assertEqual(self.codes(), ["G101"])

    def test_被拒绝时立刻放弃(self):
        self.codes()
        self.fake.mode, before = "blocked", len(self.fake.requests)
        with self.assertRaises(Refused):
            self.codes()
        self.assertEqual(len(self.fake.requests) - before, 1)  # 没有重试

    def test_繁忙和故障可以稍后再试(self):
        for mode in ("busy", "down"):
            self.fake.mode = mode
            with self.assertRaises(Unavailable):
                self.codes()
        self.fake.mode = "ok"
        self.assertEqual(self.codes(), ["G101"])

    def test_连不上(self):
        with self.assertRaisesRegex(Unavailable, "连不上"):
            Railway("http://127.0.0.1:9", "http://127.0.0.1:9", min_gap=0).stations()

    def test_请求之间有间隔(self):
        railway = Railway(self.fake.url, self.fake.url, min_gap=0.2)
        railway.trains(BEIJING, SHANGHAI, DAY), railway.trains(BEIJING, SHANGHAI, DAY)
        moments = [moment for moment, _, _ in self.fake.requests]
        self.assertGreaterEqual(min(b - a for a, b in zip(moments, moments[1:])), 0.2)

    def test_如实表明身份(self):
        self.codes()
        for _, _, headers in self.fake.requests:
            self.assertTrue(headers["User-Agent"].startswith("ticket-helper/"))


if __name__ == "__main__":
    unittest.main()
