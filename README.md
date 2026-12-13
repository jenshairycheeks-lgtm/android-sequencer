# MidiSeq (Android)

Android port of the T5 8-track MIDI sequencer (read-only reference: `t5-sequencer`).

**Now (step 2):** one track (PART 1, channel 1) that records from the FM-1 and plays back to it.
The engine already has the T5's full layout: 8 tracks × 8 clips, 16 steps, 24 ticks per beat,
recording snapped to steps with a one-bar count-in, MIDI clock out, CC 7 volume per track.

## Getting the app

Every push to `main` builds the app on GitHub (Actions) and puts the newest APK on the
**Releases** page under **Latest build**. No PC or Android Studio needed.

1. On the Boox or phone, open this repo's **Releases** page in the browser (signed in to GitHub
   if the repo is private).
2. Tap **MidiSeq.apk** to download it, then open it.
3. The first time, allow your browser (or file manager) to "install unknown apps" when asked.
4. Later builds install over the top. No need to uninstall.

## Using it

- Plug in the FM-1: it connects by itself (tap the MIDI button to pick another device).
- **PLAY / STOP**, **− / +** change the BPM by 5.
- **REC** when stopped plays one bar, then records what you play on the FM-1 into the clip.
  REC while playing records from that moment. Notes snap to the nearest 16th.
- **Out channel**, **Record from** (any channel or one), **Volume** (sent as CC 7).
- Tap the grid to add or remove a one-step note. **Clear clip** empties it.
- The song is saved when you leave the app.

## Supported devices

Android 8.0 or newer (minSdk 26). Targets the Boox Go Color 7 (Android 12/13),
Galaxy A22 5G and Galaxy S21. The UI is plain black on white with no animations, for e-ink.

## Building on a PC (optional)

Android Studio doesn't run on Windows on ARM, so the GitHub build is the main route.
`gradle assembleDebug` with JDK 17 and the Android SDK also works on a supported machine.
