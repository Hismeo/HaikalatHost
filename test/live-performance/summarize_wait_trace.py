"""Join Windows render-thread state snapshots to the GL call and swap interval that contained them."""
import argparse
from collections import Counter, defaultdict
import csv
import json
from pathlib import Path


PATHS = {0: 'sky_bind', 1: 'cloud_bind', 2: 'upload_bind', 3: 'upload_unbind', 4: 'mdi_bind', 6: 'source_size_query'}


def read_csv(path):
    with path.open(newline='', encoding='utf8') as stream:
        return list(csv.DictReader(stream))


def records(path):
    return [dict((key, int(value)) for key, value in row.items()) for row in read_csv(path)]


def detail(case, folder):
    props = dict(line.split('=', 1) for line in (folder / 'thread-state.properties').read_text().splitlines())
    if any(int(props[key]) < 2 for key in ('calibration_sleep_waiting', 'calibration_spin_running')):
        raise ValueError(f'Sampler did not distinguish the known sleep and spin in {case}')
    if int(props['dropped_samples']) > 0 or int(props['dropped_calls']) > 0:
        raise ValueError(f'Trace discarded observations in {case}')
    frames = {int(row['frame']): int(row['interval_ns']) for row in read_csv(folder / 'frames.csv')}
    calls, samples = (records(folder / f'thread-state{suffix}.csv') for suffix in ('-calls', ''))
    if len(calls) != int(props['long_calls']) or len(samples) != int(props['samples']):
        raise ValueError(f'Incomplete thread-state logs in {case}')
    by_id = {call['call']: call for call in calls}
    if len(by_id) != len(calls):
        raise ValueError(f'Repeated call IDs in {case}')
    observed = defaultdict(list)
    for row in samples:
        call = by_id[row['call']]
        start, end = call['call_begin_ns'], call['call_begin_ns'] + call['wall_ns']
        if ((row['frame'], row['path']) != (call['frame'], call['path']) or
                not start <= row['query_begin_ns'] <= row['query_end_ns'] <= end):
            raise ValueError(f'Snapshot outside its recorded call in {case}: {row}')
        observed[row['call']].append(row)
    for call in sorted(calls, key=lambda row: -row['wall_ns']):
        if call['path'] < 0:
            continue  # known calibration samples, not render work
        sample = observed[call['call']]
        states = Counter(row['state'] for row in sample)
        reasons = Counter(row['wait_reason'] for row in sample if row['state'] == 5)
        yield dict(case=case, frame=call['frame'], call=call['call'], path=PATHS[call['path']],
                   wall_ms=call['wall_ns'] / 1e6, frame_ms=frames[call['frame']] / 1e6, samples=len(sample),
                   waiting=states[5], running=states[2], ready=states[1], standby=states[3],
                   other_states=sum(states.values()) - states[5] - states[2] - states[1] - states[3],
                   wait_reasons=';'.join(f'{key}:{count}' for key, count in sorted(reasons.items())),
                   first_observed_ms=sample[0]['after_call_start_ns'] / 1e6 if sample else '',
                   last_observed_ms=sample[-1]['after_call_start_ns'] / 1e6 if sample else '')


def write(path, all_rows):
    if not all_rows:
        return
    with path.open('w', newline='', encoding='utf8') as stream:
        records = csv.DictWriter(stream, fieldnames=list(all_rows[0]))
        records.writeheader()
        records.writerows(all_rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('batch', type=Path)
    args = parser.parse_args()
    batch = args.batch.resolve(strict=True)
    runs = json.loads((batch / 'manifest.json').read_text(encoding='utf8'))['runs']
    if not runs or not all(run['status'] == 'PASS' for run in runs):
        raise ValueError('Run matrix is not complete')
    report = [row for run in runs for row in detail(run['case'], batch / run['case'])]
    write(batch / 'thread-state-call-summary.csv', report)
    groups = defaultdict(list)
    for row in report:
        groups[(row['case'], row['path'])].append(row)
    counts = []
    for (case, path), rows in groups.items():
        for minimum_ms in (2, 10, 20):
            subset = [row for row in rows if row['wall_ms'] >= minimum_ms]
            counts.append(dict(case=case, path=path, minimum_ms=minimum_ms, calls=len(subset),
                               calls_sampled=sum(row['samples'] > 0 for row in subset),
                               calls_with_waiting=sum(row['waiting'] > 0 for row in subset),
                               calls_with_running=sum(row['running'] > 0 for row in subset),
                               calls_with_ready=sum(row['ready'] > 0 for row in subset)))
    write(batch / 'thread-state-path-summary.csv', counts)
    print(f'{len(report)} timed GL calls; {sum(row["samples"] > 0 for row in report)} had at least one scheduler snapshot')


if __name__ == '__main__':
    main()
