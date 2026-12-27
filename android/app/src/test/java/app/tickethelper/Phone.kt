/** 测试里假装手机上的样子：装了哪些 App、亮没亮屏、锁没锁。 */
package app.tickethelper

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import app.tickethelper.core.BEIJING_STATION
import app.tickethelper.core.Board
import app.tickethelper.core.MonitorState
import app.tickethelper.core.Phase
import app.tickethelper.core.Row
import app.tickethelper.core.SHANGHAI
import app.tickethelper.core.Trip
import app.tickethelper.core.day
import app.tickethelper.core.train
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager

/** 把手机时间定在 [now]，不联网校时。 */
fun setClock(now: Long) {
    ShadowAlarmManager.setAutoSchedule(false)
    SystemClock.setCurrentTimeMillis(now)
    TrueClock.ask = { 0 }
    runBlocking { TrueClock.calibrate(maxAge = 0) }
}

/** 装一个 App。[site] 是它能直接打开的网站。 */
fun App.install(appId: String, site: String? = null) = shadowOf(packageManager).run {
    val activity = ComponentName(appId, "$appId.Main")
    addActivityIfNotPresent(activity)
    addIntentFilterForActivity(activity, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
    if (site != null) addIntentFilterForActivity(activity, IntentFilter(Intent.ACTION_VIEW).apply {
        addCategory(Intent.CATEGORY_DEFAULT)
        addDataScheme("https")
        addDataAuthority(site, null)
    })
}

/** [on] 亮屏，[locked] 停在锁屏，[secured] 要密码才能解开。 */
fun App.screen(on: Boolean, locked: Boolean, secured: Boolean = false) {
    shadowOf(getSystemService(PowerManager::class.java)).turnScreenOn(on)
    val lock = shadowOf(getSystemService(KeyguardManager::class.java))
    lock.setKeyguardLocked(locked)
    lock.setIsDeviceLocked(secured)
}

val WATCHED = Trip(BEIJING_STATION, SHANGHAI, setOf(day("2027-01-20"), day("2027-01-21")))

/** 假装监控刚在 [now] 查到 1 月 20 日的结果。[open] 是有没有票。 */
fun App.found(open: Boolean, now: Long, phase: Phase = Phase.RUNNING) {
    val row = Row(train("二等座" to if (open) "5" else "无"), true, if (open) listOf("二等座") else emptyList())
    val field = monitor.javaClass.getDeclaredField("_state").apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    (field.get(monitor) as MutableStateFlow<MonitorState>).value =
        MonitorState(phase, "", now + 60_000, listOf(Board(day("2027-01-20"), now, listOf(row))))
}

/** 通知栏里标着 [tag] 的通知。 */
fun App.notices(tag: String): List<Notification> =
    getSystemService(NotificationManager::class.java).activeNotifications.filter { it.tag == tag }.map { it.notification }

fun Notification?.text(key: String = Notification.EXTRA_TITLE) = this?.extras?.getCharSequence(key)?.toString()
