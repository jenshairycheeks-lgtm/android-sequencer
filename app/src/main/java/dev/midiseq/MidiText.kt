package dev.midiseq

/** Turns raw MIDI bytes into readable lines for the log. Clock and active-sensing are skipped. */
object MidiText {
    private val names = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    fun noteName(n: Int): String = names[n % 12] + (n / 12 - 1)

    fun describe(data: ByteArray, offset: Int, count: Int): List<String> {
        val out = mutableListOf<String>()
        var i = offset
        val end = offset + count
        var running = 0
        while (i < end) {
            var status = data[i].toInt() and 0xFF
            if (status < 0x80) {
                // running status: reuse the last status byte
                if (running == 0) { i++; continue }
                status = running
            } else {
                i++
            }
            when {
                status == 0xF0 -> { // SysEx: skip to F7
                    var len = 1
                    while (i < end && (data[i].toInt() and 0xFF) != 0xF7) { i++; len++ }
                    if (i < end) i++
                    out.add("SysEx ($len bytes)")
                    running = 0
                }
                status >= 0xF8 -> { /* realtime: clock, start, stop, sensing */
                    when (status) {
                        0xFA -> out.add("Start")
                        0xFB -> out.add("Continue")
                        0xFC -> out.add("Stop")
                    }
                }
                status >= 0xF0 -> { running = 0 }
                else -> {
                    running = status
                    val type = status and 0xF0
                    val ch = (status and 0x0F) + 1
                    val needs = if (type == 0xC0 || type == 0xD0) 1 else 2
                    if (i + needs > end) break
                    val d1 = data[i].toInt() and 0x7F
                    val d2 = if (needs == 2) data[i + 1].toInt() and 0x7F else 0
                    i += needs
                    out.add(
                        when (type) {
                            0x90 -> if (d2 > 0) "ch$ch on  ${noteName(d1)} vel $d2" else "ch$ch off ${noteName(d1)}"
                            0x80 -> "ch$ch off ${noteName(d1)}"
                            0xB0 -> "ch$ch CC $d1 = $d2"
                            0xC0 -> "ch$ch program ${d1 + 1}"
                            0xE0 -> "ch$ch pitch bend ${(d2 shl 7 or d1) - 8192}"
                            0xA0 -> "ch$ch aftertouch ${noteName(d1)} $d2"
                            else -> "ch$ch pressure $d1"
                        }
                    )
                }
            }
        }
        return out
    }
}
