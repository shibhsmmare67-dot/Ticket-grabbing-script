package app.tickethelper.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanTest {
    private val opens = at("2027-01-10 12:00")

    /** 依次走到这些时刻（相对开售，毫秒），看每次触发了哪些阶段。 */
    private fun fired(plan: Plan, vararg moments: Long): List<List<Long>> {
        var plans = listOf(plan)
        return moments.map { moment ->
            val (rest, due) = takeDue(plans, plan.at + moment)
            plans = rest
            due.map { it.lead }
        }
    }

    @Test fun 各阶段依次触发且不重复() {
        assertEquals(
            listOf(listOf(DAY), listOf(), listOf(10 * MINUTE), listOf(MINUTE), listOf(0L), listOf(-15 * MINUTE), listOf()),
            fired(Plan(Kind.SHOW, "演出", opens), -DAY, -DAY + 1, -10 * MINUTE, -MINUTE, 0, 15 * MINUTE, 16 * MINUTE),
        )
        assertEquals(
            listOf(listOf(), listOf(10 * MINUTE), listOf(MINUTE), listOf(0L), listOf()),
            fired(Plan(Kind.RAIL, "车票", opens), -DAY, -10 * MINUTE, -MINUTE, 0, 15 * MINUTE),
        )
    }

    @Test fun 关机错过几个阶段只补最近一个() {
        assertEquals(listOf(listOf(0L)), fired(Plan(Kind.SHOW, "演出", opens), 5 * MINUTE))
        assertEquals(listOf(listOf(-15 * MINUTE)), fired(Plan(Kind.SHOW, "演出", opens), HOUR))
    }

    @Test fun 临近开售才设_跳过已过的阶段() {
        val plan = Plan(Kind.SHOW, "演出", opens)
        assertEquals(listOf(10 * MINUTE, MINUTE, 0, -15 * MINUTE), plan.rescheduled(opens - HOUR).pending)
        assertEquals(listOf(MINUTE, 0, -15 * MINUTE), plan.rescheduled(opens - 30 * SECOND).pending)
        assertEquals(listOf(-15 * MINUTE), plan.rescheduled(opens).pending)
    }

    @Test fun 不到一分钟就开售时马上开始倒数() {
        val plan = Plan(Kind.RAIL, "车票", opens).rescheduled(opens - 30 * SECOND)
        assertFalse(plan.countingDown)
        val (rest, due) = takeDue(listOf(plan), opens - 30 * SECOND)
        assertEquals(listOf(MINUTE), due.map { it.lead })
        assertTrue(rest.single().countingDown)
        assertFalse(takeDue(rest, opens).first.single().countingDown)
    }

    @Test fun 开售后保留三小时再删除() {
        val plan = Plan(Kind.RAIL, "车票", opens, pending = emptyList())
        assertEquals(listOf(plan), takeDue(listOf(plan), opens + KEEP - 1).first)
        assertEquals(emptyList<Plan>(), takeDue(listOf(plan), opens + KEEP).first)
    }

    @Test fun 现在走到哪个阶段() {
        val plan = Plan(Kind.SHOW, "演出", opens)
        for ((moment, stage) in listOf(-2 * DAY to DAY, -HOUR to DAY, -5 * MINUTE to 10 * MINUTE, -1L to MINUTE, 0L to 0L, HOUR to -15 * MINUTE)) {
            assertEquals(stage, plan.stage(opens + moment))
        }
    }

    @Test fun 开售前后十分钟不能把人带走_火车票不算() {
        val plans = listOf(Plan(Kind.SHOW, "演出", opens), Plan(Kind.RAIL, "车票", opens + HOUR))
        for ((moment, busy) in listOf(-11 * MINUTE to false, -9 * MINUTE to true, 0L to true, 9 * MINUTE to true, 11 * MINUTE to false, HOUR to false)) {
            assertEquals("开售后 ${moment / MINUTE} 分钟", busy, rushing(plans, opens + moment))
        }
        assertFalse(rushing(emptyList(), opens))
    }

    @Test fun 下一次提醒的时刻() {
        assertNull(nextMoment(emptyList()))
        val soon = Plan(Kind.RAIL, "车票", opens)
        assertEquals(opens - 10 * MINUTE, nextMoment(listOf(soon, Plan(Kind.RAIL, "晚一点", opens + 1))))
        assertEquals(opens - DAY, nextMoment(listOf(soon, Plan(Kind.SHOW, "演出", opens))))
        assertNull(nextMoment(listOf(soon.copy(pending = emptyList()))))
    }
}
