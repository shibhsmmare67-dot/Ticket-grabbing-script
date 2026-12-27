package app.tickethelper.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SalesTest {
    private val now = at("2027-01-08 10:00")
    private val opens = at("2027-01-10 12:00")
    private val plan = Plan(
        Kind.SHOW, "某某演唱会", opens, platforms = listOf("大麦", "猫眼"), links = listOf(DAMAI),
        note = "先抢 880", ready = setOf("login", "pay"),
    )

    @Test fun 认得官方域名和子域名() {
        for ((url, name) in mapOf(
            DAMAI to "大麦", "https://detail.damai.cn/item.htm?id=1" to "大麦", "HTTPS://M.DAMAI.CN" to "大麦",
            MAOYAN to "猫眼", "https://m.piaoxingqiu.com/content/1" to "票星球",
            "https://wap.showstart.com:443/event/1" to "秀动", "https://app.livelab.com.cn/#/" to "纷玩岛",
            "https://show.bilibili.com/platform/detail.html?id=1" to "会员购",
            "https://kyfw.12306.cn/otn/leftTicket/init" to "12306",
        )) assertEquals(url, name, platformOf(url)?.name)
    }

    @Test fun 不把仿冒网站当成官方() {
        for (url in listOf(
            "https://damai.cn.evil.com/item", "https://evildamai.cn/item", "https://damai-cn.com/item",
            "https://damai.cn@evil.com/item", "https://a@damai.cn@evil.com/", "https://evil.com/damai.cn",
            "https://evil.com?damai.cn", "https://evil.com\\@damai.cn", "https://www.bilibili.com/video/1",
            "https://m.tb.cn/h.abc", "javascript://damai.cn/%0aalert(1)", "https://[", "",
        )) assertEquals(url, null, platformOf(url))
    }

    @Test fun 从分享内容找出名称和链接() {
        for ((text, title, links) in listOf(
            Triple("【某某演唱会-上海站】${DAMAI}点击链接打开", "某某演唱会-上海站", listOf(DAMAI)),
            Triple("【大麦网】$DAMAI 「某某演唱会 上海站」点击链接打开", "某某演唱会 上海站", listOf(DAMAI)),
            Triple("某某《巡回》演唱会 上海站\n$DAMAI。\n$MAOYAN, $DAMAI", "某某《巡回》演唱会 上海站", listOf(DAMAI, MAOYAN)),
            Triple(DAMAI, "", listOf(DAMAI)),
            Triple("$DAMAI 点击链接直接打开", "", listOf(DAMAI)),
            Triple("残缺的链接 https://[大麦]", "残缺的链接", listOf()),
            Triple("只有名称", "只有名称", listOf()),
            Triple("开售时间：1月10日 12:00\n某某音乐节", "某某音乐节", listOf()),
            Triple("", "", listOf()),
        )) {
            val shared = readShare(text, now)
            assertEquals(text, title to links, shared.title to shared.links)
        }
    }

    @Test fun 认出开售时间() {
        for ((text, moment) in mapOf(
            "开售时间：1月10日 12:00" to "2027-01-10 12:00",
            "开票时间: 2027年1月10日（周日）12:00" to "2027-01-10 12:00",
            "将于1月10日 中午12:00正式开票" to "2027-01-10 12:00",
            "1月10日下午2点开抢" to "2027-01-10 14:00",
            "开抢：2027-01-10 晚上8:30" to "2027-01-10 20:30",
            "放票时间 12月30日 20：00" to "2026-12-30 20:00", // 上个月的，照实显示，由界面提示已经过去
        )) assertEquals(text, at(moment), readSaleTime(text, now))
        assertEquals("没写年份时跨年", at("2027-01-05 11:00"), readSaleTime("1月5日 11:00 开售", at("2026-12-26 10:00")))
        for (text in listOf("演出时间：1月10日 19:30", "开售时间待定", "开售时间：13月40日 12:00", "开售时间：1月10日 25:00")) {
            assertEquals(text, null, readSaleTime(text, now))
        }
    }

    @Test fun 发给同伴的文字能原样认回来() {
        val shared = readShare(plan.copy(links = listOf(DAMAI, MAOYAN)).shareText(), now)
        assertEquals(Shared("某某演唱会", listOf("大麦", "猫眼"), listOf(DAMAI, MAOYAN), opens), shared)
    }

    @Test fun 每个平台配上自己的链接() {
        val fake = "https://damai.cn.evil.com/x"
        val targets = plan.copy(links = listOf(fake, DAMAI, "https://a.kktix.cc/events/b")).targets
        assertEquals(
            listOf(
                Target("大麦", "cn.damai", DAMAI), Target("猫眼", "com.sankuai.movie", null),
                Target("damai.cn.evil.com", null, fake), Target("a.kktix.cc", null, "https://a.kktix.cc/events/b"),
            ),
            targets,
        )
        assertEquals("大麦、猫眼", plan.where)
        assertEquals("官方购票页面", Plan(Kind.SHOW, "演出", opens).where)
    }

    @Test fun 景点在微信里约_打开时复制好要搜的名字() {
        fun search(entrance: String) = Plan(Kind.PLACE, "某某博物馆 1月18日", opens, entrance = entrance).targets.single().run {
            assertEquals("微信" to WECHAT, name to appId)
            search
        }
        assertEquals(
            listOf("故宫博物院", "国家博物馆", "天安门广场预约参观", "陕西历史博物馆", "三星堆博物馆", "南京博物院"),
            PLACES.map { search(it.entrance) },
        )
        for ((entrance, name) in mapOf(
            "微信搜索“天坛”小程序" to "天坛", "微信公众号：苏州博物馆" to "苏州博物馆", "微信" to "某某博物馆", "微信小程序" to "某某博物馆",
        )) assertEquals(entrance, name, search(entrance))
        assertEquals(emptyList<Target>(), Plan(Kind.PLACE, "公园", opens, entrance = "官网").targets)
    }

    @Test fun 认得小程序的链接_别的微信链接不要() {
        for (link in listOf("https://wxaurl.cn/aBc123", "https://wxmpurl.cn/aBc123", "weixin://dl/business/?t=aBc123", "weixin://dl/business/?appid=wx1&path=a")) {
            assertEquals("微信小程序", siteName(link))
            assertEquals(listOf(link), readShare("【某某博物馆】点击 $link 预约", now).links)
        }
        for (link in listOf("https://wxaurl.cn.evil.com/a", "https://evil.com/wxaurl.cn", "https://evilwxaurl.cn/a")) assertFalse(link, isMiniProgram(link))
        assertEquals(emptyList<String>(), readShare("weixin://dl/scan weixin://dl/business/x", now).links)
    }

    @Test fun 点通知直接去的地方() {
        val mini = "https://wxaurl.cn/aBc123"
        val museum = "https://ticket.example.com/book"
        val place = Plan(Kind.PLACE, "故宫博物院", opens, entrance = PLACES[0].entrance)
        assertEquals("微信", place.direct?.name)
        val linked = place.copy(links = listOf(mini, museum, DAMAI))
        assertEquals(Target("微信小程序", null, mini), linked.direct)
        assertEquals(
            listOf("微信小程序" to null, "ticket.example.com" to null, "大麦" to "cn.damai", "微信" to WECHAT),
            linked.targets.map { it.name to it.appId },
        )
        assertEquals(
            "复制了名字要让人知道",
            listOf("打开微信小程序", "打开ticket.example.com", "打开大麦", "复制名字并打开微信"), linked.targets.map { it.label },
        )
        assertEquals("有链接也要写明去哪约", "微信小程序“故宫博物院”", linked.where)
        assertEquals("演出在两个平台抢，不知道去哪个", null, plan.direct)
        assertEquals(Target("大麦", "cn.damai", DAMAI), plan.copy(platforms = listOf("大麦")).direct)
        assertEquals(RAILWAY, Plan(Kind.RAIL, "车票", opens).direct)
        assertEquals(null, Plan(Kind.PLACE, "公园", opens).direct)
    }

    @Test fun 去买某一天的火车票_官网链接填好了路线和日期() {
        val trip = Trip(BEIJING_STATION, SHANGHAI)
        val target = railway(trip, day("2027-02-05"))
        assertEquals("铁路12306" to "com.MobileTicket", target.name to target.appId)
        assertEquals(
            "https://kyfw.12306.cn/otn/leftTicket/init?linktypeid=dc&fs=%E5%8C%97%E4%BA%AC,BJP&ts=%E4%B8%8A%E6%B5%B7,SHH&date=2027-02-05&flag=N,N,Y",
            target.link,
        )
        assertEquals(RAILWAY, railway(trip, null))
        assertEquals(RAILWAY, railway(Trip(), day("2027-02-05")))
    }

    @Test fun 每个阶段都有文案() {
        for (kind in Kind.entries) for (lead in kind.leads) {
            val message = message(Plan(kind, "名称{where}", opens, note = "{0}"), lead, opens - lead)
            assertTrue(message.body.isNotEmpty())
            assertTrue(message.title.endsWith("：名称{where}"))
        }
    }

    @Test fun 标题按实际剩余时间() {
        for ((left, text) in mapOf(
            DAY - 20 to "还有 24 小时开售", 90 * MINUTE to "还有 1 小时开售", 598 * SECOND to "还有 10 分钟开售",
            230 * SECOND to "还有 3 分钟开售", 58 * SECOND to "还有 1 分钟开售", 20 * SECOND to "还有 20 秒开售",
            -20L to "开售了", -15 * MINUTE - 100 to "已开售 15 分钟",
        )) assertEquals(text, headline(left, "开售"))
    }

    @Test fun 提前一天列出没准备好的() {
        val (title, body) = message(plan, DAY, opens - DAY)
        assertEquals("还有 24 小时开售：某某演唱会", title)
        assertTrue("1月10日 周日 12:00 开售" in body)
        assertTrue(CHECKLIST.getValue(Kind.SHOW).getValue("people") in body)
        assertFalse(CHECKLIST.getValue(Kind.SHOW).getValue("login") in body)
        val done = plan.copy(ready = CHECKLIST.getValue(Kind.SHOW).keys)
        assertFalse("还没准备好的" in message(done, DAY, opens - DAY).body)
    }

    @Test fun 开售前写明去哪抢和方案_开售后提醒走官方候补() {
        assertTrue("打开大麦、猫眼" in message(plan, 10 * MINUTE, opens - 10 * MINUTE).body)
        assertTrue("方案：先抢 880" in message(plan, MINUTE, opens - MINUTE).body)
        val (title, body) = message(plan, -15 * MINUTE, opens + 15 * MINUTE)
        assertEquals("已开售 15 分钟：某某演唱会", title)
        assertTrue("候补" in body && "缺货登记" in body && "方案" !in body)
    }

    @Test fun 景点规则都能用() {
        for (place in PLACES) assertTrue(place.name.isNotEmpty() && place.entrance.isNotEmpty() && place.ahead in 1..30)
        val plan = Plan(Kind.PLACE, "故宫博物院 1月17日", opens, entrance = PLACES[0].entrance)
        assertTrue("打开微信小程序“故宫博物院”" in message(plan, 10 * MINUTE, opens - 10 * MINUTE).body)
        assertEquals("还有 24 小时放票：故宫博物院 1月17日", message(plan, DAY, opens - DAY).title)
    }
}
