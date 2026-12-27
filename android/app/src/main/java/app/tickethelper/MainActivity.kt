package app.tickethelper

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.BundleCompat
import androidx.lifecycle.lifecycleScope
import app.tickethelper.core.Draft
import app.tickethelper.core.Kind
import app.tickethelper.core.Trip
import app.tickethelper.core.beijing
import app.tickethelper.core.clock
import app.tickethelper.core.momentLabel
import app.tickethelper.core.nextMoment
import app.tickethelper.ui.AppTheme
import app.tickethelper.ui.Banner
import app.tickethelper.ui.DIGITS
import app.tickethelper.ui.EditPage
import app.tickethelper.ui.Glyph
import app.tickethelper.ui.PlansPage
import app.tickethelper.ui.SettingsPage
import app.tickethelper.ui.TrainsPage
import app.tickethelper.ui.now
import java.io.Serializable
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var tab by mutableIntStateOf(PLANS)
    private var draft by mutableStateOf<Draft?>(null) // 正在填的提醒
    private var original = Draft() // 开始填时的样子，用来判断改没改
    private var trip by mutableStateOf(Trip()) // 余票页正在填的行程
    private var checks by mutableStateOf(emptyList<Check>())
    private val snackbar = SnackbarHostState()

    private val askToNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { checks = checks(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            val today = beijing(TrueClock.now()).toLocalDate()
            trip = Store.data.value.trip.run { copy(dates = dates.filter { it >= today }.toSet()) }
            handle(intent)
        } else {
            tab = savedInstanceState.getInt(TAB)
            draft = savedInstanceState.read<Draft>("draft")
            original = savedInstanceState.read<Draft>("original") ?: Draft()
            trip = savedInstanceState.read<Trip>("trip") ?: Trip()
        }
        setContent { AppTheme { Screen() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(TAB, tab)
        outState.putSerializable("draft", draft)
        outState.putSerializable("original", original)
        outState.putSerializable("trip", trip)
    }

    private inline fun <reified T : Serializable> Bundle.read(key: String) = BundleCompat.getSerializable(this, key, T::class.java)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** 点通知进来就切到对应的页面；从购票 App 分享进来就帮忙填好。 */
    private fun handle(intent: Intent) {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return // 从最近任务回来的，上次已经处理过
        tab = intent.getIntExtra(TAB, tab).coerceIn(TABS.indices)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: return
        if (draft?.id != null || draft == null) edit(Draft())
        draft = draft?.paste(text, TrueClock.now())
    }

    override fun onStart() {
        super.onStart()
        app.visible = true
    }

    override fun onStop() {
        app.visible = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        checks = checks(this)
        Alarms.check(this)
        lifecycleScope.launch { if (TrueClock.calibrate()) Alarms.check(this@MainActivity) }
    }

    private fun edit(start: Draft) {
        original = start
        draft = start
    }

    private fun save(done: Draft) {
        val plan = done.toPlan()
        Alarms.add(this, plan)
        draft = null
        tab = PLANS
        askForNotifications()
        val first = Store.data.value.plans.find { it.id == plan.id }?.let { nextMoment(listOf(it)) } ?: return
        lifecycleScope.launch { snackbar.showSnackbar("设好了，${momentLabel(first, TrueClock.now())} 第一次提醒你") }
    }

    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33) askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Composable
    private fun Screen() {
        val data by Store.data.collectAsState()
        val monitor by app.monitor.state.collectAsState()
        draft?.let { return EditPage(it, original, { next -> draft = next }, ::save) { draft = null } }
        val plans = data.plans.filter { it.id != TEST_ID }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = { Header(TABS[tab].first) },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    TABS.forEachIndexed { index, (_, name, icon) ->
                        NavigationBarItem(tab == index, { tab = index }, { Glyph(icon, null) }, label = { Text(name) })
                    }
                }
            },
            floatingActionButton = {
                if (tab == PLANS && plans.isNotEmpty()) {
                    ExtendedFloatingActionButton({ edit(Draft()) }) {
                        Glyph(R.drawable.ic_add, null)
                        Text("新建提醒", Modifier.padding(start = 8.dp))
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { bars ->
            val padding = PaddingValues(16.dp, 4.dp, 16.dp, if (tab == PLANS) 88.dp else 20.dp) // 计划页给悬浮按钮留位置
            Box(Modifier.padding(bars).consumeWindowInsets(bars).imePadding()) {
                when (tab) {
                    PLANS -> PlansPage(plans, padding, banner(data.late, plans.isNotEmpty()), { edit(Draft(it)) }) { edit(Draft(it)) }
                    TRAINS -> TrainsPage(
                        monitor, data.trip, trip, data.jump, padding, { trip = it },
                        onStart = { ready ->
                            Store.update { it.copy(trip = ready) }
                            startInBackground(MonitorService::class.java)
                            askForNotifications()
                        },
                        onStop = { startService(Intent(this@MainActivity, MonitorService::class.java).setAction(MonitorService.STOP)) },
                        onRemind = { day ->
                            val route = listOfNotNull(trip.from, trip.to).takeIf { it.size == 2 }?.joinToString(" → ") { it.name }
                            edit(Draft(Kind.RAIL, route.orEmpty(), day = day).reckon())
                        },
                        onJump = { on -> Store.update { it.copy(jump = on) } },
                    )
                    else -> SettingsPage(checks, data.plans.find { it.id == TEST_ID }, padding)
                }
            }
        }
    }

    @Composable
    private fun Header(title: String) = Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Column(horizontalAlignment = Alignment.End) {
            Text(clock(now()), style = DIGITS.copy(fontSize = 18.sp, lineHeight = 22.sp))
            Text("北京时间", fontSize = 11.sp, lineHeight = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    private fun banner(late: Boolean, hasPlans: Boolean): (@Composable () -> Unit)? {
        val problem = checks.find { !it.ok && it.urgent }
        if (late) return {
            Banner("有一条提醒没能按时响。可能是手机关机，也可能是系统把本 App 关掉了", "怎么办") {
                Store.update { it.copy(late = false) }
                tab = SETTINGS
            }
        }
        if (hasPlans && problem != null) return {
            Banner(problem.problem, "去打开") { openSafely(problem.fix, "请在系统设置里找到“购票助手”来修改") }
        }
        return null
    }

    companion object {
        const val TAB = "tab"
        const val PLANS = 0
        const val TRAINS = 1
        const val SETTINGS = 2
        private val TABS = listOf(
            Triple("开抢计划", "计划", R.drawable.ic_ticket),
            Triple("火车余票", "余票", R.drawable.ic_train),
            Triple("设置", "设置", R.drawable.ic_settings),
        )
    }
}
