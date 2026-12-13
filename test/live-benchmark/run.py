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

from runtime import argfile, runtime

ROOT = Path(__file__).resolve().parents[2]
SOURCES = Path(__file__).resolve().parent


class FocusLost(RuntimeError):
    """An invalid sample that can be retried from the frozen starting world."""


def digest(path):
    sha = hashlib.sha256()
    with path.open('rb') as source:
        for block in iter(lambda: source.read(1 << 20), b''):
            sha.update(block)
    return sha.hexdigest()


def fingerprint_world(root):
    files = [p for p in root.rglob('*') if p.is_file() and p.name != 'session.lock']
    return {p.relative_to(root).as_posix(): digest(p) for p in sorted(files)}


def options(args, pack=False):
    return '\n'.join([
        'version:3955', 'onboardAccessibility:false', 'pauseOnLostFocus:false', 'fullscreen:false',
        f'renderDistance:{args.distance}', f'simulationDistance:{args.distance}', 'maxFps:260', 'enableVsync:false',
        'graphicsMode:' + str(['FAST', 'FANCY', 'FABULOUS'].index(args.graphics)),
        'renderClouds:"true"', 'guiScale:2', 'fov:0.0', 'tutorialStep:none',
        'resourcePacks:' + ('["file/fixture.zip"]' if pack else '[]'),
        'incompatibleResourcePacks:[]', 'soundCategory_master:0.0',
        *[f'key_key.{key}:key.keyboard.unknown' for key in ('forward', 'left', 'back', 'right', 'jump', 'sneak',
                                                            'sprint', 'attack', 'use', 'drop', 'swapOffhand')],
        '',
    ])


def prepare_probe(args, out, libs):
    classes = out / 'classes'
    classes.mkdir()
    javac_args = out / 'javac-args.txt'
    cp = os.pathsep.join(str(x) for x in [args.compile_mc, args.hkl_api, *libs])
    semantic_mixins = ['TailProbeMixin', 'VisibleSectionsAccessor', 'OcclusionStatusAccessor', 'SectionBufferAccessor',
                       'LightTextureMixin', 'TextureAtlasMixin']
    sources = [SOURCES / (name + '.java') for name in ('LiveProbe', 'TraversalFixture', 'MouseMixin', 'ResortProbeMixin',
        'SwapMixin', 'LevelTimerMixin', 'TerrainTimerMixin', 'SemanticsProbe', 'HiddenWindowMixin', 'MixedFixture',
        'SamplerMapAccessor', *semantic_mixins)]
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
            'client': ['MouseMixin', 'SwapMixin', 'LevelTimerMixin']
                + (semantic_mixins if args.verify_semantics else [])
                + (['ResortProbeMixin'] if args.resort else [])
                + (['TerrainTimerMixin'] if args.terrain_timing else [])
                + (['SamplerMapAccessor'] if args.mixed else [])
                + (['HiddenWindowMixin'] if args.hidden else []),
            'injectors': {'defaultRequire': 1},
        }))
        with ZipFile(args.hkl_api) as api:
            entries = sorted(name for name in api.namelist() if name.endswith('.class'))
            if 'com/haikalat/benchmark/api/FrameSeries.class' not in entries or any(
                    not name.startswith('com/haikalat/benchmark/api/') for name in entries):
                raise RuntimeError('Expected the HKLBenchmark API-only JAR')
            for name in entries:
                archive.writestr(name, api.read(name))
        for path in sorted(classes.rglob('*.class')):
            archive.write(path, path.relative_to(classes).as_posix())
    return probe


def run_client(args, out, run, probe, world, launch):
    folder = out / run['case']
    (folder / 'mods').mkdir(parents=True)
    shutil.copytree(world, folder / 'saves/Fixture', ignore=shutil.ignore_patterns('session.lock'))
    if args.verify_semantics:
        shutil.copytree(world, folder / 'saves/FixtureSecond', ignore=shutil.ignore_patterns('session.lock'))
    shutil.copyfile(probe, folder / 'mods' / probe.name)
    if run['jar']:
        jar = Path(run['jar'])
        if digest(jar) != run['sha256']:
            raise RuntimeError('Frozen renderer changed: ' + str(jar))
        shutil.copyfile(jar, folder / 'mods' / jar.name)
    for addon in run['addons']:
        jar = Path(addon['jar'])
        if digest(jar) != addon['sha256']:
            raise RuntimeError('Frozen add-on changed: ' + str(jar))
        shutil.copyfile(jar, folder / 'mods' / jar.name)
    if run.get('config'):
        config = Path(run['config'])
        if digest(config) != run['config_sha256']:
            raise RuntimeError('Frozen client configuration changed: ' + str(config))
        (folder / 'config').mkdir()
        shutil.copyfile(config, folder / 'config' / 'haikalathost-client.toml')
    if args.hidden:
        (folder / 'config').mkdir(exist_ok=True)
        (folder / 'config/fml.toml').write_text('earlyWindowControl = false\n', encoding='utf8')
    pack = run.get('pack')
    if pack:
        if digest(Path(pack)) != run['pack_sha256']:
            raise RuntimeError('Frozen resource pack changed: ' + pack)
        (folder / 'resourcepacks').mkdir()
        shutil.copyfile(pack, folder / 'resourcepacks/fixture.zip')
    (folder / 'options.txt').write_text(options(args, pack=bool(pack)), encoding='utf8')
    libs, loader, jvm, index, legacy = launch
    properties = dict(variant=run['case'], phases=','.join(args.phases), warmup=args.warmup, warmupFrames=args.warmup_frames, duration=args.seconds, distance=args.distance,
                      width=args.width, height=args.height, graphics=args.graphics, yaw=args.yaw, pitch=args.pitch,
                      keepWindow=str(args.keep_window).lower(), gpuTiming=str(not args.no_gpu_timing).lower(),
                      hidden=str(args.hidden).lower(), allowUnfocused=str(args.allow_unfocused).lower(),
                      verifySemantics=str(args.verify_semantics).lower(), expectHost=str(run['type'] == 'host').lower(),
                      expectSodium=str(run['type'] == 'sodium' or any(addon['id'] == 'sodium' for addon in run['addons'])).lower(),
                      traverse=str(args.traverse).lower(), mixed=str(args.mixed).lower(),
                      terrainTiming=str(args.terrain_timing).lower(),
                      resort=str(args.resort).lower(), sharedVbo=str(args.shared_vbo).lower(),
                      expectPack=str(bool(pack)).lower(),
                      expectAddons=','.join(addon['id'] for addon in run['addons']),
                      travelSteps=args.travel_steps, travelStepBlocks=args.travel_step_blocks,
                      travelIntervalTicks=args.travel_interval_ticks, travelAltitude=args.travel_altitude,
                      travelLegs=args.travel_legs, deadline=args.timeout - 30)
    jfr = []
    if args.jfr:
        shutil.copyfile(out / 'diagnostic.jfc', folder / 'diagnostic.jfc')
        jfr = ['-XX:FlightRecorderOptions=stackdepth=128',
               '-XX:StartFlightRecording=settings=diagnostic.jfc,filename=profile.jfr,dumponexit=true']
    prefix = 'haikalathost.'
    extras = ['-D' + prefix + prop for prop in args.host_property] if run['type'] == 'host' else []
    if run['type'] == 'host':
        extras += ['-D' + prefix + prop for prop in args.variant_properties.get(run['name'], [])]
    run['host_properties'] = extras
    argfile(folder / 'java-args.txt', ['-Xms2g', '-Xmx5g', '-Dfile.encoding=UTF-8', *jvm, *jfr, *extras,
        '-DlegacyClassPath.file=' + legacy.as_posix(), *[f'-Dhostperf.{k}={v}' for k, v in properties.items()],
        '-cp', os.pathsep.join(map(str, libs)), 'cpw.mods.bootstraplauncher.BootstrapLauncher',
        '--username', 'Dev', '--accessToken', '0', '--userType', 'legacy', '--versionType', 'release',
        '--version', 'neoforge-' + args.neo_version, '--gameDir', folder, '--assetsDir', args.prism / 'assets', '--assetIndex', index,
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
                game.kill()
                game.wait(timeout=10)
                raise RuntimeError(f'Client exceeded deadline; see threads.txt and console.log: {folder}')
        finally:
            if monitor is not None and monitor.poll() is None:
                monitor.terminate()
                monitor.wait(timeout=10)
    result_file = 'semantics.ok' if args.verify_semantics else 'result.properties'
    if code or not (folder / result_file).is_file():
        detail = (folder / 'failure.txt').read_text('utf8') if (folder / 'failure.txt').exists() else 'see console.log'
        failure = f'Unaccepted client exit {code}: {folder}: {detail}'
        if code == 0 and detail.strip() == 'java.lang.IllegalStateException: Game lost focus during sampling':
            raise FocusLost(failure)
        raise RuntimeError(failure)
    if args.jfr and not (folder / 'profile.jfr').is_file():
        raise RuntimeError(f'Missing diagnostic JFR: {folder}')
    if args.verify_semantics:
        print('PASS', run['case'], 'four render lifecycle checkpoints', flush=True)
        return []
    rows = summarize(folder, run, args.travel_legs if args.traverse else 0,
                     warmup=(args.warmup, args.warmup_frames, not args.allow_unfocused), expected_phases=args.phases,
                     terrain_timing=args.terrain_timing)
    if args.mixed:
        evidence = ('mixed_model_vertex_bytes', 'mixed_item_quad_bytes', 'mixed_particle_quad_bytes',
                    'mixed_immediate_index_bytes', 'mixed_sampler_bindings')
        if rows[0]['fixture'] != 'mixed' or any(int(rows[0][key] or 0) <= 0 for key in evidence):
            raise RuntimeError(f'Missing mixed fixture verification: {folder}')
        properties = dict(item[2:].split('=', 1) for item in extras)
        if (properties.get(prefix + 'diagnostics', '').lower() == 'true'
                and properties.get(prefix + 'modelParts', '').lower() == 'true'
                and 'Haikalat model leaf:' not in (folder / 'console.log').read_text('utf8', errors='replace')):
            raise RuntimeError(f'No model leaf reuse observed: {folder}')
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
        if 'handoffs' in rows[0]:
            write_terrain_boundaries(folder, rows)
    return rows


def write_terrain_boundaries(folder, storage):
    """Report complete in-phase windows only. Durations are render-thread wall time, not GPU time."""
    counters = ('nativeDraws', 'vanillaDraws', 'submissions', 'handoffs', 'forcedSubmits', 'callbacks',
                'reusedRuns', 'reusedDraws', 'encodedBytes', 'uploadBytes', 'indexUploadBytes', 'budgetMisses',
                'capacityMisses', 'failedSearches', 'evictions', 'selectionNs', 'recordNs', 'playbackNs', 'handoffNs')
    rows = []
    for start, end in zip(storage, storage[1:]):
        if not end['phase']:
            continue
        delta = {key: end[key] - start[key] for key in counters}
        if (min(delta.values()) < 0 or delta['submissions'] != delta['handoffs']
                or delta['forcedSubmits'] > delta['handoffs'] or delta['reusedDraws'] > delta['nativeDraws']
                or delta['reusedRuns'] > delta['submissions'] or delta['failedSearches'] > delta['capacityMisses']):
            raise RuntimeError(f'Inconsistent terrain counters at {end["end_epoch_ms"]}: {folder}')
        calls = delta['submissions']
        costs = {key[:-2] + '_us_per_submission': delta[key] / 1000 / calls if calls else ''
                 for key in ('selectionNs', 'recordNs', 'playbackNs', 'handoffNs')}
        rows.append(dict(phase=end['phase'], start_epoch_ms=end['start_epoch_ms'], end_epoch_ms=end['end_epoch_ms'],
                         **delta, **costs))
    if rows:
        with (folder / 'terrain-boundaries.csv').open('w', newline='', encoding='utf8') as file:
            writer = csv.DictWriter(file, list(rows[0]))
            writer.writeheader()
            writer.writerows(rows)


def verify_route_legs(folder, props, storage, storage_expected, frames):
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
    sections = []
    cursor = 0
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
        if 'traverse.full_view_chunks' in props:
            arrival = int(end['arrived_elapsed_ns'])
            stable = int(end['stable_elapsed_ns'])
            if (not previous_ns < arrival <= stable <= elapsed - 3_000_000_000
                    or int(end['loaded_chunks']) < int(props['traverse.full_view_chunks'])
                    or int(end['rendered_sections']) <= 0 or int(end['ready_checks']) < 4):
                raise RuntimeError(f'Unsettled or incomplete footprint for route leg {leg}: {folder}')
            for label, until in [('travel', arrival), ('stream', stable), ('hold', elapsed)]:
                if until == previous_ns:
                    continue
                start = previous_ns
                intervals = []
                while cursor < len(frames) and previous_ns < until:
                    duration = int(frames[cursor]['interval_ns'])
                    intervals.append(duration / 1e6)
                    previous_ns += duration
                    cursor += 1
                if previous_ns != until:
                    raise RuntimeError(f'Route leg {leg} does not end on the recorded {label} frame: {folder}')
                sections.append(dict(leg=leg, endpoint=end['endpoint'], segment=label, frames=len(intervals),
                                     seconds=(until - start) / 1e9, fps=1e9 * len(intervals) / (until - start),
                                     p50_ms=percentile(intervals, .5), p95_ms=percentile(intervals, .95),
                                     p99_ms=percentile(intervals, .99), worst_ms=max(intervals)))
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
    if sections:
        if cursor != len(frames):
            raise RuntimeError(f'Unmatched traversal frames: {folder}')
        with (folder / 'route-segments.csv').open('w', newline='', encoding='utf8') as file:
            writer = csv.DictWriter(file, list(sections[0]))
            writer.writeheader()
            writer.writerows(sections)
    if batches:
        with (folder / 'terrain-leg-storage.csv').open('w', newline='', encoding='utf8') as file:
            writer = csv.DictWriter(file, list(batches[0]))
            writer.writeheader()
            writer.writerows(batches)


def summarize_terrain(folder, frames, phases, stride):
    with (folder / 'terrain-timing.csv').open(newline='', encoding='utf8') as source:
        timings = list(csv.DictReader(source))
    if len(timings) != len(frames) or any((row['phase'], row['frame']) != (ref['phase'], ref['frame'])
                                          for row, ref in zip(timings, frames)):
        raise RuntimeError('Terrain frame IDs do not match the game samples: ' + str(folder))
    rows = []
    for phase in phases:
        samples = [row for row in timings if row['phase'] == phase]
        preparation = ('setup_render', 'apply_frustum', 'compile_sections', 'section_uploads')
        for layer in ('solid', 'cutout_mipped', 'cutout', 'translucent', 'tripwire', *preparation):
            cpu, gpu, attempted = [], [], 0
            for row in samples:
                if row[layer]:
                    cpu.append(int(row[layer]) / 1e6)
                if not stride or layer in preparation:
                    continue
                status, ns = row[layer + '_gpu_status'], row[layer + '_gpu_ns']
                requested = bool(row[layer]) and int(row['frame']) % stride == 0
                if ((requested and status not in ('AVAILABLE', 'SKIPPED'))
                        or (not requested and status != 'NOT_REQUESTED') or (status == 'AVAILABLE') != bool(ns)):
                    raise RuntimeError(f'Invalid terrain GPU sample: {folder}, {layer}, frame {row["frame"]}')
                attempted += int(requested)
                if ns:
                    gpu.append(int(ns) / 1e6)
            if layer == 'solid' and (not cpu or (stride and not gpu)):
                raise RuntimeError('No solid layer timing evidence: ' + str(folder))
            if layer in ('setup_render', 'compile_sections', 'section_uploads') and not cpu:
                raise RuntimeError(f'Missing {layer} measurements: {folder}')
            result = dict(phase=phase, layer=layer, cpu_frames=len(cpu), gpu_frames=len(gpu),
                          gpu_coverage=len(gpu) / attempted if attempted else '')
            for key, values in [('cpu', cpu), ('gpu', gpu)]:
                for pct in (50, 95, 99):
                    result[f'{key}_p{pct}_ms'] = percentile(values, pct / 100) if values else ''
            rows.append(result)
    with (folder / 'terrain-layers.csv').open('w', newline='', encoding='utf8') as source:
        writer = csv.DictWriter(source, list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def summarize(folder, run, expected_legs=None, *, warmup=None, expected_phases=None, terrain_timing=False):
    props = dict(line.split('=', 1) for line in (folder / 'result.properties').read_text('utf8').splitlines()
                 if '=' in line and not line.startswith('#'))
    with (folder / 'frames.csv').open(newline='', encoding='utf8') as file:
        frames = list(csv.DictReader(file))
    with (folder / 'checks.csv').open(newline='', encoding='utf8') as file:
        checks = list(csv.DictReader(file))
    final_warmup = {}
    if warmup is not None:
        with (folder / 'warmup.csv').open(newline='', encoding='utf8') as file:
            for checkpoint in csv.DictReader(file):
                final_warmup[checkpoint['phase']] = checkpoint
    results = []
    phases = props.get('phases', 'fixed,turn').split(',')
    if expected_phases is not None and phases != expected_phases:
        raise RuntimeError('Measured phases do not match the launch: ' + str(folder))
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
        level = [int(f['level_wall_ns']) / 1e6 for f in samples]
        status = [f['gpu_status'] for f in samples]
        if 'MISSING' in status or 'FAILED' in status:
            raise RuntimeError(f'Incomplete asynchronous GPU frame series: {folder}')
        requested = status.count('AVAILABLE') + status.count('SKIPPED')
        gpu = [int(f['gpu_timestamp_ns']) / 1e6 for f in samples if f['gpu_timestamp_ns']]
        slow = sorted(interval, reverse=True)[:math.ceil(len(interval) * .01)]
        cpu, allocated = [int(props[scene + suffix]) for suffix in ('.thread_cpu_ns', '.thread_allocated_bytes')]
        vram = system_vram(folder, props['gpu'], int(props[scene + '.start_epoch_ms']), int(props[scene + '.end_epoch_ms']))
        row = dict(case=run['case'], variant=run['name'], scene=scene, frames=len(samples), fps=1000 * len(samples) / sum(interval),
                   p50_ms=percentile(interval, .50), p95_ms=percentile(interval, .95), p99_ms=percentile(interval, .99),
                   one_percent_low_fps=1000 * len(slow) / sum(slow), worst_ms=max(interval), frames_over_50ms=sum(ms > 50 for ms in interval),
                   render_wall_mean_ms=sum(render) / len(render),
                   level_p50_ms=percentile(level, .50), level_p95_ms=percentile(level, .95), level_p99_ms=percentile(level, .99),
                   gpu_coverage=status.count('AVAILABLE') / requested if requested else '', render_thread_cpu_ms=cpu / len(samples) / 1e6 if cpu >= 0 else '',
                   render_thread_allocated_bytes=allocated / len(samples) if allocated >= 0 else '', timed_gpu_frames=len(gpu),
                   gpu_span_p50_ms=percentile(gpu, .50) if gpu else '', gpu_span_p95_ms=percentile(gpu, .95) if gpu else '',
                   gpu_span_p99_ms=percentile(gpu, .99) if gpu else '',
                   vram_system_samples=len(vram), vram_system_p50_mib=percentile(vram, .50) if vram else '',
                   vram_system_peak_mib=max(vram) if vram else '', all_checkpoints_focused=all(c['focused'] == 'true' for c in verify),
                   chunks_min=min(int(c['loaded_chunks']) for c in verify), chunks_max=max(int(c['loaded_chunks']) for c in verify),
                   graphics=props['settings'], clouds=props['clouds'], gpu=props['gpu'], gl=props['gl'], java=props['java'], camera=props['camera'],
                   fixture=props.get('fixture', 'world'), mixed_entities=props.get('mixed.entities_rendered', ''),
                   mixed_particles=props.get('mixed.particles_alive', ''), mixed_hud_frames=props.get('mixed.hud_frames', ''),
                   mixed_item_quad_bytes=props.get('mixed.item_quad_bytes', ''),
                   mixed_model_vertex_bytes=props.get('mixed.model_vertex_bytes', ''),
                   mixed_sampler_bindings=props.get('mixed.sampler_bindings', ''),
                   mixed_particle_quad_bytes=props.get('mixed.particle_quad_bytes', ''),
                   mixed_immediate_index_bytes=props.get('mixed.immediate_index_bytes', ''),
                   route_steps=props.get(scene + '.steps', ''), route_blocks=props.get(scene + '.blocks', ''),
                   peak_deferred_sections='',
                   client_chunk_loads=props.get(scene + '.client_chunk_loads', ''), client_chunk_unloads=props.get(scene + '.client_chunk_unloads', ''))
        if warmup is not None:
            min_seconds, min_frames, strict_focus = warmup
            final = final_warmup.get(scene, {})
            elapsed = int(props.get(scene + '.warmup_ns', -1))
            count = int(props.get(scene + '.warmup_frames', -1))
            if (elapsed < min_seconds * 1_000_000_000 or count < min_frames
                    or final.get('elapsed_ns') != str(elapsed) or final.get('frames') != str(count)
                    or final.get('sections_ready') != 'true' or (strict_focus and final.get('focused') != 'true')):
                raise RuntimeError(f'Warmup did not meet the launch requirements for {scene}: {folder}')
            row.update(warmup_seconds=elapsed / 1e9, warmup_frames=count)
        results.append(row)
    if terrain_timing:
        summarize_terrain(folder, frames, phases, int(props['gpu_stride']))
    storage = write_terrain_storage(folder, props, phases)
    for row in storage:
        if any(not 0 <= row.get(arena + 'Live', -1) <= row.get(arena + 'Storage', -1) for arena in ('v', 'i')):
            raise RuntimeError('Invalid arena occupancy in terrain storage evidence: ' + str(folder))
        if row.get('fenceComplete', 0) > row.get('fenceIssued', 0) or row.get('indexUploadBytes', 0) > row['uploadBytes']:
            raise RuntimeError('Invalid retirement or upload accounting: ' + str(folder))
        if (row.get('failedSearches', 0) > row.get('capacityMisses', 0)
                or row.get('reusedDraws', 0) > row['nativeDraws'] or row.get('reusedRuns', 0) > row['submissions']):
            raise RuntimeError('Invalid mirror reuse or allocation accounting: ' + str(folder))
    if storage and 'fenceIssued' in storage[0]:
        drain = re.search(r'Haikalat terrain drained: fence_issued=(\d+) fence_complete=(\d+) teardown_ns=(\d+)',
                          (folder / 'console.log').read_text(encoding='utf8', errors='replace'))
        if not drain or int(drain[1]) != int(drain[2]) or int(drain[1]) <= storage[-1]['fenceIssued']:
            raise RuntimeError('Missing proof of final terrain completion: ' + str(folder))
    if 'traverse' in phases:
        properties = dict(item[2:].split('=', 1) for item in run.get('host_properties', []))
        storage_expected = properties.get('haikalathost.terrainStats', '').lower() == 'true'
        if storage_expected and not any(row['phase'] == 'traverse' for row in storage):
            raise RuntimeError('No complete traversal storage sample: ' + str(folder))
        if storage_expected and properties.get('haikalathost.sectionBudget', '0') != '0':
            limit = int(properties['haikalathost.sectionBudget'])
            admission = re.findall(r'Haikalat section admission: limit=(\d+) admitted=(\d+).*? peak_pending=(\d+) pending=(\d+)',
                                   (folder / 'console.log').read_text('utf8', errors='replace'))
            if not admission or any(int(n) != limit or not int(accepted) or int(pending)
                                    for n, accepted, _, pending in admission):
                raise RuntimeError('Unverified or undrained section admission: ' + str(folder))
            results[0]['peak_deferred_sections'] = max(int(entry[2]) for entry in admission)
        verify_route_legs(folder, props, storage, storage_expected, frames)
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, required=True, help='New output directory, never overwritten')
    parser.add_argument('--world', type=Path, required=True, help='Existing local fixture world, read-only input')
    parser.add_argument('--variant', action='append', required=True,
                        help='vanilla, label=vanilla or label=Host.jar, in run order')
    parser.add_argument('--sodium', type=Path, help='Separate optional Sodium reference, without Host')
    parser.add_argument('--host-property', action='append', default=[], help='Set haikalathost.<key>=<value> for all Host variants')
    parser.add_argument('--variant-property', action='append', default=[], help='Set label:key=value on one Host variant')
    parser.add_argument('--variant-config', action='append', default=[], help='Set label=haikalathost-client.toml for one Host variant')
    parser.add_argument('--variant-pack', action='append', default=[], help='Select label=ResourcePack.zip for one case')
    parser.add_argument('--variant-addon', action='append', default=[], help='Install label:modid=Addon.jar in one case')
    parser.add_argument('--prism', type=Path, default=Path(os.environ['APPDATA']) / 'PrismLauncher')
    parser.add_argument('--runtime-cache', type=Path, help='Use SHA-1 verified files here for missing Prism libraries')
    java_home = os.getenv('JAVA_HOME')
    parser.add_argument('--java-home', type=Path, default=java_home, required=not java_home, help='Java 21 home (defaults to JAVA_HOME)')
    parser.add_argument('--compile-mc', type=Path, default=ROOT / 'build/moddev/artifacts/neoforge-21.1.215.jar')
    parser.add_argument('--hkl-api', type=Path, default=ROOT.parent / 'HKLBenchmark/build/libs/HKLBenchmark-0.1.0-SNAPSHOT-api.jar')
    parser.add_argument('--neo-version', default='21.1.267', help='Installed production NeoForge runtime')
    parser.add_argument('--width', type=int, default=1280)
    parser.add_argument('--height', type=int, default=720)
    parser.add_argument('--distance', type=int, default=16)
    parser.add_argument('--graphics', choices=['FANCY', 'FABULOUS'], default='FANCY')
    parser.add_argument('--yaw', type=float, default=80.85)
    parser.add_argument('--pitch', type=float, default=38.25)
    parser.add_argument('--warmup', type=int, default=30, help='Minimum seconds of settled warmup per phase')
    parser.add_argument('--warmup-frames', type=int, default=2000, help='Minimum frames during each warmup')
    parser.add_argument('--seconds', type=int, default=20)
    parser.add_argument('--phase', choices=['fixed', 'turn'], help='Measure only the selected performance scenario')
    parser.add_argument('--verify-semantics', action='store_true', help='Verify stage order, GL, resize, reload and a second world')
    parser.add_argument('--resort', action='store_true', help='Move the camera between lifecycle checkpoints and require index uploads')
    parser.add_argument('--shared-vbo', action='store_true', help='Draw a real Solid VBO twice from a third-party callback and check its uniforms')
    parser.add_argument('--mixed', action='store_true', help='Measure a fixed world view with additional entities, particles and HUD')
    parser.add_argument('--hidden', action='store_true', help='Create an invisible GL 4.6 window')
    parser.add_argument('--traverse', action='store_true', help='Replace fixed/turn with an acknowledged cold-approach route')
    parser.add_argument('--travel-steps', type=int, default=64, help='Acknowledged positions per leg')
    parser.add_argument('--travel-legs', type=int, default=1, help='Alternate east and return legs; >1 waits at settled endpoints')
    parser.add_argument('--travel-step-blocks', type=int, default=16)
    parser.add_argument('--travel-interval-ticks', type=int, default=6)
    parser.add_argument('--travel-altitude', type=int, default=160)
    parser.add_argument('--timeout', type=int, default=600)
    parser.add_argument('--repeats', type=int, default=1)
    parser.add_argument('--focus-retries', type=int, default=1, help='Retry a focus-invalidated sample in a fresh process')
    parser.add_argument('--jfr', action='store_true', help='Record diagnostic JFR (do not mix with unprofiled comparisons)')
    parser.add_argument('--terrain-timing', action='store_true', help='Record CPU and sampled GPU time of five stock terrain layers')
    parser.add_argument('--no-gpu-timing', action='store_true')
    parser.add_argument('--no-vram', action='store_true')
    parser.add_argument('--keep-window', action='store_true')
    parser.add_argument('--allow-unfocused', action='store_true', help='Diagnostic only; no focused benchmark claim')
    args = parser.parse_args()
    if (args.resort or args.shared_vbo) and not args.verify_semantics:
        parser.error('--resort and --shared-vbo require --verify-semantics')
    if args.verify_semantics and (args.traverse or args.phase or args.mixed or args.jfr or args.terrain_timing
                                  or args.keep_window or args.repeats != 1):
        parser.error('Semantic verification runs each variant once and exits after the lifecycle scenario')
    if args.hidden and not (args.verify_semantics or args.allow_unfocused):
        parser.error('--hidden frame sampling requires --allow-unfocused')
    if args.traverse and args.phase:
        parser.error('--traverse and --phase select different scenarios')
    if args.mixed and (args.traverse or args.phase == 'turn'):
        parser.error('--mixed requires a fixed view')
    args.phases = ['traverse'] if args.traverse else [args.phase or 'fixed'] if args.phase or args.mixed else ['fixed', 'turn']
    if not (args.world / 'level.dat').is_file() or not args.compile_mc.is_file() or not args.hkl_api.is_file():
        parser.error('World level.dat, Gradle-prepared compile JAR or HKLBenchmark API missing')
    args.prism = args.prism.resolve(strict=True)
    args.java_home = args.java_home.resolve(strict=True)
    args.compile_mc = args.compile_mc.resolve(strict=True)
    args.hkl_api = args.hkl_api.resolve(strict=True)
    if not (2 <= args.distance <= 32 and args.warmup >= 2 and args.warmup_frames >= 0 and args.seconds >= 2 and args.repeats > 0):
        parser.error('Distance must be 2–32; use positive repetitions and ≥2 seconds per phase')
    if not 0 <= args.focus_retries <= 5:
        parser.error('Focus retries must be between 0 and 5')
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
            parser.error('Expected vanilla, label=vanilla or label=Host.jar')
        host = bool(equals) and file != 'vanilla'
        variants.append(dict(name=name, type='host' if host else 'vanilla',
                             source=Path(file).resolve(strict=True) if host else None))
    if args.sodium:
        variants.append(dict(name='sodium', type='sodium', source=args.sodium.resolve(strict=True)))
    setups = {variant['name']: variant for variant in variants}
    if len(variants) != len(setups):
        parser.error('Duplicate variant label')
    addons = {v['name']: {} for v in variants}
    for spec in args.variant_addon:
        key, equals, file = spec.partition('=')
        name, colon, mod_id = key.partition(':')
        if (not equals or not colon or name not in addons or not re.fullmatch(r'[a-z][a-z_0-9]+', mod_id)
                or mod_id in {'haikalathost', 'hostperf'} or mod_id in addons[name]
                or mod_id == 'sodium' and setups[name]['type'] == 'sodium'):
            parser.error('Expected a unique --variant-addon label:modid=Addon.jar')
        addons[name][mod_id] = Path(file).resolve(strict=True)
    if (args.resort or args.shared_vbo) and (args.sodium or any('sodium' in entries for entries in addons.values())):
        parser.error('--resort and --shared-vbo require the stock section renderer and cannot be run with Sodium')
    packs = {}
    for spec in args.variant_pack:
        name, sep, file = spec.partition('=')
        if name not in addons or not sep or name in packs:
            parser.error('Expected a single --variant-pack label=ResourcePack.zip per case')
        packs[name] = Path(file).resolve(strict=True)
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
    out.mkdir(parents=True, exist_ok=False)
    world = out / 'world-input'
    shutil.copytree(args.world, world, ignore=shutil.ignore_patterns('session.lock'))
    world_hashes = fingerprint_world(world)
    launch = runtime(args.prism, out, args.runtime_cache.resolve(strict=True) if args.runtime_cache else None, args.neo_version)
    probe = prepare_probe(args, out, launch[0])
    if args.jfr:
        subprocess.run([str(args.java_home / 'bin/jfr.exe'), 'configure', '--input',
                        str(args.java_home / 'lib/jfr/profile.jfc'), '--output', str(out / 'diagnostic.jfc'),
                        'jdk.Compilation#threshold=1ms'], check=True)
    for setup in variants:
        name = setup['name']
        source = setup.pop('source')
        setup['jar'] = None
        setup['addons'] = []
        artifact_dir = out / 'artifacts' / name
        if source:
            frozen = artifact_dir / source.name
            artifact_dir.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, frozen)
            setup.update(jar=str(frozen), sha256=digest(frozen))
            if name in configs:
                config = artifact_dir / 'haikalathost-client.toml'
                shutil.copyfile(configs[name], config)
                setup.update(config=str(config), config_sha256=digest(config))
        for mod_id, addon in addons[name].items():
            frozen = artifact_dir / 'addons' / (mod_id + '.jar')
            frozen.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(addon, frozen)
            setup['addons'].append(dict(id=mod_id, jar=str(frozen), sha256=digest(frozen)))
        if name in packs:
            artifact_dir.mkdir(parents=True, exist_ok=True)
            frozen = artifact_dir / 'fixture.zip'
            shutil.copyfile(packs[name], frozen)
            setup.update(pack=str(frozen), pack_sha256=digest(frozen))
    manifest = dict(created_utc=datetime.now(timezone.utc).isoformat(), command=sys.argv[1:], minecraft='1.21.1', neoforge=args.neo_version, hkl_api_sha256=digest(args.hkl_api), compile_mc_sha256=digest(args.compile_mc),
                    world_sha256=world_hashes, hostperf_sha256=digest(probe),
                    phases=[] if args.verify_semantics else args.phases,
                    warmup_s=None if args.verify_semantics else args.warmup,
                    phase_s=None if args.verify_semantics else args.seconds,
                    jfr=args.jfr, jfr_settings_sha256=digest(out / 'diagnostic.jfc') if args.jfr else None,
                    focus_retries=args.focus_retries, gpu_timing=not args.no_gpu_timing and not args.verify_semantics,
                    terrain_timing=args.terrain_timing,
                    focused=not args.allow_unfocused and not args.verify_semantics,
                    verify_semantics=args.verify_semantics, resort=args.resort, shared_vbo=args.shared_vbo, hidden=args.hidden,
                    fixture='mixed' if args.mixed else 'world',
                    warmup_min_frames=None if args.verify_semantics else args.warmup_frames,
                    short_warmup=not args.verify_semantics and (args.warmup < 30 or args.warmup_frames < 2000), options=options(args),
                    traverse=dict(steps=args.travel_steps, step_blocks=args.travel_step_blocks,
                                  interval_ticks=args.travel_interval_ticks, altitude=args.travel_altitude,
                                  legs=args.travel_legs) if args.traverse else None,
                    compile_api_sha256=digest(args.compile_mc), variants=variants, runs=[])
    rows = []
    for cycle in range(args.repeats):
        order = variants if cycle % 2 == 0 else variants[::-1]
        for setup in order:
            case = f'{cycle + 1:02d}-{setup["name"]}'
            for attempt in range(args.focus_retries + 1):
                run = dict(setup, case=case if attempt == 0 else f'{case}-retry{attempt}',
                           cycle=cycle + 1, attempt=attempt + 1)
                manifest['runs'].append(run)
                (out / 'manifest.json').write_text(json.dumps(manifest, indent=2), encoding='utf8')
                try:
                    rows.extend(run_client(args, out, run, probe, world, launch))
                    run['status'] = 'PASS'
                    if rows:
                        with (out / 'summary.csv').open('w', newline='', encoding='utf8') as file:
                            writer = csv.DictWriter(file, list(rows[0]))
                            writer.writeheader()
                            writer.writerows(rows)
                    break
                except FocusLost as failure:
                    run.update(status='INVALID_FOCUS', failure=str(failure))
                    if attempt == args.focus_retries:
                        raise
                    print('RETRY', run['case'], 'game lost focus during sampling', flush=True)
                except Exception:
                    run['status'] = 'FAILED'
                    raise
                finally:
                    (out / 'manifest.json').write_text(json.dumps(manifest, indent=2), encoding='utf8')


if __name__ == '__main__':
    main()
