package dev.midiseq

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View

/**
 * A simple note view for one clip: 16 steps across, one row per pitch.
 * Black = a note starts here, grey = the note is still sounding.
 * Tap a cell to add or remove a one-step note. Black and white only, for e-ink.
 */
class ClipView(context: Context) : View(context) {

    var onCellTap: ((step: Int, pitch: Int) -> Unit)? = null

    private var notes: List<Note> = emptyList()
    private var steps = STEPS
    private var low = 48                 // lowest pitch shown
    private var rows = 13                // pitches shown
    private var playStep = -1

    private val density = resources.displayMetrics.density
    private val headerH = 32 * density
    private val gutterW = 52 * density
    private val rowH = 34 * density

    private val grid = Paint().apply { color = Color.GRAY; strokeWidth = 1f }
    private val beat = Paint().apply { color = Color.BLACK; strokeWidth = 2 * density }
    private val noteStart = Paint().apply { color = Color.BLACK }
    private val noteHeld = Paint().apply { color = Color.rgb(140, 140, 140) }
    private val blackKey = Paint().apply { color = Color.rgb(230, 230, 230) }
    private val label = Paint().apply {
        color = Color.BLACK
        textSize = 15 * density
        isAntiAlias = true
    }
    private val labelBold = Paint(label).apply { typeface = Typeface.DEFAULT_BOLD }

    /** Shows these notes. The rows follow the notes, at least an octave, starting at [baseNote] when empty. */
    fun setNotes(list: List<Note>, clipSteps: Int, baseNote: Int) {
        notes = list
        steps = if (clipSteps > 0) clipSteps else STEPS
        var lo = list.minOfOrNull { it.pitch } ?: baseNote
        var hi = list.maxOfOrNull { it.pitch } ?: (baseNote + 12)
        if (hi - lo < 12) {                              // at least an octave
            val extra = 12 - (hi - lo)
            lo -= extra / 2
            hi += extra - extra / 2
        }
        lo = lo.coerceIn(0, 115)
        hi = hi.coerceIn(lo + 12, 127)
        val newRows = hi - lo + 1
        val resize = newRows != rows
        low = lo
        rows = newRows
        if (resize) requestLayout()
        invalidate()
    }

    fun setPlayStep(step: Int) {
        if (step == playStep) return
        playStep = step
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (headerH + rows * rowH).toInt() + 2
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.WHITE)
        val cellW = (width - gutterW) / steps

        // Pitch rows, highest at the top; black keys lightly shaded
        for (r in 0 until rows) {
            val pitch = low + rows - 1 - r
            val y = headerH + r * rowH
            if (isBlackKey(pitch)) canvas.drawRect(gutterW, y, width.toFloat(), y + rowH, blackKey)
            val p = if (pitch % 12 == 0) labelBold else label
            canvas.drawText(MidiText.noteName(pitch), 4 * density, y + rowH * 0.7f, p)
            canvas.drawLine(gutterW, y, width.toFloat(), y, grid)
        }
        canvas.drawLine(gutterW, headerH + rows * rowH, width.toFloat(), headerH + rows * rowH, grid)

        // Notes
        for (n in notes) {
            val r = low + rows - 1 - n.pitch
            if (r < 0 || r >= rows) continue
            val y = headerH + r * rowH
            val first = n.start / TICKS_PER_STEP
            val last = ((n.start + maxOf(1, n.length) - 1) / TICKS_PER_STEP).coerceAtMost(steps - 1)
            for (s in first..last) {
                val x = gutterW + s * cellW
                canvas.drawRect(x + 2, y + 3, x + cellW - 2, y + rowH - 3, if (s == first) noteStart else noteHeld)
            }
        }

        // Step lines: thick on each beat; numbers on beats
        for (s in 0..steps) {
            val x = gutterW + s * cellW
            canvas.drawLine(x, headerH, x, headerH + rows * rowH, if (s % 4 == 0) beat else grid)
            if (s < steps && s % 4 == 0) canvas.drawText("${s + 1}", x + 4 * density, headerH * 0.65f, labelBold)
        }

        // Playhead: a bar in the header over the current step
        if (playStep in 0 until steps) {
            val x = gutterW + playStep * cellW
            canvas.drawRect(x + 2, headerH * 0.75f, x + cellW - 2, headerH - 2, noteStart)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            val cellW = (width - gutterW) / steps
            if (event.x >= gutterW && event.y >= headerH) {
                val step = ((event.x - gutterW) / cellW).toInt().coerceIn(0, steps - 1)
                val r = ((event.y - headerH) / rowH).toInt()
                if (r in 0 until rows) onCellTap?.invoke(step, low + rows - 1 - r)
            }
        }
        return true
    }

    private fun isBlackKey(pitch: Int) = (pitch % 12) in intArrayOf(1, 3, 6, 8, 10)
}
