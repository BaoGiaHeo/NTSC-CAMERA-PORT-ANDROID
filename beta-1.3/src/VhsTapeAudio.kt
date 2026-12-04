package com.ntscandroid.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/** Endless live tape hiss and motor noise. No short clip is replayed. */
class VhsTapeAudio {
    private val running = AtomicBoolean(false)
    @Volatile private var audioTrack: AudioTrack? = null
    private var worker: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        worker = thread(name = "vhs-tape-ambience", isDaemon = true) {
            val rate = 22050
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val size = maxOf(min * 2, 8192)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(size)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            audioTrack = track
            val random = Random(System.nanoTime())
            val samples = ShortArray(2048)
            var pink = 0.0
            var sampleIndex = 0L
            try {
                track.setVolume(0.20f)
                track.play()
                while (running.get()) {
                    for (i in samples.indices) {
                        val white = random.nextDouble() * 2.0 - 1.0
                        pink = pink * 0.972 + white * 0.028
                        val phase = 2.0 * PI * 58.0 * sampleIndex.toDouble() / rate.toDouble()
                        val motor = sin(phase) * 0.018 + sin(phase * 2.01) * 0.007
                        val hiss = white * 0.075 + pink * 0.19 + motor
                        val crackle = if (random.nextDouble() < 0.000018) (random.nextDouble() * 2.0 - 1.0) * 0.12 else 0.0
                        val v = ((hiss + crackle) * 0.20).coerceIn(-0.95, 0.95)
                        samples[i] = (v * Short.MAX_VALUE).toInt().toShort()
                        sampleIndex++
                    }
                    if (!running.get()) break
                    track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
                }
            } catch (_: Exception) {
            } finally {
                try { track.pause(); track.flush(); track.stop() } catch (_: Exception) { }
                track.release()
                audioTrack = null
            }
        }
    }

    fun stop() {
        running.set(false)
        try { worker?.join(1200L) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        worker = null
    }
}
