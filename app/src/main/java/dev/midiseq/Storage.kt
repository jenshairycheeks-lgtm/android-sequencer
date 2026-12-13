package dev.midiseq

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Saves the song to the app's own storage so it survives closing the app. */
object Storage {
    private fun file(ctx: Context) = File(ctx.filesDir, "song.json")

    fun save(ctx: Context, song: Song) {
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
        val f = file(ctx)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(root.toString())
        tmp.renameTo(f)
    }

    /** Loads the saved song into [song]. Leaves the defaults if there is none or it can't be read. */
    fun load(ctx: Context, song: Song) {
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
        } catch (e: Exception) {
            // a damaged file: keep what loaded so far
        }
    }
}
