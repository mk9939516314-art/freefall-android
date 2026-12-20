# Freefall for Android

An Android port of [Freefall](https://github.com/walidboulanouar/freefall) (MIT): talk to your phone and it
operates it, one confirmed step at a time.

## How it is built

The upstream split is kept: one **brain** (planner, model providers, safety gate) and one **client** per OS,
joined by the v1 WebSocket protocol (`protocol/freefall-protocol.v1.json`).

| Part | Android implementation |
|---|---|
| Brain | The unchanged upstream Python brain, run on the phone with Chaquopy (`BrainService`), listening on `ws://127.0.0.1:8765/v1/session` |
| Client core | `core/`: pure Kotlin port of the Rust client core (command grammar, planner, element table, session, safety, owner proof). Tested on the JVM and against the real brain |
| Platform seams | `app/`: AccessibilityService (screen, tree, gestures), overlay (Stop, ghost cursor, confirm pill), foreground services, UI |

The brain got a minimal patch so it knows `platform: "android"`: a touch-device prompt, the `back / home / recents /
notifications / quicksettings / lockscreen` keys, and `open "App"`. Nothing else in the brain changed.

## Security

* The brain is started with a random per-launch owner token and proves it with an HMAC; the app proves it back.
  Another app that can reach `127.0.0.1:8765` gets no session. (Tested.)
* Password fields and their subtrees are never read into the element table. Secure windows are not screenshotted.
* Plan-only is the default. Acting needs a separate consent switch. Sends, deletes and purchases ask first
  (the brain's gate, shown as a pill the user must tap; a timeout is a "no").
* The user's touch, or Volume Up + Down, or the Stop button takes the phone back at once.
* API keys are stored in encrypted preferences and handed to the brain's process memory only.

## What differs from the desktop clients, and why

| Desktop | Android | Reason |
|---|---|---|
| mouse click / double / right click | tap / double tap / long press | touch screen; right click is the context menu |
| drag, scroll wheel | swipe; scroll = swipe the other way | no pointer |
| `hold mouse` + `release mouse` | finger down, then long press or drag | gestures are atomic on Android |
| keyboard shortcuts | `back home recents notifications`, IME enter, select all/copy/paste/cut | no hardware keyboard |
| Esc twice | Stop button, Volume Up + Down, touching the screen | no Esc key |
| Spotlight / Start menu | `open "App"` launches by launcher name | |
| Private mode (one app) | not offered; Plan-only and Drive only | Android has no per-app input routing; honest absence beats a fake guarantee |
| Background mode | not offered | gestures always act on the foreground |
| screen capture permission | accessibility screenshot (Android 11+) | no projection prompt; secure windows return nothing |
| live voice | phone speech recognizer in, text-to-speech out | no desktop audio stack |
| element tables only for the bound app | for the visible app windows | a phone shows one app; password fields still excluded |

## CI

Every push runs: Kotlin core tests (incl. the real brain), the brain's own test-suite with the Android patch,
the debug APK build, and an **emulator end-to-end test** that taps and types on a real field through the real
accessibility service and on-device brain, proves Stop works, opens an app by name, and checks an intruder is refused.
