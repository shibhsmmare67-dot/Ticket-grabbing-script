package app.tickethelper

import android.app.AlarmManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.content.getSystemService
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.tickethelper.core.BEIJING_STATION
import app.tickethelper.core.DAMAI
import app.tickethelper.core.DAY
import app.tickethelper.core.Kind
import app.tickethelper.core.MAOYAN
import app.tickethelper.core.MINUTE
import app.tickethelper.core.SECOND
import app.tickethelper.core.SHANGHAI
import app.tickethelper.core.STATION_NAMES
import app.tickethelper.core.at
import app.tickethelper.core.day
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private val NOW = at("2027-01-08 12:00")
private const val SHARED = "【某某演唱会 上海站】开售时间：1月10日 12:00 $DAMAI 点击链接打开"

/** 像用户那样从头点到尾。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w360dp-h780dp-xhdpi", instrumentedPackages = ["app.tickethelper"])
class AppTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app = ApplicationProvider.getApplicationContext<App>()
    private val nextAlarm get() = shadowOf(app.getSystemService<AlarmManager>()).scheduledAlarms.singleOrNull()?.triggerAtMs

    @Before fun setUp() = setClock(NOW)

    private fun launch(change: Intent.() -> Unit = {}) =
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).apply(change))

    private fun share(text: CharSequence, flags: Int = 0) = launch {
        action = Intent.ACTION_SEND
        putExtra(Intent.EXTRA_TEXT, text)
        addFlags(flags)
    }

    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun scrollAndTap(text: String) = rule.onNodeWithText(text).performScrollTo().performClick()

    @Test fun 从购票应用分享进来_补上第二个平台_保存_打勾() {
        share(SHARED)
        rule.onNodeWithText("某某演唱会 上海站").assertIsDisplayed()
        app.getSystemService<ClipboardManager>()!!.setPrimaryClip(ClipData.newPlainText("", MAOYAN))
        scrollAndTap("粘贴分享内容")
        scrollAndTap("到点提醒我")
        val plan = Store.data.value.plans.single()
        assertEquals(listOf(Kind.SHOW, "某某演唱会 上海站", at("2027-01-10 12:00")), listOf(plan.kind, plan.title, plan.at))
        assertEquals(listOf("大麦", "猫眼") to listOf(DAMAI, MAOYAN), plan.platforms to plan.links)
        assertEquals(plan.at - DAY, nextAlarm)
        rule.onNodeWithText("设好了，1月9日 周六 12:00 第一次提醒你").assertIsDisplayed()
        rule.onNodeWithText("打开大麦").assertIsDisplayed()
        tap("App 更新到最新版，登录好账号")
        rule.onNodeWithText("App 更新到最新版，登录好账号").assertIsOn()
        assertEquals(setOf("login"), Store.data.value.plans.single().ready)
    }

    @Test fun 填错了会说清楚_改好就能保存() {
        launch()
        tap("景点展馆")
        scrollAndTap("到点提醒我")
        rule.onNodeWithText("请选一个景点，或者自己填").assertIsDisplayed()
        scrollAndTap("故宫博物院")
        scrollAndTap("到点提醒我")
        rule.onNodeWithText("请把放票时间选好").assertIsDisplayed()
        scrollAndTap("参观日期")
        rule.onNodeWithContentDescription("下个月", substring = true).assertExists()
        rule.onNodeWithText("2027年1月18日", substring = true).performClick()
        tap("确定")
        scrollAndTap("到点提醒我")
        val plan = Store.data.value.plans.single()
        assertEquals("故宫博物院 1月18日" to at("2027-01-11 20:00"), plan.title to plan.at)
    }

    @Test fun 修改和删除() {
        share(SHARED)
        scrollAndTap("到点提醒我")
        rule.onNodeWithContentDescription("更多").performClick()
        tap("修改")
        rule.onNode(hasSetTextAction() and hasText("某某演唱会 上海站")).performTextInput("第二场 ")
        scrollAndTap("到点提醒我")
        assertEquals("第二场 某某演唱会 上海站", Store.data.value.plans.single().title)
        rule.onNodeWithContentDescription("更多").performClick()
        tap("删除")
        tap("留着")
        assertEquals(1, Store.data.value.plans.size)
        rule.onNodeWithContentDescription("更多").performClick()
        tap("删除")
        tap("删除")
        assertEquals(emptyList<Any>() to null, Store.data.value.plans to nextAlarm)
    }

    @Test fun 从最近任务回来_不会又填一遍上次分享的内容() {
        share(SHARED, Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        rule.onNodeWithText("要抢什么票？").assertIsDisplayed()
    }

    private fun pickStation(field: String, typed: String, name: String) {
        tap(field)
        rule.waitUntil(5000) { rule.onAllNodesWithText("shanghai").fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasSetTextAction()).performTextInput(typed)
        rule.onAllNodesWithText(name)[0].performClick()
    }

    @Test fun 选好行程开始监控余票() {
        File(app.cacheDir, "stations.txt").writeText(STATION_NAMES)
        launch()
        tap("余票")
        scrollAndTap("开始监控余票")
        rule.onNodeWithText("请从列表里选择出发站和到达站").assertIsDisplayed()
        rule.onNodeWithText("出发站").performScrollTo()
        pickStation("出发站", "bj", "北京")
        pickStation("到达站", "shanghai", "上海")
        rule.onNodeWithContentDescription("1月9日", substring = true).performClick()
        rule.onNodeWithContentDescription("1月15日", substring = true).performClick()
        scrollAndTap("开始监控余票")
        val trip = Store.data.value.trip
        assertEquals(BEIJING_STATION to SHANGHAI, trip.from to trip.to)
        assertEquals(setOf(day("2027-01-09"), day("2027-01-15")), trip.dates)
        assertEquals(MonitorService::class.java.name, shadowOf(app).nextStartedService.component?.className)
    }

    @Test fun 查到票要不要直接跳_可以关掉_权限可以去开() {
        launch()
        tap("余票")
        scrollAndTap("去允许 ›")
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, shadowOf(app).nextStartedActivity.action)
        rule.onNodeWithText("直接打开铁路12306").performScrollTo().assertIsOn().performClick().assertIsOff()
        assertEquals(false, Store.data.value.jump)
        rule.onNodeWithText("只响铃、弹通知，点通知才进。").assertExists()
        rule.onNodeWithText("去允许 ›").assertDoesNotExist()
    }

    @Test fun 景点贴上官方链接_就能一步直达() {
        launch()
        tap("景点展馆")
        scrollAndTap("故宫博物院")
        scrollAndTap("粘贴链接")
        app.getSystemService<ClipboardManager>()!!.setPrimaryClip(ClipData.newPlainText("", "【故宫】点击 https://wxaurl.cn/abc 预约"))
        scrollAndTap("粘贴链接")
        rule.onNodeWithText("先打开确认是官方的小程序", substring = true).performScrollTo().assertIsDisplayed()
        scrollAndTap("参观日期")
        rule.onNodeWithText("2027年1月18日", substring = true).performClick()
        tap("确定")
        scrollAndTap("到点提醒我")
        assertEquals(listOf("https://wxaurl.cn/abc"), Store.data.value.plans.single().links)
        tap("打开微信小程序")
        assertEquals("https://wxaurl.cn/abc", shadowOf(app).nextStartedActivity.dataString)
    }

    @Test fun 没起售的日期可以直接设提醒() {
        launch()
        tap("余票")
        rule.onNodeWithContentDescription("2月5日", substring = true).performClick()
        tap("1月22日 周五 起售，设个提醒 ›")
        rule.onNodeWithText("2月5日 周五").assertIsDisplayed()
        rule.onNodeWithText("1月22日 周五").assertIsDisplayed()
    }

    @Test fun 试一次_十秒后响_不出现在计划里() {
        launch()
        tap("设置")
        scrollAndTap("10 秒后响一次")
        assertEquals(NOW + 10.0 * SECOND, nextAlarm!!.toDouble(), 1000.0)
        rule.onNodeWithText("秒后响，现在可以锁屏", substring = true).assertIsDisplayed()
        tap("计划")
        rule.onNodeWithText("要抢什么票？").assertIsDisplayed()
        SystemClock.setCurrentTimeMillis(NOW + MINUTE)
        tap("设置")
        scrollAndTap("不试了")
        assertEquals(null, nextAlarm)
    }
}
