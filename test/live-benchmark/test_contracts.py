"""Offline checks for the live probe's evidence. Run with unittest discovery."""
from contextlib import redirect_stdout
import csv
import io
import json
from pathlib import Path
import sqlite3
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import compare_frames
import compare_semantics as semantic
from diagnostics import frame
import export_results as evidence
import run
import section_timing as timing
import workspace


class TestWorkspace(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        private = patch.object(workspace, 'WORK', self.root / 'work')
        private.start()
        self.addCleanup(private.stop)

    def test_other_runs_are_reported_only_after_their_owner_exits(self):
        with workspace.temporary_work() as active:
            orphan = workspace.WORK / 'other'
            orphan.mkdir()
            (orphan / '.active').touch()
            self.assertEqual([orphan], list(workspace.leftovers()))
            self.assertTrue(active.exists())
        self.assertFalse(active.exists())
        self.assertTrue(orphan.exists())
        with workspace.client_slot():
            with self.assertRaises(RuntimeError), workspace.client_slot():
                self.fail('Concurrent client accepted')

    def test_unconfirmed_client_exit_preserves_the_private_directory(self):
        with self.assertRaisesRegex(RuntimeError, 'exit not confirmed'):
            with workspace.temporary_work() as path:
                (path / '.live-client').touch()
        self.assertEqual([path], list(workspace.leftovers()))

    def simulate(self, *extra, stop=None):
        world = self.root / 'world'
        world.mkdir()
        (world / 'level.dat').write_bytes(b'input')
        source = self.root / 'candidate.jar'
        source.write_bytes(b'first')
        results = self.root / 'report'
        args = ['run.py', '--out', str(results), '--world', str(world), '--variant', 'test='+str(source),
                '--prism', str(self.root), '--java-home', str(self.root), '--hkl-api', str(source),
                '--compile-mc', str(source), *extra]

        def probe(config, folder, libs):
            jar = folder / 'hostperf.jar'
            jar.write_bytes(b'probe')
            return jar

        def client(config, folder, record, jar, *unused):
            # Simulate the next build replacing the public jar after SNAPSHOT_READY.
            source.write_bytes(b'second')
            frozen = Path(record['jar'])
            self.assertEqual(b'first', frozen.read_bytes())
            case = folder / record['case']
            mods = case / 'mods'
            mods.mkdir(parents=True)
            for item in (jar, frozen):
                (mods / item.name).write_bytes(item.read_bytes())
            if stop:
                (case / 'console.log').write_bytes(b'x' * 20000)
                raise stop
            return [dict(case=case.name, fps=100)]

        with patch('sys.argv', args), patch.object(run, 'runtime', return_value=([],)), \
                patch.object(run, 'prepare_probe', probe), patch.object(run, 'run_client', client), \
                redirect_stdout(io.StringIO()):
            run.main()
        self.assertEqual(b'input', (world / 'level.dat').read_bytes())
        self.assertEqual(b'second', source.read_bytes())
        return results

    def test_distance_override_preserves_legacy_comparisons(self):
        results = self.simulate('--distance', '16')
        options = json.loads((results / 'manifest.json').read_text(encoding='utf8'))['options'].splitlines()
        self.assertIn('renderDistance:16', options)
        self.assertIn('simulationDistance:16', options)

    def test_default_snapshot_retains_only_the_report(self):
        results = self.simulate()
        options = json.loads((results / 'manifest.json').read_text(encoding='utf8'))['options'].splitlines()
        self.assertIn('renderDistance:32', options)
        self.assertIn('simulationDistance:32', options)
        self.assertEqual({'manifest.json', 'summary.csv'}, {p.name for p in results.iterdir()})
        self.assertFalse(list(workspace.WORK.iterdir()))
        jar = self.root / 'candidate.jar'
        with self.assertRaisesRegex(ValueError, 'no matching'):
            workspace.check_snapshot(results, 'test', jar)
        jar.write_bytes(b'first')
        self.assertEqual(run.digest(jar), workspace.check_snapshot(results, 'test', jar))
        with self.assertRaisesRegex(ValueError, '--keep-evidence'):
            compare_frames.load(results, set(), None)

    def test_opt_in_comparison_keeps_the_installed_snapshot(self):
        results = self.simulate('--keep-evidence')
        self.assertEqual(b'first', (results / '01-test/mods/candidate.jar').read_bytes())

    def test_interrupt_retains_a_bounded_log_and_releases_the_slot(self):
        with self.assertRaises(KeyboardInterrupt):
            self.simulate(stop=KeyboardInterrupt())
        with self.assertRaisesRegex(ValueError, 'No completed'):
            workspace.check_snapshot(self.root / 'report', 'test', self.root / 'candidate.jar')
        self.assertEqual(16384, (self.root / 'report/failure.log').stat().st_size)
        self.assertFalse(list(workspace.WORK.iterdir()))
        with workspace.client_slot():
            pass


def one_leg(number=1):
    prefix = f'traverse.section.leg{number}.'
    times = dict(queue=80, admission=12, dependencies=51, lightWait=1, neighborWait=50, capture=9,
                 executor=8, build=20, publishWait=16, uploadBatch=9, firstVisible=130, afterCaptureStart=67)
    return {prefix + phase + suffix: str(value)
            for phase, time in times.items()
            for suffix, value in (('Count', 1), ('Ns', time), ('P50Ns', time), ('P95Ns', time))}


class FrameTrace(unittest.TestCase):
    @staticmethod
    def rows():
        rows = []
        for i, duration in enumerate([3_000_000, 411_704_100, 2_100_000]):
            parts = {key+'_ns': '0' for key in frame.FIELDS}
            parts.update(level_wall_ns=str(duration-2_000_000), swap_ns='1999000', after_swap_ns='1000')
            rows.append(dict(phase='traverse', frame=str(i), interval_ns=str(duration),
                             render_wall_ns=parts['level_wall_ns'], **parts))
        return rows

    def test_select_exact_frame_and_reject_misaligned_records(self):
        rows = self.rows()
        total = sum(int(row['interval_ns']) for row in rows)
        self.assertEqual((1, [0, 3_000_000, 414_704_100, total]), frame.select(rows, total))
        self.assertEqual(0, frame.select(rows, total, 0)[0])
        for bad in (-1, 3):
            with self.assertRaises(ValueError):
                frame.select(rows, total, bad)
        with self.assertRaises(ValueError):
            frame.select(rows[:-1], total)
        with self.assertRaises(ValueError):
            frame.select(rows[::-1], total)
        rows[1]['render_wall_ns'] = '1000000'
        with self.assertRaises(ValueError):
            frame.select(rows, total)

    def test_nested_pauses_are_clipped_and_counted_once(self):
        self.assertEqual(60, frame.overlap([(12, 20), (80, 101), (50, 75), (0, 25), (60, 95)], 10, 95))
        self.assertEqual(0, frame.overlap([(5, 10), (95, 103)], 10, 95))

    def test_align_swap_return_and_reject_an_unrelated_context(self):
        rows = self.rows()
        _, ends = frame.select(rows, 416_804_100)
        db = sqlite3.connect(':memory:')
        self.addCleanup(db.close)
        db.executescript("""
            CREATE TABLE StringIds(id INTEGER, value TEXT);
            INSERT INTO StringIds VALUES (4,'SwapBuffers');
            CREATE TABLE OPENGL_API(end INTEGER, globalTid INTEGER, nameId INTEGER);
            INSERT INTO OPENGL_API VALUES (1000, 3, 4);
        """)
        db.executemany("INSERT INTO OPENGL_API VALUES (?, 7, 4)",
                       [(ns + 12_000_000 - 1000,) for ns in ends[1:]])
        with redirect_stdout(io.StringIO()):
            self.assertEqual((12_000_000, 7, [0, 0, 0]), frame.align(db, rows, ends, 12_200_000))
        with self.assertRaisesRegex(ValueError, "clocks"):
            frame.align(db, rows, ends, 1_012_000_000)
        db.execute("UPDATE OPENGL_API SET globalTid=23 WHERE end=(SELECT max(end) FROM OPENGL_API)")
        with self.assertRaisesRegex(ValueError, "concurrent"):
            frame.align(db, rows, ends, 12_200_000)


class FrameEvidence(unittest.TestCase):
    def test_timer_matches_the_jar_and_effective_host_options(self):
        args = SimpleNamespace(competing_hook=False, competing_frame=False,
                               host_property=['optimized=true'], variant_properties={'base': ['fullFrame=false']})
        with TemporaryDirectory() as folder:
            jar = Path(folder) / 'host.jar'
            host = dict(type='host', name='full', jar=jar, addons=[])

            def enabled(**overrides):
                case = dict(host, **overrides)
                return run.uses_frame_timer(args, case, run.host_properties(args, case))

            with ZipFile(jar, 'w') as archive:
                archive.writestr('other.class', b'')
            self.assertFalse(enabled())
            with ZipFile(jar, 'a') as archive:
                archive.writestr(run.FRAME_RUNTIME, b'')
            self.assertTrue(enabled())
            self.assertFalse(run.uses_window_timer(enabled(), jar, False))
            with ZipFile(jar, 'a') as archive:
                archive.writestr(run.CLIENT_WINDOW, b'')
            self.assertTrue(run.uses_window_timer(enabled(), jar, False))
            self.assertFalse(run.uses_window_timer(enabled(), jar, True))
            self.assertFalse(run.uses_window_timer(enabled(name='base'), jar, False))
            self.assertFalse(enabled(name='base'))
            self.assertFalse(enabled(type='vanilla'))
            self.assertFalse(enabled(addons=[dict(id='sodium')]))
            args.competing_frame = True
            self.assertFalse(enabled())

    def test_native_replay_missing_layers_and_changed_pixels_fail(self):
        with TemporaryDirectory() as folder:
            reference, host = Path(folder) / 'reference', Path(folder) / 'host'
            for case in (reference, host):
                case.mkdir()
                (case / 'frame-owner.txt').write_text('native')
                (case / 'frame-order.txt').write_text('\n'.join(semantic.FRAME_CASES))
                for name in semantic.FRAME_CASES:
                    (case / f'frame-{name}.png').write_bytes(b'\x89PNG\r\n\x1a\n' + name.encode())
            with self.assertRaisesRegex(ValueError, 'owner'):
                semantic.check_frame(reference, host, 'host')
            (host / 'frame-owner.txt').write_text('host')
            with redirect_stdout(io.StringIO()):
                semantic.check_frame(reference, host, 'host')
            (host / 'frame-screen.png').write_bytes(b'changed')
            with self.assertRaisesRegex(ValueError, 'screen'):
                semantic.check_frame(reference, host, 'host')
            (host / 'frame-order.txt').write_text('play')
            with self.assertRaisesRegex(ValueError, 'order'):
                semantic.check_frame(reference, host, 'host')


class PairedEvidence(unittest.TestCase):
    def test_swap_and_poll_spans_belong_to_the_longest_whole_frame(self):
        old = dict(frame='10', interval_ns='100', render_wall_ns='40', level_wall_ns='30',
                   gpu_status='NOT_REQUESTED', gpu_timestamp_ns='')
        sample = compare_frames.frame_components(old)
        self.assertNotIn('worst_swap_ms',compare_frames.breakdown([sample], [100]))
        row = dict(old, before_render_ns='1', after_render_ns='2', first_poll_ns='3',
                   replay_ns='4', swap_ns='44', after_swap_ns='6')
        second = dict(row, interval_ns='90', swap_ns='45', after_swap_ns='0', replay_ns='0', before_render_ns='0')
        report = compare_frames.breakdown([compare_frames.frame_components(f) for f in (row,second)], [100,90])
        self.assertEqual(44/1e6,report['worst_swap_ms'])
        self.assertEqual(3/1e6,report['worst_first_poll_ms'])
        split = dict(row, before_level_ns='7', after_level_ns='3')
        report = compare_frames.breakdown([compare_frames.frame_components(split)], [100])
        self.assertEqual(7/1e6, report['before_level_p50'])
        self.assertEqual(3/1e6, report['worst_after_level_ms'])
        for invalid in (dict(split, before_level_ns='8'), dict(split, before_level_ns='-1', after_level_ns='11'),
                        dict(row, after_level_ns='10'), dict(old, before_level_ns='7', after_level_ns='3')):
            with self.assertRaises(ValueError):
                compare_frames.frame_components(invalid)
        for invalid in (dict(row, swap_ns='45'),dict(row, replay_ns='-1', after_swap_ns='11'),dict(old,swap_ns='60')):
            with self.assertRaises(ValueError):
                run.outside_times(invalid)

    def test_tail_keeps_the_world_span_of_the_same_frame(self):
        frames = [(1_000_000, 900_000, None, False)] * 99 + [
            (2_000_000, 1_000_000, None, False), (9_000_000, 8_000_000, None, False)]
        span = [1_000_000] * 99 + [30_000_000, 10_000_000]
        row = compare_frames.breakdown(frames, span)
        self.assertEqual((50, 4.5, 14.5), (row['low1_fps'], row['tail_lvl_ms'], row['tail_out_ms']))
        self.assertEqual((30, 1, 28), (row['worst_ms'], row['worst_lvl_ms'], row['worst_out_ms']))
        self.assertEqual(1000, compare_frames.breakdown(frames[:1], span[:1])['low1_fps'])
        with self.assertRaises(ValueError):
            compare_frames.breakdown(frames, span[:-1])

    def test_first_cycle_order_and_noise_match_the_comparison(self):
        clients = ['base','fast','copy']
        manifest = dict(short_warmup=False, matched_display='off',
                        runs=[dict(name=n, cycle=1, status='PASS') for n in clients])
        def result(name):
            return dict(fixed=dict(fps=200 if name=='fast' else 100, p50_ms=1,p95_ms=2,p99_ms=3))
        cycles = [{n:result(n) for n in clients[::(1 if i%2==0 else -1)]} for i in range(6)]
        table = list(evidence.contrasts('set',manifest,cycles,('base','copy')))
        self.assertEqual(len(table),4)
        self.assertEqual((table[0]['before'],table[0]['after']),('base','fast'))
        self.assertEqual(table[0]['outcome'],'GAIN')
        self.assertEqual(table[0]['ab_pct'],100.0)
        self.assertEqual(table[1]['outcome'],'INCONCLUSIVE')
        manifest['short_warmup'] = True
        self.assertEqual(next(evidence.contrasts('set',manifest,cycles,('base','copy')))['outcome'],'EXPLORATORY')


class WorkEvidence(unittest.TestCase):
    def test_phase_cost_uses_verified_frame_count_and_preserves_missing_values(self):
        props = {'traverse.thread_cpu_ns':'39','traverse.thread_allocated_bytes':'0'}
        sample = evidence.phase_cost('traverse', 2, props, [])
        self.assertEqual((39, 0, ''), (sample['cpu_ns'], sample['allocated_bytes'], sample['callbacks']))
        other = evidence.phase_cost('fixed', 3, {}, [])
        self.assertEqual(('', ''), (other['cpu_ns'], other['allocated_bytes']))
        with self.assertRaises(ValueError):
            evidence.phase_cost('traverse', 3, props, [dict(phase='traverse', frames=2)])

    def test_boundary_deltas_cover_every_world_stage(self):
        props = {'fixed.host.frames':'19','fixed.host.callbacks':'190',
                 'fixed.host.handoffs':'117','fixed.host.submissions':'153'}
        self.assertEqual(list(evidence.work_samples(props)), [
            dict(phase='fixed', frames=19, callbacks=190, handoffs=117, submissions=153)])
        for key, value in [('frames',0),('callbacks',191),('handoffs',191),('submissions',0)]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                list(evidence.work_samples({**props, 'fixed.host.'+key:str(value)}))

    def test_installation_or_a_startup_message_alone_does_not_prove_ownership(self):
        with TemporaryDirectory() as folder:
            case = Path(folder)
            (case / 'logs').mkdir()
            (case / 'logs/latest.log').write_text('HaikalatHost owns renderLevel', encoding='utf8')
            self.assertEqual(evidence.owner(case,'host',{},[]),'unconfirmed')
            self.assertEqual(evidence.owner(case,'host',{},[{'frames':19}]),'reremake')
            self.assertEqual(evidence.owner(case,'sodium',{'sodium.visible':'0'},[]),'unconfirmed')
            self.assertEqual(evidence.owner(case,'sodium',{'sodium.visible':'1'},[]),'sodium')


class Timings(unittest.TestCase):
    def test_no_counter_is_not_a_zero_duration(self):
        self.assertEqual(timing.phase_rows({'traverse.section.queueCount': 1}, 2), [])

    def test_return_leg_is_independent(self):
        props = {**one_leg(), **one_leg(2)}
        props['traverse.section.leg2.buildP50Ns'] = '10'
        rows = [r for r in timing.phase_rows(props, 2) if r['metric'] == 'build']
        self.assertEqual([r['leg'] for r in rows], [1, 2])
        self.assertEqual([r['p50_ms'] for r in rows], [20 / 1e6, 10 / 1e6])

    def test_optional_last_rejection_must_cover_the_same_windows(self):
        props = one_leg()
        prefix = 'traverse.section.leg1.'
        for k, ns in (('blockedThrough', 45), ('retryWindow', 6)):
            for suffix in ('Count', 'Ns', 'P50Ns', 'P95Ns'):
                props[prefix+k+suffix] = 1 if suffix == 'Count' else ns
        rows = timing.phase_rows(props, 1)
        self.assertEqual(6 / 1e6, next(r['p95_ms'] for r in rows if r['metric'] == 'retryWindow'))
        with self.assertRaises(ValueError):
            timing.phase_rows({**props, **one_leg(2)}, 2)
        for k, ns in (('lastNeighborCheck', 6), ('notificationLag', 5)):
            for suffix in ('Count', 'Ns', 'P50Ns', 'P95Ns'):
                props[prefix+k+suffix] = 1 if suffix == 'Count' else ns
        self.assertEqual(len(rows)+2,len(timing.phase_rows(props,1)))
        with self.assertRaises(ValueError):
            timing.phase_rows({**props,prefix+'notificationLagNs':7},1)
        for k, ns in zip(timing.ARRIVAL, (1, 2, 2)):
            for suffix in ('Count', 'Ns', 'P50Ns', 'P95Ns'):
                props[prefix+k+suffix] = 1 if suffix == 'Count' else ns
        self.assertEqual(len(rows)+5,len(timing.phase_rows(props,1)))
        for k, v in [('schedulerWaitCount', 2), ('beforeSchedulerNs', 5)]:
            with self.assertRaises(ValueError):
                timing.phase_rows({**props,prefix+k:v},1)
        props[prefix+'retryWindowNs'] = 8
        with self.assertRaises(ValueError):
            timing.phase_rows(props, 1)

    def test_partial_interval_never_implies_full_percentiles(self):
        props = one_leg()
        prefix = 'traverse.section.leg1.uploadBatch'
        props[prefix+'Retained'] = 0
        del props[prefix+'P50Ns'], props[prefix+'P95Ns']
        row, = [r for r in timing.phase_rows(props, 1) if r['metric'] == 'uploadBatch']
        self.assertEqual((row['count'], row['retained'], row['p95_ms']), (1, 0, ''))

    def test_interval_integrity(self):
        for key, value in [('neighborWaitNs', 100), ('queueNs', 81), ('admissionNs', 16),
                           ('executorCount', 2), ('captureRetained', 2), ('buildP50Ns', -10),
                           ('firstVisibleCount', 4)]:
            with self.subTest(metric=key), self.assertRaises(ValueError):
                timing.phase_rows({**one_leg(), 'traverse.section.leg1.'+key: value}, 1)
        with self.assertRaises(ValueError):
            timing.phase_rows(one_leg(), 2)
        with self.assertRaises(ValueError):
            timing.phase_rows({**one_leg(), **one_leg(2)}, 1)

    def test_worker_and_visibility_must_really_be_idle(self):
        base = dict(chunks=20, loads=1, unloads=1, reported_ready=1, free=4, queued=0, uploads=0,
                    dirty=0, uncompiled=0, added=0, removed=0)
        for field, value in {'free': 3, 'queued': 1, 'uncompiled': 1, 'dirty': 1, 'uploads': 1, 'reported_ready': 0}.items():
            with self.subTest(field=field):
                self.assertEqual(timing.idle_window([{**base, field: value}, base], 4, 20), (0, 1))
        self.assertEqual(timing.idle_window([base], 4, 21), (0, None))
        late = dict(base, added=1)
        self.assertEqual(timing.idle_window([base, late], 4, 20, final_set=True), (0, 1))

    def test_stop_only_on_both_orders_at_one_display_state(self):
        counts = {}
        on, off = dict(display='on'), dict(display='off')
        for rows, cycle in [([off], 0), ([on], 1), ([off, on], 1), ([], 1), ([off], 2)]:
            self.assertIsNone(run.matched_display_orders(counts, rows, cycle, 1))
        self.assertEqual(run.matched_display_orders(counts, [off, off], 3, 1), 'off')
        self.assertEqual(counts, {'on': [0, 1], 'off': [2, 1]})


class Evidence(unittest.TestCase):
    def setUp(self):
        self.temp = TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.log = self.root / 'console.log'
        self.stdout = redirect_stdout(io.StringIO())
        self.stdout.__enter__()
        self.addCleanup(self.stdout.__exit__, None, None, None)

    def test_renderer_handoff_needs_a_named_owner_and_no_host_activity(self):
        current = 'HaikalatHost leaves world rendering to sodium'
        old = 'Haikalat render hooks disabled because sodium owns the renderer'
        for line in (current, old):
            self.log.write_text(line)
            semantic.check_renderer_owner(self.root, 'sodium')
        for line in ('', current+'fork', current+'\nHaikalatHost owns renderLevel,',
                     current+'\nHaikalatHost world frames=42', old+'\nHaikalat terrain totals:',
                     current+'\nHaikalatHost leaves world rendering to iris'):
            self.log.write_text(line)
            with self.assertRaises(ValueError):
                semantic.check_renderer_owner(self.root, 'sodium')

    def test_renderer_handoff_rejects_one_host_stage_even_with_a_yield_log(self):
        before, after = self.root / 'reference', self.root / 'host'
        before.mkdir()
        after.mkdir()
        (self.root / 'manifest.json').write_text('{}')
        trace = ''.join(f'HOSTPERF WORLD_STAGE {label} {event} 0\n'
                        for label in semantic.CHECKPOINTS for event in range(1, 12))
        (before / 'console.log').write_text(trace)
        log = after / 'console.log'
        expected = 'HaikalatHost leaves world rendering to sodium\n' + trace
        log.write_text(expected)
        semantic.check_renderer_owner(after, 'sodium', before)
        log.write_text(expected.replace(' 2 0\n', ' 2 3\n', 1))
        with self.assertRaises(ValueError):
            semantic.check_renderer_owner(after, 'sodium', before)

    def test_actors_require_joint_parity_and_coverage(self):
        ref = self.root / 'before'
        ref.mkdir()
        poses = ''.join(f'HOSTPERF BIPED {i} [{i}, -2, 3, 4, 5]\n' for i in range(4))
        (ref/'console.log').write_text(poses)
        route = ''.join(f'coverage animation type=net.minecraft.client.model.{name}Model handled={n} external=0\n'
                        for name, n in [('Player', 8), ('Skeleton', 8), ('Zombie', 4), ('Elytra', 8)])
        text = poses+route
        self.log.write_text(text)
        semantic.check_actors(ref, self.root)
        for bad in (text.replace('handled=8', 'handled=7'), text.replace('external=0', 'external=1'),
                    text.replace('ElytraModel', 'OtherModel'), text.replace('-2', '2'),
                    text.replace('BIPED 0', 'BIPED 1')):
            self.log.write_text(bad)
            with self.assertRaises(ValueError):
                semantic.check_actors(ref, self.root)

    def test_creatures_require_each_model_and_its_pose(self):
        ref = self.root / 'before'
        ref.mkdir()
        poses = ''.join(f'HOSTPERF CREATURE {i} [{i}, 3, -1, 4, 5]\n' for i in range(4))
        (ref/'console.log').write_text(poses)
        route = ''.join(f'coverage animation type=net.minecraft.client.model.{name}Model handled={n} external=0\n'
                        for name, n in [('Creeper', 4), ('Villager', 8), ('Spider', 8)])
        text = poses+route
        self.log.write_text(text)
        semantic.check_actors(ref, self.root, creatures=True)
        for bad in (text.replace('SpiderModel', 'Unknown'), text.replace('external=0', 'external=1'),
                    text.replace('CREATURE', 'BIPED'), text.replace('-1', '1')):
            self.log.write_text(bad)
            with self.assertRaises(ValueError):
                semantic.check_actors(ref, self.root, creatures=True)

    def test_genuine_gpu_work_and_lossless_storage_accounting(self):
        line = ('HaikalatHost world frames=4 events=40 modelUploads=2 modelInstances=10 modelGroups=4 '
                'modelVertices=128 modelBytes=960 faceDispatches=7 faceReuses=3 packedQuads=20 '
                'terrainQuads=50 packedExtraBytes=160 vertexUploadBytes=5120\n')
        self.log.write_text(line)
        semantic.check_gpu_work(self.root, faces=True, models=True)
        semantic.check_packed(self.root)
        for field in ('modelUploads', 'modelInstances', 'modelGroups', 'modelVertices', 'modelBytes',
                      'faceDispatches', 'faceReuses'):
            self.log.write_text(line.replace(field+'=', 'absent='))
            with self.assertRaises(ValueError):
                semantic.check_gpu_work(self.root, faces=True, models=True)
        for before, after in [('160', '159'), ('160', '640'), ('5120', '5192')]:
            self.log.write_text(line.replace(before, after))
            with self.assertRaises(ValueError):
                semantic.check_packed(self.root)

    def test_graph_producers_are_bounded_by_their_consumers(self):
        fields = dict(frames=4, events=40, faceDispatches=11, faceReuses=4,
                      worldPlans=9, submits=16, indirectPasses=18, indirectUpdates=7)
        def check(**changes):
            summary = ' '.join(f'{k}={v}' for k, v in (fields | changes).items() if v is not None)
            self.log.write_text('HaikalatHost world '+summary+'\n')
            semantic.check_gpu_work(self.root, faces=True)
        check()
        for bad in (dict(worldPlans=None), dict(worldPlans=17), dict(indirectPasses=21),
                    dict(indirectUpdates=0), dict(indirectUpdates=19), dict(indirectPasses=None)):
            with self.assertRaises(ValueError):
                check(**bad)

    def test_missing_changed_or_extra_optional_libraries_are_detected(self):
        mods = self.root/'mods'
        mods.mkdir()
        probe, library = mods/'hostperf.jar', mods/'service.jar'
        probe.write_bytes(b'probe')
        library.write_bytes(b'asm')
        manifest = dict(hostperf_sha256=run.digest(probe))
        record = dict(addons=[], libraries=[dict(jar=r'D:\source\service.jar', sha256=run.digest(library))])
        run.verify_installed(self.root, manifest, record)
        for payload in [None, b'replaced']:
            if payload is None:
                library.unlink()
            else:
                library.write_bytes(payload)
            with self.assertRaises(ValueError):
                run.verify_installed(self.root, manifest, record)
        with self.assertRaises(ValueError):
            run.verify_installed(self.root, manifest, dict(addons=[]))

    def test_no_probe_output_in_world(self):
        (self.root/'level.dat').write_bytes(b'fixture')
        (self.root/'session.lock').write_bytes(b'lock')
        self.assertEqual(list(run.fingerprint_world(self.root)), ['level.dat'])
        with self.assertRaises(ValueError):
            run.output_directory(self.root/'results', self.root)

    def test_legacy_storage_and_malformed_current_sample(self):
        old = dict(vStorage=4, vLive=4, iStorage=2, iLive=1, sourceVertex=4, sourceIndex=1, vReplica=4, iReplica=1)
        run.validate_terrain_storage(self.root, old)
        for bad in [dict(fenceIssued=1), dict(vLive=7), dict(iLive=-1), dict(uploadBytes=4)]:
            with self.subTest(fields=bad), self.assertRaises(RuntimeError):
                run.validate_terrain_storage(self.root, {**old, **bad})

    def test_world_windows_track_deltas_and_conserve_bytes(self):
        start = dict(phase='', start_epoch_ms=0, end_epoch_ms=10, worldStorage=1, nativeDraws=4, groups=1,
                     submissions=4, callbacks=10, worldHandoffs=0, uploadBytes=8, vertexUploadBytes=4,
                     indexUploadBytes=4, vertexWrites=1, indexWrites=1, fenceIssued=2, fenceComplete=1, retiringBatches=1)
        end = dict(start, phase='fixed', start_epoch_ms=10, end_epoch_ms=20, nativeDraws=9)
        run.write_world_boundaries(self.root, [start, end])
        with (self.root/'world-boundaries.csv').open(newline='') as src:
            row, = list(csv.DictReader(src))
        self.assertEqual((row['nativeDraws'], row['uploadBytes']), ('5', '0'))
        for bad in [dict(nativeDraws=3), dict(worldHandoffs=3), dict(retiringBatches=3), dict(uploadBytes=7)]:
            with self.subTest(fields=bad), self.assertRaises(RuntimeError):
                run.write_world_boundaries(self.root, [start, {**end, **bad}])

    def test_object_limit_cannot_cover_alpha_or_truncation(self):
        self.assertEqual(semantic.object_rgb_delta(bytes(4), bytes([1, 0, 2, 0])), 2)
        for other in [bytes(3), bytes(8), bytes([0, 0, 0, 1])]:
            with self.assertRaises(ValueError):
                semantic.object_rgb_delta(bytes(4), other)

    def test_rebuild_and_sparse_update_are_separate_claims(self):
        line = 'HOSTPERF EDITS count=4 patchedRows=4 rebuilds=0\n'
        self.log.write_text(line*4)
        semantic.check_edits(self.root, True)
        self.log.write_text(line*3+'HOSTPERF EDITS count=4 patchedRows=0 rebuilds=4\n')
        semantic.check_edits(self.root, False)
        with self.assertRaises(ValueError):
            semantic.check_edits(self.root, True)
        self.log.write_text(line*3)
        with self.assertRaises(ValueError):
            semantic.check_edits(self.root, False)

    def test_fences_and_observed_counts_must_balance(self):
        line = ('HaikalatHost world frames=3 events=30 slotA=2 slotB=1 slotIssued=3 slotComplete=3 '
                'slotWrites=4 slotBytes=200 slotPeak=100 slotTimeouts=0 slotWaits=1 slotWaitNs=20 '
                'slotSpills=0 packedQuads=43 terrainQuads=50\n')
        self.log.write_text(line)
        semantic.check_slots(self.root)
        semantic.check_packed(self.root)
        for peak, shares in [(4,1),(2,3),(1,1)]:
            self.log.write_text(line.rstrip()+f' slotPendingPeak={peak} slotShared={shares}\n')
            with self.assertRaises(ValueError):
                semantic.check_slots(self.root)
        self.log.write_text(line)
        for a, b in [('events=30', 'events=29'), ('slotComplete=3', 'slotComplete=2'),
                     ('slotTimeouts=0', 'slotTimeouts=1'), ('slotB=1', 'slotB=0')]:
            self.log.write_text(line.replace(a, b))
            with self.subTest(field=a), self.assertRaises(ValueError):
                semantic.check_slots(self.root)
        self.log.write_text(line.replace('packedQuads=43', 'packedQuads=51'))
        with self.assertRaises(ValueError):
            semantic.check_packed(self.root)

    def test_reference_verifies_installed_probe_and_libraries(self):
        def case(label, probe=b'identical', graphics=False):
            folder = self.root/label/'sample'
            mods = folder/'mods'
            mods.mkdir(parents=True)
            with ZipFile(mods/'hostperf.jar','w') as jar:
                jar.writestr('test.class',probe)
            record = dict(case='sample',status='PASS',addons=[],type='vanilla')
            if label != 'baseline':
                record.update(type='host', libraries=[])
                for jar in ['host.jar', 'asm.jar']:
                    (mods/jar).write_bytes(jar.encode())
                    digest = dict(jar=jar, sha256=run.digest(mods/jar))
                    if jar=='host.jar':
                        record.update(digest)
                    else:
                        record['libraries'].append(digest)
            data = dict(verify_semantics=True, runs=[record], switch_graphics=graphics,
                        hostperf_sha256=run.digest(mods/'hostperf.jar'))
            (folder.parent/'manifest.json').write_text(json.dumps(data))
            return folder
        baseline, host = case('baseline'), case('host')
        self.assertTrue(semantic.check_reference(baseline, host))
        for bad in [case('probe',b'changed'),case('quality', graphics=True)]:
            with self.assertRaises(ValueError):
                semantic.check_reference(baseline, bad)
        (host/'mods'/'asm.jar').write_bytes(b'different')
        with self.assertRaises(ValueError):
            semantic.check_reference(baseline, host)


if __name__ == '__main__':
    unittest.main()
