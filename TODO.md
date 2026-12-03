# TODO: finish offline resume for Ogg/Opus (handover)

Delete this file when everything below is done.

## Where things stand

Commit `3063aee` ("fix offline playback for specific files", local, to be pushed by the owner) contains:

- **Fixed and verified on the emulator: MP3 (and FLAC, by design) resume offline.** Cause: read-ahead only cached
  audio from the playhead onward, but non-MP4 files need the start of the file (ID3 tag, Xing header, FLAC metadata)
  before the player can seek. Resuming partway into a file (for example from a position synced from another device)
  left that header uncached, so with the server unreachable the player buffered forever. Fix:
  `ReadAheadPlanner.plan(headBytes = ...)` plus `AudioHead` in `media/ReadAhead.kt`.
- Feedback instead of a silent spinner: `PatientLoadErrorPolicy` calls `PlaybackCoordinator.onStreamLoadFailing()`,
  which sets `waitingForNetwork` ("Waiting for connection"), also when the phone is online but the server isn't.
- Unit tests: `ReadAheadPlannerTest`, `AudioHeadTest`. Instrumented: `OfflineResumeServerTest` (MP3 only).
- Tooling: macOS-friendly `Makefile`/`testserver/*`, Opus test book in `testserver/gen-books.sh`,
  AGP downgraded to 9.1.1 (Android Studio's latest supported; the `optimization {}` DSL became
  `isMinifyEnabled`/`isShrinkResources` + `app/proguard-rules.pro`), shared run config `.idea/runConfigurations/app.xml`.

## Open: Ogg/Opus does NOT resume offline (reproduced, not fixed, no test yet)

Test book: `The Opus Archive` (book id 4 on the test server): one 20 min Ogg Opus file, about 7.9 MB, format `opus`.

### Reproduce (emulator `Pixel_10_Pro`)

1. `make server-up` (needs Colima/Docker; `make books` runs automatically). Sign in from the app with
   `10.0.2.2:3000`, `admin` / `Orbit-Test-2026`; `adb shell pm grant com.ohrbit.app android.permission.ACCESS_LOCAL_NETWORK`.
2. Put the server position mid-file so the app resumes partway in (login token from `POST /api/v1/auth/login`):
   `PUT /api/v1/audiobooks/4/playback-state` with `{assetId, positionMs: 600000, capturedAt, operationId, baseRevision, manifestRevision}`
   (assetId and manifest revision from `GET /api/v1/audiobooks/4/manifest`).
3. Open the app, tap Resume on The Opus Archive, wait about 15 s (read-ahead runs), pause, force-stop the app.
4. `docker stop bookorbit-app`, relaunch, tap Resume.
5. Result: stays buffering, mini player says "Waiting for connection". Compare with MP3 book "Signals in the Fog",
   which now plays in the same flow.

### What I found

- After step 3 the stream cache holds: the new 1 MB head (bytes 0 to 1048576) and everything from about byte 3.72 MB to the end.
  The playhead is at about byte 3.98 MB, so the window itself is cached.
- Temporary logging in `PatientLoadErrorPolicy` showed the failing request is `position=0, length=unset, bytesLoaded=1048576`.
  So ExoPlayer is **reading the file sequentially from byte 0**, consumes exactly the cached head, then hits the
  uncached hole at 1 MB and retries forever. It is not failing on the playhead region.
- I was about to log every range the player opens while online (wrap `container.caches.playerDataSourceFactory`
  in a logging `DataSource` in `PlaybackService`) to see the real access pattern. Not captured yet; remove any debug code afterwards.

### Hypotheses to check (unverified)

1. Media3's Ogg extractor only gets a seek map when the stream length is known (otherwise it is unseekable and
   plays from byte 0, discarding data up to the target). The read-ahead writer requests bounded 2 MB chunks, so the
   cache may never have stored the file's total length; offline, `CacheDataSource.open` then reports an unknown length.
   Check `ContentMetadata.getContentLength(cache.getContentMetadata(asset.cacheKey))` for the Opus key.
   Possible fix: write the length explicitly from the manifest (`asset.sizeBytes`) via
   `SimpleCache.applyContentMetadataMutations` when read-ahead starts.
2. `DefaultOggSeeker` bisects between the start and end of the file, so it probes bytes outside the cached window.
   That would need extra ranges (the tail, plus probes near the target), and VBR makes the byte estimate
   (`ReadAheadPlanner` uses the average bitrate and a 256 KB margin) unreliable.
3. Fallback if Ogg can't be made seekable from a partial cache: cache an Ogg file in full (small relative to the
   budget) or document it as unsupported offline.

## To do

- [ ] Find the actual cause (above) and fix it in `media/ReadAhead.kt` / `MediaCaches.kt`.
- [ ] Add the Opus regression test. Best shape: an instrumented test that primes the stream cache through
  `ReadAheadCacher` from the generated server, then builds an ExoPlayer over `CacheDataSource` whose upstream always
  throws `IOException`, seeks to 10 min and asserts it reaches `STATE_READY` (no real server shutdown needed).
  Add planner unit tests for whatever ranges the fix adds. Also cover ogg/oga/opus in `ReadAheadPlanner` if it needs special handling.
- [ ] Confirm `OfflineResumeServerTest` really fails without the fix for the right reason (a run without the fix failed,
  but I never read why, and the server was rate-limiting logins at the time).
- [ ] Smoke-test the minified `profile`/`release` build on a device: `isMinifyEnabled` replaced the old
  `optimization {}` block for AGP 9.1.1 and only compiles were checked.
- [ ] Optional: the full player's status line ("Waiting for connection") is only drawn when it fits between the time
  labels (`ZoomedClock` in `ui/player/PlayerScreen.kt`), so it is hidden at some zoom levels; the mini player shows it.
- [ ] Optional: `.idea/deploymentTargetSelector.xml` was deleted in `3063aee` but Studio recreates it; consider
  gitignoring it. `.idea/misc.xml` has newer Studio edits that are uncommitted.

## Environment notes

- macOS, installed via brew for this work: `docker`, `docker-compose` (plugin dir added to `~/.docker/config.json`),
  `colima` (`colima start --cpu 4 --memory 4`), `openjdk@25`. Gradle needs JDK 25: the `Makefile` finds Homebrew's
  `openjdk@25` when `JAVA_HOME` is unset; otherwise `export JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home`
  and `ANDROID_HOME=~/Library/Android/sdk`.
- Emulator: `~/Library/Android/sdk/emulator/emulator -avd Pixel_10_Pro -no-snapshot-save -no-boot-anim -no-audio`.
  It doesn't keep state, and Gradle's connected tests uninstall the app, so reinstall with `./gradlew :app:installDebug`.
- `make test-server SERVER_TESTS=com.ohrbit.app.OfflineResumeServerTest` runs a server test on the emulator.
  BookOrbit rate-limits logins: wait about a minute between runs.
- Stop everything when done: `make server-down`, `colima stop`, close the emulator.
- Test server data is kept between runs (`make server-reset` wipes it).

## Do NOT

- **Do not uninstall Ohrbit from the owner's phone** (Samsung SM-S928B, wireless adb
  `adb-R5CWC1XY71K-p8zv8e._adb-tls-connect._tcp`). Its Ohrbit 0.4.0 is signed with a different debug key than this
  machine's, so `installDebug` fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. It holds a signed-in Audiobookshelf
  login and one position that hasn't synced to a server. The owner builds on the original laptop with the matching key.
- Never run instrumented/server tests on the phone; they sign the app in to the test server and Gradle uninstalls the app.
- Don't force-push or rewrite `be2e324` and earlier; they are already on `origin/main`.
