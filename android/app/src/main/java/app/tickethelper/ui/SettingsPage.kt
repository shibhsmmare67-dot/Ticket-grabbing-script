/** “设置”页：检查提醒能不能准时响，试一次，校时，以及安全说明。 */
package app.tickethelper.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.tickethelper.Alarms
import app.tickethelper.Check
import app.tickethelper.R
import app.tickethelper.TrueClock
import app.tickethelper.appSettings
import app.tickethelper.core.MINUTE
import app.tickethelper.core.Plan
import app.tickethelper.core.SECOND
import app.tickethelper.core.countdown
import app.tickethelper.openSafely
import app.tickethelper.testPlan
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun SettingsPage(checks: List<Check>, test: Plan?, padding: PaddingValues) =
    Column(Modifier.verticalScroll(rememberScrollState()).padding(padding), Arrangement.spacedBy(16.dp)) {
        Reliability(checks)
        TryOut(test)
        Background()
        Clock()
        Panel("安全") {
            for (line in listOf(
                "不登录任何平台，也没有地方填账号、密码和身份证号。",
                "不替你点屏幕、不自动下单，也不申请能操作其他 App 的权限。“显示在其他应用上层”是可选的，只用来在有票时直接打开铁路12306。",
                "余票只查 12306，同一天的至少隔 1 分钟才再查。凌晨 1 点到 5 点和没起售的日期不查。12306 一拒绝就停，半小时内不能再开始。",
                "提醒和行程只存在这部手机里。会连接 12306 和三个校时服务器（阿里云、腾讯、国家授时中心），没有别的。",
            )) Hint("· $line")
        }
        val context = LocalContext.current
        Hint("版本 ${context.packageManager.getPackageInfo(context.packageName, 0).versionName}", Modifier.padding(start = 4.dp, bottom = 8.dp))
    }

@Composable
private fun Reliability(checks: List<Check>) = Panel(if (checks.all { it.ok }) "手机设置都没问题" else "这些设置会影响提醒") {
    val context = LocalContext.current
    for (check in checks) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CompositionLocalProvider(LocalContentColor provides if (check.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) {
            Glyph(if (check.ok) R.drawable.ic_check else R.drawable.ic_close, if (check.ok) "正常" else "有问题")
        }
        Column(Modifier.weight(1f)) {
            Text(check.title, fontWeight = FontWeight.SemiBold)
            if (!check.ok) Hint(check.problem, warn = true)
        }
        if (!check.ok) FilledTonalButton({ context.openSafely(check.fix, "请在系统设置里找到“购票助手”来修改") }) { Text("去打开") }
    }
}

@Composable
private fun TryOut(test: Plan?) = Panel("试一次") {
    val context = LocalContext.current
    val left = (test?.at ?: 0) - now()
    when {
        test == null || left <= 0 -> {
            Hint("真的走一遍：10 秒后手机会响，倒数 1 分钟，最后 5 秒每秒一声，长音那一刻就是开售。点完可以锁屏，再把 App 从多任务里划掉，看还响不响。")
            Button({ Alarms.add(context, testPlan(TrueClock.now())) }) { Text("10 秒后响一次") }
        }
        else -> {
            Text(if (left > MINUTE) "${(left - MINUTE + SECOND - 1) / SECOND} 秒后响，现在可以锁屏" else "正在倒数 ${countdown(left)}", fontWeight = FontWeight.SemiBold)
            OutlinedButton({ Alarms.remove(context, test) }) { Text("不试了") }
        }
    }
}

@Composable
private fun Background() = Panel("别让手机把它关掉") {
    val context = LocalContext.current
    Hint("很多手机会清理后台，清掉以后提醒就不响了。这部分 App 查不到，要你手动打开：")
    for (step in listOf(
        "在本 App 的系统设置里，允许自启动和后台运行，省电策略选“不限制”。",
        "华为、荣耀：设置 → 应用 → 应用启动管理，关掉“自动管理”，把允许自启动、允许关联启动、允许后台活动都打开。",
        "在多任务界面给它加锁，一键清理时就不会被清掉。",
        "锁屏时只响不亮屏，或者查到票不会自己跳，就看看权限里有没有“锁屏显示”和“后台弹出界面”，有就打开。",
    )) Hint("· $step")
    OutlinedButton({ context.openSafely(appSettings(context), "请在系统设置里找到“购票助手”") }) { Text("打开系统设置") }
}

@Composable
private fun Clock() = Panel("校时") {
    val context = LocalContext.current
    val sync by TrueClock.sync.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Hint(sync?.let { "已和 ${it.server} 校准，${lag(TrueClock.phoneLag())}。倒数用的是校准后的时间，不用去改手机时间。" } ?: "还没联网校准，先按手机自己的时间算。")
    Link(if (busy) "正在校时" else "重新校时", enabled = !busy) {
        busy = true
        scope.launch {
            if (TrueClock.calibrate(maxAge = 0)) Alarms.check(context)
            busy = false
        }
    }
}

private fun lag(millis: Long) = when {
    millis in -50..50 -> "手机时间很准"
    millis > 0 -> "手机慢了 %.1f 秒".format(Locale.ROOT, millis / 1000.0)
    else -> "手机快了 %.1f 秒".format(Locale.ROOT, -millis / 1000.0)
}
