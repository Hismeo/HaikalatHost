"""Compare stage traces, independent framebuffer readbacks, and optional post-pass routing."""
import argparse
from array import array
import csv
import gzip
import hashlib
import json
from pathlib import Path
import re
from zipfile import ZipFile

from run import verify_installed


CHECKPOINTS = ('initial', 'resized', 'reloaded', 'second-world')
READBACKS = {
    'solid-depth': '.depth',
    'solid-color': '.rgba',
    'cutout-mipped-depth': '-cutout-mipped.depth',
    'cutout-mipped-color': '-cutout-mipped.rgba',
    'cutout-depth': '-cutout.depth',
    'cutout-color': '-cutout.rgba',
    'translucent-depth': '-translucent.depth',
    'translucent-color': '-translucent.rgba',
    'composited': '-composited.rgba',
}
PRIMARY_READBACKS = ('solid-depth', 'solid-color', 'composited')
TERRAIN_TOTALS = re.compile(r'Haikalat terrain totals: native_draws=(\d+).*? mode=(\S+).*? cull_submissions=(\d+)')
TERRAIN_LAYERS = re.compile(r'Haikalat terrain layer: layer=(\S+) native_draws=(\d+) vanilla_draws=(\d+) submissions=(\d+)')


def readback(case, filename):
    file = case / filename
    return file if file.is_file() else case / (filename + '.gz')


def pixels(path, count):
    with (gzip.open(path, 'rb') if path.suffix == '.gz' else path.open('rb')) as source:
        return source.read(count * 4 + 1)


def console(case):
    return (case / 'console.log').read_text(encoding='utf8', errors='replace')


def check_reference(baseline, candidate):
    """Require two comparable production processes, one of them without Host."""
    def inputs(case):
        manifest = json.loads((case.parent / 'manifest.json').read_text(encoding='utf8'))
        run, = [r for r in manifest['runs'] if r['case'] == case.name and r.get('status') == 'PASS']
        if not manifest['verify_semantics']:
            raise ValueError(f'Not a semantic run: {case}')
        state = {k: manifest.get(k) for k in ('minecraft', 'neoforge', 'compile_mc_sha256', 'world_sha256',
                                              'options', 'fixture', 'hidden', 'resort', 'shared_vbo', 'camera_step',
                                              'step_distance', 'yaw', 'pitch', 'tripwire', 'relink', 'post_boundary',
                                              'rejected_close', 'competing_hook', 'switch_graphics', 'quiet_frame',
                                              'verify_frame', 'competing_frame', 'wrapped_frame')}
        # Independent probe builds have different ZIP timestamps. Compare the actual
        # installed bytecode and configuration, not just the requested command line.
        verify_installed(case, manifest, run)
        probe = case / 'mods' / 'hostperf.jar'
        with ZipFile(probe) as archive:
            state['probe'] = {name: hashlib.sha256(archive.read(name)).digest() for name in archive.namelist()}
        state['pack'] = run.get('pack_sha256')
        state['addons'] = {a['id']: a['sha256'] for a in run['addons']}
        if run['type'] == 'sodium':
            state['addons']['sodium'] = run['sha256']
        return run['type'], state

    reference_type, reference = inputs(baseline)
    candidate_type, current = inputs(candidate)
    if reference_type == 'host' or candidate_type != 'host':
        raise ValueError('Expected a separate unmodified reference and a Host candidate')
    differences = [k for k, v in reference.items() if v != current[k]]
    if differences:
        raise ValueError('Inconsistent reference inputs: ' + ', '.join(differences))
    return 'sodium' not in reference['addons']


def case_data(case):
    if not (case / 'semantics.ok').is_file():
        raise ValueError(f'Missing completed semantic probe in {case}')
    trace = (case / 'semantics.csv').read_bytes()
    with (case / 'semantics.csv').open(newline='', encoding='utf8') as file:
        dimensions = {row['checkpoint']: (int(row['width']), int(row['height']))
                      for row in csv.DictReader(file) if row['event'] == 'minecraft:after_solid_blocks'}
    if tuple(dimensions) != CHECKPOINTS or any(w <= 0 or h <= 0 for w, h in dimensions.values()):
        raise ValueError(f'Invalid semantic checkpoint dimensions in {case}')
    return trace, dimensions


def submitted_vertices(case, layer='solid'):
    evidence = case / f'{layer}-geometry.csv'
    if not evidence.is_file():
        return {}
    with evidence.open(newline='', encoding='utf8') as file:
        return {row['checkpoint']: int(row['vertices_submitted']) for row in csv.DictReader(file)}


def check_tripwire(baseline, candidate, require_skip):
    expected = submitted_vertices(baseline, 'tripwire')
    current = submitted_vertices(candidate, 'tripwire')
    if (tuple(expected) != CHECKPOINTS or expected != current or expected['initial'] != 0
            or expected['resized'] <= 0 or expected['resized'] != expected['reloaded'] or expected['second-world'] != 0):
        raise ValueError(f'Unexpected Tripwire vertices: {expected} vs {current}')
    skipped = sum(map(int, re.findall(r' empty_tripwire=(\d+)', console(candidate))))
    if require_skip and not skipped:
        raise ValueError('No empty Tripwire traversal was elided')
    print(f"Tripwire: {expected['resized']} vertices before and after reload, {skipped} empty traversals elided")


def solid_indices(case, checkpoint):
    path = case / f'{checkpoint}-solid-indices.csv'
    if not path.is_file():
        return None
    with path.open(newline='', encoding='utf8') as source:
        return {(row['x'], row['y'], row['z']): int(row['indices']) for row in csv.DictReader(source)}


def object_rgb_delta(first, second):
    if len(first) != len(second) or len(first) % 4 or not first:
        raise ValueError('Incomplete RGBA readback')
    if first[3::4] != second[3::4]:
        raise ValueError('Object alpha changed')
    if first == second:
        return 0
    return max(abs(a-b) for a,b in zip(first, second))


def compare(baseline, candidate, required, vertices_must_drop, *, require_stock_inputs=False, object_rgb=None):
    if baseline.samefile(candidate):
        raise ValueError('A case cannot serve as its own reference')
    ref_trace, dimensions = case_data(baseline)
    if ref_trace != case_data(candidate)[0]:
        raise ValueError(f'Stage order, attachments or dimensions changed in {candidate}')
    failures = []
    ref_geometry, new_geometry = submitted_vertices(baseline), submitted_vertices(candidate)
    reduced_vertices = False
    for checkpoint, (width, height) in dimensions.items():
        count = width * height
        inputs = checkpoint + '-solid-inputs.txt'
        same_inputs = False
        if require_stock_inputs and any(not (case / inputs).is_file() for case in (baseline, candidate)):
            raise ValueError(f'Missing Solid input evidence in {checkpoint}')
        if (baseline / inputs).is_file() and (candidate / inputs).is_file():
            first = (baseline / inputs).read_text(encoding='utf8').splitlines()
            second = (candidate / inputs).read_text(encoding='utf8').splitlines()
            if not first or not second:
                raise ValueError(f'Empty Solid input evidence in {checkpoint}')
            if first == second:
                same_inputs = True
                print(f'{checkpoint:12} solid inputs identical ({len(first) - 1} sections)')
            else:
                inserted, removed = set(second[1:]) - set(first[1:]), set(first[1:]) - set(second[1:])
                same_camera = first[0] == second[0]
                same_inputs = same_camera and sorted(first[1:]) == sorted(second[1:])
                camera = 'same camera' if same_camera else 'different camera'
                print(f'{checkpoint:12} solid inputs reordered/changed ({camera}, +{len(inserted)}/-{len(removed)} sections)')
                if (required or require_stock_inputs) and not same_inputs:
                    failures.append(inputs)
        original_mesh, new_mesh = solid_indices(baseline, checkpoint), solid_indices(candidate, checkpoint)
        if require_stock_inputs and (not original_mesh or not new_mesh):
            raise ValueError(f'Missing Solid mesh evidence in {checkpoint}')
        if original_mesh is not None and new_mesh is not None and original_mesh != new_mesh:
            changed = [k for k in original_mesh.keys() | new_mesh.keys() if original_mesh.get(k) != new_mesh.get(k)]
            print(f'{checkpoint:12} different vanilla input index counts in {len(changed)} sections: {changed[:5]}')
            same_inputs = False
            if required or require_stock_inputs:
                failures.append(checkpoint + '-solid-indices.csv')
        if checkpoint in ref_geometry and checkpoint in new_geometry:
            first, second = ref_geometry[checkpoint], new_geometry[checkpoint]
            print(f'{checkpoint:12} solid vertices {first:,} -> {second:,}')
            reduced_vertices |= same_inputs and 0 < second < first
            if (required or require_stock_inputs) and new_mesh is not None and (
                    second > sum(new_mesh.values()) or not vertices_must_drop and second != sum(new_mesh.values())):
                failures.append(checkpoint + ' (solid GPU vertex count does not match its input)')
            if require_stock_inputs and first != sum(original_mesh.values()):
                failures.append(checkpoint + ' (reference GPU vertex count does not match its input)')
        attachments = READBACKS
        if object_rgb is not None:
            attachments = dict(READBACKS, objects_color='-objects.rgba', objects_depth='-objects.depth')
        for kind, suffix in attachments.items():
            filename = checkpoint + suffix
            original, updated = readback(baseline, filename), readback(candidate, filename)
            if (object_rgb is None and kind not in required and kind not in PRIMARY_READBACKS
                    and not (original.is_file() and updated.is_file())):
                continue
            first, second = pixels(original, count), pixels(updated, count)
            if len(first) != count * 4 or len(second) != count * 4:
                raise ValueError(f'Incomplete {filename}, expected {count * 4} bytes per case')
            changed = 0
            if first != second:
                changed = sum(a != b for a, b in zip(array('I', first), array('I', second)))
            print(f'{checkpoint:12} {kind:12} {changed:7,} / {count:,} pixels changed')
            if changed and kind in required:
                failures.append(filename)
            elif changed and object_rgb is not None:
                if kind not in ('objects_color','translucent-color','composited'):
                    failures.append(filename)
                else:
                    delta=object_rgb_delta(first,second)
                    print(f'{checkpoint:12} {kind:12} max RGB delta {delta}, unchanged alpha')
                    if delta > object_rgb:
                        failures.append(filename + f' (RGB delta {delta})')
    if failures:
        raise ValueError(f'Readback differs in exact checks: {", ".join(failures)}')
    if vertices_must_drop and not reduced_vertices:
        raise ValueError('Did not observe a reduction in submitted Solid vertices at equal camera and section inputs')


def world_counts(case):
    rows = [dict((key,int(value)) for key,value in re.findall(r'(\w+)=(\d+)', line))
            for line in console(case).splitlines() if 'HaikalatHost world frames=' in line]
    if not rows or any(r.get('frames',0) <= 0 or r.get('events',0) != r['frames'] * 10 for r in rows):
        raise ValueError(f'Missing or inconsistent ten-stage world counters in {case}')
    return rows


def check_edits(case, strict):
    rows = re.findall(r'^HOSTPERF EDITS count=(\d+) patchedRows=(-?\d+) rebuilds=(-?\d+)$', console(case), re.M)
    if len(rows)!=len(CHECKPOINTS):
        raise ValueError('Missing edit series')
    for checkpoint, row in zip(CHECKPOINTS, rows):
        edits, patches, rebuilds = map(int,row)
        if edits!=4 or min(patches,rebuilds)<0 or patches+rebuilds<edits:
            raise ValueError(f'Incomplete table update evidence for {checkpoint}')
        if strict and (patches!=edits or rebuilds):
            raise ValueError(f'Expected one partial update per edit at {checkpoint}')
        print(f'{checkpoint:12} {edits} block edits, {patches} patched rows, {rebuilds} table rebuilds')


def check_packed(case):
    for r in world_counts(case):
        if not 0 < r.get('packedQuads',0) <= r.get('terrainQuads',0):
            raise ValueError('Missing packed terrain uploads')
        tail = r.get('packedExtraBytes', 0)
        saved = 32 * r['packedQuads'] - tail
        total = 112 * r['terrainQuads'] - saved
        if tail % 80 or saved <= 0 or r.get('vertexUploadBytes', total) != total:
            raise ValueError('Packed VBO size or tail padding is inconsistent with drawn quads')
        print(f'Packed terrain quads {r["packedQuads"]:,} / {r["terrainQuads"]:,}, '
              f'{saved:,} bytes saved after {tail:,} bytes of tails')


def check_vehicles(reference, case):
    for folder in (reference,case):
        if re.findall(r'HOSTPERF VEHICLES (\d+)', console(folder)) != ['0','1','2','3']:
            raise ValueError('Missing vehicle checkpoint')
    for model in ('Boat','ChestBoat','Raft','ChestRaft','Minecart'):
        rows = re.findall(rf'coverage animation type=net\.minecraft\.client\.model\.{model}Model handled=(\d+) external=(\d+)', console(case))
        if sum(int(n) for n,_ in rows)<4 or any(int(b) for _,b in rows):
            raise ValueError(f'Unproven vehicle drawing or animation for {model}')
    print('All four hulls and the empty cart used Host vehicle models')


def check_gallery(reference, case, scene):
    figures = scene == 'figures'
    for folder in (reference, case):
        checkpoints = re.findall(rf'HOSTPERF GALLERY {scene} (\d+) actors=(\d+)', console(folder))
        if checkpoints != [(str(i), '11' if figures else '0') for i in range(4)]:
            raise ValueError(f'Incomplete gallery in {folder}')
    log = console(case)
    if figures:
        joints = re.findall(r'HOSTPERF BLAZE (.+)', log)
        if len(joints) != 4 or joints != re.findall(r'HOSTPERF BLAZE (.+)', console(reference)):
            raise ValueError('A rod pivot differs from the reference animation')
        groups = {
            'entity': ('Cod', 'Salmon', 'IronGolem', 'Blaze', 'GlowSquid', 'ItemFrame', 'Enderman',
                       'Slime', 'MagmaCube', 'Painting', 'Tnt'),
            'animation': ('Cod', 'Salmon', 'Enderman', 'Slime', 'LavaSlime', 'IronGolem', 'Blaze', 'Squid'),
            'layer': ('SlimeOuterLayer', 'EnderEyesLayer', 'CarriedBlockLayer',
                      'IronGolemCrackinessLayer', 'IronGolemFlowerLayer'),
        }
    else:
        groups = {'blockEntity': ('Banner', 'Lectern', 'Conduit', 'SkullBlock',
                                  'Campfire', 'DecoratedPot', 'EnchantTable')}
    endings = {'animation': 'Model', 'blockEntity': 'Renderer', 'entity': 'Renderer', 'layer': ''}
    for kind, names in groups.items():
        for name in names:
            target = name + endings[kind]
            rows = re.findall(rf'coverage {kind} type=\S+\.{target} handled=(\d+) external=(\d+)', log)
            if sum(int(good) for good, _ in rows) < 4 or any(int(bad) for _, bad in rows):
                raise ValueError(f'Missing Host coverage for {target}')
    print(f'Confirmed Host gallery coverage for {scene}')


def check_transfers(case, terrain=False, particles=False, weather=False):
    for row in world_counts(case):
        if terrain:
            if not (0 < row.get('transferIssued', 0) == row.get('transferComplete')
                    and row['transferIssued'] <= row['transferCopies']
                    and 0 < row['transferPeak'] <= 4 << 20
                    and 0 < row['transferBytes'] + row['transferFallbackBytes'] <= row['vertexUploadBytes']):
                raise ValueError('No balanced terrain transfers or invalid byte range')
        for name, active, stride in [('particle', particles, 64), ('weather', weather, 48)]:
            if not active:
                continue
            instances, groups = row.get(name + 'Instances', 0), row.get(name + 'Groups', 0)
            if not 0 < groups <= instances or row[name + 'Bytes'] != stride * instances + 20 * groups:
                raise ValueError(f'Unproven or inconsistent {name} instance stream')
            print(f'{name} instances {instances:,} in {groups:,} groups')


def check_actors(reference, case, *, creatures=False):
    label_prefix = 'CREATURE' if creatures else 'BIPED'

    def samples(folder):
        rows = re.findall(rf'HOSTPERF {label_prefix} (\d+) \[([0-9,\- ]+)\]', console(folder))
        if tuple(int(row[0]) for row in rows) != tuple(range(len(CHECKPOINTS))):
            raise ValueError('Missing or duplicate actor checkpoints')
        poses = [tuple(map(int, row[1].split(','))) for row in rows]
        if any(len(row) != 5 for row in poses) or len({row[0] for row in poses}) != 4:
            raise ValueError('Missing actors or unchanged gestures')
        return poses

    for label, before, after in zip(CHECKPOINTS, samples(reference), samples(case)):
        if before != after:
            changed = [i for i, (a, b) in enumerate(zip(before, after)) if a != b]
            raise ValueError(f'{label_prefix} joint mismatch at {label}, actors {changed}')
    models = ([('CreeperModel', 4), ('SpiderModel', 8), ('VillagerModel', 8)] if creatures else
              [('PlayerModel', 8), ('SkeletonModel', 8), ('ZombieModel', 4), ('ElytraModel', 8)])
    for model, n in models:
        pattern = rf'coverage animation type=net\.minecraft\.client\.model\.{model} handled=(\d+) external=(\d+)'
        counts = [(int(a), int(b)) for a,b in re.findall(pattern, console(case))]
        if sum(a for a,b in counts) < n or any(b for a,b in counts):
            raise ValueError(f'Unproven Host animation ownership for {model}')
    print('Five actors matched at all four Post events with Host joint evaluation')


def check_gpu_work(case, *, faces=False, models=False):
    for r in world_counts(case):
        if faces:
            if min(r.get('faceDispatches', 0), r.get('faceReuses', 0)) <= 0:
                raise ValueError('Missing GPU face compaction or reuse')
            if 'faceRows' in r:
                if (r['faceRows'] < r['faceDispatches']
                        or r.get('facePatchUpdates', 0) > r.get('tablePatches', 0)
                        or r.get('faceRemapUpdates', 0) > r.get('tableRemaps', 0)):
                    raise ValueError('Inconsistent sparse GPU face update counts')
                print(f'Face filter rows {r["faceRows"]:,}, omitted {r["faceSkippedRows"]:,} '
                      f'in {r["facePatchUpdates"]:,} patches and {r.get("faceRemapUpdates", 0):,} remaps')
            print(f'GPU face dispatches {r["faceDispatches"]:,}, reuse {r["faceReuses"]:,}')
            # Earlier recordings predate explicit graph edges. Reject partially recorded counters.
            if {'worldPlans','indirectPasses','indirectUpdates'} & r.keys():
                plans = r.get('worldPlans', 0)
                passes = r.get('indirectPasses', 0)
                updates = r.get('indirectUpdates', 0)
                if not (0 < plans <= r.get('submits', 0) and 0 < updates <= passes <= 5*r['frames']):
                    raise ValueError('Missing or inconsistent graph compute/draw accounting')
                print(f'Graph plans {plans:,}, indirect passes {passes:,}, compute updates {updates:,}')
        if models:
            instances = r.get('modelInstances', 0)
            if not (0 < r.get('modelUploads', 0) < instances and 0 < r.get('modelGroups', 0) <= instances
                    and r.get('modelVertices', 0) >= 4*instances and r['modelVertices'] % 4 == 0
                    and r.get('modelBytes', 0) == (76+20)*instances):
                raise ValueError('Missing rigid geometry reuse or inconsistent instance/command bytes')
            print(f'GPU model uploads {r["modelUploads"]:,}, instances {instances:,}, '
                  f'groups {r["modelGroups"]:,}')


def check_slots(case):
    rows = world_counts(case)
    for r in rows:
        if not (r['slotA'] and r['slotB'] and r['slotA'] + r['slotB'] == r['slotIssued']
                == r['slotComplete'] <= r['slotWrites'] and r['slotBytes'] >= r['slotPeak'] > 0
                and r['slotTimeouts'] == 0 and r['slotWaits'] <= r['slotComplete']):
            raise ValueError(f'Incomplete or invalid slot retirement in {case}')
        if {'slotPendingPeak','slotShared'} & r.keys():
            shared = r.get('slotShared', -1)
            peak = r.get('slotPendingPeak', 0)
            if not (0 <= shared < r['slotIssued'] and 1 <= peak <= 3 and (shared == 0 or peak >= 2)):
                raise ValueError('Invalid dynamic range reuse or excessive pending fences')
    print('Both dynamic slots retired:',
          ' '.join(f'{field}={sum(row[field] for row in rows)}'
                   for field in ('slotIssued','slotWaits','slotWaitNs','slotWrites','slotSpills')))


def check_adapter(case, mode):
    rows = world_counts(case)
    text = console(case)
    observed = any('HOSTFIXTURE verified frames=' in line and 'vertices=3' in line for line in text.splitlines())
    covered = re.findall(r'HaikalatHost ASM covered (\d+) of (\d+) stage listeners', text)
    installed = False
    for jar in (case / 'mods').glob('*.jar'):
        with ZipFile(jar) as archive:
            installed |= 'com/haikalat/host/transform/SiteCore.class' in archive.namelist()
    if not observed or installed != (mode != 'missing') or mode == 'missing' and any(int(ok) for ok,_ in covered):
        raise ValueError(f'Invalid fixture or unexpected service in {case}')
    if mode != 'missing' and (not covered or any(int(ok) != 2 or int(total)<=2 for ok,total in covered)):
        raise ValueError(f'Missing certified and unknown subscribers in {case}')
    for row in rows:
        if row.get('translated') != (row['frames'] if mode == 'translated' else 0):
            raise ValueError(f'Unexpected number of translated draws in {case}')
    print(f'ASM {mode}: {sum(r["frames"] for r in rows)} frames, {sum(r["translated"] for r in rows)} translated draws')


def check_quiet(baseline, candidate, expected):
    """Compare frames free of the probe's own stage callbacks and framebuffer markers."""
    pattern = r'HOSTPERF QUIET (\S+) callbacks=(\d+) handoffs=(\d+) submissions=(\d+)'
    for case in (baseline, candidate):
        rows = re.findall(pattern, console(case))
        if tuple(r[0] for r in rows) != CHECKPOINTS:
            raise ValueError(f'Missing or duplicated unobserved frames in {case}')
        for label, callbacks, handoffs, submissions in rows:
            values = tuple(map(int, (callbacks, handoffs, submissions)))
            if case == baseline:
                if values != (0,0,0):
                    raise ValueError('Unexpected Host activity in the reference')
            elif (values[0] != 10 or values[2] < 1 or (values[1] == 0) != (expected == 'merged')):
                raise ValueError(f'Unexpected {expected} frame at {label}: {values}')
        if case == candidate:
            print(f'Unobserved {expected} frames (callbacks/handoffs/submissions):',
                  ', '.join('/'.join(r[1:]) for r in rows))
    for label, (w,h) in case_data(baseline)[1].items():
        for suffix in ('rgba','depth'):
            filename = f'{label}-quiet.{suffix}'
            original, actual = (pixels(readback(case,filename),w*h) for case in (baseline,candidate))
            if len(original) != 4*w*h or original != actual:
                raise ValueError(f'{filename} differs or has the wrong dimensions')
    print('All four unobserved color and depth attachments match the reference')


FRAME_CASES = ('play', 'items', 'swap_items', 'crossbow', 'panorama', 'cancel_hand', 'cancel_layer', 'cancel_hud', 'hide_after_level',
               'post_effect', 'screen', 'overlay', 'skip')


def check_frame(baseline, candidate, owner):
    for case, expected in ((baseline, 'native'), (candidate, owner)):
        actual = (case / 'frame-owner.txt').read_text(encoding='utf8').strip()
        if actual != expected:
            raise ValueError(f'Expected {expected} frame owner in {case}, observed {actual}')
    rows = (baseline / 'frame-order.txt').read_text(encoding='utf8').splitlines()
    if (tuple(row.split(' ', 1)[0].lower() for row in rows) != FRAME_CASES
            or (candidate / 'frame-order.txt').read_text(encoding='utf8').splitlines() != rows):
        raise ValueError('Incomplete or mismatched frame event order')
    # Both back buffers are written by the same verified probe and Java PNG encoder.
    images = {}
    for name in FRAME_CASES:
        filename = f'frame-{name}.png'
        image = (baseline / filename).read_bytes()
        if not image.startswith(b'\x89PNG\r\n\x1a\n') or image != (candidate / filename).read_bytes():
            raise ValueError(f'Back buffer differs in {name}')
        images[name] = hashlib.sha256(image).digest()
    if (any(images['play'] == images[name] for name in ('items', 'cancel_hand', 'cancel_hud', 'post_effect'))
            or images['items'] == images['swap_items'] or images['screen'] == images['overlay']):
        raise ValueError('Missing visible item, hand, HUD, effect or screen coverage')
    print(f'{len(rows)} frame event sequences and back buffers match, candidate owner={owner}')


def check_world_stages(baseline, candidate, fallback=False):
    # 1 = world active, 2 = world terrain call. AFTER_LEVEL follows the completed world view.
    expected = (1, 3, 3, 3, 1, 1, 3, 3, 1, 1, 0)
    stock = (0,) * len(expected)
    for case, masks in ((baseline, stock), (candidate, stock if fallback else expected)):
        found = re.findall(r'HOSTPERF WORLD_STAGE (\S+) (\d+) (\d+)', console(case))
        wanted = [(name, str(index), str(mask)) for name in CHECKPOINTS for index, mask in enumerate(masks, 1)]
        if found != wanted:
            raise ValueError(f'Unexpected world or layer owner, stage order or missing checkpoint in {case}')
    if fallback:
        output = console(candidate)
        if 'HaikalatHost owns renderLevel' in output or 'HaikalatHost world frames=' in output:
            raise ValueError('Renderer created in fallback mode')
        meta = json.loads((candidate.parent / 'manifest.json').read_text(encoding='utf8'))
        if meta.get('competing_hook') and ('HOSTPERF OTHER_RENDERER entered' not in output
                or 'compatibility renderer for unrecognized world methods' not in output):
            raise ValueError('Missing competing hook or entry guard evidence')
        print('Host did not construct a renderer or own any checkpoint')
    else:
        print('World and five terrain stages owned at every checkpoint, AFTER_LEVEL outside the world view')


def check_terrain(case, mode):
    if mode is None:
        return
    records = TERRAIN_TOTALS.findall(console(case))
    if mode == 'external':
        if any(int(draws) for draws, _, _ in records):
            raise ValueError('Expected vanilla terrain execution')
        return
    draws = sum(int(draws) for draws, active, _ in records if active == mode)
    culls = sum(int(culls) for _, active, culls in records if active == mode)
    if not draws or (mode == 'mdi-cull' and not culls):
        raise ValueError(f'Missing terrain execution evidence for {mode}')
    print(f'{mode} submitted {draws:,} native draws in all frames, with {culls:,} culling dispatches')


def check_ordered_faces(case):
    log = console(case)
    skipped = [int(n) for n in re.findall(r'Haikalat ordered face filtering: skipped_quads=(\d+)', log)]
    if len([n for n in skipped if n]) < 2 or any(int(n) for _, _, n in TERRAIN_TOTALS.findall(log)):
        raise ValueError('Missing ordered face filtering across worlds or unexpected compute culling')
    print(f'Ordered face filtering skipped {sum(skipped):,} quads over all frames')


def check_terrain_layers(case, required, external):
    if not (required or external):
        return
    records = TERRAIN_LAYERS.findall(console(case))
    for layer in required:
        draws = sum(int(draws) for name, draws, _, _ in records if name == layer)
        submissions = sum(int(submissions) for name, _, _, submissions in records if name == layer)
        if not draws or not submissions:
            raise ValueError(f'Missing native terrain execution for {layer}')
        print(f'{layer} submitted {draws:,} native draws in {submissions:,} submissions')
    for layer in external:
        draws = sum(int(draws) for name, draws, _, _ in records if name == layer)
        passthrough = sum(int(vanilla) for name, _, vanilla, _ in records if name == layer)
        if draws or passthrough <= 0 or f'Haikalat terrain layer {layer} left external' not in console(case):
            raise ValueError(f'Missing terrain fallback evidence for {layer}')
        print(f'{layer} left {passthrough:,} draws external')


def check_section_scans(case):
    log = console(case)
    scans = re.findall(r'Haikalat section scans: scans=(\d+) air=(\d+) enclosed=(\d+)', log)
    lighting = re.findall(r'Haikalat lighting: marked=(\d+) outside=(\d+) repeated=(\d+) extra_polls=(\d+)', log)
    visibility = re.findall(r'Haikalat visibility checks: revisited=(\d+) active=(true|false)', log)
    if len(visibility) != 2 or any(enabled != 'true' for _, enabled in visibility):
        raise ValueError('Expected the occlusion hook to be active in both worlds')
    print('Occlusion hook active in both worlds, revisits', *(count for count, _ in visibility))
    if len(scans) != 2 or len(lighting) != 2:
        raise ValueError('Missing compiler or lighting evidence for one of the two worlds')
    for cells, marks in zip(scans, lighting):
        count, air, enclosed = map(int, cells)
        marked, outside, repeated, _ = map(int, marks)
        if min(count, air, enclosed, marked, outside, repeated) <= 0 or air + enclosed >= count * 4096:
            raise ValueError(f'Expected a working section scan and lighting filter: {cells}, {marks}')
        print(f'{count:,} section scans, skipped {air:,} air and {enclosed:,} enclosed cells, '
              f'filtered {outside:,} off-grid and {repeated:,} repeated marks')


def check_section_updates(case):
    reports = re.findall(r'Haikalat section updates: views=(\d+) clean=(\d+) inline_empty=(\d+) scheduled=(\d+) synchronous=(\d+)', console(case))
    if len(reports) != 2:
        raise ValueError('Missing section scheduler reports for the two worlds')
    for report in reports:
        views, clean, empty, queued, _ = map(int, report)
        if not 0 < clean < views or not empty or not queued:
            raise ValueError(f'Expected clean, empty and queued section updates in each world: {report}')
        print(f'{clean:,}/{views:,} clean section updates, {empty:,} empty tasks finished inline, {queued:,} scheduled')


def check_borrowed_vbo(case):
    """The small-arena fixture must exercise ordered VBO draws on both worlds, including water."""
    log = console(case)
    totals = re.findall(r'Haikalat terrain inputs: borrowed_draws=(\d+) applied_batches=(\d+) layer_finishes=(\d+)', log)
    if len(totals) != 2 or any(min(map(int, values)) <= 0 for values in totals):
        raise ValueError('Missing borrowed VBOs, applied uniforms or final layer cleanup in the two worlds')
    submissions = re.findall(r'Haikalat terrain totals: native_draws=\d+ .*?submissions=(\d+)', log)
    # All meshes in this small fixture fit one command stream per layer. An intermediate
    # submission can preserve the image yet reintroduce the very handoff we want to detect.
    if submissions != [finishes for _, _, finishes in totals]:
        raise ValueError('Unexpected mid-layer submission under arena pressure')
    records = re.findall(TERRAIN_LAYERS.pattern + r' block_splits=(\d+) borrowed_draws=(\d+)', log)
    for layer in ('solid', 'cutout_mipped', 'cutout', 'translucent'):
        counts = [(int(draws), int(runs) + int(splits), int(borrowed))
                  for name, draws, _, runs, splits, borrowed in records if name == layer]
        if len(counts) != 2 or any(not 0 < borrowed <= calls <= draws for draws, calls, borrowed in counts):
            raise ValueError(f'Expected one ordered draw per borrowed {layer} input across both worlds')
    total = sum(int(values[0]) for values in totals)
    if total != sum(int(row[-1]) for row in records):
        raise ValueError('Inconsistent borrowed VBO accounting')
    reused = [int(x) for x in re.findall(r'Haikalat terrain inputs: .*? borrowed_reused=(\d+)', log)]
    if len(reused) != len(totals) or any(not 0 < n <= int(row[0]) for n, row in zip(reused, totals)):
        raise ValueError('No valid command reuse with borrowed VBOs across both worlds')
    print(f'{total:,} temporary VBO inputs across all four layers and both worlds, {sum(reused):,} reused layouts')


def check_residency(case, camera_step=False, early_flush=False):
    totals = re.findall(r'Haikalat terrain totals: native_draws=(\d+).*? submissions=(\d+).*? mode=mdi(?:-cull)? '
                        r'.*? reused_runs=(\d+) reused_draws=(\d+) encoded_bytes=(\d+)(?: rebased_draws=(\d+))?'
                        r'(?: early_flushes=(\d+))?(?: empty_tripwire=\d+)?(?: offset_stride=(\d+))?', console(case))
    if not totals:
        raise ValueError('Missing MDI residency counters')
    hits = updates = flushes = 0
    for draws, runs, reused, saved, encoded, rebased, flushed, stride in totals:
        offset_bytes = int(stride or 16)
        moved = int(rebased or 0)
        updates += moved
        flushes += int(flushed or 0)
        if (not 0 <= int(reused) <= int(runs) or not int(reused) <= int(saved) <= int(draws)
                or not 0 <= moved <= int(draws) - int(saved)
                or offset_bytes not in (12, 16)
                or int(encoded) != (int(draws) - int(saved)) * (20 + offset_bytes) - moved * 20):
            raise ValueError('Inconsistent MDI encoding and reuse counters')
        hits += int(reused)
    if not hits:
        raise ValueError('No complete layer was reused')
    cutouts = sum(int(runs) for layer, _, _, runs in TERRAIN_LAYERS.findall(console(case)) if layer == 'cutout')
    if flushes > cutouts or (early_flush and not flushes):
        raise ValueError('Invalid or missing opaque flushes')
    if camera_step and (not updates or not json.loads((case.parent / 'manifest.json').read_text(encoding='utf8')).get('camera_step')):
        raise ValueError('No offset-only updates with stepped readbacks')
    print(f'{hits:,} verified MDI reuses, {updates:,} rebased draws, {flushes:,} opaque flushes')


def check_retirement(case, quota):
    log = console(case)
    records = re.findall(r'Haikalat terrain drained: fence_issued=(\d+) fence_complete=(\d+)', log)
    if len(records) < 2 or any(not int(issued) or issued != complete for issued, complete in records):
        raise ValueError('Missing world-change or shutdown completion proof. Enable terrainStats=true')
    print(f'{sum(int(issued) for issued, _ in records):,} fence checkpoints released across {len(records)} worlds')
    if quota is not None:
        stats = re.findall(r'Haikalat section admission: limit=(\d+) admitted=(\d+).*? deferred_visits=(\d+) '
                           r'peak_pending=(\d+) pending=(\d+)', log)
        if (len(stats) != len(records) or any(int(limit) != quota or not int(admitted) or int(pending)
                for limit, admitted, _, _, pending in stats) or not any(int(deferred) for _, _, deferred, _, _ in stats)):
            raise ValueError('Async section quota not applied or work still deferred')
        print(f'quota {quota}: peak pending {max(int(stat[3]) for stat in stats)}, all queues drained')


def check_samplers(case, linked, external):
    if not (linked or external):
        return
    log = console(case)
    for mode, programs in [('linked', linked), ('external', external)]:
        for shader in programs:
            matches = re.findall(r'Haikalat sampler locations ' + re.escape(shader) + r': (\w+) \(\d+\)', log)
            if len(matches) < 2 or set(matches) != {mode}:
                raise ValueError(f'Expected {mode} sampler routing through reload for {shader}: {matches}')
            print(f'{shader}: {mode} across {len(matches)} program installations')


def check_resort(baseline, candidate):
    for case in (baseline, candidate):
        uploads = int((case / 'resort-uploads.txt').read_text(encoding='utf8'))
        cameras = [(case / f'{label}-solid-inputs.txt').read_text(encoding='utf8').splitlines()[0]
                   for label in CHECKPOINTS]
        if uploads <= 0 or cameras[0] == cameras[1] or cameras[1] != cameras[2] or cameras[0] != cameras[3]:
            raise ValueError(f'Missing visible translucent re-sort or inconsistent camera movement: {case}')
        print(f'{case.name}: {uploads} visible translucent index uploads after camera movement')


def check_shared_vbo(baseline, candidate):
    def counts(case):
        if json.loads((case.parent / 'manifest.json').read_text(encoding='utf8')).get('rejected_close'):
            if tuple(re.findall(r'HOSTPERF REJECTED_CLOSE (\S+)', console(case))) != CHECKPOINTS:
                raise ValueError(f'Incomplete rejected-close check in {case}')
        with (case / 'shared-geometry.csv').open(encoding='utf8', newline='') as source:
            rows = list(csv.DictReader(source))
        if tuple(row['checkpoint'] for row in rows) != CHECKPOINTS or any(
                int(row['indices']) <= 0 or int(row['vertices_submitted']) != int(row['indices']) * 2
                or int(row['uniform_checks']) != 7 for row in rows):
            raise ValueError(f'Incomplete external VBO draws or dynamic uniform checks in {case}')
        return rows

    reference = counts(baseline)
    if reference != counts(candidate):
        raise ValueError('The external caller saw different Solid VBOs or submitted different amounts of geometry')
    print('Shared Solid VBO: 8 external draws and 28 linked uniform checks per client')


def check_virtual_storage(baseline, candidate):
    def read(case):
        with (case / 'solid-storage.csv').open(encoding='utf8', newline='') as source:
            rows = list(csv.DictReader(source))
        if tuple(r['checkpoint'] for r in rows) != CHECKPOINTS:
            raise ValueError(f'Missing storage observations in {case}')
        return rows

    ref, actual = read(baseline), read(candidate)
    for a, b in zip(ref, actual):
        private = int(b['private_bytes'])
        shared = int(b['shared_bytes'])
        if (int(a['virtual_sections']) or int(a['shared_bytes']) or int(a['arena_bytes'])
                or a['sections'] != b['sections'] or not 0 < int(b['virtual_sections']) <= int(b['sections'])
                or not 0 < shared <= int(b['arena_bytes']) or private < 0 or private + shared != int(a['private_bytes'])):
            raise ValueError(f'Visible Solid storage mismatch: {a}, {b}')
        print(f"{b['checkpoint']}: {b['virtual_sections']}/{b['sections']} virtual, {shared:,} fewer private bytes")
    if not any(r['external_virtual'] == 'true' for r in actual):
        raise ValueError('External draw never used a virtual Solid buffer')
    transfers = re.findall(r'Haikalat terrain transfers: ([^\r\n]+)', console(candidate))
    if len(transfers) < 2:
        raise ValueError('Expected transfer totals for both worlds')
    for line in transfers:
        stats = {k: int(v) for k, v in re.findall(r'(\w+)=(\d+)', line)}
        if (stats['directBytes'] <= 0 or stats['directRetiredBytes'] != stats['directBytes']
                or stats['directLiveBytes'] or stats['directPendingBytes']):
            raise ValueError(f'Unbalanced virtual storage after world close: {stats}')


def check_post_boundary(baseline, candidate):
    log = console(candidate)
    world_owned = 'HaikalatHost owns renderLevel,' in log
    first = None
    for scope, draws in (('event', 0), ('standalone', 1)):
        for case in (baseline, candidate):
            case_log = log if case == candidate else console(case)
            start, end = f'HOSTPERF BLUR begin {scope}', f'HOSTPERF BLUR end {scope}'
            if case_log.count(start) != 1 or case_log.count(end) != 1 or case_log.index(start) > case_log.index(end):
                raise ValueError(f'Missing, repeated or reordered blur markers in {case} ({scope})')
            block = case_log.partition(start)[2].partition(end)[0]
            totals = re.findall(r'Haikalat post totals: program=box_blur translated_draws=(\d+)', block)
            if world_owned:
                # PostChain belongs to the caller on both sides of renderLevel in reremake.
                if totals or re.findall(rf'HOSTPERF BLUR vertices {scope} (\d+)', block) != ['36']:
                    raise ValueError(f'Expected six external blur quads in {case} ({scope})')
            elif case == candidate and totals != [str(draws)] * 6:
                raise ValueError(f'Expected six box_blur passes with {draws} translated draws each in {scope}')
            image = pixels(readback(case, f'post-{scope}.rgba'), 32 * 32)
            if len(image) != 32 * 32 * 4 or len(set(image[::4])) < 3 or (first is not None and first != image):
                raise ValueError(f'Invalid or different blur result in {case} ({scope})')
            first = image
    route = 'external in both scopes' if world_owned else 'external during AFTER_LEVEL, translated outside dispatch'
    print(f'Identical six-pass blur: {route}')


def check_relink(baseline, candidate):
    for case in (baseline, candidate):
        if len(re.findall(r'HOSTPERF RELINK solid same_program=[1-9]\d*', console(case))) != 1:
            raise ValueError(f'Missing unique same-program relink in {case}')
    original, actual = submitted_vertices(baseline), submitted_vertices(candidate)
    for checkpoint in CHECKPOINTS:
        before, after = original[checkpoint], actual[checkpoint]
        # Filtering changes the number of submitted vertices before relink and after reload.
        # The relinked program should follow the unmodified, externally owned loop.
        if not (0 < after <= before and (after == before) == (checkpoint == 'resized')):
            raise ValueError(f'Unexpected Solid routing around relink in {checkpoint}: {before} -> {after}')
    print('Solid same-name relink left filtering external until resource reload')


def check_post(case, translated, external):
    if not (translated or external):
        return
    log = console(case)
    totals = {}
    for name, draws in re.findall(r'Haikalat post totals: program=(\S+) translated_draws=(\d+)', log):
        totals[name] = totals.get(name, 0) + int(draws)
    for name in translated:
        if totals.get(name, 0) <= 0:
            raise ValueError(f'Missing translated draws for {name}')
        print(f'{name}: {totals[name]:,} translated draws')
    for name in external:
        if totals.get(name, 0) or f'Haikalat post external {name}:' not in log:
            raise ValueError(f'Missing external routing for {name}')
        print(f'{name}: external')


def check_renderer_owner(case, owner, baseline=None):
    """Both Host generations report a positive handoff before entering a world."""
    log = console(case)
    owners = set(re.findall(r'HaikalatHost leaves world rendering to ([a-z0-9_]+)(?=\s|$)', log))
    owners.update(re.findall(r'Haikalat render hooks disabled because ([a-z0-9_]+) owns the renderer', log))
    activity = ('HaikalatHost owns renderLevel', 'HaikalatHost world frames=',
                'Haikalat world renderer active (', 'Haikalat terrain totals:', 'Haikalat post totals:')
    if owners != {owner} or any(marker in log for marker in activity):
        raise ValueError(f'Did not yield render ownership to {owner}')
    if baseline is not None and 'HaikalatHost leaves world rendering to ' in log:
        check_world_stages(baseline, case, fallback=True)
    print(f'Rendering owned by {owner} with Host hooks disabled')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('baseline', type=Path)
    parser.add_argument('candidate', type=Path)
    parser.add_argument('--exact', action='append', choices=READBACKS, default=[])
    parser.add_argument('--exact-all', action='store_true', help='Require all nine attachments at every checkpoint')
    parser.add_argument('--require-reference', action='store_true', help='Verify an independent, matching Host-free production launch')
    parser.add_argument('--resident', action='store_true', help='Verify MDI reuse and encoded byte accounting')
    parser.add_argument('--borrowed-vbo', action='store_true', help='Require VBO draws under arena pressure on all four layers')
    parser.add_argument('--section-updates', action='store_true', help='Check clean frames and empty rebuilds in both worlds')
    parser.add_argument('--section-scans', action='store_true', help='Require active cell and lighting filters in both worlds')
    parser.add_argument('--camera-step', action='store_true', help='Require stepped readbacks and actual offset-only draws')
    parser.add_argument('--early-flush', action='store_true', help='Require early flushes within the Cutout submission count')
    parser.add_argument('--drained', action='store_true', help='Require completion proof on world change and exit')
    parser.add_argument('--section-budget', type=int, help='Require async admission, deferred work and complete drain')
    parser.add_argument('--sampler-linked', action='append', default=[])
    parser.add_argument('--sampler-external', action='append', default=[])
    parser.add_argument('--resort', action='store_true', help='Require visible translucent index uploads after moving')
    parser.add_argument('--tripwire', action='store_true', help='Require identical empty, nonempty, reload and world switch Tripwire counts')
    parser.add_argument('--empty-tripwire', action='store_true', help='Also require the native empty Tripwire fast path')
    parser.add_argument('--shared-vbo', action='store_true', help='Require identical external Solid draws and changing uniforms')
    parser.add_argument('--virtual-storage', action='store_true', help='Check private allocations, VAO redirection and retirement')
    parser.add_argument('--relink', action='store_true', help='Verify fallback on a same-name link and recovery on reload')
    parser.add_argument('--post-boundary', action='store_true', help='Check both event and standalone blur routing and pixels')
    parser.add_argument('--post-translated', action='append', default=[])
    parser.add_argument('--post-external', action='append', default=[])
    parser.add_argument('--terrain-mode', choices=['direct', 'mdi', 'mdi-cull', 'external'])
    parser.add_argument('--world-renderer', action='store_true', help='Require an owned world and all five terrain stages at each checkpoint')
    parser.add_argument('--client-frame', choices=('host', 'native'), help='Check the frame owner, callbacks and exact back buffers')
    parser.add_argument('--edits', choices=['updates','partial'], help='Check visible terrain replacements')
    parser.add_argument('--packed', action='store_true', help='Require real compact uploads in every world')
    parser.add_argument('--object-rgb', type=int, choices=[0,1],
                        help='Require all eleven readbacks, exact depth and alpha. Set the RGB limit after objects.')
    parser.add_argument('--gallery', choices=('figures', 'displays'), help='Check Host object coverage and pose traces')
    parser.add_argument('--terrain-staging', action='store_true', help='Require balanced staged terrain copies')
    parser.add_argument('--gpu-particles', action='store_true', help='Check the particle instance stream')
    parser.add_argument('--gpu-weather', action='store_true', help='Check the precipitation instance stream')
    parser.add_argument('--vehicles', action='store_true', help='Verify Host vehicle model coverage')
    parser.add_argument('--actors', action='store_true', help='Verify biped joint hashes and ownership on the actors scene')
    parser.add_argument('--creatures', action='store_true', help='Verify creature poses and Host ownership')
    parser.add_argument('--gpu-faces', action='store_true', help='Require actual compute face dispatch and reuse')
    parser.add_argument('--gpu-models', action='store_true', help='Check resident geometry, poses and indirect commands')
    parser.add_argument('--double-buffer', action='store_true', help='Check frame slot use and retirement on shutdown')
    parser.add_argument('--adapter', choices=['missing', 'translated', 'physical'], help='Verify the two-site test fixture and coverage counts')
    parser.add_argument('--quiet-frame', choices=['merged', 'direct'], help='Require unobserved frames with zero or nonzero handoffs')
    parser.add_argument('--stock-world', action='store_true', help='Prove Host did not own or allocate the world renderer')
    parser.add_argument('--terrain-layer', action='append', choices=['solid', 'cutout_mipped', 'cutout', 'translucent'], default=[])
    parser.add_argument('--terrain-external', action='append', choices=['solid', 'cutout_mipped', 'cutout', 'translucent'], default=[])
    parser.add_argument('--renderer-owner', help='Require the Host to yield its render hooks to this mod in the candidate')
    parser.add_argument('--fewer-solid-vertices', action='store_true')
    parser.add_argument('--ordered-faces', action='store_true',
                        help='Require ordered filtering on both worlds and fewer Solid vertices at equal inputs')
    args = parser.parse_args()
    if args.exact_all and args.object_rgb:
        parser.error('--exact-all does not allow a nonzero RGB tolerance')
    require_stock_inputs = args.require_reference and check_reference(args.baseline, args.candidate)
    if args.client_frame:
        if not (args.require_reference and args.exact_all):
            parser.error('--client-frame requires --require-reference --exact-all')
        check_frame(args.baseline, args.candidate, args.client_frame)
    compare(args.baseline, args.candidate, READBACKS if args.exact_all else args.exact,
            args.fewer_solid_vertices or args.ordered_faces,
            require_stock_inputs=require_stock_inputs, object_rgb=args.object_rgb)
    if args.edits:
        check_edits(args.candidate, args.edits=='partial')
    if args.packed:
        check_packed(args.candidate)
    if args.gallery:
        if not args.require_reference or not args.exact_all or args.object_rgb != 0:
            parser.error('--gallery requires --require-reference --exact-all --object-rgb 0')
        check_gallery(args.baseline, args.candidate, args.gallery)
    if args.terrain_staging or args.gpu_particles or args.gpu_weather:
        check_transfers(args.candidate, args.terrain_staging, args.gpu_particles, args.gpu_weather)
    if args.vehicles:
        check_vehicles(args.baseline, args.candidate)
    if args.actors:
        check_actors(args.baseline, args.candidate)
    if args.creatures:
        check_actors(args.baseline, args.candidate, creatures=True)
    if args.gpu_faces or args.gpu_models:
        check_gpu_work(args.candidate, faces=args.gpu_faces, models=args.gpu_models)
    if args.double_buffer:
        check_slots(args.candidate)
    if args.adapter:
        check_adapter(args.candidate, args.adapter)
    if args.quiet_frame:
        if not (args.world_renderer and args.require_reference and args.exact_all):
            parser.error('--quiet-frame requires --world-renderer --require-reference --exact-all')
        check_quiet(args.baseline, args.candidate, args.quiet_frame)
    if args.resident or args.camera_step or args.early_flush:
        check_residency(args.candidate, args.camera_step, args.early_flush)
    if args.drained or args.section_budget is not None:
        check_retirement(args.candidate, args.section_budget)
    check_samplers(args.candidate, args.sampler_linked, args.sampler_external)
    if args.resort:
        check_resort(args.baseline, args.candidate)
    if args.tripwire or args.empty_tripwire:
        check_tripwire(args.baseline, args.candidate, args.empty_tripwire)
    if args.virtual_storage:
        if not (args.shared_vbo and args.require_reference and args.exact_all):
            parser.error('--virtual-storage requires --shared-vbo --require-reference --exact-all')
        check_virtual_storage(args.baseline, args.candidate)
        if not args.drained and args.section_budget is None:
            check_retirement(args.candidate, None)
    if args.shared_vbo:
        check_shared_vbo(args.baseline, args.candidate)
    if args.section_updates or args.section_scans:
        if not (args.world_renderer and args.require_reference and args.exact_all):
            parser.error('Section checks require --world-renderer --require-reference --exact-all')
        check_section_updates(args.candidate)
        if args.section_scans:
            check_section_scans(args.candidate)
    if args.borrowed_vbo:
        if not (args.shared_vbo and args.world_renderer and args.require_reference and args.exact_all):
            parser.error('--borrowed-vbo requires --shared-vbo --world-renderer --require-reference --exact-all')
        check_borrowed_vbo(args.candidate)
    if args.ordered_faces:
        if args.terrain_mode not in (None, 'mdi'):
            parser.error('--ordered-faces requires --terrain-mode mdi')
        check_ordered_faces(args.candidate)
    if args.post_boundary:
        if not args.require_reference:
            parser.error('--post-boundary requires --require-reference')
        check_post_boundary(args.baseline, args.candidate)
    if args.relink:
        if not (args.shared_vbo and args.ordered_faces and args.require_reference and args.exact_all):
            parser.error('--relink requires --shared-vbo --ordered-faces --require-reference --exact-all')
        check_relink(args.baseline, args.candidate)
    if args.stock_world:
        if args.world_renderer or not args.require_reference or not args.exact_all:
            parser.error('--stock-world requires --require-reference --exact-all and no --world-renderer')
        check_world_stages(args.baseline, args.candidate, fallback=True)
    if args.world_renderer:
        check_world_stages(args.baseline, args.candidate)
    check_terrain(args.candidate, 'mdi' if args.ordered_faces else args.terrain_mode)
    check_terrain_layers(args.candidate, args.terrain_layer, args.terrain_external)
    check_post(args.candidate, args.post_translated, args.post_external)
    if args.renderer_owner:
        check_renderer_owner(args.candidate, args.renderer_owner,
                             args.baseline if args.require_reference and not args.stock_world else None)


if __name__ == '__main__':
    main()
