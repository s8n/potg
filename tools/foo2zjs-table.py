#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Makes app/src/main/assets/foo2zjs.tsv from a foo2zjs source tree.

foo2zjs's wrapper scripts know the right page geometry and options for each printer. Instead of copying
that knowledge by hand, this runs every wrapper with stand-ins for Ghostscript and the encoders, and
records the arguments that the encoder would have been given.

    git clone https://github.com/OpenPrinting/foo2zjs
    tools/foo2zjs-table.py foo2zjs > app/src/main/assets/foo2zjs.tsv

Lines in the output:
    P <profile> <paper> <program> <arguments>   {d}, {s} and {m} stand for duplex, tray and paper type
    S <profile> <tray> <code>
    T <profile> <type> <code>
    M <name> <1284 model> <profile> <flags>     D: two-sided, F: needs firmware after power-on
"""
import os
import re
import stat
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor

PAPERS = {"A4": "A4", "A5": "A5", "A6": "A6", "B5": "B5", "LETTER": "Letter", "LEGAL": "Legal",
          "EXECUTIVE": "Executive", "DL": "EnvDL", "C5": "EnvC5"}
TRAYS = {"AUTO": ["Auto"], "TRAY1": ["Tray1", "Upper"], "TRAY2": ["Tray2", "Lower"], "TRAY3": ["Tray3"],
         "MULTIPURPOSE": ["Multi"], "MANUAL": ["Manual"]}
TYPES = {"PLAIN": ["Plain", "Standard", "PlainAndRecycled"], "THIN": ["Thin", "Light"],
         "THICK": ["Thick", "Heavy", "Thick1", "ThickStock"], "THICKER": ["Cardstock", "Card", "ExtraHeavy"],
         "BOND": ["Bond"], "RECYCLED": ["Recycled"], "ENVELOPE": ["Envelope"], "LABELS": ["Labels"],
         "TRANSPARENCY": ["Transparency"]}
# foo2oak wants pages turned on their side, which potg does not do.
SKIP_WRAPPERS = {"foo2oak-wrapper"}
FIRMWARE = re.compile(r"LaserJet (1000|1005|1018|1020|P1005|P1006|P1007|P1008|P1505)$")


def script(path, text):
    with open(path, "w") as f:
        f.write(text)
    os.chmod(path, stat.S_IRWXU)


def make_stand_ins(source, bin_dir):
    script(f"{bin_dir}/foo2zjs-pstops", "#!/bin/sh\ncat >/dev/null\n")
    script(f"{bin_dir}/gs", '#!/bin/sh\ncase "$*" in *version*) echo 9.56;; *) cat >/dev/null;; esac\n')
    for name in os.listdir(source):
        if re.fullmatch(r"foo2\w+-wrapper\.in", name):
            text = open(f"{source}/{name}", encoding="latin-1").read().replace("/usr/bin/logger", "/nonexistent")
            script(f"{bin_dir}/{name[:-3]}", text)
        elif re.fullmatch(r"foo2\w+\.c", name):
            script(f"{bin_dir}/{name[:-2]}", '#!/bin/sh\ncat >/dev/null\necho "RUN ${0##*/} $*"\n')


def pick(settings, option, names):
    lower = {k.lower(): v for k, v in settings.get(option, {}).items()}
    return next((lower[n.lower()].strip() for n in names if n.lower() in lower), None)


def main():
    source = sys.argv[1]
    profiles, printers = {}, []
    with tempfile.TemporaryDirectory() as bin_dir, ThreadPoolExecutor(8) as pool:
        make_stand_ins(source, bin_dir)
        env = dict(os.environ, PATH=f"{bin_dir}:{os.environ['PATH']}")

        def capture(command):
            run = subprocess.run(command, shell=True, env=env, input="", capture_output=True, text=True, cwd=bin_dir)
            found = re.search(r"^RUN (.*)$", run.stdout, re.M)
            return found and re.sub(r" -J\s+-U\s", " ", found[1])

        for name in sorted(os.listdir(f"{source}/PPD")):
            ppd = open(f"{source}/PPD/{name}", encoding="latin-1").read()
            command = re.search(r'FoomaticRIPCommandLine: "(\S+)([^%"]*)%A"', ppd)
            if name.startswith("Generic") or not command or command[1] in SKIP_WRAPPERS:
                continue
            settings = {}
            for option, choice, value in re.findall(r'^\*FoomaticRIPOptionSetting (\w+)=(\S+): "([^"]*)"', ppd, re.M):
                settings.setdefault(option, {})[choice] = value
            resolutions = settings.get("Resolution", {})
            # potg draws at 600 dpi and doubles pixels sideways where the printer wants 1200x600.
            resolution = next((resolutions[r] for r in ("600x600dpi", "1200x600dpi") if r in resolutions), "")
            variants = settings.get("PrinterType", {})
            if len(variants) > 1:
                sys.exit(f"{name}: more than one PrinterType")
            model = next(iter(variants.values()), "")
            base = f"{command[1]} {command[2]} {resolution} {model}"

            trays = {t: c[2:] for t, n in TRAYS.items() if (c := pick(settings, "InputSlot", n)) and c.startswith("-s")}
            types = {t: c[2:] for t, n in TYPES.items() if (c := pick(settings, "MediaType", n)) and c.startswith("-m")}
            sizes = {p: c for p, n in PAPERS.items() if (c := settings.get("PageSize", {}).get(n))}
            key = (base, *trays.items(), *types.items(), *sizes.items())
            if key not in profiles:
                lines = list(pool.map(lambda size: capture(f"{base} {size}"), sizes.values()))
                papers = {}
                for paper, line in zip(sizes, lines):
                    if not line or not re.search(r" -r(600|1200)x600 ", line):
                        continue
                    xres, width, height = map(int, re.search(r" -r(\d+)x600 -g(\d+)x(\d+) ", line).groups())
                    if width * 600 // xres > height:
                        continue  # fed sideways, which potg does not do
                    for flag in "dsm":
                        line = re.sub(rf" -{flag}\d+ ", f" -{flag}{{{flag}}} ", line)
                    papers[paper] = " ".join(line.split())
                if not all("{m}" in line for line in papers.values()):
                    types = {}
                profiles[key] = (len(profiles), papers, trays, types)
            if not profiles[key][1]:
                continue
            title = re.sub(r",? *(Foomatic/.*|\(.*)$", "", re.search(r"^\*NickName: *\"([^\"]*)", ppd, re.M)[1]).strip()
            mdl = re.search(r'1284DeviceID: "[^"]*MDL:([^;"]*)', ppd)
            flags = ("D" if "Duplex" in settings else "") + ("F" if FIRMWARE.search(title) else "")
            printers.append((title, mdl[1] if mdl else "", profiles[key][0], flags))

    for number, papers, trays, types in profiles.values():
        for paper, line in papers.items():
            program, args = line.split(" ", 1)
            print("P", number, paper, program, args, sep="\t")
        for tray, code in trays.items():
            print("S", number, tray, code, sep="\t")
        for kind, code in types.items():
            print("T", number, kind, code, sep="\t")
    for printer in printers:
        print("M", *printer, sep="\t")


main()
