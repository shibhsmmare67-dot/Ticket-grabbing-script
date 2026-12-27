package app.tickethelper

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.getSystemService
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.tickethelper.core.FRESH
import app.tickethelper.core.Kind
import app.tickethelper.core.MINUTE
import app.tickethelper.core.Notice
import app.tickethelper.core.NoticeKind
import app.tickethelper.core.Phase
import app.tickethelper.core.Plan
import app.tickethelper.core.at
import app.tickethelper.core.day
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSettings

private val NOW = at("2027-01-08 12:00")
private const val RAIL = "com.MobileTicket"

/** 查到票以后，什么时候直接打开铁路12306。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w360dp-h780dp-xhdpi", instrumentedPackages = ["app.tickethelper"])
class JumpTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app = ApplicationProvider.getApplicationContext<App>()
    private val notices = shadowOf(app.getSystemService<NotificationManager>())
    private val hit = Notice(NoticeKind.HIT, "有票：1月20日 周三 G101", "G101 北京南 06:20", day("2027-01-20"))

    /** 刚才打开了哪个 App。 */
    private val opened get() = shadowOf(app).nextStartedActivity?.component?.packageName

    /** 最新的那条通知。 */
    private val alert: Notification get() = app.getSystemService<NotificationManager>()!!.activeNotifications.maxBy { it.postTime }.notification
    private val PendingIntent.page get() = shadowOf(this).savedIntent.component?.shortClassName

    @Before fun setUp() {
        setClock(NOW)
        app.install(RAIL)
        app.screen(on = true, locked = false)
        Store.update { Data(trip = WATCHED, monitoring = true) }
    }

    private fun pass(millis: Long) = ShadowLooper.idleMainLooper(millis, TimeUnit.MILLISECONDS)

    private fun announce(notice: Notice) {
        pass(10) // 先后发的通知，时刻不能一样
        app.announce(notice)
    }

    @Test fun 正在用手机时_看得见本应用或者有权限才能直接跳() {
        announce(hit)
        assertNull("安卓不让在后台跳", opened)
        assertEquals("那就让横幅一直等着用户点", ".FoundActivity", alert.fullScreenIntent.page)
        announce(hit.copy(day = day("2027-01-21")))
        assertNull("几天同时有票，留一条就够了", alert.fullScreenIntent)
        app.visible = true
        announce(hit)
        assertEquals(RAIL, opened)
        assertNull("已经跳过去了，横幅不能一直挡着", alert.fullScreenIntent)

        pass(FRESH + MINUTE)
        app.visible = false
        ShadowSettings.setCanDrawOverlays(true)
        announce(hit)
        assertEquals(RAIL, opened)
        assertNull(alert.fullScreenIntent)
    }

    @Test fun 跳过一次_十分钟内只响铃不再跳() {
        app.visible = true
        announce(hit)
        assertEquals(RAIL, opened)
        pass(FRESH - MINUTE)
        announce(hit)
        assertNull("可能正在付款", opened)
        assertEquals(hit.title, alert.text())
        assertNull("也不能挡着", alert.fullScreenIntent)
        app.screen(on = false, locked = true)
        announce(hit)
        assertEquals("锁着屏就不会是在付款", ".FoundActivity", alert.fullScreenIntent.page)
        app.screen(on = true, locked = false)
        pass(2 * MINUTE)
        announce(hit)
        assertEquals(RAIL, opened)
    }

    @Test fun 演出快开售时不把人带走_关了开关也不跳() {
        app.visible = true
        Store.update { it.copy(plans = listOf(Plan(Kind.SHOW, "演唱会", NOW + 5 * MINUTE))) }
        announce(hit)
        app.screen(on = false, locked = true)
        announce(hit)
        assertNull(opened)
        assertNull("倒数大屏正要用", alert.fullScreenIntent)

        Store.update { Data(trip = WATCHED, jump = false) }
        announce(hit)
        app.screen(on = true, locked = false)
        announce(hit)
        assertNull(opened)
        assertNull(alert.fullScreenIntent)
    }

    @Test fun 票没了_横幅就换成不出声的一条_已经划掉的不再打扰() {
        val gone = Notice(NoticeKind.GONE, "票没了：1月20日 周三 G101", "还在继续查", hit.day)
        announce(hit)
        assertEquals(".FoundActivity", alert.fullScreenIntent.page)
        announce(gone)
        assertEquals("monitor", app.notices("HIT2027-01-20").single().channelId)
        assertEquals(gone.title, alert.text())
        assertNull(alert.fullScreenIntent)
        app.getSystemService<NotificationManager>()!!.cancelAll()
        announce(gone)
        assertEquals(emptyList<Notification>(), app.notices("HIT2027-01-20"))
        assertNull(opened)
    }

    @Test fun 只有查到票才跳() {
        app.visible = true
        for (kind in listOf(NoticeKind.TIP, NoticeKind.WARNING)) announce(Notice(kind, "都没票", "去候补"))
        assertNull(opened)
        assertEquals(".MainActivity", alert.contentIntent.page)
    }

    @Test fun 锁着屏就亮屏显示有票_点通知直接去买() {
        app.screen(on = false, locked = true, secured = true)
        announce(hit)
        assertNull(opened)
        assertEquals(".FoundActivity", alert.fullScreenIntent.page)
        assertEquals(listOf("看余票" to ".MainActivity", "停止监控" to ".MonitorService"), alert.actions.map { "${it.title}" to it.actionIntent.page })
        assertEquals(".OpenActivity", alert.contentIntent.page)
        Robolectric.buildActivity(OpenActivity::class.java, shadowOf(alert.contentIntent).savedIntent).create()
        assertEquals(RAIL, opened)
    }

    /* ---- 锁屏上的“有票了” ---- */

    private fun show(): ActivityScenario<FoundActivity> {
        app.found(open = true, NOW)
        val page = ActivityScenario.launch<FoundActivity>(FoundActivity.intent(app))
        shadowOf(app).clearNextStartedActivities() // 打开它自己的那次不算
        pass(1000)
        return page
    }

    private val ActivityScenario<FoundActivity>.closed: Boolean
        get() {
            var finishing = false
            onActivity { finishing = it.isFinishing }
            return finishing
        }

    @Test fun 要密码的手机_先显示哪些车有票_解锁就进() {
        app.screen(on = true, locked = true, secured = true)
        val page = show()
        rule.onNodeWithText("北京 → 上海").assertIsDisplayed()
        rule.onNodeWithText("有票了").assertIsDisplayed()
        rule.onNodeWithText("1月20日 周三").assertIsDisplayed()
        rule.onNodeWithText("G101").assertIsDisplayed()
        rule.onNodeWithText("二等座 5 张").assertIsDisplayed()
        assertNull("还没解锁", opened)
        app.screen(on = true, locked = false)
        pass(1000)
        assertEquals(RAIL, opened)
        assertTrue(page.closed)
    }

    @Test fun 要密码的手机_点按钮就去解锁再进() {
        app.screen(on = true, locked = true, secured = true)
        val page = show()
        rule.onNodeWithText("打开铁路12306").performClick()
        assertNull("还没解锁", opened)
        app.screen(on = true, locked = false)
        pass(1000)
        assertEquals(RAIL, opened)
        assertNull("只打开一次", opened)
        assertTrue(page.closed)
    }

    @Test fun 没设密码的手机_屏幕亮了就进() {
        app.screen(on = false, locked = false)
        val page = show()
        assertNull("屏幕还没亮", opened)
        app.screen(on = true, locked = false)
        pass(1000)
        assertEquals(RAIL, opened)
        assertTrue(page.closed)
    }

    @Test fun 票没了就说清楚_解锁后不跳() {
        app.screen(on = true, locked = true, secured = true)
        val page = show()
        app.found(open = false, NOW)
        pass(1000)
        rule.onNodeWithText("刚才的票没了").assertIsDisplayed()
        app.screen(on = true, locked = false)
        pass(1000)
        assertNull(opened)
        assertTrue(page.closed)
    }

    @Test fun 监控停了就关掉() {
        app.screen(on = true, locked = true, secured = true)
        val page = show()
        app.monitor.reset()
        rule.waitForIdle()
        assertTrue(page.closed)
    }

    @Test fun 刚查到票就被拒绝了_照样显示_放久了自己关掉() {
        app.screen(on = true, locked = true, secured = true)
        val page = show()
        app.found(open = true, NOW, Phase.STOPPED)
        rule.waitForIdle()
        rule.onNodeWithText("有票了").assertIsDisplayed()
        assertFalse(page.closed)
        pass(FRESH)
        assertTrue(page.closed)
        assertNull(opened)
    }
}
