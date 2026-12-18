"""Export compact per-run evidence from balanced comparisons, without original paths or launch arguments."""
import argparse
import csv
from hashlib import sha256
import json
from itertools import combinations
from math import expm1
from statistics import median
from pathlib import Path
from zipfile import ZipFile

from compare_frames import METRICS, classify, load
from run import INSIDE, OUTSIDE
from section_timing import phase_rows
from compare_semantics import world_counts


FRAME = ('fps', 'p50_ms', 'p95_ms', 'p99_ms', 'low1_fps', 'tail_lvl_ms', 'tail_out_ms',
         'worst_ms', 'worst_lvl_ms', 'worst_out_ms',
         *('worst_' + name + '_ms' for name in OUTSIDE + INSIDE),
         *(name + '_p' + str(p) + '_ms' for name in INSIDE for p in (50, 95, 99)),
         'level_p50_ms', 'level_p95_ms', 'level_p99_ms',
         'gpu_p50_ms', 'gpu_p95_ms', 'gpu_pct', 'render_thread_cpu_ms', 'render_thread_allocated_bytes',
         'ready_s', 'stream_s')
MOVEMENT = ('moving_steps', 'observed_idle', 'idle_by_150ms', 'idle_by_200ms', 'final_set_by_200ms',
            'moving_idle_p50_ms', 'after_load_idle_p50_ms', 'last_chunk_ms', 'last_set_ms', 'first_idle_ms')
TERRAIN = ('vStorage', 'vLive', 'iStorage', 'iLive', 'vertexUploadBytes', 'vertexWrites',
           'indexUploadBytes', 'indexWrites', 'submissions', 'callbacks', 'worldHandoffs')


# Whole-world totals include warmup and teardown. Keep them separate from
# the timed phases, including when one process recreates a world.
WORLD = (
    'frames', 'events', 'submits', 'handoffs', 'externalDraws', 'translated',
    'uploads', 'sameFrameMeshes', 'discarded', 'lightRegions', 'lightRows',
    'extraAdmissions', 'earlyAir', 'earlyConnectivity', 'handoffBytes',
    'transferCopies', 'transferBytes', 'transferFallbackBytes', 'transferPeak',
    'transferBusy', 'transferIssued', 'transferComplete', 'vertexUploadBytes',
    'indexUploadBytes', 'tableRemaps', 'retainedTableRows', 'splitTableTransfers',
    'tablePatches', 'tableRebuilds', 'tableBytes', 'facePatchUpdates',
    'faceRemapUpdates', 'faceRows', 'faceSkippedRows', 'faceReuses',
    'particleGroups', 'particleInstances', 'particleBytes',
    'weatherGroups', 'weatherInstances', 'weatherBytes',
    'modelInstances', 'modelGroups', 'atlasInstances', 'unlitInstances',
    'slotIssued', 'slotComplete', 'slotWaits', 'slotWaitNs', 'slotTimeouts', 'slotSpills',
)


def lifetime(case):
    for ordinal, counters in enumerate(world_counts(case), 1):
        for issued, complete in [('slotIssued', 'slotComplete'), ('transferIssued', 'transferComplete')]:
            if counters.get(issued) != counters.get(complete):
                raise ValueError(f'Unbalanced {issued} in {case} world {ordinal}')
        if counters.get('sameFrameMeshes', 0) > counters.get('uploads', 0):
            raise ValueError(f'Invalid mesh publication count in {case}')
        # Do not turn an absent metric in an older comparison JAR into a measured zero.
        yield dict(world=ordinal, **{field: counters.get(field, '') for field in WORLD})


def checksum(value):
    return sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode('utf8')).hexdigest()


def probe_hash(case):
    with ZipFile(case / 'mods' / 'hostperf.jar') as z:
        return checksum({name: sha256(z.read(name)).hexdigest() for name in z.namelist()})


def work_samples(props):
    for field in sorted(props):
        if not field.endswith('.host.frames'):
            continue
        phase = field.removesuffix('.host.frames')
        row = {name: int(props[f'{phase}.host.{name}'])
               for name in ('frames','callbacks','handoffs','submissions')}
        if (row['frames'] <= 0 or row['callbacks'] != row['frames'] * 10
                or row['submissions'] <= 0 or not 0 <= row['handoffs'] <= row['callbacks']):
            raise ValueError(f'Invalid world counters for {phase}: {row}')
        yield dict(phase=phase, **row)


def phase_cost(phase, count, props, work):
    """Total render-thread cost for the sampled phase. Traversal includes endpoint waits."""
    counts = next((item for item in work if item['phase'] == phase), {})
    if count <= 0 or counts.get('frames', count) != count:
        raise ValueError(f'Host and observed frames disagree for {phase}')
    def total(name):
        value = int(props.get(f'{phase}.thread_{name}', -1))
        return value if value >= 0 else ''
    return dict(phase=phase, frames=count, cpu_ns=total('cpu_ns'), allocated_bytes=total('allocated_bytes'),
                **{name: counts.get(name, '') for name in ('callbacks','handoffs','submissions')})


def owner(case, kind, props, work):
    if kind == 'vanilla':
        return 'vanilla'
    if kind == 'sodium':
        return 'sodium' if int(props.get('sodium.visible', 0)) > 0 else 'unconfirmed'
    log = case / 'logs' / 'latest.log'
    text = log.read_text('utf8', errors='replace') if log.is_file() else ''
    if work and 'HaikalatHost owns renderLevel' in text:
        return 'reremake'
    if 'Haikalat world renderer active (graphics=' in text:
        return 'remake'
    return 'unconfirmed'


def contrasts(series, manifest, cycles, noise):
    """Keep the same two-order and A/A decision rule as the interactive comparison."""
    variants = [r['name'] for r in manifest['runs'] if r['cycle'] == 1 and r['status'] == 'PASS']
    usable = (not manifest['short_warmup'] and manifest['matched_display'] in ('off','dim','on')
              and (manifest.get('traverse') or {}).get('legs') != 1)
    for left,right in combinations((n for n in variants if n != noise[1]),2):
        for scene in cycles[0][left]:
            for metric in METRICS:
                effect,band,groups,outcome = classify(cycles,scene,metric,(left,right),noise,usable)
                def percent(value):
                    return round(100 * expm1(value),5)
                yield dict(series=series,scene=scene,before=left,after=right,metric=metric,
                           pairs=len(cycles),change_pct=percent(effect),
                           ab_pct=percent(median(groups[0])),ba_pct=percent(median(groups[1])),
                           noise_pct=percent(band),outcome=outcome)


def summarize(folder, output, strict=False, noise=None):
    """load() independently checks the intervals, jars, phases and display state of each cycle."""
    manifest, cycles = load(folder, set(), noise, details=True)
    if not manifest.get('matched_display'):
        raise ValueError(f'No balanced display orders in {folder}')
    if noise:
        output['pairs'].extend(contrasts(folder.name, manifest, cycles, noise))
    args = manifest['command']
    cases = {r['case']: r for r in manifest['runs'] if r['status'] == 'PASS'}
    with (folder / 'summary.csv').open(encoding='utf8', newline='') as stream:
        totals = {(r['case'], r['scene']): int(r['frames']) for r in csv.DictReader(stream)}
    mode = manifest.get('traverse') or {}
    world = checksum(manifest['world_sha256'])
    for cycle in cycles:
        for index, (name, rows) in enumerate(cycle.items(), 1):
            case = folder / next(iter(rows.values()))['case']
            run = cases[case.name]
            key = dict(series=folder.name, case=case.name)
            props = dict(x.split('=', 1) for x in (case / 'result.properties').read_text('utf8').splitlines()
                         if '=' in x and not x.startswith(('#', '!')))
            work = list(work_samples(props))
            active = owner(case, run['type'], props, work)
            if strict and active == 'unconfirmed':
                raise ValueError(f'No active renderer evidence in {case}')
            if active == 'reremake' and {r['phase'] for r in work} != set(manifest['phases']):
                raise ValueError(f'Incomplete Host phase evidence in {case}')
            if active == 'reremake' and '-Dhaikalathost.diagnostics=true' in run['host_properties']:
                output['worlds'].extend(dict(**key, **sample) for sample in lifetime(case))
            for phase in manifest['phases']:
                cost = phase_cost(phase, totals[case.name, phase], props, work)
                output['work'].append(dict(**key, **cost))
            output['inputs'].append(dict(**key, order=index, variant=name, renderer=run['type'], owner=active,
                frame_owner=props.get('frame.owner',''),
                gpu=props.get('gpu',''), java=props.get('java',''), minecraft=manifest['minecraft'],
                neoforge=manifest['neoforge'], sodium=props.get('sodium.version',''),
                scenario=manifest['fixture'], display=manifest['matched_display'], warmup_s=manifest['warmup_s'],
                workers=next((int(p.split('=', 1)[1]) for p in run['host_properties']
                              if p.startswith('-Dhaikalathost.workers=')), ''),
                measurement_s=manifest['phase_s'], section_timing=mode.get('section_timing', False),
                **{opt: args[args.index('--'+opt)+1] if '--'+opt in args else ''
                   for opt in ('width', 'height', 'distance', 'graphics')},
                world_sha256=world, probe_sha256=probe_hash(case), jar_sha256=run.get('sha256',''),
                libraries=' '.join(a['sha256'] for a in run.get('libraries', [])),
                features=' '.join(p.removeprefix('-Dhaikalathost.') for p in run['host_properties']
                                  if p.startswith('-Dhaikalathost.') and p.endswith('=true'))))
            for scene, row in rows.items():
                data = {**row, **(row.get('timing') or {})}
                for field in ('level_p50','level_p95','level_p99','gpu_p50','gpu_p95',
                              *(f'{name}_p{p}' for name in INSIDE for p in (50,95,99))):
                    if field in row:
                        data[field + '_ms'] = row[field]
                output['frames'].append(dict(**key, scene=scene,
                    **{k: round(float(data[k]), 5) if data.get(k) is not None and data[k]!='' else ''
                       for k in FRAME+MOVEMENT}))
            if mode.get('section_timing'):
                for row in phase_rows(props, mode['legs']):
                    output['phases'].append(dict(**key, **row))
                for leg in range(1, mode['legs'] + 1):
                    prefix = f'traverse.mesh.leg{leg}.'
                    if prefix + 'allocatedBytes' in props:
                        output['workers'].append(dict(**key, leg=leg, workers=int(props[prefix + 'workers']),
                            allocated_bytes=int(props[prefix + 'allocatedBytes']),
                            cpu_ns=int(props[prefix + 'cpuNs']) if prefix + 'cpuNs' in props else ''))
            storage = case / 'terrain-storage.csv'
            if storage.exists():
                with storage.open(encoding='utf8', newline='') as stream:
                    samples = [s for s in csv.DictReader(stream) if s.get('worldStorage')=='1']
                if samples:
                    output['terrain'].append(dict(**key, samples=len(samples),
                        **{k: max(int(s[k]) for s in samples) for k in TERRAIN}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('series', nargs='+', type=Path)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--require-owners', action='store_true', help='Require active renderer evidence')
    parser.add_argument('--noise', nargs=2, metavar=('A','A_COPY'), help='Export paired comparisons against A/A noise')
    args = parser.parse_args()
    if len({p.name for p in args.series}) != len(args.series):
        parser.error('Use unique series names')
    output = {k: [] for k in ('inputs','frames','phases','terrain','workers','work','worlds','pairs')}
    for folder in args.series:
        summarize(folder, output, args.require_owners, args.noise)
    args.out.mkdir(parents=True, exist_ok=False)
    for name, rows in output.items():
        if rows:
            with (args.out / f'{name}.csv').open('x', encoding='utf8', newline='') as stream:
                writer = csv.DictWriter(stream, fieldnames=list(rows[0]), lineterminator='\n')
                writer.writeheader()
                writer.writerows(rows)
            print(name, len(rows))


if __name__ == '__main__':
    main()
