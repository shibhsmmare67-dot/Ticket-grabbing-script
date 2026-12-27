package app.tickethelper

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.tickethelper.core.Plan
import app.tickethelper.ui.AppTheme
import app.tickethelper.ui.CountdownScreen

/** 倒数大屏。锁屏时闹钟响了，会直接亮屏显示它。 */
class CountdownActivity : LockScreenActivity() {
    private var id by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

    companion object {
        private const val ID = "id"

        fun intent(context: Context, plan: Plan): Intent = Intent(context, CountdownActivity::class.java)
            .putExtra(ID, plan.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
