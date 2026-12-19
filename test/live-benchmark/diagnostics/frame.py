"""Inspect one frame from a live --traverse run, with optional Nsight and JFR traces."""
import argparse
import csv
import datetime
import itertools
import math
import os
import re
import sqlite3
import statistics
import subprocess
import sys
from bisect import bisect_left, bisect_right
from pathlib import Path

FIELDS = "before_render before_level level_wall after_level after_render first_poll replay swap after_swap".split()


def read(path):
    with path.open(encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def ms(value):
    return f"{value / 1e6:.4f} ms"


def overlap(spans, start, end):
    """Time inside the frame covered by at least one span, even for nested events."""
    elapsed = 0
    for left, right in sorted(spans):
        elapsed += max(0, min(end, right) - max(start, left))
        start = max(start, right)
    return elapsed


def select(rows, duration, index=None):
    if not rows or any(r["phase"] != "traverse" or int(r["frame"]) != i for i, r in enumerate(rows)):
        raise ValueError("Requires a single uninterrupted --traverse run")
    if not all(k + "_ns" in rows[0] for k in FIELDS):
        raise ValueError("Recording lacks complete world or window timing fields")
    intervals = [int(row["interval_ns"]) for row in rows]
    ends = list(itertools.accumulate(intervals, initial=0))
    if ends[-1] != duration or min(intervals) <= 0:
        raise ValueError("Invalid or truncated frame series")
    if index is None:
        index = max(range(len(rows)), key=intervals.__getitem__)
    if not 0 <= index < len(rows):
        raise ValueError("Frame outside this recording")
    row = rows[index]
    parts = [int(row[k + "_ns"]) for k in FIELDS]
    if min(parts) < 0 or sum(parts) != intervals[index] or sum(parts[1:4]) != int(row["render_wall_ns"]):
        raise ValueError("Frame intervals do not add up")
    return index, ends


def align(db, rows, ends, rough):
    # A frame ends just after SwapBuffers returned. Fit one constant offset for all swaps.
    swaps = list(db.execute("""SELECT end,globalTid FROM OPENGL_API
        WHERE nameId IN (SELECT id FROM StringIds WHERE value='SwapBuffers') ORDER BY end"""))
    n = len(rows)
    rel = [ends[i + 1] - int(row["after_swap_ns"]) for i, row in enumerate(rows)]
    near = bisect_left(swaps, (rough + rel[0],))
    candidates = range(max(0, near - 20), min(len(swaps) - n + 1, near + 21))
    if not candidates:
        raise ValueError("Nsight did not cover the full route")

    def score(i):
        sample = [swaps[i + j][0] - rel[j] for j in range(0, n, 5)]
        median = statistics.median(sample)
        return (sorted(abs(x - median) for x in sample)[int(.9 * len(sample))], abs(median - rough))

    start = min(candidates, key=score)
    offsets = [t - r for (t, _), r in zip(swaps[start:start + n], rel)]
    delta = int(statistics.median(offsets))
    # The client clock is millisecond-granular. Reject a matching cadence
    # from a different launch, including short runs with very few swaps.
    if abs(delta - rough) > 20_000_000:
        raise ValueError("Nsight trace and frame clocks disagree by over 20 ms")
    error = [abs(x - delta) for x in offsets]
    p99 = sorted(error)[math.ceil(.99 * n) - 1]
    if p99 > 250_000 or len({t for _, t in swaps[start:start + n]}) != 1:
        raise ValueError("Unreliable Nsight alignment or concurrent OpenGL contexts")
    print(f"Nsight aligned {n} swaps, P99 residual {p99 / 1000:.3f} us")
    return delta, swaps[start][1], error


def nsight(db, rows, ends, epoch, index):
    db.text_factory = lambda data: data.decode("utf8", "replace")
    session = db.execute("SELECT utcEpochNs FROM TARGET_INFO_SESSION_START_TIME").fetchone()
    if not session or session[0] is None:
        raise ValueError("No start time in Nsight export")
    origin = session[0]
    shift, tid, error = align(db, rows, ends, epoch - origin)
    print(f"Selected swap residual {error[index] / 1000:.3f} us, render TID {tid & 0xffffff}")
    if error[index] > 250_000:
        raise ValueError("Unreliable Nsight alignment for this frame")
    b, e = ends[index] + shift, ends[index + 1] + shift
    tables = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    if "NVTX_EVENTS" in tables:
        markers = db.execute("""SELECT n.start,n.end,coalesce(n.text,s.value) AS label
            FROM NVTX_EVENTS n LEFT JOIN StringIds s ON n.textId=s.id
            WHERE n.globalTid=? AND n.end>? AND n.start<? AND label LIKE 'Host/%'
            ORDER BY n.end-n.start DESC LIMIT 8""", (tid, b, e))
        for x, y, name in markers:
            print(f"  NVTX {name} at {ms(x-b)}, duration {ms(y-x)}")
            if "PROFILER_OVERHEAD" in tables:
                spans = db.execute("SELECT start,end FROM PROFILER_OVERHEAD WHERE globalTid=? AND end>? AND start<?", (tid, x, y))
                print(f"    render-thread profiling overlap {ms(overlap(spans, x, y))}")
    api = db.execute("""SELECT a.start,a.end,n.value FROM OPENGL_API a
        JOIN StringIds n ON n.id=a.nameId
        WHERE globalTid=? AND a.end>? AND a.start<? ORDER BY a.end-a.start DESC LIMIT 3""", (tid, b, e))
    for x, y, name in api:
        print(f"  {name} at {ms(x-b)}, duration {ms(y-x)}")
        if "PROFILER_OVERHEAD" in tables:
            spans = db.execute("SELECT start,end FROM PROFILER_OVERHEAD WHERE globalTid=? AND end>? AND start<?", (tid, x, y))
            print(f"    render-thread profiling overlap {ms(overlap(spans, x, y))}")
        if "OPENGL_WORKLOAD" in tables:
            spans = db.execute("SELECT start,end FROM OPENGL_WORKLOAD WHERE end>? AND start<?", (x, y))
            print(f"    recorded GL GPU overlap {ms(overlap(spans, x, y))}")
    return origin + shift


def operating_system(path, begin, end):
    # The watcher samples one OS thread, but working set and faults are process-wide.
    # Include the readings immediately outside the frame and disclose the actual window.
    series = read(path)
    times = [int(r["epoch_ns"]) for r in series]
    if not times or begin < times[0] or end > times[-1] or times != sorted(times):
        print("No complete OS sampling interval around this frame.")
        return
    first = bisect_right(times, begin)-1
    last = bisect_left(times, end)

    def delta(name):
        return int(series[last][name])-int(series[first][name])

    def rss(i):
        return int(series[i]["rss_bytes"])/1048576

    previous = bisect_left(times, begin-2_000_000_000)
    peak = max(rss(i) for i in range(previous, first+1))
    print("OS sampling window", ms(times[first]-begin), "to", ms(times[last]-begin))
    print(f"  render CPU {ms(delta('user_ns')+delta('kernel_ns'))}, {delta('cycles')/1e6:.2f} M cycles")
    print(f"  process working set {rss(first):.1f} -> {rss(last):.1f} MiB (prior 2 s peak {peak:.1f} MiB)")
    print(f"  process page faults {delta('process_faults')}, read {delta('read_bytes')/1048576:.2f} MiB")


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("case", type=Path, help="HKLBenchmark single client folder, e.g. 01-cpu")
    p.add_argument("--frame", type=int, help="zero-based frame number, defaults to the longest interval")
    p.add_argument("--sqlite", type=Path, help="nsys export --type sqlite output file, defaults to gl.sqlite")
    a = p.parse_args(argv)
    d = a.case
    meta = dict(line.split("=", 1) for line in (d / "result.properties").read_text(encoding="utf8").splitlines() if "=" in line)
    rows = read(d / "frames.csv")
    try:
        i, ends = select(rows, int(meta["traverse.elapsed_ns"]), a.frame)
    except ValueError as error:
        p.error(str(error))
    row = rows[i]
    b, e = ends[i:i + 2]
    print(f"Frame {i}, total {ms(e-b)}")
    for k in FIELDS:
        print(f"  {k:18s}{ms(int(row[k + '_ns']))}")
    status = row["gpu_status"]
    print("GPU timer", ms(int(row["gpu_timestamp_ns"])) if status == "AVAILABLE" else status)
    epoch = int(meta["traverse.start_epoch_ms"]) * 1_000_000
    source = a.sqlite or d / "gl.sqlite"
    if source.is_file():
        db = sqlite3.connect(source.resolve().as_uri() + "?mode=ro", uri=True)
        try:
            epoch = nsight(db, rows, ends, epoch, i)
        except (sqlite3.Error, ValueError) as error:
            p.error(f"Cannot use Nsight export: {error}")
        finally:
            db.close()
    elif a.sqlite:
        p.error("Cannot find the requested SQLite export")
    else:
        print("No Nsight export. Wall-clock alignment is approximate (millisecond precision).")
    begin, end = b + epoch, e + epoch
    print("Approximate UTC start", datetime.datetime.fromtimestamp(begin / 1e9, datetime.timezone.utc).isoformat())
    pauses = d / "pauses.log"
    if pauses.is_file():
        spans = []
        with pauses.open(encoding="utf8") as f:
            for line in f:
                gc = re.match(r'^\[(\d+)ms\].*(GC\(\d+\) Pause .*) ([0-9.]+)ms$', line)
                if gc:
                    stop = 1_000_000 * int(gc[1])
                    duration = round(float(gc[3])*1_000_000)
                    intersect = overlap([(stop-duration, stop)], begin, end)
                    if intersect:
                        print(f"{gc[2]} at {ms(stop-duration-begin)}, duration {ms(duration)}, overlap {ms(intersect)}")
                match = re.match(r'^\[(\d+)ms\].*Safepoint "([^"]+)".*Total: (\d+) ns', line)
                if match:
                    stop = 1_000_000 * int(match[1])
                    spans.append((stop - int(match[3]), stop))
                    if spans[-1][0] < end and stop > begin:
                        # A JNI call can return while a safepoint is pending. A marker
                        # surrounding that call then includes time waiting to reenter Java.
                        fields = re.findall(r"(Reaching safepoint|Cleanup|At safepoint|Leaving safepoint): (\d+) ns", line)
                        parts = ", ".join(f"{name} {ms(int(value))}" for name, value in fields)
                        print(f"Safepoint {match[2]} at {ms(spans[-1][0]-begin)}, total {ms(int(match[3]))}. {parts}")
        print("Logged safepoint overlap", ms(overlap(spans, begin, end)))
    steps = [int(s["elapsed_ns"]) for s in read(d / "route-steps.csv")]
    step = bisect_right(steps, b)
    if step:
        print("After step", step, ms(b - steps[step - 1]))
        if (d / "section-trace.csv").is_file():
            snapshots = [(steps[int(s["step"]) - 1] + int(s["elapsed_ns"]), s) for s in read(d / "section-trace.csv")]
            for label, t in (("before", max((t for t, _ in snapshots if t <= b), default=None)),
                             ("after", min((t for t, _ in snapshots if t >= e), default=None))):
                if t is None:
                    continue
                s = next(s for ts, s in snapshots if ts == t)
                print(f"  {label} at {ms(t-b)}", " ".join(f"{k}={s[k]}" for k in ("chunks", "rendered", "queued", "uploads", "dirty", "uncompiled", "free")))
    if (d / "cpu.csv").is_file():
        operating_system(d / "cpu.csv", begin, end)
    recording = d / "profile.jfr"
    if recording.is_file():
        java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if os.getenv("JAVA_HOME") else "java"
        command = [java, str(Path(__file__).with_name("FrameSamples.java")), str(recording), str(begin), str(end),
                   meta["render_thread_id"]]
        sys.stdout.flush()
        subprocess.run(command, check=True)
    else:
        print("No JFR recording. There are no Java stack samples for this frame.")


if __name__ == "__main__":
    main()
