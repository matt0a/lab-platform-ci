"""Provenance of text-csv.v1.hex: one stored object in the file store's format version 1.

NOT RUN BY THE BUILD. It was run once by hand (Python 3.13, 14 Dec 2026) to write the fixture beside it, and is kept
as the record of how the bytes were made. It implements the layout of plan Amendment 19, change (c), by itself: it
shares no code with the Java reader or writer (ObjectFileFormat), so a change of the Java format that keeps reader and
writer in step (for example both little-endian) still fails the fixture tests.

Layout (big-endian), 160 bytes of header, then the content:
  offset   0, 8 bytes   marker, the ASCII text NPOBJECT
  offset   8, 4 bytes   format version, 1
  offset  12, 8 bytes   content length in bytes
  offset  20, 32 bytes  SHA-256 of the content
  offset  52, 2 bytes   length of the content type in bytes (1 to 100)
  offset  54, 100 bytes content type, US-ASCII, padded with zero bytes
  offset 154, 2 bytes   reserved, zero
  offset 156, 4 bytes   CRC32C (Castagnoli) of bytes 0 to 155

Usage: python make_fixture.py > text-csv.v1.hex
"""

import hashlib
import struct

CONTENT = b"week,count\n1,3\n"
CONTENT_TYPE = b"text/csv"


def crc32c_table():
    # Reflected Castagnoli polynomial 0x1EDC6F41, reversed: 0x82F63B78.
    table = []
    for byte in range(256):
        crc = byte
        for _ in range(8):
            crc = (crc >> 1) ^ 0x82F63B78 if crc & 1 else crc >> 1
        table.append(crc)
    return table


TABLE = crc32c_table()


def crc32c(data):
    crc = 0xFFFFFFFF
    for byte in data:
        crc = TABLE[(crc ^ byte) & 0xFF] ^ (crc >> 8)
    return crc ^ 0xFFFFFFFF


def object_file(content, content_type):
    assert 1 <= len(content_type) <= 100
    head = struct.pack(
        ">8sIQ32sH100sH",
        b"NPOBJECT",
        1,
        len(content),
        hashlib.sha256(content).digest(),
        len(content_type),
        content_type.ljust(100, b"\0"),
        0,
    )
    assert len(head) == 156
    header = head + struct.pack(">I", crc32c(head))
    assert len(header) == 160
    return header + content


# Known CRC32C values: the catalogue check value for "123456789", and RFC 3720 appendix B.4's 32 zero bytes (whose
# CRC the RFC prints as the bytes aa 36 91 8a, least significant first).
assert crc32c(b"123456789") == 0xE3069283
assert crc32c(bytes(32)) == 0x8A9136AA

if __name__ == "__main__":
    data = object_file(CONTENT, CONTENT_TYPE)
    for start in range(0, len(data), 32):
        print(data[start : start + 32].hex())
