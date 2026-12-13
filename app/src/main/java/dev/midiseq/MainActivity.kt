package dev.midiseq

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager

/**
 * Hosts the T5-style screen full-screen in landscape, owns the song, the timing engine
 * and the MIDI connection, and saves the song a few seconds after changes.
 */
class MainActivity : Activity() {

    private val song = Song()
    private lateinit var sampler: Sampler
    private lateinit var machine: DrumMachine
    private lateinit var seq: Sequencer
    private lateinit var link: MidiLink
    private lateinit var screen: SeqScreen
    private val handler = Handler(Looper.getMainLooper())

    private var savedEdits = -1
    private var editsChangedAt = 0L

    private val poll = object : Runnable {
        override fun run() {
            screen.sync()
            autosave()
            handler.postDelayed(this, 150)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        sampler = Sampler(this)
        sampler.loadKit(sampler.kits().firstOrNull { it == "808" } ?: sampler.kits().firstOrNull() ?: "")
        machine = DrumMachine(sampler)
        Storage.load(this, song, machine, sampler)
        savedEdits = changes()
        seq = Sequencer(song, sampler, machine) { bytes -> link.send(bytes) }
        val machinePage = MachinePage(machine, sampler, seq, Ui()) { msg -> screen.flash(msg) }
        screen = SeqScreen(this, song, seq, midiName = { link.connectedName }, onChooseDevice = { chooseDevice() },
            machinePage = machinePage)
        setContentView(screen)
        hideSystemBars()

        link = MidiLink(
            this,
            onStatus = {
                seq.resendVolumes()
                screen.invalidate()
            },
            onIn = { data, offset, count -> seq.onMidiIn(data, offset, count) },
        )
        sampler.start()
        seq.begin()
        link.autoConnect()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        handler.post(poll)
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        save()
        super.onPause()
    }

    override fun onDestroy() {
        seq.stop()
        seq.end()
        sampler.stop()
        link.release()
        super.onDestroy()
    }

    // Saves about 3 seconds after the last change, like the T5
    private fun autosave() {
        val e = changes()
        val now = System.currentTimeMillis()
        if (e != savedEdits) {
            if (editsChangedAt == 0L) editsChangedAt = now
            if (now - editsChangedAt > 3000) save()
        }
    }

    private fun save() {
        Storage.save(this, song, machine, sampler)
        savedEdits = changes()
        editsChangedAt = 0L
    }

    /** Changes worth saving: the sequencer's song and the drum machine. */
    private fun changes() = song.edits * 31 + machine.rev

    private fun chooseDevice() {
        val devices = link.devices().filter { it.inputPortCount > 0 }
        if (devices.isEmpty()) {
            AlertDialog.Builder(this).setMessage("No MIDI devices found. Plug in the FM-1.")
                .setPositiveButton("OK", null).show()
            return
        }
        val names = devices.map { MidiLink.nameOf(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("MIDI device")
            .setItems(names) { _, which -> link.connect(devices[which]) }
            .show()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
    }
}
