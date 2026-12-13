package dev.midiseq

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Saves the song to the app's own storage so it survives closing the app. */
object Storage {
    private fun file(ctx: Context) = File(ctx.filesDir, "song.json")

    fun save(ctx: Context, song: Song, machine: DrumMachine, sampler: Sampler) {
        val root = JSONObject()
        root.put("bpm", song.bpm)
        val tracks = JSONArray()
        for (t in 0 until TRACKS) {
            val tr = song.tracks[t]
            val clips = JSONArray()
            for (c in 0 until CLIPS) {
                val notes = JSONArray()
                for (n in song.snapshot(t, c)) {
                    notes.put(JSONArray().put(n.start).put(n.pitch).put(n.velocity).put(n.length))
                }
                clips.put(JSONObject().put("length", song.clip(t, c).length).put("notes", notes))
            }
            tracks.put(
                JSONObject()
                    .put("name", tr.name)
                    .put("type", tr.type)
                    .put("channel", tr.channel)
                    .put("inChannel", tr.inChannel)
                    .put("volume", tr.volume)
                    .put("velocity", tr.velocity)
                    .put("note", tr.note)
                    .put("muted", tr.muted)
                    .put("activeClip", tr.activeClip)
                    .put("clipOn", tr.clipOn)
                    .put("builtIn", tr.builtIn)
                    .put("kit", JSONArray().apply { tr.kit.forEach { put(it) } })
                    .put("clips", clips)
            )
        }
        root.put("tracks", tracks)

        // The Drum machine (same fields as Drum's patterns.json)
        val dm = JSONObject()
        synchronized(machine.lock) {
            dm.put("current", machine.current)
            dm.put("patterns", JSONArray().apply {
                for (p in machine.patterns) put(JSONArray().apply { for (r in p) put(JSONArray().apply { r.forEach { put(it) } }) })
            })
            dm.put("song", JSONArray().apply { for (e in machine.song) put(JSONArray().put(e[0]).put(e[1])) })
        }
        dm.put("song_mode", machine.songMode)
        dm.put("master_volume", machine.masterVol)
        dm.put("row_volumes", JSONArray().apply { machine.rowVols.forEach { put(it) } })
        dm.put("kit", sampler.kitName)
        root.put("drum", dm)
        val f = file(ctx)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(root.toString())
        tmp.renameTo(f)
    }

    /** Loads the saved song into [song]. Leaves the defaults if there is none or it can't be read. */
    fun load(ctx: Context, song: Song, machine: DrumMachine, sampler: Sampler) {
        val f = file(ctx)
        if (!f.exists()) return
        try {
            val root = JSONObject(f.readText())
            song.bpm = root.optInt("bpm", 120).coerceIn(40, 300)
            val tracks = root.getJSONArray("tracks")
            for (t in 0 until minOf(TRACKS, tracks.length())) {
                val j = tracks.getJSONObject(t)
                val tr = song.tracks[t]
                tr.name = j.optString("name", tr.name)
                tr.type = j.optInt("type", tr.type)
                tr.channel = j.optInt("channel", tr.channel).coerceIn(1, 16)
                tr.inChannel = j.optInt("inChannel", 0).coerceIn(0, 16)
                tr.volume = j.optInt("volume", 100).coerceIn(0, 127)
                tr.velocity = j.optInt("velocity", tr.velocity).coerceIn(1, 127)
                tr.note = j.optInt("note", tr.note).coerceIn(0, 127)
                tr.muted = j.optBoolean("muted", false)
                tr.activeClip = j.optInt("activeClip", 0).coerceIn(0, CLIPS - 1)
                tr.clipOn = j.optBoolean("clipOn", true)
                tr.builtIn = j.optBoolean("builtIn", tr.type == TRACK_DRUM)
                j.optJSONArray("kit")?.let { k ->
                    for (i in 0 until minOf(KIT_SIZE, k.length())) tr.kit[i] = k.getInt(i).coerceIn(0, 127)
                }
                val clips = j.getJSONArray("clips")
                for (c in 0 until minOf(CLIPS, clips.length())) {
                    val cj = clips.getJSONObject(c)
                    song.clip(t, c).length = cj.optInt("length", STEPS).coerceIn(1, STEPS)
                    val notes = cj.getJSONArray("notes")
                    song.clear(t, c)
                    for (i in 0 until notes.length()) {
                        val n = notes.getJSONArray(i)
                        song.addNote(t, c, Note(n.getInt(0), n.getInt(1), n.getInt(2), n.getInt(3)))
                    }
                }
            }
            root.optJSONObject("drum")?.let { loadMachine(it, machine, sampler) }
        } catch (e: Exception) {
            // a damaged file: keep what loaded so far
        }
    }

    private fun loadMachine(dm: JSONObject, machine: DrumMachine, sampler: Sampler) {
        val kit = dm.optString("kit", "")
        if (kit.isNotEmpty() && kit != sampler.kitName && kit in sampler.kits()) sampler.loadKit(kit)
        synchronized(machine.lock) {
            dm.optJSONArray("patterns")?.let { pats ->
                for (p in 0 until minOf(DM_PATTERNS, pats.length())) {
                    val pj = pats.getJSONArray(p)
                    for (r in 0 until minOf(DM_ROWS, pj.length())) {
                        val rj = pj.getJSONArray(r)
                        for (s in 0 until minOf(STEPS, rj.length())) machine.patterns[p][r][s] = rj.getInt(s).coerceIn(0, 2)
                    }
                }
            }
            machine.song.clear()
            dm.optJSONArray("song")?.let { sj ->
                for (i in 0 until minOf(DM_SONG_MAX, sj.length())) {
                    val e = sj.getJSONArray(i)
                    machine.song.add(intArrayOf(Math.floorMod(e.getInt(0), DM_PATTERNS), e.getInt(1).coerceIn(1, 64)))
                }
            }
        }
        machine.current = Math.floorMod(dm.optInt("current", 0), DM_PATTERNS)
        machine.masterVol = dm.optInt("master_volume", 100).coerceIn(0, 127)
        dm.optJSONArray("row_volumes")?.let { rv ->
            for (i in 0 until minOf(DM_ROWS, rv.length())) machine.rowVols[i] = rv.getInt(i).coerceIn(0, 127)
        }
        machine.changeSongMode(dm.optBoolean("song_mode", false))
    }
}
