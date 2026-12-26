package app.tickethelper

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import app.tickethelper.core.Kind
import app.tickethelper.core.MINUTE
import app.tickethelper.core.Plan
import app.tickethelper.core.SECOND
import app.tickethelper.core.nextMoment
import app.tickethelper.core.takeDue
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 用手机系统的闹钟提醒，App 没开着也会响。每次只设最近的一个，响了再设下一个。 */
object Alarms {
    /** 添加提醒；[plan] 已经有了就是修改。 */
    fun add(context: Context, plan: Plan) {
        Store.update { data ->
            val others = data.plans.filter { it.id != plan.id }
            data.copy(plans = (others + plan.rescheduled(TrueClock.now())).sortedBy { it.at })
        }
        Notices.cancel(context, plan)
        check(context)
    }

    fun remove(context: Context, plan: Plan) {
        Store.update { data -> data.copy(plans = data.plans.filter { it.id != plan.id }) }
        Notices.cancel(context, plan)
        check(context)
    }

    /** 该提醒的都提醒，然后设好下一个闹钟。多调用几次也没关系。 */
    fun check(context: Context) {
        val now = TrueClock.now()
        val (rest, due) = takeDue(Store.data.value.plans, now)
        if (rest != Store.data.value.plans) {
            Store.update { data -> data.copy(plans = rest, late = data.late || due.any { it.late > 2 * MINUTE }) }
        }
        for ((plan, lead) in due) {
            val counting = lead == MINUTE && context.startInBackground(CountdownService::class.java)
            if (!counting) Notices.remind(context, plan, lead)
        }
        val ring = PendingIntent.getBroadcast(
            context, 0, Intent(context, AlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val next = nextMoment(rest)
        if (next == null) manager(context).cancel(ring) else set(context, next, ring, visible = true)
    }

    /** 到 [moment] 时触发 [wake]。[visible] 的闹钟会显示在状态栏，系统也最优先保证它。 */
    fun set(context: Context, moment: Long, wake: PendingIntent, visible: Boolean = false) {
        val time = TrueClock.onPhone(moment)
        val manager = manager(context)
        when {
            !canBeExact(context) -> manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, wake)
            visible -> manager.setAlarmClock(AlarmManager.AlarmClockInfo(time, Notices.openMain(context)), wake)
            else -> manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, wake)
        }
    }

    /** Android 12 可以在设置里关掉“闹钟和提醒”权限，关掉就不准时了。 */
    fun canBeExact(context: Context): Boolean = Build.VERSION.SDK_INT < 31 || manager(context).canScheduleExactAlarms()

    private fun manager(context: Context) = context.getSystemService(AlarmManager::class.java)
}

/** 闹钟到点、开机、App 更新、手机时间被改动时，系统会叫醒这里。 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.app.stayAwake()
        // 到点再查余票，或者监控到一半被系统关掉、手机重启过，都接着监控
        if (Store.data.value.monitoring && (intent.action == MonitorService.WAKE || !context.app.monitor.state.value.active)) {
            context.startInBackground(MonitorService::class.java, MonitorService.WAKE)
        }
        Alarms.check(context)
        val finish = goAsync()
        val calibration = MainScope().launch { if (TrueClock.calibrate()) Alarms.check(context) }
        MainScope().launch {
            withTimeoutOrNull(8 * SECOND) { calibration.join() } // 系统最多给 10 秒
            finish.finish()
        }
    }
}

/** 设置里“试一次”用的提醒，不显示在计划里。用火车票那一类，因为它开售后不会再提醒捡漏。 */
const val TEST_ID = "test"

fun testPlan(now: Long) = Plan(
    Kind.RAIL, "试一次提醒", now + MINUTE + 10 * SECOND, id = TEST_ID, note = "这是测试，听到长音就说明一切正常",
)
