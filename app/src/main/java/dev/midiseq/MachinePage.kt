package dev.midiseq

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF

/**
 * The DRUM tab: the Drum app's screens (drum.py Editor, SongPage, MixerPage) as touch pages.
 *  - Grid: 12 drums x 16 steps. Tap = on / off, hold (or ACCENT mode) = accent. Tap a drum name to hear it.
 *  - Patterns 1-16 along the bottom: tap to choose (while playing it switches at the next bar).
 *  - SONG: the chain of patterns with repeats; SONG MODE plays it.
 *  - MIXER: sound output, kit, master and a level per drum (100 = normal).
 */
class MachinePage(
    private val machine: DrumMachine,
    private val sampler: Sampler,
    private val seq: Sequencer,
    private val ui: Ui,
    private val flash: (String) -> Unit,
) {
    private val TOP = 70f
    private val PH = 38f
    private val LABEL_W = 128f
    private var W = 960f
    private var H = 540f
    private var rowH = 36f
    private var cellW = 52f
    private var strip1Y = 502f
    private var strip2Y = 540f

    private var overlay = 0              // 0 = grid, 1 = song, 2 = mixer
    private var accentMode = false
    private var songTop = 0

    fun layout(w: Float, h: Float) {
        W = w
        H = h
        rowH = (H - TOP - 2 * PH) / DM_ROWS
        cellW = (W - LABEL_W) / STEPS
        strip1Y = TOP + DM_ROWS * rowH
        strip2Y = strip1Y + PH
    }

    /** Changes that need a redraw. */
    fun key(): String = "$overlay$accentMode$songTop${machine.rev}${machine.current}${machine.queued}" +
        "${machine.songMode}${machine.songPos}${sampler.outputLabel()}${sampler.kitName}"

    /** The playhead column is shown when the grid is open. */
    fun showsPlayhead() = overlay == 0

    // =================================================================== drawing

    fun draw(c: Canvas) {
        when (overlay) {
            1 -> drawSong(c)
            2 -> drawMixer(c)
            else -> drawGrid(c)
        }
    }

    private fun stepColor(s: Int) = if ((s / 4) % 2 == 0) ui.surface else ui.surfaceAlt

    private fun drawGrid(c: Canvas) {
        val pat = synchronized(machine.lock) { Array(DM_ROWS) { machine.patterns[machine.current][it].copyOf() } }
        for (r in 0 until DM_ROWS) {
            val y = TOP + r * rowH
            val col = DM_COLORS[r]
            ui.rr(c, 6f, y + 2, LABEL_W - 6, y + rowH - 2, ui.surface, 8f)
            ui.rr(c, 11f, y + 6, 16f, y + rowH - 6, col, 3f)
            ui.label(c, DM_NAMES[r], 24f, y + rowH / 2 + 5, 14f, ui.ink, ui.bold)
            for (s in 0 until STEPS) {
                val x = LABEL_W + s * cellW
                val v = pat[r][s]
                val fillColor = when (v) {
                    0 -> stepColor(s)
                    1 -> ui.tint(col, 0.55f)
                    else -> col
                }
                ui.rr(c, x + 2, y + 2, x + cellW - 2, y + rowH - 2, fillColor, 6f)
                if (v == 2) ui.dot(c, x + cellW / 2, y + rowH / 2, 4f, Color.WHITE)
            }
        }
        // Playhead under the grid
        val st = machine.step
        if (seq.playing && st >= 0) {
            val x = LABEL_W + st * cellW
            ui.rr(c, x + 4, strip1Y - 1, x + cellW - 4, strip1Y + 3, if (seq.recording) ui.recRed else ui.ink, 2f)
        }

        // Strip 1: patterns 1-16
        val songOn = machine.songMode
        val title = if (songOn && machine.song.isNotEmpty()) "SONG ${machine.songPos + 1}/${machine.song.size}" else "PATTERN"
        ui.label(c, title, 12f, strip1Y + 24, 14f, if (songOn) ui.playGreen else ui.inkSoft, ui.bold)
        for (p in 0 until DM_PATTERNS) {
            val r = patternRect(p)
            val color = when {
                p == machine.current -> if (songOn) ui.playGreen else ui.dark
                p == machine.queued -> ui.waitAmber
                machine.hasNotes(p) -> ui.surfaceAlt
                else -> ui.surface
            }
            ui.button(c, r, "${p + 1}", color, 15f)
        }

        // Strip 2: pages and pattern tools
        ui.label(c, ui.fit("KIT ${sampler.kitName}", LABEL_W - 16, 13f), 12f, strip2Y + 24, 13f, ui.inkSoft, ui.bold)
        val labels = arrayOf(
            "SONG ›", "MIXER ›", if (accentMode) "ACCENT ●" else "ACCENT", "COPY", "PASTE",
            if (songOn) "SONG MODE ON" else "SONG MODE OFF",
        )
        for (i in labels.indices) {
            val color = when {
                i == 2 && accentMode -> ui.recRed
                i == 5 && songOn -> ui.playGreen
                else -> ui.surface
            }
            ui.button(c, toolRect(i), labels[i], color, 14f)
        }
    }

    private fun patternRect(p: Int): RectF {
        val x = LABEL_W + p * cellW
        return RectF(x + 2, strip1Y + 5, x + cellW - 2, strip1Y + PH - 3)
    }

    private fun toolRect(i: Int): RectF {
        val w = (W - LABEL_W) / 6
        val x = LABEL_W + i * w
        return RectF(x + 3, strip2Y + 3, x + w - 3, strip2Y + PH - 5)
    }

    // ---- SONG page ----

    private val songY0 get() = TOP + 64
    private val songRowH = 44f
    private val songVisible get() = maxOf(1, ((H - songY0 - 50) / songRowH).toInt())
    private val btnSongMode get() = RectF(W - 450, TOP + 12, W - 250, TOP + 52)
    private val btnAdd get() = RectF(W - 240, TOP + 12, W - 130, TOP + 52)
    private val btnDone get() = RectF(W - 120, TOP + 12, W - 12, TOP + 52)
    private val btnUp get() = RectF(W - 120, H - 44, W - 70, H - 6)
    private val btnDown get() = RectF(W - 62, H - 44, W - 12, H - 6)
    private fun songRowY(k: Int) = songY0 + k * songRowH
    private fun patMinus(y: Float) = RectF(60f, y + 3, 105f, y + songRowH - 5)
    private fun patPlus(y: Float) = RectF(215f, y + 3, 260f, y + songRowH - 5)
    private fun repMinus(y: Float) = RectF(275f, y + 3, 320f, y + songRowH - 5)
    private fun repPlus(y: Float) = RectF(400f, y + 3, 445f, y + songRowH - 5)
    private fun preview(y: Float) = RectF(460f, y + 4, W - 190, y + songRowH - 6)
    private fun dup(y: Float) = RectF(W - 180, y + 3, W - 100, y + songRowH - 5)
    private fun del(y: Float) = RectF(W - 92, y + 3, W - 12, y + songRowH - 5)

    private fun drawSong(c: Canvas) {
        val chain = synchronized(machine.lock) { machine.song.map { it.copyOf() } }
        ui.label(c, "Song", 20f, TOP + 42, 28f, ui.ink, ui.bold)
        ui.label(c, "${chain.size} patterns · ${machine.songBars()} bars", 110f, TOP + 40, 16f, ui.inkSoft)
        ui.button(c, btnSongMode, if (machine.songMode) "SONG MODE ON" else "SONG MODE OFF",
            if (machine.songMode) ui.playGreen else ui.surface, 15f)
        ui.button(c, btnAdd, "+ ADD", ui.surface, 15f)
        ui.button(c, btnDone, "DONE", ui.ink, 15f)

        if (chain.isEmpty()) {
            ui.centred(c, "No song yet. + ADD puts the pattern you're on into the chain.",
                RectF(0f, songY0, W, songY0 + 80), 17f, ui.inkSoft)
            return
        }
        songTop = songTop.coerceIn(0, maxOf(0, chain.size - songVisible))
        val playingAt = if (machine.songMode && seq.playing) machine.songPos else -1
        for (k in 0 until songVisible) {
            val i = songTop + k
            if (i >= chain.size) break
            val (p, reps) = chain[i].let { it[0] to it[1] }
            val y = songRowY(k)
            if (i == playingAt) ui.rr(c, 6f, y + 4, 12f, y + songRowH - 6, ui.playGreen, 3f)
            ui.label(c, "${i + 1}", 20f, y + 28, 16f, ui.inkSoft)
            ui.rr(c, 60f, y + 3, 260f, y + songRowH - 5, ui.surface, 20f)
            ui.centred(c, "–", patMinus(y), 22f, ui.ink)
            ui.centred(c, "Pattern ${p + 1}", RectF(105f, y, 215f, y + songRowH - 2), 15f, ui.ink, ui.bold)
            ui.centred(c, "+", patPlus(y), 22f, ui.ink)
            ui.rr(c, 275f, y + 3, 445f, y + songRowH - 5, ui.surface, 20f)
            ui.centred(c, "–", repMinus(y), 22f, ui.ink)
            ui.centred(c, "× $reps", RectF(320f, y, 400f, y + songRowH - 2), 15f, ui.ink, ui.bold)
            ui.centred(c, "+", repPlus(y), 22f, ui.ink)
            // Pattern preview: one block per step, in the colour of its first drum (tap to edit)
            val pv = preview(y)
            val bw = pv.width() / STEPS
            val pat = synchronized(machine.lock) { machine.patterns[p].map { it.copyOf() } }
            for (s in 0 until STEPS) {
                val hit = (0 until DM_ROWS).firstOrNull { pat[it][s] != 0 }
                ui.rr(c, pv.left + s * bw + 1, pv.top, pv.left + (s + 1) * bw - 1, pv.bottom,
                    if (hit != null) DM_COLORS[hit] else stepColor(s), 3f)
            }
            ui.button(c, dup(y), "COPY", ui.surface, 13f)
            ui.button(c, del(y), "DELETE", ui.surface, 13f)
        }
        if (chain.size > songVisible) {
            ui.label(c, "${songTop + 1}–${minOf(chain.size, songTop + songVisible)} of ${chain.size}", W - 260, H - 18, 14f, ui.inkSoft)
            ui.button(c, btnUp, "▲", ui.surface, 15f)
            ui.button(c, btnDown, "▼", ui.surface, 15f)
        }
        ui.label(c, "Tap a pattern's blocks to edit it", 20f, H - 18, 13f, ui.inkSoft)
    }

    // ---- MIXER page ----

    private val mixY0 get() = TOP + 64
    private val mixRowH = 42f
    private fun mixRow(i: Int): RectF = when {
        i < 3 -> RectF(12f, mixY0 + i * mixRowH, W - 12, mixY0 + (i + 1) * mixRowH)
        else -> {
            val k = i - 3
            val colW = (W - 36) / 2
            val x = 12 + (k / 6) * (colW + 12)
            val y = mixY0 + (3 + k % 6) * mixRowH
            RectF(x, y, x + colW, y + mixRowH)
        }
    }

    private fun drawMixer(c: Canvas) {
        ui.label(c, "Mixer", 20f, TOP + 42, 28f, ui.ink, ui.bold)
        ui.label(c, "100 is normal · saved with the song", 120f, TOP + 40, 16f, ui.inkSoft)
        ui.button(c, btnDone, "DONE", ui.ink, 15f)

        choiceRow(c, mixRow(0), "OUTPUT", sampler.outputLabel())
        choiceRow(c, mixRow(1), "KIT", sampler.kitName)
        levelRow(c, mixRow(2), "MASTER", ui.ink, machine.masterVol)
        for (r in 0 until DM_ROWS) levelRow(c, mixRow(3 + r), DM_NAMES[r], DM_COLORS[r], machine.rowVols[r])
    }

    private fun choiceRow(c: Canvas, r: RectF, name: String, value: String) {
        ui.label(c, name, r.left + 8, r.centerY() + 6, 16f, ui.ink, ui.bold)
        val pill = RectF(r.left + 130, r.top + 4, r.right, r.bottom - 4)
        ui.rr(c, pill, ui.surface, 18f)
        ui.centred(c, "‹   ${ui.fit(value, pill.width() - 80, 16f)}   ›", pill, 16f, ui.ink)
    }

    private fun barRect(r: RectF) = RectF(r.left + 110, r.top + 14, r.right - 150, r.bottom - 14)
    private fun lvMinus(r: RectF) = RectF(r.right - 96, r.top + 4, r.right - 52, r.bottom - 4)
    private fun lvPlus(r: RectF) = RectF(r.right - 46, r.top + 4, r.right - 2, r.bottom - 4)

    private fun levelRow(c: Canvas, r: RectF, name: String, color: Int, v: Int) {
        ui.dot(c, r.left + 10, r.centerY(), 5f, color)
        ui.label(c, ui.fit(name, 86f, 14f), r.left + 22, r.centerY() + 5, 14f, ui.ink, ui.bold)
        val b = barRect(r)
        ui.rr(c, b, ui.surface, 6f)
        ui.rr(c, b.left, b.top, b.left + b.width() * v / 127f, b.bottom, if (color == ui.ink) ui.dark else color, 6f)
        val mark = b.left + b.width() * 100 / 127f
        ui.rr(c, mark - 1, b.top - 4, mark + 1, b.bottom + 4, ui.inkSoft, 1f)       // the 100 mark
        ui.label(c, "$v", r.right - 140, r.centerY() + 5, 15f, ui.ink)
        ui.button(c, lvMinus(r), "–", ui.surface, 20f)
        ui.button(c, lvPlus(r), "+", ui.surface, 20f)
    }

    // =================================================================== touch

    /** A hold on the grid sets an accent. */
    fun wantsHold(x: Float, y: Float) = overlay == 0 && x >= LABEL_W && y >= TOP && y < strip1Y

    fun hold(x: Float, y: Float) {
        val r = ((y - TOP) / rowH).toInt().coerceIn(0, DM_ROWS - 1)
        val s = ((x - LABEL_W) / cellW).toInt().coerceIn(0, STEPS - 1)
        machine.accent(r, s)
    }

    fun tap(x: Float, y: Float) {
        when (overlay) {
            1 -> { tapSong(x, y); return }
            2 -> { tapMixer(x, y); return }
        }
        if (y < strip1Y) {
            val r = ((y - TOP) / rowH).toInt().coerceIn(0, DM_ROWS - 1)
            if (x < LABEL_W) { machine.hear(r); return }
            val s = ((x - LABEL_W) / cellW).toInt().coerceIn(0, STEPS - 1)
            if (accentMode) machine.accent(r, s) else machine.toggle(r, s)
            return
        }
        if (y < strip2Y) {
            for (p in 0 until DM_PATTERNS) if (patternRect(p).contains(x, y)) {
                if (machine.songMode) flash("SONG MODE IS ON")
                else machine.selectPattern(p, seq.playing)
                return
            }
            return
        }
        when {
            toolRect(0).contains(x, y) -> overlay = 1
            toolRect(1).contains(x, y) -> overlay = 2
            toolRect(2).contains(x, y) -> accentMode = !accentMode
            toolRect(3).contains(x, y) -> { machine.copyPattern(); flash("PATTERN ${machine.current + 1} COPIED") }
            toolRect(4).contains(x, y) -> if (machine.pastePattern()) flash("PASTED INTO ${machine.current + 1}") else flash("NOTHING COPIED YET")
            toolRect(5).contains(x, y) -> {
                if (machine.song.isEmpty()) flash("MAKE A SONG FIRST") else machine.changeSongMode(!machine.songMode)
            }
        }
    }

    /** CLEAR in the top bar on this tab: clears the pattern on screen. */
    fun clear() = machine.clearPattern()

    private fun tapSong(x: Float, y: Float) {
        when {
            btnDone.contains(x, y) -> { overlay = 0; return }
            btnAdd.contains(x, y) -> {
                if (machine.song.size >= DM_SONG_MAX) flash("THE CHAIN IS FULL")
                else { machine.songAdd(-1); songTop = maxOf(0, machine.song.size - songVisible) }
                return
            }
            btnSongMode.contains(x, y) -> {
                if (machine.song.isEmpty()) flash("ADD A PATTERN FIRST") else machine.changeSongMode(!machine.songMode)
                return
            }
            btnUp.contains(x, y) && machine.song.size > songVisible -> { songTop = maxOf(0, songTop - songVisible); return }
            btnDown.contains(x, y) && machine.song.size > songVisible -> { songTop += songVisible; return }
        }
        if (y < songY0) return
        val k = ((y - songY0) / songRowH).toInt()
        val i = songTop + k
        if (k >= songVisible || i >= machine.song.size) return
        val ry = songRowY(k)
        when {
            patMinus(ry).contains(x, y) -> machine.songChange(i, -1, 0)
            patPlus(ry).contains(x, y) -> machine.songChange(i, 1, 0)
            repMinus(ry).contains(x, y) -> machine.songChange(i, 0, -1)
            repPlus(ry).contains(x, y) -> machine.songChange(i, 0, 1)
            dup(ry).contains(x, y) -> if (machine.song.size >= DM_SONG_MAX) flash("THE CHAIN IS FULL") else machine.songAdd(i)
            del(ry).contains(x, y) -> machine.songRemove(i)
            preview(ry).contains(x, y) -> {
                if (machine.songMode && seq.playing) { flash("STOP OR LEAVE SONG MODE TO EDIT"); return }
                machine.current = machine.song[i][0]
                machine.queued = -1
                machine.touch()
                overlay = 0
            }
        }
    }

    private fun tapMixer(x: Float, y: Float) {
        if (btnDone.contains(x, y)) { overlay = 0; return }
        if (mixRow(0).contains(x, y)) {                           // OUTPUT: next choice
            val ch = sampler.outputChoices()
            val i = ch.indexOfFirst { it.first == sampler.wantedOutput }
            sampler.chooseOutput(ch[(i + 1) % ch.size].first)
            machine.touch()
            return
        }
        if (mixRow(1).contains(x, y)) {                           // KIT: next kit
            val kits = sampler.kits()
            if (kits.isNotEmpty()) {
                val i = kits.indexOf(sampler.kitName)
                sampler.loadKit(kits[(i + 1) % kits.size])
                machine.touch()
                machine.hear(0)
            }
            return
        }
        for (i in 2 until 3 + DM_ROWS) {
            val r = mixRow(i)
            if (!r.contains(x, y)) continue
            val row = i - 3                                       // -1 = master
            val now = if (row < 0) machine.masterVol else machine.rowVols[row]
            val b = barRect(r)
            val v = when {
                lvMinus(r).contains(x, y) -> now - 5
                lvPlus(r).contains(x, y) -> now + 5
                x >= b.left && x <= b.right -> ((x - b.left) / b.width() * 127).toInt()
                x < b.left -> {                                   // the name: hear it
                    if (row < 0) { machine.hear(0); machine.hear(1); machine.hear(4) } else machine.hear(row)
                    return
                }
                else -> return
            }.coerceIn(0, 127)
            if (row < 0) machine.masterVol = v else machine.rowVols[row] = v
            machine.touch()
            return
        }
    }
}
