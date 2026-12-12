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

# 4. Single Ogg Opus file, 3 hr: a long unchaptered container that exercises the zoomed seek bar and must be read from its start (and end) before it can seek.
D="$OUT/Alan Turing/The Opus Archive"; F="$D/The Opus Archive.opus"
if [ ! -f "$F" ]; then
  mkdir -p "$D"; echo "Generating: The Opus Archive (Ogg Opus, 3 hr)"
  ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=440:duration=10800:sample_rate=48000" -af volume=0.3 -ac 1 \
    -metadata title="The Opus Archive" -metadata artist="Alan Turing" -metadata album="The Opus Archive" -metadata genre=Audiobook \
    -c:a libopus -b:a 16k "$F"
fi

# epub <file> <title> <author> <chapter titles...>: a minimal valid EPUB 3, one short page per chapter.
epub() {
  [ -f "$1" ] && return
  echo "Generating EPUB: $2"
  python3 -I - "$@" <<'PY'
import sys, zipfile, html
out, title, author, *chapters = sys.argv[1:]
e = html.escape
page = lambda t, body: ('<?xml version="1.0" encoding="utf-8"?>\n<html xmlns="http://www.w3.org/1999/xhtml" '
    'xmlns:epub="http://www.idpf.org/2007/ops"><head><title>%s</title></head><body>%s</body></html>' % (e(t), body))
with zipfile.ZipFile(out, "w") as z:
    z.writestr("mimetype", "application/epub+zip", compress_type=zipfile.ZIP_STORED)  # must come first, uncompressed
    z.writestr("META-INF/container.xml", '<?xml version="1.0"?><container version="1.0" '
        'xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" '
        'media-type="application/oebps-package+xml"/></rootfiles></container>', compress_type=zipfile.ZIP_DEFLATED)
    items = "".join('<item id="c%d" href="c%d.xhtml" media-type="application/xhtml+xml"/>' % (i, i) for i in range(len(chapters)))
    spine = "".join('<itemref idref="c%d"/>' % i for i in range(len(chapters)))
    z.writestr("OEBPS/content.opf", '<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" '
        'version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">'
        '<dc:identifier id="id">urn:ohrbit-test:%s</dc:identifier><dc:title>%s</dc:title><dc:creator>%s</dc:creator>'
        '<dc:language>en</dc:language><meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata>'
        '<manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>%s</manifest>'
        '<spine>%s</spine></package>' % (e(title.replace(" ", "-")), e(title), e(author), items, spine),
        compress_type=zipfile.ZIP_DEFLATED)
    toc = "".join('<li><a href="c%d.xhtml">%s</a></li>' % (i, e(t)) for i, t in enumerate(chapters))
    z.writestr("OEBPS/nav.xhtml", page(title, '<nav epub:type="toc"><ol>%s</ol></nav>' % toc), compress_type=zipfile.ZIP_DEFLATED)
    for i, t in enumerate(chapters):
        z.writestr("OEBPS/c%d.xhtml" % i, page(t, "<h1>%s</h1><p>A page of %s, generated for testing.</p>" % (e(t), e(title))),
            compress_type=zipfile.ZIP_DEFLATED)
PY
}

# 5. M4B with the same book as an EPUB next to it (the read-along shape): Grimmory makes one of the two
#    the book's main file and the other an alternative format; either way it is an audiobook.
D="$OUT/Hedy Lamarr/The Paper Planetarium"; F="$D/The Paper Planetarium.m4b"
if [ ! -f "$F" ]; then
  mkdir -p "$D"; echo "Generating: The Paper Planetarium (M4B, 2 chapters, with EPUB)"
  printf 'Chapter 1: Folding\nChapter 2: Unfolding\n' |
    metadata "The Paper Planetarium" "Hedy Lamarr" "Narrator Nova" 150000 > "$TMP/m5.txt"
  ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=392:duration=300" -i "$TMP/m5.txt" \
    -map_metadata 1 -map_chapters 1 -af volume=0.3 -ac 1 -c:a aac -b:a 32k -movflags +faststart -f mp4 "$F"
fi
epub "$D/The Paper Planetarium.epub" "The Paper Planetarium" "Hedy Lamarr" "Chapter 1: Folding" "Chapter 2: Unfolding"

# 6. A single MP3 without chapters, with an EPUB next to it.
D="$OUT/Rosalind Franklin/Letters from the Lighthouse"; F="$D/Letters from the Lighthouse.mp3"
if [ ! -f "$F" ]; then
  mkdir -p "$D"; echo "Generating: Letters from the Lighthouse (single MP3, with EPUB)"
  ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=494:duration=240" -af volume=0.3 -ac 1 \
    -metadata title="Letters from the Lighthouse" -metadata artist="Rosalind Franklin" \
    -metadata album="Letters from the Lighthouse" -metadata genre=Audiobook -c:a libmp3lame -b:a 48k "$F"
fi
epub "$D/Letters from the Lighthouse.epub" "Letters from the Lighthouse" "Rosalind Franklin" "Letter 1" "Letter 2" "Letter 3"

# 7. An EPUB with no audio at all: an ebook, which Ohrbit must not list.
D="$OUT/Katherine Johnson/A Book Without Sound"; mkdir -p "$D"
epub "$D/A Book Without Sound.epub" "A Book Without Sound" "Katherine Johnson" "Silence" "More Silence"

# 8. One book as two files in one folder: an M4B (64 kbps) and a smaller Ogg Opus (24 kbps) of the same
#    20 min, 4 chapters. Ohrbit should play the smaller file, not both one after the other.
D="$OUT/Lise Meitner/Zwei Fassungen"
if [ ! -f "$D/Zwei Fassungen.opus" ]; then
  mkdir -p "$D"; echo "Generating: Zwei Fassungen (M4B and Opus of the same book)"
  printf 'Teil %s\n' Eins Zwei Drei Vier | metadata "Zwei Fassungen" "Lise Meitner" "Narrator Nova" 300000 > "$TMP/m9.txt"
  ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=392:duration=1200:sample_rate=48000" \
    -i "$TMP/m9.txt" -map_metadata 1 -map_chapters 1 -af volume=0.3 -ac 1 -c:a aac -b:a 64k -movflags +faststart -f mp4 "$D/Zwei Fassungen.m4b"
  ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=392:duration=1200:sample_rate=48000" \
    -i "$TMP/m9.txt" -map_metadata 1 -map_chapters 1 -af volume=0.3 -ac 1 -c:a libopus -b:a 24k "$D/Zwei Fassungen.opus"
fi

# 9. Ogg Opus with chapters in CHAPTERxxx Vorbis comments and an AVIF cover in METADATA_BLOCK_PICTURE,
#    75 min, 12 chapters. The tags are written out of order with mixed-case keys and UTF-8 names, and the
#    cover makes the OpusTags packet span several Ogg pages. No cover.jpg: the embedded one is the only cover.
D="$OUT/Emmy Noether/Die Uhr im Wohnzimmer"; F="$D/Die Uhr im Wohnzimmer.opus"
if [ ! -f "$F" ]; then
  mkdir -p "$D"; echo "Generating: Die Uhr im Wohnzimmer (Ogg Opus, CHAPTER tags, AVIF cover)"
  ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=349:duration=4500:sample_rate=48000" -af volume=0.3 -ac 1 \
    -map_metadata -1 -c:a libopus -b:a 16k "$TMP/plain.opus"
  ffmpeg -loglevel error -y -f lavfi -i "gradients=s=1200x1200:c0=0x2d1b4e:c1=0xe8a33d:x0=0:y0=0:x1=1200:y1=1200:d=1" \
    -vf "drawbox=x=180:y=180:w=840:h=840:color=white@0.15:t=fill,noise=alls=16:allf=u" \
    -frames:v 1 -pix_fmt yuv420p -c:v libaom-av1 -still-picture 1 -crf 24 "$TMP/cover.avif"
  # Chapter starts in ms; written below in shuffled order, so readers must sort by index.
  python3 -I - "$TMP/tags.txt" <<'PY'
import sys
starts = [0, 149081, 512340, 901777, 1333002, 1799500, 2250125, 2702999, 3150450, 3599999, 3905321, 4260800]
names = ["Intro", "Vorwort", "Kapitel 1: Ankunft", "Kapitel 2: Die Treppe", "Kapitel 3: Über den Dächern",
         "Kapitel 4: Müßiggang", "Kapitel 5: Das Pendel", "Kapitel 6: Zahnräder", "Kapitel 7: Nachtschicht",
         "Kapitel 8: Stillstand", "Kapitel 9: Aufziehen", "Epilog Im Wohnzimmer"]
fmt = lambda ms: "%02d:%02d:%02d.%03d" % (ms // 3600000, ms // 60000 % 60, ms // 1000 % 60, ms % 1000)
lines = ["TITLE=Die Uhr im Wohnzimmer", "artist=Emmy Noether", "ALBUMARTIST=Emmy Noether",
         "Album=Die Uhr im Wohnzimmer", "GENRE=Audiobook"]
for i in [7, 0, 11, 3, 1, 9, 5, 2, 10, 4, 8, 6]:
    key = "CHAPTER%03d" % i if i % 2 == 0 else "chapter%03d" % i
    lines += [key + "=" + fmt(starts[i]), key + ("NAME" if i % 2 == 0 else "name") + "=" + names[i]]
open(sys.argv[1], "w", encoding="utf-8").write("\n".join(lines) + "\n")
PY
  python3 -I "$(dirname "$0")/opus-tags.py" "$TMP/plain.opus" "$F" "$TMP/cover.avif" image/avif "$TMP/tags.txt"
fi

# 10. A read-along kept as three files: an M4B, an Opus of the same audio, and an EPUB 3 whose sentences
#     are synced to narration (media overlays, as Storyteller makes them), 3 chapters x 60 s, one sentence
#     every 10 s. The server counts the audio twice; Ohrbit plays one file and keeps all three in step.
D="$OUT/Chien-Shiung Wu/Drei Fassungen"
if [ ! -f "$D/Drei Fassungen.epub" ]; then
  mkdir -p "$D"; echo "Generating: Drei Fassungen (M4B, Opus and a read-along EPUB of the same book)"
  printf 'Kapitel %s\n' Eins Zwei Drei | metadata "Drei Fassungen" "Chien-Shiung Wu" "Narrator Nova" 60000 > "$TMP/m10.txt"
  ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=330:duration=180:sample_rate=48000" \
    -i "$TMP/m10.txt" -map_metadata 1 -map_chapters 1 -af volume=0.3 -ac 1 -c:a aac -b:a 64k -movflags +faststart -f mp4 "$D/Drei Fassungen.m4b"
  ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=330:duration=180:sample_rate=48000" \
    -i "$TMP/m10.txt" -map_metadata 1 -map_chapters 1 -af volume=0.3 -ac 1 -c:a libopus -b:a 24k "$D/Drei Fassungen.opus"
  for i in 0 1 2; do
    ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=330:duration=60:sample_rate=22050" -af volume=0.3 -ac 1 \
      -c:a libmp3lame -b:a 16k "$TMP/a$i.mp3"
  done
  python3 -I - "$D/Drei Fassungen.epub" "$TMP" <<'PY'
import sys, zipfile
out, tmp = sys.argv[1:]
chapters = ["Kapitel Eins", "Kapitel Zwei", "Kapitel Drei"]
sentences, clip = 6, 10
words = ["Der", "Zähler", "tickt", "leise", "im", "Labor", "und", "die", "Messung", "läuft", "weiter"]
fmt = lambda s: "0:%02d:%02d.000" % (s // 60, s % 60)
head = '<?xml version="1.0" encoding="utf-8"?>\n'
D = zipfile.ZIP_DEFLATED
with zipfile.ZipFile(out, "w") as z:
    z.writestr("mimetype", "application/epub+zip", compress_type=zipfile.ZIP_STORED)
    z.writestr("META-INF/container.xml", '<?xml version="1.0"?><container version="1.0" '
        'xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" '
        'media-type="application/oebps-package+xml"/></rootfiles></container>', compress_type=D)
    items, spine, metas = [], [], []
    for c, title in enumerate(chapters):
        body = "<h1>%s</h1><p>" % title + " ".join(
            '<span id="s%d-%d">Satz %d: %s.</span>' % (c, n, n + 1, " ".join(words[(c + n + k) % len(words)] for k in range(6)))
            for n in range(sentences)) + "</p>"
        z.writestr("OEBPS/c%d.xhtml" % c, head + '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">'
            '<head><title>%s</title></head><body>%s</body></html>' % (title, body), compress_type=D)
        pars = "".join('<par id="p%d-%d"><text src="c%d.xhtml#s%d-%d"/><audio src="audio/a%d.mp3" clipBegin="%s" clipEnd="%s"/></par>'
            % (c, n, c, c, n, c, fmt(n * clip), fmt((n + 1) * clip)) for n in range(sentences))
        z.writestr("OEBPS/c%d.smil" % c, head + '<smil xmlns="http://www.w3.org/ns/SMIL" xmlns:epub="http://www.idpf.org/2007/ops" '
            'version="3.0"><body><seq id="q%d" epub:textref="c%d.xhtml">%s</seq></body></smil>' % (c, c, pars), compress_type=D)
        z.write("%s/a%d.mp3" % (tmp, c), "OEBPS/audio/a%d.mp3" % c, compress_type=zipfile.ZIP_STORED)
        items += ['<item id="c%d" href="c%d.xhtml" media-type="application/xhtml+xml" media-overlay="m%d"/>' % (c, c, c),
                  '<item id="m%d" href="c%d.smil" media-type="application/smil+xml"/>' % (c, c),
                  '<item id="a%d" href="audio/a%d.mp3" media-type="audio/mpeg"/>' % (c, c)]
        spine.append('<itemref idref="c%d"/>' % c)
        metas.append('<meta property="media:duration" refines="#m%d">%s</meta>' % (c, fmt(sentences * clip)))
    toc = "".join('<li><a href="c%d.xhtml">%s</a></li>' % (i, t) for i, t in enumerate(chapters))
    z.writestr("OEBPS/nav.xhtml", head + '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">'
        '<head><title>Drei Fassungen</title></head><body><nav epub:type="toc"><ol>%s</ol></nav></body></html>' % toc, compress_type=D)
    z.writestr("OEBPS/content.opf", head + '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id" '
        'prefix="media: http://www.idpf.org/epub/vocab/overlays/#"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">'
        '<dc:identifier id="id">urn:ohrbit-test:Drei-Fassungen</dc:identifier><dc:title>Drei Fassungen</dc:title>'
        '<dc:creator>Chien-Shiung Wu</dc:creator><dc:language>de</dc:language>'
        '<meta property="dcterms:modified">2026-01-01T00:00:00Z</meta>'
        '<meta property="media:duration">%s</meta>%s<meta property="media:active-class">-epub-media-overlay-active</meta>'
        '</metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>%s</manifest>'
        '<spine>%s</spine></package>' % (fmt(len(chapters) * sentences * clip), "".join(metas), "".join(items), "".join(spine)),
        compress_type=D)
PY
fi

# Series: The Orbit of Echoes (#1) and The Paper Planetarium (#2) belong to "The Orbit Cycle", so
# the series pages and the player's series swipe have something to show. Every server reads it from
# somewhere else, so it goes in all of them; each step is skipped once done, books made earlier included.
#   Audiobookshelf: metadata.opf next to the book.  BookOrbit: show/episode_sort in the M4B, and the
#   EPUB's OPF for a book it files under its EPUB.  Grimmory: grouping and track in the M4B.
series() {  # series <book dir> <series name> <position>
  local dir=$1 name=$2 n=$3 f
  if [ ! -f "$dir/metadata.opf" ]; then
    echo "Adding series to: $(basename "$dir")"
    cat > "$dir/metadata.opf" <<OPF
<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
    <dc:identifier id="id">urn:ohrbit-test:$(basename "$dir" | tr ' ' -)</dc:identifier>
    <dc:title>$(basename "$dir")</dc:title>
    <dc:creator opf:role="aut">$(basename "$(dirname "$dir")")</dc:creator>
    <dc:language>en</dc:language>
    <meta name="calibre:series" content="$name"/>
    <meta name="calibre:series_index" content="$n"/>
  </metadata>
</package>
OPF
  fi
  for f in "$dir"/*.m4b; do
    [ -f "$f" ] || continue
    ffprobe -v error -show_entries format_tags=show -of csv=p=0 "$f" | grep -q . && continue
    # Plain iTunes atoms (no use_metadata_tags, which would hide them from Grimmory's tag reader).
    ffmpeg -loglevel error -y -i "$f" -map 0 -map_metadata 0 -map_chapters 0 -c copy \
      -metadata grouping="$name" -metadata show="$name" -metadata episode_sort="$n" -metadata track="$n" \
      -movflags +faststart -f mp4 "$TMP/series.m4b" && mv "$TMP/series.m4b" "$f"
  done
  for f in "$dir"/*.epub; do
    [ -f "$f" ] || continue
    python3 -I - "$f" "$name" "$n" <<'PY'
import sys, zipfile, html, os
path, name, n = sys.argv[1:]
with zipfile.ZipFile(path) as z:
    files = [(i, z.read(i.filename)) for i in z.infolist()]
opf = next(i for i, (info, _) in enumerate(files) if info.filename.endswith(".opf"))
text = files[opf][1].decode()
if "calibre:series" in text: sys.exit()
meta = ('<meta name="calibre:series" content="%s"/><meta name="calibre:series_index" content="%s"/>'
        '<meta property="belongs-to-collection" id="series">%s</meta>'
        '<meta refines="#series" property="collection-type">series</meta>'
        '<meta refines="#series" property="group-position">%s</meta>' % (html.escape(name), n, html.escape(name), n))
files[opf] = (files[opf][0], text.replace("</metadata>", meta + "</metadata>").encode())
with zipfile.ZipFile(path + ".tmp", "w") as z:
    for info, data in files: z.writestr(info, data)
os.replace(path + ".tmp", path)
PY
  done
}
series "$OUT/Ada Lovelace/The Orbit of Echoes" "The Orbit Cycle" 1
series "$OUT/Hedy Lamarr/The Paper Planetarium" "The Orbit Cycle" 2

# Cover art (cover.jpg next to the audio), in distinct colours to exercise the cover-themed player.
cover() {  # cover <book dir> <c0> <c1>
  [ -f "$1/cover.jpg" ] && return
  echo "Generating cover: $(basename "$1")"
  ffmpeg -loglevel error -y -f lavfi -i "gradients=s=800x800:c0=$2:c1=$3:x0=0:y0=0:x1=800:y1=800:d=1" \
    -vf "drawbox=x=120:y=120:w=560:h=560:color=white@0.12:t=fill" -frames:v 1 -update 1 "$1/cover.jpg"
}
cover "$OUT/Ada Lovelace/The Orbit of Echoes" 0x0b3d91 0x1fa2ff
cover "$OUT/Mary Shelley/A Hundred Small Hours" 0x7a1f3d 0xf2a65a
cover "$OUT/Hedy Lamarr/The Paper Planetarium" 0x1d5c4a 0x9be7c4
cover "$OUT/Alan Turing/The Opus Archive" 0x0d47ff 0xe51c23
# Signals in the Fog deliberately has no cover, to keep testing the generated fallback.

echo "Test books are in $OUT"
