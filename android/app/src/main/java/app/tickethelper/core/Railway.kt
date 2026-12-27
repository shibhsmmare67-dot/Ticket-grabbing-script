/**
 * 12306 余票查询（只读）。
 *
 * 走的是官网查询页自己用的公开接口：先打开查询页拿到会话和查询地址，再查余票。
 * 不登录、不下单、不伪装成浏览器。12306 明确拒绝时抛出 [Refused]，由调用方停下来。
 */
package app.tickethelper.core

import java.io.IOException
import java.io.Serializable
import java.net.CookieManager
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.time.LocalDate
import org.json.JSONException
import org.json.JSONObject

private const val USER_AGENT = "ticket-helper/1.0 (personal, low-frequency)"

/** 任意两次请求之间至少隔这么久。 */
private const val MIN_GAP = 3 * SECOND

/** 席别 → 返回数据里的字段下标。官网合并显示的席别，取第一个有值的。 */
val SEATS = linkedMapOf(
    "商务座/特等座" to listOf(32, 25),
    "优选一等座" to listOf(20),
    "一等座" to listOf(31),
    "二等座" to listOf(30),
    "高级软卧" to listOf(21),
    "软卧/动卧" to listOf(23, 33),
    "硬卧" to listOf(28),
    "软座" to listOf(24),
    "硬座" to listOf(29),
    "无座" to listOf(26),
)

val TRAIN_KINDS = linkedMapOf("G" to "高铁/城际", "D" to "动车", "Z" to "直达", "T" to "特快", "K" to "快速", "O" to "其他")

/** 12306 明确拒绝了查询。调用方必须停下，不能重试。 */
class Refused(message: String) : Exception(message)

/** 暂时查不了：断网、超时或 12306 繁忙。可以隔一段时间再试。 */
open class Unavailable(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 手机没有网络，请求没发出去，所以不用越查越慢。 */
class Offline(cause: Throwable) : Unavailable("手机没有网络", cause)

data class Station(val name: String, val code: String, val pinyin: String, val abbr: String) : Serializable

data class Train(
    val code: String,
    val fromCode: String,
    val fromName: String,
    val toCode: String,
    val toName: String,
    val depart: String,
    val arrive: String,
    val duration: String,
    val seats: Map<String, String>, // 席别 → "有" / 张数 / "无"；这趟车没有的席别不列出
    val bookable: Boolean, // 官网此刻能不能点“预订”
    val waitlist: Boolean, // 是否支持候补
)

/** 解析官网车站表：'@bjb|北京北|VAP|beijingbei|bjb|0|0357|北京|||@…' */
fun parseStations(text: String): List<Station> = text.split("@").drop(1).mapNotNull { entry ->
    val fields = entry.split("|")
    if (fields.size < 5) null
    else Station(fields[1].filterNot { it.isWhitespace() }, fields[2], fields[3], fields[4])
}

/** 按站名、全拼或拼音首字母找车站，最像的排前面。 */
fun searchStations(stations: List<Station>, input: String, limit: Int = 8): List<Station> {
    val text = input.trim().lowercase().removeSuffix("站")
    if (text.isEmpty()) return emptyList()
    fun rank(station: Station) = when {
        station.name == text -> 0
        text == station.abbr || text == station.pinyin -> 1
        station.name.startsWith(text) -> 2
        station.pinyin.startsWith(text) || station.abbr.startsWith(text) -> 3
        text in station.name -> 4
        else -> 5
    }
    // sortedBy 是稳定排序：同等匹配保持官网顺序，大站本来就在前面。
    return stations.filter { rank(it) < 5 }.sortedBy(::rank).take(limit)
}

/** 解析余票接口的 data 字段；每趟车是一行用 | 分隔的文本。 */
fun parseTrains(data: JSONObject): List<Train> {
    val names = data.optJSONObject("map") ?: JSONObject()
    val lines = data.getJSONArray("result")
    return List(lines.length()) { lines.getString(it) }.map { line ->
        val f = line.split("|")
        if (f.size < 38) throw Unavailable("12306 的数据格式变了，需要更新本 App")
        val seats = SEATS.mapNotNull { (seat, columns) ->
            columns.map { f[it] }.find { it.isNotEmpty() && it != "--" }?.let { seat to it }
        }.toMap()
        Train(
            code = f[3],
            fromCode = f[6],
            fromName = names.optString(f[6], f[6]),
            toCode = f[7],
            toName = names.optString(f[7], f[7]),
            depart = f[8],
            arrive = f[9],
            duration = f[10],
            seats = seats,
            bookable = f[11] == "Y",
            waitlist = f[37] == "1",
        )
    }
}

/** 余票够不够 [people] 个人。官网余票充足时显示“有”，紧张时显示具体张数。 */
fun enough(value: String?, people: Int) = value == "有" || (value?.toIntOrNull() ?: 0) >= people

/** 车次 → [TRAIN_KINDS] 的键。C 字头城际和 G 字头高铁算一类，纯数字等归“其他”。 */
fun kindOf(code: String) = code.take(1).replace("C", "G").takeIf { it in TRAIN_KINDS } ?: "O"

/** 官网查询页的直达链接，出发地、目的地和日期已填好。 */
fun officialUrl(from: Station, to: Station, day: LocalDate): String {
    fun text(station: Station) = "${URLEncoder.encode(station.name, "UTF-8")},${station.code}"
    return "https://kyfw.12306.cn/otn/leftTicket/init?linktypeid=dc&fs=${text(from)}&ts=${text(to)}&date=$day&flag=N,N,Y"
}

fun interface TrainSource {
    fun trains(from: Station, to: Station, day: LocalDate): List<Train>
}

/** 12306 公开查询的客户端。所有请求排队执行，并强制限速。会阻塞，要在后台线程调用。 */
class Railway(
    private val kyfw: String = "https://kyfw.12306.cn",
    private val www: String = "https://www.12306.cn",
    private val minGap: Long = MIN_GAP,
) : TrainSource {
    private var freeAt = 0L
    private var path = "" // 余票查询地址，官网不定期更换，从查询页里读
    private var cookies = CookieManager()

    @Synchronized
    fun stations(): List<Station> {
        val home = get("$www/index/")
        val script = Regex("/script/core/common/station_name[\\w.-]*\\.js").find(home)
        val url = script?.let { "$www/index${it.value}" } ?: "$kyfw/otn/resources/js/framework/station_name.js"
        return parseStations(get(url)).ifEmpty { throw Unavailable("没有从 12306 读到车站表，可能正忙") }
    }

    @Synchronized
    override fun trains(from: Station, to: Station, day: LocalDate): List<Train> = try {
        parseTrains(fetch(from, to, day))
    } catch (error: JSONException) {
        path = ""
        throw Unavailable("12306 的数据格式变了，需要更新本 App", error)
    } catch (error: Unavailable) {
        path = "" // 下次从重新打开查询页开始
        throw error
    }

    private fun fetch(from: Station, to: Station, day: LocalDate): JSONObject {
        if (path.isEmpty()) openQueryPage()
        var reply = query(from, to, day)
        if (reply == null) { // 会话过期时官网回的是网页，重开一次查询页
            openQueryPage()
            reply = query(from, to, day)
        } else {
            val moved = reply.optString("c_url")
            if (Regex("leftTicket/\\w+").matches(moved)) { // 官网换了查询地址
                path = moved
                reply = query(from, to, day)
            }
        }
        if (reply == null) throw Unavailable("12306 没有返回余票数据，可能正忙")
        val data = reply.optJSONObject("data")
        if (data == null || !data.has("result")) {
            val messages = reply.optJSONArray("messages")?.optString(0) ?: reply.optString("messages")
            throw Unavailable(messages.ifEmpty { "12306 没有返回余票数据" })
        }
        return data
    }

    private fun openQueryPage() {
        path = ""
        cookies = CookieManager()
        val page = get("$kyfw/otn/leftTicket/init?linktypeid=dc")
        val found = Regex("CLeftTicketUrl\\s*=\\s*'(leftTicket/\\w+)'").find(page)
        path = found?.groupValues?.get(1) ?: throw Unavailable("12306 查询页没有正常打开，可能正忙")
    }

    private fun query(from: Station, to: Station, day: LocalDate): JSONObject? {
        val params = listOf(
            "leftTicketDTO.train_date" to day.toString(),
            "leftTicketDTO.from_station" to from.code,
            "leftTicketDTO.to_station" to to.code,
            "purpose_codes" to "ADULT",
        ).joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, "UTF-8")}" }
        return try {
            JSONObject(get("$kyfw/otn/$path?$params"))
        } catch (_: JSONException) {
            null
        }
    }

    private fun get(url: String): String {
        Thread.sleep((freeAt - System.nanoTime() / 1_000_000).coerceIn(0, minGap))
        val uri = URI(url)
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            cookies.get(uri, emptyMap()).forEach { (name, values) ->
                if (values.isNotEmpty()) connection.setRequestProperty(name, values.joinToString("; "))
            }
            val status = connection.responseCode
            if (status in 400..499 && status != 404 && status != 408) throw Refused("12306 拒绝了查询（HTTP $status）")
            if (status >= 400) throw Unavailable("12306 暂时不可用（HTTP $status）")
            cookies.put(uri, connection.headerFields.filterKeys { it != null })
            return connection.inputStream.use { it.readBytes() }.decodeToString().removePrefix("\uFEFF")
        } catch (error: UnknownHostException) {
            throw Offline(error)
        } catch (error: IOException) {
            throw Unavailable("连不上 12306，请检查网络", error)
        } finally {
            connection.disconnect()
            freeAt = System.nanoTime() / 1_000_000 + minGap
        }
    }
}
