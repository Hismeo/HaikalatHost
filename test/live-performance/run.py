"""Launch identically configured production clients in isolated copies of a benchmark world."""
import argparse
import csv
from datetime import datetime, timezone
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[2]
SOURCES = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT / 'test' / 'compatibility'))
from prepare import argfile, runtime  # reuse the pinned, hash-checked NeoForge 21.1.267 runtime


def digest(path):
    sha = hashlib.sha256()
    with path.open('rb') as source:
        for block in iter(lambda: source.read(1 << 20), b''):
            sha.update(block)
    return sha.hexdigest()


def fingerprint_world(root):
    files = [p for p in root.rglob('*') if p.is_file() and p.name != 'session.lock']
    return {p.relative_to(root).as_posix(): digest(p) for p in sorted(files)}


def options(args):
    return '\n'.join([
        'version:3955', 'onboardAccessibility:false', 'pauseOnLostFocus:false', 'fullscreen:false',
        f'renderDistance:{args.distance}', f'simulationDistance:{args.distance}', 'maxFps:260', 'enableVsync:false',
        'graphicsMode:' + str(['FAST', 'FANCY', 'FABULOUS'].index(args.graphics)),
        'renderClouds:"true"', 'guiScale:2', 'fov:0.0', 'tutorialStep:none',
        'resourcePacks:[]', 'incompatibleResourcePacks:[]', 'soundCategory_master:0.0', '',
    ])


def prepare_probe(args, out, libs):
    classes = out / 'classes'
    classes.mkdir()
    javac_args = out / 'javac-args.txt'
    cp = os.pathsep.join(str(x) for x in [args.compile_mc, *libs])
    sources = [SOURCES / name for name in ('LiveProbe.java', 'TraversalFixture.java', 'MouseMixin.java', 'SwapMixin.java')]
    argfile(javac_args, ['-proc:none', '--release', '21', '-encoding', 'UTF-8', '-cp', cp, '-d', classes, *sources])
    subprocess.run([str(args.java_home / 'bin/javac.exe'), '@' + str(javac_args)], check=True)
    probe = out / 'hostperf.jar'
    with ZipFile(probe, 'w', ZIP_DEFLATED) as archive:
        archive.writestr('META-INF/neoforge.mods.toml', '''modLoader="javafml"
loaderVersion="[4,)"
license="All Rights Reserved"
[[mods]]
modId="hostperf"
version="1"
displayName="Host production client performance probe"
[[mixins]]
config="hostperf.mixins.json"
''')
        archive.writestr('hostperf.mixins.json', json.dumps({
            'required': True, 'package': 'com.haikalat.check.performance.mixin', 'compatibilityLevel': 'JAVA_21',
            'client': ['MouseMixin', 'SwapMixin'], 'injectors': {'defaultRequire': 1},
        }))
        for path in sorted(classes.rglob('*.class')):
            archive.write(path, path.relative_to(classes).as_posix())
    return probe


def run_client(args, out, run, probe, world, launch):
    folder = out / run['case']
    (folder / 'mods').mkdir(parents=True)
    shutil.copytree(world, folder / 'saves/Fixture', ignore=shutil.ignore_patterns('session.lock'))
    shutil.copyfile(probe, folder / 'mods' / probe.name)
    if run['jar']:
        jar = Path(run['jar'])
        if digest(jar) != run['sha256']:
            raise RuntimeError('Frozen renderer changed: ' + str(jar))
        shutil.copyfile(jar, folder / 'mods' / jar.name)
    if run.get('config'):
        config = Path(run['config'])
        if digest(config) != run['config_sha256']:
            raise RuntimeError('Frozen client configuration changed: ' + str(config))
        (folder / 'config').mkdir()
        shutil.copyfile(config, folder / 'config' / 'haikalathost-client.toml')
    (folder / 'options.txt').write_text(options(args), encoding='utf8')
    libs, loader, jvm, index, legacy = launch
    properties = dict(variant=run['case'], warmup=args.warmup, duration=args.seconds, distance=args.distance,
                      width=args.width, height=args.height, graphics=args.graphics, yaw=args.yaw, pitch=args.pitch,
                      keepWindow=str(args.keep_window).lower(), gpuTiming=str(not args.no_gpu_timing).lower(),
                      allowUnfocused=str(args.allow_unfocused).lower(), expectHost=str(run['type'] == 'host').lower(),
                      expectSodium=str(run['type'] == 'sodium').lower(), traverse=str(args.traverse).lower(),
                      travelSteps=args.travel_steps, travelStepBlocks=args.travel_step_blocks,
                      travelIntervalTicks=args.travel_interval_ticks, travelAltitude=args.travel_altitude,
                      travelLegs=args.travel_legs, deadline=args.timeout - 30)
    jfr = ['-XX:StartFlightRecording=settings=profile,filename=profile.jfr,dumponexit=true'] if args.jfr else []
    key = 'haikalathost.'
    extras = ['-D' + key + prop for prop in args.host_property] if run['type'] == 'host' else []
    if run['type'] == 'host':
        extras += ['-D' + key + prop for prop in args.variant_properties.get(run['name'], [])]
    run['host_properties'] = extras
    argfile(folder / 'java-args.txt', ['-Xms2g', '-Xmx5g', '-Dfile.encoding=UTF-8', *jvm, *jfr, *extras,
        '-DlegacyClassPath.file=' + legacy.as_posix(), *[f'-Dhostperf.{k}={v}' for k, v in properties.items()],
        '-cp', os.pathsep.join(map(str, libs)), 'cpw.mods.bootstraplauncher.BootstrapLauncher',
        '--username', 'Dev', '--accessToken', '0', '--userType', 'legacy', '--versionType', 'release',
        '--version', 'neoforge-21.1.267', '--gameDir', folder, '--assetsDir', args.prism / 'assets', '--assetIndex', index,
        '--width', args.width, '--height', args.height, '--quickPlaySingleplayer', 'Fixture', *loader['arguments']['game']])
    print('START', run['case'], flush=True)
    nv = shutil.which('nvidia-smi')
    with (folder / 'console.log').open('wb') as log, (folder / 'gpu-system.csv').open('wb') as gpu_log:
        monitor = None
        if nv and not args.no_vram:
            monitor = subprocess.Popen([nv, '--query-gpu=timestamp,uuid,name,memory.used,memory.total', '--format=csv', '-l', '1'],
                cwd=folder, stdout=gpu_log, stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
        try:
            with (folder / 'process.json').open('w', encoding='utf8') as state:
                game = subprocess.Popen([str(args.java_home / 'bin/java.exe'), '@' + str(folder / 'java-args.txt')], cwd=folder,
                    stdout=log, stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
                json.dump({'pid': game.pid, 'start_utc': datetime.now(timezone.utc).isoformat()}, state)
            try:
                code = game.wait(timeout=args.timeout if not args.keep_window else None)
            except subprocess.TimeoutExpired:
                with (folder / 'threads.txt').open('wb') as trace:
                    try:
                        subprocess.run([str(args.java_home / 'bin/jcmd.exe'), str(game.pid), 'Thread.print', '-l'],
                            stdout=trace, stderr=subprocess.STDOUT, timeout=30)
                    except subprocess.TimeoutExpired:
                        pass
                raise RuntimeError(f'Client exceeded deadline; left isolated PID {game.pid} for investigation: {folder}')
        finally:
            if monitor is not None and monitor.poll() is None:
                monitor.terminate()
                monitor.wait(timeout=10)
    if code or not (folder / 'result.properties').is_file():
        detail = (folder / 'failure.txt').read_text('utf8') if (folder / 'failure.txt').exists() else 'see console.log'
        raise RuntimeError(f'Unaccepted client exit {code}: {folder}: {detail}')
    rows = summarize(folder, run, args.travel_legs if args.traverse else 0)
    print('PASS', run['case'], ' '.join(f'{row["scene"]}={row["fps"]:.1f}fps' for row in rows), flush=True)
    return rows


def percentile(values, fraction):
    values = sorted(values)
    index = fraction * (len(values) - 1)
    low = int(index)
    return values[low] + (values[math.ceil(index)] - values[low]) * (index - low)


def system_vram(folder, renderer, start_ms, end_ms):
    # nvidia-smi reports total adapter use and local timestamps, not per-client allocation.
    with (folder / 'gpu-system.csv').open(newline='', encoding='utf8', errors='replace') as file:
        rows = csv.DictReader(file, skipinitialspace=True)
        used_by_gpu = {}
        for row in rows:
            name = (row.get('name') or '').strip()
            if not name or name not in renderer:
                continue
            try:
                stamp = datetime.strptime(row['timestamp'], '%Y/%m/%d %H:%M:%S.%f').timestamp() * 1000
                memory = int(row['memory.used [MiB]'].split()[0])
            except (KeyError, ValueError, IndexError, OverflowError):
                continue
            if start_ms <= stamp < end_ms:
                used_by_gpu.setdefault(row['uuid'], []).append(memory)
    return next(iter(used_by_gpu.values())) if len(used_by_gpu) == 1 else []


def write_terrain_storage(folder, props, phases):
    """Align one-second upload/replica counters without assigning boundary buckets to either phase."""
    windows = {s: (int(props[s + '.start_epoch_ms']), int(props[s + '.end_epoch_ms'])) for s in phases}
    rows = []
    previous = None
    storage = re.compile(r'^TERRAIN_STORAGE (\d+) ((?:[A-Za-z]+=-?\d+ ?)+)$')
    with (folder / 'console.log').open(encoding='utf8', errors='replace') as source:
        for line in source:
            match = storage.fullmatch(line.strip())
            if not match:
                continue
            timestamp = int(match.group(1))
            scene = next((s for s, (begin, end) in windows.items()
                          if previous is not None and begin <= previous < timestamp <= end), '')
            counters = dict((k, int(v)) for k, v in (pair.split('=', 1) for pair in match.group(2).split()))
            rows.append(dict(phase=scene, start_epoch_ms=previous if previous is not None else '',
                             end_epoch_ms=timestamp, **counters))
            previous = timestamp
    if rows:
        with (folder / 'terrain-storage.csv').open('w', newline='', encoding='utf8') as file:
            writer = csv.DictWriter(file, sorted(set().union(*(row.keys() for row in rows))))
            writer.writeheader()
            writer.writerows(rows)
    return rows


def verify_route_legs(folder, props, storage, storage_expected):
    legs = int(props.get('traverse.legs', 1))
    if legs == 1:
        return
    with (folder / 'route-legs.csv').open(newline='', encoding='utf8') as file:
        endpoints = list(csv.DictReader(file))
    steps = int(props['traverse.steps_per_leg'])
    previous = int(props['traverse.start_epoch_ms'])
    phase_end = int(props['traverse.end_epoch_ms'])
    phase_ns = int(props['traverse.elapsed_ns'])
    previous_ns = 0
    batches = []
    if len(endpoints) != legs or steps * legs != int(props['traverse.steps']):
        raise RuntimeError('Incomplete route leg evidence: ' + str(folder))
    for leg, end in enumerate(endpoints, start=1):
        begin, finish = int(end['stable_start_epoch_ms']), int(end['stable_end_epoch_ms'])
        elapsed = int(end['settled_elapsed_ns'])
        if (int(end['leg']) != leg or int(end['rendered_step']) != steps * leg
                or end['endpoint'] != ('east' if leg % 2 else 'origin')
                or not (previous <= begin < finish <= phase_end and previous_ns < elapsed <= phase_ns)
                or any(int(end[key]) <= 0 for key in ('loaded_chunks', 'client_chunk_loads', 'client_chunk_unloads'))):
            raise RuntimeError(f'Invalid endpoint evidence for route leg {leg}: {folder}')
        previous, previous_ns = finish, elapsed
        buckets = [row for row in storage if row['phase'] == 'traverse'
                   and begin <= row['start_epoch_ms'] < row['end_epoch_ms'] <= finish]
        if storage_expected and not buckets:
            raise RuntimeError(f'No complete storage sample at settled endpoint {leg}: {folder}')
        if buckets:
            batch = dict(leg=leg, endpoint=end['endpoint'], samples=len(buckets))
            for key in ('vStorage', 'vLive', 'iStorage', 'iLive'):
                values = [row[key] for row in buckets]
                batch[key + 'Min'], batch[key + 'Max'] = min(values), max(values)
            batches.append(batch)
    if batches:
        with (folder / 'terrain-leg-storage.csv').open('w', newline='', encoding='utf8') as file:
            writer = csv.DictWriter(file, list(batches[0]))
            writer.writeheader()
            writer.writerows(batches)


def summarize(folder, run, expected_legs=None):
    props = dict(line.split('=', 1) for line in (folder / 'result.properties').read_text('utf8').splitlines()
                 if '=' in line and not line.startswith('#'))
    with (folder / 'frames.csv').open(newline='', encoding='utf8') as file:
        frames = list(csv.DictReader(file))
    with (folder / 'checks.csv').open(newline='', encoding='utf8') as file:
        checks = list(csv.DictReader(file))
    results = []
    phases = props.get('phases', 'fixed,turn').split(',')
    if expected_legs is not None and (('traverse' in phases) != bool(expected_legs)
            or expected_legs and int(props.get('traverse.legs', 1)) != expected_legs):
        raise RuntimeError('Traversal settings do not match the launch: ' + str(folder))
    for scene in phases:
        samples = [f for f in frames if f['phase'] == scene]
        verify = [c for c in checks if c['phase'] == scene]
        if not samples or not verify or sum(int(f['interval_ns']) for f in samples) != int(props[f'{scene}.elapsed_ns']):
            raise RuntimeError('Invalid or missing measured frame intervals: ' + str(folder))
        if scene == 'traverse' and any(int(props['traverse.' + key]) <= 0 for key in
                                       ('steps', 'blocks', 'client_chunk_loads', 'client_chunk_unloads')):
            raise RuntimeError('Missing traversal evidence: ' + str(folder))
        interval = [int(f['interval_ns']) / 1e6 for f in samples]
        render = [int(f['render_wall_ns']) / 1e6 for f in samples]
        gpu = [int(f['gpu_timestamp_ns']) / 1e6 for f in samples if f['gpu_timestamp_ns']]
        slow = sorted(interval, reverse=True)[:math.ceil(len(interval) * .01)]
        cpu, allocated = [int(props[scene + suffix]) for suffix in ('.thread_cpu_ns', '.thread_allocated_bytes')]
        vram = system_vram(folder, props['gpu'], int(props[scene + '.start_epoch_ms']), int(props[scene + '.end_epoch_ms']))
        row = dict(case=run['case'], variant=run['name'], scene=scene, frames=len(samples), fps=1000 * len(samples) / sum(interval),
                   p50_ms=percentile(interval, .50), p95_ms=percentile(interval, .95), p99_ms=percentile(interval, .99),
                   one_percent_low_fps=1000 * len(slow) / sum(slow), worst_ms=max(interval), frames_over_50ms=sum(ms > 50 for ms in interval),
                   render_wall_mean_ms=sum(render) / len(render), render_thread_cpu_ms=cpu / len(samples) / 1e6 if cpu >= 0 else '',
                   render_thread_allocated_bytes=allocated / len(samples) if allocated >= 0 else '', timed_gpu_frames=len(gpu),
                   gpu_span_p50_ms=percentile(gpu, .50) if gpu else '', gpu_span_p95_ms=percentile(gpu, .95) if gpu else '',
                   gpu_span_p99_ms=percentile(gpu, .99) if gpu else '',
                   vram_system_samples=len(vram), vram_system_p50_mib=percentile(vram, .50) if vram else '',
                   vram_system_peak_mib=max(vram) if vram else '', all_checkpoints_focused=all(c['focused'] == 'true' for c in verify),
                   chunks_min=min(int(c['loaded_chunks']) for c in verify), chunks_max=max(int(c['loaded_chunks']) for c in verify),
                   graphics=props['settings'], clouds=props['clouds'], gpu=props['gpu'], gl=props['gl'], java=props['java'], camera=props['camera'],
                   route_steps=props.get(scene + '.steps', ''), route_blocks=props.get(scene + '.blocks', ''),
                   client_chunk_loads=props.get(scene + '.client_chunk_loads', ''), client_chunk_unloads=props.get(scene + '.client_chunk_unloads', ''))
        results.append(row)
    storage = write_terrain_storage(folder, props, phases)
    for row in storage:
        if any(not 0 <= row.get(arena + 'Live', -1) <= row.get(arena + 'Storage', -1) for arena in ('v', 'i')):
            raise RuntimeError('Invalid arena occupancy in terrain storage evidence: ' + str(folder))
    if 'traverse' in phases:
        properties = dict(item[2:].split('=', 1) for item in run.get('host_properties', []))
        storage_expected = properties.get('haikalathost.terrainStats', '').lower() == 'true'
        if storage_expected and not any(row['phase'] == 'traverse' for row in storage):
            raise RuntimeError('No complete traversal storage sample: ' + str(folder))
        verify_route_legs(folder, props, storage, storage_expected)
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, required=True, help='New output directory, never overwritten')
    parser.add_argument('--world', type=Path, required=True, help='Existing local fixture world, read-only input')
    parser.add_argument('--variant', action='append', required=True, help='vanilla or label=Host.jar, in run order')
    parser.add_argument('--sodium', type=Path, help='Separate optional reference; never combined with Host')
    parser.add_argument('--host-property', action='append', default=[], help='Set haikalathost.<key>=<value> for all Host variants')
    parser.add_argument('--variant-property', action='append', default=[], help='Set label:key=value on one Host variant')
    parser.add_argument('--variant-config', action='append', default=[], help='Set label=haikalathost-client.toml for one Host variant')
    parser.add_argument('--prism', type=Path, default=Path(os.environ['APPDATA']) / 'PrismLauncher')
    parser.add_argument('--runtime-cache', type=Path, help='Use SHA-1 verified files here for missing Prism libraries')
    java_home = os.getenv('JAVA_HOME')
    parser.add_argument('--java-home', type=Path, default=java_home, required=not java_home, help='Java 21 home (defaults to JAVA_HOME)')
    parser.add_argument('--compile-mc', type=Path, default=ROOT / 'build/moddev/artifacts/neoforge-21.1.215.jar')
    parser.add_argument('--width', type=int, default=1280)
    parser.add_argument('--height', type=int, default=720)
    parser.add_argument('--distance', type=int, default=16)
    parser.add_argument('--graphics', choices=['FANCY', 'FABULOUS'], default='FANCY')
    parser.add_argument('--yaw', type=float, default=80.85)
    parser.add_argument('--pitch', type=float, default=38.25)
    parser.add_argument('--warmup', type=int, default=15)
    parser.add_argument('--seconds', type=int, default=15)
    parser.add_argument('--traverse', action='store_true', help='Replace fixed/turn with an acknowledged cold-approach route')
    parser.add_argument('--travel-steps', type=int, default=64, help='Acknowledged positions per leg')
    parser.add_argument('--travel-legs', type=int, default=1, help='Alternate east and return legs; >1 waits at settled endpoints')
    parser.add_argument('--travel-step-blocks', type=int, default=16)
    parser.add_argument('--travel-interval-ticks', type=int, default=6)
    parser.add_argument('--travel-altitude', type=int, default=160)
    parser.add_argument('--timeout', type=int, default=360)
    parser.add_argument('--repeats', type=int, default=1)
    parser.add_argument('--jfr', action='store_true', help='Record diagnostic JFR (do not mix with unprofiled comparisons)')
    parser.add_argument('--no-gpu-timing', action='store_true')
    parser.add_argument('--no-vram', action='store_true')
    parser.add_argument('--keep-window', action='store_true')
    parser.add_argument('--allow-unfocused', action='store_true', help='Diagnostic only; no focused benchmark claim')
    args = parser.parse_args()
    if not (args.world / 'level.dat').is_file() or not args.compile_mc.is_file():
        parser.error('World level.dat or Gradle-prepared compile JAR missing')
    if not (2 <= args.distance <= 32 and args.warmup >= 2 and args.seconds >= 2 and args.repeats > 0):
        parser.error('Distance must be 2–32; use positive repetitions and ≥2 seconds per phase')
    if not 60 <= args.timeout <= 3600:
        parser.error('Timeout must be 60–3600 seconds')
    if not args.traverse and args.travel_legs != 1:
        parser.error('--travel-legs requires --traverse')
    if args.traverse and not (4 <= args.travel_steps <= 160 and 4 <= args.travel_step_blocks <= 48
            and 4 <= args.travel_interval_ticks <= 20 and 64 <= args.travel_altitude <= 300 and 1 <= args.travel_legs <= 16):
        parser.error('Invalid traversal route bounds')
    if any(not key or not sep for key, sep, _ in (prop.partition('=') for prop in args.host_property)):
        parser.error('Expected --host-property key=value')
    variants = []
    for value in args.variant:
        name, equals, file = value.partition('=')
        if not re.fullmatch(r'[A-Za-z0-9_-]+', name) or (not equals and name != 'vanilla'):
            parser.error('Expected vanilla or label=Host.jar')
        variants.append(dict(name=name, type='host' if equals else 'vanilla', source=Path(file).resolve(strict=True) if equals else None))
    if args.sodium:
        variants.append(dict(name='sodium', type='sodium', source=args.sodium.resolve(strict=True)))
    if len(variants) != len({v['name'] for v in variants}):
        parser.error('Duplicate variant label')
    args.variant_properties = {v['name']: [] for v in variants if v['type'] == 'host'}
    for spec in args.variant_property:
        name, sep, prop = spec.partition(':')
        if name not in args.variant_properties or not sep or '=' not in prop:
            parser.error('Expected --variant-property label:key=value for a Host case')
        args.variant_properties[name].append(prop)
    configs = {}
    for spec in args.variant_config:
        name, sep, file = spec.partition('=')
        if name not in args.variant_properties or not sep or name in configs:
            parser.error('Expected a single --variant-config label=file per Host case')
        configs[name] = Path(file).resolve(strict=True)
    out = args.out.resolve()
    if out.is_relative_to(args.world.resolve()):
        parser.error('Output cannot be created inside the input world')
    out.mkdir(parents=True)
    world = out / 'world-input'
    shutil.copytree(args.world, world, ignore=shutil.ignore_patterns('session.lock'))
    world_hashes = fingerprint_world(world)
    launch = runtime(args.prism, out, args.runtime_cache.resolve(strict=True) if args.runtime_cache else None)
    probe = prepare_probe(args, out, launch[0])
    for setup in variants:
        source = setup.pop('source')
        setup['jar'] = None
        if source:
            frozen = out / 'artifacts' / setup['name'] / source.name
            frozen.parent.mkdir(parents=True)
            shutil.copyfile(source, frozen)
            setup.update(jar=str(frozen), sha256=digest(frozen))
            if setup['name'] in configs:
                config = frozen.parent / 'haikalathost-client.toml'
                shutil.copyfile(configs[setup['name']], config)
                setup.update(config=str(config), config_sha256=digest(config))
    manifest = dict(created_utc=datetime.now(timezone.utc).isoformat(), command=sys.argv[1:], minecraft='1.21.1', neoforge='21.1.267',
                    world_sha256=world_hashes, hostperf_sha256=digest(probe), warmup_s=args.warmup, phase_s=args.seconds,
                    jfr=args.jfr, gpu_timing=not args.no_gpu_timing, focused=not args.allow_unfocused, options=options(args),
                    traverse=dict(steps=args.travel_steps, step_blocks=args.travel_step_blocks,
                                  interval_ticks=args.travel_interval_ticks, altitude=args.travel_altitude,
                                  legs=args.travel_legs) if args.traverse else None,
                    compile_api_sha256=digest(args.compile_mc), variants=variants, runs=[])
    rows = []
    for cycle in range(args.repeats):
        order = variants if cycle % 2 == 0 else variants[::-1]
        for setup in order:
            run = dict(setup, case=f'{cycle + 1:02d}-{setup["name"]}')
            manifest['runs'].append(run)
            (out / 'manifest.json').write_text(json.dumps(manifest, indent=2), encoding='utf8')
            try:
                rows.extend(run_client(args, out, run, probe, world, launch))
                run['status'] = 'PASS'
                with (out / 'summary.csv').open('w', newline='', encoding='utf8') as file:
                    writer = csv.DictWriter(file, list(rows[0]))
                    writer.writeheader(); writer.writerows(rows)
            except Exception:
                run['status'] = 'FAILED'
                raise
            finally:
                (out / 'manifest.json').write_text(json.dumps(manifest, indent=2), encoding='utf8')


if __name__ == '__main__':
    main()
