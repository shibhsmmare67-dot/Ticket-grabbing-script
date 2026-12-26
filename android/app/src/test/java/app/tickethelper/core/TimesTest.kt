package app.tickethelper.core

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.time.LocalTime
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TimesTest {
    @Test fun 预售期含当天共15天() {
        // 官网 2026-12-24 显示售至 2027-01-07；2027 年除夕是 2 月 5 日。
        assertEquals(day("2026-12-24"), saleDay(day("2027-01-07")))
        assertEquals(day("2027-01-22"), saleDay(day("2027-02-05")))
        assertEquals(at("2027-01-22 14:30"), momentOf(saleDay(day("2027-02-05")), LocalTime.of(14, 30)))
    }

    @Test fun 时间显示() {
        assertEquals("2月5日 周五", day("2027-02-05").label())
        assertEquals("1月10日 周日 09:05", momentLabel(at("2027-01-10 09:05")))
        assertEquals("1月10日 周日 09:05", momentLabel(at("2027-01-10 09:05"), now = at("2027-01-09 23:59")))
        assertEquals("09:05", momentLabel(at("2027-01-10 09:05"), now = at("2027-01-10 23:59")))
        assertEquals("09:05:00", clock(at("2027-01-10 09:05")))
    }

    @Test fun 倒计时() {
        assertEquals("2 天 03:12:45", countdown(2 * DAY + 3 * HOUR + 12 * MINUTE + 45 * SECOND))
        assertEquals("1 天 00:00:00", countdown(DAY))
        assertEquals("23:59:59", countdown(DAY - SECOND))
        assertEquals("没到点不会显示 0", "00:00:01", countdown(1))
    }

    @Test fun 节日() {
        for ((date, name) in listOf("2027-02-05" to "除夕", "2027-02-06" to "春节", "2028-01-25" to "除夕", "2027-10-01" to "国庆", "2027-02-07" to null)) {
            assertEquals(date, name, festival(day(date)))
        }
    }

    @Test fun 夜间维护() {
        assertNull(maintenanceEnds(at("2027-01-22 00:59:59")))
        assertNull(maintenanceEnds(at("2027-01-22 05:00:00")))
        assertEquals(at("2027-01-22 05:00"), maintenanceEnds(at("2027-01-22 01:00:00")))
        assertEquals(at("2027-01-22 05:00"), maintenanceEnds(at("2027-01-22 04:59:59")))
    }

    /** 启动一个只回一次的时间服务器，返回端口。 */
    private fun server(reply: ByteArray): Int {
        val socket = DatagramSocket(0, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            val request = DatagramPacket(ByteArray(256), 256)
            socket.receive(request)
            socket.send(DatagramPacket(reply, reply.size, request.socketAddress))
            socket.close()
        }
        return socket.localPort
    }

    private fun reply(ahead: Long, first: Int = 0x24, stratum: Int = 2): ByteArray {
        val now = System.currentTimeMillis() + ahead
        val buffer = ByteBuffer.allocate(48).put(0, first.toByte()).put(1, stratum.toByte())
        for (start in listOf(32, 40)) {
            buffer.putInt(start, (now / 1000 + 2208988800L).toInt())
            buffer.putInt(start + 4, ((now % 1000 shl 32) / 1000).toInt())
        }
        return buffer.array()
    }

    private fun ask(reply: ByteArray) = ntpOffset("127.0.0.1", server(reply)) { System.currentTimeMillis() }

    @Test fun 算出手机慢了多少() {
        assertEquals(5000.0, ask(reply(5000)).toDouble(), 50.0)
        assertEquals(-800.0, ask(reply(-800)).toDouble(), 50.0)
    }

    @Test fun 不信无效的时间回复() {
        for (bad in listOf("short".toByteArray(), reply(5000, first = 0x23), reply(5000, stratum = 0))) {
            assertThrows(IOException::class.java) { ask(bad) }
        }
    }
}
