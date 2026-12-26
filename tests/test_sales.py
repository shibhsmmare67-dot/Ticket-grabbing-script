"""演出、景点：识别分享内容、检查填写、提醒文案和日历文件。"""

import re
import unittest
from datetime import datetime

from ticket_helper.clock import BEIJING, valid_time
from ticket_helper.ics import calendar
from ticket_helper.reminders import DAY, STAGES, Reminder
from ticket_helper.sales import ADVICE, CHECKLIST, PLACES, headline, message, parse_event, platform_of, read_share

DAMAI = "https://m.damai.cn/shows/item.html?itemId=1"
MAOYAN = "https://m.maoyan.com/show/2"


def moment(text):
    return datetime.fromisoformat(text).replace(tzinfo=BEIJING).timestamp()


NOW = moment("2027-01-08 10:00")
OPENS = moment("2027-01-10 12:00")
EVENT = {"kind": "show", "title": "某某演唱会 上海站", "when": "2027-01-10T12:00"}


class 识别平台(unittest.TestCase):
    def test_认得官方域名和子域名(self):
        for url, name in {
            DAMAI: "大麦", "https://detail.damai.cn/item.htm?id=1": "大麦", MAOYAN: "猫眼",
            "https://m.piaoxingqiu.com/content/1": "票星球", "https://wap.showstart.com/event/1": "秀动",
            "https://app.livelab.com.cn/#/": "纷玩岛", "https://kyfw.12306.cn/otn/leftTicket/init": "12306",
            "https://show.bilibili.com/platform/detail.html?id=1": "会员购", "https://a.kktix.cc/events/b": "KKTIX",
        }.items():
            self.assertEqual(platform_of(url), name)

    def test_不把仿冒网站当成官方(self):
        for url in (
            "https://damai.cn.evil.com/item", "https://evildamai.cn/item", "https://damai-cn.com/item",
            "https://damai.cn@evil.com/item", "https://evil.com/damai.cn", "https://www.bilibili.com/video/1",
            "https://m.tb.cn/h.abc", "https://[", "",
        ):
            with self.subTest(url):
                self.assertEqual(platform_of(url), "")


class 粘贴分享内容(unittest.TestCase):
    def test_找出名称和链接(self):
        for text, title, links in [
            (f"【某某演唱会-上海站】{DAMAI}点击链接打开", "某某演唱会-上海站", [DAMAI]),
            (f"【大麦网】{DAMAI} 「某某演唱会 上海站」点击链接打开", "某某演唱会 上海站", [DAMAI]),
            (f"某某《巡回》演唱会 上海站\n{DAMAI}。\n{MAOYAN}, {DAMAI}", "某某《巡回》演唱会 上海站", [DAMAI, MAOYAN]),
            (DAMAI, "", [DAMAI]),
            (f"{DAMAI} 点击链接直接打开", "", [DAMAI]),
            ("残缺的链接 https://[大麦]", "残缺的链接", []),
            ("只有名称", "只有名称", []),
            ("", "", []),
        ]:
            with self.subTest(text):
                found = read_share(text)
                self.assertEqual((found["title"], [link["url"] for link in found["links"]]), (title, links))

    def test_不认识的网站显示域名(self):
        link, = read_share("【大麦】特价票 https://damai.cn.evil.com/x")["links"]
        self.assertEqual((link["platform"], link["site"]), ("", "damai.cn.evil.com"))


class 填写(unittest.TestCase):
    def test_填错时说清楚原因(self):
        for changes, reason in [
            ({"title": " "}, "名称"),
            ({"when": ""}, "开售时间"),
            ({"when": "2027-01-10T25:00"}, "开售时间"),
            ({"when": "2027-01-08T09:59"}, "过去"),
            ({"links": ["javascript:alert(1)"]}, "https"),
            ({"links": ["file:///etc/passwd"]}, "https"),
            ({"links": ["https://["]}, "https"),
            ({"links": [f"{DAMAI}{n}" for n in range(6)]}, "最多 5 个"),
        ]:
            with self.subTest(changes), self.assertRaisesRegex(ValueError, reason):
                parse_event({**EVENT, **changes}, NOW)

    def test_按北京时间_并写明去哪抢(self):
        reminder = parse_event({**EVENT, "links": [DAMAI, "https://a.com/1", DAMAI + "2"]}, NOW)
        self.assertEqual((reminder.at, reminder.kind, reminder.where), (OPENS, "show", "大麦、a.com"))
        reminder = parse_event({**EVENT, "kind": "place", "where": "微信小程序"}, NOW)
        self.assertEqual((reminder.kind, reminder.where), ("place", "微信小程序"))

    def test_景点规则都能用(self):
        for place in PLACES:
            self.assertTrue(place["name"] and place["where"] and valid_time(place["time"]))
            self.assertIn(place["ahead"], range(1, 31))


class 文案(unittest.TestCase):
    reminder = Reminder("某某演唱会", OPENS, "show", [DAMAI, MAOYAN], "大麦、猫眼", "先抢 880", ["login", "pay"])

    def test_每个阶段都有文案(self):
        self.assertEqual({kind: tuple(texts) for kind, texts in ADVICE.items()}, STAGES)

    def test_标题按实际剩余时间(self):
        for left, text in {
            86399.98: "还有 24 小时开售", 5400: "还有 1 小时开售", 598: "还有 10 分钟开售", 230: "还有 3 分钟开售",
            58: "还有 1 分钟开售", 20: "还有 20 秒开售", -0.02: "开售了", -900.1: "已开售 15 分钟",
        }.items():
            self.assertEqual(headline(left, "开售"), text)

    def test_提前一天列出没准备好的(self):
        title, body = message(self.reminder, DAY, OPENS - DAY)
        self.assertEqual(title, "还有 24 小时开售：某某演唱会")
        self.assertIn("1月10日 周日 12:00 开售", body)
        self.assertIn(CHECKLIST["show"]["people"], body)
        self.assertNotIn(CHECKLIST["show"]["login"], body)
        done = parse_event(EVENT, NOW)
        done.ready.extend(CHECKLIST["show"])
        self.assertNotIn("还没准备好的", message(done, DAY, OPENS - DAY)[1])

    def test_开售前写明去哪抢和方案(self):
        self.assertIn("打开大麦、猫眼", message(self.reminder, 600, OPENS - 600)[1])
        self.assertIn("方案：先抢 880", message(self.reminder, 60, OPENS - 60)[1])

    def test_开售后提醒走官方候补(self):
        title, body = message(self.reminder, -900, OPENS + 900)
        self.assertEqual(title, "已开售 15 分钟：某某演唱会")
        self.assertIn("候补", body)
        self.assertIn("缺货登记", body)

    def test_景点说放票(self):
        place = parse_event({**EVENT, "kind": "place", "title": "故宫博物院 1月17日"}, NOW)
        title, body = message(place, DAY, OPENS - DAY)
        self.assertEqual(title, "还有 24 小时放票：故宫博物院 1月17日")
        self.assertIn("12:00 放票", body)
        self.assertIn("SUMMARY:放票：故宫博物院", calendar(place))

    def test_用户写的大括号不会出错(self):
        reminder = parse_event({**EVENT, "title": "{0}", "where": "{x}", "plan": "{y}"}, NOW)
        self.assertIn("{x}", message(reminder, 600, OPENS - 600)[1])


class 日历文件(unittest.TestCase):
    def test_格式(self):
        plan = "先抢 880; 没有就 680, 再没有就换日期\n" + "很长的方案" * 20
        text = calendar(Reminder("某某演唱会, 上海站", OPENS, "show", [DAMAI], "大麦", plan))
        lines = text.split("\r\n")
        self.assertLessEqual(max(len(line.encode()) for line in lines), 75)
        self.assertNotIn("\n", "".join(lines))
        whole = text.replace("\r\n ", "")
        self.assertIn("DTSTART:20270110T040000Z", whole)
        self.assertIn("SUMMARY:开售：某某演唱会\\, 上海站", whole)
        self.assertIn("先抢 880\\; 没有就 680\\, 再没有就换日期\\n很长的方案", whole)
        self.assertEqual(
            re.findall(r"TRIGGER:(.+)\r", text), ["-PT1440M", "-PT10M", "-PT1M", "PT0M", "PT15M"]
        )
        for name in ("VCALENDAR", "VEVENT", "VALARM"):
            self.assertEqual(whole.count(f"BEGIN:{name}"), whole.count(f"END:{name}"))


if __name__ == "__main__":
    unittest.main()
