#!/usr/bin/env python3
"""Verify launcher resources in a signed APK, including shortened ZIP entry names."""
from pathlib import Path
import re
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def verify(aapt2, apk, source):
    def dump(kind, *args):
        return subprocess.check_output([aapt2, 'dump', kind, apk, *args], text=True)

    resources = {}
    current = None
    for line in dump('resources').splitlines():
        header = re.fullmatch(r'\s*resource (0x[0-9a-f]+) (\S+).*', line)
        if header:
            current = ({}, header[1])
            resources[header[2]] = current
        entry = re.fullmatch(r'\s*\(([^)]*)\) \(file\) (\S+) type=(\S+).*', line)
        if entry and current:
            current[0][entry[1]] = (entry[2], entry[3])

    def resource(name):
        require(name in resources, f"Missing compiled resource: {name}")
        return resources[name]

    def attr_reference(tree, name):
        match = re.search(rf':{name}\(0x[0-9a-f]+\)=@(0x[0-9a-f]+)\b', tree)
        return match[1] if match else None

    def xml(file):
        return dump('xmltree', '--file', file)

    layers = {}
    for layer in ('background', 'foreground', 'monochrome'):
        name = f'ic_launcher_{layer}'
        files, identifier = resource(f'drawable/{name}')
        require(files[''][1] == 'XML', f'{name} is not compiled XML')
        tree = xml(files[''][0])
        require('E: vector ' in tree, f'{name} is not a vector')
        # Compare path data to the checked-in Agent emblem, not only resource names.
        reference = ET.parse(source / 'drawable' / f'{name}.xml')
        paths = [p.attrib['{http://schemas.android.com/apk/res/android}pathData'] for p in reference.findall('.//path')]
        compiled_paths = re.findall(r':pathData\(0x[0-9a-f]+\)="([^"]+)"', tree)
        require(paths and compiled_paths == paths, f'{name} artwork differs from the source')
        layers[layer] = identifier

    manifest = xml('AndroidManifest.xml')
    densities = dict(mdpi=48, hdpi=72, xhdpi=96, xxhdpi=144, xxxhdpi=192)
    with zipfile.ZipFile(apk) as archive:
        for name, attribute in (('ic_launcher', 'icon'), ('ic_launcher_round', 'roundIcon')):
            files, identifier = resource(f'mipmap/{name}')
            require(attr_reference(manifest, attribute) == identifier, f'Manifest does not select {name}')
            adaptive = [v for k, v in files.items() if k in ('anydpi', 'anydpi-v26')]
            require(len(adaptive) == 1 and adaptive[0][1] == 'XML', f'Missing adaptive XML: {name}')
            tree = xml(adaptive[0][0])
            require('E: adaptive-icon ' in tree, f'{name} is not an adaptive icon')
            for layer, identifier in layers.items():
                match = re.search(rf'E: {layer} \(line=[^\n]+\)\n([^\n]+)', tree)
                require(match and attr_reference(match[1], 'drawable') == identifier, f'{name} has wrong {layer} layer')
            for density, px in densities.items():
                path, kind = files[density]
                with archive.open(path) as png:
                    header = png.read(24)
                require(kind == 'PNG' and header.startswith(b'\x89PNG\r\n\x1a\n') and
                        len(header) == 24 and struct.unpack('>II', header[16:24]) == (px, px),
                        f'{name} has an invalid {density} fallback')
    print(f'{apk}: adaptive standard + round, monochrome and ten legacy mipmaps verified')


if __name__ == '__main__':
    if len(sys.argv) != 4:
        raise SystemExit('Usage: verify_launcher_apk.py AAPT2 APK SOURCE_RES_DIR')
    verify(sys.argv[1], sys.argv[2], Path(sys.argv[3]))
