<div align="center">

<img src="docs/img/logo.png" alt="Lantaw" width="320">

**Cast your Android phone to any TV, over your own Wi-Fi.**<br>
No Chromecast. No account. No internet needed.

By [**engrpanda**](https://engrpanda.github.io/)

[![License: MIT](https://img.shields.io/badge/license-MIT-FFB300.svg)](LICENSE)
![Version](https://img.shields.io/badge/version-2.2.0-0D2B45.svg)
![Platform](https://img.shields.io/badge/sender-Android%207%2B-3DDC84.svg)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF.svg)

[**Download for phone**](https://github.com/engrpanda/lantaw/releases/latest/download/Lantaw-Phone.apk) ·
[**Download for TV**](https://github.com/engrpanda/lantaw/releases/latest/download/Lantaw-TV.apk) ·
[**Download for Windows**](https://github.com/engrpanda/lantaw/releases/latest/download/Lantaw-Desktop.exe)

[Website](https://engrpanda.github.io/lantaw/) ·
[Setup guide](https://engrpanda.github.io/lantaw/setup.html) ·
[Test my TV](https://engrpanda.github.io/lantaw/test.html) ·
[Report a TV](https://github.com/engrpanda/lantaw/issues/new?template=tv-report.yml)

</div>

---

*Lantaw* is Hiligaynon for "to look, to view". Your screen travels straight from
your phone to your TV. It never passes through a server on the internet.

> [!NOTE]
> Lantaw is an early release. It has been tested on an Android emulator,
> desktop Chrome and a simulated TV, **not yet on physical TVs**. If you try it on yours,
> [please say how it went](https://github.com/engrpanda/lantaw/issues/new?template=tv-report.yml).

## Features

- 📺 **Works with a TV browser.** Samsung, LG, laptops: nothing to install on the screen.
- 🎞️ **Works with TVs that have neither.** Uses the TV's built-in video player (DLNA), with a few seconds' delay.
- ⚡ **TV app for Android TV.** Also Google TV and Fire TV (Fire OS).
- 🖥️ **Desktop app for Windows.** Your phone finds the computer by itself.
- 💻 **Cast from a laptop too.** A single web page, nothing to install, to the TV app.
- 🍎 **Classroom tools.** Document camera, whiteboard, pen, laser pointer, timer and "Eyes on me", from the teacher's phone.
- 📸 **Laptop tools.** When a computer is receiving: floating window, photos and recording.
- 🔊 **Sound too.** Videos and music play on the TV (Android 10 or newer).
- 🔄 **Updates itself.** The phone, TV and Windows apps tell you when there is a new version.
- 🔢 **Simple pairing.** A 4-digit code, or a QR code with the TV app.
- 🔁 **One tap next time.** The TV app remembers your phone.
- 📡 **Fully local.** Works on a home router or a phone hotspot with no internet.
- 🧓 **Handles old browsers.** Falls back automatically to a mode the TV can play.

## Screenshots

| Phone: casting to a TV browser | TV app: waiting for a phone |
|:---:|:---:|
| <img src="docs/img/phone-browser.png" alt="Phone showing the address and code to type into the TV browser" width="420"> | <img src="docs/img/tv-app.png" alt="TV app showing a 4-digit code and a QR code" width="420"> |

## Quick start

| App | Install it on | Download |
|---|---|---|
| **Lantaw for Phone** | Your Android phone or tablet (Android 7+) | [Lantaw-Phone.apk](https://github.com/engrpanda/lantaw/releases/latest/download/Lantaw-Phone.apk) |
| **Lantaw Desktop** | A Windows computer, used as the screen | [Lantaw-Desktop.exe](https://github.com/engrpanda/lantaw/releases/latest/download/Lantaw-Desktop.exe) |
| **Lantaw for TV** | Android TV, Google TV or Fire TV (only needed for option B) | [Lantaw-TV.apk](https://github.com/engrpanda/lantaw/releases/latest/download/Lantaw-TV.apk) |

Android asks you to allow installing from your browser the first time. You can also
[build the apps yourself](#build-from-source).

### Option A: use the TV's web browser

1. Install **Lantaw for Phone** on your phone.
2. Tap **Use a TV browser or laptop** and allow screen sharing.
3. On the TV or computer, open the address your phone shows and type the code.

### Option B: use the TV app

1. Install **Lantaw for TV** on the TV and open it.
2. Install **Lantaw for Phone** on your phone and open it.
3. Tap your TV and type the code, or scan the QR code.
4. Allow screen sharing.

### Option C: use the TV's built-in player

For smart TVs whose browser doesn't work.

1. Turn the TV on and open Lantaw on your phone.
2. Tap your TV where it says **(slight delay)**.
3. Allow screen sharing. If the TV asks to allow your phone, choose **Allow**.

The TV runs a few seconds behind, so this suits photos, slides and videos rather
than games.

Both devices must be on the same Wi-Fi.

### Cast from a laptop

Needs the **Lantaw for TV** app on the TV, and Chrome or Edge on the laptop.

1. Download [Lantaw for laptop](https://engrpanda.github.io/lantaw/laptop.html) and open the file.
2. Type the TV address and code shown on the TV.
3. Choose what to share. Next time no code is needed.

For sound, share the whole screen (Windows) or a browser tab, and turn on **Share audio**.

### Receive on a laptop

On Windows, open **Lantaw Desktop**, then tap the computer's name on your phone
and type the code. The file is not code-signed, so if Windows warns you, click
**More info**, then **Run anyway**.

Or install nothing: follow Option A and open the address on the laptop. Move the mouse over the
picture for **Full screen**, **Floating window**, **Take photo** and **Record**.
Photos and recordings are saved on the laptop.

### Classroom tools

While casting to the TV app, a web browser or Lantaw Desktop, tap **Classroom tools**.

- **Whiteboard** with blank, grid, lined or graph paper, and several pages.
- **Pen, highlighter, eraser**, four colors and undo.
- **Pointer:** your finger becomes a red dot on the TV.
- **Timer:** countdown or stopwatch, which stays on the TV after you leave the tools.
- **Eyes on me:** hides the screen behind a calm message.
- **Document camera** (its own button): the phone's camera shows a book or worksheet.
  Freeze, zoom, rotate and draw on it.

- **Present a file** (its own button): open a PDF or photos. The TV shows the page;
  the phone shows what comes next and works as the clicker (the volume buttons work
  too). Draw on pages, use a **spotlight**, or a **shade** to reveal line by line.
- **Save and share notes**: your whiteboard and marked-up pages become one PDF. The TV
  shows a QR code, and students on the same Wi-Fi scan it to download the notes from
  your phone. You can save a copy too.

No Wi-Fi in the classroom? Tap **No Wi-Fi here?** to use the phone's hotspot.

The screen draws these itself, so they stay sharp. They are not available in the
**Basic** browser mode or the TV's built-in player.

## Browser modes

The receiver page picks the best mode the browser supports.

| Shown as | Technology | Encrypted |
|---|---|:---:|
| Best (smooth) | WebRTC | ✅ |
| Compatible | H.264 over WebSocket, played with Media Source Extensions | ❌ |
| Basic (slight delay) | MJPEG stream; works without JavaScript | ❌ |

## How it works

```mermaid
flowchart LR
    subgraph Phone
        C[Screen capture] --> E[Encoder]
        S[Pairing and web server]
    end
    subgraph Screen[TV or computer]
        A[Lantaw for TV app]
        B[Web browser]
    end
    E -- WebRTC --> A
    E -- WebRTC, H.264 or MJPEG --> B
    A <-. pairing .-> S
    B <-. page and pairing .-> S
```

With the TV app, the phone finds the TV using mDNS and pairs over a WebSocket.
With a browser, the phone itself serves the receiver page. For a TV's built-in
player, the phone finds the TV using SSDP, serves its screen as a live MPEG-TS
stream and tells the TV to play it.

## Build from source

**Requirements:** JDK 17 and the Android SDK (platform 35), with `ANDROID_HOME` set.

```sh
git clone https://github.com/engrpanda/lantaw.git
cd lantaw
./gradlew assembleDebug     # build both apps
./gradlew :core:test        # run the tests
```

Install with the device connected:

```sh
adb install -r sender/build/outputs/apk/debug/sender-debug.apk      # phone
adb install -r receiver/build/outputs/apk/debug/receiver-debug.apk  # TV
```

The desktop app needs Node.js:

```sh
cd desktop
npm install
npm test        # run its tests
npm start       # run it
npm run dist    # package it for this computer
```

## Project structure

| Path | Contents |
|---|---|
| `core/` | Pairing, signaling, web server, DLNA and video packaging. Plain Kotlin with tests. |
| `sender/` | Phone app: screen capture and streaming. |
| `sender/src/main/assets/web/` | Browser receiver page (ES5, no build step). |
| `receiver/` | TV app: pairing screen and playback. |
| `desktop/` | Desktop app (Electron): the same role as the TV app. |
| `shared-android/` | The classroom drawing view used by both Android apps. |
| `docs/` | Project website (GitHub Pages). |
| `docs/laptop.html` | Laptop sender, a self-contained page. |

## Sound

Sound plays on the TV with the **TV app**, the **Windows app** and TV browsers in the
**Best (smooth)** mode. The phone needs Android 10 or newer, and asks to "record audio":
that is how Android names sharing a phone's own sound. The microphone is not used.
Some apps do not allow their sound to be shared. The Compatible and Basic browser modes
and the TV's built-in player have no sound yet.

## Updates

When opened with internet, the apps check this GitHub page for a newer release. Nothing
about you is sent, and without internet they work as usual. Android asks you to confirm
each update; the first time it also asks you to allow installs from Lantaw. The Windows
app downloads the update and installs it when you close it. Downloads are checked against
the release's checksum.

## Security

- Pairing needs a code from the other device: the TV app shows it, or for browser
  casting the phone does. Codes work once and expire after 5 minutes.
- Five wrong tries lock pairing for 30 seconds.
- Only one viewer or phone can be connected at a time.
- The TV app remembers a phone using a saved secret that is not re-sent.

> [!WARNING]
> Use Lantaw on Wi-Fi you trust. Pairing messages are not encrypted, and neither
> are the **Compatible** and **Basic** browser modes or the built-in player mode.
> Someone already on your network and capturing traffic could see them.
> The built-in player stream is only served to the TV you picked.

## Roadmap

| Version | Feature | Status |
|---|---|---|
| 1.0 | Android phone to Android TV app | ✅ Done |
| 1.1 | Browser receiver for smart TVs and computers | ✅ Done |
| 1.2 | TV's built-in player (DLNA) | ✅ Done |
| 1.3 | Cast from a laptop, laptop receiver tools | ✅ Done |
| 1.4 | Automatic TV discovery (mDNS and SSDP) | ✅ Done |
| 1.5 | Desktop receiver app | ✅ Windows. Linux and macOS not built yet |
| 2.0 | Classroom tools: document camera, whiteboard, pen, pointer, timer, hotspot help | ✅ Done |
| 2.1 | Present PDFs and photos, spotlight, shade, save and share notes | ✅ Done |
| 2.2 | Sound, automatic updates | ✅ Done |
| 2.3 | Student phones join: polls and quizzes | Planned |

The full plan is in the
[project summary](Lantaw%20-%20Project%20Summary.txt).

## Contributing

Bug reports, TV test results, translations and code are welcome. See
[CONTRIBUTING.md](CONTRIBUTING.md).

## Author

Created by **engrpanda**: [website](https://engrpanda.github.io/) · [GitHub](https://github.com/engrpanda)

## License

[MIT](LICENSE) © 2026 engrpanda. Built with [WebRTC](https://webrtc.org/) (BSD),
[Java-WebSocket](https://github.com/TooTallNate/Java-WebSocket) (MIT),
[ZXing](https://github.com/zxing/zxing) (Apache 2.0) and AndroidX (Apache 2.0).
The desktop app uses [Electron](https://www.electronjs.org/), ws, bonjour-service and qrcode (all MIT).
