"""把一条开售提醒导出成日历文件（.ics），加进手机日历后，电脑没开也能提醒。"""

from __future__ import annotations

import time

from .reminders import STAGES, Reminder
from .sales import OPENING, advice

LENGTH = 900  # 日历上占 15 分钟


def calendar(reminder: Reminder) -> str:
    details = [reminder.plan and f"方案：{reminder.plan}", *reminder.links]
    lines = [
        "BEGIN:VCALENDAR",
        "VERSION:2.0",
        "PRODID:-//ticket-helper//ticket-helper//ZH",
        "BEGIN:VEVENT",
        f"UID:{reminder.id}@ticket-helper",
        f"DTSTAMP:{utc(time.time())}",
        f"DTSTART:{utc(reminder.at)}",
        f"DTEND:{utc(reminder.at + LENGTH)}",
        f"SUMMARY:{escape(f'{OPENING[reminder.kind]}：{reminder.title}')}",
        f"LOCATION:{escape(reminder.where)}",
        f"DESCRIPTION:{escape(chr(10).join(line for line in details if line))}",
    ]
    for lead in STAGES[reminder.kind]:
        lines += [
            "BEGIN:VALARM",
            "ACTION:DISPLAY",
            f"DESCRIPTION:{escape(advice(reminder, lead))}",
            f"TRIGGER:{'-' if lead > 0 else ''}PT{abs(lead) // 60}M",
            "END:VALARM",
        ]
    lines += ["END:VEVENT", "END:VCALENDAR"]
    return "".join(f"{fold(line)}\r\n" for line in lines)


def utc(timestamp: float) -> str:
    return time.strftime("%Y%m%dT%H%M%SZ", time.gmtime(timestamp))


def escape(text: str) -> str:
    for char in "\\;,":
        text = text.replace(char, f"\\{char}")
    return text.replace("\r\n", "\n").replace("\n", "\\n")


def fold(line: str) -> str:
    """日历格式要求每行不超过 75 字节，长行折到下一行、行首加空格；不能把一个汉字切成两半。"""
    pieces, size = [""], 0
    for char in line:
        width = len(char.encode())
        if size + width > 74:
            pieces.append("")
            size = 0
        pieces[-1] += char
        size += width
    return "\r\n ".join(pieces)
