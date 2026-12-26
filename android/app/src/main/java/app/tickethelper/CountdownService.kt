package app.tickethelper

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.core.app.ServiceCompat
import app.tickethelper.core.MINUTE
import app.tickethelper.core.Plan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** 开售前最后 1 分钟：保持手机不休眠，再校一次时，倒数并放提示音。万一被系统关掉，到点还有闹钟兜底。 */
class CountdownService : Service() {
    private val scope = MainScope()
    private lateinit var awake: PowerManager.WakeLock

    override fun onCreate() {
        super.onCreate()
        running = true
        awake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tickethelper:countdown")
        awake.setReferenceCounted(false)
        scope.launch {
            TrueClock.calibrate(maxAge = MINUTE)
            follow()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        show(next()) // 系统要求启动后马上显示通知，哪怕提醒刚好被删掉了
        return START_NOT_STICKY
    }

    private fun next(): Plan? = Store.data.value.plans.filter { it.countingDown }.minByOrNull { it.at }

    /** 倒数最近的那条；提醒被删掉或改了时间就跟着变。同一时刻有几个开售，只倒数一次。 */
    private suspend fun follow() {
        var current: Pair<Long, Job>? = null
        Store.data.map { next()?.at }.distinctUntilChanged().collect { at ->
            current?.let { (old, job) -> if (TrueClock.now() < old) job.cancel() else job.join() } // 开售了就让长音放完
            if (at == null) return@collect stopSelf()
            show(next())
            current = at to scope.launch { countDown(at) }
        }
    }

    private fun show(plan: Plan?) {
        awake.acquire(3 * MINUTE)
        ServiceCompat.startForeground(
            this, Notices.COUNTDOWN_ID, Notices.countdown(this, plan), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        plan?.let { Notices.cancel(this, it) } // 提前 10 分钟的那条不用留着了
    }

    private suspend fun countDown(at: Long) = coroutineScope {
        launch(Dispatchers.IO) {
            try {
                beepUntil(at)
            } catch (error: CancellationException) {
                throw error
            } catch (error: RuntimeException) { // 有的手机打不开声音，不能连累提醒
                Log.w("Countdown", "提示音放不出来", error)
            }
        }
        waitUntil(at)
        @Suppress("DEPRECATION") // 新写法要 Android 13
        getSystemService(Vibrator::class.java)
            .vibrate(VibrationEffect.createOneShot(800, VibrationEffect.DEFAULT_AMPLITUDE), Notices.ALARM_SOUND)
        Alarms.check(this@CountdownService) // 进入“开售了”这一阶段；没有别的要倒数，服务就会停下
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        awake.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        var running = false
            private set
    }
}
