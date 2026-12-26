package app.tickethelper.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.tickethelper.core.MINUTE
import app.tickethelper.core.Plan
import app.tickethelper.core.Target
import app.tickethelper.core.advice
import app.tickethelper.core.countdown
import app.tickethelper.core.headline
import app.tickethelper.core.momentLabel
import app.tickethelper.core.targets

/** 像车站大屏一样的倒计时，隔着桌子也看得清。 */
@Composable
fun CountdownScreen(plan: Plan, onOpen: (Target, resume: Boolean) -> Unit, onClose: () -> Unit) {
    val now = now()
    val left = plan.at - now
    val view = LocalView.current
    SideEffect { view.keepScreenOn = left in -MINUTE..2 * MINUTE }
    Column(
        Modifier.fillMaxSize().background(Led.back).systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Text("${momentLabel(plan.at)} ${plan.kind.opening}", color = Led.dim)
        Text(
            plan.title, Modifier.padding(top = 6.dp), color = Led.text, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.headlineSmall.copy(lineBreak = LineBreak.Heading), fontWeight = FontWeight.Bold,
        )
        BasicText(
            if (left > 0) countdown(left).removePrefix("00:") else headline(left, plan.kind.opening),
            Modifier.fillMaxWidth().padding(vertical = 20.dp),
            style = DIGITS.copy(color = if (left > 0) Led.amber else Led.green, textAlign = TextAlign.Center, lineHeight = 1.2.em),
            maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 28.sp, maxFontSize = 88.sp),
        )
        val lines = advice(plan, plan.stage(now)).replace("。", "。\n").trim() // 一句一行
        Text(lines, color = Led.text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
        if (plan.note.isNotEmpty()) Text("方案：${plan.note}", Modifier.padding(top = 10.dp), color = Led.dim, textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (target in plan.targets) Button(
                { onOpen(target, left <= MINUTE) }, Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(Led.green, Led.back),
            ) { Text("打开${target.name}", Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.titleMedium) }
        }
        TextButton(onClose, Modifier.padding(top = 8.dp)) { Text("关掉这个页面", color = Led.dim) }
    }
}
