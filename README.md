# Ohrbit

An Android audiobook player for your own **BookOrbit**, **Audiobookshelf** or **Grimmory** server. Your progress stays on your server and follows you between devices.

<p>
  <img src="docs/screenshots/phone-player.jpg" width="19%" alt="Player">
  <img src="docs/screenshots/phone-series.jpg" width="19%" alt="Series">
  <img src="docs/screenshots/phone-home.jpg" width="19%" alt="Home">
  <img src="docs/screenshots/phone-library.jpg" width="19%" alt="Library">
  <img src="docs/screenshots/phone-book.jpg" width="19%" alt="Book">
</p>

<img src="docs/screenshots/tablet-series.jpg" alt="Tablet in landscape: pages, player and series side by side">

## Install

1. On an Android 12 or newer phone or tablet, download the APK from the [latest release](https://github.com/then4p/ohrbit/releases/latest).
2. Open it and allow installing from your browser when Android asks.
3. Pick your server, enter its address and sign in.

To update, install the newer APK over the old one; your sign-in and downloads stay.

## What it does

**Listening**
- Chapters, speed from 0.5× to 3×, a sleep timer by minutes or to the end of the chapter, and skip intervals of your choice.
- The player follows the book: swipe down to minimize, up for chapters, sideways for the book's page or its series.
- Read along: books with a synced EPUB (EPUB 3 media overlays) show their text as it is read, like song lyrics. Tap a sentence to jump there.

**Offline**
- Download whole books, on Wi-Fi only if you like.
- While streaming, Ohrbit saves ahead, so a dead zone doesn't stop the story.
- Listening offline picks up where you were and syncs your position when you're back online.

**Library**
- Series pages in reading order; the library as a cover wall or a list, grouped by series.
- Search, and filters for unfinished, in progress, not started and finished books.
- Mark books as listened or reset their progress.

**Looks**
- Material 3 Expressive in light and dark, with the player coloured from the book's cover.
- Six home screens: Editorial, Immersive, Carousel, Calm, Expressive and Classic.
- On tablets in landscape, the player stays open on the right while you browse; swipe it left to bring in its series. Portrait tablets use the phone layout.

## Build

You need the Android SDK; Gradle downloads the JDK it needs.

```sh
git clone https://github.com/then4p/ohrbit
cd ohrbit
./gradlew :app:installDebug          # build and install on a connected device
./gradlew :app:testDebugUnitTest     # unit tests
```

### Test servers

The Makefile runs all three servers locally in Docker with generated test books (tones, not speech, in the shapes Ohrbit has to handle: M4B with chapters, multi-file MP3, Opus, books with an EPUB beside them, a two-book series). `make help` lists every target.

```sh
make server-up abs-up grimmory-up    # BookOrbit :3000, Audiobookshelf :13378, Grimmory :6060, each with the books
make scan abs-scan grimmory-scan     # rescan after the books change
make test-server                     # boot an emulator and run a server test (SERVER_TESTS=… for others)
make screenshot                      # save the emulator's screen under screenshots/
```

The admin account on all three is `admin` / `Orbit-Test-2026`. Ports can be changed per machine in a `local.mk` (for example `PORT := 3100`); the emulator still reaches the servers on the ports above.

## Releases

Each `v*` tag builds a signed APK and publishes it as a GitHub release (`.github/workflows/release.yml`). The tag must match `versionName` in `app/build.gradle.kts`.
