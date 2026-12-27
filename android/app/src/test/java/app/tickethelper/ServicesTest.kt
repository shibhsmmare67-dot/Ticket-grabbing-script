package app.tickethelper

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import androidx.core.content.getSystemService
import androidx.test.core.app.ApplicationProvider
import app.tickethelper.core.BEIJING_STATION
import app.tickethelper.core.DAY
import app.tickethelper.core.HOUR
import app.tickethelper.core.Kind
import app.tickethelper.core.MINUTE
import app.tickethelper.core.Notice
import app.tickethelper.core.NoticeKind
import app.tickethelper.core.Phase
import app.tickethelper.core.Plan
import app.tickethelper.core.SECOND
import app.tickethelper.core.SHANGHAI
import app.tickethelper.core.Trip
import app.tickethelper.core.at
import app.tickethelper.core.day
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

private val NOW = at("2027-01-08 12:00")

/** 行程选的都是还没起售或者正在冷却的情况，测试不会真的连接 12306。 */
@RunWith(RobolectricTestRunner::class)
@Config(instrumentedPackages = ["app.tickethelper"])
class ServicesTest {
    private val app = ApplicationProvider.getApplicationContext<App>()
    private val notices = shadowOf(app.getSystemService<NotificationManager>())
    private val alarms = shadowOf(app.getSystemService<AlarmManager>())
    private val upcoming = Trip(BEIJING_STATION, SHANGHAI, setOf(day("2027-01-25"))) // 1月11日起售

    @Before fun setUp() = setClock(NOW)

    private inline fun <reified T : Service> service(): ServiceController<T> = Robolectric.buildService(T::class.java).create()

    private fun <T : Service> ServiceController<T>.command(action: String? = null) {
        get().onStartCommand(Intent(action), 0, 1)
        settle()
    }

    /** 等校时这类后台线程上的事做完。 */
    private fun settle() = repeat(20) {
        Thread.sleep(5)
        ShadowLooper.idleMainLooper()
    }

    @Test fun 监控时一直显示通知_没起售就用闹钟叫醒() {
        Store.update { Data(trip = upcoming) }
        val service = service<MonitorService>().apply { command() }
        assertTrue(Store.data.value.monitoring)
        assertEquals(Phase.WAITING, app.monitor.state.value.phase)
        assertEquals("还没起售，1月11日 周一 05:00 再查", notices.getNotification(Notices.MONITOR_ID).text(Notification.EXTRA_TEXT))
        assertEquals(at("2027-01-11 05:00"), alarms.scheduledAlarms.single().triggerAtMs)
        Notices.ticket(app, Notice(NoticeKind.HIT, "28日有票", "G101", day("2027-01-28")))
        service.command(MonitorService.STOP)
        assertEquals("停了就不作数了", emptyList<Notification>(), app.notices("HIT2027-01-28"))
        assertEquals(Phase.IDLE, app.monitor.state.value.phase)
        assertFalse(Store.data.value.monitoring)
        assertEquals(emptyList<Any>(), alarms.scheduledAlarms)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
    }

    @Test fun 被拒绝过还在冷却_马上停下() {
        Store.update { Data(trip = upcoming, refusedAt = NOW - 10 * MINUTE) }
        val service = service<MonitorService>().apply { command() }
        assertEquals("12306 刚拒绝过查询，再等 20 分钟才能开始", app.monitor.state.value.message)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertFalse(Store.data.value.monitoring)
    }

    @Test fun 系统不让留在后台时_告诉用户而不是闪退() {
        Store.update { Data(trip = upcoming, monitoring = true) }
        val service = service<MonitorService>()
        shadowOf(service.get()).setThrowInStartForeground(IllegalStateException("不让留在后台"))
        service.command()
        assertEquals("监控被系统关掉了", notices.allNotifications.single().text())
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
    }

    @Test fun 两天都有票时各留一条通知_过时的没票提示撤掉() {
        Notices.ticket(app, Notice(NoticeKind.TIP, "都没票", "去候补"))
        assertEquals(listOf("都没票"), notices.allNotifications.map { it.text() })
        Notices.ticket(app, Notice(NoticeKind.HIT, "28日有票", "G101", day("2027-01-28")))
        Notices.ticket(app, Notice(NoticeKind.HIT, "29日有票", "G101", day("2027-01-29")))
        assertEquals(setOf("28日有票", "29日有票"), notices.allNotifications.map { it.text() }.toSet())
    }

    /** 安卓只为新出现的通知亮屏，更新旧的不算。编号变了才是新的。 */
    @Test fun 上一条还没划掉_新的也能亮屏() {
        val show = Plan(Kind.SHOW, "测试演唱会", NOW + 10 * MINUTE)
        val day = day("2027-01-28")
        var ids = emptySet<Pair<String?, Int>>()
        for (lead in listOf(DAY, 10 * MINUTE, 0L)) {
            Notices.remind(app, show, lead)
            Notices.ticket(app, Notice(NoticeKind.HIT, "28日有票", "G101", day), urgent = true)
            val now = app.getSystemService<NotificationManager>()!!.activeNotifications.map { it.tag to it.id }.toSet()
            assertEquals("各留一条，都是新的", 2, (now - ids).size)
            assertEquals(2, now.size)
            ids = now
        }
        Notices.cancel(app, show)
        assertEquals(emptyList<Notification>(), app.notices(show.id))
    }

    @Test fun 监控到一半重启手机_接着监控() {
        for ((monitoring, service) in listOf(false to null, true to MonitorService::class.java.name)) {
            Store.update { Data(trip = upcoming, monitoring = monitoring) }
            app.sendBroadcast(Intent(app, AlarmReceiver::class.java).setAction(Intent.ACTION_BOOT_COMPLETED))
            settle()
            assertEquals(service, shadowOf(app).nextStartedService?.component?.className)
        }
    }

    @Test fun 倒数时的通知_到点变成开售了() {
        val show = Plan(Kind.SHOW, "测试演唱会", NOW + 50 * SECOND, listOf("大麦"), id = "show")
        Alarms.add(app, show)
        assertEquals(CountdownService::class.java.name, shadowOf(app).nextStartedService.component?.className)
        val service = service<CountdownService>().apply { command() }
        val counting = notices.getNotification(Notices.COUNTDOWN_ID)
        assertEquals("马上开售：测试演唱会", counting.text())
        assertTrue(counting.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(show.at, counting.`when`)
        assertEquals(listOf("打开大麦"), counting.actions.map { "${it.title}" })
        assertTrue(CountdownService.running)
        ShadowLooper.idleMainLooper(50, TimeUnit.SECONDS)
        val opened = app.notices("show").single()
        assertEquals("开售了：测试演唱会", opened.text())
        assertNull("用户正要点购买，不能弹出来挡着", opened.fullScreenIntent)
        service.destroy()
        assertFalse(CountdownService.running)
    }

    @Test fun 黑屏或锁屏时才亮屏打开倒数页面_正在用手机时不挡着() {
        val show = Plan(Kind.SHOW, "测试演唱会", NOW + 50 * SECOND)
        for ((on, locked, opens) in listOf(Triple(true, false, false), Triple(false, false, true), Triple(true, true, true), Triple(false, true, true))) {
            app.screen(on, locked)
            Notices.remind(app, show, 10 * MINUTE)
            for (notification in listOf(Notices.countdown(app, show), app.notices(show.id).single())) {
                assertEquals("亮屏 $on，锁屏 $locked：${notification.text()}", opens, notification.fullScreenIntent != null)
            }
        }
    }

    @Test fun 删掉提醒就不再倒数() {
        val show = Plan(Kind.SHOW, "测试演唱会", NOW + 50 * SECOND)
        Alarms.add(app, show)
        val service = service<CountdownService>().apply { command() }
        Alarms.remove(app, show)
        settle()
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        service.destroy()
    }

    @Test fun 改到更晚就不再倒数() {
        val show = Plan(Kind.SHOW, "测试演唱会", NOW + 50 * SECOND)
        Alarms.add(app, show)
        val service = service<CountdownService>().apply { command() }
        Alarms.add(app, show.copy(at = NOW + HOUR))
        settle()
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        service.destroy()
    }
}
