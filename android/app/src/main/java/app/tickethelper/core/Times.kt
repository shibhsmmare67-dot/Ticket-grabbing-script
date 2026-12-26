/** 北京时间、起售日和 12306 的维护时段。时刻一律用毫秒时间戳。 */
package app.tickethelper.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

val BEIJING: ZoneOffset = ZoneOffset.ofHours(8)

const val SECOND = 1000L
const val MINUTE = 60 * SECOND
const val HOUR = 60 * MINUTE
const val DAY = 24 * HOUR

/** 12306 的预售期，含乘车当天：2 月 5 日的票在 1 月 22 日起售。 */
const val PRESALE_DAYS = 15L

/** 12306 夜间维护，这段时间买不了票。各公开来源的说法不一，但都覆盖了 1 点到 5 点。 */
private val MAINTENANCE = 1 until 5

fun beijing(moment: Long): ZonedDateTime = Instant.ofEpochMilli(moment).atZone(BEIJING)

fun momentOf(day: LocalDate, time: LocalTime): Long = day.atTime(time).toInstant(BEIJING).toEpochMilli()

/** 乘车日期对应的起售日期。 */
fun saleDay(travel: LocalDate): LocalDate = travel.minusDays(PRESALE_DAYS - 1)

/** 正处于夜间维护时，返回维护结束的时刻。 */
fun maintenanceEnds(moment: Long): Long? {
    val now = beijing(moment)
    if (now.hour !in MAINTENANCE) return null
    return momentOf(now.toLocalDate(), LocalTime.of(MAINTENANCE.last + 1, 0))
}

/** 1月10日 周日 */
fun LocalDate.label() = "${monthValue}月${dayOfMonth}日 周${"一二三四五六日"[dayOfWeek.ordinal]}"

/** 12:00 */
fun LocalTime.label() = toString().take(5)

/** 12:00:05 */
fun clock(moment: Long): String = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).format(beijing(moment))

/** 1月10日 周日 12:00；和 [now] 是同一天就只写 12:00 */
fun momentLabel(moment: Long, now: Long? = null): String {
    val (day, time) = beijing(moment).run { toLocalDate() to toLocalTime().label() }
    return if (now != null && beijing(now).toLocalDate() == day) time else "${day.label()} $time"
}

/** 2 天 03:12:45；不到一天就只写 03:12:45 */
fun countdown(left: Long): String {
    val seconds = (left + SECOND - 1) / SECOND
    val clock = listOf(seconds / 3600 % 24, seconds / 60 % 60, seconds % 60).joinToString(":") { "$it".padStart(2, '0') }
    val days = seconds / (24 * 3600)
    return if (days > 0) "$days 天 $clock" else clock
}

// 日期每年变动的节日。不用现成的农历换算：有的会把 2027 年春节算晚一天。
private val MOVING_FESTIVALS = mapOf(
    "春节" to listOf("2027-02-06", "2028-01-26", "2029-02-13", "2030-02-03", "2031-01-23"),
    "清明" to listOf("2027-04-05", "2028-04-04", "2029-04-04", "2030-04-05", "2031-04-05"),
    "端午" to listOf("2027-06-09", "2028-05-28", "2029-06-16", "2030-06-05", "2031-06-24"),
    "中秋" to listOf("2027-09-15", "2028-10-03", "2029-09-22", "2030-09-12", "2031-10-01"),
).flatMap { (name, days) -> days.map { LocalDate.parse(it) to name } }.toMap()
private val FIXED_FESTIVALS = mapOf("01-01" to "元旦", "05-01" to "劳动节", "10-01" to "国庆")

fun festival(day: LocalDate): String? =
    if (MOVING_FESTIVALS[day.plusDays(1)] == "春节") "除夕"
    else MOVING_FESTIVALS[day] ?: FIXED_FESTIVALS[day.toString().drop(5)]
