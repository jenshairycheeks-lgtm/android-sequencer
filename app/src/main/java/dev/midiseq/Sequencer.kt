package dev.midiseq

import android.os.Process
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/**
 * The timing engine, ported from the T5's seqTask (src/sequencer.cpp).
 * Runs on its own high-priority thread, one loop per MIDI clock tick (24 per beat), so
 * screen redraws never disturb the timing. The screen only sets requests and reads state.
 */
class Sequencer(
    private val song: Song,
    private val sampler: Sampler,
    private val machine: DrumMachine,
    private val out: (ByteArray) -> Boolean,
) {

    @Volatile var playing = false
        private set
    @Volatile var recording = false
        private set
    @Volatile var countIn = false
        private set
    @Volatile var currentStep = 0
        private set
    @Volatile var recorded = 0          // bumps when a recorded note is added
        private set
    @Volatile var lastInNote = -1       // last note-on from the device
        private set
    @Volatile var lastInChannel = 0
        private set
    @Volatile var inCount = 0
        private set
    @Volatile var barChanges = 0                 // bumps when queued clips start or stop at a bar
        private set

    private val startReq = AtomicBoolean()
    private val stopReq = AtomicBoolean()
    private val recStartReq = AtomicBoolean()
    private val recStopReq = AtomicBoolean()
    private val volumesReq = AtomicBoolean(true)
    private val inbox = ConcurrentLinkedQueue<Int>()     // note on/off from the device, packed
    private val previews = ConcurrentLinkedQueue<Int>()  // notes to play once (grid taps)

    @Volatile private var running = false
    private var thread: Thread? = null

    private class Voice(val pitch: Int, val ch: Int, val offTick: Long)
    private val voices = Array(TRACKS) { ArrayList<Voice>() }

    private class OpenNote(val ch: Int, val pitch: Int, val vel: Int, val onTick: Long)
    private val open = ArrayList<OpenNote>()             // keys held down while recording

    private var songTick = 0L                            // ticks since PLAY
    private var recFrom = 0L                             // tick when recording really starts
    private var inRunning = 0                            // running status (MIDI thread only)
    private val pending = ArrayList<Note>()

    fun begin() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "sequencer").also { it.start() }
    }

    fun end() {
        running = false
        thread?.join(500)
        thread = null
    }

    fun play() = startReq.set(true)
    fun stop() = stopReq.set(true)
    fun recordStart() = recStartReq.set(true)   // when stopped: starts playing with a one-bar count-in
    fun recordStop() = recStopReq.set(true)
    fun resendVolumes() = volumesReq.set(true)
    /** Play one note on a track's sound (grid taps, TEST). */
    fun preview(track: Int, pitch: Int) { previews.add((track shl 8) or pitch) }

    // ---- Clip launching (T5: seqQueueClip / seqTapClip / seqLaunchScene) ----
    // While playing, changes wait for the next bar; when stopped they apply at once.

    fun queueClip(t: Int, c: Int) {
        val tr = song.tracks[t]
        if (!playing) { tr.activeClip = c; tr.clipOn = true; tr.queued = QUEUE_NONE; barChanges++ }
        else tr.queued = c
    }

    fun queueStop(t: Int) {
        val tr = song.tracks[t]
        if (!playing) { tr.clipOn = false; tr.queued = QUEUE_NONE; barChanges++ }
        else tr.queued = QUEUE_STOP
    }

    /** Tap a clip: queue it / stop the one playing / cancel a queued one. */
    fun tapClip(t: Int, c: Int) {
        val tr = song.tracks[t]
        when {
            tr.queued == c -> tr.queued = QUEUE_NONE
            tr.activeClip == c && tr.clipOn -> queueStop(t)
            else -> queueClip(t, c)
        }
    }

    /** Switch at once (for editing). */
    fun selectClipNow(t: Int, c: Int) {
        val tr = song.tracks[t]
        tr.activeClip = c
        tr.clipOn = true
        tr.queued = QUEUE_NONE
        barChanges++
    }

    /** Every track plays this clip column; empty ones stop. */
    fun launchScene(c: Int) {
        for (t in 0 until TRACKS) if (song.hasNotes(t, c)) queueClip(t, c) else queueStop(t)
    }

    /** Raw bytes from the connected device (called on the MIDI thread). Keeps note on / off. */
    fun onMidiIn(data: ByteArray, offset: Int, count: Int) {
        var i = offset
        val end = offset + count
        while (i < end) {
            val b = data[i].toInt() and 0xFF
            if (b >= 0xF8) { i++; continue }                 // clock, start, stop...
            if (b >= 0xF0) {                                 // SysEx and system messages: skip
                inRunning = 0
                i++
                while (i < end && (data[i].toInt() and 0xFF) < 0x80) i++
                continue
            }
            var status = inRunning
            if (b >= 0x80) { status = b; inRunning = b; i++ }
            if (status == 0) { i++; continue }
            val type = status and 0xF0
            val needs = if (type == 0xC0 || type == 0xD0) 1 else 2
            if (i + needs > end) break
            val d1 = data[i].toInt() and 0x7F
            val d2 = if (needs == 2) data[i + 1].toInt() and 0x7F else 0
            i += needs
            if (type == 0x90 || type == 0x80) {
                val ch = (status and 0x0F) + 1
                val on = type == 0x90 && d2 > 0
                if (on) {
                    lastInNote = d1
                    lastInChannel = ch
                    inCount++
                }
                inbox.add(((if (on) 1 else 0) shl 24) or (ch shl 16) or (d1 shl 8) or d2)
            }
        }
    }

    // ---------- the loop ----------

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        var next = System.nanoTime()
        var previewPitch = -1
        var previewCh = 1
        var previewTicks = 0

        while (running) {
            if (startReq.getAndSet(false)) {
                machine.onStart()
                volumesReq.set(true)                 // volumes go out before the first notes
                songTick = 0
                currentStep = 0
                send(0xFA)                           // MIDI Start
                playing = true
                next = System.nanoTime()
            }
            if (recStartReq.getAndSet(false)) {
                if (!playing) {                      // start with a one-bar count-in
                    machine.onStart()
                    volumesReq.set(true)
                    songTick = 0
                    currentStep = 0
                    send(0xFA)
                    playing = true
                    next = System.nanoTime()
                    recFrom = TICKS_PER_BAR.toLong()
                    countIn = true
                } else {                             // already playing: record from now
                    recFrom = songTick
                    countIn = false
                }
                recording = true
            }
            if (recStopReq.getAndSet(false)) {
                finishAll(songTick)
                recording = false
                countIn = false
            }
            if (stopReq.getAndSet(false)) {
                finishAll(songTick)
                recording = false
                countIn = false
                if (playing) {
                    playing = false
                    send(0xFC)                       // MIDI Stop
                }
                allNotesOff()
                machine.onStop()
            }

            // Sleep most of the tick, spin the last ~1 ms for accuracy
            val period = 60_000_000_000L / (song.bpm.coerceIn(20, 400) * PPQN)
            val now = System.nanoTime()
            if (now - next > period) next = now     // fell behind: resync
            val wait = next - now
            if (wait > 2_000_000L) LockSupport.parkNanos(wait - 1_000_000L)
            while (System.nanoTime() < next) { /* spin */ }
            next += period

            send(0xF8)                               // MIDI Clock, sent all the time like the T5
            if (countIn && songTick >= recFrom) countIn = false
            readInput(playing && recording && songTick >= recFrom)
            if (volumesReq.getAndSet(false)) sendVolumes()

            // A note played once from a grid tap
            val pv = previews.poll()
            if (pv != null) {
                val tr = song.tracks[(pv shr 8) and 0xFF]
                val pitch = pv and 0xFF
                if (tr.usesBuiltIn) {
                    sampler.trigger(pitch, 100, builtInGain(tr, pitch))
                } else {
                    if (previewPitch >= 0) noteOff(previewPitch, previewCh)
                    previewPitch = pitch
                    previewCh = tr.channel
                    noteOn(previewPitch, 100, previewCh)
                    previewTicks = TICKS_PER_STEP * 2
                }
            } else if (previewPitch >= 0 && --previewTicks <= 0) {
                noteOff(previewPitch, previewCh)
                previewPitch = -1
            }

            if (!playing) continue

            if (songTick % TICKS_PER_BAR == 0L) applyQueued()   // clip changes land on the bar
            currentStep = ((songTick / TICKS_PER_STEP) % STEPS).toInt()
            if (songTick % TICKS_PER_STEP == 0L) machine.playStep(currentStep)   // the Drum machine

            // Notes that have finished
            for (list in voices) {
                val it = list.iterator()
                while (it.hasNext()) {
                    val v = it.next()
                    if (v.offTick <= songTick) {
                        noteOff(v.pitch, v.ch)
                        it.remove()
                    }
                }
            }

            // Notes that start now
            for (t in 0 until TRACKS) {
                val tr = song.tracks[t]
                if (!tr.clipOn || tr.muted) continue
                val clip = tr.clips[tr.activeClip]
                val clipTicks = (if (clip.length > 0) clip.length else STEPS) * TICKS_PER_STEP
                val pos = (songTick % clipTicks).toInt()
                pending.clear()
                synchronized(song.lock) {           // copy out quickly, send MIDI after
                    for (n in clip.notes) {
                        if (n.start == pos) pending.add(n) else if (n.start > pos) break
                    }
                }
                if (tr.usesBuiltIn) {
                    for (n in pending) sampler.trigger(n.pitch, n.velocity, builtInGain(tr, n.pitch))
                } else {
                    for (n in pending) startNote(t, n.pitch, n.velocity, tr.channel, songTick + maxOf(1, n.length))
                }
            }
            songTick++
        }
        allNotesOff()
    }

    // ---------- recording ----------

    private fun readInput(canRecord: Boolean) {
        while (true) {
            val e = inbox.poll() ?: break
            val on = ((e shr 24) and 1) == 1
            val ch = (e shr 16) and 0xFF
            val pitch = (e shr 8) and 0xFF
            val vel = e and 0xFF
            if (on) {
                if (canRecord) open.add(OpenNote(ch, pitch, vel, songTick))
            } else {
                val idx = open.indexOfFirst { it.ch == ch && it.pitch == pitch }
                if (idx >= 0) finish(open.removeAt(idx), songTick)
            }
        }
    }

    private fun finishAll(tick: Long) {
        for (o in open) finish(o, tick)
        open.clear()
    }

    /** A released key becomes a note on every armed track listening on its channel,
     *  snapped to the nearest step, length rounded to whole steps (at least one). */
    private fun finish(o: OpenNote, offTick: Long) {
        for (t in 0 until TRACKS) {
            val tr = song.tracks[t]
            if (!tr.armed || (tr.inChannel != 0 && tr.inChannel != o.ch)) continue
            val c = tr.activeClip
            val steps = song.clip(t, c).length.let { if (it > 0) it else STEPS }
            val clipTicks = (steps * TICKS_PER_STEP).toLong()
            val step = ((((o.onTick % clipTicks) + TICKS_PER_STEP / 2) / TICKS_PER_STEP) % steps).toInt()
            val lenSteps = ((offTick - o.onTick + TICKS_PER_STEP / 2) / TICKS_PER_STEP).toInt().coerceIn(1, STEPS)
            val start = step * TICKS_PER_STEP
            if (song.startsAt(t, c, start, o.pitch)) continue          // already there
            val len = if (tr.type == TRACK_DRUM) TICKS_PER_STEP / 2 else lenSteps * TICKS_PER_STEP - 1
            if (song.addNote(t, c, Note(start, o.pitch, o.vel, len))) {
                if (tr.type == TRACK_DRUM) song.kitEnsure(t, o.pitch)   // so it shows in the drum editor
                recorded++
            }
        }
    }

    // ---------- playback helpers ----------

    private fun startNote(t: Int, pitch: Int, vel: Int, ch: Int, offTick: Long) {
        val list = voices[t]
        val same = list.indexOfFirst { it.pitch == pitch && it.ch == ch }
        if (same >= 0) {                                   // same note again: restart it
            noteOff(pitch, ch)
            list.removeAt(same)
        }
        if (list.size >= VOICES) {                         // all busy: drop the one ending soonest
            val oldest = list.minByOrNull { it.offTick }!!
            noteOff(oldest.pitch, oldest.ch)
            list.remove(oldest)
        }
        noteOn(pitch, vel, ch)
        list.add(Voice(pitch, ch, offTick))
    }

    private fun allNotesOff() {
        for (list in voices) {
            for (v in list) noteOff(v.pitch, v.ch)
            list.clear()
        }
    }

    private fun applyQueued() {
        var changed = false
        for (tr in song.tracks) {
            val q = tr.queued
            if (q == QUEUE_NONE) continue
            if (q == QUEUE_STOP) tr.clipOn = false else { tr.activeClip = q; tr.clipOn = true }
            tr.queued = QUEUE_NONE
            changed = true
        }
        if (changed) barChanges++
    }

    // Track volume: CC 7 on each track's channel, sent at PLAY and whenever it changes
    private fun sendVolumes() {
        for (tr in song.tracks) if (!tr.usesBuiltIn) send(0xB0 or (tr.channel - 1), 7, tr.volume and 0x7F)
    }

    /** A drum track on the built-in kit: its volume works like CC 7 did on Drum, plus the mixer. */
    private fun builtInGain(tr: Track, pitch: Int) = machine.ccGain(tr.volume) * machine.gainFor(pitch)

    private fun noteOn(pitch: Int, vel: Int, ch: Int) = send(0x90 or (ch - 1), pitch, vel)
    private fun noteOff(pitch: Int, ch: Int) = send(0x80 or (ch - 1), pitch, 0)
    private fun send(vararg b: Int) { out(ByteArray(b.size) { b[it].toByte() }) }

    private companion object {
        const val VOICES = 16                              // notes sounding at once per track
    }
}
