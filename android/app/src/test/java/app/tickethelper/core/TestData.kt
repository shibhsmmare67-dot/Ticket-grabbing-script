package app.tickethelper.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

fun at(text: String): Long =
    LocalDateTime.parse(text, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm[:ss]")).toInstant(BEIJING).toEpochMilli()

fun day(text: String): LocalDate = LocalDate.parse(text)

const val DAMAI = "https://m.damai.cn/shows/item.html?itemId=1"
const val MAOYAN = "https://m.maoyan.com/show/2"

// 官网车站表的原始格式；万象那条多几个字段，真实数据里就有这种。
const val STATION_NAMES = "var station_names ='@bjb|北京北|VAP|beijingbei|bjb|0|0357|北京|||" +
    "@bji|北京|BJP|beijing|bj|2|0357|北京|||" +
    "@bjn|北京南|VNP|beijingnan|bjn|3|0357|北京|||" +
    "@sha|上海|SHH|shanghai|sh|20|0712|上海|||" +
    "@shq|上海虹桥|AOH|shanghaihongqiao|shhq|22|0712|上海|||" +
    "@wxi|万象|YTM|wanxiang|wx|28|9206|万象|lao|老挝|vientiane|" +
    "@bji|宝鸡|BJY|baoji|bj|40|2901|宝鸡|||" +
    "@cdd|成  都东|WEI|chengdudong|cdd||1707|成都|||';"

val STATIONS = parseStations(STATION_NAMES)
val BEIJING_STATION = STATIONS.first { it.code == "BJP" }
val SHANGHAI = STATIONS.first { it.code == "SHH" }

private val COLUMNS = mapOf("商务座" to 32, "特等座" to 25, "一等座" to 31, "二等座" to 30, "软卧" to 23, "硬卧" to 28)

/** 拼一行官网格式的余票数据，seats 形如 "二等座" to "有"。 */
fun trainLine(
    code: String, depart: String, arrive: String, duration: String, vararg seats: Pair<String, String>,
    canBuy: String = "Y", waitlist: String = "1", from: String = "VNP", to: String = "AOH",
): String {
    val fields = MutableList(57) { "" }
    fields[0] = "secret%2Bstring"
    fields[1] = "预订"
    fields[3] = code
    fields[6] = from
    fields[7] = to
    fields[8] = depart
    fields[9] = arrive
    fields[10] = duration
    fields[11] = canBuy
    fields[37] = waitlist
    seats.forEach { (seat, value) -> fields[COLUMNS.getValue(seat)] = value }
    return fields.joinToString("|")
}

fun train(vararg seats: Pair<String, String>, bookable: Boolean = true) = Train(
    code = "G101", fromCode = "VNP", fromName = "北京南", toCode = "AOH", toName = "上海虹桥",
    depart = "06:20", arrive = "11:58", duration = "05:38",
    seats = seats.toMap(), bookable = bookable, waitlist = true,
)
