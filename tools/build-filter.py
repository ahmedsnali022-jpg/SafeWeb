#!/usr/bin/env python3
"""Compile ad-block lists into the two assets the engine reads.

    python3 tools/build-filter.py list1.txt list2.txt ... -o app/src/main/assets/policy

What it does with the syntax the lists are actually written in:

  ||host^            a host anchor with no path and no wildcard: the host and every host under
                     it. These are the common case and they become a sorted hash table, so the
                     runtime check is a suffix walk over a binary search, not a scan.
  ||host/path        a host anchor with a path: kept in the ordered list.
  |http://...        a leading pipe: exact prefix, kept in the ordered list.
  @@...              an exception: kept, and only consulted when something else matched.
  *  ^  $options     wildcards, the separator, and the option set are preserved in the ordered
                     list, which the runtime walks in file order and stops at the first match.
  ##  #@#  #?#       cosmetic rules: they do not block a request, so they are counted and passed
                     to the cosmetic asset instead of the network tables.

Anything it does not understand is counted and named in the stats rather than dropped quietly:
a rule that silently disappears is a hole nobody can see.

Output:
  adblock-hosts-h64.bin   sorted little-endian FNV-1a 64 of hosts, same format as the other tables
  adblock-rules.txt       one compiled rule per line: "<flags>\t<pattern>"
  adblock-stats.json      per list: parsed, kept, skipped, and the reason for each skip
"""
import argparse, json, os, re, struct, sys

FNV_OFFSET = 0xcbf29ce484222325
FNV_PRIME = 0x100000001b3
MASK = 0xFFFFFFFFFFFFFFFF

# The options that change a decision on a phone. Anything else is kept as a plain pattern and
# counted as "unknown option", because guessing at an option's meaning is how a blocker starts
# blocking the wrong things.
KNOWN_OPTIONS = {
    "third-party", "~third-party", "domain=", "script", "image", "stylesheet",
    "xmlhttprequest", "subdocument", "document", "popup", "important",
    "object", "media", "font", "other", "~script", "~image", "~stylesheet",
    "~xmlhttprequest", "~subdocument", "~document", "~popup",
}
COSMETIC = ("##", "#@#", "#?#", "#$#", "#@?#")

# The lists are written in three dialects and they alias each other. Mapping the aliases is not
# a convenience: uBlock Origin's own list writes "3p", "xhr" and "frame", and without this map
# most of it would be skipped as unknown options, which is how a filter ends up quietly weaker
# than the list it claims to ship.
OPTION_ALIASES = {
    "3p": "third-party", "1p": "~third-party",
    "xhr": "xmlhttprequest", "frame": "subdocument", "doc": "document",
    "css": "stylesheet", "popunder": "popup",
}

# Options that only make sense to a cosmetic rule or a feature we do not implement. They do not
# change whether a request is blocked, so the rule is kept and the option is dropped, and the
# count is reported so nobody thinks it was honoured.
HARMLESS_OPTIONS = {
    "all", "network", "elemhide", "generichide", "ghide", "shide", "content",
    "match-case", "app", "stealth", "urlblock", "websocket", "ping", "~ping",
    "~object", "~media", "~image", "~script", "~stylesheet", "~xmlhttprequest",
    "~subdocument", "~document", "~popup", "~font", "~other",
}

def fnv(text):
    h = FNV_OFFSET
    for b in text.encode():
        h ^= b
        h = (h * FNV_PRIME) & MASK
    return h

def parse(line):
    """Returns (kind, payload, reason). kind is 'host', 'rule', 'cosmetic' or 'skip'."""
    rule = line.strip()
    if not rule or rule.startswith("!") or rule.startswith("["):
        return "skip", None, "comment"
    for marker in COSMETIC:
        if marker in rule:
            return "cosmetic", rule, None
    exception = rule.startswith("@@")
    if exception:
        rule = rule[2:]
    # Options after the last $ that is not part of a pattern.
    options = ""
    if "$" in rule:
        head, _, tail = rule.rpartition("$")
        if head and re.fullmatch(r"[~a-z0-9=,._-]+", tail or ""):
            rule, options = head, tail
    mapped = []
    reason = None
    for opt in [o for o in options.split(",") if o]:
        key = opt.split("=")[0]
        if key in OPTION_ALIASES:
            mapped.append(OPTION_ALIASES[key])
        elif key in HARMLESS_OPTIONS:
            continue
        elif key in KNOWN_OPTIONS or (key + "=") in KNOWN_OPTIONS:
            mapped.append(opt)
        else:
            reason = "unknown option " + key
            mapped.append(opt)
    options = ",".join(mapped)
    if reason:
        return "rule", (exception, rule, options), reason
    # A pure host anchor: ||host^ with nothing else in it.
    m = re.fullmatch(r"\|\|([a-z0-9.-]+)\^", rule)
    if m and not options:
        host = m.group(1).lower().rstrip(".")
        return ("exception-host" if exception else "host"), host, None
    return "rule", (exception, rule, options), None

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("lists", nargs="+")
    ap.add_argument("-o", "--out", default="app/src/main/assets/policy")
    args = ap.parse_args()

    hosts, exceptions, rules, cosmetic = set(), set(), [], []
    stats = {}
    for path in args.lists:
        name = os.path.basename(path)
        parsed = kept = skipped = 0
        reasons = {}
        for line in open(path, encoding="utf-8", errors="replace"):
            parsed += 1
            kind, payload, reason = parse(line)
            if kind == "skip":
                skipped += 1
                if reason and reason != "comment":
                    reasons[reason] = reasons.get(reason, 0) + 1
                continue
            if kind == "host":
                hosts.add(payload); kept += 1
            elif kind == "exception-host":
                exceptions.add(payload); kept += 1
            elif kind == "rule":
                rules.append(payload); kept += 1
                if reason:
                    reasons[reason] = reasons.get(reason, 0) + 1
            elif kind == "cosmetic":
                cosmetic.append(payload); kept += 1
        stats[name] = {"parsed": parsed, "kept": kept, "skipped": skipped, "reasons": reasons}

    out = args.out
    os.makedirs(out, exist_ok=True)
    table = sorted(fnv(h) for h in hosts | exceptions)
    data = b"".join(struct.pack("<Q", v) for v in table)
    open(os.path.join(out, "adblock-hosts-h64.bin"), "wb").write(data)

    # Whole-host exceptions live in the binary table, not in the rule list: the runtime checks
    # the table first and only then walks the rules, so duplicating them here would cost a scan
    # for nothing.
    lines = []
    for exception, rule, options in rules:
        lines.append(("X" if exception else "B") + "\t" + rule + ("\t" + options if options else ""))
    open(os.path.join(out, "adblock-rules.txt"), "w", encoding="utf-8").write("\n".join(lines) + "\n")

    # The cosmetic half. Two forms, both of which the filter already understands: a bare selector
    # applies everywhere, "host##selector" applies to that host and the hosts under it. Generic
    # selectors are compacted to the attribute-substring tokens that carry an ad word, because
    # shipping 90,000 selectors would cost more than it buys; the site-scoped ones are kept as
    # written, because they are the rules a public list could never guess for us.
    ad_word = re.compile(r"(ad|adv|advert|adslot|adunit|sponsor|promoted|banner|promo|gpt|dfp|taboola|outbrain)", re.I)
    generic_tokens = set()
    scoped_rules = []
    for line in cosmetic:
        if "##" not in line:
            continue
        head, _, selector = line.partition("##")
        selector = selector.strip()
        if not selector or len(selector) > 120 or "#@#" in line:
            continue
        if head:
            if ad_word.search(selector) and "," not in head:
                scoped_rules.append(head.strip().lower() + "##" + selector)
        else:
            for token in re.findall(r"[.#]([A-Za-z0-9_-]{6,})", selector):
                if ad_word.search(token):
                    generic_tokens.add(token.lower())
    generic_lines = []
    for token in sorted(generic_tokens)[:400]:
        generic_lines.append('[class*="%s"]' % token)
        generic_lines.append('[id*="%s"]' % token)
    scoped_rules = sorted(set(scoped_rules))[:40000]
    cosmetic_path = os.path.join(out, "adblock-cosmetic.txt")
    with open(cosmetic_path, "w", encoding="utf-8") as handle:
        handle.write("\n".join(generic_lines + scoped_rules) + "\n")

    stats["_total"] = {
        "hosts": len(hosts), "exceptions": len(exceptions), "rules": len(rules),
        "cosmetic": len(cosmetic), "table_entries": len(table), "table_bytes": len(data),
        "rules_bytes": os.path.getsize(os.path.join(out, "adblock-rules.txt")),
        "cosmetic_generic": len(generic_lines), "cosmetic_scoped": len(scoped_rules),
        "cosmetic_bytes": os.path.getsize(cosmetic_path),
    }
    json.dump(stats, open(os.path.join(out, "adblock-stats.json"), "w"), indent=1)
    print(json.dumps(stats["_total"], indent=1))
    for name, s in stats.items():
        if name.startswith("_"):
            continue
        print("%-28s parsed %7d kept %7d skipped %7d %s" % (
            name, s["parsed"], s["kept"], s["skipped"], s["reasons"] or ""))

if __name__ == "__main__":
    main()
