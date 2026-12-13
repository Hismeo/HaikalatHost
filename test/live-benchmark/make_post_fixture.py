"""Build a shader-fallback resource pack from the installed Minecraft 1.21.1 client."""
import argparse
import hashlib
import json
from pathlib import Path
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('client', type=Path, help='Minecraft 1.21.1 client JAR')
    parser.add_argument('output', type=Path, help='New resource-pack ZIP file')
    parser.add_argument('--cutout', action='store_true', help='Override the cutout fragment shader as well')
    args = parser.parse_args()
    shader = 'assets/minecraft/shaders/program/transparency.fsh'
    cutout = 'assets/minecraft/shaders/core/rendertype_cutout.fsh'
    with ZipFile(args.client) as client:
        version = json.loads(client.read('version.json'))
        source = client.read(shader)
        terrain = client.read(cutout) if args.cutout else None
    original = b'fragColor = vec4( texelAccum.rgb, 1.0 );'
    replacement = b'fragColor = vec4( texelAccum.rgb * vec3(0.75, 1.0, 0.9), 1.0 );'
    if version['id'] != '1.21.1' or source.count(original) != 1:
        raise ValueError('Unexpected transparency shader in the client JAR')
    if terrain is not None and terrain.count(b'color.a < 0.1') != 1:
        raise ValueError('Unexpected cutout shader in the client JAR')
    pack = {'pack_format': version['pack_version']['resource'], 'description': 'Haikalat post fallback regression'}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(args.output, 'x', ZIP_DEFLATED) as output:
        output.writestr(ZipInfo('pack.mcmeta'), json.dumps({'pack': pack}), ZIP_DEFLATED)
        output.writestr(ZipInfo(shader), source.replace(original, replacement), ZIP_DEFLATED)
        if terrain is not None:
            output.writestr(ZipInfo(cutout), terrain.replace(b'color.a < 0.1', b'color.a < 0.3'), ZIP_DEFLATED)
    print(f'{hashlib.sha256(args.output.read_bytes()).hexdigest()}  {args.output}')


if __name__ == '__main__':
    main()
