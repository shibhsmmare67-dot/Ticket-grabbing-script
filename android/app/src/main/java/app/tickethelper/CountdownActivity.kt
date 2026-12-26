package app.tickethelper

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.tickethelper.core.Plan
import app.tickethelper.core.Target
import app.tickethelper.ui.AppTheme
import app.tickethelper.ui.CountdownScreen

/** 倒数大屏。锁屏时闹钟响了，会直接亮屏显示它。 */
class CountdownActivity : ComponentActivity() {
    private var id by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION") // 更新的系统用清单里的 showWhenLocked 和 turnScreenOn
        if (Build.VERSION.SDK_INT < 27) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        id = intent.getStringExtra(ID)
        setContent {
            val data by Store.data.collectAsState()
            val plan = data.plans.find { it.id == id }
            if (plan == null) LaunchedEffect(Unit) { finish() } // 提醒已经删掉了
            else AppTheme(dark = true) { CountdownScreen(plan, ::enter, ::finish) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        id = intent.getStringExtra(ID)
    }

    /** 锁着屏就先让用户解锁，再打开购票 App。 */
    private fun enter(target: Target, resume: Boolean) {
        val open = {
            open(target, resume)
            finish()
        }
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) return open()
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = open()
        })
    }

    companion object {
        private const val ID = "id"

        fun intent(context: Context, plan: Plan): Intent = Intent(context, CountdownActivity::class.java)
            .putExtra(ID, plan.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
