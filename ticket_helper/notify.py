"""手机推送：Bark（iPhone）、Server酱（微信）、企业微信/钉钉/飞书群机器人。

推送内容只有票务信息和用户自己写的抢票方案，不含账号、证件等个人信息。
"""

from __future__ import annotations

import json
import re
import urllib.error
import urllib.request
from urllib.parse import urlsplit

CHANNELS = {"bark": "Bark", "serverchan": "Server酱", "robot": "群机器人"}


class PushFailed(Exception):
    """推送没发出去，内容直接给用户看。"""


def targets(text: str) -> list[str]:
    """一个框里可以填多个地址，让几部手机同时收到；用空格、逗号或换行隔开。"""
    return [target for target in re.split(r"[\s,，;；]+", text) if target]


def push(channel: str, target: str, title: str, body: str, url: str = "", urgent: bool = False) -> None:
    """发一条推送；失败抛 PushFailed。urgent 是几十秒内就要动手的事，手机会连续响铃。"""
    address, payload = {"bark": bark, "serverchan": serverchan, "robot": robot}[channel](
        target.strip(), title, body, url
    )
    if urgent and channel == "bark":
        payload["call"] = "1"  # 铃声循环约 30 秒
    request = urllib.request.Request(
        address,
        data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json; charset=utf-8"},
    )
    name = CHANNELS[channel]
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            reply = json.load(response)
    except urllib.error.HTTPError as error:
        raise PushFailed(f"{name}推送失败（HTTP {error.code}），请检查填写的内容") from error
    except (OSError, ValueError) as error:
        raise PushFailed(f"{name}推送失败：{error}") from error
    # Bark 成功是 code 200，其余几家是 code 或 errcode 为 0。
    code = reply.get("errcode", reply.get("code", 0))
    if code not in (0, 200):
        reason = reply.get("errmsg") or reply.get("message") or reply.get("msg") or code
        raise PushFailed(f"{name}推送失败：{reason}")


def bark(target: str, title: str, body: str, url: str) -> tuple[str, dict]:
    """target 可以是 App 里复制的完整链接，也可以只是 key。"""
    link = urlsplit(target if "://" in target else f"https://api.day.app/{target}")
    key = link.path.strip("/").split("/")[0]
    if link.scheme != "https" or not key:
        raise PushFailed("Bark 链接不对，应该像 https://api.day.app/你的key")
    payload = {
        "device_key": key,
        "title": title,
        "body": body,
        "group": "购票助手",
        "level": "timeSensitive",
    }
    if url:
        payload["url"] = url
    return f"https://{link.netloc}/push", payload


def serverchan(target: str, title: str, body: str, url: str) -> tuple[str, dict]:
    if not re.fullmatch(r"[\w-]+", target):
        raise PushFailed("Server酱 SendKey 不对，应该是官网复制的一串字母和数字")
    # 三代产品的 SendKey 前缀不同，推送域名也不同。
    if v3 := re.match(r"sctp(\d+)t", target):
        address = f"https://{v3[1]}.push.ft07.com/send/{target}.send"
    elif v4 := re.match(r"scx-(\d+)-", target):
        address = f"https://{v4[1]}.max.ft07.com/{target}.send"
    else:
        address = f"https://sctapi.ftqq.com/{target}.send"
    # 正文是 Markdown，换行要空一行才生效。
    text = body.replace("\n", "\n\n") + (f"\n\n[打开官方页面]({url})" if url else "")
    return address, {"title": title, "desp": text}


def robot(target: str, title: str, body: str, url: str) -> tuple[str, dict]:
    host = urlsplit(target).netloc
    # 每条都带“购票助手”，钉钉机器人的“自定义关键词”填它即可。
    text = "\n".join(part for part in (f"【购票助手】{title}", body, url) if part)
    if target.startswith("https://") and host in ("qyapi.weixin.qq.com", "oapi.dingtalk.com"):
        return target, {"msgtype": "text", "text": {"content": text}}
    if target.startswith("https://") and host == "open.feishu.cn":
        return target, {"msg_type": "text", "content": {"text": text}}
    raise PushFailed("只支持企业微信、钉钉、飞书群机器人的 Webhook 地址")
