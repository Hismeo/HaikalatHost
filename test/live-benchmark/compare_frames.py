"""Compare independent client runs, pairing JVMs by cycle and calibrating against A/A."""
import argparse
import csv
import json
import math
import re
from pathlib import Path
from statistics import fmean, median

from display_state import during
from run import INSIDE, OUTSIDE, inside_times, outside_times, percentile, route_steps, verify_installed
from section_timing import timing_rows


METRICS = ('fps', 'p50_ms', 'p95_ms', 'p99_ms')


def frame_metrics(intervals_ns):
    ms = [ns / 1e6 for ns in intervals_ns]
    return dict(fps=1e9 * len(ms) / sum(intervals_ns), p50_ms=percentile(ms, .5),
                p95_ms=percentile(ms, .95), p99_ms=percentile(ms, .99))


def frame_components(frame):
    render = int(frame['render_wall_ns'])
    level = int(frame['level_wall_ns'])
    status = frame['gpu_status']
    gpu = int(frame['gpu_timestamp_ns']) if frame['gpu_timestamp_ns'] else None
    if (min(render, level) < 0 or status not in ('AVAILABLE', 'SKIPPED', 'NOT_REQUESTED')
            or (status == 'AVAILABLE') != (gpu is not None) or gpu is not None and gpu < 0):
        raise ValueError('Invalid frame timing sample at ' + frame['frame'])
    return render, level, gpu, status != 'NOT_REQUESTED', *outside_times(frame), *inside_times(frame)


def breakdown(samples, intervals=None):
    values = {}
    metrics = [(0, 'render'), (1, 'level'), (2, 'gpu')]
    if samples and all(len(row) == 4 + len(OUTSIDE) + len(INSIDE) for row in samples):
        metrics.extend(enumerate(INSIDE, 4 + len(OUTSIDE)))
    for i, prefix in metrics:
        measured = [sample[i] / 1e6 for sample in samples if sample[i] is not None]
        if measured:
            for p in (50, 95, 99):
                values[f'{prefix}_p{p}'] = percentile(measured, p / 100)
    requested = sum(row[3] for row in samples)
    if requested:
        values['gpu_count'] = sum(row[2] is not None for row in samples)
        values['gpu_pct'] = 100 * values['gpu_count'] / requested
    if intervals is not None:
        if not intervals or len(intervals) != len(samples):
            raise ValueError('Expected one timing record per measured frame')
        # Rank whole frames once. Independent percentiles lose the association between a
        # long interval and the work done inside renderLevel during that particular frame.
        tail = sorted(range(len(intervals)), key=intervals.__getitem__, reverse=True)[:math.ceil(len(intervals)/100)]
        values['low1_fps'] = 1e9 / fmean(intervals[i] for i in tail)
        values['tail_lvl_ms'] = fmean(samples[i][1] for i in tail) / 1e6
        values['tail_out_ms'] = fmean(intervals[i]-samples[i][0] for i in tail) / 1e6
        worst = tail[0]
        values['worst_ms'] = intervals[worst] / 1e6
        values['worst_lvl_ms'] = samples[worst][1] / 1e6
        values['worst_out_ms'] = (intervals[worst]-samples[worst][0]) / 1e6
        if len(samples[worst]) > 4:
            for name, ns in zip(OUTSIDE + INSIDE, samples[worst][4:]):
                values['worst_' + name + '_ms'] = ns / 1e6
    return values


def verify_intervals(folder, rows, duration, components=None):
    intervals = {scene: [] for scene in rows}
    phases = []
    with (folder / 'frames.csv').open(newline='', encoding='utf8') as file:
        for number, frame in enumerate(csv.DictReader(file)):
            values = intervals[frame['phase']]
            if not phases or phases[-1] != frame['phase']:
                phases.append(frame['phase'])
            ns = int(frame['interval_ns'])
            # FrameSeries uses one continuous frame number across the client's phases.
            if int(frame['frame']) != number or ns <= 0:
                raise ValueError(f'Invalid frame sequence in {folder}')
            values.append(ns)
            if components is not None:
                components[frame['phase']].append(frame_components(frame))
    if phases != list(rows):
        raise ValueError(f'Unexpected phase sequence in {folder}')
    for scene, values in intervals.items():
        row = rows[scene]
        if not values or len(values) != int(row['frames']):
            raise ValueError(f'Missing samples in {folder} {scene}')
        if scene != 'traverse' and sum(values) < duration * 1e9:
            raise ValueError(f'Short measurement in {folder} {scene}')
        if any(not math.isclose(value, float(row[key])) for key, value in frame_metrics(values).items()):
            raise ValueError(f'Summary disagrees with measured intervals in {folder} {scene}')
    return intervals


def travel_samples(folder, route, intervals, source, components=None):
    """Rank only motion, then time to a complete view. A slow client can spend longer at rest."""
    def motion(first, last):
        row = dict(case=source['case'], display=source['display'], **frame_metrics(intervals[first:last]))
        if components is not None:
            if len(components) != len(intervals):
                raise ValueError('Timing and travel frames disagree')
            row.update(breakdown(components[first:last], intervals[first:last]))
        return row

    samples = None
    if route.get('step_samples'):
        samples = route_steps(folder, route['steps'] * route['legs'], intervals)
    elif (folder / 'checks.csv').exists():
        # Before per-step telemetry, only the one-second checks were available.
        with (folder / 'checks.csv').open(newline='', encoding='utf8') as file:
            samples = list(csv.DictReader(file))
    if route['legs'] == 1:
        if not route.get('step_samples'):
            raise ValueError('A single route leg requires the per-step probe or a new run with --travel-legs 2')
        elapsed = 0
        for i, ns in enumerate(intervals, 1):
            elapsed += ns
            if elapsed == int(samples[-1]['elapsed_ns']):
                return {'leg 1 east': {**motion(0, i), **load_metrics(samples)}}
        raise ValueError('Missing final route step')
    with (folder / 'route-legs.csv').open(newline='', encoding='utf8') as file:
        legs = list(csv.DictReader(file))
    if not legs or len(legs) != route['legs']:
        raise ValueError(f'Incomplete route in {folder}')
    timing = timing_rows(folder, route['steps'], route['legs']) if route.get('section_timing') else None
    result = {}
    cursor = elapsed = 0
    for number, leg in enumerate(legs, 1):
        destination = 'east' if number % 2 else 'origin'
        arrival = int(leg['arrived_elapsed_ns'])
        ready = int(leg['stable_elapsed_ns'])
        finish = int(leg['settled_elapsed_ns'])
        if (int(leg['leg']) != number or leg['endpoint'] != destination
                or int(leg['rendered_step']) != number * route['steps']
                or not elapsed < arrival <= ready <= finish - 3_000_000_000
                or int(leg['ready_checks']) < 4 or int(leg['rendered_sections']) <= 0
                or min(int(leg[key]) for key in ('client_chunk_loads', 'client_chunk_unloads', 'loaded_chunks')) <= 0):
            raise ValueError(f'Invalid route leg {number} in {folder}')
        start = elapsed
        first = cursor
        for boundary in (arrival, ready, finish):
            while cursor < len(intervals) and elapsed < boundary:
                elapsed += intervals[cursor]
                cursor += 1
            if elapsed != boundary:
                raise ValueError(f'Route boundary is not a measured frame in {folder}')
            if boundary == arrival:
                last = cursor
        row = motion(first, last)
        row.update(ready_s=(ready - start) / 1e9, stream_s=(ready - arrival) / 1e9)
        if 'first_ready_elapsed_ns' in leg:
            first = int(leg['first_ready_elapsed_ns'])
            if not arrival <= first <= ready:
                raise ValueError(f'Invalid first ready observation in {folder}')
            row.update(first_wait_s=(first - arrival) / 1e9, restarts=int(leg['hold_restarts']))
        if timing:
            row['timing'] = timing[number - 1]
        if samples is not None:
            if route.get('step_samples'):
                steps = route['steps']
                active = samples[(number - 1) * steps:number * steps]
                if int(active[0]['elapsed_ns']) <= start or int(active[-1]['elapsed_ns']) != arrival:
                    raise ValueError(f'Misaligned step and endpoint samples in {folder}')
            else:
                active = [s for s in samples if start < int(s['elapsed_ns']) <= arrival
                          and int(s['route_step']) > (number - 1) * route['steps']]
            if active:
                row.update(load_metrics(active))
        result[f'leg {number} {destination}'] = row
    if cursor != len(intervals):
        raise ValueError(f'Extra route frames in {folder}')
    return result


def load_metrics(samples):
    sections = [int(s['rendered_sections']) for s in samples]
    return dict(sections_avg=fmean(sections), sections_min=min(sections),
                chunks_avg=fmean(int(s['loaded_chunks']) for s in samples),
                ready_pct=100 * fmean(s['upload_queue_empty'] == 'true' for s in samples))


def matched_cycles(cycles, display, target):
    """Use the first complete cycles from each order, across all clients and phases."""
    counts = [0, 0]
    chosen = []
    for number, cycle in sorted(cycles.items()):
        order = (number - 1) % 2
        states = {r['display'] for variants in cycle.values() for r in variants.values()}
        if states == {display} and counts[order] < target:
            counts[order] += 1
            chosen.append(cycle)
    if display not in ('on', 'off', 'dim') or min(counts) != target:
        raise ValueError('Display events do not support the requested balanced orders')
    return chosen


def load(folder, names, noise, details=False):
    manifest = json.loads((folder / 'manifest.json').read_text(encoding='utf8'))
    if manifest.get('retention') == 'summary':
        raise ValueError('This run kept summaries only. Offline comparison requires run.py --keep-evidence')
    # Old captures and instrumented clients must not be mixed with full-frame measurements.
    if (any(manifest.get(k) for k in ('verify_semantics', 'jfr', 'terrain_timing', 'geometry_inventory'))
            or any(k.startswith('capture_') and v for k, v in manifest.items())):
        raise ValueError('Use separate non-profiled runs for frame comparisons')
    matched = manifest.get('matched_display')
    if matched:
        # Even a change in an unselected control invalidates the entire cycle.
        names = names.union(run['name'] for run in manifest['runs'])
    rows = {}
    with (folder / 'summary.csv').open(newline='', encoding='utf8') as file:
        for row in csv.DictReader(file):
            scenes = rows.setdefault(row['case'], {})
            if row['scene'] in scenes:
                raise ValueError('Duplicate scene in ' + row['case'])
            scenes[row['scene']] = row
    cycles, configurations, platforms = {}, {}, {}
    sidecar = folder / 'display-events.json'
    observed = json.loads(sidecar.read_text(encoding='utf8')) if sidecar.exists() else []
    for run in manifest['runs']:
        name = run['name']
        if name not in names or run['status'] == 'INVALID_FOCUS':
            continue
        cycle = cycles.setdefault(run['cycle'], {})
        if run['status'] != 'PASS' or name in cycle:
            raise ValueError('Incomplete or duplicate client ' + run['case'])
        verify_installed(folder / run['case'], manifest, run)
        addons = sorted((a['id'], a['sha256']) for a in run['addons'])
        libraries = tuple(a['sha256'] for a in run.get('libraries', []))
        config = (run['type'], run.get('sha256'), run.get('config_sha256'), run.get('sodium_settings'),
                  run.get('sync_debug', False), run['host_properties'],
                  run.get('pack_sha256'), addons, libraries)
        if configurations.setdefault(name, config) != config:
            raise ValueError('Configuration changed for ' + name)
        samples = rows[run['case']]
        if list(samples) != manifest['phases']:
            raise ValueError('Incomplete phases in ' + run['case'])
        events = run.get('display_events', observed)
        if events:
            raw = (folder / run['case'] / 'result.properties').read_text(encoding='utf8')
            times = dict(line.split('=', 1) for line in raw.splitlines() if '_epoch_ms=' in line)
        for scene, row in samples.items():
            if manifest.get('require_gl46') and (row.get('gl46') != 'true'
                    or run['type'] == 'sodium' and (not row.get('sodium_version') or not run.get('sodium_settings'))):
                raise ValueError('Missing renderer evidence in ' + run['case'])
            if manifest.get('no_error_context') and row.get('gl_no_error') != 'true':
                raise ValueError('Missing no-error context in ' + run['case'])
            platform = tuple(row[k] for k in ('graphics', 'clouds', 'gpu', 'gl', 'java', 'camera', 'fixture'))
            if row['variant'] != name or platforms.setdefault(scene, platform) != platform:
                raise ValueError('Incompatible client or scene in ' + run['case'])
            if (float(row['warmup_seconds']) < manifest['warmup_s']
                    or int(row['warmup_frames']) < manifest['warmup_min_frames']
                    or manifest['focused'] and row['all_checkpoints_focused'] != 'True'):
                raise ValueError('Invalid warmup or focus in ' + run['case'])
            display = during(events, int(times[scene + '.warmup_start_epoch_ms']),
                             int(times[scene + '.end_epoch_ms'])) if events else 'unknown'
            if row.get('display', display) != display:
                raise ValueError('Display state changed in report for ' + run['case'])
            row['display'] = display
        case = folder / run['case']
        components = {scene: [] for scene in samples} if details else None
        intervals = verify_intervals(case, samples, manifest['phase_s'], components)
        if 'traverse' in intervals:
            samples = travel_samples(case, manifest['traverse'], intervals['traverse'], samples['traverse'],
                                     components['traverse'] if details else None)
        elif details:
            for scene, row in samples.items():
                row.update(breakdown(components[scene], intervals[scene]))
        cycle[name] = samples
    expected = manifest.get('repeats', len(cycles))
    if not cycles or set(cycles) != set(range(1, expected + 1)) or any(set(c) != names for c in cycles.values()):
        raise ValueError('Each cycle must include each requested client exactly once')
    if noise and (noise[0] == noise[1] or configurations[noise[0]] != configurations[noise[1]]):
        raise ValueError('A/A requires two distinct labels with identical artifacts and settings')
    if matched:
        return manifest, matched_cycles(cycles, matched, manifest['matched_orders'])
    return manifest, list(cycles.values())


def contrast(cycles, scene, key, pair):
    a, b = pair
    # A slow run can occur on either side. Log ratios keep A/A symmetric under reversal.
    return [(list(c).index(a) < list(c).index(b),
             math.log(float(c[b][scene][key]) / float(c[a][scene][key]))) for c in cycles]


def classify(cycles, scene, key, pair, noise, eligible):
    samples = contrast(cycles, scene, key, pair)
    groups = [[v for order, v in samples if order == polarity] for polarity in (True, False)]
    baseline = contrast(cycles, scene, key, noise) if noise else []
    band = percentile([abs(v) for _, v in baseline], .75) if baseline else None
    change = median(v for _, v in samples)
    outcome = 'EXPLORATORY'
    if eligible and baseline and min(map(len, groups)) >= 3 and all(
            sum(order == polarity for order, _ in baseline) >= 3 for polarity in (True, False)):
        sign = 1 if key == 'fps' else -1
        effects = [sign * median(group) for group in groups]
        outcome = 'GAIN' if min(effects) > band else 'REGRESSION' if max(effects) < -band else 'INCONCLUSIVE'
    return change, band, groups, outcome


def require_revisits(folder, cycles, name):
    counts = []
    for cycle in cycles:
        case = next(iter(cycle[name].values()))['case']
        log = (folder / case / 'console.log').read_text(encoding='utf8', errors='replace')
        hits = re.findall(r'Haikalat visibility checks: revisited=(\d+) active=(true|false)', log)
        if len(hits) != 1 or hits[0][1] != 'true' or int(hits[0][0]) == 0:
            raise ValueError(f'No active occlusion revisits in {case}. Check the route, compatibility and terrainStats.')
        counts.append(int(hits[0][0]))
    print(f'{name} occlusion revisits per run including warmup', *counts)


def compare(folder, pair, noise, details=False, check_revisits=False):
    if pair[0] == pair[1]:
        raise ValueError('Select different labels for the two clients')
    manifest, cycles = load(folder, set(pair).union(noise or ()), noise, details)
    if check_revisits:
        if not manifest.get('traverse'):
            raise ValueError('Occlusion checks require a traversal')
        require_revisits(folder, cycles, pair[1])
    if manifest.get('matched_orders') and not manifest.get('matched_display'):
        print('Insufficient complete display orders at the repeat limit. Exploratory only.')
    mode = 'hidden' if manifest['hidden'] else 'focused' if manifest['focused'] else 'focus unchecked'
    print(f'{pair[0]} -> {pair[1]} | {len(cycles)} paired cycles | {mode}')
    if noise:
        print(f'A/A {noise[0]} vs {noise[1]} | noise = P75 absolute log ratio, shown as upper %')
    if details:
        print('Render wall time includes preparation, the world interval and subsequent draws. GPU timestamps overlap CPU work.')
        print('1% low uses the mean duration of the slowest 1% of whole frames. '
              'tail_lvl and tail_out measure renderLevel and time outside rendering on those frames.')
    regression = False
    if manifest.get('traverse'):
        print('Per leg: FPS and frame times during travel only.')
        if manifest['traverse']['legs'] > 1:
            print('ready_s includes travel and streaming, excluding the 3 s stability check. '
                  'stream_s includes any restarted holds. first_wait_s is the first full-view ready sample after arrival.')
        where = 'first frame at every step' if manifest['traverse'].get('step_samples') else 'one-second motion checks'
        print(f'Load at {where}. ready_pct = reported queue readiness. Compare visible counts only within the same renderer.')
        if manifest['traverse'].get('section_timing'):
            print('Motion counts pool all non-endpoint steps. set<=200 requires idle after the last membership change. '
                  'last_set_ms is the median endpoint membership time.')
    for scene in cycles[0][pair[0]]:
        by_display = {}
        for cycle in cycles:
            states = {rows[scene]['display'] for rows in cycle.values()}
            if 'mixed' in states or len(states) > 1:
                print('Excluded display transition:', *(rows[scene]['case'] for rows in cycle.values()))
                continue
            by_display.setdefault(states.pop(), []).append(cycle)
        if not by_display:
            raise ValueError(f'No matched display states for {scene}')
        for display, subset in by_display.items():
            print(f'{scene} | display {display} | {len(subset)} cycles')
            eligible = display in ('on', 'off', 'dim') and not manifest['short_warmup']
            if manifest.get('matched_orders') and not manifest.get('matched_display'):
                eligible = False
            if manifest.get('traverse') and manifest['traverse']['legs'] == 1:
                eligible = False  # no full-view stability checkpoint
            if report(subset, scene, pair, noise, eligible):
                regression = True
    return regression


def report(cycles, scene, pair, noise, eligible):
    print(f'{"metric":12} {"median A":>10} {"median B":>10} {"paired":>9} {"AB":>9} {"BA":>9} {"noise":>9}')
    outcomes = {}
    route = 'ready_s' in cycles[0][pair[0]][scene]
    for key in METRICS + (('ready_s',) if route else ()):
        change, band, groups, outcome = classify(cycles, scene, key, pair, noise, eligible)
        outcomes[key] = outcome
        values = [median(float(c[name][scene][key]) for c in cycles) for name in pair]
        deltas = [f'{math.expm1(median(g)):+.2%}' if g else '-' for g in groups]
        limit = f'{math.expm1(band):.2%}' if band is not None else '-'
        print(f'{key:12} {values[0]:10.4f} {values[1]:10.4f} {math.expm1(change):+9.2%} '
              f'{deltas[0]:>9} {deltas[1]:>9} {limit:>9}  {outcome}')
    if route:
        # A client can already be ready at arrival. Zero durations cannot be log ratios.
        values = [median(c[name][scene]['stream_s'] for c in cycles) for name in pair]
        print(f'{"stream_s":12} {values[0]:10.4f} {values[1]:10.4f}')
        if all('first_wait_s' in c[name][scene] for c in cycles for name in pair):
            for metric in ('first_wait_s', 'restarts'):
                values = [median(c[name][scene][metric] for c in cycles) for name in pair]
                print(f'{metric:12} {values[0]:10.4f} {values[1]:10.4f}')
    if 'timing' in cycles[0][pair[0]][scene]:
        groups = [[c[name][scene]['timing'] for c in cycles] for name in pair]
        values = [median(row['last_set_ms'] for row in rows) for rows in groups]
        print(f'{"last_set_ms":12} {values[0]:10.2f} {values[1]:10.2f}')
        if groups[0][0]['moving_steps']:
            for label, key in (('observed', 'observed_idle'), ('idle<=150', 'idle_by_150ms'),
                               ('idle<=200', 'idle_by_200ms'), ('set<=200', 'final_set_by_200ms')):
                counts = [f"{sum(r[key] for r in rows)}/{sum(r['moving_steps'] for r in rows)}" for rows in groups]
                print(f'{label:12} {counts[0]:>10} {counts[1]:>10}')
    if all('sections_avg' in c[name][scene] for c in cycles for name in pair):
        for key in ('sections_avg', 'sections_min', 'chunks_avg', 'ready_pct'):
            values = [median(c[name][scene][key] for c in cycles) for name in pair]
            print(f'{key:12} {values[0]:10.2f} {values[1]:10.2f}')
    if 'render_p50' in cycles[0][pair[0]][scene]:
        fields = [f'{prefix}_p{p}' for prefix in ('render', 'level', 'gpu', *INSIDE) for p in (50, 95, 99)]
        fields.extend(['gpu_count', 'gpu_pct', 'low1_fps', 'tail_lvl_ms', 'tail_out_ms',
                       'worst_ms', 'worst_lvl_ms', 'worst_out_ms'])
        for key in fields + ['worst_' + name + '_ms' for name in OUTSIDE + INSIDE]:
            if all(key in c[name][scene] for c in cycles for name in pair):
                values = [median(c[name][scene][key] for c in cycles) for name in pair]
                print(f'{key:12} {values[0]:10.4f} {values[1]:10.4f}')
    if outcomes.get('ready_s') == 'REGRESSION':
        print('STOP: repeated increase in full-view latency beyond A/A noise')
        return True
    if 'REGRESSION' in (outcomes['p95_ms'], outcomes['p99_ms']):
        print('STOP: repeated tail regression beyond A/A noise')
        return True
    return False


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder', type=Path)
    parser.add_argument('before')
    parser.add_argument('after')
    parser.add_argument('--noise', nargs=2, metavar=('A', 'A_COPY'), help='Identical controls in the same cycles')
    parser.add_argument('--breakdown', action='store_true', help='Add wall and GPU percentiles for the same measured frames')
    parser.add_argument('--require-revisits', action='store_true',
                        help='Require the after build to have revisited occlusion nodes on every run')
    args = parser.parse_args()
    try:
        if compare(args.folder, (args.before, args.after), args.noise, args.breakdown, args.require_revisits):
            raise SystemExit(1)
    except (KeyError, ValueError, OSError) as error:
        parser.error(str(error))
