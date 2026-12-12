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