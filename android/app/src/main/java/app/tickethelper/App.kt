package app.tickethelper

import android.app.Application
import android.content.Context
import android.os.PowerManager
import android.util.AtomicFile
import androidx.core.util.readText
import app.tickethelper.core.BUSY
import app.tickethelper.core.DAY
import app.tickethelper.core.MIN_INTERVAL
import app.tickethelper.core.Monitor
import app.tickethelper.core.Notice
import app.tickethelper.core.NoticeKind
import app.tickethelper.core.Railway
import app.tickethelper.core.Refused
import app.tickethelper.core.SECOND
import app.tickethelper.core.Station
import app.tickethelper.core.Unavailable
import app.tickethelper.core.coolingDown
import app.tickethelper.core.parseStations
import app.tickethelper.core.railway
import app.tickethelper.core.rushing
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class App : Application() {
    private val railway by lazy { Railway() }

    /** 整个 App 只有一个：停止再开始也记得刚查过什么，不会多查。 */
    val monitor by lazy { Monitor(railway, TrueClock::now, Store, ::announce) }

    /** 本 App 的界面正开着。 */
    var visible = false

    /** 上次从本 App 去购票的时刻。 */
    var openedAt = 0L

    /** 上次有票时，为它亮屏或者留住横幅的时刻。 */
    private var urgedAt = 0L

    /**
     * 监控有消息就发通知；查到票还要去铁路12306。正在用手机时直接跳过去，安卓不让跳就留一条横幅等着点；
     * 锁着屏的，由 [FoundActivity] 亮屏带过去。
     */
    fun announce(notice: Notice) {
        val data = Store.data.value
        val now = TrueClock.now()
        val using = inUse
        val paying = using && now - openedAt in 0 until BUSY
        val jump = notice.kind == NoticeKind.HIT && data.jump && !paying && !rushing(data.plans, now)
        val direct = jump && using && (visible || canJumpFromBackground)
        val urgent = jump && !direct && now - urgedAt !in 0 until MIN_INTERVAL // 几天同时有票，留一条横幅就够了
        if (urgent) urgedAt = now
        Notices.ticket(this, notice, urgent)
        if (direct) open(railway(data.trip, notice.day), resume = true)
    }

    private val awake by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tickethelper:alarm").apply { setReferenceCounted(false) }
    }

    override fun onCreate() {
        super.onCreate()
        Store.load(this)
        Notices.createChannels(this)
        if (Store.data.value.monitoring) monitor.fail("监控被系统关掉了。$KILLED")
    }

    /** 被闹钟叫醒后先撑一会儿，免得手机在服务接手之前又睡过去。 */
    fun stayAwake() = awake.acquire(10 * SECOND)

    /** 车站表。存在手机里，满 30 天就更新，更新不了先用旧的；一份都没有时抛 [Refused] 或 [Unavailable]。 */
    suspend fun stations(): List<Station> {
        val file = AtomicFile(File(cacheDir, "stations.txt"))
        val saved = withContext(Dispatchers.IO) { readOrNull { parseStations(file.readText()) }.orEmpty() }
        val age = System.currentTimeMillis() - file.baseFile.lastModified()
        if (saved.isNotEmpty() && age < 30 * DAY) return saved
        return try {
            download(file)
        } catch (error: Refused) {
            saved.ifEmpty { throw error }
        } catch (error: Unavailable) {
            saved.ifEmpty { throw error }
        }
    }

    private suspend fun download(file: AtomicFile): List<Station> {
        Store.coolingDown(TrueClock.now())?.let { throw Refused(it) }
        val stations = try {
            withContext(Dispatchers.IO) { railway.stations() }
        } catch (error: Refused) {
            Store.refusedAt = TrueClock.now()
            throw error
        }
        withContext(Dispatchers.IO) {
            file.save(stations.joinToString("") { "@|${it.name}|${it.code}|${it.pinyin}|${it.abbr}" })
        }
        return stations
    }
}

val Context.app get() = applicationContext as App
