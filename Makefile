# Test tooling for Ohrbit. Needs docker (with compose), ffmpeg, curl and python3.
#
#   make server-up      generate test books, start a local BookOrbit, create the admin and library
#   make books          (re)generate missing test audiobooks
#   make scan           rescan the library after adding books
#   make server-down    stop the server (data is kept); run it as soon as testing is done
#   make server-reset   stop and delete all server data (books are kept)
#
# The server never restarts on its own, so it is only up between server-up and server-down.
# Then sign in from Ohrbit with the address below (emulator: 10.0.2.2:3000, phone: this PC's LAN IP).

TS          := testserver
PORT        ?= 3000
ADMIN_USER  ?= admin
ADMIN_PASS  ?= Orbit-Test-2026
SETUP_TOKEN := orbit-local-setup-token-0123456789abcdef
COMPOSE     := docker compose --project-directory $(TS) -f $(TS)/docker-compose.yml
LAN_IP      := $(shell ip route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<NF;i++) if($$i=="src") print $$(i+1)}')

.PHONY: help books server-up server-down server-reset server-logs scan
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
	@mkdir -p $(TS)/data/app $(TS)/data/postgres
	$(COMPOSE) up -d
	@$(TS)/bootstrap.sh http://localhost:$(PORT) $(SETUP_TOKEN) $(ADMIN_USER) $(ADMIN_PASS)
	@echo
	@echo "BookOrbit is running. Sign in as $(ADMIN_USER) / $(ADMIN_PASS) at:"
	@echo "  emulator:  10.0.2.2:$(PORT)"
	@echo "  phone:     $(LAN_IP):$(PORT)   (same Wi-Fi; allow port $(PORT) in your firewall)"
	@echo "  browser:   http://localhost:$(PORT)"

scan: books
	@$(TS)/bootstrap.sh http://localhost:$(PORT) $(SETUP_TOKEN) $(ADMIN_USER) $(ADMIN_PASS)

server-down:
	$(COMPOSE) down

server-logs:
	$(COMPOSE) logs -f --tail=100 app

server-reset:
	$(COMPOSE) down -v
	@# Postgres files are owned by the container's user, so delete them from inside a container.
	docker run --rm --entrypoint sh -v "$(CURDIR)/$(TS)/data:/d" pgvector/pgvector:pg18 -c 'rm -rf /d/app /d/postgres'
	rm -f $(TS)/.env
