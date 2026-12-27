/** 新建和修改提醒。 */
package app.tickethelper.ui

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.tickethelper.R
import app.tickethelper.TrueClock
import app.tickethelper.core.Draft
import app.tickethelper.core.Kind
import app.tickethelper.core.PLACES
import app.tickethelper.core.PLATFORMS
import app.tickethelper.core.beijing
import app.tickethelper.core.isMiniProgram
import app.tickethelper.core.label
import app.tickethelper.core.platformOf
import app.tickethelper.core.siteName
import app.tickethelper.openLink
import java.time.LocalDate

/** 12306 官网查各站起售时刻的页面。 */
const val SALE_TIME_PAGE = "https://www.12306.cn/index/view/infos/sale_time.html"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditPage(draft: Draft, original: Draft, onChange: (Draft) -> Unit, onSave: (Draft) -> Unit, onClose: () -> Unit) {
    var problem by remember { mutableStateOf<String?>(null) }
    var leaving by remember { mutableStateOf(false) }
    val change = { next: Draft -> problem = null; onChange(next) }
    val leave = { if (draft == original) onClose() else leaving = true }
    BackHandler(onBack = leave)
    Scaffold(
        Modifier.imePadding(), containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(if (draft.id == null) "新建提醒" else "修改提醒") },
                navigationIcon = { IconButton(leave) { Glyph(R.drawable.ic_back, "返回") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(Modifier.verticalScroll(rememberScrollState()).padding(padding).padding(16.dp)) {
            Ticket(draft.kind.paper, stub = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    problem?.let { Hint(it, warn = true) }
                    Button({
                        problem = draft.problem(TrueClock.now())
                        if (problem == null) onSave(draft)
                    }, Modifier.fillMaxWidth()) { Text("到点提醒我", Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.titleMedium) }
                }
            }) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (draft.id == null) Chips(Kind.entries, { it == draft.kind }, { it.label }) { kind ->
                        if (kind != draft.kind) change(Draft(kind, note = draft.note))
                    }
                    when (draft.kind) {
                        Kind.SHOW -> ShowFields(draft, change)
                        Kind.PLACE -> PlaceFields(draft, change)
                        Kind.RAIL -> RailFields(draft, change)
                    }
                    Field("抢票方案（可以不填）", draft.note, { change(draft.copy(note = it)) }, "先抢哪个，没有就换哪个", limit = 200, lines = 2)
                }
            }
        }
    }
    if (leaving) AlertDialog(
        { leaving = false }, title = { Text("不保存就退出？") },
        confirmButton = { TextButton(onClose) { Text("退出") } }, dismissButton = { TextButton({ leaving = false }) { Text("继续填") } },
    )
}

@Composable
private fun ColumnScope.ShowFields(draft: Draft, change: (Draft) -> Unit) {
    val context = LocalContext.current
    if (draft.id == null) Column {
        PasteButton("粘贴分享内容") {
            val text = context.clipboard()
            if (text.isBlank()) Toast.makeText(context, "剪贴板是空的，先去演出页点“分享”再复制", Toast.LENGTH_LONG).show()
            else change(draft.paste(text, TrueClock.now()))
        }
        Hint("在演出页点“分享”，复制后回来点这里，会自动认出名称和平台。同一场在几个平台卖，可以接着粘贴。")
    }
    Field("名称", draft.name, { change(draft.copy(name = it)) }, "某某演唱会 上海站")
    Section("在哪抢") {
        Chips(PLATFORMS.map { it.name }, { it in draft.platforms }, { it }) {
            change(draft.copy(platforms = if (it in draft.platforms) draft.platforms - it else draft.platforms + it))
        }
        for (link in draft.links) LinkRow(link) { change(draft.copy(links = draft.links - link)) }
    }
    WhenFields(draft, change)
}

@Composable
private fun PasteButton(label: String, onClick: () -> Unit) = OutlinedButton(onClick) {
    Glyph(R.drawable.ic_paste, null, Modifier.padding(end = 6.dp))
    Text(label)
}

@Composable
private fun LinkRow(link: String, onRemove: () -> Unit) = Column {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(siteName(link), fontWeight = FontWeight.SemiBold, maxLines = 1)
        Hint("的链接", Modifier.weight(1f))
        TextButton({ context.openLink(link) }) { Text("打开看看") }
        IconButton(onRemove) { Glyph(R.drawable.ic_close, "去掉这个链接") }
    }
    if (isMiniProgram(link)) Hint("先打开确认是官方的小程序。这种链接最长 30 天有效，过期了要换新的。", warn = true)
    else if (platformOf(link) == null) Hint("看不出是哪个购票平台。先打开确认是官方页面，再登录和付款。", warn = true)
}

@Composable
private fun ColumnScope.PlaceFields(draft: Draft, change: (Draft) -> Unit) {
    val context = LocalContext.current
    if (draft.id == null) Section("去哪") {
        Chips(PLACES, { it.name == draft.name }, { it.name }) { change(draft.copy(name = it.name, entrance = it.entrance).reckon()) }
    }
    Field(if (draft.id == null) "没有就自己填" else "名称", draft.name, { change(draft.copy(name = it).reckon()) }, "某某博物馆")
    if (draft.id == null) DayField("参观日期", draft.day) { change(draft.copy(day = it).reckon()) }
    WhenFields(draft, change)
    if (PLACES.any { it.name == draft.name }) Hint("按平时的规则推算，核对于 2026 年 12 月。节假日可能提前集中放票，以官方公告为准，可以自己改。")
    Field("在哪约", draft.entrance, { change(draft.copy(entrance = it)) }, "如：微信小程序“某某博物馆”", limit = 40)
    if ("微信" in draft.entrance) Hint("到点点一下就打开微信，名字已经复制好，粘贴搜索就行。微信不让直接跳进别人的小程序。")
    Section("官方预约链接（可以不填）") {
        for (link in draft.links) LinkRow(link) { change(draft.copy(links = draft.links - link)) }
        PasteButton("粘贴链接") {
            val pasted = draft.pasteLinks(context.clipboard(), TrueClock.now())
            if (pasted.links == draft.links) Toast.makeText(context, "剪贴板里没有新的链接", Toast.LENGTH_LONG).show()
            else change(pasted)
        }
        Hint("官方网页，或者官方短信里的小程序链接。填了就能一步直达。")
    }
}

@Composable
private fun ColumnScope.RailFields(draft: Draft, change: (Draft) -> Unit) {
    val context = LocalContext.current
    Field(if (draft.id == null) "从哪到哪" else "名称", draft.name, { change(draft.copy(name = it)) }, "北京 → 上海")
    if (draft.id == null) DayField("乘车日期", draft.day) { change(draft.copy(day = it).reckon()) }
    if (draft.id != null || draft.day != null) WhenFields(draft, change)
    if (draft.id == null) Hint("预售期 15 天，含乘车当天，起售日期会自动算好。起售时刻每个出发站不同，要去 12306 查。")
    Link("去 12306 查出发站的起售时刻 ›") { context.openLink(SALE_TIME_PAGE) }
}

@Composable
private fun WhenFields(draft: Draft, change: (Draft) -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    var choosing by remember { mutableStateOf(false) }
    DayField("${draft.kind.opening}日期", draft.date, Modifier.weight(1.3f)) { change(draft.copy(date = it)) }
    PickField("北京时间", draft.time?.label(), Modifier.weight(1f)) { choosing = true }
    if (choosing) TimeDialog(draft.time, { choosing = false }) { change(draft.copy(time = it)) }
}

@Composable
private fun DayField(label: String, day: LocalDate?, modifier: Modifier = Modifier.fillMaxWidth(), onPick: (LocalDate) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    PickField(label, day?.label(), modifier) { choosing = true }
    if (choosing) DateDialog(day, beijing(TrueClock.now()).toLocalDate(), { choosing = false }, onPick)
}

private fun Context.clipboard(): String =
    getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
