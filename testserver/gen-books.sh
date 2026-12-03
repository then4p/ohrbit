#!/usr/bin/env bash
# Generates test audiobooks (tones, not speech) covering the shapes Ohrbit has to handle.
# Existing files are kept, so re-running is cheap. Usage: gen-books.sh <books-dir>
set -euo pipefail
OUT="${1:?books dir}/Audiobooks"
command -v ffmpeg >/dev/null || { echo "ffmpeg is required" >&2; exit 1; }
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT

# chapters <file> <title> <author> <narrator> <chapter-ms> <title-prefix...>  (titles on stdin, one per line)
metadata() {
  local title=$1 author=$2 narrator=$3 len=$4 i=0
  printf ';FFMETADATA1\ntitle=%s\nartist=%s\nalbum=%s\ngenre=Audiobook\ncomposer=%s\n' "$title" "$author" "$title" "$narrator"
  while IFS= read -r ch; do
    printf '[CHAPTER]\nTIMEBASE=1/1000\nSTART=%d\nEND=%d\ntitle=%s\n' $((i * len)) $(((i + 1) * len)) "$ch"
    i=$((i + 1))
  done
}

# 1. Single M4B, 3 chapters x 4 min, with narrator metadata.
D="$OUT/Ada Lovelace/The Orbit of Echoes"; F="$D/The Orbit of Echoes.m4b"
if [ ! -f "$F" ]; then
  mkdir -p "$D"; echo "Generating: The Orbit of Echoes (M4B, 3 chapters)"
  printf 'Chapter 1: Departure\nChapter 2: The Long Coast\nChapter 3: Homecoming\n' |
    metadata "The Orbit of Echoes" "Ada Lovelace" "Narrator Nova" 240000 > "$TMP/m1.txt"
  ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=330:duration=720" -f lavfi -i "anoisesrc=d=720:c=pink:a=0.02" \
    -i "$TMP/m1.txt" -filter_complex "[0][1]amix=inputs=2,volume=0.4" -map_metadata 2 -map_chapters 2 \
    -c:a aac -b:a 64k -movflags +faststart -f mp4 "$F"
fi

# 2. Multi-file MP3, 3 tracks x 3 min (each file becomes a chapter).
D="$OUT/Grace Hopper/Signals in the Fog"
for i in 1 2 3; do
  F="$D/0$i - Part $i.mp3"
  [ -f "$F" ] && continue
  mkdir -p "$D"; echo "Generating: Signals in the Fog part $i (MP3)"
  ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=$((200 + i * 90)):duration=180" -af volume=0.3 \
    -metadata title="Part $i" -metadata artist="Grace Hopper" -metadata album="Signals in the Fog" -metadata track=$i \
    -c:a libmp3lame -b:a 64k "$F"
done

# 3. Long M4B with 100 chapters x 1 min, to test chapter lists and whole-book scrubbing.
D="$OUT/Mary Shelley/A Hundred Small Hours"; F="$D/A Hundred Small Hours.m4b"
if [ ! -f "$F" ]; then
  mkdir -p "$D"; echo "Generating: A Hundred Small Hours (M4B, 100 chapters)"
  for i in $(seq 1 100); do echo "Chapter $i: Hour $i"; done |
    metadata "A Hundred Small Hours" "Mary Shelley" "Narrator Nova" 60000 > "$TMP/m3.txt"
  ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=262:duration=6000:sample_rate=22050" \
    -i "$TMP/m3.txt" -map_metadata 1 -map_chapters 1 -af volume=0.3 -ac 1 -c:a aac -b:a 24k -movflags +faststart -f mp4 "$F"
fi

# 4. Single Ogg Opus file, 20 min: a container that has to be read from its start (and end) before it can seek.
D="$OUT/Alan Turing/The Opus Archive"; F="$D/The Opus Archive.opus"
if [ ! -f "$F" ]; then
  mkdir -p "$D"; echo "Generating: The Opus Archive (Ogg Opus)"
  ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=440:duration=1200:sample_rate=48000" -af volume=0.3 -ac 1 \
    -metadata title="The Opus Archive" -metadata artist="Alan Turing" -metadata album="The Opus Archive" -metadata genre=Audiobook \
    -c:a libopus -b:a 32k "$F"
fi

# Cover art (cover.jpg next to the audio), in distinct colours to exercise the cover-themed player.
cover() {  # cover <book dir> <c0> <c1>
  [ -f "$1/cover.jpg" ] && return
  echo "Generating cover: $(basename "$1")"
  ffmpeg -loglevel error -y -f lavfi -i "gradients=s=800x800:c0=$2:c1=$3:x0=0:y0=0:x1=800:y1=800:d=1" \
    -vf "drawbox=x=120:y=120:w=560:h=560:color=white@0.12:t=fill" -frames:v 1 -update 1 "$1/cover.jpg"
}
cover "$OUT/Ada Lovelace/The Orbit of Echoes" 0x0b3d91 0x1fa2ff
cover "$OUT/Mary Shelley/A Hundred Small Hours" 0x7a1f3d 0xf2a65a
# Signals in the Fog deliberately has no cover, to keep testing the generated fallback.

echo "Test books are in $OUT"
