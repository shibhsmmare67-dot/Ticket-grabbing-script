/** 提醒能不能准时响，取决于手机的这些设置。 */
package app.tickethelper

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.net.toUri

/** [fix] 打开能改这一项的系统页面。[urgent] 的不改好，到点就不响或者不准时。 */
class Check(val title: String, val problem: String, val ok: Boolean, val fix: Intent, val urgent: Boolean = true)

fun checks(context: Context): List<Check> {
    val notices = context.getSystemService(NotificationManager::class.java)
    val audio = context.getSystemService(AudioManager::class.java)
    val self = "package:${context.packageName}".toUri()
    val loud = notices.getNotificationChannel(Notices.ALARM)?.importance == NotificationManager.IMPORTANCE_HIGH
    return listOfNotNull(
        Check(
            "通知", "通知被关掉或关小了，到点不会提醒", notices.areNotificationsEnabled() && loud,
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
        ),
        Check(
            "闹钟音量", "闹钟音量是 0，到点听不见", audio.getStreamVolume(AudioManager.STREAM_ALARM) > 0,
            Intent(Settings.ACTION_SOUND_SETTINGS),
        ),
        if (Build.VERSION.SDK_INT in 31..32) Check(
            "准时的闹钟", "没有“闹钟和提醒”权限，可能晚响十几分钟", Alarms.canBeExact(context),
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, self),
        ) else null,
        if (Build.VERSION.SDK_INT >= 34) Check(
            "锁屏时亮屏", "没有“全屏通知”权限，锁屏时只响不亮屏", notices.canUseFullScreenIntent(),
            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, self),
        ) else null,
        Check(
            "后台运行", "会被系统省电限制，监控余票可能中断",
            context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
            @Suppress("BatteryLife") Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, self), urgent = false,
        ),
    )
}

fun appSettings(context: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
