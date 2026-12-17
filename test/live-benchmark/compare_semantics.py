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
                                              'rejected_close')}
        # Independent probe builds have different ZIP timestamps. Compare the actual
        # installed bytecode and configuration, not just the requested command line.
        expected = {'hostperf.jar': manifest['hostperf_sha256']}
        for entry in [run, *run['addons']]:
            if entry.get('jar'):
                expected[Path(entry['jar']).name] = entry['sha256']
        installed = {jar.name: hashlib.sha256(jar.read_bytes()).hexdigest() for jar in (case / 'mods').glob('*.jar')}
        if expected != installed:
            raise ValueError(f'Changed, missing or unexpected mod in {case}')
        probe = case / 'mods' / 'hostperf.jar'
        with ZipFile(probe) as archive:
            state['probe'] = {name: hashlib.sha256(archive.read(name)).digest() for name in archive.namelist()}
        state['pack'] = run.get('pack_sha256')
        pack = case / 'resourcepacks/fixture.zip'
        if state['pack'] != (hashlib.sha256(pack.read_bytes()).hexdigest() if pack.exists() else None):
            raise ValueError(f'Changed or mismatched fixture pack in {case}')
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


def compare(baseline, candidate, required, vertices_must_drop, *, require_stock_inputs=False):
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
        for kind, suffix in READBACKS.items():
            filename = checkpoint + suffix
            original, updated = readback(baseline, filename), readback(candidate, filename)
            if kind not in required and kind not in PRIMARY_READBACKS and not (original.is_file() and updated.is_file()):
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
    if failures:
        raise ValueError(f'Readback differs in exact checks: {", ".join(failures)}')
    if vertices_must_drop and not reduced_vertices:
        raise ValueError('Did not observe a reduction in submitted Solid vertices at equal camera and section inputs')


def check_world_stages(baseline, candidate):
    # 1 = world active, 2 = world terrain call. AFTER_LEVEL belongs to GameRenderer.
    expected = (1, 3, 3, 3, 1, 1, 3, 3, 1, 1, 0)
    for case, masks in ((baseline, (0,) * len(expected)), (candidate, expected)):
        found = re.findall(r'HOSTPERF WORLD_STAGE (\S+) (\d+) (\d+)', console(case))
        wanted = [(name, str(index), str(mask)) for name in CHECKPOINTS for index, mask in enumerate(masks, 1)]
        if found != wanted:
            raise ValueError(f'Unexpected world or layer owner, stage order or missing checkpoint in {case}')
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
    first = None
    for scope, draws in (('event', 0), ('standalone', 1)):
        matches = re.findall(rf'HOSTPERF BLUR begin {scope}(.*?)HOSTPERF BLUR end {scope}', log, re.S)
        if len(matches) != 1 or re.findall(r'Haikalat post totals: program=box_blur translated_draws=(\d+)',
                                           matches[0]) != [str(draws)] * 6:
            raise ValueError(f'Expected six box_blur passes with {draws} translated draws each in {scope}')
        for case in (baseline, candidate):
            image = pixels(readback(case, f'post-{scope}.rgba'), 32 * 32)
            if len(image) != 32 * 32 * 4 or len(set(image[::4])) < 3 or (first is not None and first != image):
                raise ValueError(f'Invalid or different blur result in {case} ({scope})')
            first = image
    print('Identical six-pass blur: external during AFTER_LEVEL, translated outside dispatch')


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
    parser.add_argument('--terrain-layer', action='append', choices=['solid', 'cutout_mipped', 'cutout', 'translucent'], default=[])
    parser.add_argument('--terrain-external', action='append', choices=['solid', 'cutout_mipped', 'cutout', 'translucent'], default=[])
    parser.add_argument('--renderer-owner', help='Require the Host to yield its render hooks to this mod in the candidate')
    parser.add_argument('--fewer-solid-vertices', action='store_true')
    parser.add_argument('--ordered-faces', action='store_true',
                        help='Require ordered filtering on both worlds and fewer Solid vertices at equal inputs')
    args = parser.parse_args()
    require_stock_inputs = args.require_reference and check_reference(args.baseline, args.candidate)
    compare(args.baseline, args.candidate, READBACKS if args.exact_all else args.exact,
            args.fewer_solid_vertices or args.ordered_faces,
            require_stock_inputs=require_stock_inputs)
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
    if args.world_renderer:
        check_world_stages(args.baseline, args.candidate)
    check_terrain(args.candidate, 'mdi' if args.ordered_faces else args.terrain_mode)
    check_terrain_layers(args.candidate, args.terrain_layer, args.terrain_external)
    check_post(args.candidate, args.post_translated, args.post_external)
    if args.renderer_owner:
        log = console(args.candidate)
        if (f'Haikalat render hooks disabled because {args.renderer_owner} owns the renderer' not in log
                or 'Haikalat terrain totals:' in log or 'Haikalat post totals:' in log):
            raise ValueError(f'Did not yield render ownership to {args.renderer_owner}')
        print(f'Rendering owned by {args.renderer_owner}; Host hooks disabled')


if __name__ == '__main__':
    main()
