package app.tickethelper.core

import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftTest {
    private val now = at("2026-12-26 10:00")

    @Test fun 粘贴两个平台的分享内容() {
        val first = Draft().paste("【大麦】某某演唱会-上海站 开售时间：1月10日 12:00 https://m.damai.cn/item?id=1 点击链接打开", now)
        assertEquals("某某演唱会-上海站", first.name)
        assertEquals(at("2027-01-10 12:00"), first.at)
        val both = first.copy(name = "我改的名字").paste("【某某演唱会】https://show.maoyan.com/2，点击查看", now)
        assertEquals("名称不能被覆盖", "我改的名字", both.name)
        assertEquals(at("2027-01-10 12:00"), both.at)
        assertEquals(setOf("大麦", "猫眼"), both.platforms)
        assertEquals(listOf("https://m.damai.cn/item?id=1", "https://show.maoyan.com/2"), both.links)
        assertEquals("重复粘贴不会多出链接", both, both.paste("https://show.maoyan.com/2", now))
    }

    @Test fun 景点只贴官方链接_不改别的() {
        val draft = Draft(Kind.PLACE, name = "故宫博物院", entrance = "微信小程序“故宫博物院”")
        val linked = draft.pasteLinks("【故宫】开售时间：1月10日 12:00 https://wxaurl.cn/a 或 https://www.dpm.org.cn/", now)
        assertEquals(draft.copy(links = listOf("https://wxaurl.cn/a", "https://www.dpm.org.cn/")), linked)
        assertEquals("没有链接就不变", linked, linked.pasteLinks("只有文字", now))
        assertEquals(MAX_LINKS, linked.pasteLinks((1..9).joinToString(" ") { "https://a.cn/$it" }, now).links.size)
    }

    @Test fun 景点按规则推算放票时间() {
        val draft = Draft(Kind.PLACE, name = "故宫博物院", day = day("2027-01-18")).reckon()
        assertEquals(at("2027-01-11 20:00"), draft.at)
        assertEquals("故宫博物院 1月18日", draft.toPlan().title)
        assertNull("不认识的景点要自己填", Draft(Kind.PLACE, name = "某某博物馆", day = day("2027-01-18")).reckon().at)
    }

    @Test fun 火车票按预售期推算起售日期() {
        val draft = Draft(Kind.RAIL, name = "北京 → 成都", day = day("2027-02-05")).reckon()
        assertEquals(day("2027-01-22"), draft.date)
        assertTrue("起售时间" in draft.problem(now)!!)
        assertEquals("北京 → 成都 2月5日", draft.copy(time = LocalTime.of(12, 30)).toPlan().title)
    }

    @Test fun 填得不对时说清楚原因() {
        val ready = Draft(name = "演唱会", date = day("2027-01-10"), time = LocalTime.NOON)
        assertNull(ready.problem(now))
        for ((draft, reason) in listOf(
            Draft() to "名称", Draft(Kind.PLACE) to "景点", Draft(Kind.RAIL) to "从哪到哪", Draft(Kind.RAIL, "北京 → 上海") to "乘车日期",
            ready.copy(time = null) to "开售时间", ready.copy(date = day("2026-12-25")) to "已经过去了",
        )) assertTrue(reason, reason in draft.problem(now)!!)
    }

    @Test fun 修改已有的提醒() {
        val plan = Plan(Kind.SHOW, "演唱会", at("2027-01-10 12:00"), listOf("大麦"), listOf("https://m.damai.cn/1"), note = "先抢看台", ready = setOf("login"))
        assertEquals(plan, Draft(plan).toPlan())
    }
}
