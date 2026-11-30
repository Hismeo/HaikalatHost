"""Summarize matched, asserted baseline-host HUD late-drain A/B runs."""
import argparse
from collections import defaultdict
import csv
import hashlib
import json
from math import ceil
from pathlib import Path


def load_json(path):
    return json.loads(path.read_text(encoding='utf8'))


def quantile_us(values, q):
    position = q * (len(values) - 1)
    lo = int(position)
    return (values[lo] + (values[ceil(position)] - values[lo]) * (position - lo)) / 1000


def summarize(root, label):
    case = root / 'runs' / 'baseline-host'
    run = load_json(case / 'run.json')
    result = load_json(case / 'result.json')
    manifest_path = case / 'manifest.json'
    manifest = load_json(manifest_path)
    manifest_sha = hashlib.sha256(manifest_path.read_bytes()).hexdigest()
    if (result['status'] != 'PASS' or result['glErrors'] or run['result_status'] != 'PASS' or run['exit_code'] != 0
            or not run['fresh_result'] or run['manifest_sha256'] != manifest_sha or not run['exercise_late_drain']):
        raise ValueError('No clean, asserted late-drain run: ' + str(case))
    if 'dropped=0' not in (case / 'handoff-metrics.txt').read_text(encoding='utf8').splitlines():
        raise ValueError('Incomplete handoff samples: ' + str(case))
    with (case / 'frames.csv').open(newline='', encoding='utf8') as file:
        accepted = {int(row['frame']): row['graphics'] for row in csv.DictReader(file)}
    groups = defaultdict(list)
    with (case / 'handoff.csv').open(newline='', encoding='utf8') as file:
        for row in csv.DictReader(file):
            if row['stage'] == 'HUD' and row['completed'] == 'true' and int(row['batch_resume_ns']) > 0:
                quality = accepted.get(int(row['frame']))
                if quality:
                    groups[quality].append(row)
    rows = []
    for quality in ('FANCY', 'FABULOUS'):
        if not groups[quality]:
            raise ValueError('Missing late-drain samples in ' + quality)
        for metric in ('batch_resume_ns', 'late_drain_ns', 'total_ns'):
            values = sorted(int(row[metric]) for row in groups[quality])
            rows.append(dict(variant=label, graphics=quality, metric=metric, samples=len(values),
                             p50_us=quantile_us(values, .50), p95_us=quantile_us(values, .95),
                             p99_us=quantile_us(values, .99), max_us=values[-1] / 1000))
    resolution = [list(scene['framebufferSizes']) for scene in result['scenes']]
    if not resolution or any(len(sizes) != 1 for sizes in resolution):
        raise ValueError('Framebuffer changed during test: ' + str(case))
    return rows, (manifest['minecraft'], manifest['neoforge'], manifest['java_home'], manifest['scenario_sha256'],
                  manifest['probe_sources'], resolution, result['gpu'], result['glVersion'])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=Path, help='Directory containing before/ and after/ report roots')
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    before, before_key = summarize(args.root / 'before', 'before')
    after, after_key = summarize(args.root / 'after', 'after')
    if before_key != after_key:
        raise ValueError('Unmatched client configuration, probe, scene or framebuffer')
    with args.out.open('w', newline='', encoding='utf8') as file:
        writer = csv.DictWriter(file, fieldnames=list(before[0]))
        writer.writeheader()
        writer.writerows(before + after)


if __name__ == '__main__':
    main()
