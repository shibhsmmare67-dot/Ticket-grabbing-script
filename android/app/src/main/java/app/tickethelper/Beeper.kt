package app.tickethelper

import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import app.tickethelper.core.SECOND
import app.tickethelper.core.countdownBeeps
import app.tickethelper.core.render
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

private const val RATE = 48_000

/** 量不出延迟时的估计值，毫秒。 */
private const val USUAL_DELAY = 100

/** 等到某个时刻；已经过去就马上返回。中途重新校时也会跟着变。 */
suspend fun waitUntil(moment: Long) {
    while (true) {
        val left = moment - TrueClock.now()
        if (left <= 0) return
        delay(left)
    }
}

/**
 * 最后 5 秒的倒数提示音，放到 [at] 的长音结束才返回。会阻塞，要在后台线程调用。
 *
 * 声音从写入到真正响起有几十到几百毫秒的延迟，每部手机不一样。所以先放 1 秒静音，
 * 量出延迟，再把提示音排到准确的位置，听到长音就是开售那一刻。
 */
suspend fun beepUntil(at: Long) {
    waitUntil(at - 8 * SECOND)
    val format = AudioFormat.Builder().setSampleRate(RATE)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
    val smallest = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val track = AudioTrack.Builder().setAudioAttributes(Notices.ALARM_SOUND).setAudioFormat(format)
        .setBufferSizeInBytes(maxOf(smallest, RATE / 5 * 2)).build()
    try {
        track.play()
        track.writeAll(ShortArray(RATE))
        val beeps = countdownBeeps((at - startedAt(track)) * RATE / SECOND, RATE)
        val size = beeps.last().run { start + length } - RATE
        if (size > 0) track.writeAll(render(beeps, from = RATE.toLong(), size = size.toInt(), rate = RATE))
        track.stop() // 把已经写进去的放完
        waitUntil(at + SECOND)
    } finally {
        track.release()
    }
}

/** 一小段一小段地写，取消时能马上停下。 */
private suspend fun AudioTrack.writeAll(wave: ShortArray) {
    for (start in wave.indices step RATE / 10) {
        currentCoroutineContext().ensureActive()
        write(wave, start, minOf(RATE / 10, wave.size - start))
    }
}

/** 第 0 个采样点真正响起的时刻。 */
private fun startedAt(track: AudioTrack): Long {
    val stamp = AudioTimestamp()
    val played = if (track.getTimestamp(stamp) && stamp.framePosition > 0) {
        stamp.framePosition * SECOND / RATE + (System.nanoTime() - stamp.nanoTime) / 1_000_000
    } else {
        track.playbackHeadPosition * SECOND / RATE - USUAL_DELAY
    }
    return TrueClock.now() - played
}
