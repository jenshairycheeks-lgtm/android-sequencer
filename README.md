# MidiSeq (Android)

The T5 8-track MIDI sequencer and the Drum app (RG35XX) in one Android app
(read-only references: `t5-sequencer`, `Drum808`).

**Now (step 3):** the T5's screens, in colour, landscape: EDIT (8 tracks x 16 steps), CLIPS
(8 x 8 launcher with scenes), piano roll, drum editor and the track settings panel. Same engine as
the T5: 24 ticks per beat, recording snapped to steps with a one-bar count-in, MIDI clock out,
CC 7 volume per track.

## Getting the app

Every push to `main` builds the app on GitHub (Actions) and puts the newest APK on the
**Releases** page under **Latest build**. No PC or Android Studio needed.

1. On the Boox or phone, open this repo's **Releases** page in the browser (signed in to GitHub
   if the repo is private).
2. Tap **MidiSeq.apk** to download it, then open it.
3. The first time, allow your browser (or file manager) to "install unknown apps" when asked.
4. Later builds install over the top. No need to uninstall.

## DRUM tab (the Drum app)

12 drums x 16 steps, 16 patterns, accents, a song chain with song mode, and a mixer, playing the
Drum app's 808 and Vintage kits (`app/src/main/assets/kits`, same file names as Drum: `NN_name.wav`).
It follows the sequencer's PLAY / STOP and tempo, like Drum followed the T5.

| Control | Action |
|---|---|
| Step tap / hold | On / off, hold = accent (or turn ACCENT on and tap) |
| Drum name | Hear it |
| 1-16 | Choose a pattern (while playing it switches at the next bar) |
| SONG | The chain: pattern and repeats per entry, COPY, DELETE, tap the blocks to edit that pattern |
| SONG MODE | Plays the chain instead of the chosen pattern |
| MIXER | Sound output (speaker, headphones, USB e.g. FM-1), kit, master and a level per drum |
| COPY / PASTE | Copy the pattern on screen into another |
| CLEAR (top bar) | Tap twice: clears the pattern on screen |

The sequencer's DRUMS track plays the same kit (hold its label: Sound = built-in kit or MIDI out).

## Using it (same as the T5)

| Control | Action |
|---|---|
| PLAY / STOP, REC | REC when stopped plays one bar (WAIT), then records into armed tracks |
| − / + | BPM down / up by 5 |
| Info box | MIDI device and last note in; tap to choose the device |
| CLIPS / EDIT / BACK | Switch screens |
| CLEAR | Tap twice: EDIT clears every track's playing clip, the editors clear their clip |
| Track label tap / hold | Mute / track settings (channel, rec-in channel, note, octave, volume, ARM REC, DRUM/MELODY) |
| Step (EDIT) | Opens the piano roll or drum editor for that track |
| Clip tap / hold (CLIPS) | Queue, stop or cancel at the next bar / play now and edit |
| S1-S8 | Launch a scene |
| Piano roll | Tap to add/remove, OCT-/OCT+, LEN sets the new note length, tap a note name to hear it |
| Drum editor | Tap a drum name to pick the row, SOUND-/SOUND+ change its sound |

The song saves a few seconds after each change and when you leave the app.

## Supported devices

Android 8.0 or newer (minSdk 26). Targets the Boox Go Color 7 (Android 12/13),
Galaxy A22 5G and Galaxy S21. The UI is plain black on white with no animations, for e-ink.

## Building on a PC (optional)

Android Studio doesn't run on Windows on ARM, so the GitHub build is the main route.
`gradle assembleDebug` with JDK 17 and the Android SDK also works on a supported machine.
