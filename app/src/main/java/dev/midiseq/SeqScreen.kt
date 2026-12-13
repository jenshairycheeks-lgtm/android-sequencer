package dev.midiseq

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/**
 * The T5 sequencer's screen (src/main.cpp), on Android, in colour, with a modern flat look.
 * Laid out on the T5's 960 x 540 canvas and scaled to fit; extra room goes to the grid.
 * Same screens and gestures as the T5:
 *  - EDIT: 8 tracks x 16 steps. Tap a label = mute, hold = track settings. Tap a step = open its editor.
 *  - CLIPS: 8 x 8 clip launcher. Tap = queue / stop, hold = edit that clip. Scene row launches columns.
 *  - Piano roll (melodic tracks) and drum editor (drum tracks).
 */
@SuppressLint("ViewConstructor")
class SeqScreen(
    context: Context,
    private val song: Song,
    private val seq: Sequencer,
    private val midiName: () -> String?,
    private val onChooseDevice: () -> Unit,
    private val machinePage: MachinePage,
) : View(context) {

    private enum class Mode { EDIT, CLIPS, ROLL, DRUM, MACHINE }   // DRUM = T5 drum editor, MACHINE = the Drum app

    // ---- layout, in T5 pixels ----
    private var scale = 1f
    private var W = 960f
    private var H = 540f
    private val TOP_H = 70f
    private val LABEL_W = 128f
    private val PH_H = 38f
    private var cellW = 52f
    private var cellH = 54f
    private var phY = 502f
    private var clipW = 104f

    // ---- top bar ----
    private val btnPlay = RectF(10f, 10f, 110f, 60f)
    private val btnRec = RectF(120f, 10f, 220f, 60f)
    private val btnMinus = RectF(230f, 10f, 280f, 60f)
    private val btnPlus = RectF(420f, 10f, 470f, 60f)
    private val info = RectF(480f, 10f, 620f, 60f)
    private val tabs = RectF(600f, 10f, 780f, 60f)                 // EDIT | CLIPS | DRUM
    private val btnClear = RectF(790f, 10f, 950f, 60f)

    // ---- state ----
    private var mode = Mode.EDIT
    private var editTrack = -1                     // track whose settings panel is open, or -1
    private var rollTrack = 0
    private var rollClip = 0
    private var rollBase = 48                      // piano roll: pitch of the bottom row
    private var rollLenIdx = 0
    private var drumRow = 0
    private var clearArmedAt = 0L                  // CLEAR needs a second tap within 3 s
    private var message = ""                       // short note in the info box
    private var messageUntil = 0L

    // ---- colours ----
    private val bg = Color.WHITE
    private val ink = Color.rgb(28, 28, 30)        // text
    private val inkSoft = Color.rgb(120, 120, 128) // secondary text
    private val surface = Color.rgb(238, 238, 241) // buttons, cards, empty steps
    private val surfaceAlt = Color.rgb(222, 222, 227) // every other beat group
    private val divider = Color.rgb(214, 214, 220)
    private val dark = Color.rgb(48, 48, 52)
    private val playGreen = Color.rgb(46, 160, 67)
    private val recRed = Color.rgb(229, 57, 53)
    private val waitAmber = Color.rgb(251, 140, 0)
    private val trackColors = intArrayOf(
        Color.rgb(229, 57, 53),    // DRUMS   red
        Color.rgb(251, 140, 0),    // PART 1  orange
        Color.rgb(253, 190, 0),    // PART 2  amber
        Color.rgb(67, 160, 71),    // PART 3  green
        Color.rgb(0, 150, 136),    // PART 4  teal
        Color.rgb(30, 136, 229),   // TRACK 6 blue
        Color.rgb(126, 87, 194),   // TRACK 7 purple
        Color.rgb(236, 64, 122),   // TRACK 8 pink
    )

    /** A lighter version of a colour (mixed with white). */
    private fun tint(c: Int, amount: Float): Int = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * (1 - amount)).toInt(),
        (Color.green(c) + (255 - Color.green(c)) * (1 - amount)).toInt(),
        (Color.blue(c) + (255 - Color.blue(c)) * (1 - amount)).toInt(),
    )

    private val fill = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }
    private val stroke = Paint().apply { style = Paint.Style.STROKE; isAntiAlias = true }
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val bold = Typeface.create("sans-serif", Typeface.BOLD)
    private val text = Paint().apply { isAntiAlias = true; typeface = medium }
    private val path = Path()
    private val tmp = RectF()

    // ---- what's on screen, so we only redraw when something changed (e-ink) ----
    private var shownKey = ""
    private var shownStep = -1
    private var lastDraw = 0L

    // ---- touch ----
    private val uiHandler = Handler(Looper.getMainLooper())
    private var downX = 0f
    private var downY = 0f
    private var holdFired = false
    private val holdRunnable = Runnable { onHold() }

    // =====================================================================
    // Layout
    // =====================================================================

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        scale = minOf(w / 960f, h / 540f)
        W = w / scale
        H = h / scale
        cellW = (W - LABEL_W) / STEPS
        cellH = (H - TOP_H - PH_H) / TRACKS
        phY = TOP_H + TRACKS * cellH
        clipW = (W - LABEL_W) / CLIPS
        // Right-hand buttons stay at the right edge; the info box takes the room in between
        btnClear.set(W - 170f, 10f, W - 10f, 60f)
        tabs.set(maxOf(600f, W - 380f), 10f, W - 180f, 60f)
        info.set(480f, 10f, tabs.left - 10f, 60f)
        machinePage.layout(W, H)
    }

    // =====================================================================
    // Called by the activity a few times a second
    // =====================================================================

    fun sync() {
        if (message.isNotEmpty() && SystemClock.uptimeMillis() > messageUntil) message = ""
        if (clearArmedAt != 0L && SystemClock.uptimeMillis() - clearArmedAt > 3000) clearArmedAt = 0L

        val key = stateKey()
        val now = SystemClock.uptimeMillis()
        val showPh = editTrack < 0 && seq.playing &&
            (mode == Mode.EDIT || (mode == Mode.MACHINE && machinePage.showsPlayhead()))
        // The playhead is low priority: at most every ~400 ms, skipping steps (like the T5)
        val phDue = (showPh && seq.currentStep != shownStep && now - lastDraw > 400) || (!showPh && shownStep != -1)
        if (key != shownKey || phDue) invalidate()
    }

    private fun stateKey(): String {
        val b = StringBuilder()
        b.append(mode).append(editTrack).append(seq.playing).append(seq.recording).append(seq.countIn)
        b.append(song.edits).append(seq.recorded).append(seq.barChanges).append(song.bpm)
        b.append(seq.lastInNote).append(seq.lastInChannel).append(seq.inCount).append(midiName())
        b.append(machinePage.key())
        b.append(message).append(clearArmedAt != 0L).append(rollBase).append(rollLenIdx).append(drumRow)
        for (tr in song.tracks) {
            b.append(tr.activeClip).append(tr.clipOn).append(tr.queued).append(tr.muted).append(tr.armed)
            b.append(tr.channel).append(tr.inChannel).append(tr.volume).append(tr.note).append(tr.type).append(tr.builtIn)
        }
        return b.toString()
    }

    fun flash(msg: String) {
        message = msg
        messageUntil = SystemClock.uptimeMillis() + 2500
        invalidate()
    }

    // =====================================================================
    // Drawing
    // =====================================================================

    override fun onDraw(canvas: Canvas) {
        shownKey = stateKey()
        lastDraw = SystemClock.uptimeMillis()
        canvas.drawColor(bg)
        canvas.save()
        canvas.scale(scale, scale)

        drawTop(canvas)
        if (editTrack >= 0) drawPanel(canvas)
        else when (mode) {
            Mode.EDIT -> drawGrid(canvas)
            Mode.CLIPS -> drawLauncher(canvas)
            Mode.ROLL -> drawRoll(canvas)
            Mode.DRUM -> drawDrumEditor(canvas)
            Mode.MACHINE -> machinePage.draw(canvas)
        }
        drawStrip(canvas)
        canvas.restore()
    }

    // ---- primitives ----

    private fun rr(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int, radius: Float = 8f) {
        fill.color = color
        tmp.set(l, t, r, b)
        c.drawRoundRect(tmp, radius, radius, fill)
    }

    private fun rrOutline(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int, width: Float, radius: Float = 8f) {
        stroke.color = color
        stroke.strokeWidth = width
        tmp.set(l + width / 2, t + width / 2, r - width / 2, b - width / 2)
        c.drawRoundRect(tmp, radius, radius, stroke)
    }

    private fun label(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int = ink, face: Typeface = medium) {
        text.textSize = size
        text.color = color
        text.typeface = face
        c.drawText(s, x, y, text)
    }

    private fun centred(c: Canvas, s: String, r: RectF, size: Float, color: Int, face: Typeface = medium) {
        text.textSize = size
        text.color = color
        text.typeface = face
        val tw = text.measureText(s)
        val fm = text.fontMetrics
        c.drawText(s, r.centerX() - tw / 2, r.centerY() - (fm.ascent + fm.descent) / 2, text)
    }

    private fun fit(s: String, width: Float, size: Float): String {
        text.textSize = size
        var out = s
        while (out.length > 1 && text.measureText(out) > width) out = out.dropLast(1)
        return out
    }

    /** A flat rounded button. [color] fills it; light fills get dark text, colours get white text. */
    private fun button(c: Canvas, r: RectF, s: String, color: Int = surface, size: Float = 20f) {
        rr(c, r.left, r.top, r.right, r.bottom, color, 12f)
        centred(c, s, r, size, if (color == surface) ink else Color.WHITE)
    }

    private fun playIcon(c: Canvas, r: RectF, color: Int) {
        val s = r.height() * 0.38f
        path.reset()
        path.moveTo(r.centerX() - s * 0.55f, r.centerY() - s * 0.65f)
        path.lineTo(r.centerX() + s * 0.65f, r.centerY())
        path.lineTo(r.centerX() - s * 0.55f, r.centerY() + s * 0.65f)
        path.close()
        fill.color = color
        c.drawPath(path, fill)
    }

    private fun stopIcon(c: Canvas, r: RectF, color: Int) {
        val s = r.height() * 0.22f
        rr(c, r.centerX() - s, r.centerY() - s, r.centerX() + s, r.centerY() + s, color, 3f)
    }

    private fun recIcon(c: Canvas, r: RectF, color: Int) {
        fill.color = color
        c.drawCircle(r.centerX(), r.centerY(), r.height() * 0.2f, fill)
    }

    // ---- top bar ----

    private fun drawTop(c: Canvas) {
        // Transport
        if (seq.playing) {
            rr(c, btnPlay.left, btnPlay.top, btnPlay.right, btnPlay.bottom, playGreen, 12f)
            stopIcon(c, btnPlay, Color.WHITE)
        } else {
            rr(c, btnPlay.left, btnPlay.top, btnPlay.right, btnPlay.bottom, surface, 12f)
            playIcon(c, btnPlay, ink)
        }
        when {
            seq.countIn -> button(c, btnRec, "WAIT", waitAmber, 18f)
            seq.recording -> {
                rr(c, btnRec.left, btnRec.top, btnRec.right, btnRec.bottom, recRed, 12f)
                recIcon(c, btnRec, Color.WHITE)
            }
            else -> {
                rr(c, btnRec.left, btnRec.top, btnRec.right, btnRec.bottom, surface, 12f)
                recIcon(c, btnRec, recRed)
            }
        }

        // Tempo
        button(c, btnMinus, "–", size = 26f)
        button(c, btnPlus, "+", size = 26f)
        centred(c, "${song.bpm}", RectF(btnMinus.right, 8f, btnPlus.left, 44f), 30f, ink, bold)
        centred(c, "BPM", RectF(btnMinus.right, 42f, btnPlus.left, 60f), 13f, inkSoft)

        // Info: MIDI device (tap to choose) and the last note in
        val name = midiName()
        rr(c, info.left, info.top, info.right, info.bottom, surface, 12f)
        fill.color = if (name == null) recRed else playGreen
        c.drawCircle(info.left + 14f, info.top + 17f, 5f, fill)
        val line1 = when {
            message.isNotEmpty() -> message
            name == null -> "No MIDI device"
            else -> name
        }
        label(c, fit(line1, info.width() - 34f, 16f), info.left + 26f, info.top + 22f, 16f,
            if (message.isNotEmpty() || name == null) recRed else ink)
        val line2 = if (seq.lastInNote >= 0) "In  ${MidiText.noteName(seq.lastInNote)} · ch ${seq.lastInChannel}" else "In  –"
        label(c, line2, info.left + 26f, info.top + 42f, 15f, inkSoft)

        // Tabs: EDIT (with the piano roll and drum editor) | CLIPS | DRUM (the drum machine)
        rr(c, tabs.left, tabs.top, tabs.right, tabs.bottom, surface, 12f)
        val tabNames = arrayOf("EDIT", "CLIPS", "DRUM")
        val active = when (mode) {
            Mode.CLIPS -> 1
            Mode.MACHINE -> 2
            else -> 0
        }
        for (i in 0..2) {
            val r = tabRect(i)
            if (i == active) rr(c, r.left + 3, r.top + 3, r.right - 3, r.bottom - 3, dark, 10f)
            val name = if (i == 0 && (mode == Mode.ROLL || mode == Mode.DRUM)) "‹ EDIT" else tabNames[i]
            centred(c, name, r, 15f, if (i == active) Color.WHITE else ink, bold)
        }
        if (mode != Mode.CLIPS) {
            if (clearArmedAt != 0L) button(c, btnClear, "SURE?", recRed) else button(c, btnClear, "CLEAR")
        }
        fill.color = divider
        c.drawRect(0f, TOP_H - 1f, W, TOP_H, fill)
    }

    // ---- track labels (EDIT and CLIPS) ----

    private fun drawLabel(c: Canvas, t: Int) {
        val tr = song.tracks[t]
        val y = TOP_H + t * cellH
        val col = trackColors[t]
        val m = tr.muted
        val l = 6f
        val r = LABEL_W - 6f
        val top = y + 3f
        val bottom = y + cellH - 3f
        rr(c, l, top, r, bottom, if (m) dark else surface, 10f)
        rr(c, l + 5, top + 6, l + 10, bottom - 6, if (m) inkSoft else col, 3f)      // colour bar
        label(c, fit(tr.name, r - l - 44f, 16f), l + 18, y + cellH * 0.44f, 16f, if (m) Color.WHITE else ink, bold)
        val kind = if (tr.type == TRACK_MELODIC) "MEL" else if (tr.usesBuiltIn) "KIT" else "KIT·MIDI"
        val sub = if (m) "MUTED" else "ch ${tr.channel} · $kind"
        label(c, sub, l + 18, y + cellH * 0.80f, 13f, if (m) Color.LTGRAY else inkSoft)

        // Clip chip: filled = track playing, outline = stopped
        val bx = r - 28f
        val by = top + 6f
        val chip = RectF(bx, by, bx + 22, by + 22)
        if (tr.clipOn) {
            rr(c, chip.left, chip.top, chip.right, chip.bottom, if (m) inkSoft else col, 6f)
            centred(c, "${tr.activeClip + 1}", chip, 14f, Color.WHITE, bold)
        } else {
            rrOutline(c, chip.left, chip.top, chip.right, chip.bottom, if (m) Color.LTGRAY else inkSoft, 2f, 6f)
            centred(c, "${tr.activeClip + 1}", chip, 14f, if (m) Color.LTGRAY else inkSoft, bold)
        }
        if (tr.armed) {                                                    // armed for recording
            fill.color = recRed
            c.drawCircle(chip.centerX(), bottom - 14f, 8f, fill)
        }
    }

    private fun tabRect(i: Int): RectF {
        val w = tabs.width() / 3
        return RectF(tabs.left + i * w, tabs.top, tabs.left + (i + 1) * w, tabs.bottom)
    }

    private fun stepColor(s: Int) = if ((s / 4) % 2 == 0) surface else surfaceAlt

    // ---- EDIT: 8 tracks x 16 steps ----

    private fun drawGrid(c: Canvas) {
        for (t in 0 until TRACKS) {
            drawLabel(c, t)
            val tr = song.tracks[t]
            val notes = song.snapshot(t, tr.activeClip)
            val y = TOP_H + t * cellH
            val col = if (tr.muted) inkSoft else trackColors[t]
            for (s in 0 until STEPS) {
                val x = LABEL_W + s * cellW
                when (stepState(notes, s)) {
                    STEP_START -> rr(c, x + 3, y + 3, x + cellW - 3, y + cellH - 3, col, 8f)
                    STEP_HELD -> {
                        rr(c, x + 3, y + 3, x + cellW - 3, y + cellH - 3, stepColor(s), 8f)
                        rr(c, x, y + cellH / 2 - 5, x + cellW - 3, y + cellH / 2 + 5, tint(col, 0.55f), 4f)
                    }
                    else -> rr(c, x + 3, y + 3, x + cellW - 3, y + cellH - 3, stepColor(s), 8f)
                }
            }
        }
    }

    // ---- CLIPS: launcher ----

    private fun drawLauncher(c: Canvas) {
        for (t in 0 until TRACKS) {
            drawLabel(c, t)
            val tr = song.tracks[t]
            val y = TOP_H + t * cellH
            val col = trackColors[t]
            for (cl in 0 until CLIPS) {
                val x = LABEL_W + cl * clipW
                val l = x + 4
                val top = y + 4
                val r = x + clipW - 4
                val b = y + cellH - 4
                val playingHere = tr.activeClip == cl && tr.clipOn
                rr(c, l, top, r, b, if (playingHere) tint(col, 0.22f) else surface, 10f)
                if (playingHere) rrOutline(c, l, top, r, b, col, 3f, 10f)
                // Waiting for the next bar: filled dot = will start, ring = will stop
                if (tr.queued == cl) {
                    fill.color = waitAmber
                    c.drawCircle(r - 12, top + 12, 6f, fill)
                } else if (tr.queued == QUEUE_STOP && tr.activeClip == cl) {
                    stroke.color = waitAmber
                    stroke.strokeWidth = 3f
                    c.drawCircle(r - 12, top + 12, 5f, stroke)
                }
                val notes = song.snapshot(t, cl)
                if (notes.isNotEmpty()) {                                   // preview: a bar per step that's on
                    val px = l + 8
                    val bw = (r - l - 16) / STEPS
                    val pTop = top + (b - top) * 0.38f
                    val pBottom = b - 8
                    for (s in 0 until STEPS) {
                        val bx = px + s * bw
                        if (stepState(notes, s) == STEP_START) rr(c, bx + 0.5f, pTop, bx + bw - 0.5f, pBottom, col, 1.5f)
                        else rr(c, bx + 0.5f, pBottom - 2, bx + bw - 0.5f, pBottom, divider, 1f)
                    }
                } else {
                    centred(c, "${cl + 1}", RectF(l, top, r, b), 14f, divider)
                }
            }
        }
    }

    // ---- Piano roll: one octave, notes as bars ----

    private val rollRows = 12
    private val rollLengths = intArrayOf(1, 2, 4, 8, 16)
    private fun rollRowH() = (phY - TOP_H) / rollRows
    private fun rollRowY(row: Int) = TOP_H + (rollRows - 1 - row) * rollRowH()     // row 0 = bottom

    private fun drawRoll(c: Canvas) {
        val col = trackColors[rollTrack]
        val rh = rollRowH()
        // Beat groups shaded, like the step grid
        for (s in 0 until STEPS step 4) {
            if ((s / 4) % 2 == 1) {
                fill.color = Color.rgb(246, 246, 248)
                c.drawRect(LABEL_W + s * cellW, TOP_H, LABEL_W + (s + 4) * cellW, phY, fill)
            }
        }
        for (row in 0 until rollRows) {
            val pitch = rollBase + row
            val y = rollRowY(row)
            val blackKey = isBlackKey(pitch)
            rr(c, 6f, y + 2, LABEL_W - 6, y + rh - 2, if (blackKey) dark else surface, 6f)
            label(c, MidiText.noteName(pitch), 16f, y + rh / 2 + 6, 15f, if (blackKey) Color.WHITE else ink,
                if (pitch % 12 == 0) bold else medium)
            if (blackKey) {
                fill.color = Color.argb(40, 0, 0, 0)
                c.drawRect(LABEL_W, y, W, y + rh, fill)
            }
            fill.color = divider
            c.drawRect(LABEL_W, y + rh - 1, W, y + rh, fill)                 // row line
        }
        for (s in 0..STEPS) {                                                // step lines, darker on beats
            val x = LABEL_W + s * cellW
            fill.color = if (s % 4 == 0) Color.rgb(170, 170, 178) else divider
            c.drawRect(x - 0.5f, TOP_H, x + 0.5f, phY, fill)
        }
        for (n in song.snapshot(rollTrack, rollClip)) {
            val row = n.pitch - rollBase
            if (row !in 0 until rollRows) continue
            val x0 = LABEL_W + n.start * cellW / TICKS_PER_STEP
            val x1 = minOf(W - 2, LABEL_W + (n.start + n.length) * cellW / TICKS_PER_STEP)
            val y = rollRowY(row)
            rr(c, x0 + 2, y + 4, x0 + 2 + maxOf(10f, x1 - x0 - 3), y + rh - 4, col, 6f)
        }
    }

    // Bottom strip buttons (piano roll / drum editor)
    private fun stripBtn(l: Float, r: Float) = RectF(l, phY + 4, r, phY + 34)
    private val btnOctDown get() = stripBtn(140f, 250f)
    private val btnOctUp get() = stripBtn(260f, 370f)
    private val btnLen get() = stripBtn(390f, 540f)
    private val btnSoundDown get() = stripBtn(140f, 270f)
    private val btnSoundUp get() = stripBtn(280f, 410f)

    private fun isBlackKey(p: Int) = (p % 12) in intArrayOf(1, 3, 6, 8, 10)

    // ---- Drum editor: 8 kit sounds x 16 steps ----

    private fun drawDrumEditor(c: Canvas) {
        val tr = song.tracks[rollTrack]
        val col = trackColors[rollTrack]
        val notes = song.snapshot(rollTrack, rollClip)
        for (r in 0 until KIT_SIZE) {
            val y = TOP_H + r * cellH
            val pitch = tr.kit[r]
            val sel = r == drumRow
            rr(c, 6f, y + 3, LABEL_W - 6, y + cellH - 3, if (sel) col else surface, 10f)
            label(c, fit(drumName(pitch), LABEL_W - 30f, 16f), 18f, y + cellH * 0.44f, 16f,
                if (sel) Color.WHITE else ink, bold)
            label(c, MidiText.noteName(pitch), 18f, y + cellH * 0.80f, 13f, if (sel) Color.WHITE else inkSoft)
            for (s in 0 until STEPS) {
                val x = LABEL_W + s * cellW
                val from = s * TICKS_PER_STEP
                val hit = notes.any { it.pitch == pitch && it.start >= from && it.start < from + TICKS_PER_STEP }
                rr(c, x + 3, y + 3, x + cellW - 3, y + cellH - 3, if (hit) col else stepColor(s), 8f)
            }
        }
    }

    // ---- bottom strip: playhead / scene row / editor controls ----

    private fun drawStrip(c: Canvas) {
        if (editTrack >= 0) return
        when (mode) {
            Mode.EDIT -> {
                if (seq.playing) {
                    val s = seq.currentStep
                    shownStep = s
                    rr(c, LABEL_W + s * cellW + 4, phY + 12, LABEL_W + (s + 1) * cellW - 4, phY + 24,
                        if (seq.recording) recRed else ink, 6f)
                } else {
                    shownStep = -1
                }
                // beat numbers under the grid
                for (s in 0 until STEPS step 4) {
                    label(c, "${s / 4 + 1}", LABEL_W + s * cellW + 6, phY + 34, 11f, inkSoft)
                }
            }
            Mode.CLIPS -> {
                shownStep = -1
                label(c, "SCENES", 16f, phY + 25, 14f, inkSoft, bold)
                for (cl in 0 until CLIPS) {
                    val r = RectF(LABEL_W + cl * clipW + 4, phY + 4, LABEL_W + (cl + 1) * clipW - 4, H - 4)
                    button(c, r, "▶ ${cl + 1}", surface, 15f)
                }
            }
            Mode.ROLL -> {
                shownStep = -1
                button(c, btnOctDown, "OCT –", size = 15f)
                button(c, btnOctUp, "OCT +", size = 15f)
                button(c, btnLen, "LENGTH ${rollLengths[rollLenIdx]}", size = 15f)
                label(c, "${song.tracks[rollTrack].name} · clip ${rollClip + 1} · from ${MidiText.noteName(rollBase)}",
                    560f, phY + 25, 15f, inkSoft)
            }
            Mode.MACHINE -> shownStep = if (seq.playing) seq.currentStep else -1
            Mode.DRUM -> {
                shownStep = -1
                button(c, btnSoundDown, "SOUND –", size = 15f)
                button(c, btnSoundUp, "SOUND +", size = 15f)
                val tr = song.tracks[rollTrack]
                val src = if (tr.usesBuiltIn) "built-in kit" else "MIDI ch ${tr.channel}"
                label(c, "${tr.name} · clip ${rollClip + 1} · $src", 430f, phY + 25, 15f, inkSoft)
            }
        }
    }

    // ---- Track settings panel (hold a track label) ----

    private val panelX get() = (W - 960f) / 2                 // centred on wide screens
    private val rowMinus = 560f
    private val rowPlus = 780f
    private val rowH = 46f
    private val rowCh = 160f
    private val rowIn = 210f
    private val rowNote = 260f
    private val rowOct = 310f
    private val rowVol = 360f
    private fun pr(l: Float, t: Float, r: Float, b: Float) = RectF(panelX + l, t, panelX + r, b)
    private val btnType get() = pr(640f, 98f, 860f, 148f)
    private val btnSoundSrc get() = pr(rowMinus, rowNote, rowPlus + 80, rowNote + rowH)
    private val btnDone get() = pr(130f, 420f, 290f, 470f)
    private val btnTest get() = pr(300f, 420f, 450f, 470f)
    private val btnArm get() = pr(460f, 420f, 650f, 470f)
    private fun minusAt(y: Float) = pr(rowMinus, y, rowMinus + 80, y + rowH)
    private fun plusAt(y: Float) = pr(rowPlus, y, rowPlus + 80, y + rowH)

    private fun drawPanel(c: Canvas) {
        val t = editTrack
        val tr = song.tracks[t]
        val col = trackColors[t]
        val p = pr(100f, 86f, 880f, 486f)
        rr(c, p.left, p.top, p.right, p.bottom, Color.WHITE, 18f)
        rrOutline(c, p.left, p.top, p.right, p.bottom, divider, 2f, 18f)
        rr(c, p.left + 14, p.top + 16, p.left + 20, p.top + 60, col, 3f)
        label(c, "Track ${t + 1}", panelX + 130f, 112f, 15f, inkSoft)
        label(c, tr.name, panelX + 130f, 142f, 30f, ink, bold)
        button(c, btnType, if (tr.type == TRACK_MELODIC) "MELODY" else "DRUM KIT", tint(col, 0.9f), 18f)

        valueRow(c, rowCh, "MIDI channel", "${tr.channel}")
        valueRow(c, rowIn, "Record from", if (tr.inChannel == 0) "any" else "ch ${tr.inChannel}")
        if (tr.type == TRACK_MELODIC) {
            valueRow(c, rowNote, "Note", MidiText.noteName(tr.note))
            valueRow(c, rowOct, "Octave", "${tr.note / 12 - 1}")
        } else {
            label(c, "Sound", panelX + 130f, rowNote + 30, 20f)
            button(c, btnSoundSrc, if (tr.builtIn) "BUILT-IN 808 KIT" else "MIDI OUT (ch ${tr.channel})",
                if (tr.builtIn) col else surface, 17f)
            label(c, "Open a clip from EDIT to choose the 8 sounds", panelX + 130f, rowOct + 30, 15f, inkSoft)
        }
        valueRow(c, rowVol, "Volume", "${tr.volume}")

        button(c, btnDone, "DONE", ink)
        button(c, btnTest, "TEST")
        button(c, btnArm, if (tr.armed) "● ARMED" else "ARM REC", if (tr.armed) recRed else surface)
    }

    private fun valueRow(c: Canvas, y: Float, name: String, value: String) {
        label(c, name, panelX + 130f, y + 30, 20f)
        val pill = pr(rowMinus, y, rowPlus + 80, y + rowH)
        rr(c, pill.left, pill.top, pill.right, pill.bottom, surface, 23f)
        centred(c, "–", minusAt(y), 26f, ink)
        centred(c, "+", plusAt(y), 26f, ink)
        centred(c, value, pr(rowMinus + 80, y, rowPlus, y + rowH), 20f, ink, bold)
    }

    // =====================================================================
    // Touch
    // =====================================================================

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x / scale
        val y = e.y / scale
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x
                downY = y
                holdFired = false
                when {
                    editTrack >= 0 -> onPanelTap(x, y)
                    mode == Mode.MACHINE && machinePage.wantsHold(x, y) -> uiHandler.postDelayed(holdRunnable, 500)
                    onLabel(x, y) || onClipSlot(x, y) -> uiHandler.postDelayed(holdRunnable, 600)
                    else -> onTap(x, y)
                }
            }
            MotionEvent.ACTION_UP -> {
                uiHandler.removeCallbacks(holdRunnable)
                if (!holdFired && editTrack < 0) {
                    if (mode == Mode.MACHINE && machinePage.wantsHold(downX, downY)) {
                        machinePage.tap(downX, downY)              // a tap on the drum grid
                    } else if (onLabel(downX, downY)) {                       // tap a label: mute / unmute
                        val tr = song.tracks[trackAt(downY)]
                        tr.muted = !tr.muted
                        song.touch()
                    } else if (onClipSlot(downX, downY)) {             // tap a clip: queue / stop / cancel
                        seq.tapClip(trackAt(downY), clipAt(downX))
                        song.touch()
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> uiHandler.removeCallbacks(holdRunnable)
        }
        return true
    }

    private fun trackAt(y: Float) = ((y - TOP_H) / cellH).toInt().coerceIn(0, TRACKS - 1)
    private fun clipAt(x: Float) = ((x - LABEL_W) / clipW).toInt().coerceIn(0, CLIPS - 1)
    private fun onLabel(x: Float, y: Float) =
        editTrack < 0 && (mode == Mode.EDIT || mode == Mode.CLIPS) && x < LABEL_W && y >= TOP_H && y < phY
    private fun onClipSlot(x: Float, y: Float) =
        editTrack < 0 && mode == Mode.CLIPS && x >= LABEL_W && y >= TOP_H && y < phY

    /** Held a label (open the track's settings) or a clip (play it now and edit it). */
    private fun onHold() {
        holdFired = true
        if (mode == Mode.MACHINE && machinePage.wantsHold(downX, downY)) {
            machinePage.hold(downX, downY)                         // hold a drum step: accent
        } else if (onLabel(downX, downY)) {
            editTrack = trackAt(downY)
        } else if (onClipSlot(downX, downY)) {
            seq.selectClipNow(trackAt(downY), clipAt(downX))
            song.touch()
            mode = Mode.EDIT
        }
        invalidate()
    }

    private fun onTap(x: Float, y: Float) {
        if (y < TOP_H) { onTopTap(x, y); return }
        when (mode) {
            Mode.CLIPS -> if (y >= phY && x >= LABEL_W) seq.launchScene(clipAt(x))
            Mode.ROLL -> onRollTap(x, y)
            Mode.DRUM -> onDrumTap(x, y)
            Mode.MACHINE -> machinePage.tap(x, y)
            Mode.EDIT -> {
                if (y >= phY || x < LABEL_W) return
                val t = trackAt(y)
                if (song.tracks[t].type == TRACK_MELODIC) openRoll(t) else openDrum(t)
            }
        }
        invalidate()
    }

    private fun onTopTap(x: Float, y: Float) {
        when {
            btnPlay.contains(x, y) -> if (seq.playing) seq.stop() else seq.play()
            btnRec.contains(x, y) -> {
                if (seq.recording) seq.recordStop()
                else if (song.tracks.none { it.armed }) flash("ARM A TRACK")
                else seq.recordStart()
            }
            btnMinus.contains(x, y) -> { song.bpm = maxOf(40, song.bpm - 5); song.touch() }
            btnPlus.contains(x, y) -> { song.bpm = minOf(300, song.bpm + 5); song.touch() }
            info.contains(x, y) -> onChooseDevice()
            tabRect(0).contains(x, y) -> { mode = Mode.EDIT; clearArmedAt = 0L }
            tabRect(1).contains(x, y) -> { mode = Mode.CLIPS; clearArmedAt = 0L }
            tabRect(2).contains(x, y) -> { mode = Mode.MACHINE; clearArmedAt = 0L }
            btnClear.contains(x, y) && mode != Mode.CLIPS -> onClear()
        }
        invalidate()
    }

    /** CLEAR: EDIT clears every track's playing clip, the editors clear their clip. Tap twice. */
    private fun onClear() {
        if (clearArmedAt == 0L) {
            clearArmedAt = SystemClock.uptimeMillis()
            return
        }
        clearArmedAt = 0L
        if (mode == Mode.MACHINE) machinePage.clear()
        else if (mode == Mode.ROLL || mode == Mode.DRUM) song.clear(rollTrack, rollClip)
        else for (t in 0 until TRACKS) song.clear(t, song.tracks[t].activeClip)
    }

    // ---- piano roll ----

    private fun openRoll(t: Int) {
        rollTrack = t
        rollClip = song.tracks[t].activeClip
        val lowest = song.snapshot(t, rollClip).minOfOrNull { it.pitch } ?: song.tracks[t].note
        rollBase = minOf((minOf(lowest, song.tracks[t].note) / 12) * 12, 127 - rollRows)
        mode = Mode.ROLL
    }

    private fun onRollTap(x: Float, y: Float) {
        val tr = song.tracks[rollTrack]
        if (y >= phY) {
            when {
                btnOctDown.contains(x, y) && rollBase >= 12 -> rollBase -= 12
                btnOctUp.contains(x, y) && rollBase + 12 <= 127 - rollRows + 1 -> rollBase += 12
                btnLen.contains(x, y) -> rollLenIdx = (rollLenIdx + 1) % rollLengths.size
            }
            return
        }
        val row = rollRows - 1 - ((y - TOP_H) / rollRowH()).toInt()
        if (row !in 0 until rollRows) return
        val pitch = rollBase + row
        if (x < LABEL_W) { seq.preview(rollTrack, pitch); return }      // hear the note name
        val s = ((x - LABEL_W) / cellW).toInt()
        if (s !in 0 until STEPS) return
        val idx = song.findNote(rollTrack, rollClip, s, pitch)
        if (idx >= 0) {
            song.removeNote(rollTrack, rollClip, idx)
        } else {
            val len = rollLengths[rollLenIdx] * TICKS_PER_STEP - 1
            song.addNote(rollTrack, rollClip, Note(s * TICKS_PER_STEP, pitch, tr.velocity, len))
            seq.preview(rollTrack, pitch)
        }
    }

    // ---- drum editor ----

    private fun openDrum(t: Int) {
        rollTrack = t
        rollClip = song.tracks[t].activeClip
        if (drumRow >= KIT_SIZE) drumRow = 0
        mode = Mode.DRUM
    }

    private fun onDrumTap(x: Float, y: Float) {
        val tr = song.tracks[rollTrack]
        if (y >= phY) {                                // change the chosen row's sound
            val d = if (btnSoundDown.contains(x, y)) -1 else if (btnSoundUp.contains(x, y)) 1 else 0
            if (d == 0) return
            var n = tr.kit[drumRow] + d
            while (n in 0..127 && (0 until KIT_SIZE).any { it != drumRow && tr.kit[it] == n }) n += d
            if (n !in 0..127 || !song.kitSetSound(rollTrack, drumRow, n)) return
            seq.preview(rollTrack, n)
            return
        }
        val r = ((y - TOP_H) / cellH).toInt()
        if (r !in 0 until KIT_SIZE) return
        if (x < LABEL_W) {                             // drum name: choose this row and hear it
            drumRow = r
            seq.preview(rollTrack, tr.kit[r])
            return
        }
        val s = ((x - LABEL_W) / cellW).toInt()
        if (s !in 0 until STEPS) return
        song.toggleHit(rollTrack, rollClip, s, tr.kit[r])
    }

    // ---- settings panel ----

    private fun onPanelTap(x: Float, y: Float) {
        val t = editTrack
        val tr = song.tracks[t]
        if (y < TOP_H) {                               // PLAY and REC still work
            if (btnPlay.contains(x, y)) { if (seq.playing) seq.stop() else seq.play() }
            else if (btnRec.contains(x, y)) {
                if (seq.recording) seq.recordStop()
                else if (song.tracks.none { it.armed }) flash("ARM A TRACK")
                else seq.recordStart()
            }
            invalidate()
            return
        }
        when {
            btnDone.contains(x, y) -> editTrack = -1
            btnTest.contains(x, y) -> seq.preview(t, if (tr.type == TRACK_DRUM) tr.kit[0] else tr.note)
            btnArm.contains(x, y) -> tr.armed = !tr.armed
            btnType.contains(x, y) -> song.setType(t, if (tr.type == TRACK_MELODIC) TRACK_DRUM else TRACK_MELODIC)
            tr.type == TRACK_DRUM && btnSoundSrc.contains(x, y) -> {
                tr.builtIn = !tr.builtIn
                seq.resendVolumes()
                seq.preview(t, tr.kit[0])
            }
            minusAt(rowCh).contains(x, y) || plusAt(rowCh).contains(x, y) -> {
                val ch = tr.channel + if (plusAt(rowCh).contains(x, y)) 1 else -1
                tr.channel = if (ch < 1) 16 else if (ch > 16) 1 else ch
                seq.resendVolumes()
                seq.preview(t, if (tr.type == TRACK_DRUM) tr.kit[0] else tr.note)
            }
            minusAt(rowIn).contains(x, y) || plusAt(rowIn).contains(x, y) -> {
                val ch = tr.inChannel + if (plusAt(rowIn).contains(x, y)) 1 else -1     // 0 = ANY, then 1-16
                tr.inChannel = if (ch < 0) 16 else if (ch > 16) 0 else ch
            }
            minusAt(rowVol).contains(x, y) || plusAt(rowVol).contains(x, y) -> {
                tr.volume = (tr.volume + if (plusAt(rowVol).contains(x, y)) 5 else -5).coerceIn(0, 127)
                seq.resendVolumes()                    // sent to the synth straight away
            }
            tr.type == TRACK_MELODIC && (minusAt(rowNote).contains(x, y) || plusAt(rowNote).contains(x, y)) -> {
                tr.note = (tr.note + if (plusAt(rowNote).contains(x, y)) 1 else -1).coerceIn(0, 127)
                seq.preview(t, tr.note)
            }
            tr.type == TRACK_MELODIC && (minusAt(rowOct).contains(x, y) || plusAt(rowOct).contains(x, y)) -> {
                tr.note = (tr.note + if (plusAt(rowOct).contains(x, y)) 12 else -12).coerceIn(0, 127)
                seq.preview(t, tr.note)
            }
            else -> return
        }
        song.touch()
        invalidate()
    }
}
