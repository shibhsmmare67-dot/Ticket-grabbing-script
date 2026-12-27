package app.tickethelper

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import androidx.core.util.readText
import androidx.core.util.writeText
import app.tickethelper.core.Kind
import app.tickethelper.core.Memory
import app.tickethelper.core.Plan
import app.tickethelper.core.Station
import app.tickethelper.core.Trip
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** App 的全部数据，只存在这部手机里。 */
data class Data(
    val plans: List<Plan> = emptyList(), // 按开售时刻排好
    val trip: Trip = Trip(),
    val monitoring: Boolean = false, // 打开 App 时还是 true，说明上次的监控是被系统关掉的
    val late: Boolean = false, // 有提醒没能按时响，还没告诉用户
    val jump: Boolean = true, // 查到票就直接打开铁路12306
    val queriedAt: Long = 0,
    val refusedAt: Long = 0,
)

/** 只在主线程读写。 */
object Store : Memory {
    private lateinit var file: AtomicFile
    private val _data = MutableStateFlow(Data())
    val data = _data.asStateFlow()

    override var queriedAt
        get() = data.value.queriedAt
        set(value) = update { it.copy(queriedAt = value) }

    override var refusedAt
        get() = data.value.refusedAt
        set(value) = update { it.copy(refusedAt = value) }

    fun load(context: Context) {
        file = AtomicFile(File(context.filesDir, "data.json"))
        _data.value = readOrNull { JSONObject(file.readText()).toData() } ?: Data()
    }

    fun update(change: (Data) -> Data) {
        _data.value = change(_data.value)
        file.save(_data.value.toJson().toString())
    }
}

/** 存不下来就算了，比如手机空间满了，旧的内容还在。 */
fun AtomicFile.save(text: String) {
    try {
        writeText(text)
    } catch (error: IOException) {
        Log.e("Store", "保存失败", error)
    }
}

/** 第一次打开时没有文件；某条数据坏了也不连累其他的。 */
fun <T> readOrNull(read: () -> T): T? = try {
    read()
} catch (error: Exception) {
    Log.w("Store", "跳过读不出来的数据", error)
    null
}

private fun Data.toJson() = JSONObject()
    .put("plans", JSONArray(plans.map { it.toJson() })).put("trip", trip.toJson())
    .put("monitoring", monitoring).put("late", late).put("jump", jump).put("queriedAt", queriedAt).put("refusedAt", refusedAt)

private fun JSONObject.toData() = Data(
    plans = optJSONArray("plans").objects().mapNotNull { readOrNull(it::toPlan) },
    trip = optJSONObject("trip")?.let { readOrNull(it::toTrip) } ?: Trip(),
    monitoring = optBoolean("monitoring"), late = optBoolean("late"), jump = optBoolean("jump", true),
    queriedAt = optLong("queriedAt"), refusedAt = optLong("refusedAt"),
)

fun Plan.toJson(): JSONObject = JSONObject()
    .put("id", id).put("kind", kind.name).put("title", title).put("at", at)
    .put("platforms", JSONArray(platforms)).put("links", JSONArray(links))
    .put("entrance", entrance).put("note", note)
    .put("ready", JSONArray(ready)).put("pending", JSONArray(pending))

fun JSONObject.toPlan() = Plan(
    kind = Kind.valueOf(getString("kind")), title = getString("title"), at = getLong("at"),
    platforms = getJSONArray("platforms").strings(), links = getJSONArray("links").strings(),
    entrance = getString("entrance"), note = getString("note"),
    ready = getJSONArray("ready").strings().toSet(),
    pending = getJSONArray("pending").run { List(length(), ::getLong) }, id = getString("id"),
)

private fun Station.toJson() = JSONObject().put("name", name).put("code", code).put("pinyin", pinyin).put("abbr", abbr)

private fun JSONObject.toStation() = Station(getString("name"), getString("code"), getString("pinyin"), getString("abbr"))

fun Trip.toJson(): JSONObject = JSONObject()
    .put("from", from?.toJson()).put("to", to?.toJson())
    .put("dates", JSONArray(dates.map { it.toString() })).put("seats", JSONArray(seats)).put("kinds", JSONArray(kinds))
    .put("codes", codes).put("earliest", earliest.toString()).put("latest", latest.toString())
    .put("people", people).put("sameCity", sameCity).put("saleTime", saleTime?.toString()).put("interval", interval)

fun JSONObject.toTrip() = Trip(
    from = optJSONObject("from")?.toStation(), to = optJSONObject("to")?.toStation(),
    dates = getJSONArray("dates").strings().map(LocalDate::parse).toSet(),
    seats = getJSONArray("seats").strings().toSet(), kinds = getJSONArray("kinds").strings().toSet(),
    codes = getString("codes"),
    earliest = LocalTime.parse(getString("earliest")), latest = LocalTime.parse(getString("latest")),
    people = getInt("people"), sameCity = getBoolean("sameCity"),
    saleTime = optString("saleTime").takeIf { it.isNotEmpty() }?.let(LocalTime::parse), interval = getLong("interval"),
)

private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else List(length(), ::getJSONObject)

private fun JSONArray.strings(): List<String> = List(length(), ::getString)
