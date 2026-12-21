"""Private, short-lived work directories for the live runner and one-off experiments."""
import argparse
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import shutil
import sys
from tempfile import mkdtemp

WORK = Path(__file__).resolve().parents[2] / 'build' / 'test-work'


def digest(path):
    sha = hashlib.sha256()
    with path.open('rb') as source:
        for block in iter(lambda: source.read(1 << 20), b''):
            sha.update(block)
    return sha.hexdigest()


def check_snapshot(report, variant, jar):
    manifest = json.loads((report / 'manifest.json').read_text(encoding='utf8'))
    if not manifest.get('finished_utc'):
        raise ValueError('No completed snapshot in this report')
    passed = [r for r in manifest['runs'] if r['name'] == variant and r['status'] == 'PASS']
    fingerprint = digest(jar)
    if not passed or any(r.get('sha256') != fingerprint for r in passed):
        raise ValueError(f'{variant} has no matching successful measurement for {jar}')
    return fingerprint


def acquire(handle):
    # OS locks disappear even if the process is killed. Never infer ownership
    # from a PID or from how long a benchmark has been running.
    if os.name == 'nt':
        import msvcrt
        msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
    else:
        import fcntl
        fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)


@contextmanager
def client_slot():
    """One live GPU measurement per checkout. Never queue a second one silently."""
    WORK.parent.mkdir(parents=True, exist_ok=True)
    with (WORK.parent / 'live-benchmark.lock').open('a+b') as handle:
        try:
            acquire(handle)
        except (BlockingIOError, PermissionError) as exc:
            raise RuntimeError('Another live benchmark owns the GPU slot in this checkout') from exc
        yield


@contextmanager
def temporary_work():
    """Only the creator may remove this particular directory."""
    WORK.mkdir(parents=True, exist_ok=True)
    if WORK.resolve(strict=True) != WORK:
        raise RuntimeError(f'Redirected test workspace: {WORK}')
    path = Path(mkdtemp(prefix='run-', dir=WORK))
    identity = path.stat()
    try:
        with (path / '.active').open('xb') as handle:
            acquire(handle)
            yield path
    finally:
        if path.resolve(strict=True) != path or not os.path.samestat(identity, path.stat()):
            raise RuntimeError(f'Refusing to clean a replaced workspace: {path}')
        if next(path.rglob('.live-client'), None) is not None:
            raise RuntimeError(f'Client exit not confirmed. Preserved workspace: {path}')
        shutil.rmtree(path)


def leftovers():
    """Read-only audit. A failed check never authorizes deleting someone else's run."""
    if not WORK.exists():
        return
    if WORK.resolve(strict=True) != WORK:
        raise RuntimeError(f'Redirected test workspace: {WORK}')
    for path in WORK.iterdir():
        marker = path / '.active'
        if not path.is_dir() or not marker.is_file() or marker.resolve() != marker:
            yield path
            continue
        try:
            with marker.open('rb') as handle:
                acquire(handle)
        except FileNotFoundError:
            if not path.exists():
                continue
        except BlockingIOError:
            continue
        except PermissionError:
            if os.name == 'nt':  # Windows reports a contested byte-range lock as EACCES.
                continue
            raise
        yield path


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--check', action='store_true', required=True, help='Report abandoned work without removing it')
    cli.add_argument('--match', nargs=3, metavar=('REPORT', 'VARIANT', 'JAR'),
                     help='Require a completed run of this exact delivery jar')
    args = cli.parse_args()
    if args.match:
        report, variant, jar = args.match
        try:
            print('Matched snapshot:', check_snapshot(Path(report), variant, Path(jar)))
        except (OSError, ValueError, KeyError) as error:
            cli.error(str(error))
    remaining = list(leftovers())
    for folder in remaining:
        print('Unfinished test workspace:', folder, file=sys.stderr)
    if remaining:
        sys.exit(1)
    print('No abandoned test workspaces.')
