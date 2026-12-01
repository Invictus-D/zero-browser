#!/usr/bin/env python3
"""Convert a safe subset of ABP/hosts filters into WebKit content-blocker JSON."""

import json
import re
import urllib.request
from pathlib import Path
from collections import Counter

ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / "apps/zero/src/main/assets/adblock/blocklist.json"
REPORT = ROOT / "tools/adblock/conversion-report.json"

SOURCES = {
    "EasyList": "https://ublockorigin.github.io/uAssets/thirdparties/easylist.txt",
    "EasyPrivacy": "https://ublockorigin.github.io/uAssets/thirdparties/easyprivacy.txt",
    "uBlock filters": "https://ublockorigin.github.io/uAssets/filters/filters.min.txt",
    "uBlock privacy": "https://ublockorigin.github.io/uAssets/filters/privacy.min.txt",
    "Peter Lowe": "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=1&mimetype=plaintext",
}

MAX_RULES = 100000

RESOURCE_TYPES = {
    "script": "script",
    "image": "image",
    "stylesheet": "style-sheet",
    "font": "font",
    "media": "media",
    "subdocument": "document",
    "xmlhttprequest": "raw",
    "xhr": "raw",
}


def download(name, url):
    request = urllib.request.Request(
        url, headers={"User-Agent": "ZeroBrowser-FilterBuilder/1.0"}
    )
    with urllib.request.urlopen(request, timeout=45) as response:
        data = response.read(30 * 1024 * 1024 + 1)
    if len(data) > 30 * 1024 * 1024:
        raise ValueError(f"{name}: source exceeds 30 MB safety limit")
    return data.decode("utf-8", errors="replace")


def domain_rule(domain, options):
    domain = domain.lower().rstrip(".")
    if not re.fullmatch(r"[a-z0-9.-]+", domain):
        return None
    if ".." in domain or domain.startswith(".") or domain.endswith("."):
        return None

    trigger = {
        "url-filter": r"^https?://([^/]+\.)?" +
                      re.escape(domain) + r"([/:?]|$)"
    }

    load_type = []
    resource_type = []

    for option in options:
        option = option.strip().lower()
        if not option:
            continue
        if option in ("third-party", "3p"):
            load_type.append("third-party")
        elif option in ("~third-party", "first-party", "1p"):
            load_type.append("first-party")
        elif option in RESOURCE_TYPES:
            resource_type.append(RESOURCE_TYPES[option])
        elif option.startswith("~") and option[1:] in RESOURCE_TYPES:
            # Exclusion requires a complementary rule; do not guess.
            return None
        else:
            # Unknown options, domain constraints, redirects, important,
            # CSP and modifiers are deliberately not approximated.
            return None

    if len(set(load_type)) > 1:
        return None
    if load_type:
        trigger["load-type"] = list(dict.fromkeys(load_type))
    if resource_type:
        trigger["resource-type"] = list(dict.fromkeys(resource_type))

    return {"trigger": trigger, "action": {"type": "block"}}


def parse_line(line, stats):
    line = line.strip()
    if not line or line.startswith(("!", "#", "[", "@@")):
        stats["ignored_comments_or_exceptions"] += 1
        return None

    # Cosmetic rules hide page elements and cannot be represented by
    # WebKit's network content blocker.
    if any(token in line for token in ("##", "#@#", "#$#", "#?#", "#%#")):
        stats["unsupported_cosmetic"] += 1
        return None

    # Hosts-file format.
    fields = line.split()
    if len(fields) >= 2 and fields[0] in ("0.0.0.0", "127.0.0.1", "::", "::1"):
        if fields[1].lower() in ("localhost", "localhost.localdomain"):
            return None
        stats["hosts_rules_seen"] += 1
        return domain_rule(fields[1], [])

    # Only convert explicit domain-anchored ABP network rules.
    if not line.startswith("||"):
        stats["unsupported_network_pattern"] += 1
        return None

    pattern = line[2:]
    if "$" in pattern:
        pattern, option_text = pattern.split("$", 1)
        options = option_text.split(",")
    else:
        options = []

    # Accept only domain-root rules. Path, regex, separator and wildcard
    # patterns need a more complete ABP parser.
    if not pattern.endswith("^"):
        stats["unsupported_network_pattern"] += 1
        return None

    domain = pattern[:-1]
    if "/" in domain or "*" in domain or "^" in domain or "|" in domain:
        stats["unsupported_network_pattern"] += 1
        return None

    stats["domain_rules_seen"] += 1
    rule = domain_rule(domain, options)
    if rule is None:
        stats["unsupported_options"] += 1
    return rule


def main():
    all_rules = {}
    report = {
        "sources": {},
        "totals": Counter(),
        "limitations": [
            "Cosmetic hiding rules are not converted.",
            "Exception rules are not converted.",
            "Only domain-anchored network rules are converted.",
            "Unsupported modifiers and advanced ABP syntax are reported, not guessed.",
            "This is not full uBlock Origin filter-engine compatibility."
        ]
    }

    for name, url in SOURCES.items():
        print(f"Downloading {name}...")
        try:
            content = download(name, url)
        except Exception as exc:
            report["sources"][name] = {"error": str(exc)}
            print(f"WARNING: {name}: {exc}")
            continue

        stats = Counter()
        accepted = 0
        for line in content.splitlines():
            rule = parse_line(line, stats)
            if rule is not None:
                key = json.dumps(rule, sort_keys=True, separators=(",", ":"))
                all_rules[key] = rule
                accepted += 1

        report["sources"][name] = {
            "downloaded_bytes": len(content.encode("utf-8")),
            "lines": len(content.splitlines()),
            "accepted_before_deduplication": accepted,
            **dict(stats),
        }
        print(f"  {len(content.splitlines())} lines; {accepted} accepted")

    rules = list(all_rules.values())
    if len(rules) > MAX_RULES:
        report["totals"]["truncated_at_rule_limit"] = len(rules) - MAX_RULES
        rules = rules[:MAX_RULES]

    if not rules:
        raise SystemExit(
            "No rules converted. Existing blocklist was NOT changed.")

    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    temporary = OUTPUT.with_suffix(".json.tmp")
    temporary.write_text(json.dumps(rules, indent=2) + "\n", encoding="utf-8")
    json.loads(temporary.read_text(encoding="utf-8"))
    temporary.replace(OUTPUT)

    report["totals"]["unique_rules"] = len(rules)
    report["totals"]["source_count"] = len(report["sources"])
    REPORT.parent.mkdir(parents=True, exist_ok=True)
    REPORT.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    print(f"\nGenerated: {OUTPUT}")
    print(f"Unique WebKit rules: {len(rules)}")
    print(f"Conversion report: {REPORT}")


if __name__ == "__main__":
    main()
