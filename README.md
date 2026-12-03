# WingMon Watch

A Wear OS watch face for [WingMon](https://github.com/Psyda/WingMon), the desk dashboard. It puts the same things on your
wrist, in the same theme: your to-dos, next event, what's playing, Claude Code's status, a second
clock for another time zone, plus your heart rate and steps.

![The watch face in each theme](docs/themes.png)

- **Follows WingMon's theme.** Change the theme on the desk display and the watch changes with it.
- **Controls playback.** The round button plays and pauses on the PC; the pill switches between
  players. Tap a Spotify song to move it to your phone, or back to the PC.
- **Second clock.** Set in WingMon's settings: time zone, name, an optional beating heart, its own color.
- **Works on its own when it has to.** Clocks, heart rate and steps come from the watch itself. The
  rest keeps the last data it received while the PC is out of reach.

## What you need

- A Wear OS 5 or newer watch (made for the Pixel Watch 2; any 384 px or larger round face works).
- **[WingMon](https://github.com/Psyda/WingMon)** running on a Windows PC. The face gets everything from it.
- `adb` on that PC: install the [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools)
  and add the folder to PATH.

## Install

1. Download this project, and put the two APKs from the [latest release](https://github.com/Psyda/WingMon-Watch/releases/latest) in a `dist` folder inside it:
   `dist\WingMon-face.apk` and `dist\WingMon-data.apk`. (Skip that if you would rather build them;
   see below.)
2. On the watch, turn on debugging:
   - Settings > System > About: tap **Build number** seven times.
   - Settings > Developer options: turn on **ADB debugging** and **Wireless debugging**. The watch
     must be on the same Wi-Fi as the PC.
3. Double-click **`setup.cmd`** and follow the prompts. It will:
   - find the watch (the first time, it walks you through pairing it for wireless debugging),
   - install both apps and make WingMon the active watch face,
   - turn on WingMon's watch link and pair the watch with it.
4. If setup says so, start WingMon again so the watch link comes on.

That is all for use at home. Run `setup.cmd` again any time: after an update, when the PC's address
on your network has changed, or to pair with a different PC.

### Away from home

At home the watch reaches the PC over your own network. To keep it working when you are out:

1. In WingMon's tray menu, turn on **Watch > Use away from home**.
2. On your router, forward TCP port **8765** to the PC. WingMon's tray menu and Settings show the
   exact port and address, and whether the port is open.

The watch learns your home's outside address from WingMon while it is at home, and falls back to it
when the home network does not answer. Everything it sends and receives is encrypted (AES-256-GCM)
with a key that only your watch and your PC hold, and WingMon ignores anything else that arrives on
that port.

## Using it

| Tap | Does |
| --- | --- |
| Round button | Play / pause on the PC |
| Song | "Open on phone?" (or "Open on PC?" when Spotify is playing on the phone) |
| Pill at the bottom | Switch which player the watch follows |
| Anything else | Sync now |

While the screen is on, the watch keeps one request open with the PC, which answers the moment
something changes, so a new theme or a paused song shows within a second. With the screen off it
sends nothing, and catches up as soon as it wakes. A check about once a minute is the safety net,
and a tap syncs straight away.

Moving a song between PC and phone needs Spotify linked in WingMon; see [WingMon's README](https://github.com/Psyda/WingMon#spotify-hand-off).

## Building it yourself

You need a JDK 17 or newer and the Android SDK (platform 36). The scripts find both on their own;
set `ANDROID_HOME`, or put `sdk.dir=<path>` in `local.properties`, if they do not.

```
.\setup.cmd -Build                      build, install on a watch, pair
.\scripts\deploy.ps1                    the same for a running emulator
.\scripts\deploy.ps1 -Device <adb id>   ... or for one particular device
.\scripts\start-emulator.ps1            start the emulator (AVD "Pixel_Watch_2")
.\scripts\screenshot.ps1 face           screenshot to screenshots\face.png
```

To create that emulator: install `emulator` and `system-images;android-36;android-wear-signed;x86_64`
with `sdkmanager`, then

```
avdmanager create avd -n Pixel_Watch_2 -k "system-images;android-36;android-wear-signed;x86_64" -d wearos_small_round
```

### How it is put together

| | |
| --- | --- |
| `watchface/` | The face: Watch Face Format XML, no code. Draws the clocks, date, heart rate and steps. |
| `datasource/` | A small Wear OS app that talks to WingMon and hands the face its cards and tap actions. |
| `tools/gen-face.js` | Writes `watchface.xml` from WingMon's themes. |
| `tools/gen-manifest.js` | Writes the data app's manifest. |
| `scripts/` | Setup, deploy and emulator helpers (PowerShell). |

A Watch Face Format face is static XML: it cannot run code, open a connection, or take colors at run
time. So:

- The **cards** (Claude, event, to-do, now playing) are images the data app draws in WingMon's current
  palette, which WingMon sends with every update.
- The **clocks, date and background** are drawn by the face, with one copy per theme baked in and a
  single value from the data app choosing between them. After adding or changing a theme in WingMon,
  run `node tools/gen-face.js <path to WingMon>` and rebuild.
- Nothing about a particular PC is built into the apps. Setup tells the watch where the PC is and the
  token they share, over adb.

### Talking to WingMon

One route on WingMon's watch link, `POST /watch`, with an encrypted request and an encrypted reply:

| Request | |
| --- | --- |
| `{op:"snapshot", since, wait}` | Everything the watch shows. With `since`, the reply is just "unchanged" when nothing differs; with `wait`, it is held until something does. |
| `{op:"media.toggle", player}` | Play / pause that player |
| `{op:"media.handoff", to}` | Move Spotify to `"phone"` or `"pc"` |

## Not there yet

- Completing a to-do from the watch.
- Moving anything other than Spotify between devices.
- Finding the PC by itself when its address on your network changes (run setup again for now).
- An ambient (always-on) variant of the face.
