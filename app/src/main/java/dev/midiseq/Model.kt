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
}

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
