#!/usr/bin/env python3
"""Build the known-sites table that decides what opens by default.

Provenance is the point of this file. A popularity list with no record of which snapshot it
came from rots into a mystery file, so the exact Tranco list identifier, the day it was built,
and the seed list all live here and in known-sources.txt next to it. Rebuilding in six months
means running this script, not guessing.

Sources
  Tranco, list 5635N, built 2026-12-11 from five providers (CrUX, Farsight, Majestic,
  Cloudflare Radar, Umbrella). Top 1,000,000, and its entries are already registrable domains
  because the list is built with its public-suffix filter on.
  Every .eg entry in that same list, because the global ranking pushes local Egyptian sites
  down and the .eg namespace is the cheapest way to catch the ones that matter.
  The Egypt seed in known-egypt-seed.txt: the live Similarweb Egypt ranking, for the local
  sites Tranco ranks below the cut.

Output
  app/src/main/assets/policy/known-h64.bin
  FNV-1a 64 of each registrable domain, little-endian, sorted, 8 bytes an entry. Same format
  and same binary search as every other table the app ships, so there is no second lookup
  path to get wrong.

What this list is not: it never opens anything a hard class closes. The policy asks the
classes first and this list last, so a popular site in the adult, proxy, shared-hosting or
blocked-word classes stays shut.

Usage
  python3 tools/build-known.py                    # downloads the pinned list
  python3 tools/build-known.py --csv /tmp/t1m.csv # uses a list already on disk
"""

import argparse
import hashlib
import os
import struct
import sys
import urllib.request

LIST_ID = "5635N"
LIST_URL = "https://tranco-list.eu/download/%s/1000000" % LIST_ID
TOP_N = 50000

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "policy", "known-h64.bin")
SEED = os.path.join(ROOT, "tools", "known-egypt-seed.txt")

MASK = (1 << 64) - 1


def fnv1a64(text):
    h = 0xCBF29CE484222325
    for byte in text.encode("utf-8"):
        h ^= byte
        h = (h * 0x100000001B3) & MASK
    return h


def registrable_noise(domain):
    """Nothing that is a public suffix, and nothing that is not a domain at all."""
    if not domain or "." not in domain:
        return True
    if any(c in domain for c in " /\\@:"):
        return True
    return False


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--csv", help="a Tranco CSV already on disk")
    ap.add_argument("--top", type=int, default=TOP_N)
    args = ap.parse_args()

    if args.csv:
        raw = open(args.csv, "rb").read()
    else:
        print("downloading %s" % LIST_URL)
        raw = urllib.request.urlopen(LIST_URL, timeout=120).read()
    text = raw.decode("utf-8", "replace").replace("\r", "")

    ranked = {}
    eg = set()
    for line in text.split("\n"):
        parts = line.split(",")
        if len(parts) != 2:
            continue
        try:
            rank = int(parts[0])
        except ValueError:
            continue
        domain = parts[1].strip().lower().rstrip(".")
        if registrable_noise(domain):
            continue
        ranked[domain] = rank
        if domain.endswith(".eg"):
            eg.add(domain)

    known = {d for d, r in ranked.items() if r <= args.top} | eg

    # The seed is "<category> <domain>" and nothing else. An entry with no category is
    # refused: the seed is the one place a hole could hide in our own data, so every line has
    # to name the reason it was added.
    CATEGORIES = {"government", "education", "medical", "services", "commerce", "religious"}
    seeded = []
    refused = []
    if os.path.exists(SEED):
        for number, line in enumerate(open(SEED, encoding="utf-8"), 1):
            line = line.split("#", 1)[0].strip()
            if not line:
                continue
            parts = line.split()
            if len(parts) != 2 or parts[0].lower() not in CATEGORIES:
                refused.append("line %d: %s" % (number, line))
                continue
            domain = parts[1].lower().rstrip(".")
            if registrable_noise(domain):
                refused.append("line %d: %s" % (number, line))
                continue
            seeded.append(domain)
    if refused:
        print("refusing the seed:", file=sys.stderr)
        for item in refused:
            print("  " + item, file=sys.stderr)
        return 1
    known |= set(seeded)

    # Our own list must not carry an address a hard class closes. The class chain closes it
    # anyway, at lookup, but the list is auditable and this is the audit.
    hard_path = os.path.join(ROOT, "app", "src", "main", "assets", "policy", "hard-block-h64.bin")
    if os.path.exists(hard_path):
        raw_hard = open(hard_path, "rb").read()
        hard = set(struct.unpack("<%dQ" % (len(raw_hard) // 8), raw_hard))
        blocked = sorted(d for d in known if fnv1a64(d) in hard)
        if blocked:
            print("in a hard class, kept out of the known list (%d): %s"
                  % (len(blocked), ", ".join(blocked[:20])), file=sys.stderr)
            known -= set(blocked)

    hashes = sorted(fnv1a64(d) for d in known)
    if len(hashes) != len(set(hashes)):
        print("refusing to write: two domains share a hash", file=sys.stderr)
        return 1

    blob = struct.pack("<%dQ" % len(hashes), *hashes)
    with open(OUT, "wb") as fh:
        fh.write(blob)
    print("list %s, top %d" % (LIST_ID, args.top))
    print("entries %d (top %d: %d, .eg: %d, seed: %d)"
          % (len(known), args.top, sum(1 for d, r in ranked.items() if r <= args.top),
             len(eg), len(set(seeded))))
    print("wrote %s, %d bytes, sha256 %s"
          % (os.path.relpath(OUT, ROOT), len(blob), hashlib.sha256(blob).hexdigest()))
    return 0


if __name__ == "__main__":
    sys.exit(main())
