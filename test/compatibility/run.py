"""Run prepared clients serially, with optional graceful shutdown after each result."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import subprocess
import time

ROOT = Path(__file__).resolve().parents[2]


def write_record(path, record):
    temporary = path.with_suffix('.json.tmp')
    temporary.write_text(json.dumps(record, indent=2), encoding='utf8')
    temporary.replace(path)


def fresh_result(path, started_ns):
    if not path.is_file() or path.stat().st_mtime_ns < started_ns:
        return None
    try:
        return json.loads(path.read_text(encoding='utf8'))
    except (OSError, ValueError):
        return None


def run_case(case, timeout, auto_close=False, exercise_late_drain=False):
    manifest_path = case / 'manifest.json'
    manifest = json.loads(manifest_path.read_text(encoding='utf8'))
    manifest_hash = hashlib.sha256(manifest_path.read_bytes()).hexdigest()
    for artifact in manifest['artifacts']:
        loaded = case / 'mods' / artifact['file']
        if hashlib.sha256(loaded.read_bytes()).hexdigest() != artifact['sha256']:
            raise RuntimeError('Artifact mismatch ' + str(loaded))
    if hashlib.sha256((case / 'scenario.json').read_bytes()).hexdigest() != manifest['scenario_sha256']:
        raise RuntimeError('Scenario mismatch ' + str(case))

    started_ns = time.time_ns()
    started = time.monotonic()
    with (case / 'console.log').open('wb') as stdout, (case / 'stderr.log').open('wb') as stderr:
        process = subprocess.Popen(
            [manifest['java_home'] + '/bin/java.exe',
             '-Dcompatprobe.autoClose=' + str(auto_close).lower(),
             '-Dcompatprobe.exerciseLateDrain=' + str(exercise_late_drain).lower(), '@java-args.txt'],
            cwd=case, stdout=stdout, stderr=stderr,
            creationflags=subprocess.CREATE_NO_WINDOW,
        )
        write_record(case / 'process.json', {
            'pid': process.pid,
            'started_utc': datetime.now(timezone.utc).isoformat(),
        })
        print('START', case.name, process.pid, flush=True)
        result = fresh_result(case / 'result.json', started_ns)
        while result is None and process.poll() is None and time.monotonic() - started < timeout:
            time.sleep(1)
            result = fresh_result(case / 'result.json', started_ns)

        result = result or fresh_result(case / 'result.json', started_ns)
        timed_out = result is None and process.poll() is None
        if timed_out:
            with (case / 'threads.txt').open('wb') as trace:
                try:
                    subprocess.run(
                        [manifest['java_home'] + '/bin/jcmd.exe', str(process.pid), 'Thread.print', '-l'],
                        stdout=trace, stderr=subprocess.STDOUT, timeout=30,
                    )
                except (OSError, subprocess.TimeoutExpired) as error:
                    print('Thread capture failed', error, flush=True)

        status = result['status'] if result else ('TIMED_OUT' if timed_out else 'MISSING_RESULT')
        if auto_close and result is not None:
            try:
                code = process.wait(timeout=90)
                if status == 'PASS' and code != 0:
                    status = 'CLIENT_EXIT_FAILED'
            except subprocess.TimeoutExpired:
                status = 'CLIENT_SHUTDOWN_TIMEOUT'
        record = {
            'manifest_sha256': manifest_hash,
            'started_utc': datetime.fromtimestamp(started_ns / 1e9, timezone.utc).isoformat(),
            'completed_utc': datetime.now(timezone.utc).isoformat(),
            'pid': process.pid,
            'exit_code': process.poll(),
            'fresh_result': result is not None,
            'test_completed': result is not None,
            'elapsed_seconds': time.monotonic() - started,
            'result_status': status,
            'client_retained': process.poll() is None,
            'auto_close': auto_close,
            'exercise_late_drain': exercise_late_drain,
        }
        write_record(case / 'run.json', record)
        print('RESULT', case.name, json.dumps(record), flush=True)
        if process.poll() is None:
            print('WINDOW_RETAINED', case.name, process.pid, flush=True)
        return process, record


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cases', nargs='+')
    parser.add_argument('--timeout', type=int, default=1200)
    parser.add_argument('--auto-close', action='store_true',
                        help='Save evidence and gracefully close each test client before starting the next')
    parser.add_argument('--exercise-late-drain', action='store_true',
                        help='Draw an asserted late HUD batch in Host-only diagnostic cases')
    parser.add_argument('--out', type=Path, default=ROOT / 'build/reports/compatibility-20261129',
                        help='Prepared report root')
    args = parser.parse_args()
    base = args.out.resolve() / 'runs'
    failures = []
    for index, name in enumerate(args.cases):
        process, record = run_case(base / name, args.timeout, args.auto_close, args.exercise_late_drain)
        if record['result_status'] != 'PASS':
            failures.append(name)
        if not record['test_completed'] or (args.auto_close and record['client_retained']):
            break
        if index + 1 < len(args.cases) and process.poll() is None:
            print('WAITING_FOR_WINDOW_CLOSE', name, flush=True)
            # The user closes the retained client when ready for the next mod.
            code = process.wait()
            record['exit_code'] = code
            record['client_retained'] = False
            record['client_exit_utc'] = datetime.now(timezone.utc).isoformat()
            write_record(base / name / 'run.json', record)
    if failures:
        raise SystemExit('Failed cases: ' + ', '.join(failures))


if __name__ == '__main__':
    main()
