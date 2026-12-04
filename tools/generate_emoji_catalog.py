#!/usr/bin/env python3
"""Generate the Piexlkeys full emoji catalog asset from Unicode's emoji-test.txt.

Source (latest stable at generation time):
    https://www.unicode.org/Public/emoji/latest/emoji-test.txt
    -> Unicode 18.0 (emoji-test.txt dated 2026-04-30)

Only `fully-qualified` entries are kept (per UTS #51 those are the sequences
keyboards should support). Component / minimally-qualified / unqualified
entries are dropped, which also drops the whole "Component" group.

Output: app/src/main/assets/emoji_catalog.txt (UTF-8)

Format (TAB-separated, one record per line; '#' lines are comments):
    G<TAB><group name>                          group table, index = line order
    S<TAB><subgroup name>                       subgroup table, index = line order
    E<TAB><groupIdx>,<subgroupIdx><TAB><emoji><TAB><CLDR short name>

Regenerate with:
    curl -sL https://www.unicode.org/Public/emoji/latest/emoji-test.txt -o /tmp/emoji-test.txt
    python3 tools/generate_emoji_catalog.py /tmp/emoji-test.txt app/src/main/assets/emoji_catalog.txt
"""

import re
import sys

ENTRY_RE = re.compile(
    r"^([0-9A-Fa-f ]+);\s*(\S+)\s*#\s*(\S+)\s+E[0-9.]+\s+(.+?)\s*$"
)


def codepoints_to_str(cps: str) -> str:
    return "".join(chr(int(cp, 16)) for cp in cps.split())


def main() -> None:
    src_path, out_path = sys.argv[1], sys.argv[2]

    groups: list[str] = []
    subgroups: list[str] = []
    entries: list[tuple[int, int, str, str]] = []
    version = "unknown"

    cur_group = None
    cur_subgroup = None
    with open(src_path, encoding="utf-8") as f:
        for line in f:
            if line.startswith("# Version:"):
                version = line.split(":", 1)[1].strip()
                continue
            if line.startswith("# group:"):
                cur_group = line.split(":", 1)[1].strip()
                continue
            if line.startswith("# subgroup:"):
                cur_subgroup = line.split(":", 1)[1].strip()
                continue
            m = ENTRY_RE.match(line)
            if not m:
                continue
            cps, status, _comment_emoji, name = m.groups()
            if status != "fully-qualified":
                continue
            assert cur_group is not None and cur_subgroup is not None
            if cur_group not in groups:
                groups.append(cur_group)
            if cur_subgroup not in subgroups:
                subgroups.append(cur_subgroup)
            entries.append(
                (
                    groups.index(cur_group),
                    subgroups.index(cur_subgroup),
                    codepoints_to_str(cps),
                    name,
                )
            )

    with open(out_path, "w", encoding="utf-8", newline="\n") as out:
        out.write("# Piexlkeys full emoji catalog — generated, do not edit by hand.\n")
        out.write(f"# Source: Unicode {version} emoji-test.txt "
                  "(https://www.unicode.org/Public/emoji/latest/emoji-test.txt)\n")
        out.write("# Scope: fully-qualified emoji only (UTS #51). "
                  "See emoji_catalog_NOTICE.txt and tools/generate_emoji_catalog.py.\n")
        out.write("# Format: G<TAB>group | S<TAB>subgroup | "
                  "E<TAB>groupIdx,subgroupIdx<TAB>emoji<TAB>CLDR short name\n")
        for g in groups:
            out.write(f"G\t{g}\n")
        for s in subgroups:
            out.write(f"S\t{s}\n")
        for gi, si, emoji, name in entries:
            out.write(f"E\t{gi},{si}\t{emoji}\t{name}\n")

    print(f"Unicode {version}: {len(entries)} fully-qualified emojis, "
          f"{len(groups)} groups, {len(subgroups)} subgroups")
    for i, g in enumerate(groups):
        n = sum(1 for e in entries if e[0] == i)
        print(f"  {g}: {n}")


if __name__ == "__main__":
    main()
