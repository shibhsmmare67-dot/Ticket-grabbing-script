package app.tickethelper.core

import java.io.Serializable
import java.time.LocalDate
import java.time.LocalTime

/** 剪贴板里可能是一整篇文章，只看开头这么多字。 */
private const val MAX_SHARE = 2000

/** 正在填的提醒。可以整个存进系统的状态里：切出去复制链接时，App 就算被系统回收，填的内容也还在。 */
data class Draft(
    val kind: Kind = Kind.SHOW,
    val name: String = "",
    val platforms: Set<String> = emptySet(),
    val links: List<String> = emptyList(),
    val day: LocalDate? = null, // 参观或乘车的日期，用来推算哪天开售
    val date: LocalDate? = null, // 开售的日期和时刻
    val time: LocalTime? = null,
    val entrance: String = "",
    val note: String = "",
    val ready: Set<String> = emptySet(),
    val id: String? = null, // 修改已有的提醒时，是它的编号
) : Serializable {

    constructor(plan: Plan) : this(
        plan.kind, plan.title, plan.platforms.toSet(), plan.links, null,
        beijing(plan.at).toLocalDate(), beijing(plan.at).toLocalTime(), plan.entrance, plan.note, plan.ready, plan.id,
    )

    val at: Long? get() = if (date != null && time != null) momentOf(date, time) else null

    /** 把分享文字里认出来的内容填进去。名称不覆盖，因为用户可能已经改过。 */
    fun paste(text: String, now: Long): Draft {
        val shared = readShare(text.take(MAX_SHARE), now)
        val opens = shared.at?.let(::beijing)
        val links = pasteLinks(text, now).links
        return copy(
            kind = Kind.SHOW,
            name = name.ifBlank { shared.title },
            platforms = platforms + shared.platforms + links.mapNotNull { platformOf(it) }.filter { it in PLATFORMS }.map { it.name },
            links = links,
            date = opens?.toLocalDate() ?: date,
            time = opens?.toLocalTime() ?: time,
        )
    }

    /** 只要里面的链接。 */
    fun pasteLinks(text: String, now: Long) =
        copy(links = (links + readShare(text.take(MAX_SHARE), now).links).distinct().take(MAX_LINKS))

    /** 选了参观或乘车日期、换了景点以后，推算哪天开售。 */
    fun reckon(): Draft {
        val place = PLACES.find { it.name == name.trim() }
        return when {
            day == null -> this
            kind == Kind.RAIL -> copy(date = saleDay(day))
            kind == Kind.PLACE && place != null -> copy(date = day.minusDays(place.ahead.toLong()), time = place.time)
            else -> this
        }
    }

    /** 填得不对的地方，直接给用户看；没问题就返回 null。 */
    fun problem(now: Long): String? {
        val at = at
        return when {
            name.isBlank() -> when (kind) {
                Kind.SHOW -> "请填写名称"
                Kind.PLACE -> "请选一个景点，或者自己填"
                Kind.RAIL -> "请填写从哪到哪"
            }
            id == null && kind == Kind.RAIL && day == null -> "请选择乘车日期"
            at == null -> "请把${kind.opening}时间选好"
            at <= now -> "${momentLabel(at)} 已经过去了" + when (kind) {
                Kind.SHOW -> "，请检查时间"
                Kind.PLACE -> "，现在就能去约"
                Kind.RAIL -> "，现在就能去买"
            }
            else -> null
        }
    }

    fun toPlan(): Plan {
        val title = listOfNotNull(name.trim(), day?.run { "${monthValue}月${dayOfMonth}日" }).joinToString(" ")
        val plan = Plan(
            kind, title, checkNotNull(at), PLATFORMS.map { it.name }.filter { it in platforms }, links,
            entrance.trim(), note.trim(), ready,
        )
        return if (id == null) plan else plan.copy(id = id)
    }
}
