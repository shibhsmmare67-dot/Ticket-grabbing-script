package app.tickethelper.core

import java.net.UnknownHostException
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val DAY1 = day("2026-12-30")
private val SOLD_OUT = listOf(train("二等座" to "无", bookable = false))
private val AVAILABLE = listOf(train("二等座" to "有"))

class MonitorTest {
    private val trip = Trip(BEIJING_STATION, SHANGHAI, setOf(DAY1), setOf("二等座", "一等座"))

    private object TimeUp : Exception()

    private var time = 0L
    private var end = 0L
    private var replies = mutableListOf<Any>()
    private val calls = mutableListOf<Pair<Long, LocalDate>>()
    private val notices = mutableListOf<Notice>()
    private val memory = object : Memory {
        override var queriedAt = 0L
        override var refusedAt = 0L
    }
    private var monitor = newMonitor()

    /** 按顺序给出预设的结果，最后一个一直重复。 */
    private fun newMonitor() = Monitor(
        railway = { _, _, day ->
            calls += time to day
            when (val reply = if (replies.size > 1) replies.removeAt(0) else replies[0]) {
                is Exception -> throw reply
                else -> @Suppress("UNCHECKED_CAST") (reply as List<Train>)
            }
        },
        now = { time },
        memory = memory,
        notify = { notices += it },
        io = Dispatchers.Unconfined,
    )

    /** 用假时钟跑完一段时间的监控，返回每次查询的时刻。 */
    private fun run(start: String, vararg answers: Any, length: Long = HOUR, trip: Trip = this.trip): List<Long> {
        time = at(start)
        replies = answers.toMutableList()
        resume(length, trip)
        return calls.map { it.first }
    }

    private fun resume(length: Long, trip: Trip = this.trip) = runBlocking {
        end = time + length
        try {
            monitor.run(trip) {
                time = it
                if (time >= end) throw TimeUp
            }
        } catch (_: TimeUp) {
        }
    }

    private fun gaps(moments: List<Long>) = moments.zipWithNext { a, b -> (b - a) / SECOND }

    @Test fun 填错时说清楚原因() {
        val today = day("2026-12-26")
        assertNull(trip.problem(today))
        for ((bad, reason) in listOf(
            trip.copy(from = null) to "选择出发站", trip.copy(to = BEIJING_STATION) to "不能相同",
            trip.copy(dates = setOf(day("2026-12-25"))) to "今天或以后", trip.copy(seats = emptySet()) to "席别",
            trip.copy(earliest = LocalTime.of(12, 0), latest = LocalTime.of(8, 0)) to "最早出发",
        )) assertTrue(reason, reason in bad.problem(today)!!)
    }

    @Test fun 筛选车次() {
        val train = AVAILABLE.single()
        assertTrue(fits(train, trip))
        assertTrue(fits(train, trip.copy(kinds = setOf("G"))))
        assertFalse(fits(train, trip.copy(kinds = setOf("D"))))
        assertFalse(fits(train, trip.copy(earliest = LocalTime.of(7, 0))))
        assertFalse("这趟车没有硬卧", fits(train, trip.copy(seats = setOf("硬卧"))))
        assertFalse("北京南不是北京站", fits(train, trip.copy(sameCity = false)))
        assertTrue(fits(train, trip.copy(codes = "g101，G103", kinds = setOf("D"), earliest = LocalTime.of(7, 0))))
        assertFalse(fits(train, trip.copy(codes = "G103")))
    }

    @Test fun 能不能买() {
        val train = train("二等座" to "2", "一等座" to "有")
        assertEquals(listOf("一等座", "二等座"), buyable(train, trip.copy(people = 2)))
        assertEquals(listOf("一等座"), buyable(train, trip.copy(people = 3)))
        assertEquals(emptyList<String>(), buyable(train.copy(bookable = false), trip))
    }

    @Test fun 固定间隔查询_而且不能低于一分钟() {
        assertEquals(setOf(60L), gaps(run("2026-12-26 10:00", SOLD_OUT, trip = trip.copy(interval = 1))).toSet())
        assertEquals(60, calls.size)
        calls.clear()
        assertEquals(setOf(300L), gaps(run("2026-12-26 12:00", SOLD_OUT, trip = trip.copy(interval = 5 * MINUTE))).toSet())
    }

    @Test fun 刚查过就换条件重新开始_不会多查() {
        val queried = run("2026-12-26 10:00", AVAILABLE, length = 1).single()
        for ((later, count) in listOf(1L to 1, 30L to 1, 59L to 1, 60L to 2)) {
            time = queried + later * SECOND
            resume(1, trip.copy(people = 2))
            assertEquals(count, calls.size)
        }
        assertEquals("不多查，但每次都按新条件重新判断", List(5) { NoticeKind.HIT }, notices.map { it.kind })
    }

    @Test fun 同一张票只通知一次_消失后再出现会再通知() {
        run("2026-12-26 10:00", SOLD_OUT, AVAILABLE, AVAILABLE, SOLD_OUT, AVAILABLE)
        assertEquals(listOf(NoticeKind.TIP, NoticeKind.HIT, NoticeKind.GONE, NoticeKind.HIT), notices.map { it.kind })
        assertTrue("候补" in notices[0].body)
        assertEquals("有票：12月30日 周三 G101", notices[1].title)
        assertEquals(DAY1, notices[1].day)
        assertEquals("G101 北京南 06:20 → 上海虹桥 11:58  二等座 有", notices[1].body)
        assertEquals("票没了：12月30日 周三 G101" to DAY1, notices[2].title to notices[2].day)
    }

    @Test fun 被拒绝后立刻停止并通知_半小时内不能再开始() {
        assertEquals(1, run("2026-12-26 10:00", Refused("12306 拒绝了查询（HTTP 403）")).size)
        assertEquals(Phase.STOPPED, monitor.state.value.phase)
        assertFalse(monitor.state.value.active)
        assertEquals(listOf(NoticeKind.WARNING), notices.map { it.kind })

        replies = mutableListOf(SOLD_OUT)
        for ((minutes, count) in listOf(1 to 1, 29 to 1, 30 to 2)) {
            monitor = newMonitor() // 重启 App 也绕不过去
            time = at("2026-12-26 10:00") + minutes * MINUTE
            resume(1)
            assertEquals("$minutes 分钟后", count, calls.size)
        }
    }

    @Test fun 重启后也隔满一分钟才查() {
        val queried = run("2026-12-26 10:00", SOLD_OUT, length = 1).single()
        monitor = newMonitor()
        time = queried + 20 * SECOND
        resume(30 * SECOND)
        assertEquals(Phase.WAITING, monitor.state.value.phase)
        assertEquals(1, calls.size)
        resume(15 * SECOND)
        assertEquals(listOf(queried, queried + MINUTE), calls.map { it.first })
    }

    @Test fun 失败时越查越慢_恢复后回到正常间隔() {
        val slow = gaps(run("2026-12-26 10:00", Unavailable("断网"), length = 5000 * SECOND))
        assertEquals(listOf<Long>(120, 240, 480, 900, 900, 900, 900), slow)
        assertEquals("只提醒一次", listOf(NoticeKind.WARNING), notices.map { it.kind })
        calls.clear()
        assertEquals(listOf<Long>(120, 60, 60), gaps(run("2026-12-26 15:00", Unavailable("断网"), SOLD_OUT, length = 300 * SECOND)))
    }

    @Test fun 手机没网时照常每分钟试一次_也不吵用户() {
        val slow = gaps(run("2026-12-26 10:00", Offline(UnknownHostException()), length = 10 * MINUTE))
        assertEquals(setOf(60L), slow.toSet())
        assertEquals("手机没有网络，10:10 再查", monitor.state.value.summary(time - MINUTE))
        assertEquals(emptyList<Notice>(), notices)
    }

    @Test fun 夜间维护不查询() {
        val hours = run("2026-12-26 00:58", SOLD_OUT, length = 5 * HOUR).map { beijing(it).hour }.toSet()
        assertEquals(setOf(0, 5), hours)
    }

    @Test fun 没起售不查询_到点马上开始() {
        // 1 月 9 日的票在 12 月 26 日起售
        val later = trip.copy(dates = setOf(day("2027-01-09")), saleTime = LocalTime.of(12, 30))
        assertEquals(at("2026-12-26 12:30"), run("2026-12-26 10:00", AVAILABLE, length = 3 * HOUR, trip = later).first())
    }

    @Test fun 多个日期各自到点起查() {
        val both = trip.copy(dates = setOf(day("2027-01-09"), DAY1), saleTime = LocalTime.of(12, 30))
        val start = run("2026-12-26 12:29:30", SOLD_OUT, length = MINUTE, trip = both).first()
        // 30 秒前刚查过的 DAY1 不重复查
        assertEquals(listOf(start to DAY1, start + 30 * SECOND to day("2027-01-09")), calls)
        assertEquals(listOf(DAY1, day("2027-01-09")), monitor.state.value.boards.map { it.day })
    }

    @Test fun 日期过了就结束() {
        run("2026-12-26 23:59", SOLD_OUT, length = 10 * MINUTE, trip = trip.copy(dates = setOf(day("2026-12-26"))))
        assertEquals(Phase.STOPPED, monitor.state.value.phase)
    }

    @Test fun 刚查到的票才算有票() {
        fun board(day: String, checkedAt: Long, open: Boolean) =
            Board(day(day), checkedAt, listOf(Row(train("二等座" to "有"), true, if (open) listOf("二等座") else emptyList())))
        val state = MonitorState(boards = listOf(board("2026-12-30", 0, true), board("2026-12-31", MINUTE, false), board("2027-01-01", 5 * MINUTE, true)))
        fun days(now: Long) = state.found(now).map { it.day }
        assertEquals(listOf(day("2026-12-30"), day("2027-01-01")), days(5 * MINUTE))
        assertEquals(listOf(day("2027-01-01")), days(FRESH))
        assertEquals(emptyList<LocalDate>(), days(5 * MINUTE + FRESH))
    }

    @Test fun 一句话说清情况() {
        val noon = at("2027-01-08 12:00")
        val row = Row(train("二等座" to "有"), true, listOf("二等座"))
        val state = MonitorState(Phase.RUNNING, "", noon + 35 * SECOND, listOf(Board(day("2027-01-09"), noon, listOf(row, row.copy(buyable = emptyList())))))
        assertEquals("有 1 趟能买，12:00 再查", state.summary(noon))
        assertEquals("有 1 趟能买，35 秒后再查", state.summary(noon, live = true))
        val resting = MonitorState(Phase.RESTING, "12306 夜间维护", at("2027-01-09 05:00"))
        assertEquals("12306 夜间维护，1月9日 周六 05:00 再查", resting.summary(noon, live = true))
        val stopped = state.copy(phase = Phase.STOPPED, message = "监控已停止", nextAt = null)
        assertEquals("不再说有票，那是停下之前的结果", "监控已停止", stopped.summary(noon))
    }
}
