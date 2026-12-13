package dev.midiseq

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/**
 * The T5 sequencer's screen (src/main.cpp), redrawn on Android in colour.
 * Everything is laid out on the T5's 960 x 540 canvas and scaled to fit; extra room on wider or
 * taller screens goes to the grid. Same screens and gestures as the T5:
 *  - EDIT: 8 tracks x 16 steps. Tap a label = mute, hold = track settings. Tap a step = open its editor.
 *  - CLIPS: 8 x 8 clip launcher. Tap = queue / stop, hold = edit that clip. SCENE row launches columns.
 *  - Piano roll (melodic tracks) and drum editor (drum tracks).
 */
@SuppressLint("ViewConstructor")
class SeqScreen(
    context: Context,
    private val song: Song,
    private val seq: Sequencer,
    private val midiName: () -> String?,
    private val onChooseDevice: () -> Unit,
) : View(context) {

    private enum class Mode { EDIT, CLIPS, ROLL, DRUM }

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

    // ---- top bar buttons ----
    private val btnPlay = RectF(10f, 10f, 110f, 60f)
    private val btnRec = RectF(120f, 10f, 220f, 60f)
    private val btnMinus = RectF(230f, 10f, 280f, 60f)
    private val btnPlus = RectF(420f, 10f, 470f, 60f)
    private val info = RectF(480f, 4f, 620f, 64f)
    private val btnView = RectF(630f, 10f, 780f, 60f)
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
    private val black = Color.BLACK
    private val white = Color.WHITE
    private val grey = Color.rgb(150, 150, 150)
    private val lightGrey = Color.rgb(225, 225, 225)
    private val playGreen = Color.rgb(46, 125, 50)
    private val recRed = Color.rgb(211, 47, 47)
    private val waitAmber = Color.rgb(245, 124, 0)
    private val trackColors = intArrayOf(
        Color.rgb(211, 47, 47),    // DRUMS  red
        Color.rgb(239, 108, 0),    // PART 1 orange
        Color.rgb(249, 168, 37),   // PART 2 amber
        Color.rgb(56, 142, 60),    // PART 3 green
        Color.rgb(0, 137, 123),    // PART 4 teal
        Color.rgb(25, 118, 210),   // TRACK 6 blue
        Color.rgb(94, 53, 177),    // TRACK 7 purple
        Color.rgb(216, 27, 96),    // TRACK 8 pink
    )

    private val fill = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }
    private val stroke = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = black; isAntiAlias = true }
    private val font = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val text = Paint().apply { typeface = font; isAntiAlias = true; color = black }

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
        btnView.set(W - 330f, 10f, W - 180f, 60f)
        info.set(480f, 4f, btnView.left - 10f, 64f)
    }

    // =====================================================================
    // Called by the activity a few times a second
    // =====================================================================

    fun sync() {
        if (message.isNotEmpty() && SystemClock.uptimeMillis() > messageUntil) message = ""
        if (clearArmedAt != 0L && SystemClock.uptimeMillis() - clearArmedAt > 3000) clearArmedAt = 0L

        val key = stateKey()
        val now = SystemClock.uptimeMillis()
        val showPh = mode == Mode.EDIT && editTrack < 0 && seq.playing
        // The playhead is low priority: at most every ~400 ms, skipping steps (like the T5)
        val phDue = (showPh && seq.currentStep != shownStep && now - lastDraw > 400) || (!showPh && shownStep != -1)
        if (key != shownKey || phDue) invalidate()
    }

    private fun stateKey(): String {
        val b = StringBuilder()
        b.append(mode).append(editTrack).append(seq.playing).append(seq.recording).append(seq.countIn)
        b.append(song.edits).append(seq.recorded).append(seq.barChanges).append(song.bpm)
        b.append(seq.lastInNote).append(seq.lastInChannel).append(seq.inCount).append(midiName())
        b.append(message).append(clearArmedAt != 0L).append(rollBase).append(rollLenIdx).append(drumRow)
        for (tr in song.tracks) {
            b.append(tr.activeClip).append(tr.clipOn).append(tr.queued).append(tr.muted).append(tr.armed)
            b.append(tr.channel).append(tr.inChannel).append(tr.volume).append(tr.note).append(tr.type)
        }
        return b.toString()
    }

    private fun flash(msg: String) {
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
        canvas.drawColor(white)
        canvas.save()
        canvas.scale(scale, scale)

        drawTop(canvas)
        if (editTrack >= 0) drawPanel(canvas)
        else when (mode) {
            Mode.EDIT -> drawGrid(canvas)
            Mode.CLIPS -> drawLauncher(canvas)
            Mode.ROLL -> drawRoll(canvas)
            Mode.DRUM -> drawDrumEditor(canvas)
        }
        drawStrip(canvas)
        canvas.restore()
    }

    // ---- primitives ----

    private fun box(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int) {
        fill.color = color
        c.drawRect(l, t, r, b, fill)
    }

    private fun outline(c: Canvas, l: Float, t: Float, r: Float, b: Float, width: Float = 2f, color: Int = black) {
        stroke.strokeWidth = width
        stroke.color = color
        c.drawRect(l + width / 2, t + width / 2, r - width / 2, b - width / 2, stroke)
    }

    private fun label(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int = black) {
        text.textSize = size
        text.color = color
        c.drawText(s, x, y, text)
    }

    private fun centred(c: Canvas, s: String, r: RectF, size: Float, color: Int) {
        text.textSize = size
        text.color = color
        val tw = text.measureText(s)
        val fm = text.fontMetrics
        c.drawText(s, r.centerX() - tw / 2, r.centerY() - (fm.ascent + fm.descent) / 2, text)
    }

    /** A T5 button: double black border; [bg] fills it (white = normal). */
    private fun button(c: Canvas, r: RectF, s: String, bg: Int = white, size: Float = 24f) {
        box(c, r.left, r.top, r.right, r.bottom, bg)
        outline(c, r.left, r.top, r.right, r.bottom, 4f)
        centred(c, s, r, size, if (bg == white) black else white)
    }

    // ---- top bar ----

    private fun drawTop(c: Canvas) {
        button(c, btnPlay, if (seq.playing) "STOP" else "PLAY", if (seq.playing) playGreen else white)
        val recBg = when {
            seq.countIn -> waitAmber
            seq.recording -> recRed
            else -> white
        }
        button(c, btnRec, if (seq.countIn) "WAIT" else "REC", recBg)
        button(c, btnMinus, "-")
        button(c, btnPlus, "+")
        label(c, "${song.bpm} BPM", 290f, 44f, 26f)

        // Info box: MIDI device and the last note in (tap to choose the device)
        val name = midiName()
        val line1 = when {
            message.isNotEmpty() -> message
            name == null -> "NO MIDI"
            else -> name.uppercase()
        }
        val line2 = if (seq.lastInNote >= 0) "IN ${MidiText.noteName(seq.lastInNote)} CH${seq.lastInChannel}" else "IN --"
        box(c, info.left, info.top, info.right, info.bottom, white)
        outline(c, info.left, info.top, info.right, info.bottom, 2f, if (name == null) recRed else grey)
        label(c, fit(line1, info.width() - 12f, 18f), info.left + 6f, 26f, 18f, if (name == null) recRed else black)
        label(c, line2, info.left + 6f, 54f, 18f)

        val viewLabel = when (mode) {
            Mode.EDIT -> "CLIPS"
            Mode.CLIPS -> "EDIT"
            else -> "BACK"
        }
        button(c, btnView, viewLabel)
        if (mode != Mode.CLIPS) button(c, btnClear, if (clearArmedAt != 0L) "SURE?" else "CLEAR",
            if (clearArmedAt != 0L) recRed else white)
        box(c, 0f, TOP_H - 3f, W, TOP_H - 1f, black)
    }

    private fun fit(s: String, width: Float, size: Float): String {
        text.textSize = size
        var out = s
        while (out.length > 1 && text.measureText(out) > width) out = out.dropLast(1)
        return out
    }

    // ---- track labels (EDIT and CLIPS) ----

    private fun drawLabel(c: Canvas, t: Int) {
        val tr = song.tracks[t]
        val y = TOP_H + t * cellH
        val m = tr.muted
        val fg = if (m) white else black
        val bg = if (m) black else white
        box(c, 4f, y + 3, LABEL_W - 4, y + cellH - 3, bg)
        if (!m) box(c, 4f, y + 3, 12f, y + cellH - 3, trackColors[t])      // track colour stripe
        outline(c, 4f, y + 3, LABEL_W - 4, y + cellH - 3)
        label(c, tr.name, 18f, y + cellH * 0.42f, 17f, fg)
        val kind = if (tr.type == TRACK_MELODIC) "MEL" else "KIT"
        label(c, "${tr.channel} $kind", 18f, y + cellH * 0.82f, 17f, fg)

        // Clip number: filled = track playing, outline = stopped
        val bx = LABEL_W - 30f
        val by = y + 7f
        val num = "${tr.activeClip + 1}"
        if (tr.clipOn) {
            box(c, bx, by, bx + 20, by + 20, if (m) white else trackColors[t])
            centred(c, num, RectF(bx, by, bx + 20, by + 20), 16f, if (m) black else white)
        } else {
            outline(c, bx, by, bx + 20, by + 20, 2f, fg)
            centred(c, num, RectF(bx, by, bx + 20, by + 20), 16f, fg)
        }
        if (tr.armed) {                                                 // armed for recording
            val ry = y + cellH - 27f
            box(c, bx, ry, bx + 20, ry + 20, recRed)
            centred(c, "R", RectF(bx, ry, bx + 20, ry + 20), 16f, white)
        }
    }

    // ---- EDIT: 8 tracks x 16 steps ----

    private fun drawGrid(c: Canvas) {
        for (t in 0 until TRACKS) {
            drawLabel(c, t)
            val tr = song.tracks[t]
            val notes = song.snapshot(t, tr.activeClip)
            val y = TOP_H + t * cellH
            for (s in 0 until STEPS) {
                val x = LABEL_W + s * cellW
                outline(c, x + 3, y + 3, x + cellW - 3, y + cellH - 3, if (s % 4 == 0) 3f else 1.5f)
                when (stepState(notes, s)) {
                    STEP_START -> box(c, x + 9, y + 9, x + cellW - 9, y + cellH - 9, trackColors[t])
                    STEP_HELD -> box(c, x + 3, y + cellH / 2 - 4, x + cellW - 3, y + cellH / 2 + 4, trackColors[t])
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
            for (cl in 0 until CLIPS) {
                val x = LABEL_W + cl * clipW
                val playingHere = tr.activeClip == cl && tr.clipOn
                if (playingHere) {
                    outline(c, x + 4, y + 4, x + clipW - 4, y + cellH - 4, 6f, trackColors[t])
                } else {
                    outline(c, x + 4, y + 4, x + clipW - 4, y + cellH - 4, 2f)
                }
                // Waiting for the next bar: filled square = will start, hollow = will stop
                if (tr.queued == cl) {
                    box(c, x + clipW - 24, y + 10, x + clipW - 10, y + 24, waitAmber)
                } else if (tr.queued == QUEUE_STOP && tr.activeClip == cl) {
                    outline(c, x + clipW - 24, y + 10, x + clipW - 10, y + 24, 3f, waitAmber)
                }
                val notes = song.snapshot(t, cl)
                if (notes.isNotEmpty()) {                               // preview: a bar per step that's on
                    val px = x + 12
                    val bw = (clipW - 24) / STEPS
                    val top = y + cellH * 0.4f
                    val bottom = y + cellH - 12
                    for (s in 0 until STEPS) {
                        val bx = px + s * bw
                        if (stepState(notes, s) == STEP_START) box(c, bx, top, bx + bw - 1, bottom, trackColors[t])
                        else box(c, bx, bottom - 2, bx + bw - 1, bottom, grey)
                    }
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
        val color = trackColors[rollTrack]
        val rh = rollRowH()
        for (row in 0 until rollRows) {
            val pitch = rollBase + row
            val y = rollRowY(row)
            val blackKey = isBlackKey(pitch)
            if (blackKey) box(c, 4f, y + 2, LABEL_W - 4, y + rh - 2, black)
            else outline(c, 4f, y + 2, LABEL_W - 4, y + rh - 2)
            label(c, MidiText.noteName(pitch), 14f, y + rh / 2 + 7, 18f, if (blackKey) white else black)
            if (blackKey) box(c, LABEL_W, y, W, y + rh, lightGrey)        // shade black-key rows
            box(c, LABEL_W, y + rh - 1, W, y + rh, black)                  // row line
        }
        for (s in 0..STEPS) {                                               // step lines, thicker on beats
            val x = LABEL_W + s * cellW - if (s == STEPS) 2f else 0f
            box(c, x, TOP_H, x + if (s % 4 == 0) 2f else 1f, phY, black)
        }
        for (n in song.snapshot(rollTrack, rollClip)) {
            val row = n.pitch - rollBase
            if (row !in 0 until rollRows) continue
            val x0 = LABEL_W + n.start * cellW / TICKS_PER_STEP
            val x1 = minOf(W - 2, LABEL_W + (n.start + n.length) * cellW / TICKS_PER_STEP)
            val y = rollRowY(row)
            box(c, x0 + 3, y + 6, x0 + 3 + maxOf(8f, x1 - x0 - 4), y + rh - 6, color)
        }
    }

    // Bottom strip buttons (piano roll / drum editor)
    private fun stripBtn(l: Float, r: Float) = RectF(l, phY + 3, r, phY + 35)
    private val btnOctDown get() = stripBtn(140f, 250f)
    private val btnOctUp get() = stripBtn(260f, 370f)
    private val btnLen get() = stripBtn(390f, 540f)
    private val btnSoundDown get() = stripBtn(140f, 270f)
    private val btnSoundUp get() = stripBtn(280f, 410f)

    private fun isBlackKey(p: Int) = (p % 12) in intArrayOf(1, 3, 6, 8, 10)

    // ---- Drum editor: 8 kit sounds x 16 steps ----

    private fun drawDrumEditor(c: Canvas) {
        val tr = song.tracks[rollTrack]
        val notes = song.snapshot(rollTrack, rollClip)
        for (r in 0 until KIT_SIZE) {
            val y = TOP_H + r * cellH
            val pitch = tr.kit[r]
            val sel = r == drumRow
            box(c, 4f, y + 3, LABEL_W - 4, y + cellH - 3, if (sel) black else white)
            if (!sel) box(c, 4f, y + 3, 12f, y + cellH - 3, trackColors[rollTrack])
            outline(c, 4f, y + 3, LABEL_W - 4, y + cellH - 3)
            label(c, drumName(pitch), 18f, y + cellH * 0.42f, 17f, if (sel) white else black)
            label(c, MidiText.noteName(pitch), 18f, y + cellH * 0.82f, 17f, if (sel) white else black)
            for (s in 0 until STEPS) {
                val x = LABEL_W + s * cellW
                outline(c, x + 3, y + 3, x + cellW - 3, y + cellH - 3, if (s % 4 == 0) 3f else 1.5f)
                val from = s * TICKS_PER_STEP
                val hit = notes.any { it.pitch == pitch && it.start >= from && it.start < from + TICKS_PER_STEP }
                if (hit) box(c, x + 9, y + 9, x + cellW - 9, y + cellH - 9, trackColors[rollTrack])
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
                    box(c, LABEL_W + s * cellW + 6, phY + 10, LABEL_W + (s + 1) * cellW - 6, phY + 26,
                        if (seq.recording) recRed else black)
                } else {
                    shownStep = -1
                }
            }
            Mode.CLIPS -> {
                shownStep = -1
                label(c, "SCENE", 14f, phY + 26, 18f)
                for (cl in 0 until CLIPS) {
                    val r = RectF(LABEL_W + cl * clipW + 4, phY + 3, LABEL_W + (cl + 1) * clipW - 4, H - 3)
                    outline(c, r.left, r.top, r.right, r.bottom)
                    centred(c, "S${cl + 1}", r, 18f, black)
                }
            }
            Mode.ROLL -> {
                shownStep = -1
                button(c, btnOctDown, "OCT-", size = 18f)
                button(c, btnOctUp, "OCT+", size = 18f)
                button(c, btnLen, "LEN ${rollLengths[rollLenIdx]}", size = 18f)
                label(c, "${song.tracks[rollTrack].name} CLIP ${rollClip + 1}  FROM ${MidiText.noteName(rollBase)}",
                    560f, phY + 26, 18f)
            }
            Mode.DRUM -> {
                shownStep = -1
                button(c, btnSoundDown, "SOUND-", size = 18f)
                button(c, btnSoundUp, "SOUND+", size = 18f)
                label(c, "${song.tracks[rollTrack].name} CLIP ${rollClip + 1}", 430f, phY + 26, 18f)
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
    private val btnType get() = pr(640f, 98f, 860f, 154f)
    private val btnDone get() = pr(130f, 420f, 290f, 470f)
    private val btnTest get() = pr(300f, 420f, 450f, 470f)
    private val btnArm get() = pr(460f, 420f, 650f, 470f)
    private fun minusAt(y: Float) = pr(rowMinus, y, rowMinus + 80, y + rowH)
    private fun plusAt(y: Float) = pr(rowPlus, y, rowPlus + 80, y + rowH)

    private fun drawPanel(c: Canvas) {
        val t = editTrack
        val tr = song.tracks[t]
        val p = pr(100f, 86f, 880f, 486f)
        outline(c, p.left, p.top, p.right, p.bottom, 4f)
        box(c, p.left + 4, p.top + 4, p.left + 14, p.bottom - 4, trackColors[t])
        label(c, "TRACK ${t + 1}  ${tr.name}", panelX + 130f, 140f, 34f)
        button(c, btnType, if (tr.type == TRACK_MELODIC) "MELODY" else "DRUM")

        valueRow(c, rowCh, "CHANNEL", "${tr.channel}")
        valueRow(c, rowIn, "REC IN CH", if (tr.inChannel == 0) "ANY" else "${tr.inChannel}")
        if (tr.type == TRACK_MELODIC) {
            valueRow(c, rowNote, "NOTE", MidiText.noteName(tr.note))
            valueRow(c, rowOct, "OCTAVE", "${tr.note}")
        } else {
            label(c, "DRUM KIT", panelX + 130f, rowNote + 32, 26f)
            label(c, "OPEN A CLIP ON THE EDIT SCREEN", panelX + 130f, rowNote + 64, 18f)
            label(c, "TO CHOOSE ITS 8 SOUNDS", panelX + 130f, rowNote + 86, 18f)
        }
        valueRow(c, rowVol, "VOLUME", "${tr.volume}")

        button(c, btnDone, "DONE", black)
        button(c, btnTest, "TEST")
        button(c, btnArm, if (tr.armed) "ARMED" else "ARM REC", if (tr.armed) recRed else white)
    }

    private fun valueRow(c: Canvas, y: Float, name: String, value: String) {
        label(c, name, panelX + 130f, y + 32, 26f)
        button(c, minusAt(y), "-")
        button(c, plusAt(y), "+")
        centred(c, value, pr(645f, y, 775f, y + rowH), 26f, black)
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
                    onLabel(x, y) || onClipSlot(x, y) -> uiHandler.postDelayed(holdRunnable, 600)
                    else -> onTap(x, y)
                }
            }
            MotionEvent.ACTION_UP -> {
                uiHandler.removeCallbacks(holdRunnable)
                if (!holdFired && editTrack < 0) {
                    if (onLabel(downX, downY)) {                       // tap a label: mute / unmute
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
        if (onLabel(downX, downY)) {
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
            btnView.contains(x, y) -> { mode = if (mode == Mode.EDIT) Mode.CLIPS else Mode.EDIT; clearArmedAt = 0L }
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
        if (mode == Mode.ROLL || mode == Mode.DRUM) song.clear(rollTrack, rollClip)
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
        if (x < LABEL_W) { seq.preview(pitch, tr.channel); return }      // hear the note name
        val s = ((x - LABEL_W) / cellW).toInt()
        if (s !in 0 until STEPS) return
        val idx = song.findNote(rollTrack, rollClip, s, pitch)
        if (idx >= 0) {
            song.removeNote(rollTrack, rollClip, idx)
        } else {
            val len = rollLengths[rollLenIdx] * TICKS_PER_STEP - 1
            song.addNote(rollTrack, rollClip, Note(s * TICKS_PER_STEP, pitch, tr.velocity, len))
            seq.preview(pitch, tr.channel)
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
            seq.preview(n, tr.channel)
            return
        }
        val r = ((y - TOP_H) / cellH).toInt()
        if (r !in 0 until KIT_SIZE) return
        if (x < LABEL_W) {                             // drum name: choose this row and hear it
            drumRow = r
            seq.preview(tr.kit[r], tr.channel)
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
            btnTest.contains(x, y) -> seq.preview(if (tr.type == TRACK_DRUM) tr.kit[0] else tr.note, tr.channel)
            btnArm.contains(x, y) -> tr.armed = !tr.armed
            btnType.contains(x, y) -> song.setType(t, if (tr.type == TRACK_MELODIC) TRACK_DRUM else TRACK_MELODIC)
            minusAt(rowCh).contains(x, y) || plusAt(rowCh).contains(x, y) -> {
                val ch = tr.channel + if (plusAt(rowCh).contains(x, y)) 1 else -1
                tr.channel = if (ch < 1) 16 else if (ch > 16) 1 else ch
                seq.resendVolumes()
                seq.preview(if (tr.type == TRACK_DRUM) tr.kit[0] else tr.note, tr.channel)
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
                seq.preview(tr.note, tr.channel)
            }
            tr.type == TRACK_MELODIC && (minusAt(rowOct).contains(x, y) || plusAt(rowOct).contains(x, y)) -> {
                tr.note = (tr.note + if (plusAt(rowOct).contains(x, y)) 12 else -12).coerceIn(0, 127)
                seq.preview(tr.note, tr.channel)
            }
            else -> return
        }
        song.touch()
        invalidate()
    }
}
