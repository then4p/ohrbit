# Replaces an Ogg Opus file's OpusTags packet with the given Vorbis comments and an embedded cover.
# Usage: opus-tags.py <in.opus> <out.opus> <cover file> <cover mime> <comments file, one KEY=value per line>
#
# The comment packet is written as-is, in the file's order, so tag order and key case are exactly as
# given. With a cover the packet runs over several Ogg pages, which readers have to reassemble.
import base64, struct, sys, zlib

src, dst, cover_path, mime, comments_path = sys.argv[1:]

# Ogg's CRC-32: polynomial 0x04c11db7, not reflected, initial value 0 (unlike zlib's).
TABLE = []
for i in range(256):
    r = i << 24
    for _ in range(8):
        r = ((r << 1) ^ 0x04C11DB7) if r & 0x80000000 else r << 1
    TABLE.append(r & 0xFFFFFFFF)

def crc(data):
    c = 0
    for b in data:
        c = ((c << 8) ^ TABLE[((c >> 24) ^ b) & 0xFF]) & 0xFFFFFFFF
    return c

def pages(data):
    pos = 0
    while pos < len(data):
        assert data[pos:pos + 4] == b"OggS", "not an Ogg page at %d" % pos
        n = data[pos + 26]
        lacing = data[pos + 27:pos + 27 + n]
        body = pos + 27 + n
        end = body + sum(lacing)
        yield dict(type=data[pos + 5], granule=data[pos + 6:pos + 14], serial=data[pos + 14:pos + 18],
                   lacing=lacing, body=data[body:end])
        pos = end

def page(header_type, granule, serial, seq, lacing, body):
    head = b"OggS\0" + bytes([header_type]) + granule + serial + struct.pack("<I", seq) + b"\0\0\0\0" + bytes([len(lacing)]) + bytes(lacing)
    raw = head + body
    return raw[:22] + struct.pack("<I", crc(raw)) + raw[26:]

data = open(src, "rb").read()
all_pages = list(pages(data))
# Page 0 holds OpusHead; the old OpusTags packet runs until a page that completes a packet ending
# in a lacing value under 255. Audio starts on the page after that.
first_audio = 1
while all_pages[first_audio]["lacing"][-1] == 255:
    first_audio += 1
first_audio += 1
serial = all_pages[0]["serial"]

pic = open(cover_path, "rb").read()
block = struct.pack(">I", 3) + struct.pack(">I", len(mime)) + mime.encode() + struct.pack(">I", 0) \
    + struct.pack(">IIIII", 0, 0, 0, 0, len(pic)) + pic
comments = [l for l in open(comments_path, encoding="utf-8").read().splitlines() if l]
comments.append("METADATA_BLOCK_PICTURE=" + base64.b64encode(block).decode())
vendor = b"ohrbit test generator"
packet = b"OpusTags" + struct.pack("<I", len(vendor)) + vendor + struct.pack("<I", len(comments))
for c in comments:
    b = c.encode("utf-8")
    packet += struct.pack("<I", len(b)) + b

# Lace the packet: 255-byte segments, then a final shorter one (0 if it divides evenly); 255 segments a page.
segs = [255] * (len(packet) // 255) + [len(packet) % 255]
out, seq, off = [page(all_pages[0]["type"], all_pages[0]["granule"], serial, 0, all_pages[0]["lacing"], all_pages[0]["body"])], 1, 0
for i in range(0, len(segs), 255):
    chunk = segs[i:i + 255]
    size = sum(chunk)
    out.append(page(0 if i == 0 else 1, b"\0" * 8, serial, seq, chunk, packet[off:off + size]))
    off += size
    seq += 1
header_pages = seq - 1
for p in all_pages[first_audio:]:
    out.append(page(p["type"], p["granule"], serial, seq, p["lacing"], p["body"]))
    seq += 1
open(dst, "wb").write(b"".join(out))
print("OpusTags: %d bytes over %d pages, %d comments, cover %d bytes" % (len(packet), header_pages, len(comments), len(pic)))
