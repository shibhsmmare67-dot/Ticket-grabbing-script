package app.tickethelper

import android.app.KeyguardManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import app.tickethelper.core.Target

/** 会自己亮屏、锁着屏也能显示的页面。 */
abstract class LockScreenActivity : ComponentActivity() {
    protected val keyguard: KeyguardManager by lazy { getSystemService(KeyguardManager::class.java) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION") // 更新的系统用清单里的 showWhenLocked 和 turnScreenOn
        if (Build.VERSION.SDK_INT < 27) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
    }

    /** 打开购票 App。锁着屏就先让用户解锁；没设密码的，系统会直接解开。 */
    protected fun enter(target: Target, resume: Boolean) {
        val go = {
            if (!isFinishing) open(target, resume)
            finish()
        }
        if (!keyguard.isKeyguardLocked) return go()
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = go()
        })
    }
}
