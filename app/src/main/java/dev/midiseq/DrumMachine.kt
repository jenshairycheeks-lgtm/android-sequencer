package dev.midiseq

import android.graphics.Color
import kotlin.math.pow

/** The Drum app's 12 rows (drum.py ROWS / ROW_COLOURS). */
const val DM_ROWS = 12
const val DM_PATTERNS = 16
const val DM_SONG_MAX = 64
val DM_NAMES = arrayOf("KICK", "SNARE", "CLAP", "RIM", "C HAT", "O HAT", "LO TOM", "MID TOM", "HI TOM", "CYMBAL", "COWBELL", "CLAVES")
val DM_NOTES = intArrayOf(36, 38, 39, 37, 42, 46, 41, 45, 48, 49, 56, 75)
val DM_COLORS = intArrayOf(
    Color.rgb(255, 80, 40), Color.rgb(255, 150, 20), Color.rgb(240, 190, 0), Color.rgb(150, 200, 40),
    Color.rgb(0, 190, 170), Color.rgb(40, 160, 255), Color.rgb(255, 90, 150), Color.rgb(230, 100, 180),
    Color.rgb(200, 120, 220), Color.rgb(110, 130, 255), Color.rgb(170, 90, 240), Color.rgb(130, 130, 140),
)
const val VEL_NORMAL = 100
const val VEL_ACCENT = 127

/**
 * The Drum app's drum machine (drum.py Sequencer): 16 patterns of 12 drums x 16 steps
 * (0 = off, 1 = on, 2 = accent), patterns that switch at the bar, a song chain of
 * [pattern, repeats] with song mode, and a mixer (master + a level per drum, 100 = normal).
 * It plays on the main sequencer's clock, like Drum followed the T5.
 */
class DrumMachine(private val sampler: Sampler) {
    val lock = Any()
    val patterns = Array(DM_PATTERNS) { Array(DM_ROWS) { IntArray(STEPS) } }
    @Volatile var current = 0
    @Volatile var queued = -1
    val song = ArrayList<IntArray>()                 // [pattern, repeats]
    @Volatile var songMode = false
    @Volatile var songPos = 0
        private set
    private var songRep = 0
    @Volatile private var songFresh = true
    @Volatile var masterVol = 100
    val rowVols = IntArray(DM_ROWS) { 100 }
    @Volatile var step = -1                          // last step played, -1 = stopped
        private set
    @Volatile var rev = 0                            // bumps on every change (screen + saving)
        private set
    private var clipboard: Array<IntArray>? = null

    init {
        // A starter beat, like drum.py
        patterns[0][0] = intArrayOf(2, 0, 0, 0, 1, 0, 0, 0, 2, 0, 0, 0, 1, 0, 0, 0)
        patterns[0][1] = intArrayOf(0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0)
        patterns[0][4] = intArrayOf(1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0)
    }

    fun touch() { rev++ }

    // ---- levels ----

    private fun level(v: Int) = (v / 100f).pow(1.5f)

    /** Mixer level for a note: its row's level x master (drum.py Sounds.play). */
    fun gainFor(note: Int): Float {
        val row = rowOf(note)
        val rv = if (row >= 0) rowVols[row] else 100
        return level(rv) * level(masterVol)
    }

    /** MIDI-style volume (CC 7) as a level: 100 = normal. */
    fun ccGain(volume: Int) = level(volume)

    fun hear(row: Int) = sampler.trigger(DM_NOTES[row], VEL_NORMAL, gainFor(DM_NOTES[row]))

    // ---- editing ----

    fun hasNotes(p: Int) = synchronized(lock) { patterns[p].any { r -> r.any { it != 0 } } }

    /** Tap: off -> on, on / accent -> off. */
    fun toggle(r: Int, s: Int) {
        val on = synchronized(lock) {
            val row = patterns[current][r]
            row[s] = if (row[s] != 0) 0 else 1
            row[s] != 0
        }
        touch()
        if (on && step < 0) hear(r)
    }

    /** Hold / accent mode: accent on or off (drum.py X). */
    fun accent(r: Int, s: Int) {
        synchronized(lock) {
            val row = patterns[current][r]
            row[s] = if (row[s] == 2) 1 else 2
        }
        touch()
    }

    fun clearPattern() {
        synchronized(lock) { patterns[current].forEach { it.fill(0) } }
        touch()
    }

    fun copyPattern() { clipboard = synchronized(lock) { Array(DM_ROWS) { patterns[current][it].copyOf() } } }

    fun pastePattern(): Boolean {
        val c = clipboard ?: return false
        synchronized(lock) { for (r in 0 until DM_ROWS) c[r].copyInto(patterns[current][r]) }
        touch()
        return true
    }

    /** Choose a pattern: while playing it waits for the next bar (not in song mode). */
    fun selectPattern(p: Int, playing: Boolean) {
        if (playing) queued = if (queued == p) -1 else p
        else { current = p; queued = -1 }
        touch()
    }

    // ---- song chain ----

    fun songAdd(at: Int) {
        synchronized(lock) {
            if (song.size >= DM_SONG_MAX) return
            if (at in song.indices) song.add(at + 1, song[at].copyOf()) else song.add(intArrayOf(current, 1))
        }
        songFresh = true
        touch()
    }

    fun songRemove(i: Int) {
        synchronized(lock) {
            if (i in song.indices) song.removeAt(i)
            if (song.isEmpty()) songMode = false
        }
        songFresh = true
        touch()
    }

    fun songChange(i: Int, dPattern: Int, dRepeats: Int) {
        synchronized(lock) {
            if (i !in song.indices) return
            val e = song[i]
            e[0] = Math.floorMod(e[0] + dPattern, DM_PATTERNS)
            e[1] = (e[1] + dRepeats).coerceIn(1, 64)
        }
        songFresh = true
        touch()
    }

    fun changeSongMode(on: Boolean) {
        songMode = on && song.isNotEmpty()
        songFresh = true
        queued = -1
        touch()
    }

    fun songBars() = synchronized(lock) { song.sumOf { it[1] } }

    // ---- playback (called on the sequencer thread) ----

    fun onStart() { songFresh = true }

    fun onStop() {
        songFresh = true
        step = -1
        touch()
    }

    fun playStep(s: Int) {
        val hits = ArrayList<Int>(DM_ROWS)
        val vels = ArrayList<Int>(DM_ROWS)
        synchronized(lock) {
            val n = song.size
            if (s == 0 && songMode && n > 0) {
                if (songFresh) {
                    songPos = 0; songRep = 0; songFresh = false
                } else {
                    songRep++
                    if (songRep >= song[songPos % n][1]) { songPos = (songPos + 1) % n; songRep = 0 }
                }
                songPos %= n
                current = song[songPos][0]
                queued = -1
                rev++
            } else if (s == 0 && queued >= 0) {
                current = queued
                queued = -1
                rev++
            }
            step = s
            val pat = patterns[current]
            for (r in 0 until DM_ROWS) {
                val v = pat[r][s]
                if (v != 0) { hits.add(DM_NOTES[r]); vels.add(if (v == 2) VEL_ACCENT else VEL_NORMAL) }
            }
        }
        for (i in hits.indices) sampler.trigger(hits[i], vels[i], gainFor(hits[i]))
    }

    companion object {
        fun rowOf(note: Int): Int {
            val i = DM_NOTES.indexOf(note)
            if (i >= 0) return i
            val alias = Sampler.ALIASES[note] ?: if (note == 70) 75 else return -1
            return DM_NOTES.indexOf(if (note == 70) 75 else alias)
        }
    }
}
