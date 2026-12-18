"""Summarize visible mesh membership separately from chunk receipt and dispatcher readiness."""
import csv
from collections import defaultdict
from statistics import median


def read_rows(path):
    with path.open(encoding='utf8', newline='') as stream:
        yield from csv.DictReader(stream)


def idle_window(samples, builders, full_view, *, final_set=False):
    changes = ('chunks', 'loads', 'unloads')
    full = max((i for i in range(1, len(samples))
                if any(samples[i][k] != samples[i - 1][k] for k in changes)), default=0)
    # isQueueEmpty can be true while workers still own builder packs. A late graph
    # update can still add terrain even after all the packs have been returned.
    start = full
    if final_set:
        start = max((i for i in range(full, len(samples)) if samples[i]['added'] or samples[i]['removed']),
                    default=full)
    idle = next((i for i in range(start, len(samples)) if samples[i]['reported_ready']
                 and samples[i]['chunks'] == full_view and samples[i]['free'] == builders
                 and not any(samples[i][k] for k in ('queued', 'uploads', 'dirty', 'uncompiled'))), None)
    return full, idle


def endpoint_times(samples, builders):
    def last_mesh(keys):
        return max((i for i in range(1, len(samples)) if any(samples[i][k] for k in keys)), default=0)

    def ms(index):
        return samples[index]['elapsed_ns'] / 1e6

    full, idle = idle_window(samples, builders, samples[-1]['chunks'])
    first = next(i for i in range(full, len(samples)) if samples[i]['reported_ready'])
    visible = last_mesh(('added', 'removed'))
    return dict(last_chunk_ms=ms(full), first_empty_ms=ms(first), at_ready_sections=samples[first]['rendered'],
                first_idle_ms=ms(idle) if idle is not None else '',
                last_set_ms=ms(visible), set_interval_ms=round(ms(visible) - ms(max(0, visible - 1)), 6),
                last_mesh_ms=ms(last_mesh(('added', 'removed', 'replaced'))),
                final_chunks=samples[-1]['chunks'], final_sections=samples[-1]['rendered'])


def timing_rows(folder, steps, legs):
    trace = defaultdict(list)
    for row in read_rows(folder / 'section-trace.csv'):
        trace[int(row['step'])].append({k: int(v) for k, v in row.items()})
    ends = list(read_rows(folder / 'route-legs.csv'))
    if list(trace) != list(range(1, steps * legs + 1)) or len(ends) != legs:
        raise ValueError(f'Incomplete section trace in {folder}')
    for step, samples in trace.items():
        if samples[0]['elapsed_ns'] or any(a['elapsed_ns'] >= b['elapsed_ns']
                                          for a, b in zip(samples, samples[1:])):
            raise ValueError(f'Invalid observations at waypoint {step} in {folder}')

    builders = max(row['free'] for samples in trace.values() for row in samples)
    result = []
    for leg, end in enumerate(ends, 1):
        last = leg * steps
        samples = trace[last]
        duration = int(end['settled_elapsed_ns']) - int(end['arrived_elapsed_ns'])
        if (int(end['rendered_step']) != last or samples[-1]['elapsed_ns'] != duration
                or samples[-1]['chunks'] != int(end['loaded_chunks'])
                or samples[-1]['rendered'] != int(end['rendered_sections']) or not samples[-1]['reported_ready']):
            raise ValueError(f'Endpoint mismatch in leg {leg} of {folder}')
        row = dict(leg=leg, endpoint=end['endpoint'], **endpoint_times(samples, builders))
        motion = [trace[i] for i in range(last - steps + 1, last)]
        observed, remaining, stable = [], [], []
        for step in motion:
            full, idle = idle_window(step, builders, row['final_chunks'])
            if idle is not None:
                observed.append(step[idle]['elapsed_ns'])
                remaining.append(step[idle]['elapsed_ns'] - step[full]['elapsed_ns'])
                _, settled = idle_window(step, builders, row['final_chunks'], final_set=True)
                if settled is not None:
                    stable.append(step[settled]['elapsed_ns'])
        row.update(moving_steps=len(motion), observed_idle=len(observed),
                   idle_by_150ms=sum(t <= 150_000_000 for t in observed),
                   idle_by_200ms=sum(t <= 200_000_000 for t in observed),
                   final_set_by_200ms=sum(t <= 200_000_000 for t in stable),
                   moving_idle_p50_ms=median(observed) / 1e6 if observed else '',
                   after_load_idle_p50_ms=median(remaining) / 1e6 if remaining else '')
        for target in (0, 100, 150, 200):
            # Never substitute an earlier frame if the step was too short.
            seen = [next((r for r in step if r['elapsed_ns'] >= target * 1_000_000), None) for step in motion]
            seen = [r for r in seen if r is not None]
            row[f'steps_{target}ms'] = len(seen)
            for key in ('rendered', 'uncompiled', 'dirty', 'queued'):
                row[f'{key}_{target}ms'] = median(s[key] for s in seen) if seen else ''
        row['observer_p50_us'] = median(s['observer_ns'] for s in samples) / 1000
        result.append(row)
    return result


# Successful section publications, batch uploads and first-draw submissions have distinct
# denominators. Summed time can overlap between workers. Never add individual percentiles.
PUBLICATION = ('queue', 'admission', 'dependencies', 'lightWait', 'neighborWait', 'capture',
               'executor', 'build', 'publishWait')
RETRIES = ('blockedThrough', 'retryWindow')
NOTICES = ('lastNeighborCheck', 'notificationLag')
ARRIVAL = ('awaitHostFrame', 'beforeScheduler', 'schedulerWait')
VISIBLE = ('firstVisible', 'afterCaptureStart')
PHASES = PUBLICATION + ('uploadBatch',) + VISIBLE


def phase_rows(props, legs):
    prefix = 'traverse.section.'
    if not any(key.startswith(prefix + 'leg') for key in props):
        return []  # Vanilla, Sodium or an older Host with only aggregate counters.
    result = []
    def recorded(group):
        return group if any(any('.'+phase in key for phase in group)
                            for key in props if key.startswith(prefix + 'leg')) else ()

    notices, retries = recorded(NOTICES), recorded(RETRIES)
    arrival = recorded(ARRIVAL)
    if arrival and not notices:
        raise ValueError('Frame arrival timing requires notification samples')
    if notices and not retries:
        raise ValueError('Arrival timing requires retry windows')
    for leg in range(1, legs + 1):
        base = prefix + f'leg{leg}.'
        info = {k[len(base):]: int(v) for k, v in props.items() if k.startswith(base)}
        counts, totals = {}, {}
        for phase in PHASES + retries + notices + arrival:
            key = phase + 'Count'
            if key not in info:
                raise ValueError(f'Missing {base}{key}')
            count = counts[phase] = info[key]
            retained = info.get(phase + 'Retained', count)
            total = totals[phase] = info[phase + 'Ns'] if count else 0
            if not 0 <= retained <= count or total < 0:
                raise ValueError(f'Invalid timing window for {base}{phase}')
            p50 = info[phase + 'P50Ns'] if retained else None
            p95 = info[phase + 'P95Ns'] if retained else None
            if retained and not 0 <= p50 <= p95 <= total:
                raise ValueError(f'Invalid percentiles for {base}{phase}')
            result.append(dict(leg=leg, metric=phase, count=count, retained=retained, total_ns=total,
                               p50_ms=p50 / 1e6 if retained else '', p95_ms=p95 / 1e6 if retained else ''))
        for group in PUBLICATION + retries, VISIBLE:
            if len({counts[p] for p in group}) != 1:
                raise ValueError(f'Different sample counts in {base}{group}')
        if totals['queue'] != sum(totals[k] for k in ('admission', 'dependencies', 'capture', 'executor')):
            raise ValueError(f'Queue does not match component times in {base}')
        if totals['dependencies'] != totals['lightWait'] + totals['neighborWait']:
            raise ValueError(f'Dependency wait does not match light and neighbor totals in {base}')
        if retries and totals['dependencies'] != sum(totals[k] for k in retries):
            raise ValueError(f'Last failed check and retry window do not partition waits in {base}')
        for values in (counts, totals):
            if notices and not values['notificationLag'] <= values['lastNeighborCheck'] <= values['retryWindow']:
                raise ValueError(f'Notification window outside dependency retry window in {base}')
        if arrival and (any(counts[k] != counts['notificationLag'] for k in arrival)
                        or sum(totals[k] for k in arrival) != totals['notificationLag']):
            raise ValueError(f'Frame and scheduler timing do not partition arrivals in {base}')
        if totals['firstVisible'] < totals['afterCaptureStart']:
            raise ValueError(f'First draw predates capture in {base}')
    if any(k.startswith(prefix + f'leg{legs+1}.') for k in props):
        raise ValueError('More timing windows than route legs')
    return result


def summarize_timing(folder, steps, legs):
    result = timing_rows(folder, steps, legs)
    with (folder / 'section-timing.csv').open('w', encoding='utf8', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=list(result[0]), lineterminator='\n')
        writer.writeheader()
        writer.writerows(result)
    props = dict(line.split('=', 1) for line in (folder / 'result.properties').read_text('utf8').splitlines()
                 if '=' in line and not line.startswith(('#', '!')))
    phases = phase_rows(props, legs)
    if phases:
        with (folder / 'section-phases.csv').open('w', encoding='utf8', newline='') as stream:
            writer = csv.DictWriter(stream, fieldnames=list(phases[0]), lineterminator='\n')
            writer.writeheader()
            writer.writerows(phases)
