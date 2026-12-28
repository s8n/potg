#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Makes app/src/main/assets/hplip.tsv from HPLIP's prnt/drv/hpcups.drv.in:

    python3 -I tools/hplip-table.py hpcups.drv.in > app/src/main/assets/hplip.tsv

The rows start with a letter and have fields separated by tabs. A class is a group of printers that work alike.

    C class language platform mechanical-offset flags     flags: D prints on both sides, R wants the back upside down
    Q class color(C or G) quality(D draft, N normal, P photo) dpi colorspace(1 RGB, 3 black) color-mode output-type print-mode integer2
    P class paper D-or-dash code left bottom right top    margins in points, D for two-sided pages
    S class tray position
    T class paper-type code subtype
    M class 1284-model name

Languages that need HP's closed plugin are left out, and so are those that foo2zjs already covers.
"""
import re
import sys

TOKEN = re.compile(r'//[^\n]*|/\*.*?\*/|"((?:[^"\\]|\\.)*)"|([{}])|([^\s{}"]+)', re.S)
# How many arguments each statement takes. Those that are not here are skipped word by word.
ARGUMENTS = {'Attribute': 3, 'Option': 4, 'Installable': 1, 'Group': 1, 'UIConstraints': 1, 'Choice': 2, 'CustomMedia': 9,
             'MediaSize': 1, 'ModelName': 1, 'PCFileName': 1, 'HWMargins': 4, 'VariablePaperSize': 1, 'MinSize': 2, 'MaxSize': 2,
             'ColorDevice': 1, 'DriverType': 1, 'ModelNumber': 1, 'Manufacturer': 1, 'Version': 1, 'Font': 1, 'Copyright': 1}


def tokens(text):
    for m in TOKEN.finditer(text):
        if m[0].startswith(('//', '/*')):
            continue
        yield m[1] if m[0].startswith('"') else m[0]


def settings(code):
    """<</MediaPosition 7/HWResolution[600 600]>>setpagedevice as a dictionary."""
    found = {}
    for key, value in re.findall(r'/(\w+)\s*(\[[^\]]*\]|\([^)]*\)|[^/>]*)', code):
        found[key] = value.strip().strip('[]()').strip()
    return found


class Block:
    def __init__(self, parent=None):
        self.attributes = dict(parent.attributes) if parent else {}
        self.ids = []
        self.options = {k: dict(v) for k, v in parent.options.items()} if parent else {}
        self.defaults = dict(parent.defaults) if parent else {}
        self.media = dict(parent.media) if parent else {}
        self.constraints = list(parent.constraints) if parent else []
        self.option = None
        self.children = []
        self.name = None


def parse(text):
    stream = list(tokens(text))
    root = block = Block()
    stack = []
    leaves = []
    i = 0
    while i < len(stream):
        word = stream[i]
        i += 1
        if word == '{':
            stack.append(block)
            block = Block(block)
            block.parent = stack[-1]
        elif word == '}':
            if block.name:
                leaves.append(block)
            block = stack.pop()
        else:
            default = word.startswith('*')
            word = word.lstrip('*')
            n = ARGUMENTS.get(word)
            if n is None:
                continue
            a = stream[i:i + n]
            i += n
            if word == 'Attribute':
                if a[0] == '1284DeviceID':
                    block.ids.append(a[2])
                else:
                    block.attributes[a[0]] = a[2]
            elif word == 'Option':
                block.option = a[0].split('/')[0]
                block.options[block.option] = {}
            elif word == 'Choice':
                name = a[0].split('/')[0]
                block.options[block.option][name] = settings(a[1])
                if default:
                    block.defaults[block.option] = name
            elif word == 'CustomMedia':
                block.media[a[0].split('/')[0]] = (*map(float, a[1:7]), settings(a[7]))
            elif word == 'UIConstraints':
                block.constraints.append(a[0])
            elif word == 'ModelName':
                block.name = a[0]
    return leaves


LANGUAGES = ('pcl3', 'pcl3gui', 'pcl3gui2', 'lidil', 'ljmono', 'ljcolor')
PAPERS = {'A4': 'A4', 'A5': 'A5', 'A6': 'A6', 'B5': 'JB5', 'LETTER': 'Letter', 'LEGAL': 'Legal', 'EXECUTIVE': 'Executive', 'DL': 'EnvDL', 'C5': 'EnvC5'}
TRAYS = {'AUTO': ['Auto'], 'TRAY1': ['Upper', 'Main'], 'TRAY2': ['Lower'], 'TRAY3': ['LargeCapacity'], 'MULTIPURPOSE': ['MPTray'], 'MANUAL': ['Manual']}
TYPES = {'PLAIN': ['Plain', 'Automatic'], 'GLOSSY_PHOTO': ['Glossy', 'Photo'], 'MATTE_PHOTO': ['CoatedMatte'], 'TRANSPARENCY': ['TransparencyFilm']}
QUALITIES = {
    ('C', 'D'): ['DraftRGB', 'Draft', 'FastDraft', 'NormalRGB', 'Normal'],
    ('C', 'N'): ['NormalRGB', 'Normal'],
    ('C', 'P'): ['BestRGB', 'Best', 'Photo', 'NormalRGB', 'Normal'],
    ('G', 'D'): ['DraftGray', 'Draft', 'FastDraft', 'NormalGray', 'Normal'],
    ('G', 'N'): ['NormalGray', 'NormaGrayl', 'Normal'],
    ('G', 'P'): ['BestGray', 'Best', 'NormalGray', 'NormaGrayl', 'Normal'],
}
# HP's code only accepts these modes at another resolution than the one in hpcups.drv.in: platform and mode, or integer2 for LIDIL.
RESOLUTIONS = {
    ('dj2600', '2'): '600', ('dj2600', '3'): '600', ('dj4100', '2'): '600', ('dj4100', '3'): '600',
    ('dj630', 'PhotoBestColor'): '600', ('dj690', 'PhotoBestColor'): '600', ('apollo2xxx', 'PhotoNormalColor'): '600',
    ('dj895', 'PlainNormalGrayK'): '300', ('dj8x5', 'PlainNormalGrayK'): '300', ('dj8x5', 'PhotoBestColor'): '300',
}
# These lasers have a 600 dpi mode called "Best" and a "Draft" of only 150 dpi.
QUALITIES_LJCOLOR = {'D': ['Normal'], 'N': ['Best'], 'P': ['Best']}


def pick(choices, names):
    return next((n for n in names if n in choices), None)


def describe(m):
    """Everything about a model that is not its name."""
    a = m.attributes
    language = a['hpPrinterLanguage']
    # HP's code for LIDIL never tells the printer to use both sides.
    duplex = 'Duplex' in m.options and language != 'lidil'
    back = a.get('cupsBackSide')
    assert back in (None, 'Rotated'), back
    rows = [('C', language, a.get('hpPrinterPlatform') or '-', a.get('HPMechOffset') or '0',
             ('D' if duplex else '') + ('R' if back and duplex else '') or '-')]

    forbidden = set()
    for c in m.constraints:
        words = [w for w in c.split() if w]
        if len(words) == 4:
            forbidden.add(((words[0].strip('*'), words[1]), (words[2].strip('*'), words[3])))
        elif len(words) == 3 and words[2] == '*Duplex':
            forbidden.add(((words[0].strip('*'), words[1]), ('Duplex', '')))
    allowed = lambda x, y: (x, y) not in forbidden and (y, x) not in forbidden

    media_types = m.options['MediaType']
    types = {ours: pick(media_types, names) for ours, names in TYPES.items()}
    models = m.options.get('ColorModel', {})
    modes = m.options['OutputMode']
    for (color, quality), names in QUALITIES.items():
        if language == 'ljcolor':
            names = QUALITIES_LJCOLOR[quality]
        model = pick(models, ['RGB'] if color == 'C' else ['KGray', 'Gray', 'CMYGray'])
        if models and not model:
            continue
        media = types['GLOSSY_PHOTO' if quality == 'P' else 'PLAIN']
        if not media:
            continue
        for name in names:
            if name not in modes or not allowed(('MediaType', media), ('OutputMode', name)):
                continue
            if model and not allowed(('ColorModel', model), ('OutputMode', name)):
                continue
            mode = {**models.get(model, {}), **modes[name]}
            x, y = (mode['HWResolution'].split() * 2)[:2]
            is_color = mode['cupsRowStep'] in '01' if language == 'lidil' else mode['cupsRowStep'] == '0'
            if x != y or int(x) > 600 or is_color != (color == 'C'):
                continue
            x = RESOLUTIONS.get((a.get('hpPrinterPlatform'), mode.get('cupsString0') or mode.get('cupsInteger2')), x)
            rows.append(('Q', color, quality, x, {'17': '1'}.get(mode['cupsColorSpace'], mode['cupsColorSpace']), mode['cupsRowStep'],
                         mode['OutputType'], mode.get('cupsString0', '-'), mode.get('cupsInteger2', '0')))
            break
    for ours, name in PAPERS.items():
        for size, flag in ((name, '-'), (name + '.Duplex', 'D')):
            if flag == 'D':
                if not duplex or not allowed(('PageSize', name), ('Duplex', '')):
                    continue
                size = size if size in m.media else name
            if size in m.media:
                _, _, left, bottom, right, top, code = m.media[size]
                rows.append(('P', ours, flag, code['cupsInteger0'], *(f'{v:g}' for v in (left, bottom, right, top))))
    for ours, names in TRAYS.items():
        slot = pick(m.options.get('InputSlot', {}), names)
        if slot:
            rows.append(('S', ours, m.options['InputSlot'][slot]['MediaPosition']))
    for ours, name in types.items():
        if name:
            rows.append(('T', ours, media_types[name]['cupsMediaType'], media_types[name].get('cupsInteger6', '0')))
    return tuple(rows)


if __name__ == '__main__':
    classes = {}
    models = []
    for m in parse(open(sys.argv[1], encoding='utf-8').read()):
        if m.attributes.get('hpPrinterLanguage') not in LANGUAGES:
            continue
        # Small photo printers take no paper that potg offers, apart from A6 and envelopes.
        if not {'A4', 'Letter'} & set(m.media):
            continue
        number = classes.setdefault(describe(m), len(classes))
        models.append((number, re.search(r'MDL:([^;]*)', m.ids[0])[1], m.name))
    for rows, number in classes.items():
        for letter, *fields in rows:
            print(letter, number, *fields, sep='\t')
    for model in sorted(models, key=lambda m: m[2].lower()):
        print('M', *model, sep='\t')
