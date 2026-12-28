#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Makes app/src/main/assets/escpr.tsv from the PPD files of Epson's ESC/P-R driver for Linux.

    tar xf epson-inkjet-printer-escpr_1.8.10.orig.tar.gz
    python3 -I tools/escpr-table.py epson-inkjet-printer-escpr-1.8.10/ppd > app/src/main/assets/escpr.tsv

Lines in the output:
    C <class> <dpi> <flags> <papers> <slots> <types>   flags are C: color, D: two-sided
                                                       types look like PLAIN:dn, with a letter per quality:
                                                       d(raft), n(ormal), h(igh)
    M <class> <model as in the 1284 device ID> <name>
"""
import pathlib
import re
import sys

PAPERS = {"A4": "A4", "A5": "A5", "A6": "A6", "B5": "B5", "Letter": "LETTER", "Legal": "LEGAL",
          "EXE": "EXECUTIVE", "EnvDL": "DL"}
QUALITIES = {"SUPERDRAFT": "d", "DRAFT": "d", "NORMAL": "n", "HIGH": "h"}

classes, models = {}, []
for path in sorted(pathlib.Path(sys.argv[1]).glob("*.ppd")):
    text = path.read_text(encoding="utf-8", errors="replace")
    types, resolutions = {}, set()
    for choice, x, y in re.findall(r"^\*MediaType (\S+?)/[^:]*:.*?HWResolution\[(\d+) (\d+)\]", text, re.M):
        name, quality = choice.rsplit("_", 1)
        letters = types.setdefault(name, "")
        if QUALITIES[quality] not in letters:
            types[name] += QUALITIES[quality]
        resolutions.add((x, y))
    if "PLAIN" not in types:
        continue  # These only take small photo paper, which potg does not offer.
    if len(resolutions) != 1 or len(set(*resolutions)) != 1:
        sys.exit(f"{path}: unexpected resolutions {resolutions}")
    papers = [PAPERS[p] for p in re.findall(r"^\*PageSize (\S+?)/", text, re.M) if p in PAPERS]
    slots = re.findall(r"^\*InputSlot (\S+?)/", text, re.M)
    flags = ("C" if re.search(r"^\*Ink COLOR/", text, re.M) else "") + ("D" if "\n*Duplex Duplex" in text else "")
    key = (resolutions.pop()[0], flags, ",".join(papers), ",".join(slots),
           ",".join(f"{t}:{''.join(sorted(q))}" for t, q in types.items()))
    number = classes.setdefault(key, len(classes))
    model = re.search(r'^\*1284DeviceID:.*?MDL:([^;]*);', text, re.M).group(1).strip()
    name = path.name.removesuffix(".ppd").split("-epson-escpr")[0].replace("_", " ").replace("-", " ", 1)
    models.append((number, model, name.removesuffix(" Series")))

for key, number in classes.items():
    print("C", number, *key, sep="\t")
for row in models:
    print("M", *row, sep="\t")
