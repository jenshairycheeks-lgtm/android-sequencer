package dev.midiseq

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Step 2 of the port: one track that records from the FM-1 and plays back to it.
 * The engine (Sequencer) already has all 8 tracks and 8 clips like the T5; this screen shows
 * track 2 ("PART 1", channel 1). Plain black on white, updated a few times a second, for e-ink.
 */
class MainActivity : Activity() {

    private val song = Song()
    private lateinit var seq: Sequencer
    private lateinit var link: MidiLink
    private val handler = Handler(Looper.getMainLooper())

    private val trackIndex = 1                       // PART 1 for now; a track picker comes later
    private val track get() = song.tracks[trackIndex]

    private lateinit var midiButton: Button
    private lateinit var playButton: Button
    private lateinit var recButton: Button
    private lateinit var bpmLabel: TextView
    private lateinit var status: TextView
    private lateinit var clipTitle: TextView
    private lateinit var clipView: ClipView
    private lateinit var noteCount: TextView
    private val refreshers = ArrayList<() -> Unit>()  // setting rows redraw their values

    private var shownEdits = -1
    private var shownStatus = ""

    private val poll = object : Runnable {
        override fun run() {
            updateScreen()
            handler.postDelayed(this, 300)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        Storage.load(this, song)
        seq = Sequencer(song) { bytes -> link.send(bytes) }
        setContentView(buildUi())
        link = MidiLink(
            this,
            onStatus = {
                updateMidiButton()
                seq.resendVolumes()
            },
            onIn = { data, offset, count -> seq.onMidiIn(data, offset, count) },
        )

        seq.begin()
        link.autoConnect()
        updateMidiButton()
        refreshClip()
    }

    override fun onResume() {
        super.onResume()
        handler.post(poll)
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        Storage.save(this, song)
        super.onPause()
    }

    override fun onDestroy() {
        seq.stop()
        seq.end()
        link.release()
        super.onDestroy()
    }

    // ---------- actions ----------

    private fun togglePlay() {
        if (seq.playing) seq.stop() else seq.play()
        updateScreen()
    }

    private fun toggleRecord() {
        if (seq.recording) {
            seq.recordStop()
        } else {
            for (t in song.tracks) t.armed = false
            track.armed = true                      // this screen's track records
            seq.recordStart()                       // when stopped: one-bar count-in, then records
        }
        updateScreen()
    }

    private fun changeBpm(delta: Int) {
        song.bpm = (song.bpm + delta).coerceIn(40, 300)
        bpmLabel.text = "${song.bpm}"
    }

    private fun clearClip() {
        AlertDialog.Builder(this)
            .setMessage("Clear clip ${track.activeClip + 1} on ${track.name}?")
            .setPositiveButton("Clear") { _, _ ->
                song.clear(trackIndex, track.activeClip)
                refreshClip()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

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

    // ---------- screen updates ----------

    private fun updateMidiButton() {
        val name = link.connectedName
        midiButton.text = if (name != null) "MIDI: $name" else "MIDI: none (tap)"
    }

    private fun updateScreen() {
        val playing = seq.playing
        playButton.text = if (playing) "STOP" else "PLAY"
        recButton.text = if (seq.recording) "REC ●" else "REC"

        val state = when {
            seq.countIn -> "Count-in…"
            seq.recording -> "● Recording"
            playing -> "Playing"
            else -> "Stopped"
        }
        val inText = if (seq.lastInNote >= 0) "   IN ${MidiText.noteName(seq.lastInNote)} ch${seq.lastInChannel}" else ""
        val text = state + inText
        if (text != shownStatus) {                   // only redraw what changed (e-ink)
            status.text = text
            shownStatus = text
        }

        clipView.setPlayStep(if (playing) seq.currentStep else -1)
        if (song.edits != shownEdits) refreshClip()
    }

    private fun refreshClip() {
        shownEdits = song.edits
        val c = track.activeClip
        val notes = song.snapshot(trackIndex, c)
        clipView.setNotes(notes, song.clip(trackIndex, c).length, track.note)
        clipTitle.text = "${track.name} · clip ${c + 1}"
        noteCount.text = "${notes.size} notes"
        refreshers.forEach { it() }
    }

    // ---------- layout ----------

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        val top = row()
        top.addView(text("MidiSeq", 24f, bold = true), weighted(1f))
        midiButton = button("MIDI", 0f) { chooseDevice() }
        top.addView(midiButton)
        root.addView(top)

        val transport = row()
        playButton = button("PLAY", 1f) { togglePlay() }
        recButton = button("REC", 1f) { toggleRecord() }
        transport.addView(playButton)
        transport.addView(recButton)
        transport.addView(button("−", 0.6f) { changeBpm(-5) })
        bpmLabel = text("${song.bpm}", 22f, bold = true).apply { gravity = Gravity.CENTER }
        transport.addView(bpmLabel, weighted(0.7f))
        transport.addView(button("+", 0.6f) { changeBpm(5) })
        root.addView(transport)
        root.addView(text("BPM", 14f).apply { gravity = Gravity.END })

        status = text("Stopped", 20f, bold = true)
        root.addView(status)

        clipTitle = text("", 20f, bold = true, top = 12)
        root.addView(clipTitle)
        root.addView(stepper("Out channel", { "${track.channel}" }) {
            track.channel = (track.channel + it).coerceIn(1, 16)
            seq.resendVolumes()
        })
        root.addView(stepper("Record from", { if (track.inChannel == 0) "any" else "ch ${track.inChannel}" }) {
            track.inChannel = (track.inChannel + it).coerceIn(0, 16)
        })
        root.addView(stepper("Volume", { "${track.volume}" }) {
            track.volume = (track.volume + it * 10).coerceIn(0, 127)
            seq.resendVolumes()
        })

        clipView = ClipView(this).apply {
            onCellTap = { step, pitch ->
                val c = track.activeClip
                if (song.toggleCell(trackIndex, c, step, pitch)) seq.preview(pitch, track.channel)
                refreshClip()
            }
        }
        root.addView(clipView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        val bottom = row()
        noteCount = text("", 18f).apply { gravity = Gravity.CENTER_VERTICAL }
        bottom.addView(noteCount, weighted(1f))
        bottom.addView(button("Clear clip", 0f) { clearClip() })
        root.addView(bottom)

        root.addView(text(
            "REC when stopped plays one bar first, then records. Notes snap to the nearest step. " +
                "Tap the grid to add or remove notes.", 14f, top = 8
        ))

        return ScrollView(this).apply {
            setBackgroundColor(Color.WHITE)
            addView(root)
        }
    }

    /** A setting row: label, −, value, +. */
    private fun stepper(label: String, value: () -> String, change: (Int) -> Unit): View {
        val r = row()
        r.addView(text(label, 18f).apply { gravity = Gravity.CENTER_VERTICAL }, weighted(1.4f))
        val v = text(value(), 20f, bold = true).apply { gravity = Gravity.CENTER }
        r.addView(button("−", 0.6f) { change(-1); v.text = value() })
        r.addView(v, weighted(0.8f))
        r.addView(button("+", 0.6f) { change(1); v.text = value() })
        refreshers.add { v.text = value() }
        return r
    }

    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun weighted(w: Float) =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, w)

    private fun text(s: String, sizeSp: Float, bold: Boolean = false, top: Int = 0) =
        TextView(this).apply {
            text = s
            textSize = sizeSp
            setTextColor(Color.BLACK)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(top), 0, dp(4))
        }

    private fun button(label: String, weight: Float, onClick: () -> Unit) =
        Button(this).apply {
            text = label
            textSize = 18f
            isAllCaps = false
            setOnClickListener { onClick() }
            layoutParams = if (weight > 0f) weighted(weight) else
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
