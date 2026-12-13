"""Resolve an installed, hash-checked Minecraft 1.21.1 / Prism Windows runtime."""
import hashlib
import json
import os
from pathlib import Path
from urllib.parse import urlsplit
from zipfile import ZipFile


def argfile(path, args):
    # java and javac interpret backslashes as escapes inside quoted argument files.
    with path.open('w', encoding='utf8') as output:
        for value in args:
            argument = str(value).replace('\\', '/').replace('"', '\\"')
            output.write(f'"{argument}"\n')


def runtime(prism, out, runtime_cache, version):
    libraries = prism / 'libraries'
    installer = libraries / 'net/neoforged/neoforge' / version / f'neoforge-{version}-installer.jar'
    with ZipFile(installer) as archive:
        loader = json.loads(archive.read('version.json'))

    paths = {}

    def add(entry):
        # Prism's 1.21.1 metadata lists native classifiers per platform.
        if 'rules' in entry and not any(rule['action'] == 'allow' and rule.get('os', {}).get('name') == 'windows'
                                        for rule in entry['rules']):
            return
        artifact = entry['downloads']['artifact']
        location = artifact.get('path') or urlsplit(artifact['url']).path.lstrip('/')
        group, name, revision, *classifier = entry['name'].split(':')
        path = libraries / location
        if not path.is_file():
            path = libraries / group.replace('.', '/') / name / revision / f'{name}-{revision}.jar'
        if not path.is_file() and runtime_cache is not None:
            path = runtime_cache / Path(location).name
        if not path.is_file() or hashlib.sha1(path.read_bytes()).hexdigest() != artifact['sha1']:
            raise RuntimeError(f'Missing or corrupt runtime library {entry["name"]}: {path}')
        if (group, name) == ('it.unimi.dsi', 'fastutil') and (revision != '8.5.12' or classifier):
            raise RuntimeError(f'Unexpected Minecraft primitive collection library: {entry["name"]}')
        # A loader override replaces the game coordinate, not the other native classifiers.
        paths[(group, name, *classifier)] = path

    minecraft = json.loads((prism / 'meta/net.minecraft/1.21.1.json').read_text(encoding='utf8'))
    lwjgl = json.loads((prism / 'meta/org.lwjgl3/3.3.3.json').read_text(encoding='utf8'))
    for entry in minecraft['libraries'] + lwjgl['libraries'] + loader['libraries']:
        add(entry)
    if ('it.unimi.dsi', 'fastutil') not in paths:
        raise RuntimeError('Minecraft must supply fastutil 8.5.12')

    legacy = out / 'classpath.txt'
    legacy.write_text('\n'.join(str(path) for path in paths.values()), encoding='utf8')
    jvm = [arg.replace('${library_directory}', libraries.as_posix()).replace('${classpath_separator}', os.pathsep)
           .replace('${version_name}', 'neoforge-' + version) for arg in loader['arguments']['jvm']]
    return list(paths.values()), loader, jvm, minecraft['assetIndex']['id'], legacy
