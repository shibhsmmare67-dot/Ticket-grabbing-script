/** 所有通知。 */
package app.tickethelper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.tickethelper.core.DAY
import app.tickethelper.core.MINUTE
import app.tickethelper.core.MonitorState
import app.tickethelper.core.Notice
import app.tickethelper.core.NoticeKind
import app.tickethelper.core.Plan
import app.tickethelper.core.RAILWAY
import app.tickethelper.core.Target
import app.tickethelper.core.direct
import app.tickethelper.core.message
import app.tickethelper.core.railway
import app.tickethelper.core.summary
import app.tickethelper.core.targets

object Notices {
    /** 走闹钟音量，静音和勿扰模式下也会响。 */
    const val ALARM = "alarm"
    private const val INFO = "info"
    private const val MONITOR = "monitor"

    const val COUNTDOWN_ID = 1
    const val MONITOR_ID = 2

    val ALARM_SOUND: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    fun createChannels(context: Context) {
        val ring = Uri.parse("android.resource://${context.packageName}/${R.raw.ring}")
        val tone = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val channels = listOf(
            NotificationChannel(ALARM, "开售闹钟和有票提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "走闹钟音量，手机静音时也会响"
                setSound(ring, ALARM_SOUND)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 400)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
            NotificationChannel(INFO, "提前准备和开售后捡漏", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(tone, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
            },
            NotificationChannel(MONITOR, "余票监控状态", NotificationManager.IMPORTANCE_LOW),
        )
        manager(context).createNotificationChannels(channels)
    }

    /** 开售前后某个阶段的提醒。[lead] 为 0 是开售那一刻。 */
    fun remind(context: Context, plan: Plan, lead: Long) {
        val (title, body) = message(plan, lead, TrueClock.now())
        val channel = if (lead == DAY || lead < 0) INFO else ALARM
        val resume = lead <= MINUTE
        val notification = builder(context, channel, title, body)
            .setContentIntent(if (lead == DAY) openMain(context) else enter(context, plan, resume))
            .setAutoCancel(true)
            .setCategory(if (channel == ALARM) Notification.CATEGORY_ALARM else Notification.CATEGORY_REMINDER)
            .addTargets(context, plan.targets, resume)
        // 开售那一刻用户正要点购买，不能弹出来挡着；长音和震动已经提醒了
        if (lead == 0L && CountdownService.running) notification.setSilent(true)
        else if (channel == ALARM) notification.wakeScreen(context, plan)
        post(context, plan.id, notification)
    }

    /** 最后 1 分钟倒数时一直显示的通知。 */
    fun countdown(context: Context, plan: Plan?): Notification {
        if (plan == null) return builder(context, MONITOR, "倒数结束", "").build()
        return builder(context, ALARM, "马上${plan.kind.opening}：${plan.title}", message(plan, MINUTE, plan.at).body)
            .wakeScreen(context, plan)
            .setContentIntent(enter(context, plan, resume = true))
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setWhen(TrueClock.onPhone(plan.at)).setShowWhen(true)
            .setUsesChronometer(true).setChronometerCountDown(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addTargets(context, plan.targets, resume = true)
            .build()
    }

    /** 余票监控的消息。[urgent] 是锁着屏就亮屏，正在用手机就让横幅一直留着，直到用户处理。 */
    fun ticket(context: Context, notice: Notice, urgent: Boolean = false) {
        val hit = notice.kind == NoticeKind.HIT
        val gone = notice.kind == NoticeKind.GONE
        val tag = (if (gone) NoticeKind.HIT else notice.kind).name + (notice.day ?: "")
        if (gone && shown(context, tag).isEmpty()) return // “有票”那条已经点过或者划掉了，不用再说
        val board = openMain(context, MainActivity.TRAINS)
        val notification = builder(context, if (hit) ALARM else if (gone) MONITOR else INFO, notice.title, notice.body)
            .setAutoCancel(true)
            .setCategory(if (hit) Notification.CATEGORY_ALARM else Notification.CATEGORY_STATUS)
        if (hit) {
            notification.setContentIntent(openTarget(context, railway(Store.data.value.trip, notice.day), resume = true))
                .addAction(0, "看余票", board).addAction(0, "停止监控", stopMonitor(context))
            if (urgent) notification.setFullScreenIntent(openFound(context), true)
            clear(context, NoticeKind.TIP.name) // 有票了，“都没票”那条就过时了
        } else {
            notification.setContentIntent(board).addTargets(context, listOf(RAILWAY), resume = false)
        }
        post(context, tag, notification)
    }

    /** 停止监控，或者换了条件重新开始，以前的“有票”就不作数了。 */
    fun clearHits(context: Context) {
        for (old in manager(context).activeNotifications) {
            if (old.tag.orEmpty().startsWith(NoticeKind.HIT.name)) manager(context).cancel(old.tag, old.id)
        }
    }

    fun monitoring(context: Context, state: MonitorState): Notification =
        builder(context, MONITOR, "正在监控余票", state.summary(TrueClock.now()))
            .setContentIntent(openMain(context, MainActivity.TRAINS))
            .setOngoing(true)
            .addAction(0, "停止", stopMonitor(context))
            .build()

    fun cancel(context: Context, plan: Plan) = clear(context, plan.id)

    fun show(context: Context, id: Int, notification: Notification) = manager(context).notify(id, notification)

    /** 换掉 [tag] 原来的那条。不能直接更新它：安卓只为新出现的通知亮屏，而旧的可能一直没划掉。所以轮流用两个编号。 */
    private fun post(context: Context, tag: String, notification: NotificationCompat.Builder) {
        val old = shown(context, tag)
        manager(context).notify(tag, if (0 in old) 1 else 0, notification.build())
        for (id in old) manager(context).cancel(tag, id)
    }

    /** 通知栏里还留着的 [tag]，返回它们的编号。 */
    private fun shown(context: Context, tag: String) = manager(context).activeNotifications.filter { it.tag == tag }.map { it.id }

    private fun clear(context: Context, tag: String) = repeat(2) { id -> manager(context).cancel(tag, id) }

    fun openMain(context: Context, tab: Int = MainActivity.PLANS): PendingIntent = PendingIntent.getActivity(
        context, tab,
        Intent(context, MainActivity::class.java).putExtra(MainActivity.TAB, tab)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun stopMonitor(context: Context): PendingIntent = PendingIntent.getService(
        context, 1, Intent(context, MonitorService::class.java).setAction(MonitorService.STOP), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun openCountdown(context: Context, plan: Plan): PendingIntent = PendingIntent.getActivity(
        context, plan.id.hashCode(), CountdownActivity.intent(context, plan), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun openFound(context: Context): PendingIntent =
        PendingIntent.getActivity(context, 0, FoundActivity.intent(context), PendingIntent.FLAG_IMMUTABLE)

    private fun openTarget(context: Context, target: Target, resume: Boolean): PendingIntent = PendingIntent.getActivity(
        context, target.hashCode() * 2 + (if (resume) 1 else 0), OpenActivity.intent(context, target, resume),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** 点通知直接进购票 App；有几个平台要选的，先到倒数页面。 */
    private fun enter(context: Context, plan: Plan, resume: Boolean): PendingIntent =
        plan.direct?.let { openTarget(context, it, resume) } ?: openCountdown(context, plan)

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    private fun builder(context: Context, channel: String, title: String, body: String) =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_ticket)
            .setColor(ContextCompat.getColor(context, R.color.brand))
            .setContentTitle(title)
            .setContentText(body.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

    /** 黑着屏或锁着屏，就亮屏打开倒数页面。正在用手机时不这样做，不然横幅会一直挡着购票 App。 */
    private fun NotificationCompat.Builder.wakeScreen(context: Context, plan: Plan) = apply {
        if (!context.inUse) setFullScreenIntent(openCountdown(context, plan), true)
    }

    /** 通知上最多放 3 个按钮。 */
    private fun NotificationCompat.Builder.addTargets(context: Context, targets: List<Target>, resume: Boolean) = apply {
        for (target in targets.take(3)) addAction(0, target.label, openTarget(context, target, resume))
    }
}
