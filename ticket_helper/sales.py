"""开售信息：认识的购票平台、景点放票规则、准备清单和提醒文案。

这里只处理用户自己填的内容，不访问任何购票平台，更不登录、不下单。
"""

from __future__ import annotations

import re
from urllib.parse import urlsplit

from .clock import at_beijing, beijing, day_label, valid_day, valid_time
from .reminders import DAY, Reminder

# 平台 → 官方域名，核对于 2026 年 12 月。只用来认链接：不在表里的一律提醒用户当心，所以宁缺毋滥。
PLATFORMS = {
    "大麦": ("damai.cn",),
    "猫眼": ("maoyan.com",),
    "票星球": ("piaoxingqiu.com",),
    "纷玩岛": ("livelab.com.cn",),
    "秀动": ("showstart.com",),
    "会员购": ("show.bilibili.com",),
}
# 只认链接、不列在界面选项里的：12306，以及港澳台和海外的平台。
OTHER_SITES = {
    "12306": ("12306.cn",),
    "KKTIX": ("kktix.com", "kktix.cc"),
    "拓元": ("tixcraft.com",),
    "Cityline": ("cityline.com",),
    "HK Ticketing": ("hkticketing.com",),
    "Ticketmaster": ("ticketmaster.com", "ticketmaster.sg"),
}
MAX_LINKS = 5

# 平时的放票规则，核对于 2026 年 12 月。节假日常改成提前集中放票，所以界面上可以改。
PLACES = [
    {"name": "故宫博物院", "ahead": 7, "time": "20:00", "where": "微信小程序“故宫博物院”"},
    {"name": "中国国家博物馆", "ahead": 7, "time": "17:00", "where": "微信小程序“国家博物馆”"},
    {"name": "天安门广场升旗", "ahead": 7, "time": "12:00", "where": "微信小程序“天安门广场预约参观”"},
    {"name": "陕西历史博物馆", "ahead": 5, "time": "17:00", "where": "微信公众号“陕西历史博物馆”"},
    {"name": "三星堆博物馆", "ahead": 5, "time": "20:00", "where": "微信公众号“三星堆博物馆”"},
    {"name": "南京博物院", "ahead": 7, "time": "18:00", "where": "南京博物院官方微信小程序"},
]

# 开始卖票那一刻，各行各业的叫法
OPENING = {"rail": "起售", "show": "开售", "place": "放票"}

# 种类 → {事项: 说明}
CHECKLIST = {
    "show": {
        "login": "App 更新到最新版，登录好账号",
        "people": "加好每位观演人的姓名和证件，并通过实名认证",
        "pay": "填好收货地址，绑好支付方式",
        "preset": "在演出页点“预约”或“抢票攻略”，先选好场次、票档和观演人",
        "split": "和同伴分好工：一个证件只在一个平台下单，免得订单被取消",
    },
    "place": {
        "login": "关注或打开官方入口，登录好",
        "people": "加好每位参观人的姓名和证件",
        "backup": "想好备选的日期和时段",
    },
}

# 种类 → {提前的秒数: 该做什么}，和 reminders.STAGES 一一对应。{where} 是去哪抢。
ADVICE = {
    "rail": {
        600: "打开铁路12306 App，登录并预填好乘车人、车次和席别。",
        60: "停在提交页，听倒计时，到点马上提交。",
        0: "现在提交订单；没抢到就立刻提交候补。",
    },
    "show": {
        DAY: "趁现在把准备做完，开售时就只剩点一下。",
        600: "在手机上打开{where}，登录好，停在演出页。",
        60: "停在演出页，听倒计时，到点马上点购买。",
        0: "现在下单，提交后马上付款。没抢到先别走，继续刷一会儿。",
        -900: "没抢到的话，现在去捡漏：超时没付款的订单会自动取消，票可能重新放出来。"
        "页面上有“候补”就提交候补，没有就做“缺货登记”。",
    },
    "place": {
        DAY: "趁现在登录好，加上参观人的证件，想好备选日期。",
        600: "打开{where}，登录好，停在预约页。",
        60: "停在预约页，听倒计时，到点马上提交。",
        0: "现在提交预约。约满了先别走，有人退票还会放出来。",
    },
}


def host_of(url: str) -> str:
    try:
        return urlsplit(url).hostname or ""
    except ValueError:  # 残缺的链接，如 https://[
        return ""


def platform_of(url: str) -> str:
    """链接属于哪个平台；不认识就返回空。"""
    host = host_of(url)
    for name, domains in {**PLATFORMS, **OTHER_SITES}.items():
        if any(host == domain or host.endswith(f".{domain}") for domain in domains):
            return name
    return ""


def site_name(url: str) -> str:
    """给用户看的网站名：认识的平台显示名字，不认识的显示域名。"""
    return platform_of(url) or host_of(url)


def read_link(url: str) -> dict:
    """platform 为空就是不认识的网站，界面会提醒用户当心。"""
    return {"url": url, "platform": platform_of(url), "site": site_name(url)}


def read_share(text: str) -> dict:
    """从 App 复制来的分享文字里找出名称和链接。"""
    pattern = r"https?://[!-~]+"  # 遇到空格或中文就停，分享文字常常紧跟在链接后面
    links = [link.rstrip(".,;:!?)]}>'\"") for link in re.findall(pattern, text)]
    rest = re.sub(pattern, "\n", text)
    rest = re.sub(rf"[【「](?:{'|'.join(PLATFORMS)})\w{{0,3}}[】」]", "", rest)  # “【大麦网】”不是演出名
    names = ["".join(pair) for pair in re.findall(r"【(.+?)】|「(.+?)」", rest)] + rest.splitlines()
    names = [name.strip(" \t，。：:、") for name in names if not re.search("点击|复制|打开", name)]
    return {
        "title": next(filter(None, names), "")[:60],
        "platforms": [name for name in PLATFORMS if name in text],
        "links": [read_link(link) for link in dict.fromkeys(links) if host_of(link)][:MAX_LINKS],
    }


def parse_event(event: dict, now: float) -> Reminder:
    """把界面填的开售信息变成提醒；填得不对就抛 ValueError，内容直接给用户看。"""
    title = str(event.get("title") or "").strip()[:60]
    day, _, moment = str(event.get("when") or "").partition("T")
    if not title:
        raise ValueError("请填写名称")
    if not valid_day(day) or not valid_time(moment):
        raise ValueError("请填写开售时间")
    at = at_beijing(day, moment)
    if at <= now:
        raise ValueError(f"{day_label(day)} {moment} 已经过去了，请检查时间")

    links = [str(link).strip() for link in event.get("links") or []]
    if len(links) > MAX_LINKS:
        raise ValueError(f"链接最多 {MAX_LINKS} 个")
    for link in links:
        if not link.startswith(("http://", "https://")) or not host_of(link):
            raise ValueError("链接要以 https:// 开头")

    return Reminder(
        title=title,
        at=at,
        kind="place" if event.get("kind") == "place" else "show",
        links=links,
        where=str(event.get("where") or "").strip()[:60] or "、".join(dict.fromkeys(map(site_name, links))),
        plan=str(event.get("plan") or "").strip()[:200],
    )


def headline(left: float, opening: str) -> str:
    """离开售还有 left 秒时的说法。按实际时间算，电脑刚从休眠醒来补发提醒时也不会说错。"""
    if left >= 1:
        for unit, size in (("小时", 3600), ("分钟", 60), ("秒", 1)):
            # 往少了说，宁可让人早到。触发难免晚一点，所以只差几秒时仍算整数，如 9 分 58 秒算 10 分钟。
            if count := int(left / size + 0.05):
                return f"还有 {count} {unit}{opening}"
    minutes = round(-left / 60)
    return f"已{opening} {minutes} 分钟" if minutes else f"{opening}了"


def advice(reminder: Reminder, lead: int) -> str:
    return ADVICE[reminder.kind][lead].format(where=reminder.where or "官方购票页面")


def message(reminder: Reminder, lead: int, now: float) -> tuple[str, str]:
    """某个阶段的提醒标题和正文。"""
    opening = OPENING[reminder.kind]
    lines = [advice(reminder, lead)]
    if lead == DAY:
        lines.insert(0, f"{day_label(beijing(reminder.at).date().isoformat())} {beijing(reminder.at):%H:%M} {opening}。")
    if lead in (DAY, 600):
        todo = [text for item, text in CHECKLIST.get(reminder.kind, {}).items() if item not in reminder.ready]
        lines += ["还没准备好的："] * bool(todo) + [f"· {text}" for text in todo]
    if reminder.plan and lead >= 0:
        lines.append(f"方案：{reminder.plan}")
    return f"{headline(reminder.at - now, opening)}：{reminder.title}", "\n".join(lines)
