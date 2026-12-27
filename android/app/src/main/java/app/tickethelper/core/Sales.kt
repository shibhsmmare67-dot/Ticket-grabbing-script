/** 开售信息：认识的购票平台、景点放票规则、准备清单和提醒文案。只处理用户自己填的内容，不访问任何购票平台。 */
package app.tickethelper.core

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.roundToInt

/** [appId] 是手机上官方 App 的包名，用来直接打开它。 */
data class Platform(val name: String, val domain: String, val appId: String)

// 域名和包名核对于 2026 年 12 月。不在表里的网址一律提醒用户当心，所以宁缺毋滥。
val PLATFORMS = listOf(
    Platform("大麦", "damai.cn", "cn.damai"),
    Platform("猫眼", "maoyan.com", "com.sankuai.movie"),
    Platform("票星球", "piaoxingqiu.com", "com.piaoyou.piaoxingqiu"),
    Platform("纷玩岛", "livelab.com.cn", "cn.com.livelab"),
    Platform("秀动", "showstart.com", "com.showstartfans.activity"),
    Platform("会员购", "show.bilibili.com", "tv.danmaku.bili"),
)
val RAILWAY_APP = Platform("12306", "12306.cn", "com.MobileTicket")
const val WECHAT = "com.tencent.mm"

const val MAX_LINKS = 5

/** 景点平时的放票规则，核对于 2026 年 12 月。节假日常改成提前集中放票，所以界面上可以改。 */
data class Place(val name: String, val ahead: Int, val time: LocalTime, val entrance: String)

val PLACES = listOf(
    Place("故宫博物院", 7, LocalTime.of(20, 0), "微信小程序“故宫博物院”"),
    Place("中国国家博物馆", 7, LocalTime.of(17, 0), "微信小程序“国家博物馆”"),
    Place("天安门广场升旗", 7, LocalTime.of(12, 0), "微信小程序“天安门广场预约参观”"),
    Place("陕西历史博物馆", 5, LocalTime.of(17, 0), "微信公众号“陕西历史博物馆”"),
    Place("三星堆博物馆", 5, LocalTime.of(20, 0), "微信公众号“三星堆博物馆”"),
    Place("南京博物院", 7, LocalTime.of(18, 0), "南京博物院官方微信小程序"),
)

/** 开售前要准备的事：编号 → 说明 */
val CHECKLIST = mapOf(
    Kind.SHOW to mapOf(
        "login" to "App 更新到最新版，登录好账号",
        "people" to "加好每位观演人的姓名和证件，并通过实名认证",
        "pay" to "填好收货地址，绑好支付方式",
        "preset" to "在演出页点“预约”或“抢票攻略”，先选好场次、票档和观演人",
        "split" to "和同伴分好工：一个证件只在一个平台下单，免得订单被取消",
    ),
    Kind.PLACE to mapOf(
        "login" to "关注或打开官方入口，登录好",
        "icon" to "是微信小程序的话，在它右上角的“···”里点“添加到桌面”，到时一点就进",
        "people" to "加好每位参观人的姓名和证件",
        "backup" to "想好备选的日期和时段",
    ),
    Kind.RAIL to mapOf(
        "login" to "铁路12306 App 更新到最新版，登录好账号",
        "people" to "加好每位乘车人，并通过核验",
        "prefill" to "起售当天在 App 里预填好乘车人、车次和席别",
    ),
)

/** 每个阶段该做什么。0 是开售那一刻，{where} 是去哪抢。 */
private val ADVICE = mapOf(
    Kind.RAIL to mapOf(
        10 * MINUTE to "打开{where}，登录并预填好乘车人、车次和席别。",
        MINUTE to "停在提交页，听倒计时，到点马上提交。",
        0L to "现在提交订单；没抢到就立刻提交候补。",
    ),
    Kind.SHOW to mapOf(
        DAY to "趁现在把准备做完，开售时就只剩点一下。",
        10 * MINUTE to "打开{where}，登录好，停在演出页。",
        MINUTE to "停在演出页，听倒计时，到点马上点购买。",
        0L to "现在下单，提交后马上付款。没抢到先别走，继续刷一会儿。",
        -15 * MINUTE to "没抢到的话，现在去捡漏：超时没付款的订单会自动取消，票可能重新放出来。" +
            "页面上有“候补”就提交候补，没有就做“缺货登记”。",
    ),
    Kind.PLACE to mapOf(
        DAY to "趁现在登录好，加上参观人的证件，想好备选日期。",
        10 * MINUTE to "打开{where}，登录好，停在预约页。",
        MINUTE to "停在预约页，听倒计时，到点马上提交。",
        0L to "现在提交预约。约满了先别走，有人退票还会放出来。",
    ),
)

private val HOST = Regex("^https?://(?:[^/?#]*@)?([a-z0-9.-]+)(?::\\d+)?(?=[/?#]|$)", RegexOption.IGNORE_CASE)

/** 链接的域名；不是正常的网址就返回空。 */
fun hostOf(url: String): String =
    if ('\\' in url) "" else HOST.find(url)?.groupValues?.get(1)?.lowercase().orEmpty()

/** 链接属于哪个平台；不认识就返回 null。 */
fun platformOf(url: String): Platform? {
    val host = hostOf(url)
    return (PLATFORMS + RAILWAY_APP).find { host == it.domain || host.endsWith(".${it.domain}") }
}

/**
 * 小程序的主人在微信后台生成的链接，短信和官网里会用，点了直接进小程序，最长 30 天有效。
 * 没有它就进不去：微信只让用认证过的开放平台账号登记的 App 直接打开别人的小程序，个人办不了认证。
 */
fun isMiniProgram(link: String) =
    link.startsWith("weixin://dl/business/?") || hostOf(link) in setOf("wxaurl.cn", "wxmpurl.cn")

/** 给用户看的网站名：认识的平台显示名字，不认识的显示域名。 */
fun siteName(link: String): String = platformOf(link)?.name ?: if (isMiniProgram(link)) "微信小程序" else hostOf(link)

/** 一个可以打开的地方。[appId] 和 [link] 至少有一个。[search] 是进去以后要搜的名字，打开时顺便复制好。 */
data class Target(val name: String, val appId: String?, val link: String?, val search: String? = null) {
    /** 按钮上的字。 */
    val label: String get() = if (search == null) "打开$name" else "复制名字并打开$name"
}

private fun targetOf(link: String) = Target(siteName(link), platformOf(link)?.appId, link)

val RAILWAY = Target("铁路12306", RAILWAY_APP.appId, "https://www.12306.cn/")

/** 去铁路12306 买 [day] 的票。没装 App 时打开官网，路线和日期都填好了。 */
fun railway(trip: Trip, day: LocalDate?): Target =
    if (trip.from == null || trip.to == null || day == null) RAILWAY else RAILWAY.copy(link = officialUrl(trip.from, trip.to, day))

val Plan.targets: List<Target>
    get() = when (kind) {
        Kind.RAIL -> listOf(RAILWAY)
        Kind.PLACE -> links.map(::targetOf) +
            if ("微信" in entrance) listOf(Target("微信", WECHAT, null, nameInWechat)) else emptyList()
        Kind.SHOW -> PLATFORMS.filter { it.name in platforms }.map { platform ->
            Target(platform.name, platform.appId, links.find { platformOf(it) == platform })
        } + links.filter { platformOf(it) !in PLATFORMS }.map(::targetOf)
    }

/** 点通知直接去的地方。演出在几个平台抢时，不知道用户要去哪个，返回 null。 */
val Plan.direct: Target? get() = targets.firstOrNull()?.takeIf { targets.size == 1 || kind == Kind.PLACE }

/** 在微信里搜什么：微信小程序“故宫博物院” → 故宫博物院。没写就搜景点的名字。 */
private val Plan.nameInWechat: String
    get() = Regex("“(.+?)”").find(entrance)?.groupValues?.get(1)
        ?: entrance.replace(Regex("官方|微信|小程序|公众号|服务号|搜索|[\\s，。：:]"), "")
            .ifEmpty { title.replace(Regex(" \\d+月\\d+日$"), "") }

val Plan.where: String
    get() = entrance.ifEmpty { targets.joinToString("、") { it.name } }.ifEmpty { "官方购票页面" }

/** 从 App 复制来的分享文字里找到的东西。 */
data class Shared(val title: String, val platforms: List<String>, val links: List<String>, val at: Long?)

private val LINK = Regex("(?:https?://|weixin://dl/business/\\?)[!-~]+") // 遇到空格或中文就停，分享文字常常紧跟在链接后面
private val BRACKETS = Regex("【(.+?)】|「(.+?)」")
private val PLATFORM_TAG = Regex("[【「](?:${PLATFORMS.joinToString("|") { it.name }})[\\p{L}\\d]{0,3}[】」]")
private val NOT_A_NAME = Regex("点击|复制|打开|^(?:平台|方案)：")

fun readShare(text: String, now: Long): Shared {
    val links = LINK.findAll(text).map { it.value.trimEnd { c -> c in ".,;:!?)]}>'\"" } }
    // “【大麦网】”和“开售时间：1月10日 12:00”都不是演出名
    val rest = (listOf(LINK) + SALE_TIMES).fold(text.replace(PLATFORM_TAG, "")) { left, pattern -> left.replace(pattern, "\n") }
    val names = BRACKETS.findAll(rest).map { it.groupValues[1] + it.groupValues[2] } + rest.lineSequence()
    return Shared(
        title = names.filterNot { NOT_A_NAME in it }
            .map { it.trim(' ', '\t', '，', '。', '：', ':', '、') }.find { it.isNotEmpty() }.orEmpty().take(60),
        platforms = PLATFORMS.map { it.name }.filter { it in text },
        links = links.filter { siteName(it).isNotEmpty() }.distinct().take(MAX_LINKS).toList(),
        at = readSaleTime(text, now),
    )
}

private const val WORD = "(?:开售|开票|开抢|起售|放票|预售)"
private const val MOMENT = "(?:(\\d{4})\\s*[年./-]\\s*)?(\\d{1,2})\\s*[月./-]\\s*(\\d{1,2})日?[^\\d\\n]{0,8}?" +
    "(上午|中午|下午|晚上|晚)?\\s*(\\d{1,2})\\s*[:：点时]\\s*(\\d{2})?"
private val SALE_TIMES = listOf(Regex("$WORD[^\\d\\n]{0,8}$MOMENT"), Regex("$MOMENT[^\\d\\n]{0,8}$WORD"))

/** 找出“开售时间：1月10日 12:00”这样的说法。没有“开售”字样的时间不认，那多半是演出时间。 */
fun readSaleTime(text: String, now: Long): Long? {
    val found = SALE_TIMES.firstNotNullOfOrNull { it.find(text) } ?: return null
    val (year, month, day, half, hour, minute) = found.destructured
    val later = if (half in listOf("下午", "晚上", "晚") && hour.toInt() < 12) 12 else 0
    val today = beijing(now).toLocalDate()
    return try {
        val time = LocalTime.of(hour.toInt() + later, minute.toIntOrNull() ?: 0)
        val date = LocalDate.of(year.toIntOrNull() ?: today.year, month.toInt(), day.toInt())
        val years = if (year.isEmpty()) -1L..1L else 0L..0L // 没写年份，就取离今天最近的
        momentOf(years.map(date::plusYears).minBy { abs(it.toEpochDay() - today.toEpochDay()) }, time)
    } catch (_: DateTimeException) {
        null
    }
}

/** 发给同伴的文字，对方粘贴进来就能设好同样的提醒。 */
fun Plan.shareText(): String = listOfNotNull(
    "【$title】",
    beijing(at).run { "${kind.opening}时间：${year}年${monthValue}月${dayOfMonth}日 ${toLocalTime().label()}" },
    "平台：${platforms.joinToString("、")}".takeIf { platforms.isNotEmpty() },
    "方案：$note".takeIf { note.isNotEmpty() },
).plus(links).joinToString("\n")

/** 离开售还有 [left] 毫秒时的说法。往少了说，宁可让人早到；触发难免晚一点，所以 9 分 58 秒仍算 10 分钟。 */
fun headline(left: Long, opening: String): String {
    if (left >= SECOND) {
        for ((unit, size) in listOf("小时" to HOUR, "分钟" to MINUTE, "秒" to SECOND)) {
            val count = (left.toDouble() / size + 0.05).toInt()
            if (count > 0) return "还有 $count $unit$opening"
        }
    }
    val minutes = (-left.toDouble() / MINUTE).roundToInt()
    return if (minutes > 0) "已$opening $minutes 分钟" else "${opening}了"
}

fun advice(plan: Plan, lead: Long) = ADVICE.getValue(plan.kind).getValue(lead).replace("{where}", plan.where)

data class Message(val title: String, val body: String)

/** 某个阶段的提醒。[lead] 为 0 是开售那一刻。 */
fun message(plan: Plan, lead: Long, now: Long): Message {
    val opening = plan.kind.opening
    val lines = mutableListOf(advice(plan, lead))
    if (lead == DAY) lines.add(0, "${momentLabel(plan.at)} $opening。")
    if (lead == DAY || lead == 10 * MINUTE) {
        val todo = CHECKLIST.getValue(plan.kind).filterKeys { it !in plan.ready }.values
        if (todo.isNotEmpty()) lines += "还没准备好的："
        lines += todo.map { "· $it" }
    }
    if (plan.note.isNotEmpty() && lead >= 0) lines += "方案：${plan.note}"
    return Message("${headline(plan.at - now, opening)}：${plan.title}", lines.joinToString("\n"))
}
