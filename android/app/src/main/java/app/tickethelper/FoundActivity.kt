package app.tickethelper

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.tickethelper.core.FRESH
import app.tickethelper.core.SECOND
import app.tickethelper.core.found
import app.tickethelper.core.railway
import app.tickethelper.ui.AppTheme
import app.tickethelper.ui.FoundScreen
import app.tickethelper.ui.now
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 锁屏时查到票，就亮屏显示有哪些车。一解锁就进铁路12306；没设锁屏密码的，亮屏就进。 */
class FoundActivity : LockScreenActivity() {
    private val screen by lazy { getSystemService(PowerManager::class.java) }
    private var closing: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val state by app.monitor.state.collectAsState()
            val data by Store.data.collectAsState()
            val boards = state.found(now())
            if (boards.isEmpty() && !state.active) LaunchedEffect(Unit) { finish() } // 监控已经停了，没什么可看的
            else AppTheme(dark = true) { FoundScreen(boards, state, data.trip, ::buy, ::finish) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // 指纹、人脸、密码都能解锁，隔一会儿看一眼最省事。要等屏幕亮了再走，不然进了铁路12306 屏幕还是黑的
                while (!screen.isInteractive || keyguard.isDeviceLocked) delay(SECOND / 2)
                if (day() == null) finish() else buy()
            }
        }
        closeLater()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        closeLater()
    }

    /** 不能一直占着锁屏。 */
    private fun closeLater() {
        closing?.cancel()
        closing = lifecycleScope.launch {
            delay(FRESH)
            finish()
        }
    }

    private fun day() = app.monitor.state.value.found(TrueClock.now()).firstOrNull()?.day

    private fun buy() = enter(railway(Store.data.value.trip, day()), resume = true)

    companion object {
        fun intent(context: Context): Intent = Intent(context, FoundActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
