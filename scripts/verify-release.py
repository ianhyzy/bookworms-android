#!/usr/bin/env python3
"""Inspect packaged release artifacts without needing credentials or a store upload."""
import argparse
import pathlib
import struct
import sys
import zipfile

# Matches the signing material that .gitignore keeps out of the repository.
SIGNING_SUFFIXES = ('.jks', '.keystore', '.p12', '.pfx', '.key', '.pem')


def require(condition, message):
    if not condition:
        sys.exit(message)


def verify(path):
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(any(n.endswith('baseline.prof') for n in names), 'Missing packaged Baseline Profile')
        require(not any(n.lower().endswith(SIGNING_SUFFIXES) for n in names), 'Private signing material in artifact')
        libraries = [n for n in names if '/lib/' in '/' + n and n.endswith('.so')]
        abis = {n.split('/lib/')[-1].split('/')[0] for n in ('/' + x for x in libraries)}
        if libraries:
            require({'armeabi-v7a', 'arm64-v8a'} <= abis, 'Native libraries must support both ARM architectures')
        for name in libraries:
            raw = archive.read(name)
            require(raw[:4] == b'\x7fELF', f'Invalid ELF: {name}')
            is64 = raw[4] == 2
            order = '<' if raw[5] == 1 else '>'
            if not is64:
                continue
            phoff = struct.unpack_from(order + 'Q', raw, 32)[0]
            entsize, count = struct.unpack_from(order + 'HH', raw, 54)
            for i in range(count):
                offset = phoff + i * entsize
                kind = struct.unpack_from(order + 'I', raw, offset)[0]
                alignment = struct.unpack_from(order + 'Q', raw, offset + 48)[0]
                if kind == 1:
                    require(alignment >= 16384, f'ELF load segment lacks 16 KB alignment: {name}')
        print(f'{path.name}: Baseline Profile present; {len(libraries)} native libraries checked.')
        if not libraries:
            print('No app-bundled native code: the managed app has no ABI split or ELF page-size dependency.')
        print('This structural check does not verify signing, Play acceptance, manifest policy, or physical TV behavior.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('artifact', type=pathlib.Path)
    verify(parser.parse_args().artifact)
