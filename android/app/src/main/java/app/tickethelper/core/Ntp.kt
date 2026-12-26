package app.tickethelper.core

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.nio.ByteBuffer

val NTP_SERVERS = listOf("ntp.aliyun.com", "ntp.tencent.com", "ntp.ntsc.ac.cn")

private const val EPOCH = 2208988800L // 1900-01-01 到 1970-01-01 的秒数

/** 向网络时间服务器问一次时间，返回真实时间比 [local] 这个钟快多少毫秒。 */
fun ntpOffset(host: String, port: Int = 123, timeout: Int = 2000, local: () -> Long): Long {
    val reply = ByteArray(256)
    val (sent, received, size) = DatagramSocket().use { socket ->
        socket.soTimeout = timeout
        socket.connect(InetSocketAddress(host, port))
        val request = ByteArray(48).also { it[0] = 0x23 } // NTPv4，客户端模式
        val packet = DatagramPacket(reply, reply.size)
        val sent = local()
        socket.send(DatagramPacket(request, request.size))
        socket.receive(packet)
        Triple(sent, local(), packet.length)
    }
    if (size < 48 || reply[0].toInt() and 7 != 4 || reply[1] !in 1..15) throw IOException("时间服务器的回复无效")
    fun moment(start: Int): Long {
        val (seconds, fraction) = ByteBuffer.wrap(reply, start, 8).run { int.toUInt().toLong() to int.toUInt().toLong() }
        return (seconds - EPOCH) * 1000 + (fraction * 1000 shr 32)
    }
    return ((moment(32) - sent) + (moment(40) - received)) / 2
}
