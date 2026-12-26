package app.tickethelper

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.getSystemService
import androidx.test.core.app.ApplicationProvider
import app.tickethelper.core.DAY
import app.tickethelper.core.HOUR
import app.tickethelper.core.Kind
import app.tickethelper.core.MINUTE
import app.tickethelper.core.Plan
import app.tickethelper.core.SECOND
import app.tickethelper.core.at
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock

private val OPENS = at("2027-01-10 12:00")

/** 系统不允许在后台启动服务时的样子。 */
private class Restricted(base: Context) : ContextWrapper(base) {
    override fun startForegroundService(service: Intent?) = throw IllegalStateException("不让在后台启动")
}

@RunWith(RobolectricTestRunner::class)
@Config(instrumentedPackages = ["app.tickethelper"]) // 让 App 里的 System.currentTimeMillis() 也走模拟的时钟
class AlarmsTest {
    private val app = ApplicationProvider.getApplicationContext<App>()
    private val alarms = shadowOf(app.getSystemService<AlarmManager>())
    private val notices = shadowOf(app.getSystemService<NotificationManager>())
    private val show = Plan(Kind.SHOW, "测试演唱会", OPENS, listOf("大麦"), id = "show")

    private val nextAlarm get() = alarms.scheduledAlarms.singleOrNull()?.triggerAtMs
    private val shown get() = notices.allNotifications.map { "${it.extras.getCharSequence(Notification.EXTRA_TITLE)}" }
    private val starting get() = shadowOf(app).nextStartedService?.component?.shortClassName

    @Before fun setUp() {
        ShadowAlarmManager.setAutoSchedule(false)
        SystemClock.setCurrentTimeMillis(OPENS - 2 * DAY)
        calibrate(0)
    }

    /** 不联网，假装手机慢了 [lag]。模拟环境里，开机计时和手机时间是同一个数。 */
    private fun calibrate(lag: Long) {
        TrueClock.ask = { lag }
        runBlocking { TrueClock.calibrate(maxAge = 0) }
    }

    /** 走到某个时刻；闹钟该响就让它响。 */
    private fun goTo(moment: Long) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(moment - SystemClock.uptimeMillis()))
        if (nextAlarm?.let { it <= moment } == true) wake()
    }

    private fun wake(action: String? = null) {
        app.sendBroadcast(Intent(app, AlarmReceiver::class.java).setAction(action))
        ShadowLooper.idleMainLooper()
    }

    @Test fun 每次只设最近的一个闹钟_响了再设下一个() {
        Alarms.add(app, show)
        assertEquals(OPENS - DAY, nextAlarm)
        goTo(OPENS - DAY)
        assertEquals(listOf("还有 24 小时开售：测试演唱会"), shown)
        assertEquals(OPENS - 10 * MINUTE, nextAlarm)
        goTo(OPENS - 10 * MINUTE)
        assertEquals("同一条提醒只留最新的通知", listOf("还有 10 分钟开售：测试演唱会"), shown)
        assertNull(starting)
        goTo(OPENS - MINUTE)
        assertEquals(".CountdownService", starting)
        assertEquals("倒数服务万一被关掉，闹钟照样响", OPENS, nextAlarm)
        goTo(OPENS)
        assertEquals(listOf("开售了：测试演唱会"), shown)
        goTo(OPENS + 15 * MINUTE)
        assertEquals(listOf("已开售 15 分钟：测试演唱会"), shown)
        assertNull(nextAlarm)
        assertFalse(Store.data.value.late)
    }

    @Test fun 几条提醒按时间先后来() {
        Alarms.add(app, show)
        Alarms.add(app, Plan(Kind.RAIL, "车票", OPENS - 2 * HOUR, id = "rail"))
        goTo(OPENS - DAY)
        assertEquals(OPENS - 2 * HOUR - 10 * MINUTE, nextAlarm)
        Alarms.remove(app, Store.data.value.plans.first { it.id == "rail" })
        assertEquals(OPENS - 10 * MINUTE, nextAlarm)
        Alarms.remove(app, show)
        assertNull(nextAlarm)
        assertEquals(emptyList<String>(), shown)
    }

    @Test fun 改了时间就按新的来() {
        Alarms.add(app, show)
        goTo(OPENS - DAY)
        Alarms.add(app, show.copy(at = OPENS + 3 * DAY))
        assertEquals(OPENS + 2 * DAY, nextAlarm)
        assertEquals("旧的通知要收掉", emptyList<String>(), shown)
        assertEquals(1, Store.data.value.plans.size)
    }

    @Test fun 重启手机后重新设好闹钟() {
        Alarms.add(app, show)
        alarms.scheduledAlarms.clear() // 关机后系统会忘掉所有闹钟
        Store.load(app)
        assertEquals(listOf(show), Store.data.value.plans)
        wake(Intent.ACTION_BOOT_COMPLETED)
        assertEquals(OPENS - DAY, nextAlarm)
    }

    @Test fun 错过的只补最近的一次_并且记下来() {
        Alarms.add(app, show)
        goTo(OPENS + 2 * MINUTE)
        assertEquals(listOf("已开售 2 分钟：测试演唱会"), shown)
        assertTrue(Store.data.value.late)
    }

    @Test fun 系统不让启动倒数时_改用普通通知() {
        val app = Restricted(app)
        Alarms.add(app, show)
        ShadowSystemClock.advanceBy(Duration.ofMillis(2 * DAY - 55 * SECOND))
        Alarms.check(app)
        assertEquals(listOf("还有 55 秒开售：测试演唱会"), shown)
        assertEquals(OPENS, nextAlarm)
    }

    @Test fun 手机时间不准时_闹钟按真实时间响() {
        calibrate(90 * SECOND)
        Alarms.add(app, show)
        assertEquals(OPENS - DAY - 90 * SECOND, nextAlarm)
    }

    @Test fun 黑着屏时_通知会打开倒数页面_并带上按钮() {
        shadowOf(app.getSystemService<PowerManager>()).turnScreenOn(false)
        Alarms.add(app, show)
        goTo(OPENS - 10 * MINUTE)
        val notification = notices.allNotifications.single()
        assertEquals(listOf("打开大麦"), notification.actions.map { "${it.title}" })
        assertEquals(Notices.ALARM, notification.channelId)
        assertEquals("CountdownActivity", shadowOf(notification.fullScreenIntent).savedIntent.component?.shortClassName?.drop(1))
    }
}
