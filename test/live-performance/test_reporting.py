"""Synthetic parser fixtures; these do not represent measurements from Minecraft."""
import csv
import tempfile
import unittest
from pathlib import Path

from run import verify_route_legs, write_terrain_storage
from summarize_wait_trace import detail as wait_trace_detail


class TerrainEvidenceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.props = {
            'traverse.start_epoch_ms': '2000', 'traverse.end_epoch_ms': '13000',
            'traverse.elapsed_ns': '11000000000', 'traverse.legs': '2',
            'traverse.steps_per_leg': '4', 'traverse.steps': '8',
        }

    def put_storage(self, timestamps):
        (self.folder / 'console.log').write_text('noise\n' + ''.join(
            f'TERRAIN_STORAGE {ts} vStorage=4096 vLive={live} iStorage=256 iLive=32\n'
            for ts, live in timestamps), encoding='utf8')
        return write_terrain_storage(self.folder, self.props, ['traverse'])

    def put_legs(self, second_unloads=22):
        (self.folder / 'route-legs.csv').write_text(
            'leg,endpoint,rendered_step,settled_elapsed_ns,stable_start_epoch_ms,stable_end_epoch_ms,'
            'loaded_chunks,rendered_sections,client_chunk_loads,client_chunk_unloads\n'
            f'1,east,4,4000000000,3000,6000,80,250,24,22\n'
            f'2,origin,8,10000000000,9000,12000,80,230,25,{second_unloads}\n', encoding='utf8')

    def test_phase_buckets_never_cross_boundaries(self):
        storage = self.put_storage([(1500, 100), (2500, 200), (3500, 300), (13500, 400)])
        self.assertEqual([row['phase'] for row in storage], ['', '', 'traverse', ''])

    def test_report_aggregates_only_settled_buckets(self):
        self.put_legs()
        storage = self.put_storage([(2000, 4000), (3500, 3000), (4500, 100), (5500, 150),
                                    (8500, 3500), (9500, 3000), (10500, 200), (11500, 250)])
        verify_route_legs(self.folder, self.props, storage, True)
        with (self.folder / 'terrain-leg-storage.csv').open(newline='', encoding='utf8') as out:
            self.assertEqual([(r['endpoint'], r['samples'], r['vLiveMin'], r['vLiveMax']) for r in csv.DictReader(out)],
                             [('east', '2', '100', '150'), ('origin', '2', '200', '250')])

    def test_rejects_leg_with_no_unload(self):
        self.put_legs(second_unloads=0)
        with self.assertRaisesRegex(RuntimeError, 'Invalid endpoint evidence for route leg 2'):
            verify_route_legs(self.folder, self.props, [], False)

    def test_required_storage_needs_a_complete_bucket_per_leg(self):
        self.put_legs()
        storage = self.put_storage([(3500, 100), (4500, 200), (9500, 300), (12500, 400)])
        with self.assertRaisesRegex(RuntimeError, 'No complete storage sample at settled endpoint 2'):
            verify_route_legs(self.folder, self.props, storage, True)


class WaitTraceEvidenceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        (self.folder / 'frames.csv').write_text('frame,interval_ns\n7,16210000\n', encoding='utf8')
        (self.folder / 'thread-state.properties').write_text(
            'samples=1\nlong_calls=2\ndropped_samples=0\ndropped_calls=0\n'
            'calibration_sleep_waiting=7\ncalibration_spin_running=5\n', encoding='utf8')
        (self.folder / 'thread-state-calls.csv').write_text('call,frame,path,call_begin_ns,wall_ns\n'
                                                           '5,7,0,2100000,11010000\n'
                                                           '6,7,6,15000000,2100000\n', encoding='utf8')

    def put_sample(self, end):
        (self.folder / 'thread-state.csv').write_text(
            'call,frame,path,query_begin_ns,query_end_ns,after_call_start_ns,state,wait_reason\n'
            f'5,7,0,5100000,{end},3000000,5,6\n', encoding='utf8')

    def test_preserves_unsampled_calls_and_observed_states(self):
        self.put_sample(5210000)
        rows = list(wait_trace_detail('fixture', self.folder))
        self.assertEqual([(r['path'], r['wall_ms'], r['samples'], r['wait_reasons']) for r in rows],
                         [('sky_bind', 11.01, 1, '6:1'), ('source_size_query', 2.1, 0, '')])

    def test_rejects_query_outside_call(self):
        self.put_sample(14000000)
        with self.assertRaisesRegex(ValueError, 'Snapshot outside'):
            list(wait_trace_detail('fixture', self.folder))


if __name__ == '__main__':
    unittest.main()
