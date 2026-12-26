package app.tickethelper.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 模拟的 12306：按官网的真实数据格式回应，测试全程不访问真实站点。 */
private class Fake12306 {
    var mode = "ok"
    var queryPath = "leftTicket/queryG"
    var session = "session-1"
    var lines = listOf(trainLine("G101", "06:20", "11:58", "05:38", "二等座" to "有", "商务座" to "3", "一等座" to "--"))
    val requests = mutableListOf<Pair<String, Map<String, List<String>>>>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val url = "http://127.0.0.1:${server.address.port}"
    val paths get() = requests.map { it.first.substringBefore('?') }

    init {
        server.createContext("/") { exchange ->
            requests += exchange.requestURI.toString() to exchange.requestHeaders.toMap()
            val (status, body) = answer(exchange)
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong().takeIf { it > 0 } ?: -1)
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    fun close() = server.stop(0)

    private fun answer(exchange: HttpExchange): Pair<Int, String> {
        val path = exchange.requestURI.path
        return when {
            path == "/index/" -> 200 to """<script src="./script/core/common/station_name_v10149.js"></script>"""
            path == "/index/script/core/common/station_name_v10149.js" -> 200 to STATION_NAMES
            mode == "blocked" -> 403 to "Forbidden"
            mode == "down" -> 502 to "Bad Gateway"
            mode == "busy" -> 200 to "<html>网络可能存在问题，请您重试一下！</html>"
            mode == "message" -> 200 to """{"data":{},"messages":["选择的查询日期不在预售日期范围内"],"status":false}"""
                .takeIf { "/query" in path }.orEmpty().ifEmpty { page(exchange) }
            path == "/otn/leftTicket/init" -> 200 to page(exchange)
            "JSESSIONID=$session" !in exchange.requestHeaders["Cookie"].orEmpty().joinToString() -> 200 to "<html>会话无效</html>"
            path != "/otn/$queryPath" -> 200 to """{"c_url":"$queryPath","c_name":"CLeftTicketUrl","status":false}"""
            else -> 200 to """{"httpstatus":200,"data":{"result":[${lines.joinToString { "\"$it\"" }}],""" +
                """"flag":"1","map":{"VNP":"北京南","AOH":"上海虹桥"}},"messages":"","status":true}"""
        }
    }

    private fun page(exchange: HttpExchange): String {
        exchange.responseHeaders.add("Set-Cookie", "JSESSIONID=$session; Path=/otn")
        return "<script> var CLeftTicketUrl = '$queryPath';</script>"
    }
}

@RunWith(RobolectricTestRunner::class)
class RailwayTest {
    private val fake = Fake12306()
    private val railway = Railway(fake.url, fake.url, minGap = 0)

    @After fun close() = fake.close()

    private fun query() = railway.trains(BEIJING_STATION, SHANGHAI, day("2026-12-30"))

    @Test fun 读车站表() {
        val stations = railway.stations()
        assertEquals(STATIONS, stations)
        assertEquals("成都东", stations.last().name)
    }

    @Test fun 找车站() {
        fun find(text: String) = searchStations(STATIONS, text).map { it.name }
        assertEquals(listOf("北京", "北京北", "北京南"), find("北京"))
        assertEquals("北京", find("bj").first())
        assertEquals("上海虹桥", find("shhq").single())
        assertEquals("上海虹桥", find("虹桥站").single())
        assertEquals(emptyList<String>(), find(" "))
        assertEquals(emptyList<String>(), find("不存在"))
    }

    @Test fun 查余票() {
        val train = query().single()
        assertEquals("G101 北京南 06:20 上海虹桥 11:58 05:38", train.run { "$code $fromName $depart $toName $arrive $duration" })
        assertEquals(mapOf("商务座/特等座" to "3", "二等座" to "有"), train.seats)
        assertTrue(train.bookable && train.waitlist)
        query()
        assertEquals("会话有效时不重复打开查询页", 1, fake.paths.count { it == "/otn/leftTicket/init" })
    }

    @Test fun 不伪装成浏览器() {
        query()
        for ((_, headers) in fake.requests) assertTrue(headers["User-agent"].toString().startsWith("[ticket-helper/"))
    }

    @Test fun 会话过期和地址更换都能恢复() {
        query()
        fake.session = "session-2"
        assertEquals(1, query().size)
        fake.queryPath = "leftTicket/queryZ"
        assertEquals(1, query().size)
        assertEquals("/otn/leftTicket/queryZ", fake.paths.last())
    }

    @Test fun 被拒绝时明确报告_不重试() {
        fake.mode = "blocked"
        assertThrows(Refused::class.java) { query() }
        assertEquals(1, fake.requests.size)
    }

    @Test fun 暂时查不了的几种情况() {
        for (mode in listOf("down", "busy")) {
            fake.mode = mode
            assertThrows(mode, Unavailable::class.java) { query() }
        }
        fake.mode = "message"
        assertEquals("选择的查询日期不在预售日期范围内", assertThrows(Unavailable::class.java) { query() }.message)
        fake.mode = "ok"
        fake.lines = listOf("少|了|字|段")
        assertTrue("格式变了" in assertThrows(Unavailable::class.java) { query() }.message!!)
        fake.close()
        assertTrue("检查网络" in assertThrows(Unavailable::class.java) { query() }.message!!)
    }

    @Test fun 手机没网时单独说明() {
        val nowhere = Railway("http://no-such-host.invalid", minGap = 0)
        assertThrows(Offline::class.java) { nowhere.trains(BEIJING_STATION, SHANGHAI, day("2026-12-30")) }
    }

    @Test fun 任意两次请求至少隔开() {
        val slow = Railway(fake.url, fake.url, minGap = 200)
        val start = System.nanoTime()
        slow.trains(BEIJING_STATION, SHANGHAI, day("2026-12-30")) // 打开查询页 + 查询
        assertTrue((System.nanoTime() - start) / 1_000_000 >= 200)
    }

    @Test fun 够不够和车型() {
        assertTrue(enough("有", 5) && enough("5", 5))
        assertFalse(enough("4", 5) || enough("无", 1) || enough("候补", 1) || enough(null, 1))
        assertEquals(listOf("G", "G", "D", "K", "O", "O"), listOf("G1", "C2001", "D701", "K5", "1461", "Y1").map(::kindOf))
    }
}
