# Test tooling for Ohrbit. Needs docker (with compose), ffmpeg, curl and python3.
#
#   make server-up      generate test books, start a local BookOrbit, create the admin and library
#   make books          (re)generate missing test audiobooks
#   make scan           rescan the library after adding books
#   make server-down    stop the server (data is kept); run it as soon as testing is done
#   make server-reset   stop and delete all server data (books are kept)
#   make abs-up         start a local Audiobookshelf (port 13378), create the admin and library
#   make abs-scan       rescan the Audiobookshelf library
#   make abs-down       stop Audiobookshelf (data is kept); server-down stops it too
#   make abs-reset      stop and delete all Audiobookshelf data (books are kept)
#   make abs-logs       follow the Audiobookshelf log
#   make grimmory-up    start a local Grimmory (port 6060), create the admin and library, upload covers
#   make grimmory-scan  rescan the Grimmory library
#   make grimmory-down  stop Grimmory (data is kept); server-down stops it too
#   make grimmory-reset stop and delete all Grimmory data (books are kept)
#   make grimmory-logs  follow the Grimmory log
#   make emulator-up    start the emulator if none is running (headless when there's no display) and wait for boot
#   make emulator-down  shut the emulator down
#   make screenshot     save a screenshot of the emulator to screenshots/<time>.png (or SHOT=path.png)
#   make test-device   run the self-contained device tests on an emulator (starts one if needed; no Docker servers needed)
#   make test-server SERVER_TESTS=com.ohrbit.app.PauseBackJankTest
#                      measure main-thread work after pausing and going back (results: adb logcat -d -s OhrbitPerf)
#   make test-server   run the server tests on an emulator (starts one if needed; needs server-up);
#                      all of them (needs abs-up and grimmory-up too): SERVER_TESTS=com.ohrbit.app.ResetProgressServerTest,com.ohrbit.app.SignInExpiryServerTest,com.ohrbit.app.TwoFormatsServerTest,com.ohrbit.app.OfflineResumeServerTest,com.ohrbit.app.AudiobookshelfServerTest,com.ohrbit.app.GrimmoryServerTest,com.ohrbit.app.ProgressSyncServerTest,com.ohrbit.app.ProgressConflictServerTest,com.ohrbit.app.DownloadTrackerThreadTest,com.ohrbit.app.PlaybackResumptionDeviceTest,com.ohrbit.app.ScrubBarAnimationTest,com.ohrbit.app.ConflictNotificationsDeviceTest,com.ohrbit.app.PlayerBackServerTest,com.ohrbit.app.PlayerNavServerTest
#
# The server never restarts on its own, so it is only up between server-up and server-down.
# Audiobookshelf and Grimmory work the same way (emulator addresses 10.0.2.2:13378 and 10.0.2.2:6060).
# emulator-up also maps localhost:3000, :13378 and :6060 inside the emulator to the test servers, whatever
# host ports local.mk picks, so the app's default ports always reach them there.
# Then sign in from Ohrbit with the address below (emulator: 10.0.2.2:3000, phone: this PC's LAN IP).

# Per-machine overrides, such as host ports that are taken here (PORT, ABS_PORT, GRIMMORY_PORT). Not committed.
-include local.mk

TS          := testserver
PORT        ?= 3000
ADMIN_USER  ?= admin
ADMIN_PASS  ?= Orbit-Test-2026
ABS_PORT    ?= 13378
ABS_COMPOSE := ABS_UID=$$(id -u) ABS_GID=$$(id -g) ABS_PORT=$(ABS_PORT) docker compose -f $(TS)/abs/docker-compose.yml
GRIMMORY_PORT    ?= 6060
GRIMMORY_COMPOSE := GRIMMORY_UID=$$(id -u) GRIMMORY_GID=$$(id -g) GRIMMORY_PORT=$(GRIMMORY_PORT) docker compose -f $(TS)/grimmory/docker-compose.yml
SETUP_TOKEN := orbit-local-setup-token-0123456789abcdef
COMPOSE     := docker compose --project-directory $(TS) -f $(TS)/docker-compose.yml
LAN_IP      := $(or $(shell ip route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<NF;i++) if($$i=="src") print $$(i+1)}'),$(shell ipconfig getifaddr en0 2>/dev/null))

# Server tests sign the app in to the test server, and Gradle uninstalls the app afterwards, so
# they run on an emulator only, never on a connected phone.
AVD         ?= $(shell $(EMULATOR) -list-avds 2>/dev/null | head -1)
SDK         ?= $(firstword $(wildcard $(HOME)/Library/Android/sdk $(HOME)/Android/Sdk))
# The build needs JDK 25 (gradle/gradle-daemon-jvm.properties); when JAVA_HOME isn't set, Homebrew's openjdk@25
# (macOS) or ~/.local/share/jdk/current (Linux) is used.
JAVA_HOME   ?= $(firstword $(wildcard /opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home $(HOME)/.local/share/jdk/current))
# Without a display (SSH, agents) the emulator runs without a window; screenshots still work over adb.
# It renders in the guest: with emulator 37.3 the host software renderers (swiftshader/swangle) crash
# SurfaceFlinger and system_server on API 37 images ("hasReadColorBufferDma"), so headless runs use an API 36 AVD.
HEADLESS    ?= $(if $(DISPLAY)$(WAYLAND_DISPLAY)$(filter Darwin,$(shell uname -s)),,1)
EMULATOR_FLAGS ?= -no-snapshot-save -no-boot-anim $(if $(HEADLESS),-no-window -no-audio -gpu guest)
SHOT        ?= screenshots/$(shell date +%Y%m%d-%H%M%S).png
SERIAL_CMD  = $(ADB) devices | awk '/^emulator-[0-9]+\tdevice/{print $$1; exit}'
EMULATOR    := $(SDK)/emulator/emulator
ADB         := $(SDK)/platform-tools/adb
SERVER_TESTS ?= com.ohrbit.app.ResetProgressServerTest
DEVICE_TESTS ?= com.ohrbit.app.DownloadTrackerThreadTest,com.ohrbit.app.PlaybackResumptionDeviceTest,com.ohrbit.app.ScrubBarAnimationTest,com.ohrbit.app.ConflictNotificationsDeviceTest

.PHONY: help books server-up server-down server-reset server-logs scan test-device test-server abs-up abs-down abs-reset abs-logs abs-scan grimmory-up grimmory-down grimmory-reset grimmory-logs grimmory-scan emulator-up emulator-down screenshot
help:
	@sed -n 's/^#   //p' Makefile

books:
	@$(TS)/gen-books.sh $(TS)/books

$(TS)/.env:
	@echo "Writing $(TS)/.env"
	@printf '%s\n' \
	  "APP_PORT=$(PORT)" "PUID=$$(id -u)" "PGID=$$(id -g)" \
	  "POSTGRES_USER=bookorbit" "POSTGRES_DB=bookorbit" "POSTGRES_PASSWORD=$$(head -c12 /dev/urandom | od -An -tx1 | tr -d ' \n')" \
	  "JWT_SECRET=$$(head -c32 /dev/urandom | od -An -tx1 | tr -d ' \n')" \
	  "SETUP_BOOTSTRAP_TOKEN=$(SETUP_TOKEN)" "APP_URL=http://localhost:$(PORT)" > $@

server-up: books $(TS)/.env
	@mkdir -p $(TS)/data/app
	$(COMPOSE) up -d
	@$(TS)/bootstrap.sh http://localhost:$(PORT) $(SETUP_TOKEN) $(ADMIN_USER) $(ADMIN_PASS)
	@echo
	@echo "BookOrbit is running. Sign in as $(ADMIN_USER) / $(ADMIN_PASS) at:"
	@echo "  emulator:  10.0.2.2:$(PORT)"
	@echo "  phone:     $(LAN_IP):$(PORT)   (same Wi-Fi; allow port $(PORT) in your firewall)"
	@echo "  browser:   http://localhost:$(PORT)"

scan: books
	@$(TS)/bootstrap.sh http://localhost:$(PORT) $(SETUP_TOKEN) $(ADMIN_USER) $(ADMIN_PASS)

server-down: abs-down grimmory-down
	$(COMPOSE) down

server-logs:
	$(COMPOSE) logs -f --tail=100 app

server-reset:
	$(COMPOSE) down -v
	@# The app's files are owned by the container's user, so delete them from inside a container.
	docker run --rm --entrypoint sh -v "$(CURDIR)/$(TS)/data:/d" pgvector/pgvector:pg18 -c 'rm -rf /d/app /d/postgres'
	rm -f $(TS)/.env

abs-up: books
	@mkdir -p $(TS)/abs/data/config $(TS)/abs/data/metadata
	$(ABS_COMPOSE) up -d
	@$(TS)/abs/bootstrap.sh http://localhost:$(ABS_PORT) $(ADMIN_USER) $(ADMIN_PASS)
	@echo
	@echo "Audiobookshelf is running. Sign in as $(ADMIN_USER) / $(ADMIN_PASS) at:"
	@echo "  emulator:  10.0.2.2:$(ABS_PORT)"
	@echo "  phone:     $(LAN_IP):$(ABS_PORT)   (same Wi-Fi; allow port $(ABS_PORT) in your firewall)"
	@echo "  browser:   http://localhost:$(ABS_PORT)"

abs-scan: books
	@$(TS)/abs/bootstrap.sh http://localhost:$(ABS_PORT) $(ADMIN_USER) $(ADMIN_PASS)

abs-down:
	$(ABS_COMPOSE) down

abs-logs:
	$(ABS_COMPOSE) logs -f --tail=100 abs

abs-reset:
	$(ABS_COMPOSE) down -v
	@# The server runs as the host user, so the data is deletable directly.
	rm -r -f $(TS)/abs/data

grimmory-up: books
	@mkdir -p $(TS)/grimmory/data/app $(TS)/grimmory/data/bookdrop $(TS)/grimmory/data/db
	$(GRIMMORY_COMPOSE) up -d
	@$(TS)/grimmory/bootstrap.sh http://localhost:$(GRIMMORY_PORT) $(ADMIN_USER) $(ADMIN_PASS) $(TS)/books
	@echo
	@echo "Grimmory is running. Sign in as $(ADMIN_USER) / $(ADMIN_PASS) at:"
	@echo "  emulator:  10.0.2.2:$(GRIMMORY_PORT)"
	@echo "  phone:     $(LAN_IP):$(GRIMMORY_PORT)   (same Wi-Fi; allow port $(GRIMMORY_PORT) in your firewall)"
	@echo "  browser:   http://localhost:$(GRIMMORY_PORT)"

grimmory-scan: books
	@$(TS)/grimmory/bootstrap.sh http://localhost:$(GRIMMORY_PORT) $(ADMIN_USER) $(ADMIN_PASS) $(TS)/books

grimmory-down:
	$(GRIMMORY_COMPOSE) down

grimmory-logs:
	$(GRIMMORY_COMPOSE) logs -f --tail=100 grimmory

grimmory-reset:
	$(GRIMMORY_COMPOSE) down -v
	@# The database files belong to the database container's user, so delete them from inside a container.
	docker run --rm --entrypoint sh -v "$(CURDIR)/$(TS)/grimmory/data:/d" lscr.io/linuxserver/mariadb:11.4.8 -c 'rm -rf /d/*'
	rm -r -f $(TS)/grimmory/data

emulator-up:
	@SERIAL=$$($(SERIAL_CMD)); \
	if [ -z "$$SERIAL" ]; then \
	  [ -n "$(AVD)" ] || { echo "No emulator (AVD) found; create one in Android Studio's Device Manager or with avdmanager" >&2; exit 1; }; \
	  echo "Starting emulator $(AVD)"; \
	  nohup $(EMULATOR) -avd "$(AVD)" $(EMULATOR_FLAGS) >/dev/null 2>&1 & \
	  for _ in $$(seq 60); do sleep 2; SERIAL=$$($(SERIAL_CMD)); [ -n "$$SERIAL" ] && break; done; \
	  [ -n "$$SERIAL" ] || { echo "Emulator didn't start" >&2; exit 1; }; \
	fi; \
	echo "Waiting for $$SERIAL to boot"; \
	until [ "$$($(ADB) -s $$SERIAL shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 2; done; \
	$(ADB) -s $$SERIAL reverse tcp:3000 tcp:$(PORT) >/dev/null; \
	$(ADB) -s $$SERIAL reverse tcp:13378 tcp:$(ABS_PORT) >/dev/null; \
	$(ADB) -s $$SERIAL reverse tcp:6060 tcp:$(GRIMMORY_PORT) >/dev/null; \
	echo "$$SERIAL is ready"

emulator-down:
	@SERIAL=$$($(SERIAL_CMD)); [ -z "$$SERIAL" ] || $(ADB) -s $$SERIAL emu kill

screenshot:
	@SERIAL=$$($(SERIAL_CMD)); [ -n "$$SERIAL" ] || { echo "No emulator running: make emulator-up" >&2; exit 1; }; \
	mkdir -p $(dir $(SHOT)) && $(ADB) -s $$SERIAL exec-out screencap -p > $(SHOT) && echo "Saved $(SHOT)"

test-device: emulator-up
	@SERIAL=$$($(SERIAL_CMD)); \
	ANDROID_SERIAL=$$SERIAL ANDROID_HOME="$(SDK)" $(if $(JAVA_HOME),JAVA_HOME="$(JAVA_HOME)") ./gradlew :app:connectedDebugAndroidTest \
	  -Pandroid.testInstrumentationRunnerArguments.class=$(DEVICE_TESTS)

test-server: emulator-up
	@curl -sf -m 3 http://localhost:$(PORT)/api/v1/auth/setup-status >/dev/null || { echo "Test server isn't running: make server-up" >&2; exit 1; }
	@SERIAL=$$($(SERIAL_CMD)); \
	ANDROID_SERIAL=$$SERIAL ANDROID_HOME="$(SDK)" $(if $(JAVA_HOME),JAVA_HOME="$(JAVA_HOME)") ./gradlew :app:connectedDebugAndroidTest \
	  -Pandroid.testInstrumentationRunnerArguments.class=$(SERVER_TESTS) \
	  -Pandroid.testInstrumentationRunnerArguments.ohrbitServer=http://localhost:3000 \
	  -Pandroid.testInstrumentationRunnerArguments.ohrbitUser=$(ADMIN_USER) \
	  -Pandroid.testInstrumentationRunnerArguments.ohrbitPassword=$(ADMIN_PASS)
