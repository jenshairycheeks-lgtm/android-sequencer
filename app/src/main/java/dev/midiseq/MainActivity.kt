package dev.midiseq

import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.IOException

/**
 * Step 1 of the Android port: prove MIDI works end to end.
 * - Lists MIDI devices (USB, Bluetooth, virtual) and updates when they are plugged in or out.
 * - Tap a device to connect: we send to its input port and listen on its output port.
 * - Test buttons send notes; incoming notes are shown in the log.
 * Plain black-on-white, no animations, so it behaves on e-ink.
 */
class MainActivity : Activity() {

    private lateinit var midi: MidiManager
    private val handler = Handler(Looper.getMainLooper())

    private var device: MidiDevice? = null
    private var sendPort: MidiInputPort? = null      // the device's input: we send to it
    private var listenPort: MidiOutputPort? = null   // the device's output: we hear from it
    private var channel = 1                          // 1-16, as shown to the user

    private lateinit var status: TextView
    private lateinit var deviceList: LinearLayout
    private lateinit var channelLabel: TextView
    private lateinit var logView: TextView
    private val logLines = ArrayDeque<String>()

    private val deviceCallback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(info: MidiDeviceInfo) = refreshDevices()
        override fun onDeviceRemoved(info: MidiDeviceInfo) {
            if (device?.info?.id == info.id) {
                closeDevice()
                log("Disconnected: ${nameOf(info)}")
            }
            refreshDevices()
        }
    }

    private val receiver = object : MidiReceiver() {
        override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
            val lines = MidiText.describe(msg, offset, count)
            if (lines.isNotEmpty()) handler.post { lines.forEach { log("IN  $it") } }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())

        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_MIDI)) {
            status.text = "This device has no MIDI support."
            return
        }
        midi = getSystemService(MIDI_SERVICE) as MidiManager
        @Suppress("DEPRECATION")
        midi.registerDeviceCallback(deviceCallback, handler)
        refreshDevices()
    }

    override fun onDestroy() {
        if (::midi.isInitialized) midi.unregisterDeviceCallback(deviceCallback)
        closeDevice()
        super.onDestroy()
    }

    // ---------- devices ----------

    private fun allDevices(): List<MidiDeviceInfo> =
        if (Build.VERSION.SDK_INT >= 33) {
            midi.getDevicesForTransport(MidiManager.TRANSPORT_MIDI_BYTE_STREAM).toList()
        } else {
            @Suppress("DEPRECATION")
            midi.devices.toList()
        }

    private fun nameOf(info: MidiDeviceInfo): String {
        val p = info.properties
        return p.getString(MidiDeviceInfo.PROPERTY_NAME)
            ?: p.getString(MidiDeviceInfo.PROPERTY_PRODUCT)
            ?: "Unknown device"
    }

    private fun typeOf(info: MidiDeviceInfo): String = when (info.type) {
        MidiDeviceInfo.TYPE_USB -> "USB"
        MidiDeviceInfo.TYPE_BLUETOOTH -> "Bluetooth"
        MidiDeviceInfo.TYPE_VIRTUAL -> "App"
        else -> "Other"
    }

    private fun refreshDevices() {
        deviceList.removeAllViews()
        val devices = allDevices()
        if (devices.isEmpty()) {
            deviceList.addView(text("No MIDI devices. Plug in the FM-1.", 18f))
        }
        for (info in devices) {
            val connected = device?.info?.id == info.id
            val label = (if (connected) "● " else "") +
                "${nameOf(info)}  [${typeOf(info)}]  in ${info.inputPortCount} / out ${info.outputPortCount}"
            deviceList.addView(button(label) { openDevice(info) })
        }
        updateStatus()
    }

    private fun openDevice(info: MidiDeviceInfo) {
        closeDevice()
        log("Opening ${nameOf(info)}…")
        midi.openDevice(info, { dev ->
            if (dev == null) {
                log("Could not open ${nameOf(info)}")
                return@openDevice
            }
            device = dev
            if (info.inputPortCount > 0) sendPort = dev.openInputPort(0)
            if (info.outputPortCount > 0) {
                listenPort = dev.openOutputPort(0)
                listenPort?.connect(receiver)
            }
            log("Connected: ${nameOf(info)}")
            refreshDevices()
        }, handler)
    }

    private fun closeDevice() {
        try {
            listenPort?.disconnect(receiver)
            listenPort?.close()
            sendPort?.close()
            device?.close()
        } catch (e: IOException) {
            // closing anyway
        }
        listenPort = null
        sendPort = null
        device = null
        if (::status.isInitialized) updateStatus()
    }

    private fun updateStatus() {
        val dev = device
        status.text = if (dev == null) "Not connected — tap a device" else "Connected: ${nameOf(dev.info)}"
    }

    // ---------- sending ----------

    private fun send(vararg bytes: Int) {
        val port = sendPort
        if (port == null) {
            log("Connect to a device first")
            return
        }
        val data = ByteArray(bytes.size) { bytes[it].toByte() }
        try {
            port.send(data, 0, data.size)
        } catch (e: IOException) {
            log("Send failed: ${e.message}")
        }
    }

    private fun playNotes(ch: Int, notes: IntArray, lengthMs: Long = 400) {
        val c = ch - 1
        notes.forEach { send(0x90 or c, it, 100) }
        log("OUT ch$ch note ${notes.joinToString(",") { MidiText.noteName(it) }}")
        handler.postDelayed({ notes.forEach { send(0x80 or c, it, 0) } }, lengthMs)
    }

    private fun allNotesOff() {
        for (c in 0 until 16) send(0xB0 or c, 123, 0)
        log("OUT all notes off")
    }

    // ---------- UI (built in code, e-ink friendly) ----------

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        root.addView(text("MidiSeq — MIDI test", 24f, bold = true))
        status = text("", 18f)
        root.addView(status)

        root.addView(text("Devices", 20f, bold = true, top = 16))
        deviceList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(deviceList)
        root.addView(button("Refresh list") { refreshDevices() })

        root.addView(text("Test", 20f, bold = true, top = 16))
        val chRow = row()
        chRow.addView(button("Ch −", weight = 1f) { setChannel(channel - 1) })
        channelLabel = text("", 20f).apply { gravity = Gravity.CENTER }
        chRow.addView(channelLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        chRow.addView(button("Ch +", weight = 1f) { setChannel(channel + 1) })
        root.addView(chRow)
        setChannel(1)

        val noteRow = row()
        noteRow.addView(button("Note C4", weight = 1f) { playNotes(channel, intArrayOf(60)) })
        noteRow.addView(button("Chord", weight = 1f) { playNotes(channel, intArrayOf(60, 64, 67), 800) })
        root.addView(noteRow)

        val drumRow = row()
        drumRow.addView(button("Kick ch10", weight = 1f) { playNotes(10, intArrayOf(36), 100) })
        drumRow.addView(button("Snare ch10", weight = 1f) { playNotes(10, intArrayOf(38), 100) })
        root.addView(drumRow)
        root.addView(button("All notes off") { allNotesOff() })

        root.addView(text("Log (play the FM-1 to see notes come in)", 20f, bold = true, top = 16))
        logView = text("", 16f).apply { typeface = Typeface.MONOSPACE }
        root.addView(logView)

        return ScrollView(this).apply {
            setBackgroundColor(Color.WHITE)
            addView(root)
        }
    }

    private fun setChannel(ch: Int) {
        channel = ch.coerceIn(1, 16)
        channelLabel.text = "Channel $channel"
    }

    private fun log(line: String) {
        logLines.addFirst(line)
        while (logLines.size > 40) logLines.removeAt(logLines.size - 1)
        logView.text = logLines.joinToString("\n")
    }

    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

    private fun text(s: String, sizeSp: Float, bold: Boolean = false, top: Int = 0) =
        TextView(this).apply {
            text = s
            textSize = sizeSp
            setTextColor(Color.BLACK)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(top), 0, dp(4))
        }

    private fun button(label: String, weight: Float = 0f, onClick: () -> Unit) =
        Button(this).apply {
            text = label
            textSize = 18f
            isAllCaps = false
            setOnClickListener { onClick() }
            layoutParams = if (weight > 0f) {
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
            } else {
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
        }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
