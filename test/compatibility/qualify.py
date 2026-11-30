"""Gate the frozen Host compatibility matrix on fresh production-client evidence."""
import argparse
import csv
from datetime import datetime
import hashlib
import json
from pathlib import Path
import struct

from prepare import DEPS, ORDER


STAGES = ('AFTER_PARTICLES', 'HUD')
GRAPHICS = ('FANCY', 'FABULOUS')


def require(valid, issue):
    if not valid:
        raise ValueError(issue)


def read_json(path):
    return json.loads(path.read_text(encoding='utf8'))


def sha256(path):
    sha = hashlib.sha256()
    with path.open('rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            sha.update(block)
    return sha.hexdigest()


def png_extent(path):
    with path.open('rb') as f:
        header = f.read(24)
    require(len(header) == 24 and header[:16] == b'\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR', f'Invalid screenshot header: {path.name}')
    return '%dx%d' % struct.unpack('>II', header[16:24])


def verify_case(root, name, plans, candidates, host, host_hash):
    folder = root / 'runs' / (name + '-host')
    manifest_path = folder / 'manifest.json'
    result_path = folder / 'result.json'
    manifest = read_json(manifest_path)
    record = read_json(folder / 'run.json')
    process = read_json(folder / 'process.json')
    require(record['manifest_sha256'] == sha256(manifest_path), 'Run manifest no longer matches')
    require(manifest['case'] == name and manifest['host'] is True and
            manifest['minecraft'] == '1.21.1' and manifest['neoforge'] == '21.1.267', 'Wrong case, renderer or runtime')
    require(record['result_status'] == 'PASS' and type(record['exit_code']) is int and record['exit_code'] == 0
            and record['fresh_result'] is True and record['test_completed'] is True
            and record['auto_close'] is True and record['client_retained'] is False, 'Not a fresh PASS with normal client exit')
    require(record['pid'] == process['pid'], 'Launch process does not match the run')
    start = datetime.fromisoformat(record['started_utc']).timestamp()
    finish = datetime.fromisoformat(record['completed_utc']).timestamp()
    require(manifest_path.stat().st_mtime < start <= finish, 'Bad launch timeline')

    def evidence(path):
        require(start <= path.stat().st_mtime <= finish + 1, f'File is outside the run: {path.name}')
        return path

    artifacts = {a['file']: a['sha256'] for a in manifest['artifacts']}
    require(len(artifacts) == len(manifest['artifacts']), 'Duplicate artifact entries')
    require(artifacts.get(host.name) == host_hash, 'Tested Host SHA-256 differs from the supplied release JAR')
    require('compatprobe.jar' in artifacts, 'No production-client compatibility probe')
    mods = ORDER if name == 'combined' else [name]
    mods = dict.fromkeys([*mods, *(dep for mod in mods for dep in DEPS.get(mod, ()))])
    expected = {candidates[key]['file']: candidates[key]['sha256'] for key in mods}
    require(artifacts.keys() == expected.keys() | {host.name, 'compatprobe.jar'}, 'Unexpected or missing target/dependency JAR')
    require(all(artifacts[file] == digest for file, digest in expected.items()), 'Third-party/dependency SHA-256 differs from the pinned input')
    require({path.name for path in (folder / 'mods').glob('*.jar')} == artifacts.keys(), 'Mod directory differs from manifest')
    for file, digest in artifacts.items():
        require(sha256(folder / 'mods' / file) == digest, f'Run artifact no longer matches: {file}')

    scenario = folder / 'scenario.json'
    require(sha256(scenario) == manifest['scenario_sha256'], 'Tested scenario changed')
    if name == 'combined':
        ids = [key + '-' + scene['id'] for key in ORDER for scene in plans[key]['scenes']]
        ids += [scene['id'] for scene in plans[name]['scenes']]
        require([scene['id'] for scene in read_json(scenario)['scenes']] == ids, 'Combined scenario coverage changed')
    else:
        require(read_json(scenario) == plans[name], 'Individual scenario coverage changed')
        ids = [scene['id'] for scene in plans[name]['scenes']]
    expected_scenes = [graphics + '-' + scene for graphics in GRAPHICS for scene in ids]

    result = read_json(evidence(result_path))
    require(result['status'] == 'PASS' and result['case'] == name and result['host'] is True
            and result['errors'] == [] and result['glErrors'] == [], 'Result contains a scene or GL failure')
    require([s['scene'] for s in result['scenes']] == expected_scenes, 'Missing, repeated or out-of-order client scene')
    for scene in result['scenes']:
        label = scene['scene']
        require(scene['frames'] > 0 and scene['worldHandoffs'] > 0 and scene['hudHandoffs'] > 0,
                f'No render/handoff proof: {label}')
        screenshots = [p for p in folder.glob(label + '-*.png') if start <= p.stat().st_mtime <= finish + 1]
        require(any(png_extent(p) in scene['framebufferSizes'] for p in screenshots), 'No current screenshot at scene extent: ' + label)

    measured_scenes = set()
    with evidence(folder / 'frames.csv').open(newline='', encoding='utf8') as f:
        for row in csv.DictReader(f):
            require(int(row['frame_interval_ns']) > 0 and int(row['render_cpu_ns']) > 0, 'Invalid compatibility frame timing')
            measured_scenes.add(row['graphics'] + '-' + row['scene'])
    require(measured_scenes == set(expected_scenes), 'Frame timing does not cover the whole scenario plan')

    expected_handoffs = {(scene, stage) for scene in expected_scenes for stage in STAGES}
    with evidence(folder / 'handoff.csv').open(newline='', encoding='utf8') as f:
        for row in csv.DictReader(f):
            require(row['completed'] == 'true', 'Incomplete render handoff in captured samples')
            expected_handoffs.discard((row['scene'], row['stage']))
    require(not expected_handoffs, 'Missing measured handoff samples: ' + str(sorted(expected_handoffs)))
    metrics = evidence(folder / 'handoff-metrics.txt').read_text(encoding='utf8').splitlines()
    require('dropped=0' in metrics, 'Some requested handoff samples were dropped or not recorded')
    return {'case': name, 'status': 'PASS', 'scenes': len(expected_scenes), 'sha256': host_hash,
            'manifest_sha256': record['manifest_sha256'], 'gpu': result['gpu'], 'gl': result['glVersion']}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, required=True, help='Report root containing pinned inputs and production runs')
    parser.add_argument('--host-jar', type=Path, required=True)
    parser.add_argument('--singles', action='store_true', help='Verify prerequisites without requiring combined evidence yet')
    args = parser.parse_args()
    root, host = args.out.resolve(strict=True), args.host_jar.resolve(strict=True)
    plans = read_json(Path(__file__).with_name('scenarios.json'))
    candidates = read_json(root / 'candidates.json')['mods']
    host_hash = sha256(host)
    cases = []
    for name in ORDER if args.singles else [*ORDER, 'combined']:
        try:
            case = verify_case(root, name, plans, candidates, host, host_hash)
            print(name, case['status'], case['scenes'])
        except (OSError, KeyError, ValueError) as failure:
            case = {'case': name, 'status': 'NOT_QUALIFIED', 'reason': str(failure)}
            print(name, case['status'], case['reason'])
        cases.append(case)
    accepted = all(case['status'] == 'PASS' for case in cases)
    output = root / ('qualification-singles.json' if args.singles else 'qualification-matrix.json')
    output.write_text(json.dumps({'host_sha256': host_hash, 'accepted': accepted, 'cases': cases}, indent=2) + '\n', encoding='utf8')
    if not accepted:
        raise SystemExit('Compatibility evidence did not pass the gate')


if __name__ == '__main__':
    main()
