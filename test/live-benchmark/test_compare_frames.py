"""Small deterministic checks for the paired frame report. No GL or game files required."""
import csv
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compare_frames import classify, frame_components, load, matched_cycles, travel_samples, verify_intervals
from compare_semantics import check_residency, check_tripwire
from display_state import during
from run import matched_display_orders, output_directory, route_steps, summarize_terrain, validate_terrain_storage, verify_renderer


class PairedReportTest(unittest.TestCase):
    def test_first_run_uses_an_absolute_output_even_before_the_parent_exists(self):
        with TemporaryDirectory(dir='.') as root:
            local = Path(root).resolve().relative_to(Path.cwd().resolve())
            world = local / 'input'
            world.mkdir()
            path = output_directory(local / 'run' / 'first', world)
            self.assertTrue(path.is_absolute())
            self.assertEqual(local.resolve() / 'run' / 'first', path)
            self.assertFalse(path.exists())
            with self.assertRaisesRegex(ValueError, 'inside'):
                output_directory(world / 'run' / 'first', world)

    def test_gpu_sample_status_and_value_must_agree(self):
        row = dict(render_wall_ns='975600', level_wall_ns='310200', gpu_status='AVAILABLE',
                   gpu_timestamp_ns='712000', frame='0')
        self.assertEqual((975600, 310200, 712000, True), frame_components(row))
        for status, value in [('AVAILABLE', ''), ('NOT_REQUESTED', '123'), ('SKIPPED', '1'),
                              ('MISSING', ''), ('FAILED', ''), ('AVAILABLE', '-1')]:
            with self.assertRaises(ValueError):
                frame_components(dict(row, gpu_status=status, gpu_timestamp_ns=value))

    def test_balanced_order_stopping_rule_counts_only_complete_constant_displays(self):
        counts = {}
        for cycle, state in enumerate(['on', 'off', 'mixed', 'unknown', 'off', 'off', 'on', 'off']):
            self.assertIsNone(matched_display_orders(counts, [{'display': state}] * 4, cycle, 2))
        self.assertIsNone(matched_display_orders(counts, [{'display': 'on'}, {'display': 'off'}], 8, 2))
        self.assertEqual({'on': [2, 0], 'off': [1, 3]}, counts)
        self.assertEqual('off', matched_display_orders(counts, [{'display': 'off'}] * 4, 10, 2))

    def test_balanced_report_discards_an_entire_cycle_even_for_an_unselected_control(self):
        cycles = {i: {label: {phase: dict(display='off', case=i) for phase in ('fixed', 'turn')}
                      for label in ('old', 'new', 'control')} for i in range(1, 9)}
        cycles[2]['control']['fixed']['display'] = 'on'
        cycles[4]['new']['turn']['display'] = 'mixed'
        chosen = matched_cycles(cycles, 'off', 2)
        self.assertEqual([1, 3, 6, 8], [c['old']['turn']['case'] for c in chosen])
        with self.assertRaisesRegex(ValueError, 'balanced'):
            matched_cycles(cycles, 'off', 3)

    def test_mdi_counters_check_offset_only_updates_and_stride(self):
        pattern = ('Haikalat terrain totals: native_draws=10 vanilla_draws=0 submissions=3 mode=mdi '
                   'cull_submissions=0 reused_runs=1 reused_draws=4 encoded_bytes={} rebased_draws=2 '
                   'early_flushes=1 empty_tripwire=1 offset_stride={}\n'
                   'Haikalat terrain layer: layer=cutout native_draws=3 vanilla_draws=0 submissions=1\n')
        with TemporaryDirectory() as root:
            case = Path(root) / 'candidate'
            case.mkdir()
            (case.parent / 'manifest.json').write_text('{"camera_step": true}', encoding='utf8')
            for stride in (12, 16):
                # Four full records, two offset-only updates, four complete hits.
                encoded = 4 * (20 + stride) + 2 * stride
                (case / 'console.log').write_text(pattern.format(encoded, stride), encoding='utf8')
                check_residency(case, camera_step=True, early_flush=True)
                (case / 'console.log').write_text(pattern.format(encoded + 4, stride), encoding='utf8')
                with self.assertRaises(ValueError):
                    check_residency(case)

    def test_matched_empty_images_alone_cannot_prove_the_tripwire_path(self):
        with TemporaryDirectory() as root:
            ref, current = Path(root) / 'vanilla', Path(root) / 'candidate'
            for case in (ref, current):
                case.mkdir()
                (case / 'tripwire-geometry.csv').write_text(
                    'checkpoint,vertices_submitted\ninitial,0\nresized,0\nreloaded,0\nsecond-world,0\n',
                    encoding='utf8')
            with self.assertRaises(ValueError):
                check_tripwire(ref, current, False)

    def test_rare_spans_have_separate_conditional_and_per_frame_costs(self):
        with TemporaryDirectory() as root:
            frames = [dict(phase='turn', frame=str(n)) for n in range(4)]
            with (Path(root) / 'terrain-timing.csv').open('w', newline='', encoding='utf8') as file:
                fields = ('phase', 'frame', 'solid', 'cutout_mipped', 'cutout', 'translucent', 'tripwire',
                          'setup_render', 'apply_frustum', 'compile_sections', 'section_uploads')
                writer = csv.DictWriter(file, fieldnames=fields)
                writer.writeheader()
                for frame in frames:
                    writer.writerow(dict(frame, solid=10, setup_render=1, compile_sections=1, section_uploads=1,
                                         apply_frustum=200_000 if frame['frame'] == '0' else ''))
            summarize_terrain(Path(root), frames, ['turn'], 0)
            with (Path(root) / 'terrain-layers.csv').open(encoding='utf8') as file:
                row = next(r for r in csv.DictReader(file) if r['layer'] == 'apply_frustum')
            self.assertEqual('0.25', row['cpu_coverage'])
            self.assertEqual('0.05', row['cpu_mean_per_frame_ms'])
            self.assertEqual('0.2', row['cpu_p50_ms'])

    def test_legacy_storage_keeps_distinct_counters_and_current_rows_are_checked(self):
        arena = dict(vLive=8, vStorage=16, iLive=1, iStorage=2)
        old = dict(arena, vReplica=4, iReplica=1, sourceVertex=8, sourceIndex=2)
        validate_terrain_storage('old', old)
        validate_terrain_storage('current', dict(arena, uploadBytes=0, nativeDraws=3, submissions=1))
        for invalid in (arena, dict(old, iLive=3), dict(old, fenceIssued=4),
                        dict(arena, uploadBytes=8, indexUploadBytes=9, nativeDraws=3, submissions=1)):
            with self.assertRaises(RuntimeError):
                validate_terrain_storage('broken', invalid)

    def test_display_changes_during_warmup_or_measurement_cannot_be_pooled(self):
        events = [dict(epoch_ms=1, state='on'), dict(epoch_ms=5, state='off'), dict(epoch_ms=9, state='on')]
        self.assertEqual('unknown', during([], 1, 9))
        self.assertEqual('on', during(events, 1, 4))
        self.assertEqual('off', during(events, 5, 8))
        self.assertEqual('mixed', during(events, 3, 10))
        self.assertEqual('mixed', during(events, 0, 3))
        self.assertEqual('on', during(events, 10, 11))

    def test_fixed_and_turn_share_a_continuous_frame_counter(self):
        with TemporaryDirectory() as root:
            folder = Path(root)
            row = dict(frames=1, fps=500, p50_ms=2, p95_ms=2, p99_ms=2)
            rows = dict(fixed=row, turn=row)
            path = folder / 'frames.csv'
            path.write_text('phase,frame,interval_ns\nfixed,0,2000000\nturn,1,2000000\n', encoding='utf8')
            verify_intervals(folder, rows, .002)
            path.write_text('phase,frame,interval_ns\nfixed,0,2000000\nturn,0,2000000\n', encoding='utf8')
            with self.assertRaisesRegex(ValueError, 'sequence'):
                verify_intervals(folder, rows, .002)

    def test_route_arrival_and_settle_are_separate_from_motion(self):
        with TemporaryDirectory() as root:
            folder = Path(root)
            path = folder / 'route-legs.csv'
            path.write_text('leg,endpoint,rendered_step,arrived_elapsed_ns,stable_elapsed_ns,settled_elapsed_ns,'
                            'ready_checks,rendered_sections,client_chunk_loads,client_chunk_unloads,loaded_chunks\n'
                            '1,east,24,4000000,9000000,3009000000,5,20,4,4,100\n'
                            '2,origin,48,3019000000,3019000000,6019000000,4,15,4,4,100\n', encoding='utf8')
            frames = [2_000_000, 2_000_000, 5_000_000, 3_000_000_000, 10_000_000, 3_000_000_000]

            def read():
                return travel_samples(folder, dict(legs=2, steps=24), frames, dict(case='A', display='on'))

            rows = read()
            self.assertEqual(500, rows['leg 1 east']['fps'])
            self.assertEqual(.009, rows['leg 1 east']['ready_s'])
            self.assertEqual(.005, rows['leg 1 east']['stream_s'])
            self.assertEqual(10, rows['leg 2 origin']['p99_ms'])
            self.assertEqual(0, rows['leg 2 origin']['stream_s'])
            self.assertEqual(.010, rows['leg 2 origin']['ready_s'])
            waiting = (1_000_000_000, 900_000_000, 800_000_000, True)
            samples = [(1500000, 500000, 250000, True), (1000000, 300000, None, True),
                       waiting, waiting, (4000000, 3000000, None, False), waiting]
            detailed = travel_samples(folder, dict(legs=2, steps=24), frames, dict(case='A', display='on'), samples)
            self.assertEqual(1.25, detailed['leg 1 east']['render_p50'])
            self.assertEqual(.4, detailed['leg 1 east']['level_p50'])
            self.assertEqual(.25, detailed['leg 1 east']['gpu_p99'])
            self.assertEqual(50, detailed['leg 1 east']['gpu_pct'])
            self.assertEqual(4, detailed['leg 2 origin']['render_p99'])
            self.assertNotIn('gpu_p50', detailed['leg 2 origin'])
            with self.assertRaises(ValueError):
                travel_samples(folder, dict(legs=2, steps=24), frames, dict(case='A', display='on'), samples[:-1])
            (folder / 'checks.csv').write_text(
                'elapsed_ns,route_step,loaded_chunks,rendered_sections,upload_queue_empty\n'
                '1000000,0,100,99,true\n2000000,12,90,10,false\n4000000,23,92,20,true\n'
                '9000000,23,100,40,true\n3019000000,47,98,12,false\n', encoding='utf8')
            rows = read()
            self.assertEqual(15, rows['leg 1 east']['sections_avg'])
            self.assertEqual(10, rows['leg 1 east']['sections_min'])
            self.assertEqual(50, rows['leg 1 east']['ready_pct'])
            self.assertEqual(12, rows['leg 2 origin']['sections_avg'])
            frames.append(1)
            with self.assertRaisesRegex(ValueError, 'Extra'):
                read()
            frames[1] += 1
            with self.assertRaisesRegex(ValueError, 'boundary'):
                read()

    def test_motion_load_uses_the_first_frame_at_each_waypoint(self):
        with TemporaryDirectory() as root:
            folder = Path(root)
            path = folder / 'route-steps.csv'
            text = ('step,elapsed_ns,loaded_chunks,rendered_sections,upload_queue_empty\n'
                    '1,1000000,80,7,false\n2,3000000,90,13,true\n')
            path.write_text(text, encoding='utf8')
            frames = [1_000_000, 2_000_000, 10_000_000]
            sample = travel_samples(folder, dict(legs=1, steps=2, step_samples=True), frames,
                                    dict(case='A', display='off'))['leg 1 east']
            self.assertAlmostEqual(2e9 / 3_000_000, sample['fps'])
            self.assertEqual(10, sample['sections_avg'])
            self.assertEqual(85, sample['chunks_avg'])
            self.assertEqual(50, sample['ready_pct'])
            self.assertNotIn('ready_s', sample)
            with self.assertRaisesRegex(ValueError, 'Incomplete'):
                route_steps(folder, 3, frames)
            path.write_text(text.replace('3000000', '2000000'), encoding='utf8')
            with self.assertRaisesRegex(ValueError, 'measured frame'):
                route_steps(folder, 2, frames)
            path.write_text(text.replace('2,3000000', '1,3000000'), encoding='utf8')
            with self.assertRaisesRegex(ValueError, 'Invalid'):
                route_steps(folder, 2, frames)

    def test_gl_context_and_applied_sodium_options_are_verified(self):
        sync = dict(type='host', host_properties=['-Dhaikalathost.nvidiaSyncDebug=true'])
        with self.assertRaisesRegex(ValueError, 'synchronous debug'):
            verify_renderer(sync, {'gl.core46': 'true', 'gl.debug_sync': 'false'})
        verify_renderer(sync, {'gl.core46': 'true', 'gl.debug_sync': 'true'})
        with TemporaryDirectory() as root:
            path = Path(root) / 'sodium-options.json'
            path.write_text('{"advanced":{"cpu_render_ahead_limit":6},"performance":'
                            '{"use_no_error_g_l_context":true,"chunk_build_defer_mode":"ALWAYS"}}', encoding='utf8')
            run = dict(type='sodium', config=str(path))
            props = {'gl.core46': 'true', 'sodium.version': 'test', 'sodium.visible': '123',
                     'sodium.advanced.cpuRenderAheadLimit': '6', 'sodium.performance.useNoErrorGLContext': 'true',
                     'sodium.performance.chunkBuildDeferMode': 'ALWAYS'}
            verify_renderer(run, props)
            self.assertEqual('6', run['sodium_settings']['advanced.cpu_render_ahead_limit'])
            for key in ('gl.core46', 'sodium.visible', 'sodium.version', 'sodium.advanced.cpuRenderAheadLimit'):
                with self.assertRaises(ValueError):
                    verify_renderer(run, {k: v for k, v in props.items() if k != key})

    @staticmethod
    def cycles(ratios):
        result = []
        for i, effect in enumerate(ratios):
            labels = [('base', 1), ('copy', 1.02 if i % 2 else .98), ('new', effect)]
            result.append({name: {'turn': {'fps': value, 'p99_ms': value}}
                           for name, value in (reversed(labels) if i % 2 else labels)})
        return result

    def test_both_orders_must_exceed_noise_and_tails_use_lower_is_better(self):
        def verdict(ratios, key='fps', eligible=True, noise=('base', 'copy')):
            return classify(self.cycles(ratios), 'turn', key, ('base', 'new'), noise, eligible)[-1]

        self.assertEqual('GAIN', verdict([1.15] * 6))
        self.assertEqual('REGRESSION', verdict([1.15] * 6, 'p99_ms'))
        self.assertEqual('INCONCLUSIVE', verdict([1.20, .97] * 3))
        self.assertEqual('INCONCLUSIVE', verdict([1.01] * 6))
        self.assertEqual('EXPLORATORY', verdict([1.15] * 5))
        self.assertEqual('EXPLORATORY', verdict([1.15] * 6, eligible=False))
        self.assertEqual('EXPLORATORY', verdict([1.15] * 6, noise=None))

    def test_rejects_changed_controls_wrong_summaries_and_missing_clients(self):
        with TemporaryDirectory() as root:
            folder = Path(root)
            names = {'base', 'copy'}
            manifest = dict(phases=['turn'], runs=[], jfr=False, terrain_timing=False, verify_semantics=False,
                            warmup_s=30, warmup_min_frames=2000, phase_s=.004, focused=True)
            row = dict(scene='turn', frames=2, fps=500, p50_ms=2, p95_ms=2, p99_ms=2, graphics='Fancy',
                       clouds='fancy', gpu='device', gl='driver', java='21', camera='view', fixture='world',
                       warmup_seconds=30, warmup_frames=2050, all_checkpoints_focused='True')
            with (folder / 'summary.csv').open('w', newline='', encoding='utf8') as out:
                writer = csv.DictWriter(out, ['variant', 'case', *row])
                writer.writeheader()
                for name in sorted(names):
                    manifest['runs'].append(dict(name=name, case=name, cycle=1, status='PASS', type='host',
                                                 sha256='same', host_properties=[], addons=[]))
                    writer.writerow(dict(row, variant=name, case=name))
                    (folder / name).mkdir()
                    (folder / name / 'frames.csv').write_text(
                        'phase,frame,interval_ns\nturn,0,2000000\nturn,1,2000000\n', encoding='utf8')

            def read():
                (folder / 'manifest.json').write_text(json.dumps(manifest), encoding='utf8')
                return load(folder, names, ('base', 'copy'))

            self.assertEqual(len(read()[1]), 1)
            manifest['runs'][1]['host_properties'] = ['-Dhaikalathost.optimized=true']
            with self.assertRaisesRegex(ValueError, 'A/A'):
                read()
            manifest['runs'][1]['host_properties'].clear()
            manifest['runs'][1]['cycle'] = 2
            with self.assertRaisesRegex(ValueError, 'Each cycle'):
                read()
            manifest['runs'][1]['cycle'] = 1
            (folder / 'base' / 'frames.csv').write_text(
                'phase,frame,interval_ns\nturn,0,1000000\nturn,1,3000000\n', encoding='utf8')
            with self.assertRaisesRegex(ValueError, 'Summary'):
                read()


if __name__ == '__main__':
    unittest.main()
