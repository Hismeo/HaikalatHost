"""Summarize a cold traversal's matched frames/scopes/causes probe, without pooling rounds."""
import argparse
import csv
import hashlib
import json
from pathlib import Path


CALLS = ('upload_bind_nonzero', 'upload_unbind_zero', 'query_first', 'query_repeat',
         'copy', 'sky_bind', 'cloud_bind', 'mdi_bind', 'immediate_bind')
SCOPES = ('upload_drain', 'upload_buffer_data', 'host_submit', 'source_size_query')


def read_csv(path):
    with path.open(newline='', encoding='utf8') as file:
        return list(csv.DictReader(file))


def grouped_metrics(folder, run):
    artifact = folder / 'mods' / Path(run['jar']).name
    sha = hashlib.sha256()
    with artifact.open('rb') as file:
        for block in iter(lambda: file.read(1 << 20), b''):
            sha.update(block)
    if sha.hexdigest() != run['sha256']:
        raise ValueError(f'The installed Host differs from its manifest: {folder}')
    frames, scopes, calls = (read_csv(folder / f'{name}.csv') for name in ('frames', 'scopes', 'causes'))
    if not frames or len(frames) != len(scopes) or len(frames) != len(calls):
        raise ValueError(f'Missing or misaligned frame records: {folder}')
    for i, (frame, scope, call) in enumerate(zip(frames, scopes, calls)):
        if frame['phase'] != 'traverse' or any(int(row['frame']) != i for row in (frame, scope, call)):
            raise ValueError(f'Unexpected phase or frame index in {folder}, row {i}')
        if int(call['gate_mode']) != 0 or int(call['gate_ns']) != 0:
            raise ValueError(f'An intervention changed GL ordering in {folder}, row {i}')
    tasks = sum(int(row['tasks_n']) for row in scopes)
    if not tasks:
        raise ValueError(f'No completed upload queue entries: {folder}')

    for name in (*CALLS, *SCOPES):
        is_call = name in CALLS
        data = calls if is_call else scopes
        count = sum(int(row[f'{name}_n']) for row in data)
        elapsed = sorted(int(row[f'{name}_ns']) for row in data)
        q = (len(elapsed) - 1) * .99
        at = int(q)
        p99 = elapsed[at] + (q - at) * (elapsed[min(at + 1, len(elapsed) - 1)] - elapsed[at])
        yield dict(case=run['case'], variant=run['name'], sha256=run['sha256'], frames=len(frames), tasks=tasks,
                   metric=name, calls=count, calls_per_task=count / tasks, total_ms=sum(elapsed) / 1e6,
                   wall_us_per_task=sum(elapsed) / 1e3 / tasks, frame_p99_ms=p99 / 1e6, frame_max_ms=elapsed[-1] / 1e6,
                   call_max_ms=max(int(row[f'{name}_max_ns']) for row in data) / 1e6 if is_call else '')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('batch', type=Path, help='Batch directory with manifest and raw per-run probe results')
    args = parser.parse_args()
    batch = args.batch.resolve(strict=True)
    manifest = json.loads((batch / 'manifest.json').read_text(encoding='utf8'))
    runs = manifest['runs']
    if not runs or not all(run['status'] == 'PASS' for run in runs):
        raise ValueError('The diagnostic runs must finish before comparison')
    metrics = [row for run in runs for row in grouped_metrics(batch / run['case'], run)]
    with (batch / 'hotpath-comparison.csv').open('w', newline='', encoding='utf8') as file:
        writer = csv.DictWriter(file, fieldnames=list(metrics[0]))
        writer.writeheader()
        writer.writerows(metrics)
    for row in metrics:
        if row['metric'] in ('upload_bind_nonzero', 'query_first', 'upload_drain'):
            print(f"{row['case']} {row['metric']}: {row['calls']} calls / {row['tasks']} tasks, "
                  f"max frame {row['frame_max_ms']:.2f} ms, total {row['total_ms']:.2f} ms")


if __name__ == '__main__':
    main()
