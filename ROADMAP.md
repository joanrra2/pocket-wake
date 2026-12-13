# Roadmap

Current status: **0.3**, as an Android app and a web app (iPhone, iPad, any
browser), plus the optional [PC agent](agent/README.md). It covers one board, one-tap wake
with the board's own result and Cancel, watch-only devices, setup with a connection test and
QR setup from the board, the ad-blocking card, remote desktop, and sleep / shut down through
the agent. Below are the use cases the code is already shaped for, roughly in the order they
make sense. Items marked **(firmware)** also need a change in the Pocket AdBlock
firmware.

## Phase 2: faster wake

- **Home-screen widget**: one button per favourite PC with its online dot. Tapping
  connects briefly, sends the wake, and shows the result on the widget.
- **Quick Settings tile**: "Wake OFFICE-PC" from the notification shade. Long-press opens
  the app.
- ~~**Launcher shortcuts**~~: done in 0.2. Long-press the app icon for the last woken PCs,
  or pin a "Wake <PC>" icon from the PC's menu.

All of these connect only for the few seconds a wake takes; still no permanent
background service. Widgets and tiles are Android-only; on iPhone the web app's home-screen
icon is the closest equivalent (an iOS Shortcut that opens the page is another option).

## More PCs, more control

- **Favourites and order**: pin PCs to the top, drag to reorder, hide PCs you never wake.
- **Display names**: show "Office PC" while keeping the case-sensitive topic name
  `OFFICE-PC`.
- **Groups / Wake all**: "Wake office" sends to several PCs at once and tracks each one.
- ~~**Wake history**~~: done after 0.3 (Android): the last 10 wakes per PC with
  time-to-online and the usual time, from *⋮ → Wake history*.
- **Scheduled wakes**: the board itself wakes PCs on chosen days and times since firmware
  0.8, so the phone needs no background alarm. Showing and editing them here needs the
  board to publish them **(firmware)**: today they live only in its settings, and a
  scheduled wake shows up here like one started elsewhere.

## More boards and brokers

- **Several boards** (home, office, parents'), each with its own broker and prefix.
  Settings already store a profile id, so this is a list and a switcher on top of what
  exists.
- **MQTT over WebSocket (wss, port 8084)** for networks that block port 8883.
- **Client certificates (mTLS)** for brokers that require them.

## More from the board

The firmware's MQTT bridge already publishes ad-blocking data that the app can show
without firmware changes:

- ~~**Blocking switch**~~ and ~~**stats**~~: done in 0.2 (the *Ad blocking* card, Android
  and web), from `<prefix>/blocking`, `<prefix>/blocking/set` and `<prefix>/stats`.

Added with Pocket AdBlock firmware 0.6 to 0.8:

- ~~**Wake timeout per PC and Cancel**~~: done in 0.3 from `<prefix>/wol/<name>/result`.
  The app follows the board's own wait and result, and shows Cancel once the board says
  `waking` (older firmware would treat `cancel` as another wake).
- ~~**Watch-only devices**~~: done in 0.3.1. A retained `watch only` result hides the Wake
  button; an empty result (a MAC was added) brings it back.
- ~~**Push alerts (ntfy, Telegram)**~~: shipped on the board (Pro, firmware 0.6): "PC
  online", wake results, "update failed", "restarted" and new devices reach the ntfy or
  Telegram app even when Pocket Wake is closed, and "wake NAME" works from there too. Set
  up in the board's web UI; nothing to do in this app.
- ~~**Forget cleans up by itself**~~: since firmware 0.6.1, removing a PC on the board
  deletes its retained topics, so *Forget…* is only for older boards.
- ~~**Internet status**~~ and ~~**new devices**~~: done after 0.3 from `<prefix>/stats`
  (`internet`, `latency`) and `<prefix>/new_device` (firmware 0.8). New devices show only
  while the app is open; the board's phone alerts cover the rest.
- **Board health over MQTT** with a real clock: ~~uptime and last restart~~ (done in 0.2.1);
  firmware version, Wi-Fi signal and update available still wait for the firmware.

Still open **(firmware)**:

- Per-PC details: last time seen online, IP and MAC address, last wake result as seen by
  the board.
- Pause ad blocking for a while ("30 min") from here: `<prefix>/blocking/set` takes only
  ON and OFF today.

## PC agent

- ~~**Shutdown or sleep** of a PC~~ and ~~**remote desktop on demand**~~: the
  [agent](agent/README.md) (Windows, Linux, and macOS experimentally) listens on `<prefix>/pc/<name>/set`, with
  RustDesk by default and other apps by service name; release packages for each platform.
  Next: signing the agent (Windows code signing, Apple notarization), a tray icon showing
  that a session is open, and confirming RustDesk's on-demand and session detection on
  Linux and on a real Mac.

## Integrations

- ~~**Intents for automation apps**~~ and ~~**deep links**~~: done in 0.2.
  `io.github.joanrra2.pocketwake.WAKE` with the extra `name`, or
  `pocketwake://wake/OFFICE-PC`; both ask before waking.
- **Wear OS tile** with the favourite PCs.

## Quality

- Translations: Spanish first.
- Accessibility pass (TalkBack labels for every status, large font sizes).
- F-Droid metadata and reproducible builds.
