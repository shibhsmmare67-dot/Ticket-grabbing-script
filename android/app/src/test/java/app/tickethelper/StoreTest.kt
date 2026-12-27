package app.tickethelper

import androidx.test.core.app.ApplicationProvider
import app.tickethelper.core.BEIJING_STATION
import app.tickethelper.core.DAMAI
import app.tickethelper.core.DAY
import app.tickethelper.core.Kind
import app.tickethelper.core.MINUTE
import app.tickethelper.core.Plan
import app.tickethelper.core.Refused
import app.tickethelper.core.SHANGHAI
import app.tickethelper.core.STATIONS
import app.tickethelper.core.STATION_NAMES
import app.tickethelper.core.Trip
import app.tickethelper.core.at
import app.tickethelper.core.day
import java.io.File
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StoreTest {
    private val context = ApplicationProvider.getApplicationContext<App>()
    private val file = File(context.filesDir, "data.json")
    private val show = Plan(
        Kind.SHOW, "“某某”演唱会", at("2027-01-10 12:00"), listOf("大麦"), listOf(DAMAI),
        note = "先抢看台\n再抢内场", ready = setOf("login"), pending = listOf(MINUTE, 0, -15 * MINUTE),
    )
    private val place = Plan(Kind.PLACE, "故宫博物院", at("2027-01-11 20:00"), entrance = "微信小程序“故宫博物院”")

    @Test fun 存下来再读出来_一点不差() {
        val trip = Trip(
            BEIJING_STATION, SHANGHAI, setOf(day("2027-01-20"), day("2027-02-05")), setOf("硬卧", "二等座"), setOf("G"), "G101",
            LocalTime.of(8, 0), LocalTime.of(20, 30), people = 3, sameCity = false, saleTime = LocalTime.of(14, 30), interval = 5 * MINUTE,
        )
        for (data in listOf(Data(listOf(show, place), trip, monitoring = true, late = true, jump = false, queriedAt = 1, refusedAt = 2), Data())) {
            Store.update { data }
            Store.load(context)
            assertEquals(data, Store.data.value)
        }
    }

    @Test fun 旧版存的内容里没有的开关_用默认的() {
        Store.update { Data(listOf(show), jump = false) }
        file.writeText(JSONObject(file.readText()).apply { remove("jump") }.toString())
        Store.load(context)
        assertEquals(Data(listOf(show), jump = true), Store.data.value)
    }

    @Test fun 有一条坏了_不连累其他的() {
        Store.update { Data(listOf(show, place)) }
        val json = JSONObject(file.readText())
        json.getJSONArray("plans").getJSONObject(0).put("kind", "认不出的种类")
        file.writeText(json.toString())
        Store.load(context)
        assertEquals(listOf(place), Store.data.value.plans)
        file.writeText("整个文件都坏了")
        Store.load(context)
        assertEquals(Data(), Store.data.value)
    }

    @Test fun 车站表更新不了就先用旧的() {
        Store.refusedAt = TrueClock.now() // 还在冷却，不会真的去下载
        assertThrows(Refused::class.java) { runBlocking { context.stations() } }
        val saved = File(context.cacheDir, "stations.txt")
        saved.writeText(STATION_NAMES)
        saved.setLastModified(System.currentTimeMillis() - 31 * DAY)
        assertEquals(STATIONS, runBlocking { context.stations() })
    }
}
