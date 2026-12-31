#!/usr/bin/env python3
"""Turns ART's text dump of a recorded profile into rules for app/src/main/baseline-prof.txt.

    tools/profile-rules.py app.rommsync-primary.prof.txt app/src/main/baseline-prof.txt

A class any of whose methods ran is listed whole, which keeps the file short enough to read. See "Releasing" in BUILDING.md.
"""
import re
import sys

SECTION = re.compile(r"^\t(?:(?:hot|startup|post startup) methods|(classes)):")
METHOD = re.compile(r"^\S+ (\S+)\.[^.\s(]+\([^)]*\)(?:\[.*\])?$")
# The system's own, and classes the compiler makes up under names that change from build to build.
SKIP = re.compile(r"^(java|javax|android|dalvik|j\$)\.|ExternalSynthetic|\$\$Lambda")

ran, known, section = set(), set(), None
for line in open(sys.argv[1]):
    if m := SECTION.match(line):
        section = "classes" if m[1] else "methods"
    elif not line.startswith("\t\t"):
        section = None
    elif section:
        s = re.sub(r",\s*$", "", line.strip())
        if section == "methods":
            if m := METHOD.match(s):
                ran.add(m[1])
        elif s and not s.endswith("[]"):
            known.add(s)

with open(sys.argv[2], "w") as out:
    for c in sorted(c for c in ran | known if not SKIP.search(c)):
        name = "L" + c.replace(".", "/") + ";"
        if c in ran:
            out.write(f"HSP{name}->**(**)**\n")
        out.write(name + "\n")
print(f"{len(ran)} classes ran, {len(known)} were loaded")
