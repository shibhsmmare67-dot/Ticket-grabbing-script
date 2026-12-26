package app.tickethelper.core

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** 一声提示音，单位都是采样点。 */
data class Beep(val start: Long, val length: Int, val pitch: Double)

/** 倒数提示音：开售前 5 秒每秒一短声，开售那一刻一长声。[opening] 是开售那一刻的采样点。 */
fun countdownBeeps(opening: Long, rate: Int): List<Beep> =
    (5 downTo 1).map { Beep(opening - it * rate, rate / 10, 880.0) } + Beep(opening, rate * 6 / 10, 1760.0)

/** 合成从 [from] 开始的 [size] 个采样点。 */
fun render(beeps: List<Beep>, from: Long, size: Int, rate: Int): ShortArray {
    val wave = ShortArray(size)
    val fade = rate / 200 // 头尾各 5 毫秒渐变，免得有爆音
    for (beep in beeps) for (i in 0 until beep.length) {
        val at = beep.start + i - from
        if (at !in 0 until size) continue
        val volume = min(1.0, min(i, beep.length - i).toDouble() / fade) * 0.8
        wave[at.toInt()] = (sin(2 * PI * beep.pitch * i / rate) * volume * Short.MAX_VALUE).toInt().toShort()
    }
    return wave
}
