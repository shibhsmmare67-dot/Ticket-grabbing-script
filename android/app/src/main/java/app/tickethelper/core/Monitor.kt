/**
 * 余票监控：定时查询，出现符合条件的票就通知。
 *
 * 为了账号和网络安全，下面几条写死在代码里：
 * - 同一天的余票查到一次后，至少隔 [MIN_INTERVAL] 才再查，反复点“开始”也一样；
 * - 12306 明确拒绝时立刻停止，不换身份、不重试，[COOLDOWN] 内也不能再开始；
 * - 上面两条重启 App 也绕不过去，见 [Memory]；
 * - 查询失败后间隔逐次翻倍，最长 [MAX_BACKOFF]；手机没网时请求没发出去，不算；
 * - 夜间维护时段和还没起售的日期不查询。
 */
package app.tickethelper.core

import java.io.Serializable
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

const val MIN_INTERVAL = MINUTE
const val MAX_BACKOFF = 15 * MINUTE
const val COOLDOWN = 30 * MINUTE

/** 这么久以前查到的票，多半已经没了。 */
const val FRESH = 10 * MINUTE

const val MAX_DATES = 5
const val MAX_PEOPLE = 5

/** 没填起售时刻时，起售当天从维护结束后开始查。 */
private val DEFAULT_SALE_TIME = LocalTime.of(5, 0)

private const val WAITLIST_ADVICE =
    "建议现在就去铁路12306 App 提交候补：提交越早、选的车次和日期越多，兑现机会越大。"

/** 用户填的行程，也就是监控的条件。 */
data class Trip(
    val from: Station? = null,
    val to: Station? = null,
    val dates: Set<LocalDate> = emptySet(),
    val seats: Set<String> = setOf("二等座"),
    val kinds: Set<String> = emptySet(), // 空的就是都可以
    val codes: String = "", // 指定了车次，就不再看车型和时间段
    val earliest: LocalTime = LocalTime.MIN,
    val latest: LocalTime = LocalTime.of(23, 59),
    val people: Int = 1,
    val sameCity: Boolean = true,
    val saleTime: LocalTime? = null,
    val interval: Long = MIN_INTERVAL,
) : Serializable {
    /** 填得不对的地方，直接给用户看；没问题就返回 null。 */
    fun problem(today: LocalDate): String? = when {
        from == null || to == null -> "请从列表里选择出发站和到达站"
        from == to -> "出发站和到达站不能相同"
        dates.none { it >= today } -> "请至少选一个今天或以后的乘车日期"
        seats.isEmpty() -> "请至少选择一种席别"
        earliest > latest -> "最早出发要早于最晚出发"
        else -> null
    }
}

/** 这趟车是不是用户想坐的，先不管有没有票。 */
fun fits(train: Train, trip: Trip): Boolean {
    if (!trip.sameCity && (train.fromCode != trip.from?.code || train.toCode != trip.to?.code)) return false
    if (train.seats.isNotEmpty() && trip.seats.none { it in train.seats }) return false
    val codes = Regex("[A-Z]?\\d+").findAll(trip.codes.uppercase()).map { it.value }.toSet()
    if (codes.isNotEmpty()) return train.code in codes
    if (trip.kinds.isNotEmpty() && kindOf(train.code) !in trip.kinds) return false
    return train.depart in trip.earliest.label()..trip.latest.label()
}

/** 这趟车现在能买到的、用户想要的席别。 */
fun buyable(train: Train, trip: Trip): List<String> =
    if (!train.bookable || !fits(train, trip)) emptyList()
    else SEATS.keys.filter { it in trip.seats && enough(train.seats[it], trip.people) }

data class Row(val train: Train, val fits: Boolean, val buyable: List<String>)

data class Board(val day: LocalDate, val checkedAt: Long, val rows: List<Row>) {
    /** 有几趟能买。 */
    val open get() = rows.count { it.buyable.isNotEmpty() }
}

enum class Phase { IDLE, RUNNING, WAITING, RESTING, RETRYING, STOPPED }

data class MonitorState(
    val phase: Phase = Phase.IDLE,
    val message: String = "",
    val nextAt: Long? = null,
    val boards: List<Board> = emptyList(),
) {
    val active get() = phase != Phase.IDLE && phase != Phase.STOPPED
}

/** 刚查到有票的日期。 */
fun MonitorState.found(now: Long): List<Board> = boards.filter { it.open > 0 && now - it.checkedAt < FRESH }

/** 一句话说清监控的情况：有 2 趟能买，10:05 再查。[live] 的会一直刷新，就写成“35 秒后再查”。 */
fun MonitorState.summary(now: Long, live: Boolean = false): String {
    val open = boards.sumOf { it.open }
    return listOfNotNull(
        message.ifEmpty { null },
        "有 $open 趟能买".takeIf { active && open > 0 }, // 停下以后，手里的结果很快就过时了
        nextAt?.let { next ->
            val seconds = (next - now + SECOND - 1) / SECOND
            if (live && seconds < 100) "${seconds.coerceAtLeast(0)} 秒后再查" else "${momentLabel(next, now)} 再查"
        },
    ).joinToString("，")
}

/** 有票、票又没了、建议候补、出了问题。 */
enum class NoticeKind { HIT, GONE, TIP, WARNING }

/** 前两种带着乘车日期 [day]，几天同时有票时各发一条。 */
data class Notice(val kind: NoticeKind, val title: String, val body: String, val day: LocalDate? = null)

/** 重启 App 也要记得的两个时刻。 */
interface Memory {
    var queriedAt: Long
    var refusedAt: Long
}

/** 被 12306 拒绝后还在冷却的话，返回给用户看的说明。 */
fun Memory.coolingDown(now: Long): String? {
    val left = refusedAt + COOLDOWN - now
    return if (left in 1..COOLDOWN) "12306 刚拒绝过查询，再等 ${(left + MINUTE - 1) / MINUTE} 分钟才能开始" else null
}

class Monitor(
    private val railway: TrainSource,
    private val now: () -> Long,
    private val memory: Memory,
    private val notify: (Notice) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow(MonitorState())
    val state: StateFlow<MonitorState> = _state.asStateFlow()

    private val recent = mutableMapOf<Triple<String, String, LocalDate>, Pair<Long, List<Train>>>()

    fun reset() {
        _state.value = MonitorState()
    }

    fun fail(message: String) = set(Phase.STOPPED, message)

    /** 一直循环，取消协程就停止。[sleepUntil] 等到某个时刻，怎么等由外面决定，手机可能要去休眠。 */
    suspend fun run(trip: Trip, sleepUntil: suspend (Long) -> Unit) {
        val known = mutableMapOf<LocalDate, Set<Pair<String, String>>>() // 上一轮能买的（车次，席别）
        val soldOut = mutableListOf<LocalDate>() // 第一次查就没票、还没建议候补的日期
        var failures = 0
        memory.coolingDown(now())?.let { return set(Phase.STOPPED, it) }
        _state.value = MonitorState(Phase.RUNNING, "正在查询")
        val free = memory.queriedAt + MIN_INTERVAL
        if (recent.isEmpty() && free - now() in 1..MIN_INTERVAL) { // App 刚重启过，手里没有上次的结果
            set(Phase.WAITING, "刚查过，等一会儿再查", free)
            sleepUntil(free)
        }
        while (true) {
            val now = now()
            val today = beijing(now).toLocalDate()
            val opens = trip.dates.filter { it >= today }.sorted()
                .associateWith { momentOf(saleDay(it), trip.saleTime ?: DEFAULT_SALE_TIME) }
            val onSale = opens.filterValues { it <= now }.keys
            val upcoming = opens.values.filter { it > now }.minOrNull()
            if (opens.isEmpty()) return set(Phase.STOPPED, "乘车日期都已过去，监控结束")

            val resting = maintenanceEnds(now)
            val nextAt: Long
            if (resting != null) {
                nextAt = resting
                set(Phase.RESTING, "12306 夜间维护", nextAt)
            } else if (onSale.isEmpty()) {
                nextAt = checkNotNull(upcoming)
                set(Phase.WAITING, "还没起售", nextAt)
            } else {
                nextAt = try {
                    for (day in onSale) {
                        val firstTime = day !in known
                        if (check(trip, day, known) && firstTime) soldOut += day
                    }
                    failures = 0
                    if (soldOut.isNotEmpty()) {
                        val days = soldOut.joinToString("、") { it.label() }
                        notify(Notice(NoticeKind.TIP, "$days 符合条件的车次都没票", WAITLIST_ADVICE))
                        soldOut.clear()
                    }
                    minOf(now() + maxOf(trip.interval, MIN_INTERVAL), upcoming ?: Long.MAX_VALUE)
                        .also { set(Phase.RUNNING, "", it) }
                } catch (error: Refused) {
                    memory.refusedAt = now()
                    val message = "${error.message}，监控已停止。请改用铁路12306 App 购票或候补"
                    set(Phase.STOPPED, message)
                    return notify(Notice(NoticeKind.WARNING, "监控已停止", message))
                } catch (error: Offline) {
                    (now() + maxOf(trip.interval, MIN_INTERVAL)).also { set(Phase.RETRYING, error.message.orEmpty(), it) }
                } catch (error: Unavailable) {
                    failures++
                    if (failures == 3) {
                        notify(Notice(NoticeKind.WARNING, "连续 3 次查询失败", "${error.message}。会继续降低频率重试"))
                    }
                    val backoff = maxOf(trip.interval, MIN_INTERVAL) shl failures.coerceAtMost(8)
                    (now() + backoff.coerceAtMost(MAX_BACKOFF)).also { set(Phase.RETRYING, error.message.orEmpty(), it) }
                }
            }
            sleepUntil(nextAt)
        }
    }

    private fun set(phase: Phase, message: String, nextAt: Long? = null) =
        _state.update { it.copy(phase = phase, message = message, nextAt = nextAt) }

    /** 查一个日期，更新看板；有新出现的票，或者刚才的票全没了，就通知。返回是否全部无票、但可以候补。 */
    private suspend fun check(trip: Trip, day: LocalDate, known: MutableMap<LocalDate, Set<Pair<String, String>>>): Boolean {
        val (checkedAt, trains) = trains(trip, day)
        val rows = trains.map { Row(it, fits(it, trip), buyable(it, trip)) }
        _state.update { state ->
            state.copy(boards = (state.boards.filter { it.day != day } + Board(day, checkedAt, rows)).sortedBy { it.day })
        }
        val wanted = rows.filter { it.fits }
        val current = wanted.flatMap { row -> row.buyable.map { row.train.code to it } }.toSet()
        val before = known[day].orEmpty()
        val fresh = current - before
        known[day] = current
        if (fresh.isNotEmpty()) {
            val news = wanted.filter { row -> row.buyable.any { row.train.code to it in fresh } }
            val lines = news.take(8).map { (train, _, seats) ->
                "${train.code} ${train.fromName} ${train.depart} → ${train.toName} ${train.arrive}  " +
                    seats.joinToString("、") { "$it ${tickets(train.seats.getValue(it))}" }
            }
            notify(Notice(NoticeKind.HIT, "有票：${day.label()} ${several(news.map { it.train.code })}", lines.joinToString("\n"), day))
        } else if (current.isEmpty() && before.isNotEmpty()) {
            val codes = before.map { (code) -> code }.distinct()
            notify(Notice(NoticeKind.GONE, "票没了：${day.label()} ${several(codes)}", "还在继续查，再有票会马上提醒。", day))
        }
        return current.isEmpty() && wanted.any { it.train.waitlist }
    }

    /** 返回（查询时刻，车次）。[MIN_INTERVAL] 内查到过的，直接用上次的结果。 */
    private suspend fun trains(trip: Trip, day: LocalDate): Pair<Long, List<Train>> {
        val from = checkNotNull(trip.from)
        val to = checkNotNull(trip.to)
        val key = Triple(from.code, to.code, day)
        recent[key]?.let { if (now() - it.first in 0 until MIN_INTERVAL) return it }
        memory.queriedAt = now()
        val trains = withContext(io) { railway.trains(from, to, day) }
        return (now() to trains).also { recent[key] = it }
    }
}

/** 车次多的时候只写前三趟。 */
private fun several(codes: List<String>) = codes.take(3).joinToString("、") + if (codes.size > 3) " 等 ${codes.size} 趟" else ""

/** "5" → "5 张"，"有" 保持不变 */
fun tickets(value: String) = if (value.toIntOrNull() != null) "$value 张" else value
