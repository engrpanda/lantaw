# Lantaw

**Cast your phone to any TV.** *Lantaw* is Hiligaynon for "to look, to view".

Your screen goes straight from your phone to your TV over your own Wi-Fi.
No cloud server, no account, no Chromecast needed.

**Website:** https://engrpanda.github.io/lantaw/ (setup guides and "Test my TV")

This is **Version 1.1**: an Android phone or tablet casting to an Android TV app,
or to the web browser of a smart TV, laptop or computer.
The full plan is in [Lantaw - Project Summary.txt](Lantaw%20-%20Project%20Summary.txt).

## Use it with a web browser (nothing to install on the TV)

1. Install **Lantaw** (`sender-debug.apk`) on an Android 7.0+ phone.
2. Tap **Use a TV browser or laptop** and allow screen sharing.
3. On the TV or computer, open the address the phone shows and type the code.

The page picks the best way that browser can manage:

| Shown as             | How                                    |
|----------------------|----------------------------------------|
| Best (smooth)        | WebRTC                                 |
| Compatible           | H.264 video (Media Source Extensions)  |
| Basic (slight delay) | JPEG pictures; works without JavaScript |

## Use it with the TV app

For Android TV, Google TV or Fire TV (Fire OS), on the same Wi-Fi.

1. Install **Lantaw TV** (`receiver-debug.apk`) on the TV and open it.
2. Install **Lantaw** (`sender-debug.apk`) on the phone and open it.
3. Tap your TV and type the 4-digit code, or scan the QR code on the TV.
4. Allow screen sharing. Next time it is one tap.

Sound stays on the phone in this version.

## Run it yourself

Needs JDK 17 and the Android SDK (platform 35). Set `ANDROID_HOME`, then:

```sh
./gradlew assembleDebug     # build both apps
./gradlew :core:test        # run the tests
```

The APKs appear in `sender/build/outputs/apk/debug/` and
`receiver/build/outputs/apk/debug/`. To install with the device connected:

```sh
adb install -r receiver/build/outputs/apk/debug/receiver-debug.apk
adb install -r sender/build/outputs/apk/debug/sender-debug.apk
```

## How it works

```
 Phone (sender)                                  TV (receiver)
 ──────────────                                  ─────────────
 find TV           ◄──── mDNS / DNS-SD ────      advertises itself
 pair              ───── WebSocket :8765 ───►    checks code, QR or saved secret
 MediaProjection ─► encoder ═══ WebRTC (encrypted, local only) ═══► full screen
```

| Folder      | What is in it                                                |
|-------------|--------------------------------------------------------------|
| `core/`     | Pairing rules and signaling. Plain Kotlin, tested on the PC. |
| `sender/`   | Phone app: screen capture and streaming.                     |
| `receiver/` | TV app: pairing screen and playback.                         |
| `sender/src/main/assets/web/` | The browser receiver page (ES5, no build step). |
| `docs/`     | The project website, for GitHub Pages.                       |

## Security

- A new phone needs the 4-digit code or QR code shown on the TV. Codes work once
  and expire after 5 minutes.
- Five wrong tries lock pairing for 30 seconds.
- Remembered phones prove themselves with a saved secret that is not re-sent.
- Only one phone can cast at a time, and the TV can disconnect it.
- Video is encrypted by WebRTC. The browser's **Compatible** and **Basic** modes
  are **not** encrypted on your network.
- The pairing messages themselves are **not** encrypted. Someone who is already on
  your Wi-Fi and capturing traffic while you pair could read the secret. Do not
  pair on a network you do not trust.

## Not built yet

DLNA mode (1.2), laptop sender (1.3), desktop receiver (1.5), classroom tools
(2.x) and audio. See the project summary.

## Before publishing

- Check that the name "Lantaw" is free (GitHub, Play Store, trademarks).
- Register the package names `app.lantaw.sender` and `app.lantaw.receiver` for
  Android developer verification.
- Create a release signing key. The builds here are debug builds.

## License

MIT. Dependencies: WebRTC (BSD), Java-WebSocket (MIT), ZXing (Apache 2.0),
AndroidX (Apache 2.0).
