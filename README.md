# MidiSeq (Android)

Android port of the T5 8-track MIDI sequencer. Step 1: a MIDI test app that proves
USB/Bluetooth MIDI works with the FM-1 on the Boox Go Color 7 and Galaxy phones.

## Getting the app

Every push to `main` builds the app on GitHub (Actions) and puts the newest APK on the
**Releases** page under **Latest build**. No PC or Android Studio needed.

1. On the Boox or phone, open this repo's **Releases** page in the browser (signed in to GitHub
   if the repo is private).
2. Tap **MidiSeq.apk** to download it, then open it.
3. The first time, allow your browser (or file manager) to "install unknown apps" when asked.
4. Later builds install over the top. No need to uninstall.

## What it does

- Lists MIDI devices and updates when you plug things in or out.
- Tap a device to connect (● marks the connected one).
- Test buttons: note C4 or a chord on the chosen channel, kick/snare on channel 10, all notes off.
- The log shows notes, CCs, pitch bend and program changes coming in from the device.

## Supported devices

Android 8.0 or newer (minSdk 26). Targets the Boox Go Color 7 (Android 12/13),
Galaxy A22 5G and Galaxy S21. The UI is plain black on white with no animations, for e-ink.

## Building on a PC (optional)

Android Studio doesn't run on Windows on ARM, so the GitHub build is the main route.
`gradle assembleDebug` with JDK 17 and the Android SDK also works on a supported machine.
