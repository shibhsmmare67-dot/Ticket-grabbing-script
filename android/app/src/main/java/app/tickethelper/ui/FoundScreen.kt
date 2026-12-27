package app.tickethelper.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.tickethelper.core.Board
import app.tickethelper.core.MINUTE
import app.tickethelper.core.MonitorState
import app.tickethelper.core.RAILWAY
import app.tickethelper.core.Trip
import app.tickethelper.core.clock
import app.tickethelper.core.label
import app.tickethelper.core.summary
import kotlinx.coroutines.delay

/** 锁屏时查到票的大屏。[boards] 是有票的日期，跟着监控结果变，票没了也会说。 */
@Composable
fun FoundScreen(boards: List<Board>, state: MonitorState, trip: Trip, onBuy: () -> Unit, onClose: () -> Unit) {
    val view = LocalView.current
    LaunchedEffect(boards.isEmpty()) {
        view.keepScreenOn = boards.isNotEmpty()
        delay(MINUTE)
        view.keepScreenOn = false
    }
    Column(Modifier.fillMaxSize().background(Led.back).systemBarsPadding().padding(24.dp)) {
        Text("${trip.from?.name} → ${trip.to?.name}", color = Led.text, style = MaterialTheme.typography.titleLarge)
        Text(
            if (boards.isEmpty()) "刚才的票没了" else "有票了", Modifier.padding(top = 4.dp), fontWeight = FontWeight.Bold,
            color = if (boards.isEmpty()) Led.amber else Led.green, style = MaterialTheme.typography.headlineLarge,
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp), Arrangement.spacedBy(10.dp)) {
            if (boards.isEmpty()) Text(state.summary(now(), live = true), color = Led.text)
            for (board in boards) {
                Text(board.day.label(), color = Led.text, style = MaterialTheme.typography.titleMedium)
                for (row in board.rows) if (row.buyable.isNotEmpty()) {
                    HorizontalDivider(color = Led.line)
                    TrainItem(row, trip)
                }
                Text("${clock(board.checkedAt)} 查到的", color = Led.dim, style = MaterialTheme.typography.bodySmall)
            }
        }
        Button(onBuy, Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(Led.green, Led.back)) {
            Text(RAILWAY.label, Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.titleMedium)
        }
        TextButton(onClose, Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp)) { Text("关掉这个页面", color = Led.dim) }
    }
}
