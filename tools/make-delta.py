#!/usr/bin/env python3
"""
Fast rolling-window XGP1 binary delta generator & verifier for XGate Android APKs.
Format (gzipped):
  "XGP1" (4B) + expected_new_size (uint64 BE)
  Repeated ops:
    0x01 COPY: old_offset (uint64 BE) + length (uint32 BE)
    0x02 DATA: length (uint32 BE) + literal bytes
    0x00 END
"""
import gzip
import hashlib
import io
import os
import struct
import sys
import zlib

BLOCK = 1024
STEP = 512
OP_END = 0x00
OP_COPY = 0x01
OP_DATA = 0x02


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def build_index(old: bytes) -> dict:
    idx = {}
    limit = len(old) - BLOCK
    pos = 0
    while pos <= limit:
        fp = (zlib.adler32(old[pos : pos + BLOCK]) & 0xFFFFFFFF, old[pos : pos + 8])
        if fp not in idx:
            idx[fp] = pos
        pos += STEP
    return idx


def make_delta(old_path: str, new_path: str, out_path: str) -> dict:
    with open(old_path, "rb") as f:
        old = f.read()
    with open(new_path, "rb") as f:
        new = f.read()

    old_len = len(old)
    new_len = len(new)
    idx = build_index(old)

    ops_buf = io.BytesIO()
    ops_buf.write(b"XGP1")
    ops_buf.write(struct.pack(">Q", new_len))

    pending = bytearray()

    def flush_data():
        if pending:
            ops_buf.write(bytes([OP_DATA]))
            ops_buf.write(struct.pack(">I", len(pending)))
            ops_buf.write(pending)
            pending.clear()

    pos = 0
    limit = new_len - BLOCK
    copied_bytes = 0

    while pos <= limit:
        fp = (zlib.adler32(new[pos : pos + BLOCK]) & 0xFFFFFFFF, new[pos : pos + 8])
        old_pos = idx.get(fp)
        if old_pos is not None and old[old_pos : old_pos + BLOCK] == new[pos : pos + BLOCK]:
            # Expand match backward into pending literal tail if possible
            back = 0
            max_back = min(len(pending), old_pos)
            while back < max_back and old[old_pos - back - 1] == pending[-back - 1]:
                back += 1
            if back > 0:
                del pending[-back:]
                old_pos -= back
                pos -= back

            # Flush any unmatched literal bytes before COPY
            flush_data()

            # Expand match forward greedily
            match_len = BLOCK + back
            max_len = min(old_len - old_pos, new_len - pos)
            # Fast coarse jump in 4KB blocks
            while match_len + 4096 <= max_len and old[old_pos + match_len : old_pos + match_len + 4096] == new[pos + match_len : pos + match_len + 4096]:
                match_len += 4096
            while match_len + 64 <= max_len and old[old_pos + match_len : old_pos + match_len + 64] == new[pos + match_len : pos + match_len + 64]:
                match_len += 64
            while match_len < max_len and old[old_pos + match_len] == new[pos + match_len]:
                match_len += 1

            # Split huge COPY into uint32-safe chunks (<= 16 MB)
            rem = match_len
            cur_old = old_pos
            while rem > 0:
                chunk = min(rem, 16 * 1024 * 1024)
                ops_buf.write(bytes([OP_COPY]))
                ops_buf.write(struct.pack(">QI", cur_old, chunk))
                cur_old += chunk
                rem -= chunk

            copied_bytes += match_len
            pos += match_len
        else:
            pending.append(new[pos])
            pos += 1
            if len(pending) >= 4 * 1024 * 1024:
                flush_data()

    if pos < new_len:
        pending.extend(new[pos:])
    flush_data()
    ops_buf.write(bytes([OP_END]))

    raw_patch = ops_buf.getvalue()
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with gzip.open(out_path, "wb", compresslevel=9) as gz:
        gz.write(raw_patch)

    with open(out_path, "rb") as f:
        patch_bytes = f.read()

    # Round-trip self-verification
    rebuilt = apply_delta_bytes(old, patch_bytes)
    expected_sha = sha256_bytes(new)
    rebuilt_sha = sha256_bytes(rebuilt)
    if rebuilt_sha != expected_sha:
        os.remove(out_path)
        raise RuntimeError(f"Delta verification failed! {rebuilt_sha} != {expected_sha}")

    return {
        "fromSha256": sha256_bytes(old),
        "toSha256": expected_sha,
        "patchSha256": sha256_bytes(patch_bytes),
        "patchSizeBytes": len(patch_bytes),
        "oldSizeBytes": old_len,
        "newSizeBytes": new_len,
        "copiedRatio": round(copied_bytes / max(1, new_len), 4),
    }


def apply_delta_bytes(old: bytes, patch_gzip: bytes) -> bytes:
    raw = gzip.decompress(patch_gzip)
    bio = io.BytesIO(raw)
    magic = bio.read(4)
    if magic != b"XGP1":
        raise ValueError("Invalid magic")
    (expected_size,) = struct.unpack(">Q", bio.read(8))
    out = bytearray()
    while True:
        b = bio.read(1)
        if not b or b[0] == OP_END:
            break
        op = b[0]
        if op == OP_COPY:
            off, ln = struct.unpack(">QI", bio.read(12))
            out.extend(old[off : off + ln])
        elif op == OP_DATA:
            (ln,) = struct.unpack(">I", bio.read(4))
            out.extend(bio.read(ln))
        else:
            raise ValueError(f"Unknown opcode {op}")
    if len(out) != expected_size:
        raise ValueError(f"Size mismatch {len(out)} != {expected_size}")
    return bytes(out)


if __name__ == "__main__":
    if len(sys.argv) != 4:
        print("Usage: make-delta.py <old.apk> <new.apk> <out.xpatch>")
        sys.exit(2)
    info = make_delta(sys.argv[1], sys.argv[2], sys.argv[3])
    print(f"OK patch={info['patchSizeBytes']} bytes ({info['patchSizeBytes']/1048576:.2f} MB) copied={info['copiedRatio']*100:.1f}% sha256={info['patchSha256']}")
