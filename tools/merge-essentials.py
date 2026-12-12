#!/usr/bin/env python3
"""Merge verified domains into essentials-h64.bin.

essentials-h64.bin is a sorted array of 8-byte little-endian FNV-1a 64 hashes, the same format
as the other tables. The original source list for it is not in this repo, so this script adds to
the shipped binary instead of rebuilding it: it reads the current file, adds the hashes of the
domains in the CSV, sorts and writes it back. Re-running is safe, because a domain already in the
table is not added twice.

  python3 tools/merge-essentials.py tools/essentials-egypt-verified.csv

The count and the size in app/src/main/assets/policy/MANIFEST.txt must be updated to match, and
PolicyTest.tableSizesMatchTheManifest fails until they are.
"""
import csv, struct, sys

ASSETS = "app/src/main/assets/policy/essentials-h64.bin"


def fnv(text):
    h = 0xcbf29ce484222325
    for b in text.encode():
        h ^= b
        h = (h * 0x100000001b3) & 0xFFFFFFFFFFFFFFFF
    return h


def main(path):
    data = open(ASSETS, "rb").read()
    values = set(struct.unpack("<%dQ" % (len(data) // 8), data))
    before = len(values)
    domains = []
    for row in csv.DictReader(open(path, encoding="utf-8")):
        domain = (row.get("registrable_domain") or row.get("domain") or "").strip().lower().rstrip(".")
        if domain and domain not in domains:
            domains.append(domain)
    added = [d for d in domains if fnv(d) not in values]
    values |= {fnv(d) for d in domains}
    out = b"".join(struct.pack("<Q", v) for v in sorted(values))
    open(ASSETS, "wb").write(out)
    print("domains %d, added %d, entries %d -> %d, bytes %d" % (
        len(domains), len(added), before, len(values), len(out)))


if __name__ == "__main__":
    main(sys.argv[1])
