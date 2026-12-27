package app.tickethelper

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import app.tickethelper.core.MINUTE
import app.tickethelper.core.Notice
import app.tickethelper.core.NoticeKind
import app.tickethelper.core.SECOND
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 比这更久的等待就让手机去休眠，到点用系统闹钟叫醒。 */
private const val LONG_WAIT = 16 * MINUTE

const val KILLED = "点“开始监控余票”继续；去“设置”放行后台运行，就不容易再被关掉"

/** 在后台监控余票。规则都在 core/Monitor.kt 里，这里只管让它在手机上一直跑。 */
class MonitorService : Service() {
    private val scope = MainScope()
    private val alarm = Channel<Unit>(Channel.CONFLATED)
    private lateinit var awake: PowerManager.WakeLock
    private var job: Job? = null

    override fun onCreate() {
        super.onCreate()
        awake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tickethelper:monitor")
        awake.setReferenceCounted(false)
        scope.launch {
            app.monitor.state.collect { state ->
                if (state.active) Notices.show(this@MonitorService, Notices.MONITOR_ID, Notices.monitoring(this@MonitorService, state))
            }
        }
    }

    /** 被系统关掉后会自动重启，那时 [intent] 是空的，接着监控。 */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when {
            intent?.action == STOP -> {
                job?.cancel()
                app.monitor.reset()
                Notices.clearHits(this)
                finish()
                return START_NOT_STICKY
            }
            intent?.action == WAKE && job?.isActive == true -> alarm.trySend(Unit)
            else -> start()
        }
        return START_STICKY
    }

    private fun start() {
        try {
            ServiceCompat.startForeground(
                this, Notices.MONITOR_ID, Notices.monitoring(this, app.monitor.state.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } catch (error: IllegalStateException) { // 被系统关掉又自动重启时，没放行后台运行的手机不让继续
            Log.w("Monitor", "系统不让留在后台", error)
            Notices.ticket(this, Notice(NoticeKind.WARNING, "监控被系统关掉了", KILLED))
            return finish()
        }
        awake.acquire()
        Notices.clearHits(this)
        Store.update { it.copy(monitoring = true) }
        job?.cancel()
        job = scope.launch {
            TrueClock.calibrate()
            try {
                app.monitor.run(Store.data.value.trip, ::sleepUntil)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) { // 出了没料到的错也要告诉用户，不能一直显示“监控中”
                Log.e("Monitor", "监控出错", error)
                app.monitor.fail("程序出错，监控已停止（$error）")
                Notices.ticket(app, Notice(NoticeKind.WARNING, "监控已停止", "程序出错：$error"))
            }
            finish()
        }
    }

    private fun finish() {
        Store.update { it.copy(monitoring = false) }
        getSystemService(AlarmManager::class.java).cancel(wakeIntent())
        stopSelf()
    }

    /** 分段等待：手机时间被往回调时也会重新计算，不会一直干等。 */
    private suspend fun sleepUntil(moment: Long) {
        val longest = moment - TrueClock.now()
        val nap = longest > LONG_WAIT
        if (nap) {
            Alarms.set(this, moment, wakeIntent())
            awake.release()
        }
        while (true) {
            val left = moment - TrueClock.now()
            if (left !in 1..longest) break
            withTimeoutOrNull(minOf(left, 30 * SECOND)) { alarm.receive() }
        }
        if (nap) awake.acquire()
    }

    private fun wakeIntent(): PendingIntent = PendingIntent.getBroadcast(
        this, 1, Intent(this, AlarmReceiver::class.java).setAction(WAKE), PendingIntent.FLAG_IMMUTABLE,
    )

    override fun onDestroy() {
        scope.cancel()
        awake.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val STOP = "stop"
        const val WAKE = "wake"
    }
}

/** 启动前台服务。App 在后台、又不是被准时闹钟叫醒时，系统可能不允许，那就返回 false。 */
fun Context.startInBackground(service: Class<out Service>, action: String? = null): Boolean = try {
    startForegroundService(Intent(this, service).setAction(action))
    true
} catch (error: IllegalStateException) {
    Log.w("Service", "系统不让在后台启动 ${service.simpleName}", error)
    false
}
