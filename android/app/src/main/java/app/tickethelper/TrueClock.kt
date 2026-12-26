package app.tickethelper

import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import app.tickethelper.core.MINUTE
import app.tickethelper.core.NTP_SERVERS
import app.tickethelper.core.ntpOffset
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** 校准过的时钟。校准后按开机计时走，手机时间被改动也不受影响；没校准时就用手机时间。 */
object TrueClock {
    /** [ahead] 是真实时间减去开机计时。 */
    data class Sync(val ahead: Long, val server: String, val syncedAt: Long)

    private val _sync = MutableStateFlow<Sync?>(null)
    val sync = _sync.asStateFlow()

    /** 问一台服务器：真实时间比开机计时快多少。 */
    @VisibleForTesting var ask: (server: String) -> Long = { ntpOffset(it, local = SystemClock::elapsedRealtime) }

    fun now(): Long = _sync.value?.let { it.ahead + SystemClock.elapsedRealtime() } ?: System.currentTimeMillis()

    /** 手机时钟慢了多少毫秒，快了为负。 */
    fun phoneLag(): Long = now() - System.currentTimeMillis()

    /** 真实时间 [moment] 在手机时钟上是什么时候。设闹钟、显示系统倒计时用。 */
    fun onPhone(moment: Long): Long = moment - phoneLag()

    /** 向网络时间服务器校准；[maxAge] 内校准过就不再重复。返回现在是否校准过。 */
    suspend fun calibrate(maxAge: Long = 10 * MINUTE): Boolean = withContext(Dispatchers.IO) {
        _sync.value?.let { if (SystemClock.elapsedRealtime() - it.syncedAt in 0 until maxAge) return@withContext true }
        for (server in NTP_SERVERS) {
            try {
                _sync.value = Sync(ask(server), server, SystemClock.elapsedRealtime())
                break
            } catch (_: IOException) {
                // 换下一个
            }
        }
        _sync.value != null
    }
}
