#!/usr/bin/env bash
# Waits for the test Grimmory, creates the admin and the Audiobooks library if needed, rescans
# it, and uploads each test audiobook's cover.jpg (Grimmory only reads covers embedded in the
# audio). Safe to re-run. Usage: bootstrap.sh <base-url> <user> <password> <books-dir>
set -euo pipefail
B="${1%/}/api/v1"; USER=$2; PASS=$3; BOOKS=$4
json() { python3 -c "import json,sys; d=json.load(sys.stdin); print($1)"; }

printf 'Waiting for Grimmory'
for _ in $(seq 90); do curl -sf -m 2 "$B/healthcheck" >/dev/null && break; printf .; sleep 2; done; echo
curl -sf -m 2 "$B/healthcheck" >/dev/null || { echo "Server didn't come up; try: make grimmory-logs" >&2; exit 1; }

if [ "$(curl -s "$B/setup/status" | json 'd.get("data")')" != "True" ]; then
  echo "Creating admin '$USER'"
  curl -sf -X POST "$B/setup" -H 'content-type: application/json' \
    -d "{\"username\":\"$USER\",\"email\":\"$USER@example.invalid\",\"name\":\"Admin\",\"password\":\"$PASS\"}" >/dev/null
fi

TOK=$(curl -sf -X POST "$B/auth/login" -H 'content-type: application/json' \
  -d "{\"username\":\"$USER\",\"password\":\"$PASS\"}" | json 'd["accessToken"]')
AUTH="authorization: Bearer $TOK"

LIB=$(curl -sf "$B/libraries" -H "$AUTH" | json 'next((str(l["id"]) for l in d if l.get("name") == "Audiobooks"), "")')
if [ -z "$LIB" ]; then
  echo "Creating library 'Audiobooks'"
  LIB=$(curl -sf -X POST "$B/libraries" -H "$AUTH" -H 'content-type: application/json' \
    -d '{"name":"Audiobooks","paths":[{"path":"/books/Audiobooks"}],"watch":false}' | json 'd["id"]')
else
  echo "Scanning library $LIB"
  curl -sf -X PUT "$B/libraries/$LIB/refresh" -H "$AUTH" >/dev/null
fi

count() { curl -s "$B/books" -H "$AUTH" | json 'len(d)'; }
# Wait until the number of books stops changing.
PREV=-1
for _ in $(seq 30); do sleep 3; N=$(count); [ "$N" = "$PREV" ] && [ "$N" != 0 ] && break; PREV=$N; done

# Upload covers that are next to the audio but not yet on the server.
curl -s "$B/books" -H "$AUTH" | json '"\n".join("%d\t%s" % (b["id"], b["primaryFile"]["filePath"]) for b in d
  if b.get("primaryFile", {}).get("bookType") == "AUDIOBOOK" and not b["metadata"].get("audiobookCoverUpdatedOn"))' |
while IFS=$'\t' read -r ID FILE; do
  [ -n "$ID" ] || continue
  DIR="$BOOKS/${FILE#/books/}"; [ -d "$DIR" ] || DIR=$(dirname "$DIR")
  if [ -f "$DIR/cover.jpg" ]; then
    echo "Uploading the cover of book $ID"
    curl -sf -X POST "$B/books/$ID/metadata/audiobook-cover/upload" -H "$AUTH" -F "file=@$DIR/cover.jpg" >/dev/null
  fi
done

curl -s "$B/books" -H "$AUTH" |
  json '"\n".join("  - %s (%s)" % (b["metadata"].get("title"), b["primaryFile"]["bookType"].lower()) for b in sorted(d, key=lambda b: b["metadata"].get("title") or ""))' |
  { echo 'Books on the server:'; cat; }
