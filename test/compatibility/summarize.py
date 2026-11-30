"""Summarize retained real-client CPU measurements with scene warmup filtering."""
import argparse
from collections import defaultdict
import csv
from datetime import datetime
import hashlib
import json
import struct
from pathlib import Path
import statistics

ROOT = Path(__file__).resolve().parents[2]
PHASES = ['total_ns', 'flush_ns', 'target_capture_ns', 'state_capture_ns', 'prior_drain_ns',
          'legacy_callback_ns', 'batch_resume_ns', 'late_drain_ns', 'state_restore_ns', 'host_stage_ns']


def distribution(values):
    ordered = sorted(values)
    if not ordered:
        return None
    def percentile(fraction):
        index = (len(ordered) - 1) * fraction
        lower = int(index)
        upper = min(lower + 1, len(ordered) - 1)
        return (ordered[lower] + (ordered[upper] - ordered[lower]) * (index - lower)) / 1000
    return dict(samples=len(ordered), mean_us=statistics.fmean(ordered) / 1000,
                p50_us=percentile(.50), p95_us=percentile(.95), p99_us=percentile(.99),
                max_us=ordered[-1] / 1000)


def summarize(case):
    result_path = case / 'result.json'
    manifest_path = case / 'manifest.json'
    run_path = case / 'run.json'
    process_path = case / 'process.json'
    run = json.loads(run_path.read_text(encoding='utf8')) if run_path.exists() else {}
    process = json.loads(process_path.read_text(encoding='utf8')) if process_path.exists() else {}
    started = datetime.fromisoformat(process['started_utc']).timestamp() if process.get('started_utc') else 0
    manifest_hash = hashlib.sha256(manifest_path.read_bytes()).hexdigest() if manifest_path.exists() else None
    matches = (result_path.is_file() and result_path.stat().st_mtime >= started
               and (not manifest_path.exists() or manifest_path.stat().st_mtime_ns <= result_path.stat().st_mtime_ns)
               and (not run.get('manifest_sha256') or run['manifest_sha256'] == manifest_hash))
    output = dict(case=case.name, path=str(case.resolve()), manifest_sha256=manifest_hash,
                  result_matches_manifest=matches)
    if not matches:
        progress_path = case / 'progress.json'
        progress_is_current = (progress_path.is_file() and started
                               and progress_path.stat().st_mtime >= started
                               and (not manifest_path.exists() or manifest_path.stat().st_mtime <= started))
        output['status'] = ('IN_PROGRESS' if progress_is_current else
                            'PREPARED_PENDING_RUN' if result_path.exists() else 'MISSING_RESULT')
        output['scenes'] = json.loads(progress_path.read_text(encoding='utf8')) if progress_is_current else []
        if result_path.exists():
            output['prior_result_status'] = json.loads(result_path.read_text(encoding='utf8'))['status']
        return output
    result = json.loads(result_path.read_text(encoding='utf8'))
    output.update(status=result['status'], scenes=result['scenes'], errors=result['errors'],
                  gl_errors=result.get('glErrors', []), run=run)
    options = case / 'options.txt'
    if options.is_file():
        fields = dict(line.split(':', 1) for line in options.read_text(encoding='utf8').splitlines() if ':' in line)
        output['saved_video_options'] = {key: fields[key] for key in
                                         ('maxFps', 'enableVsync', 'renderDistance', 'simulationDistance', 'fullscreen')
                                         if key in fields}
    metrics = case / 'handoff-metrics.txt'
    if metrics.is_file():
        fields = dict(line.split('=', 1) for line in metrics.read_text(encoding='utf8').splitlines() if '=' in line)
        output['dropped_handoff_samples'] = int(fields.get('dropped', '0'))
    image_cutoff = started or (datetime.fromisoformat(run['started_utc']).timestamp() if run.get('started_utc') else 0)
    image_sizes = {}
    for scene in result['scenes']:
        sizes = defaultdict(int)
        for image in case.glob(scene['scene'] + '-*.png'):
            if image.stat().st_mtime < image_cutoff:
                continue
            with image.open('rb') as stream:
                header = stream.read(24)
            if len(header) == 24 and header[:8] == b'\x89PNG\r\n\x1a\n':
                width, height = struct.unpack('>II', header[16:24])
                sizes[f'{width}x{height}'] += 1
        image_sizes[scene['scene']] = dict(sizes)
    output['screenshot_sizes'] = image_sizes
    frames = {}
    framebuffer_sizes = defaultdict(lambda: defaultdict(int))
    frame_groups = defaultdict(lambda: defaultdict(list))
    frame_path = case / 'frames.csv'
    if frame_path.exists():
        with frame_path.open(encoding='utf8', newline='') as stream:
            for row in csv.DictReader(stream):
                key = row['graphics'] + '-' + row['scene']
                frames[int(row['frame'])] = key
                if row.get('width') and row.get('height'):
                    framebuffer_sizes[key][row['width'] + 'x' + row['height']] += 1
                frame_groups[key]['render_cpu_ns'].append(int(row['render_cpu_ns']))
                frame_groups[key]['frame_interval_ns'].append(int(row['frame_interval_ns']))
    output['measured_framebuffer_sizes'] = {scene: dict(sizes) for scene, sizes in framebuffer_sizes.items()}
    output['frames'] = {scene: {metric: distribution(values) for metric, values in metrics.items()}
                        for scene, metrics in frame_groups.items()}
    stage_groups = defaultdict(lambda: defaultdict(list))
    frame_totals = defaultdict(int)
    frame_context = defaultdict(int)
    raw_samples = 0
    failed_handoffs = 0
    handoff_path = case / 'handoff.csv'
    if handoff_path.exists():
        with handoff_path.open(encoding='utf8', newline='') as stream:
            for row in csv.DictReader(stream):
                raw_samples += 1
                if row['completed'] != 'true':
                    failed_handoffs += 1
                frame = int(row['frame'])
                if frame not in frames or row['scene'] != frames[frame]:
                    continue
                key = (row['scene'], row['stage'])
                for metric in PHASES:
                    stage_groups[key][metric].append(int(row[metric]))
                context = sum(int(row[phase]) for phase in
                              ['target_capture_ns', 'state_capture_ns', 'batch_resume_ns', 'state_restore_ns'])
                stage_groups[key]['context_state_ns'].append(context)
                frame_totals[frame] += int(row['total_ns'])
                frame_context[frame] += context
    output['handoff'] = [dict(scene=scene, stage=stage,
                              metrics={metric: distribution(values) for metric, values in metrics.items()})
                         for (scene, stage), metrics in stage_groups.items()]
    by_scene = defaultdict(lambda: defaultdict(list))
    for frame, total in frame_totals.items():
        by_scene[frames[frame]]['total_ns'].append(total)
        by_scene[frames[frame]]['context_state_ns'].append(frame_context[frame])
    output['handoff_per_frame'] = {scene: {metric: distribution(values) for metric, values in metrics.items()}
                                   for scene, metrics in by_scene.items()}
    output['raw_handoff_samples'] = raw_samples
    output['incomplete_handoff_samples'] = failed_handoffs
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, default=ROOT / 'build/reports/compatibility-20261129')
    parser.add_argument('--include', type=Path, action='append', default=[],
                        help='Also read run directories under this report root')
    args = parser.parse_args()
    roots = list(dict.fromkeys(path.resolve() for path in [args.out, *args.include]))
    paths = {}
    for root in roots:
        for case in sorted((root / 'runs').iterdir()):
            if case.is_dir() and (case / 'manifest.json').exists():
                paths[case.name] = case
    cases = [summarize(path) for _, path in sorted(paths.items())]
    document = dict(unit='CPU wall microseconds', clock='System.nanoTime',
                    window='scene tick 70 through duration minus 10, joined by frame ID',
                    context_state='target capture + state capture + batch resume + state restore',
                    interpretation='Includes timer instrumentation. Rendering drains and callbacks include actual drawing. GPU duration is unmeasured. Compare only equivalent resolution, frame-rate settings and scene workloads.',
                    cases=cases)
    (args.out / 'summary.json').write_text(json.dumps(document, ensure_ascii=False, indent=2), encoding='utf8')
    with (args.out / 'summary.csv').open('w', encoding='utf-8-sig', newline='') as stream:
        writer = csv.writer(stream)
        writer.writerow(['case', 'status', 'scene', 'stage', 'metric', 'samples', 'mean_us', 'p50_us', 'p95_us', 'p99_us', 'max_us'])
        for case in cases:
            for stage in case.get('handoff', []):
                for metric, values in stage['metrics'].items():
                    writer.writerow([case['case'], case['status'], stage['scene'], stage['stage'], metric,
                                     *[values[name] for name in ['samples', 'mean_us', 'p50_us', 'p95_us', 'p99_us', 'max_us']]])
    for case in cases:
        print(case['case'], case['status'], len(case.get('scenes', [])))


if __name__ == '__main__':
    main()
