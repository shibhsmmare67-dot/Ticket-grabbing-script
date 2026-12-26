/** “计划”页：每条提醒是一张票，倒计时、准备清单和打开 App 的按钮都在票上。 */
package app.tickethelper.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.tickethelper.Alarms
import app.tickethelper.R
import app.tickethelper.Store
import app.tickethelper.TrueClock
import app.tickethelper.core.CHECKLIST
import app.tickethelper.core.Kind
import app.tickethelper.core.MINUTE
import app.tickethelper.core.Plan
import app.tickethelper.core.SECOND
import app.tickethelper.core.countdown
import app.tickethelper.core.headline
import app.tickethelper.core.momentLabel
import app.tickethelper.core.shareText
import app.tickethelper.core.targets
import app.tickethelper.core.where
import app.tickethelper.open
import app.tickethelper.openSafely
import kotlinx.coroutines.delay

/** 校准过的现在，每秒更新，正好踩在整秒上。 */
@Composable
fun now(): Long = produceState(TrueClock.now()) {
    while (true) {
        delay(SECOND - TrueClock.now() % SECOND)
        value = TrueClock.now()
    }
}.value

@Composable
fun PlansPage(plans: List<Plan>, padding: PaddingValues, banner: (@Composable () -> Unit)?, onNew: (Kind) -> Unit, onEdit: (Plan) -> Unit) =
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        banner?.let { item { it() } }
        if (plans.isEmpty()) item { Welcome(onNew) }
        itemsIndexed(plans, key = { _, plan -> plan.id }) { index, plan -> PlanTicket(plan, open = index == 0) { onEdit(plan) } }
        if (plans.any { it.kind == Kind.SHOW }) item { SecondChances() }
    }

@Composable
private fun Welcome(onNew: (Kind) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Text("要抢什么票？", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Hint("设好开售时间，到点手机会像闹钟一样响，点一下就进购票 App。下单要你自己点。")
    for ((kind, about) in listOf(
        Kind.SHOW to "演唱会、话剧、球赛。大麦、猫眼、票星球、纷玩岛、秀动、会员购",
        Kind.PLACE to "故宫、国博、三星堆这类要提前约的地方",
        Kind.RAIL to "算好哪天起售。余票在“余票”页监控",
    )) {
        val pressable = Modifier.clip(RoundedCornerShape(CORNER)).clickable(role = Role.Button) { onNew(kind) }
        Ticket(kind.paper, pressable, stub = { Text("设一个提醒 ›", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary) }) {
            Text(kind.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Hint(about, Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun PlanTicket(plan: Plan, open: Boolean, onEdit: () -> Unit) {
    val context = LocalContext.current
    val now = now()
    Ticket(plan.kind.paper, stub = {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            plan.targets.forEachIndexed { index, target ->
                val enter = { context.open(target) }
                if (index == 0) Button(enter) { Text("打开${target.name}") } else OutlinedButton(enter) { Text("打开${target.name}") }
            }
        }
        if (plan.targets.isEmpty() || plan.kind == Kind.PLACE) Hint("去${plan.where}约票")
        if (plan.note.isNotEmpty()) Text("方案：${plan.note}", Modifier.padding(vertical = 6.dp))
        if (now < plan.at) Checklist(plan, open)
    }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Hint(plan.kind.label, Modifier.weight(1f))
            PlanMenu(plan, onEdit)
        }
        Text(plan.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("${momentLabel(plan.at)} ${plan.kind.opening}", Modifier.padding(top = 2.dp))
        Spacer(Modifier.height(10.dp))
        val left = plan.at - now
        Text(
            if (left > 0) countdown(left) else headline(left, plan.kind.opening), style = DIGITS,
            color = if (left < 10 * MINUTE) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun PlanMenu(plan: Plan, onEdit: () -> Unit) = Box {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    IconButton({ open = true }) { Glyph(R.drawable.ic_more, "更多") }
    DropdownMenu(open, { open = false }) {
        DropdownMenuItem({ Text("修改") }, { open = false; onEdit() })
        DropdownMenuItem({ Text("发给同伴") }, {
            open = false
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, plan.shareText())
            context.openSafely(Intent.createChooser(send, null), "没有能分享的 App")
        })
        DropdownMenuItem({ Text("删除") }, { open = false; deleting = true })
    }
    if (deleting) AlertDialog(
        { deleting = false }, title = { Text("删除这条提醒？") }, text = { Text("${plan.title}，删除后到点不会响。") },
        confirmButton = { TextButton({ deleting = false; Alarms.remove(context, plan) }) { Text("删除") } },
        dismissButton = { TextButton({ deleting = false }) { Text("留着") } },
    )
}

@Composable
private fun Checklist(plan: Plan, open: Boolean) {
    val items = CHECKLIST.getValue(plan.kind)
    val done = items.keys.count { it in plan.ready }
    var shown by rememberSaveable(plan.id) { mutableStateOf(open && done < items.size) }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (shown) "收起" else "展开") { shown = !shown }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (done == items.size) "都准备好了" else "开售前要准备好", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        Hint("$done/${items.size}")
        Glyph(R.drawable.ic_expand, null, Modifier.rotate(if (shown) 180f else 0f))
    }
    if (shown) for ((key, text) in items) {
        val ready = key in plan.ready
        Row(
            Modifier.fillMaxWidth().toggleable(ready, role = Role.Checkbox) { checked ->
                Store.update { data ->
                    data.copy(plans = data.plans.map { if (it.id == plan.id) it.copy(ready = if (checked) it.ready + key else it.ready - key) else it })
                }
            }.padding(vertical = 5.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Checkbox(ready, null)
            Text(text, color = if (ready) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun SecondChances() = Panel("演出没抢到，还有机会") {
    for ((name, about) in listOf(
        "捡漏" to "下单后超时没付款的订单会自动取消（大麦一般是 15 分钟），票可能重新放出来。那时会再提醒你一次。",
        "缺货登记" to "票档变灰后点进去登记。有票时平台按登记先后通知，记得打开它的通知权限。",
        "官方候补" to "大麦的部分演出支持：先付款排队，有票时按付款先后补给你，没补上全额退款。这才是正规的“代抢”，会收服务费，以页面为准。",
    )) Column {
        Text(name, fontWeight = FontWeight.SemiBold)
        Hint(about)
    }
    Hint("别找人代抢，也别用抢票外挂：要交出账号和证件，订单还可能被平台取消。")
}

/** 黄色的提示条，点了去处理。 */
@Composable
fun Banner(text: String, action: String, onClick: () -> Unit) = Surface(
    onClick, Modifier.fillMaxWidth(), shape = RoundedCornerShape(CORNER),
    color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(action, fontWeight = FontWeight.SemiBold)
    }
}
