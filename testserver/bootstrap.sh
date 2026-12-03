#!/usr/bin/env bash
# Waits for the test server, creates the admin account and the Audiobooks library if needed,
# then scans it. Safe to re-run. Usage: bootstrap.sh <base-url> <setup-token> <user> <password>
set -euo pipefail
B="${1%/}/api/v1"; SETUP_TOKEN=$2; USER=$3; PASS=$4
json() { python3 -c "import json,sys; d=json.load(sys.stdin); print($1)"; }

printf 'Waiting for BookOrbit'
for _ in $(seq 90); do curl -sf -m 2 "$B/auth/setup-status" >/dev/null && break; printf .; sleep 2; done; echo
curl -sf -m 2 "$B/auth/setup-status" >/dev/null || { echo "Server didn't come up; try: make server-logs" >&2; exit 1; }

if [ "$(curl -s "$B/auth/setup-status" | json 'd.get("needsSetup")')" = "True" ]; then
  echo "Creating admin account '$USER'"
  curl -sf -X POST "$B/auth/setup" -H 'content-type: application/json' -H "x-setup-token: $SETUP_TOKEN" \
    -d "{\"username\":\"$USER\",\"name\":\"Admin\",\"email\":\"admin@example.com\",\"password\":\"$PASS\"}" >/dev/null
fi

TOK=$(curl -sf -X POST "$B/auth/login" -H 'content-type: application/json' \
  -d "{\"username\":\"$USER\",\"password\":\"$PASS\",\"clientKind\":\"native\",\"deviceLabel\":\"make\"}" | json 'd["accessToken"]')
AUTH="authorization: Bearer $TOK"

LIB=$(curl -sf "$B/libraries" -H "$AUTH" | json '
next((str(l["id"]) for l in (d if isinstance(d, list) else d.get("items", [])) if l.get("name") == "Audiobooks"), "")')
if [ -z "$LIB" ]; then
  echo "Creating library 'Audiobooks'"
  LIB=$(curl -sf -X POST "$B/libraries" -H "$AUTH" -H 'content-type: application/json' \
    -d '{"name":"Audiobooks","icon":"headphones","folders":["/books/Audiobooks"],"coverAspectRatio":"1/1"}' | json 'd["id"]')
fi

echo "Scanning library $LIB"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$B/scanner/libraries/$LIB/scan" -H "$AUTH")
case $CODE in 2*|409) ;; *) echo "Scan request failed (HTTP $CODE)" >&2; exit 1 ;; esac  # 409: already scanning
count() { curl -s -X POST "$B/books/query" -H "$AUTH" -H 'content-type: application/json' -d '{"pagination":{"page":0,"size":1}}' | json 'd["total"]'; }
# Wait until the number of books stops changing.
PREV=-1
for _ in $(seq 30); do sleep 3; N=$(count); [ "$N" = "$PREV" ] && [ "$N" != 0 ] && break; PREV=$N; done
curl -s -X POST "$B/books/query" -H "$AUTH" -H 'content-type: application/json' \
  -d '{"sort":[{"field":"title","dir":"asc"}],"pagination":{"page":0,"size":50}}' |
  json '"\n".join("  - " + b["title"] for b in d["items"])' | { echo 'Books on the server:'; cat; }
