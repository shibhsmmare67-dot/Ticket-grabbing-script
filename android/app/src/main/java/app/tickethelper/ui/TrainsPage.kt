/** “余票”页：填行程，看余票，开始和停止监控。 */
package app.tickethelper.ui

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.tickethelper.R
import app.tickethelper.TrueClock
import app.tickethelper.app
import app.tickethelper.appSettings
import app.tickethelper.canJumpFromBackground
import app.tickethelper.core.Board
import app.tickethelper.core.Kind
import app.tickethelper.core.MAX_DATES
import app.tickethelper.core.MAX_PEOPLE
import app.tickethelper.core.MINUTE
import app.tickethelper.core.MonitorState
import app.tickethelper.core.PRESALE_DAYS
import app.tickethelper.core.Phase
import app.tickethelper.core.RAILWAY
import app.tickethelper.core.Refused
import app.tickethelper.core.Row as TrainRow
import app.tickethelper.core.SEATS
import app.tickethelper.core.Station
import app.tickethelper.core.TRAIN_KINDS
import app.tickethelper.core.Trip
import app.tickethelper.core.Unavailable
import app.tickethelper.core.beijing
import app.tickethelper.core.clock
import app.tickethelper.core.festival
import app.tickethelper.core.label
import app.tickethelper.core.railway
import app.tickethelper.core.saleDay
import app.tickethelper.core.searchStations
import app.tickethelper.core.summary
import app.tickethelper.core.tickets
import app.tickethelper.open
import app.tickethelper.openSafely
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.launch

/** [watching] 是正在监控的行程，[trip] 是表单里正在改的。[jump] 是查到票要不要直接打开铁路12306。 */
@Composable
fun TrainsPage(
    state: MonitorState, watching: Trip, trip: Trip, jump: Boolean, padding: PaddingValues,
    onChange: (Trip) -> Unit, onStart: (Trip) -> Unit, onStop: () -> Unit, onRemind: (LocalDate) -> Unit, onJump: (Boolean) -> Unit,
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val start = { ready: Trip ->
        onStart(ready)
        scope.launch { scroll.animateScrollTo(0) } // 大屏在最上面
        Unit
    }
    Column(Modifier.verticalScroll(scroll).padding(padding), Arrangement.spacedBy(16.dp)) {
        if (state.phase != Phase.IDLE) BoardPanel(state, watching)
        TripTicket(trip, state.active, state.active && trip != watching, onChange, start, onStop, onRemind)
        JumpPanel(jump, onJump)
        Panel("这样更容易买到") {
            Hint("没票时先去铁路12306 App 提交候补，那是主力：退票优先分给候补的人，提交越早、选的车次和日期越多越好。")
            Hint("监控是补充，能看到候补分完之后还剩的票。查询很克制，每分钟最多一次；12306 一拒绝就停，保护你的网络和账号。")
        }
    }
}

@Composable
private fun JumpPanel(jump: Boolean, onChange: (Boolean) -> Unit) = Panel("查到票以后") {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(context.canJumpFromBackground) }
    LifecycleResumeEffect(Unit) { // 可能刚从系统设置里改完回来
        allowed = context.canJumpFromBackground
        onPauseOrDispose { }
    }
    Row(
        Modifier.fillMaxWidth().toggleable(jump, role = Role.Switch, onValueChange = onChange),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Text("直接打开${RAILWAY.name}", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        Switch(jump, null)
    }
    if (!jump) return@Panel Hint("只响铃、弹通知，点通知才进。")
    Hint("· 锁着屏：自己亮屏，解锁就进；没设锁屏密码的不用解锁。")
    if (allowed) {
        Hint("· 正在用别的 App：直接跳过去。跳一次以后，10 分钟内再有票只响铃，免得打断你付款。")
    } else {
        Hint("· 正在用别的 App：弹横幅，一直等到你点，点了就进。想不点就跳，要点“去允许”，在列表里打开“购票助手”。这个权限有的手机叫“悬浮窗”，这里只用来跳转，不会在别的 App 上显示东西。")
        Link("去允许 ›") {
            val settings = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
            context.openSafely(settings, "请在系统设置里搜“显示在其他应用上层”或“悬浮窗”")
        }
        if (Build.VERSION.SDK_INT >= 35) {
            Hint("提示“受限设置”、打不开的话，到应用信息页点右上角“⋮”，选“允许受限设置”，再回来重新打开。")
            Link("应用信息 ›") { context.openSafely(appSettings(context), "请在系统设置里找到“购票助手”") }
        }
    }
    Hint("先在${RAILWAY.name} 里登录好，查一次同样的路线和日期。跳过去一般还停在那一页，刷新一下就能选车次。")
}

/* ---- 行程表单 ---- */

@Composable
private fun TripTicket(
    trip: Trip, active: Boolean, changed: Boolean,
    onChange: (Trip) -> Unit, onStart: (Trip) -> Unit, onStop: () -> Unit, onRemind: (LocalDate) -> Unit,
) {
    val today = beijing(now()).toLocalDate()
    var problem by remember { mutableStateOf<String?>(null) }
    val change = { next: Trip -> problem = null; onChange(next) }
    Ticket(Kind.RAIL.paper, stub = {
        problem?.let { Hint(it, Modifier.padding(bottom = 8.dp), warn = true) }
        if (!active || changed) Button({
            problem = trip.problem(today)
            if (problem == null) onStart(trip)
        }, Modifier.fillMaxWidth()) {
            Text(if (active) "按新条件重新监控" else "开始监控余票", Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.titleMedium)
        }
        if (active) OutlinedButton(onStop, Modifier.fillMaxWidth()) { Text("停止监控") }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StationField("出发站", trip.from, Modifier.weight(1f)) { change(trip.copy(from = it)) }
                IconButton({ change(trip.copy(from = trip.to, to = trip.from)) }) { Glyph(R.drawable.ic_swap, "交换出发站和到达站") }
                StationField("到达站", trip.to, Modifier.weight(1f)) { change(trip.copy(to = it)) }
            }
            Section("乘车日期") {
                DayGrid(today, trip.dates) { day ->
                    if (day in trip.dates) change(trip.copy(dates = trip.dates - day))
                    else if (trip.dates.count { it >= today } < MAX_DATES) change(trip.copy(dates = trip.dates + day))
                    else problem = "乘车日期最多选 $MAX_DATES 天"
                }
                val later = trip.dates.filter { it >= today.plusDays(PRESALE_DAYS) }.minOrNull()
                if (later == null) Hint("可以多选。没有底色的还没起售，到点会自动开始查。")
                else Link("${saleDay(later).label()} 起售，设个提醒 ›") { onRemind(later) }
            }
            Section("席别") { Chips(SEATS.keys, { it in trip.seats }, { it }) { change(trip.copy(seats = trip.seats.toggle(it))) } }
            Section("乘车人数") { Chips(1..MAX_PEOPLE, { it == trip.people }, { "$it" }) { change(trip.copy(people = it)) } }
            More(trip, change)
        }
    }
}

private fun <T> Set<T>.toggle(item: T) = if (item in this) this - item else this + item

@Composable
private fun ColumnScope.More(trip: Trip, change: (Trip) -> Unit) {
    var shown by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (shown) "收起" else "展开") { shown = !shown }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("更多条件", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        Glyph(R.drawable.ic_expand, null, Modifier.rotate(if (shown) 180f else 0f))
    }
    if (!shown) return
    Section("车型，不选就是都可以") {
        Chips(TRAIN_KINDS.keys, { it in trip.kinds }, { TRAIN_KINDS.getValue(it) }) { change(trip.copy(kinds = trip.kinds.toggle(it))) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TimeField("最早出发", trip.earliest, Modifier.weight(1f)) { change(trip.copy(earliest = it)) }
        TimeField("最晚出发", trip.latest, Modifier.weight(1f)) { change(trip.copy(latest = it)) }
    }
    Field("只看这些车次（可以不填）", trip.codes, { change(trip.copy(codes = it)) }, "如 G101 G103")
    TimeField("还没起售的日期，几点起售", trip.saleTime, Modifier.fillMaxWidth()) { change(trip.copy(saleTime = it)) }
    Section("多久查一次") {
        Chips(listOf(1L, 2L, 5L, 10L), { it * MINUTE == trip.interval }, { "$it 分钟" }) { change(trip.copy(interval = it * MINUTE)) }
    }
    Row(
        Modifier.fillMaxWidth().toggleable(trip.sameCity, role = Role.Checkbox) { change(trip.copy(sameCity = it)) }.padding(vertical = 6.dp),
        Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(trip.sameCity, null)
        Text("同城的其他车站也可以")
    }
}

@Composable
private fun TimeField(label: String, time: LocalTime?, modifier: Modifier, onPick: (LocalTime) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    PickField(label, time?.label(), modifier) { choosing = true }
    if (choosing) TimeDialog(time, { choosing = false }, onPick)
}

/** 五周的日历，一格一天。 */
@Composable
private fun DayGrid(today: LocalDate, chosen: Set<LocalDate>, onToggle: (LocalDate) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    val monday = today.minusDays(today.dayOfWeek.ordinal.toLong())
    Row { for (name in "一二三四五六日") Hint("$name", Modifier.weight(1f).semantics { contentDescription = "周$name" }, align = TextAlign.Center) }
    for (week in 0L until 5) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (weekday in 0L until 7) {
            val day = monday.plusDays(week * 7 + weekday)
            DayCell(day, today, day in chosen, Modifier.weight(1f)) { onToggle(day) }
        }
    }
}

@Composable
private fun DayCell(day: LocalDate, today: LocalDate, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val holiday = festival(day)
    val note = holiday ?: if (day.dayOfMonth == 1 || day == today) "${day.monthValue}月" else null
    val later = day >= today.plusDays(PRESALE_DAYS)
    val back = when {
        chosen -> colors.primary
        day < today || later -> Color.Transparent
        else -> colors.surface.copy(alpha = .75f)
    }
    val ink = when {
        chosen -> colors.onPrimary
        day < today -> colors.onSurface.copy(alpha = .3f)
        else -> colors.onSurface
    }
    Column(
        modifier.clip(RoundedCornerShape(7.dp)).background(back)
            .toggleable(chosen, enabled = day >= today, role = Role.Checkbox) { onClick() }
            .semantics { contentDescription = "${day.label()}${holiday.orEmpty()}，${if (later) "还没起售" else "在售"}" }
            .heightIn(min = 46.dp).padding(vertical = 3.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Text("${day.dayOfMonth}", color = ink, fontWeight = if (chosen) FontWeight.Bold else null)
        note?.let { Text(it, fontSize = capped(10.sp, 12.dp), lineHeight = 1.2.em, maxLines = 1, color = if (holiday != null && !chosen) colors.error else ink) }
    }
}

/* ---- 选车站 ---- */

@Composable
private fun StationField(label: String, station: Station?, modifier: Modifier, onPick: (Station) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Column(modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { choosing = true }.padding(vertical = 4.dp)) {
        Hint(label)
        Text(
            station?.name ?: "选车站", fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (station == null) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface,
        )
        HorizontalDivider(thickness = 2.dp)
    }
    if (choosing) StationDialog(label, { choosing = false }) { choosing = false; onPick(it) }
}

private val BIG_CITIES = listOf("北京", "上海", "广州", "深圳", "杭州", "南京", "武汉", "成都", "重庆", "西安", "长沙", "郑州")

@Composable
private fun StationDialog(label: String, onDismiss: () -> Unit, onPick: (Station) -> Unit) = Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val app = LocalContext.current.app
    var stations by remember { mutableStateOf<List<Station>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var text by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(attempt) {
        problem = null
        try {
            stations = app.stations()
        } catch (error: Refused) {
            problem = error.message
        } catch (error: Unavailable) {
            problem = error.message
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    SideEffect { // 底色总是浅的，状态栏的字要深色才看得见
        if (window != null) WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.systemBarsPadding().imePadding()) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onDismiss) { Glyph(R.drawable.ic_back, "返回") }
                OutlinedTextField(
                    text, { text = it }, Modifier.weight(1f).focusRequester(focus), singleLine = true,
                    label = { Text(label) }, placeholder = { Text("站名、拼音或首字母") },
                )
            }
            val all = stations
            if (all == null) Column(Modifier.padding(20.dp)) {
                Hint(problem ?: "正在从 12306 下载车站表，稍等几秒", warn = problem != null)
                if (problem != null) Button({ attempt++ }, Modifier.padding(top = 12.dp)) { Text("重试") }
            } else {
                val found = if (text.isBlank()) BIG_CITIES.mapNotNull { city -> all.find { it.name == city } } else searchStations(all, text, limit = 30)
                if (found.isEmpty()) Hint("没有找到“$text”", Modifier.padding(20.dp))
                LazyColumn {
                    items(found, key = { it.code }) { station ->
                        Row(Modifier.fillMaxWidth().clickable { onPick(station) }.padding(horizontal = 22.dp, vertical = 14.dp)) {
                            Text(station.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Hint(station.pinyin)
                        }
                    }
                }
            }
        }
    }
}

/* ---- 余票大屏 ---- */

@Composable
private fun BoardPanel(state: MonitorState, trip: Trip) = Surface(
    Modifier.fillMaxWidth(), RoundedCornerShape(CORNER), Led.back, Led.text, border = BorderStroke(1.dp, Led.line),
) {
    Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), Arrangement.spacedBy(8.dp)) {
        val context = LocalContext.current
        Text("${trip.from?.name} → ${trip.to?.name}", style = MaterialTheme.typography.titleMedium)
        Text(state.summary(now(), live = true), color = Led.amber, style = MaterialTheme.typography.bodyMedium)
        var chosen by rememberSaveable { mutableStateOf<LocalDate?>(null) }
        val board = state.boards.find { it.day == chosen } ?: state.boards.firstOrNull()
        if (state.boards.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (item in state.boards) DayTab(item, item == board) { chosen = item.day }
        }
        if (board != null) Trains(board, trip)
        val open = board?.takeIf { it.open > 0 } ?: state.boards.find { it.open > 0 }
        if (open != null) {
            val buy = { context.open(railway(trip, open.day), resume = true) }
            Button(buy, Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(Led.green, Led.back)) { Text(RAILWAY.label) }
        }
    }
}


@Composable
private fun DayTab(board: Board, chosen: Boolean, onClick: () -> Unit) = Surface(
    onClick, shape = RoundedCornerShape(8.dp), color = if (chosen) Led.line else Color.Transparent,
    contentColor = if (chosen) Led.text else Led.dim, border = BorderStroke(1.dp, Led.line),
) {
    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(6.dp)) {
        Text(board.day.label())
        if (board.open > 0) Text("${board.open} 趟", color = Led.green, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ColumnScope.Trains(board: Board, trip: Trip) {
    var all by rememberSaveable { mutableStateOf(false) }
    val rows = if (all) board.rows else board.rows.filter { it.fits }
    if (rows.isEmpty()) Text(if (board.rows.isEmpty()) "这天没有直达的车次" else "没有符合条件的车次", color = Led.dim)
    for (row in rows) {
        HorizontalDivider(color = Led.line)
        TrainItem(row, trip)
    }
    if (board.rows.any { !it.fits }) {
        Link(if (all) "只看符合条件的" else "看这天全部 ${board.rows.size} 趟", color = Led.dim) { all = !all }
    }
    Text("${clock(board.checkedAt)} 查到的", color = Led.dim, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun TrainItem(row: TrainRow, trip: Trip) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    val train = row.train
    val moment = DIGITS.copy(fontSize = capped(18.sp, 24.dp), lineHeight = 1.3.em)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(train.code, Modifier.widthIn(min = 72.dp).padding(end = 10.dp), style = moment, softWrap = false)
        Column(Modifier.weight(1f)) {
            Text(train.depart, style = moment)
            Text(train.fromName, color = Led.dim, style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.weight(1f)) {
            Text(train.arrive, style = moment)
            Text(train.toName, color = Led.dim, style = MaterialTheme.typography.bodySmall)
        }
        Text(train.duration, color = Led.dim, style = MaterialTheme.typography.bodySmall)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        for ((seat, value) in train.seats) {
            val color = when (seat) {
                in row.buyable -> Led.green
                in trip.seats -> Led.amber
                else -> Led.dim
            }
            Text("$seat ${tickets(value)}", color = color, style = MaterialTheme.typography.bodyMedium, fontWeight = if (seat in row.buyable) FontWeight.SemiBold else null)
        }
    }
}
