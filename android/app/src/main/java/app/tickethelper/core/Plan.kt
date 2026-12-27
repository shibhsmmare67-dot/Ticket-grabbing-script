/** 一条开售提醒：什么时候、去哪抢、提醒到哪一步了。 */
package app.tickethelper.core

import java.util.UUID
import kotlin.math.abs

/** [leads] 是在哪几个阶段提醒：提前多久，负数是开售以后。提前 1 分钟那次会一直倒数到开售。 */
enum class Kind(val label: String, val opening: String, val leads: List<Long>) {
    // 大麦的条款写明一般 15 分钟内要付款，超时自动取消，所以那时再提醒一次捡漏。
    SHOW("演出赛事", "开售", listOf(DAY, 10 * MINUTE, MINUTE, 0, -15 * MINUTE)),
    PLACE("景点展馆", "放票", listOf(DAY, 10 * MINUTE, MINUTE, 0)),
    RAIL("火车票", "起售", listOf(10 * MINUTE, MINUTE, 0)),
}

/** 开售后再保留这么久，方便回来捡漏，之后自动删除。 */
const val KEEP = 3 * HOUR

data class Plan(
    val kind: Kind,
    val title: String,
    val at: Long,
    val platforms: List<String> = emptyList(), // 演出：在哪些平台抢
    val links: List<String> = emptyList(),
    val entrance: String = "", // 景点：在哪预约，如微信小程序“故宫博物院”
    val note: String = "", // 用户写的抢票方案
    val ready: Set<String> = emptySet(), // 准备清单里已经做完的事
    val pending: List<Long> = kind.leads, // 还没提醒的阶段
    val id: String = UUID.randomUUID().toString(),
) {
    /** 从现在算起，该提醒的阶段。不到 1 分钟就开售时，马上开始倒数。 */
    fun rescheduled(now: Long) =
        copy(pending = kind.leads.filter { at - it > now || (it == MINUTE && at > now) })

    /** 现在走到了哪个阶段。还没到第一个阶段时，算作最早的那个。 */
    fun stage(now: Long): Long = kind.leads.filter { at - it <= now }.minOrNull() ?: kind.leads.max()

    /** 正在最后 1 分钟的倒数里。 */
    val countingDown get() = MINUTE !in pending && 0L in pending
}

/** [late] 是比该提醒的时刻晚了多久。 */
data class Due(val plan: Plan, val lead: Long, val late: Long)

/** 取出该提醒的，返回剩下的和该提醒的。关机错过了几个阶段时，只补最近的一个。 */
fun takeDue(plans: List<Plan>, now: Long): Pair<List<Plan>, List<Due>> {
    val due = mutableListOf<Due>()
    val rest = plans.map { plan ->
        val passed = plan.pending.filter { plan.at - it <= now }
        if (passed.isEmpty()) return@map plan
        due += Due(plan, passed.min(), now - (plan.at - passed.max()))
        plan.copy(pending = plan.pending - passed.toSet())
    }
    return rest.filter { it.pending.isNotEmpty() || now < it.at + KEEP } to due
}

/** 这么久之内用户多半正在抢票或付款，不能把人带去别的 App。 */
const val BUSY = 10 * MINUTE

/** 有演出或景点正要开售，或者刚开售。火车票本来就在铁路12306 里买，不算。 */
fun rushing(plans: List<Plan>, now: Long) = plans.any { it.kind != Kind.RAIL && abs(it.at - now) < BUSY }

/** 下一次该提醒的时刻。 */
fun nextMoment(plans: List<Plan>): Long? = plans.flatMap { plan -> plan.pending.map { plan.at - it } }.minOrNull()
