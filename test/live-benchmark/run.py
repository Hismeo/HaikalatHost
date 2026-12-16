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

from display_state import during, observe_display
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
    if args.capture_ranges:
        cp += os.pathsep + str(args.capture_host)
    semantic_mixins = ['TailProbeMixin', 'VisibleSectionsAccessor', 'OcclusionStatusAccessor', 'SectionBufferAccessor',
                       'LightTextureMixin', 'TextureAtlasMixin']
    sources = [SOURCES / (name + '.java') for name in ('LiveProbe', 'TraversalFixture', 'MouseMixin', 'ResortProbeMixin',
        'SwapMixin', 'LevelTimerMixin', 'TerrainTimerMixin', 'FrameTimerMixin', 'SemanticsProbe', 'HiddenWindowMixin', 'MixedFixture',
        'SamplerMapAccessor', 'ShaderTimerMixin', 'BufferTimerMixin', 'MotionCameraMixin', 'DenseFixture',
        'QuadCapture', 'QuadCaptureMixin', 'FrustumCapture', 'FrustumCaptureMixin', 'FrustumAccessor',
        'GuiTimerMixin', 'SortTimerMixin', 'RendererEvidence', 'LayerCapture', 'FaceCapture', 'FaceCaptureMixin',
        'RangeCapture', 'VisibilityCapture', 'VisibilityCaptureMixin', 'ModelTimerMixin', 'ItemTimerMixin',
        'SectionTimings', 'SectionTimerMixin', 'VertexInventory', 'BlockOrderCapture', *semantic_mixins)]
    if args.capture_ranges:
        sources.append(SOURCES / 'RangeCaptureMixin.java')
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
                + (['TerrainTimerMixin', 'BufferTimerMixin', 'ShaderTimerMixin', 'GuiTimerMixin', 'SortTimerMixin',
                    'FrameTimerMixin', 'PresentTimerMixin', 'ChunkTimerMixin']
                   if args.terrain_timing else [])
                + (['ModelTimerMixin', 'ItemTimerMixin'] if args.terrain_timing and args.mixed else [])
                + (['RegionTimerMixin', 'SectionTimerMixin'] if args.terrain_timing and args.traverse else [])
                + (['SamplerMapAccessor'] if args.mixed else [])
                + (['QuadCaptureMixin'] if args.capture_quads else [])
                + (['FrustumAccessor', 'FrustumCaptureMixin'] if args.capture_frustum else [])
                + (['VisibleSectionsAccessor'] if args.capture_layers or args.geometry_inventory else [])
                + (['SectionBufferAccessor'] if args.geometry_inventory else [])
                + (['FaceCaptureMixin'] if args.capture_faces else [])
                + (['RangeCaptureMixin'] if args.capture_ranges else [])
                + (['VisibilityCaptureMixin'] if args.capture_visibility else [])
                + (['MotionCameraMixin'] if args.phase == 'motion' or args.camera_step else [])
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


def install_archive(source, target, compact):
    # Only link runner-owned frozen JARs inside this output, never an installed
    # mod, a user input file, a mutable config or any part of a world.
    if compact:
        try:
            os.link(source, target)
            return
        except OSError:
            pass
    shutil.copyfile(source, target)


def run_client(args, out, run, probe, world, launch, world_hashes):
    folder = out / run['case']
    folder.mkdir()
    (folder / 'mods').mkdir()
    install_archive(probe, folder / 'mods' / probe.name, args.compact)
    if run['jar']:
        jar = Path(run['jar'])
        if digest(jar) != run['sha256']:
            raise RuntimeError('Frozen renderer changed: ' + str(jar))
        install_archive(jar, folder / 'mods' / jar.name, args.compact)
    for addon in run['addons']:
        jar = Path(addon['jar'])
        if digest(jar) != addon['sha256']:
            raise RuntimeError('Frozen add-on changed: ' + str(jar))
        install_archive(jar, folder / 'mods' / jar.name, args.compact)
    if run.get('config'):
        config = Path(run['config'])
        if digest(config) != run['config_sha256']:
            raise RuntimeError('Frozen client configuration changed: ' + str(config))
        (folder / 'config').mkdir()
        shutil.copyfile(config, folder / 'config' / config.name)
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
                      traverse=str(args.traverse).lower(), mixed=str(args.mixed).lower(), dense=str(args.dense).lower(),
                      terrainTiming=str(args.terrain_timing).lower(), requireGl46=str(args.require_gl46).lower(),
                      syncDebug=str(run['sync_debug']).lower(), noErrorContext=str(args.no_error_context).lower(),
                      cameraStep=str(args.camera_step).lower(), stepDistance=args.step_distance,
                      tripwire=str(args.tripwire).lower(), compact=str(args.compact).lower(),
                      postBoundary=str(args.post_boundary).lower(),
                      captureQuads=str(args.capture_quads).lower(), captureFrustum=str(args.capture_frustum).lower(),
                      captureLayers=str(args.capture_layers).lower(), captureFaces=str(args.capture_faces).lower(),
                      captureRanges=str(args.capture_ranges).lower(), captureVisibility=str(args.capture_visibility).lower(),
                      resort=str(args.resort).lower(), sharedVbo=str(args.shared_vbo).lower(), relink=str(args.relink).lower(),
                      rejectedClose=str(args.rejected_close).lower(), geometryInventory=str(args.geometry_inventory).lower(),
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
    with (folder / 'console.log').open('wb') as log, (folder / 'gpu-system.csv').open('wb') as gpu_log, \
            observe_display() as displays:
        run['display_events'] = displays
        monitor = game = None
        saves = folder / 'saves'
        saves.mkdir()
        created = saves.stat()
        try:
            for name in (('Fixture', 'FixtureSecond') if args.verify_semantics else ('Fixture',)):
                clone = saves / name
                shutil.copytree(world, clone, ignore=shutil.ignore_patterns('session.lock'))
                if args.compact and fingerprint_world(clone) != world_hashes:
                    raise RuntimeError('Input world changed during comparison')
            if nv and not args.no_vram:
                monitor = subprocess.Popen([nv, '--query-gpu=timestamp,uuid,name,memory.used,memory.total', '--format=csv', '-l', '1'],
                    cwd=folder, stdout=gpu_log, stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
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
            if args.compact and (game is None or game.poll() is not None):
                # Also clean incomplete copies and timed-out clients. Never touch a live game's saves.
                if (folder.parent != out or saves.resolve(strict=True) != saves
                        or not os.path.samestat(created, saves.stat())):
                    raise RuntimeError('Refusing to clean a redirected client folder')
                shutil.rmtree(saves)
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
                     terrain_timing=args.terrain_timing, require_gl46=args.require_gl46)
    if args.capture_frustum:
        run['frustum_capture_sha256'] = digest(folder / 'frustum.bin')
    if args.capture_layers:
        run['layer_capture_sha256'] = digest(folder / 'layers.bin')
    if args.geometry_inventory:
        run['block_order_sha256'] = digest(folder / 'vertex-runs.bin')
    if args.capture_faces:
        run['face_capture_sha256'] = digest(folder / 'faces.bin')
    if args.capture_ranges:
        run['range_capture_sha256'] = digest(folder / 'ranges.bin')
    if args.capture_visibility:
        run['visibility_capture_sha256'] = digest(folder / 'visibility.bin')
    if args.mixed:
        if args.capture_quads:
            run['quad_capture_sha256'] = digest(folder / 'quad-order.bin')
        evidence = ('mixed_model_vertex_bytes', 'mixed_item_quad_bytes', 'mixed_particle_quad_bytes',
                    'mixed_immediate_index_bytes', 'mixed_sampler_bindings')
        if rows[0]['fixture'] != 'mixed' or any(int(rows[0][key] or 0) <= 0 for key in evidence):
            raise RuntimeError(f'Missing mixed fixture verification: {folder}')
        properties = dict(item[2:].split('=', 1) for item in extras)
        if properties.get(prefix + 'diagnostics', '').lower() == 'true':
            log = (folder / 'console.log').read_text('utf8', errors='replace')
            requested = {
                'modelParts': 'Haikalat model leaf:',
                'cubeBatch': 'Haikalat shared cube corners active',
                'itemStream': 'Haikalat flat item quad stream active',
                'particleBatch': 'Haikalat stock particle quad stream active',
            }
            replaced = any(addon['id'] == 'immediatelyfast' for addon in run['addons'])
            parents = {'cubeBatch': 'modelParts', 'itemStream': 'itemQuads', 'particleBatch': 'particleQuads'}
            for name, marker in requested.items():
                requested_here = properties.get(prefix + name, '').lower() == 'true'
                if name in parents:
                    requested_here &= not replaced and properties.get(prefix + parents[name], '').lower() == 'true'
                if requested_here and marker not in log:
                    raise RuntimeError(f'No evidence of requested {name} path: {folder}')
                if not requested_here and marker in log:
                    raise RuntimeError(f'Unexpected activation of {name} path: {folder}')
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


def validate_terrain_storage(folder, row):
    if any(not 0 <= row.get(arena + 'Live', -1) <= row.get(arena + 'Storage', -1) for arena in ('v', 'i')):
        raise RuntimeError('Invalid arena occupancy in terrain storage evidence: ' + str(folder))
    # Legacy Host reports source and replica traffic, without the rewrite's cumulative counters.
    # Do not invent zero values for absent metrics or accept truncated current-format rows.
    if {'sourceVertex', 'sourceIndex', 'vReplica', 'iReplica'} <= row.keys() and not (
            {'fenceIssued', 'nativeDraws', 'submissions', 'uploadBytes', 'handoffs'} & row.keys()):
        return
    if not {'uploadBytes', 'nativeDraws', 'submissions'} <= row.keys():
        raise RuntimeError('Incomplete terrain storage counters: ' + str(folder))
    if row.get('fenceComplete', 0) > row.get('fenceIssued', 0) or row.get('indexUploadBytes', 0) > row['uploadBytes']:
        raise RuntimeError('Invalid retirement or upload accounting: ' + str(folder))
    if (row.get('failedSearches', 0) > row.get('capacityMisses', 0)
            or row.get('reusedDraws', 0) > row['nativeDraws'] or row.get('reusedRuns', 0) > row['submissions']):
        raise RuntimeError('Invalid mirror reuse or allocation accounting: ' + str(folder))


def write_terrain_boundaries(folder, storage):
    """Report complete in-phase windows only. Durations are render-thread wall time, not GPU time."""
    counters = ('nativeDraws', 'vanillaDraws', 'submissions', 'handoffs', 'forcedSubmits', 'callbacks',
                'reusedRuns', 'reusedDraws', 'encodedBytes', 'uploadBytes', 'indexUploadBytes', 'budgetMisses',
                'capacityMisses', 'failedSearches', 'evictions', 'selectionNs', 'recordNs', 'playbackNs', 'handoffNs')
    counters += tuple(k for k in ('earlyFlushes', 'rebasedDraws', 'emptyTripwire', 'projectionNs', 'tripwireNs',
                                  'allocationNs', 'mirrorNs', 'compactNs', 'faceUploadNs', 'mirrorRequests',
                                  'faceRequests') if k in storage[0])
    rows = []
    for start, end in zip(storage, storage[1:]):
        if not end['phase']:
            continue
        delta = {key: end[key] - start[key] for key in counters}
        if (min(delta.values()) < 0 or delta['submissions'] != delta['handoffs']
                  or delta['forcedSubmits'] > delta['handoffs']
                  or delta['reusedDraws'] + delta.get('rebasedDraws', 0) > delta['nativeDraws']
                  or delta.get('earlyFlushes', 0) > delta['submissions']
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


def route_steps(folder, count, intervals_ns):
    """All clients must report the first frame at each step, before the endpoint hold."""
    with (folder / 'route-steps.csv').open(newline='', encoding='utf8') as file:
        rows = list(csv.DictReader(file))
    if len(rows) != count:
        raise ValueError(f'Incomplete route step samples: {folder}')
    frames = iter(intervals_ns)
    elapsed = 0
    for step, row in enumerate(rows, 1):
        when = int(row['elapsed_ns'])
        if (int(row['step']) != step or when <= elapsed or int(row['loaded_chunks']) < 0
                or int(row['rendered_sections']) < 0 or row['upload_queue_empty'] not in ('true', 'false')):
            raise ValueError(f'Invalid observation at route step {step}: {folder}')
        for duration in frames:
            elapsed += duration
            if elapsed >= when:
                break
        if elapsed != when:
            raise ValueError(f'Route step {step} was not a measured frame: {folder}')
    return rows


def verify_route_legs(folder, props, storage, storage_expected, frames):
    legs = int(props.get('traverse.legs', 1))
    samples = route_steps(folder, int(props['traverse.steps']), (int(f['interval_ns']) for f in frames))
    if legs == 1:
        return []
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
                    or int(samples[(leg - 1) * steps]['elapsed_ns']) <= previous_ns
                    or int(samples[leg * steps - 1]['elapsed_ns']) != arrival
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
    return sections


def summarize_terrain(folder, frames, phases, stride, route_segments=None):
    with (folder / 'terrain-timing.csv').open(newline='', encoding='utf8') as source:
        timings = list(csv.DictReader(source))
    if len(timings) != len(frames) or any((row['phase'], row['frame']) != (ref['phase'], ref['frame'])
                                          for row, ref in zip(timings, frames)):
        raise RuntimeError('Terrain frame IDs do not match the game samples: ' + str(folder))
    if timings and 'swap_buffers' in timings[0]:
        summarize_frame_stages(folder, frames, timings, phases, route_segments)
    rows = []
    for phase in phases:
        samples = [row for row in timings if row['phase'] == phase]
        preparation = ('setup_render', 'apply_frustum', 'compile_sections', 'section_uploads')
        preparation += tuple(k for k in ('sky', 'sky_first_bind', 'clouds', 'entity_draws', 'vbo_bind',
                                          'vbo_upload', 'shader_apply', 'particles', 'hud', 'gui_flush', 'quad_sort',
                                          'base_model', 'entity_layers', 'item_models', 'client_tasks', 'client_ticks',
                                          'frame_clear', 'screen_blit', 'display', 'swap_buffers', 'chunk_receive', 'chunk_drop')
                             if k in timings[0])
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
            # A long, rare operation can dominate its conditional P50 yet cost almost nothing
            # across the whole phase. Empty CPU spans are frames without that operation.
            result = dict(phase=phase, layer=layer, cpu_frames=len(cpu), cpu_coverage=len(cpu) / len(samples),
                          cpu_mean_per_frame_ms=sum(cpu) / len(samples), gpu_frames=len(gpu),
                          gpu_coverage=len(gpu) / attempted if attempted else '')
            for key, values in [('cpu', cpu), ('gpu', gpu)]:
                for pct in (50, 95, 99):
                    result[f'{key}_p{pct}_ms'] = percentile(values, pct / 100) if values else ''
            rows.append(result)
    with (folder / 'terrain-layers.csv').open('w', newline='', encoding='utf8') as source:
        writer = csv.DictWriter(source, list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def summarize_frame_stages(folder, frames, timings, phases, route_segments=None):
    """Attribute long frame intervals using disjoint CPU spans from the very same frame."""
    if route_segments:
        segments = [dict(phase='traverse', leg=r['leg'], segment=r['segment'], frames=r['frames'])
                    for r in route_segments]
    else:
        # One-way traversal has no endpoint holds. Summarize the entire phase.
        segments = [dict(phase=p, leg='', segment='', frames=sum(f['phase'] == p for f in frames)) for p in phases]
    if (not segments or any(row['frames'] <= 0 for row in segments)
            or sum(row['frames'] for row in segments) != len(frames)):
        raise RuntimeError(f'Incomplete frame timing segments in {folder}')
    # Chunk operations are nested within other client work. Swap is inside display.
    # Neither is counted a second time in the choice of the longest span.
    names = ('client_tasks', 'client_ticks', 'frame_clear', 'screen_blit', 'display')
    start = 0
    for row in segments:
        end = start + row['frames']
        values = {k: [] for k in (*names, 'render', 'other', 'swap_buffers')}
        largest = dict.fromkeys((*names, 'render', 'other'), 0)
        slow = 0
        for index in range(start, end):
            frame, timing = frames[index], timings[index]
            interval = int(frame['interval_ns'])
            spans = {k: int(timing[k] or 0) for k in names}
            spans['render'] = int(frame['render_wall_ns'])
            spans['other'] = interval - sum(spans.values())
            if (frame['phase'] != row['phase'] or not timing['display'] or not timing['swap_buffers']
                    or min(spans.values()) < 0 or not 0 <= int(timing['swap_buffers']) <= spans['display']):
                raise RuntimeError(f'Invalid display or overlapping frame spans at {folder}, frame {index}')
            if interval * 60 > 1_000_000_000:
                largest[max(spans, key=spans.get)] += 1
            slow += interval > 50_000_000
            spans['swap_buffers'] = int(timing['swap_buffers'])
            for key, ns in spans.items():
                values[key].append(ns / 1e6)
        row.update(over_60hz_budget=sum(largest.values()), over_50ms=slow)
        for name, count in largest.items():
            row[name + '_largest_over_budget'] = count
        for key, series in values.items():
            row[key + '_p99_ms'] = percentile(series, .99)
            row[key + '_max_ms'] = max(series)
        start = end
    with (folder / 'frame-stages.csv').open('w', newline='', encoding='utf8') as output:
        writer = csv.DictWriter(output, list(segments[0]))
        writer.writeheader()
        writer.writerows(segments)


def verify_renderer(run, props):
    if props.get('gl.core46') != 'true':
        raise ValueError('Missing GL 4.6 core runtime evidence')
    if (run.get('sync_debug') or '-Dhaikalathost.nvidiaSyncDebug=true' in run.get('host_properties', ())) \
            and props.get('gl.debug_sync') != 'true':
        raise ValueError('Requested synchronous debug flag was not active at measurement start')
    if run['type'] != 'sodium':
        return
    if not props.get('sodium.version') or int(props.get('sodium.visible', '0')) <= 0:
        raise ValueError('Missing Sodium runtime evidence')
    # The JVM can ignore or rewrite invalid options. Compare to what the active renderer read.
    observed = {re.sub(r'([A-Z])', r'_\1', k[7:]).lower(): v for k, v in props.items() if k.startswith('sodium.')}
    if run.get('config'):
        requested = json.loads(Path(run['config']).read_text(encoding='utf8'))
        for group, fields in requested.items():
            if group == 'notifications':
                continue
            for field, value in fields.items():
                key = f'{group}.{field}'
                expected = str(value).lower() if isinstance(value, bool) else str(value)
                if observed.get(key) != expected:
                    raise ValueError(f'Sodium ignored {key}={expected}, got {observed.get(key)}')
    run['sodium_settings'] = {k: v for k, v in observed.items() if '.' in k}


def summarize(folder, run, expected_legs=None, *, warmup=None, expected_phases=None, terrain_timing=False, require_gl46=False):
    props = dict(line.split('=', 1) for line in (folder / 'result.properties').read_text('utf8').splitlines()
                 if '=' in line and not line.startswith('#'))
    if require_gl46:
        verify_renderer(run, props)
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
                   gl46=props.get('gl.core46', ''), gl_flags=props.get('gl.flags', ''), gl_no_error=props.get('gl.no_error', ''),
                   gl_debug_output=props.get('gl.debug_output', ''),
                   gl_debug_sync=props.get('gl.debug_sync', ''), sodium_version=props.get('sodium.version', ''),
                   sodium_ahead=props.get('sodium.advanced.cpuRenderAheadLimit', ''),
                   sodium_builders=props.get('sodium.performance.chunkBuilderThreads', ''),
                   fixture=props.get('fixture', 'world'), dense_blocks=props.get('dense.blocks', ''),
                   mixed_entities=props.get('mixed.entities_rendered', ''),
                   mixed_particles=props.get('mixed.particles_alive', ''), mixed_hud_frames=props.get('mixed.hud_frames', ''),
                   mixed_item_quad_bytes=props.get('mixed.item_quad_bytes', ''),
                   mixed_model_vertex_bytes=props.get('mixed.model_vertex_bytes', ''),
                   mixed_independent_poses=props.get('mixed.independent_poses', ''),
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
        if 'display_events' in run:
            row['display'] = during(run['display_events'], int(props[scene + '.warmup_start_epoch_ms']),
                                    int(props[scene + '.end_epoch_ms']))
        results.append(row)
    storage = write_terrain_storage(folder, props, phases)
    for row in storage:
        validate_terrain_storage(folder, row)
    if storage and 'fenceIssued' in storage[0]:
        drain = re.search(r'Haikalat terrain drained: fence_issued=(\d+) fence_complete=(\d+) teardown_ns=(\d+)',
                          (folder / 'console.log').read_text(encoding='utf8', errors='replace'))
        if not drain or int(drain[1]) != int(drain[2]) or int(drain[1]) <= storage[-1]['fenceIssued']:
            raise RuntimeError('Missing proof of final terrain completion: ' + str(folder))
    route_segments = None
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
        route_segments = verify_route_legs(folder, props, storage, storage_expected, frames)
    if terrain_timing:
        summarize_terrain(folder, frames, phases, int(props['gpu_stride']), route_segments)
    return results


def output_directory(path, world):
    # Python 3.9 on Windows can leave resolve() relative when several path
    # components are missing. The child JVM starts in its own case directory.
    output = path.absolute().resolve()
    if output.is_relative_to(world.resolve(strict=True)):
        raise ValueError('Output cannot be created inside the input world')
    return output


def matched_display_orders(counts, rows, cycle, target):
    """Stop only on balanced whole cycles. Never inspect performance to choose a stopping point."""
    states = {r.get('display') for r in rows}
    if len(states) != 1 or not states <= {'on', 'dim', 'off'}:
        return None
    state = states.pop()
    orders = counts.setdefault(state, [0, 0])
    orders[cycle % 2] += 1
    return state if min(orders) >= target else None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, required=True, help='New output directory, never overwritten')
    parser.add_argument('--world', type=Path, required=True, help='Existing local fixture world, read-only input')
    parser.add_argument('--compact', action='store_true',
                        help='Verify each private world copy, discard it on exit and compress exact readbacks')
    parser.add_argument('--variant', action='append', required=True,
                        help='vanilla, label=vanilla, label=sodium (with --sodium) or label=Host.jar, in run order')
    parser.add_argument('--sodium', type=Path, help='Separate optional Sodium reference, without Host')
    parser.add_argument('--require-gl46', action='store_true', help='Verify a live GL 4.6 core context and renderer settings before sampling')
    parser.add_argument('--sync-debug', action='append', default=[], metavar='HOST_LABEL',
                        help='Diagnostic: enable GL_DEBUG_OUTPUT_SYNCHRONOUS in one isolated Host context')
    parser.add_argument('--no-error-context', action='store_true',
                        help='Measurement only: request a GL no-error context for every hidden client in this run')
    parser.add_argument('--host-property', action='append', default=[], help='Set haikalathost.<key>=<value> for all Host variants')
    parser.add_argument('--variant-property', action='append', default=[], help='Set label:key=value on one Host variant')
    parser.add_argument('--variant-config', action='append', default=[], help='Set label=file for a Host TOML or standalone sodium-options.json')
    parser.add_argument('--variant-pack', action='append', default=[], help='Select label=ResourcePack.zip for one case')
    parser.add_argument('--variant-addon', action='append', default=[], help='Install label:modid=Addon.jar in one case')
    parser.add_argument('--prism', type=Path, default=Path(os.getenv('APPDATA', Path.home())) / 'PrismLauncher')
    parser.add_argument('--runtime-cache', type=Path, help='Use SHA-1 verified files here for missing Prism libraries')
    java_home = os.getenv('JAVA_HOME')
    parser.add_argument('--java-home', type=Path, default=java_home, required=not java_home, help='Java 21 home (defaults to JAVA_HOME)')
    parser.add_argument('--compile-mc', type=Path, default=ROOT / 'build/moddev/artifacts/neoforge-21.1.215.jar')
    benchmark = ROOT / 'vendor/HKLBenchmark'
    if not (benchmark / 'settings.gradle').is_file():
        benchmark = ROOT.parent / 'HKLBenchmark'
    parser.add_argument('--hkl-api', type=Path, default=benchmark / 'build/libs/HKLBenchmark-0.1.0-SNAPSHOT-api.jar')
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
    parser.add_argument('--phase', choices=['fixed', 'turn', 'motion'], help='Measure only the selected performance scenario')
    parser.add_argument('--dense', action='store_true', help='Bake a 51,200-block four-layer lattice in the private world copy')
    parser.add_argument('--verify-semantics', action='store_true', help='Verify stage order, GL, resize, reload and a second world')
    parser.add_argument('--camera-step', type=float, nargs='?', const=.1875, metavar='BLOCKS',
                        help='Offset readback views by +/- this distance along X (default 0.1875, maximum 32)')
    parser.add_argument('--tripwire', action='store_true', help='Place real tripwire during the Fabulous resort check and count submitted vertices')
    parser.add_argument('--relink', action='store_true', help='Relink the inactive stock Solid program after the first capture')
    parser.add_argument('--post-boundary', action='store_true', help='Run a stock blur in AFTER_LEVEL and again outside dispatch')
    parser.add_argument('--resort', action='store_true', help='Move the camera between lifecycle checkpoints and require index uploads')
    parser.add_argument('--shared-vbo', action='store_true', help='Draw a real Solid VBO twice from a third-party callback and check its uniforms')
    parser.add_argument('--geometry-inventory', action='store_true', help='Diagnostic traversal only. Read private and shared storage for every section at settled endpoints')
    parser.add_argument('--rejected-close', action='store_true', help='Exercise the stock render-thread guard before shared VBO draws')
    parser.add_argument('--mixed', action='store_true', help='Measure a fixed world view with additional entities, particles and HUD')
    parser.add_argument('--capture-quads', action='store_true', help='Record 64 stock mixed batches for HKLBenchmark replay')
    parser.add_argument('--capture-frustum', action='store_true', help='Record 32 stock culling views for HKLBenchmark replay')
    parser.add_argument('--capture-layers', action='store_true', help='Record visible section publications for HKLBenchmark replay')
    parser.add_argument('--capture-faces', action='store_true', help='Record sequential block meshes for HKLBenchmark replay')
    parser.add_argument('--capture-ranges', action='store_true', help='Record Host terrain arena lifetimes for HKLBenchmark')
    parser.add_argument('--capture-visibility', action='store_true', help='Record stock voxel masks and flood-fill results for HKLBenchmark')
    parser.add_argument('--hidden', action='store_true', help='Create an invisible GL 4.6 window')
    parser.add_argument('--traverse', action='store_true', help='Replace fixed/turn with an acknowledged cold-approach route')
    parser.add_argument('--travel-steps', type=int, default=64, help='Acknowledged positions per leg')
    parser.add_argument('--travel-legs', type=int, default=1, help='Alternate east and return legs; >1 waits at settled endpoints')
    parser.add_argument('--travel-step-blocks', type=int, default=16)
    parser.add_argument('--travel-interval-ticks', type=int, default=6)
    parser.add_argument('--travel-altitude', type=int, default=160)
    parser.add_argument('--timeout', type=int, default=600)
    parser.add_argument('--repeats', type=int, default=1)
    parser.add_argument('--matched-orders', type=int, default=0,
                        help='Stop after this many forward and reverse cycles at the same display state. Repeats is the cap.')
    parser.add_argument('--focus-retries', type=int, default=1, help='Retry a focus-invalidated sample in a fresh process')
    parser.add_argument('--jfr', action='store_true', help='Record diagnostic JFR (do not mix with unprofiled comparisons)')
    parser.add_argument('--terrain-timing', action='store_true', help='Record CPU and sampled GPU time of five stock terrain layers')
    parser.add_argument('--no-gpu-timing', action='store_true')
    parser.add_argument('--no-vram', action='store_true')
    parser.add_argument('--keep-window', action='store_true')
    parser.add_argument('--allow-unfocused', action='store_true', help='Diagnostic only; no focused benchmark claim')
    args = parser.parse_args()
    if args.camera_step is not None and not 0 < args.camera_step <= 32:
        parser.error('--camera-step distance must be positive and at most 32 blocks')
    args.step_distance = args.camera_step or 0
    args.camera_step = args.camera_step is not None
    if (args.resort or args.shared_vbo or args.camera_step) and not args.verify_semantics:
        parser.error('--resort, --shared-vbo and --camera-step require --verify-semantics')
    if args.tripwire and (not args.resort or args.graphics != 'FABULOUS'):
        parser.error('--tripwire requires --resort --graphics FABULOUS')
    if args.relink and not args.shared_vbo:
        parser.error('--relink requires --shared-vbo and the stock Solid shader')
    if args.rejected_close and not args.shared_vbo:
        parser.error('--rejected-close requires --shared-vbo')
    if args.post_boundary and not args.verify_semantics:
        parser.error('--post-boundary requires --verify-semantics')
    if args.verify_semantics and (args.traverse or args.phase or args.mixed or args.jfr or args.terrain_timing
                                  or args.keep_window or args.require_gl46 or args.repeats != 1):
        parser.error('Semantic verification runs each variant once and exits after the lifecycle scenario')
    if args.hidden and not (args.verify_semantics or args.allow_unfocused):
        parser.error('--hidden frame sampling requires --allow-unfocused')
    if args.matched_orders < 0 or 2 * args.matched_orders > args.repeats:
        parser.error('--matched-orders requires at least twice as many --repeats')
    if args.no_error_context and (not args.hidden or not args.require_gl46 or args.verify_semantics):
        parser.error('--no-error-context requires --hidden --require-gl46 and cannot be used for correctness checks')
    if args.traverse and args.phase:
        parser.error('--traverse and --phase select different scenarios')
    if args.dense and (args.traverse or args.verify_semantics or args.mixed):
        parser.error('--dense requires an isolated frame measurement')
    if args.mixed and (args.traverse or args.phase not in (None, 'fixed')):
        parser.error('--mixed requires a fixed view')
    if args.capture_quads and (not args.mixed or args.variant != ['vanilla'] or args.variant_addon
                               or args.variant_pack or args.sodium or args.repeats != 1):
        parser.error('--capture-quads requires one --mixed --variant vanilla run without addons or packs')
    if args.capture_frustum and (args.phase != 'turn' or args.variant != ['vanilla'] or args.variant_addon
                                 or args.variant_pack or args.sodium or args.repeats != 1 or args.distance > 16):
        parser.error('--capture-frustum requires one --phase turn --distance 16 (or less) --variant vanilla run without addons or packs')
    if (args.capture_layers or args.capture_faces or args.capture_visibility) and (
                                not args.traverse or args.variant != ['vanilla'] or args.variant_addon
                                or args.variant_pack or args.sodium or args.repeats != 1 or args.distance > 16):
        parser.error('Layer, face or visibility capture requires one --traverse --distance 16 (or less) --variant vanilla run without addons or packs')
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
        if file == 'sodium' and not args.sodium:
            parser.error('A label=sodium variant requires --sodium path/to/sodium.jar')
        kind = 'sodium' if file == 'sodium' else 'host' if equals and file != 'vanilla' else 'vanilla'
        source = args.sodium if kind == 'sodium' else Path(file) if kind == 'host' else None
        variants.append(dict(name=name, type=kind, source=source.resolve(strict=True) if source else None))
    if args.sodium and not any(v['type'] == 'sodium' for v in variants):
        variants.append(dict(name='sodium', type='sodium', source=args.sodium.resolve(strict=True)))
    setups = {variant['name']: variant for variant in variants}
    if len(variants) != len(setups):
        parser.error('Duplicate variant label')
    if args.geometry_inventory and (not args.traverse or args.travel_legs < 2 or args.variant_addon or args.no_error_context
                                    or any(v['type'] == 'sodium' for v in variants)):
        parser.error('--geometry-inventory requires a checked, multi-leg stock traversal without renderer replacements')
    if args.capture_ranges:
        if not args.traverse or len(variants) != 1 or variants[0]['type'] != 'host' or args.variant_addon:
            parser.error('--capture-ranges requires a single Host traversal without addons')
        args.capture_host = variants[0]['source']
    addons = {v['name']: {} for v in variants}
    for spec in args.variant_addon:
        key, equals, file = spec.partition('=')
        name, colon, mod_id = key.partition(':')
        if (not equals or not colon or name not in addons or not re.fullmatch(r'[a-z][a-z_0-9]+', mod_id)
                or mod_id in {'haikalathost', 'hostperf'} or mod_id in addons[name]
                or mod_id == 'sodium' and setups[name]['type'] == 'sodium'):
            parser.error('Expected a unique --variant-addon label:modid=Addon.jar')
        addons[name][mod_id] = Path(file).resolve(strict=True)
    if (args.resort or args.shared_vbo or args.camera_step) and (args.sodium or any('sodium' in entries for entries in addons.values())):
        parser.error('--resort, --shared-vbo and --camera-step require the stock section renderer')
    packs = {}
    for spec in args.variant_pack:
        name, sep, file = spec.partition('=')
        if name not in addons or not sep or name in packs:
            parser.error('Expected a single --variant-pack label=ResourcePack.zip per case')
        packs[name] = Path(file).resolve(strict=True)
    args.variant_properties = {v['name']: [] for v in variants if v['type'] == 'host'}
    if any(label not in args.variant_properties for label in args.sync_debug) or args.sync_debug and not args.require_gl46:
        parser.error('--sync-debug takes a Host label and requires --require-gl46 to record the actual context state')
    for spec in args.variant_property:
        name, sep, prop = spec.partition(':')
        if name not in args.variant_properties or not sep or '=' not in prop:
            parser.error('Expected --variant-property label:key=value for a Host case')
        args.variant_properties[name].append(prop)
    configs = {}
    for spec in args.variant_config:
        name, sep, file = spec.partition('=')
        if name not in setups or setups[name]['type'] == 'vanilla' or not sep or name in configs:
            parser.error('Expected a single --variant-config label=file per Host or Sodium case')
        configs[name] = Path(file).resolve(strict=True)
    try:
        out = output_directory(args.out, args.world)
    except (OSError, ValueError) as error:
        parser.error(str(error))
    out.mkdir(parents=True, exist_ok=False)
    world = args.world if args.compact else out / 'world-input'
    if not args.compact:
        shutil.copytree(args.world, world, ignore=shutil.ignore_patterns('session.lock'))
    world_hashes = fingerprint_world(world)
    launch = runtime(args.prism, out, args.runtime_cache.resolve(strict=True) if args.runtime_cache else None, args.neo_version)
    probe = prepare_probe(args, out, launch[0])
    if args.jfr:
        subprocess.run([str(args.java_home / 'bin/jfr.exe'), 'configure', '--input',
                        str(args.java_home / 'lib/jfr/profile.jfc'), '--output', str(out / 'diagnostic.jfc'),
                        'jdk.Compilation#threshold=1ms'], check=True)
    frozen_renderers = {}
    for setup in variants:
        name = setup['name']
        setup['sync_debug'] = name in args.sync_debug
        source = setup.pop('source')
        setup['jar'] = None
        setup['addons'] = []
        artifact_dir = out / 'artifacts' / name
        if source:
            frozen = artifact_dir / source.name
            artifact_dir.mkdir(parents=True, exist_ok=True)
            if args.compact and source in frozen_renderers:
                install_archive(frozen_renderers[source], frozen, True)
            else:
                shutil.copyfile(source, frozen)
                frozen_renderers[source] = frozen
            setup.update(jar=str(frozen), sha256=digest(frozen))
            if name in configs:
                config = artifact_dir / ('sodium-options.json' if setup['type'] == 'sodium' else 'haikalathost-client.toml')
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
                    phases=[] if args.verify_semantics else args.phases, repeats=args.repeats,
                    warmup_s=None if args.verify_semantics else args.warmup,
                    phase_s=None if args.verify_semantics else args.seconds,
                    jfr=args.jfr, jfr_settings_sha256=digest(out / 'diagnostic.jfc') if args.jfr else None,
                    focus_retries=args.focus_retries, gpu_timing=not args.no_gpu_timing and not args.verify_semantics,
                    terrain_timing=args.terrain_timing, require_gl46=args.require_gl46, no_error_context=args.no_error_context,
                    focused=not args.allow_unfocused and not args.verify_semantics,
                    verify_semantics=args.verify_semantics, resort=args.resort, shared_vbo=args.shared_vbo, hidden=args.hidden,
                    rejected_close=args.rejected_close, geometry_inventory=args.geometry_inventory,
                    camera_step=args.camera_step, step_distance=args.step_distance, yaw=args.yaw, pitch=args.pitch,
                    tripwire=args.tripwire, relink=args.relink, post_boundary=args.post_boundary, capture_quads=args.capture_quads,
                    capture_frustum=args.capture_frustum, capture_layers=args.capture_layers, capture_faces=args.capture_faces,
                    capture_ranges=args.capture_ranges,
                    capture_visibility=args.capture_visibility, compact=args.compact,
                    fixture='mixed' if args.mixed else 'dense' if args.dense else 'world',
                    warmup_min_frames=None if args.verify_semantics else args.warmup_frames,
                    short_warmup=not args.verify_semantics and (args.warmup < 30 or args.warmup_frames < 2000), options=options(args),
                    traverse=dict(steps=args.travel_steps, step_blocks=args.travel_step_blocks,
                                  interval_ticks=args.travel_interval_ticks, altitude=args.travel_altitude,
                                  legs=args.travel_legs, step_samples=True) if args.traverse else None,
                    compile_api_sha256=digest(args.compile_mc), variants=variants, runs=[])
    rows = []
    if args.matched_orders:
        manifest.update(repeats_limit=args.repeats, matched_orders=args.matched_orders, display_orders={})
    for cycle in range(args.repeats):
        start_row = len(rows)
        order = variants if cycle % 2 == 0 else variants[::-1]
        for setup in order:
            case = f'{cycle + 1:02d}-{setup["name"]}'
            for attempt in range(args.focus_retries + 1):
                run = dict(setup, case=case if attempt == 0 else f'{case}-retry{attempt}',
                           cycle=cycle + 1, attempt=attempt + 1)
                manifest['runs'].append(run)
                (out / 'manifest.json').write_text(json.dumps(manifest, indent=2), encoding='utf8')
                try:
                    rows.extend(run_client(args, out, run, probe, world, launch, world_hashes))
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
        if args.matched_orders:
            state = matched_display_orders(manifest['display_orders'], rows[start_row:], cycle, args.matched_orders)
            manifest['matched_display'] = state
            if state:
                manifest['repeats'] = cycle + 1
            (out / 'manifest.json').write_text(json.dumps(manifest, indent=2), encoding='utf8')
            print('Matched display orders', manifest['display_orders'], flush=True)
            if state:
                break
    if args.matched_orders and not manifest.get('matched_display'):
        print('Repeat limit reached without balanced display orders. Results are exploratory.')


if __name__ == '__main__':
    main()
