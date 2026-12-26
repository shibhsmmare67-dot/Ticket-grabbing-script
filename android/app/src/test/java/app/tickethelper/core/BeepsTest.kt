package app.tickethelper.core

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val RATE = 8000

class BeepsTest {
    private fun loudness(wave: List<Short>) = wave.maxOf { abs(it.toInt()) }

    @Test fun 五短一长_长音正好从开售那一刻开始() {
        val beeps = countdownBeeps(opening = 80_000, RATE)
        assertEquals(listOf(-5L, -4L, -3L, -2L, -1L, 0L), beeps.map { (it.start - 80_000) / RATE })
        assertTrue(beeps.last().length > 5 * beeps.first().length)
    }

    @Test fun 只在该响的地方有声音() {
        val wave = render(listOf(Beep(1000, 800, 880.0)), from = 500, size = 2000, RATE).toList()
        assertEquals(0, loudness(wave.take(500)))
        assertTrue(loudness(wave.subList(500, 1300)) in 25_000..26_300)
        assertEquals(0, loudness(wave.drop(1300)))
        assertTrue("开头要渐变，不然有爆音", loudness(wave.subList(500, 505)) < 5000)
    }

    @Test fun 来不及放的部分直接跳过() {
        val wave = render(listOf(Beep(-400, 800, 880.0), Beep(90, 800, 880.0)), from = 0, size = 100, RATE)
        assertEquals(100, wave.size)
        assertTrue(loudness(wave.toList()) > 0)
    }
}
