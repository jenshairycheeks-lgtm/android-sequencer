package dev.midiseq

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tanh

/**
 * A built-in 808-style drum kit. The sounds are generated in code when the app starts
 * (no sample files), mapped to the General MIDI drum notes, and mixed on an audio thread.
 * Plays through Android's normal audio output (speaker, headphones, or a USB sound card
 * such as the FM-1).
 */
class DrumSynth {
    private val rate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC).let { if (it in 8000..192000) it else 48000 }
    private val sounds = HashMap<Int, FloatArray>()

    private class Hit(val pitch: Int, val gain: Float)
    private val hits = ConcurrentLinkedQueue<Hit>()

    private class Voice(val pitch: Int, val data: FloatArray, val gain: Float) { var pos = 0 }
    private val voices = ArrayList<Voice>()

    @Volatile private var running = false
    private var thread: Thread? = null

    init {
        build()
    }

    /** Play a drum. Velocity 1-127, volume 0-127 (the track's volume). Safe from any thread. */
    fun trigger(pitch: Int, velocity: Int, volume: Int) {
        val v = (velocity / 127f) * (volume / 127f)
        hits.add(Hit(pitch, v * v * 0.9f + v * 0.1f))   // a little curve so soft hits are softer
    }

    fun start() {
        if (running) return
        running = true
        thread = Thread({ audioLoop() }, "drums").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    // ---------------------------------------------------------------- audio

    private fun audioLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, 256 * 4 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        val block = FloatArray(128)
        try {
            track.play()
            while (running) {
                while (true) {
                    val h = hits.poll() ?: break
                    val data = sounds[h.pitch] ?: sounds[FALLBACK] ?: continue
                    if (h.pitch in CLOSED_HATS) voices.removeAll { it.pitch == OPEN_HAT }   // closed hat chokes the open one
                    voices.removeAll { it.pitch == h.pitch }                                // same drum: restart it
                    voices.add(Voice(h.pitch, data, h.gain))
                }
                block.fill(0f)
                val it = voices.iterator()
                while (it.hasNext()) {
                    val v = it.next()
                    val n = minOf(block.size, v.data.size - v.pos)
                    for (i in 0 until n) block[i] += v.data[v.pos + i] * v.gain
                    v.pos += n
                    if (v.pos >= v.data.size) it.remove()
                }
                for (i in block.indices) block[i] = tanh(block[i] * 0.8f)             // soft limit, never clips
                track.write(block, 0, block.size, AudioTrack.WRITE_BLOCKING)
            }
        } finally {
            track.stop()
            track.release()
        }
    }

    // ---------------------------------------------------------------- sounds

    private var noiseSeed = 22222
    private fun noise(): Float {
        noiseSeed = noiseSeed * 1103515245 + 12345
        return ((noiseSeed ushr 16) and 0x7FFF) / 16384f - 1f
    }

    private fun len(seconds: Double) = (seconds * rate).toInt()
    private fun env(i: Int, decaySeconds: Double) = exp(-i / (decaySeconds * rate)).toFloat()

    private fun normalise(a: FloatArray, peak: Float = 0.9f): FloatArray {
        val m = a.maxOf { abs(it) }
        if (m > 0f) for (i in a.indices) a[i] = a[i] / m * peak
        // short fade-out so nothing ends with a click
        val fade = minOf(a.size, len(0.005))
        for (i in 0 until fade) a[a.size - 1 - i] *= i / fade.toFloat()
        return a
    }

    /** Simple one-pole high-pass (for hats and cymbals). */
    private fun highPass(a: FloatArray, cutoff: Double): FloatArray {
        val rc = 1.0 / (2 * PI * cutoff)
        val alpha = (rc / (rc + 1.0 / rate)).toFloat()
        var prevIn = 0f
        var prevOut = 0f
        for (i in a.indices) {
            val x = a[i]
            prevOut = alpha * (prevOut + x - prevIn)
            prevIn = x
            a[i] = prevOut
        }
        return a
    }

    private fun kick(startHz: Double, endHz: Double, decay: Double): FloatArray {
        val a = FloatArray(len(decay * 5))
        var phase = 0.0
        for (i in a.indices) {
            val t = i.toDouble() / rate
            val f = endHz + (startHz - endHz) * exp(-t / 0.035)
            phase += 2 * PI * f / rate
            a[i] = (sin(phase) * env(i, decay)).toFloat()
            if (i < len(0.003)) a[i] += noise() * 0.3f * (1 - i / len(0.003).toFloat())   // click
        }
        return normalise(a)
    }

    private fun snare(): FloatArray {
        val a = FloatArray(len(0.35))
        val n = highPass(FloatArray(a.size) { noise() }, 1500.0)
        for (i in a.indices) {
            val t = i.toDouble() / rate
            val tone = (sin(2 * PI * 185 * t) * 0.6 + sin(2 * PI * 330 * t) * 0.4) * env(i, 0.05)
            a[i] = (tone * 0.7 + n[i] * env(i, 0.09) * 0.9).toFloat()
        }
        return normalise(a)
    }

    private fun clap(): FloatArray {
        val a = FloatArray(len(0.4))
        val n = highPass(FloatArray(a.size) { noise() }, 900.0)
        val gap = len(0.011)
        for (i in a.indices) {
            val e = when {
                i < gap -> env(i, 0.003)
                i < 2 * gap -> env(i - gap, 0.003)
                i < 3 * gap -> env(i - 2 * gap, 0.003)
                else -> env(i - 3 * gap, 0.08)
            }
            a[i] = n[i] * e
        }
        return normalise(a)
    }

    // The 808's six square-wave oscillators, the source of its hats and cymbals
    private fun metal(seconds: Double, decay: Double, cutoff: Double): FloatArray {
        val freqs = doubleArrayOf(205.3, 304.4, 369.6, 522.7, 540.0, 800.0)
        val a = FloatArray(len(seconds))
        for (i in a.indices) {
            val t = i.toDouble() / rate
            var s = 0.0
            for (f in freqs) s += if (sin(2 * PI * f * 1.7 * t) >= 0) 1.0 else -1.0
            a[i] = (s / 6 * 0.7 + noise() * 0.3).toFloat()
        }
        highPass(a, cutoff)
        highPass(a, cutoff)
        for (i in a.indices) a[i] *= env(i, decay)
        return normalise(a, 0.7f)
    }

    private fun tom(hz: Double): FloatArray {
        val a = FloatArray(len(0.6))
        var phase = 0.0
        for (i in a.indices) {
            val t = i.toDouble() / rate
            val f = hz * (1 + 0.3 * exp(-t / 0.04))
            phase += 2 * PI * f / rate
            a[i] = (sin(phase) * env(i, 0.16)).toFloat()
        }
        return normalise(a)
    }

    private fun cowbell(): FloatArray {
        val a = FloatArray(len(0.4))
        for (i in a.indices) {
            val t = i.toDouble() / rate
            val s = (if (sin(2 * PI * 540 * t) >= 0) 1.0 else -1.0) + (if (sin(2 * PI * 800 * t) >= 0) 1.0 else -1.0)
            a[i] = (s * 0.5 * env(i, 0.09)).toFloat()
        }
        highPass(a, 400.0)
        return normalise(a, 0.7f)
    }

    private fun ping(hz: Double, decay: Double): FloatArray {
        val a = FloatArray(len(decay * 5))
        for (i in a.indices) a[i] = (sin(2 * PI * hz * i / rate) * env(i, decay)).toFloat()
        return normalise(a)
    }

    private fun shaker(decay: Double): FloatArray {
        val a = highPass(FloatArray(len(decay * 5)) { noise() }, 5000.0)
        for (i in a.indices) a[i] *= env(i, decay)
        return normalise(a, 0.6f)
    }

    private fun build() {
        sounds[35] = kick(120.0, 45.0, 0.28)          // kick 2
        sounds[36] = kick(150.0, 50.0, 0.22)          // kick
        sounds[37] = ping(1700.0, 0.012)              // side stick / rim
        sounds[38] = snare()
        sounds[40] = snare()
        sounds[39] = clap()
        sounds[41] = tom(80.0)
        sounds[43] = tom(95.0)
        sounds[45] = tom(120.0)
        sounds[47] = tom(140.0)
        sounds[48] = tom(170.0)
        sounds[50] = tom(200.0)
        sounds[42] = metal(0.25, 0.035, 6000.0)       // closed hat
        sounds[44] = metal(0.25, 0.025, 6000.0)       // pedal hat
        sounds[46] = metal(1.2, 0.25, 6000.0)         // open hat
        sounds[49] = metal(2.5, 0.7, 3500.0)          // crash
        sounds[57] = metal(2.5, 0.6, 3800.0)
        sounds[51] = metal(2.0, 0.45, 5000.0)         // ride
        sounds[59] = metal(2.0, 0.4, 5200.0)
        sounds[52] = metal(2.0, 0.5, 2500.0)          // china
        sounds[55] = metal(1.2, 0.25, 4500.0)         // splash
        sounds[53] = ping(2200.0, 0.15)               // ride bell
        sounds[54] = shaker(0.06)                     // tambourine
        sounds[56] = cowbell()
        sounds[60] = tom(380.0)                       // bongos / congas: high toms
        sounds[61] = tom(300.0)
        sounds[62] = tom(260.0)
        sounds[63] = tom(240.0)
        sounds[64] = tom(190.0)
        sounds[69] = shaker(0.04)                     // cabasa
        sounds[70] = shaker(0.03)                     // maracas
        sounds[75] = ping(2500.0, 0.03)               // claves
        sounds[76] = ping(1200.0, 0.02)               // wood blocks
        sounds[77] = ping(900.0, 0.02)
    }

    private companion object {
        const val FALLBACK = 37
        const val OPEN_HAT = 46
        val CLOSED_HATS = setOf(42, 44)
    }
}
