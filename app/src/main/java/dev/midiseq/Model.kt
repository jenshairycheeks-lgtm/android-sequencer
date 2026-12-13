package dev.midiseq

// Same layout and timing as the T5 sequencer (src/sequencer.h), so songs can move between them later.
const val TRACKS = 8
const val STEPS = 16                         // steps in a clip (one bar of 16ths)
const val CLIPS = 8                          // clip slots per track
const val PPQN = 24                          // MIDI clock: 24 ticks per beat
const val TICKS_PER_STEP = 6                 // 6 ticks per 16th
const val TICKS_PER_BAR = TICKS_PER_STEP * STEPS
const val MAX_NOTES = 256                    // notes per clip

const val QUEUE_NONE = -1                    // nothing waiting for the next bar
const val QUEUE_STOP = -2                    // stop this track at the next bar

const val KIT_SIZE = 8                       // drum sounds per drum track (rows in the drum editor)

const val STEP_EMPTY = 0
const val STEP_START = 1                     // a note starts in this step
const val STEP_HELD = 2                      // a note is still sounding here

const val TRACK_DRUM = 0
const val TRACK_MELODIC = 1

/** One note in a clip. Times are in ticks from the start of the clip. */
data class Note(val start: Int, val pitch: Int, val velocity: Int, val length: Int)

/** One short section of a track. Notes are kept in start order and only touched while holding Song.lock. */
class Clip {
    @Volatile var length: Int = STEPS
    val notes = ArrayList<Note>()
}

/** One instrument: several clips, one of which plays at a time. */
class Track(name: String, channel: Int, type: Int) {
    @Volatile var name = name
    @Volatile var channel = channel          // MIDI out channel 1-16
    @Volatile var type = type
    @Volatile var note = 48                  // where the note view starts when the clip is empty (C3)
    @Volatile var velocity = if (type == TRACK_DRUM) 110 else 100
    @Volatile var inChannel = 0              // recording: 0 = any channel, 1-16 = only that one
    @Volatile var volume = 100               // MIDI volume (CC 7) on the track's channel
    @Volatile var muted = false
    @Volatile var armed = false              // records when REC is on (not saved)
    @Volatile var activeClip = 0
    @Volatile var clipOn = true
    @Volatile var queued = QUEUE_NONE
    val clips = Array(CLIPS) { Clip() }
    val kit = DEFAULT_KIT.copyOf()           // drum tracks: the note of each of the 8 sounds
    @Volatile var builtIn = type == TRACK_DRUM   // drum tracks: play the app's own kit instead of sending MIDI

    /** True if this track's notes go to the built-in drum kit rather than out as MIDI. */
    val usesBuiltIn get() = type == TRACK_DRUM && builtIn
}

/** Kick, Snare, Clap, Closed hat, Open hat, Tom, Crash, Ride (General MIDI drum map). */
val DEFAULT_KIT = intArrayOf(36, 38, 39, 42, 46, 45, 49, 51)

/** Is a note starting in this step, still sounding, or nothing? (T5: clipStepState) */
fun stepState(notes: List<Note>, step: Int): Int {
    val from = step * TICKS_PER_STEP
    val to = from + TICKS_PER_STEP
    var state = STEP_EMPTY
    for (n in notes) {
        if (n.start in from until to) return STEP_START
        if (n.start < from && n.start + n.length > from) state = STEP_HELD
    }
    return state
}

private val GM_DRUMS = mapOf(
    35 to "KICK 2", 36 to "KICK", 37 to "STICK", 38 to "SNARE", 39 to "CLAP", 40 to "SNARE 2",
    41 to "LO TOM", 42 to "CL HAT", 43 to "LO TOM2", 44 to "PED HAT", 45 to "MID TOM", 46 to "OP HAT",
    47 to "MID TM2", 48 to "HI TOM", 49 to "CRASH", 50 to "HI TOM2", 51 to "RIDE", 52 to "CHINA",
    53 to "BELL", 54 to "TAMB", 55 to "SPLASH", 56 to "COWBELL", 57 to "CRASH 2", 59 to "RIDE 2",
    60 to "HI BONG", 61 to "LO BONG", 62 to "MU CONG", 63 to "OP CONG", 64 to "LO CONG",
    69 to "CABASA", 70 to "MARACA", 75 to "CLAVES", 76 to "HI WOOD", 77 to "LO WOOD",
)

/** Short drum name (General MIDI), or the note name if it has none. */
fun drumName(pitch: Int): String = GM_DRUMS[pitch] ?: MidiText.noteName(pitch)

class Song {
    val lock = Any()
    @Volatile var bpm = 120
    @Volatile var edits = 0                  // bumps on every change so the screen knows to redraw

    val tracks: Array<Track> = Array(TRACKS) { t ->
        Track(DEFAULT_NAMES[t], DEFAULT_CHANNELS[t], if (t == 0) TRACK_DRUM else TRACK_MELODIC)
    }

    fun clip(t: Int, c: Int): Clip = tracks[t].clips[c]

    /** A copy of a clip's notes, safe to read on the screen while playing. */
    fun snapshot(t: Int, c: Int): List<Note> = synchronized(lock) { ArrayList(clip(t, c).notes) }

    /** Adds a note in start order. False if the clip is full. */
    fun addNote(t: Int, c: Int, n: Note): Boolean = synchronized(lock) {
        val list = clip(t, c).notes
        if (list.size >= MAX_NOTES) return false
        var i = list.size
        while (i > 0 && list[i - 1].start > n.start) i--
        list.add(i, n)
        edits++
        true
    }

    fun startsAt(t: Int, c: Int, start: Int, pitch: Int): Boolean = synchronized(lock) {
        clip(t, c).notes.any { it.start == start && it.pitch == pitch }
    }

    /** Grid tap: removes notes of this pitch starting in this step, or adds a one-step note. True if added. */
    fun toggleCell(t: Int, c: Int, step: Int, pitch: Int): Boolean {
        val from = step * TICKS_PER_STEP
        val to = from + TICKS_PER_STEP
        synchronized(lock) {
            val removed = clip(t, c).notes.removeAll { it.pitch == pitch && it.start >= from && it.start < to }
            if (removed) {
                edits++
                return false
            }
        }
        return addNote(t, c, Note(from, pitch, tracks[t].velocity, TICKS_PER_STEP))
    }

    /** Drum editor tap: this drum on / off in this step. */
    fun toggleHit(t: Int, c: Int, step: Int, pitch: Int) {
        val from = step * TICKS_PER_STEP
        val to = from + TICKS_PER_STEP
        synchronized(lock) {
            val removed = clip(t, c).notes.removeAll { it.pitch == pitch && it.start >= from && it.start < to }
            if (removed) {
                edits++
                return
            }
        }
        addNote(t, c, Note(from, pitch, tracks[t].velocity, TICKS_PER_STEP / 2))
    }

    /** Index of a note of this pitch sounding in this step, or -1. */
    fun findNote(t: Int, c: Int, step: Int, pitch: Int): Int = synchronized(lock) {
        val from = step * TICKS_PER_STEP
        val to = from + TICKS_PER_STEP
        clip(t, c).notes.indexOfFirst { it.pitch == pitch && it.start < to && it.start + it.length > from }
    }

    fun removeNote(t: Int, c: Int, index: Int) {
        synchronized(lock) {
            val list = clip(t, c).notes
            if (index in list.indices) list.removeAt(index)
            edits++
        }
    }

    fun hasNotes(t: Int, c: Int): Boolean = synchronized(lock) { clip(t, c).notes.isNotEmpty() }

    /** Something changed that isn't a note (a setting): the screen redraws and the song gets saved. */
    fun touch() { edits++ }

    // ---- Drum kits ----

    /** Make sure this sound is in the kit, replacing the last sound no clip uses. */
    fun kitEnsure(t: Int, pitch: Int) {
        val tr = tracks[t]
        if (tr.kit.contains(pitch)) return
        synchronized(lock) {
            for (i in KIT_SIZE - 1 downTo 0) {
                val used = tr.clips.any { clip -> clip.notes.any { it.pitch == tr.kit[i] } }
                if (!used) { tr.kit[i] = pitch; edits++; return }
            }
            tr.kit[KIT_SIZE - 1] = pitch
            edits++
        }
    }

    /** Change a kit row's sound; its hits move with it. False if another row already has that sound. */
    fun kitSetSound(t: Int, row: Int, pitch: Int): Boolean {
        val tr = tracks[t]
        if (row !in 0 until KIT_SIZE || pitch !in 0..127) return false
        if ((0 until KIT_SIZE).any { it != row && tr.kit[it] == pitch }) return false
        synchronized(lock) {
            val old = tr.kit[row]
            for (clip in tr.clips) {
                for (i in clip.notes.indices) {
                    val n = clip.notes[i]
                    if (n.pitch == old) clip.notes[i] = n.copy(pitch = pitch)
                }
            }
            tr.kit[row] = pitch
            edits++
        }
        return true
    }

    /** Switching to drums adds the track's notes to its kit. */
    fun setType(t: Int, type: Int) {
        tracks[t].type = type
        if (type == TRACK_DRUM) {
            val pitches = synchronized(lock) { tracks[t].clips.flatMap { c -> c.notes.map { it.pitch } }.distinct() }
            for (p in pitches) kitEnsure(t, p)
        }
        edits++
    }

    fun clear(t: Int, c: Int) {
        synchronized(lock) {
            clip(t, c).notes.clear()
            edits++
        }
    }

    companion object {
        // Track 1: drum kit on channel 10. Tracks 2-5: the FM-1's four parts (channels 1-4). Tracks 6-8: spare.
        val DEFAULT_NAMES = arrayOf("DRUMS", "PART 1", "PART 2", "PART 3", "PART 4", "TRACK 6", "TRACK 7", "TRACK 8")
        val DEFAULT_CHANNELS = intArrayOf(10, 1, 2, 3, 4, 5, 6, 7)
    }
}
