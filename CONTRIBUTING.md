# Contributing to Lantaw

Lantaw is created and maintained by [engrpanda](https://engrpanda.github.io/).

Thanks for helping. You do not need to write code to be useful.

## Tell us about your TV

The most valuable help right now: try Lantaw on a real TV and
[send a TV report](https://github.com/engrpanda/lantaw/issues/new?template=tv-report.yml).

## Report a bug

[Open an issue](https://github.com/engrpanda/lantaw/issues/new) with your phone
model, Android version, the TV or browser, and what happened.

## Change the code

1. Fork the repository and create a branch.
2. Make your change.
3. Run `./gradlew :core:test assembleDebug`.
4. Open a pull request that says what changed and how you tested it.

Two rules to keep:

- **No technical words on screen.** People using Lantaw should never need to know
  what WebRTC or H.264 is.
- **The browser receiver and the website's test pages stay ES5**, because old TV
  browsers run them. Check with `npx acorn@8 --ecma5 --silent sender/src/main/assets/web/app.js`.
