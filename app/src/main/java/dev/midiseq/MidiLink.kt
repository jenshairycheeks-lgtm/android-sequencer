package dev.midiseq

import android.content.Context
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * The connection to one MIDI device (the FM-1). Connects by itself when a USB MIDI device
 * is plugged in, preferring the last one used, and reconnects if it is unplugged and back.
 */
class MidiLink(
    context: Context,
    private val onStatus: () -> Unit,
    private val onIn: (ByteArray, Int, Int) -> Unit,
) {
    private val midi = context.getSystemService(Context.MIDI_SERVICE) as MidiManager
    private val prefs = context.getSharedPreferences("midi", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val sendLock = Any()

    private var device: MidiDevice? = null
    @Volatile private var sendPort: MidiInputPort? = null      // the device's input: we send to it
    private var listenPort: MidiOutputPort? = null             // the device's output: we hear from it
    private var opening = false

    val connectedName: String? get() = device?.info?.let { nameOf(it) }

    private val receiver = object : MidiReceiver() {
        override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) = onIn(msg, offset, count)
    }

    private val callback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(info: MidiDeviceInfo) {
            autoConnect()
            onStatus()
        }

        override fun onDeviceRemoved(info: MidiDeviceInfo) {
            if (device?.info?.id == info.id) close()
            onStatus()
            autoConnect()
        }
    }

    init {
        @Suppress("DEPRECATION")
        midi.registerDeviceCallback(callback, handler)
    }

    fun devices(): List<MidiDeviceInfo> =
        if (Build.VERSION.SDK_INT >= 33) {
            midi.getDevicesForTransport(MidiManager.TRANSPORT_MIDI_BYTE_STREAM).toList()
        } else {
            @Suppress("DEPRECATION")
            midi.devices.toList()
        }

    /** Connect to the last device used if it is there, otherwise the first USB MIDI device. */
    fun autoConnect() {
        if (device != null || opening) return
        val candidates = devices().filter { it.inputPortCount > 0 && it.type != MidiDeviceInfo.TYPE_VIRTUAL }
        val saved = prefs.getString("last", null)
        val pick = candidates.firstOrNull { nameOf(it) == saved }
            ?: candidates.firstOrNull { it.type == MidiDeviceInfo.TYPE_USB }
            ?: return
        connect(pick)
    }

    fun connect(info: MidiDeviceInfo) {
        close()
        opening = true
        midi.openDevice(info, { dev ->
            opening = false
            if (dev == null) {
                onStatus()
                return@openDevice
            }
            device = dev
            if (info.inputPortCount > 0) sendPort = dev.openInputPort(0)
            if (info.outputPortCount > 0) {
                listenPort = dev.openOutputPort(0)
                listenPort?.connect(receiver)
            }
            prefs.edit().putString("last", nameOf(info)).apply()
            onStatus()
        }, handler)
    }

    /** Sends one MIDI message. False if nothing is connected. Safe from any thread. */
    fun send(data: ByteArray): Boolean {
        val port = sendPort ?: return false
        return try {
            synchronized(sendLock) { port.send(data, 0, data.size) }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun close() {
        try {
            listenPort?.disconnect(receiver)
            listenPort?.close()
            sendPort?.close()
            device?.close()
        } catch (e: Exception) {
            // closing anyway
        }
        listenPort = null
        sendPort = null
        device = null
    }

    fun release() {
        midi.unregisterDeviceCallback(callback)
        close()
    }

    companion object {
        fun nameOf(info: MidiDeviceInfo): String {
            val p = info.properties
            return p.getString(MidiDeviceInfo.PROPERTY_NAME)
                ?: p.getString(MidiDeviceInfo.PROPERTY_PRODUCT)
                ?: "Unknown device"
        }
    }
}
