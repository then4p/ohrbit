#!/usr/bin/env bash
# Waits for the test Audiobookshelf, creates the root user and the Audiobooks library if needed,
# then scans it. Safe to re-run. Usage: bootstrap.sh <base-url> <user> <password>
set -euo pipefail
B="${1%/}"; USER=$2; PASS=$3
json() { python3 -c "import json,sys; d=json.load(sys.stdin); print($1)"; }

printf 'Waiting for Audiobookshelf'
for _ in $(seq 60); do curl -sf -m 2 "$B/status" >/dev/null && break; printf .; sleep 2; done; echo
curl -sf -m 2 "$B/status" >/dev/null || { echo "Server didn't come up; try: make abs-logs" >&2; exit 1; }

if [ "$(curl -s "$B/status" | json 'd.get("isInit")')" != "True" ]; then
  echo "Creating root user '$USER'"
  curl -sf -X POST "$B/init" -H 'content-type: application/json' \
    -d "{\"newRoot\":{\"username\":\"$USER\",\"password\":\"$PASS\"}}" >/dev/null
fi

# Newer versions return accessToken when asked; older ones only token.
TOK=$(curl -sf -X POST "$B/login" -H 'content-type: application/json' -H 'x-return-tokens: true' \
  -d "{\"username\":\"$USER\",\"password\":\"$PASS\"}" | json 'd["user"].get("accessToken") or d["user"]["token"]')
AUTH="authorization: Bearer $TOK"

LIB=$(curl -sf "$B/api/libraries" -H "$AUTH" | json '
next((l["id"] for l in d["libraries"] if l.get("name") == "Audiobooks"), "")')
if [ -z "$LIB" ]; then
  echo "Creating library 'Audiobooks'"
  LIB=$(curl -sf -X POST "$B/api/libraries" -H "$AUTH" -H 'content-type: application/json' \
    -d '{"name":"Audiobooks","folders":[{"fullPath":"/audiobooks/Audiobooks"}],"mediaType":"book"}' | json 'd["id"]')
fi

echo "Scanning library $LIB"
curl -sf -X POST "$B/api/libraries/$LIB/scan" -H "$AUTH" >/dev/null
count() { curl -s "$B/api/libraries/$LIB/items?limit=1" -H "$AUTH" | json 'd["total"]'; }
# Wait until the number of items stops changing.
PREV=-1
for _ in $(seq 30); do sleep 3; N=$(count); [ "$N" = "$PREV" ] && [ "$N" != 0 ] && break; PREV=$N; done
curl -s "$B/api/libraries/$LIB/items?limit=50&sort=media.metadata.title" -H "$AUTH" |
  json '"\n".join("  - %s (%ds)" % (b["media"]["metadata"]["title"], b["media"].get("duration", 0)) for b in d["results"])' |
  { echo 'Books on the server:'; cat; }
