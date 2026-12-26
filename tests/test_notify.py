import io
import json
import unittest
import urllib.error
from unittest import mock

from ticket_helper.notify import PushFailed, push, targets

URL = "https://kyfw.12306.cn/x"


class 推送(unittest.TestCase):
    def send(self, channel, target, reply=b'{"code": 0}', **options):
        with mock.patch("urllib.request.urlopen", return_value=io.BytesIO(reply)) as urlopen:
            push(channel, target, "有票", "G101\nG103", URL, **options)
        request, = urlopen.call_args.args
        return request.full_url, json.loads(request.data)

    def test_Bark(self):
        for target in ("https://api.day.app/KEY", "https://api.day.app/KEY/推送内容/", "KEY"):
            address, payload = self.send("bark", target, b'{"code": 200}')
            self.assertEqual(address, "https://api.day.app/push")
            self.assertEqual((payload["device_key"], payload["title"], payload["url"]), ("KEY", "有票", URL))

    def test_紧急的提醒让手机连续响铃(self):
        self.assertNotIn("call", self.send("bark", "KEY")[1])
        self.assertEqual(self.send("bark", "KEY", urgent=True)[1]["call"], "1")
        self.assertNotIn("call", self.send("serverchan", "SCT1", urgent=True)[1])

    def test_可以填多部手机(self):
        self.assertEqual(targets(" KEY1，https://api.day.app/KEY2\nKEY3; "), ["KEY1", "https://api.day.app/KEY2", "KEY3"])
        self.assertEqual(targets(" "), [])

    def test_Server酱三代地址(self):
        for key, address in {
            "SCT123abc": "https://sctapi.ftqq.com/SCT123abc.send",
            "sctp42tabc": "https://42.push.ft07.com/send/sctp42tabc.send",
            "scx-7-AbC": "https://7.max.ft07.com/scx-7-AbC.send",
        }.items():
            sent, payload = self.send("serverchan", key)
            self.assertEqual(sent, address)
            self.assertIn("G101\n\nG103", payload["desp"])

    def test_群机器人(self):
        for host in ("qyapi.weixin.qq.com", "oapi.dingtalk.com"):
            _, payload = self.send("robot", f"https://{host}/hook?key=1", b'{"errcode": 0}')
            self.assertEqual(payload["text"]["content"], f"【购票助手】有票\nG101\nG103\n{URL}")
        _, payload = self.send("robot", "https://open.feishu.cn/open-apis/bot/v2/hook/1")
        self.assertIn("G101", payload["content"]["text"])

    def test_地址不对不发送(self):
        for channel, target in [
            ("bark", "http://api.day.app/KEY"), ("bark", "https://api.day.app/"),
            ("serverchan", "SCT/../x"), ("robot", "https://qyapi.weixin.qq.com.evil.com/x"),
            ("robot", "http://oapi.dingtalk.com/x"),
        ]:
            with self.subTest(target), mock.patch("urllib.request.urlopen") as urlopen:
                with self.assertRaises(PushFailed):
                    push(channel, target, "有票", "")
                urlopen.assert_not_called()

    def test_对方报错时说明原因且不泄露密钥(self):
        with self.assertRaisesRegex(PushFailed, "keywords not in content"):
            self.send("robot", "https://oapi.dingtalk.com/x", '{"errcode": 310000, "errmsg": "keywords not in content"}'.encode())
        error = urllib.error.HTTPError("https://sctapi.ftqq.com/SECRETKEY.send", 400, "Bad", {}, None)
        with mock.patch("urllib.request.urlopen", side_effect=error):
            with self.assertRaises(PushFailed) as caught:
                push("serverchan", "SECRETKEY", "有票", "")
        self.assertNotIn("SECRETKEY", str(caught.exception))


if __name__ == "__main__":
    unittest.main()
