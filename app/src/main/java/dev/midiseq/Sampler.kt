package dev.midiseq

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.pow
import kotlin.math.tanh

/**
 * Plays the Drum app's kits (assets/kits/<kit>/NN_name.wav, NN = MIDI note), ported from
 * drum.py's Sounds and AudioOut: General MIDI aliases, hats choke the open hat, and a
 * remembered sound output (speaker, headphones, or a USB sound card such as the FM-1).
 */
class Sampler(private val ctx: Context) {
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val prefs = ctx.getSharedPreferences("audio", Context.MODE_PRIVATE)
    private val rate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC).let { if (it in 8000..192000) it else 48000 }

    @Volatile private var sounds: Map<Int, FloatArray> = emptyMap()
    @Volatile var kitName = ""
        private set

    /** Saved output choice: "" = Android's default, otherwise "type:product name". */
    @Volatile var wantedOutput: String = prefs.getString("output", "") ?: ""
        private set

    private class Hit(val note: Int, val gain: Float)
    private val hits = ConcurrentLinkedQueue<Hit>()
    private class Voice(val note: Int, val data: FloatArray, val gain: Float) { var pos = 0 }
    private val voices = ArrayList<Voice>()

    @Volatile private var track: AudioTrack? = null
    @Volatile private var running = false
    private var thread: Thread? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = applyOutput()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = applyOutput()
    }

    // ---------------------------------------------------------------- kits

    fun kits(): List<String> = (ctx.assets.list("kits") ?: emptyArray()).sorted()

    fun loadKit(name: String) {
        val files = ctx.assets.list("kits/$name") ?: return
        val map = HashMap<Int, FloatArray>()
        for (f in files) {
            if (!f.lowercase().endsWith(".wav")) continue
            val note = f.substringBefore('_').toIntOrNull() ?: continue
            val data = try {
                ctx.assets.open("kits/$name/$f").use { readWav(it.readBytes()) }
            } catch (e: Exception) {
                null
            } ?: continue
            map[note] = data
        }
        for ((src, dst) in ALIASES) if (src !in map) map[dst]?.let { map[src] = it }
        if (map.isEmpty()) return
        sounds = map
        kitName = name
    }

    /** 16-bit PCM WAV (mono or stereo) to mono floats at the output's sample rate. */
    private fun readWav(bytes: ByteArray): FloatArray? {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bytes.size < 44 || String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WAVE") return null
        var off = 12
        var channels = 1
        var srcRate = 44100
        var bits = 16
        var format = 1
        var dataOff = -1
        var dataLen = 0
        while (off + 8 <= bytes.size) {
            val id = String(bytes, off, 4)
            val size = b.getInt(off + 4)
            if (id == "fmt ") {
                format = b.getShort(off + 8).toInt()
                channels = b.getShort(off + 10).toInt()
                srcRate = b.getInt(off + 12)
                bits = b.getShort(off + 22).toInt()
            } else if (id == "data") {
                dataOff = off + 8
                dataLen = minOf(size, bytes.size - dataOff)
                break
            }
            off += 8 + size + (size and 1)
        }
        if (dataOff < 0 || format != 1 || bits != 16 || channels < 1) return null
        val frames = dataLen / (2 * channels)
        val mono = FloatArray(frames)
        for (i in 0 until frames) {
            var s = 0f
            for (ch in 0 until channels) s += b.getShort(dataOff + (i * channels + ch) * 2) / 32768f
            mono[i] = s / channels
        }
        if (srcRate == rate) return mono
        val outLen = (frames.toLong() * rate / srcRate).toInt()
        val step = srcRate.toDouble() / rate
        return FloatArray(outLen) { i ->
            val pos = i * step
            val j = pos.toInt()
            val frac = (pos - j).toFloat()
            val a = mono[minOf(j, frames - 1)]
            val c = mono[minOf(j + 1, frames - 1)]
            a + (c - a) * frac
        }
    }

    /** True if the kit has a sound for this note. */
    fun has(note: Int) = sounds.containsKey(note)

    /** Play a drum. [factor] is the mixer / volume level (1 = normal). Safe from any thread. */
    fun trigger(note: Int, velocity: Int, factor: Float) {
        if (factor <= 0f || !sounds.containsKey(note)) return
        val gain = (velocity / 127f).pow(1.3f) * factor
        hits.add(Hit(note, gain.coerceAtMost(2f)))
    }

    // ---------------------------------------------------------------- outputs

    private val usefulTypes = setOf(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    )

    private fun outputs(): List<AudioDeviceInfo> =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in usefulTypes }
            .distinctBy { keyOf(it) }

    private fun keyOf(d: AudioDeviceInfo) = "${d.type}:${d.productName}"

    private fun labelOf(d: AudioDeviceInfo): String = when (d.type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Speaker"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headphones"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB: ${d.productName}"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth: ${d.productName}"
        else -> d.productName.toString()
    }

    /** (key, label) pairs: Default first, then what's plugged in (plus the saved one if it isn't). */
    fun outputChoices(): List<Pair<String, String>> {
        val list = mutableListOf("" to "Default")
        outputs().forEach { list.add(keyOf(it) to labelOf(it)) }
        if (wantedOutput.isNotEmpty() && list.none { it.first == wantedOutput }) {
            list.add(wantedOutput to wantedOutput.substringAfter(':') + " (not plugged in)")
        }
        return list
    }

    fun outputLabel(): String = outputChoices().firstOrNull { it.first == wantedOutput }?.second ?: "Default"

    fun chooseOutput(key: String) {
        wantedOutput = key
        prefs.edit().putString("output", key).apply()
        applyOutput()
    }

    /** Use the saved output when it's plugged in, Android's default when it isn't. */
    private fun applyOutput() {
        val t = track ?: return
        t.setPreferredDevice(outputs().firstOrNull { keyOf(it) == wantedOutput })
    }

    // ---------------------------------------------------------------- audio thread

    fun start() {
        if (running) return
        running = true
        am.registerAudioDeviceCallback(deviceCallback, null)
        thread = Thread({ audioLoop() }, "drums").also { it.start() }
    }

    fun stop() {
        running = false
        am.unregisterAudioDeviceCallback(deviceCallback)
        thread?.join(500)
        thread = null
    }

    private fun audioLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = AudioTrack.Builder()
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
        track = t
        applyOutput()
        val block = FloatArray(128)
        try {
            t.play()
            while (running) {
                while (true) {
                    val h = hits.poll() ?: break
                    val data = sounds[h.note] ?: continue
                    if (h.note == 42 || h.note == 44) voices.removeAll { it.note == 46 }   // hats choke the open hat
                    voices.removeAll { it.note == h.note && it.pos < 400 }                // ignore flams under ~8 ms
                    if (voices.size >= 32) voices.removeAt(0)
                    voices.add(Voice(h.note, data, h.gain))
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
                for (i in block.indices) block[i] = tanh(block[i])                      // soft limit, never clips
                t.write(block, 0, block.size, AudioTrack.WRITE_BLOCKING)
            }
        } finally {
            track = null
            t.stop()
            t.release()
        }
    }

    companion object {
        /** Notes without their own sample borrow one (drum.py ALIASES). */
        val ALIASES = mapOf(
            35 to 36, 40 to 38, 43 to 41, 47 to 45, 50 to 48, 51 to 49, 52 to 49, 53 to 49,
            55 to 49, 57 to 49, 59 to 49, 54 to 70, 69 to 70, 76 to 75, 77 to 75, 44 to 42,
        )
    }
}
