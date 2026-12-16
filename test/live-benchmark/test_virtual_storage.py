"""Negative controls for the shared Solid storage acceptance checks."""
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
import tempfile
import unittest

from compare_semantics import CHECKPOINTS, check_virtual_storage


class VirtualStorageTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.ref = Path(folder.name) / 'ref'
        self.case = Path(folder.name) / 'case'
        self.ref.mkdir()
        self.case.mkdir()
        self.write(self.ref, '2,0,512,0,0,false')
        self.write(self.case, '2,1,256,256,4096,true')
        self.worlds('256', '0')

    def write(self, folder, fields):
        header = 'checkpoint,sections,virtual_sections,private_bytes,shared_bytes,arena_bytes,external_virtual\n'
        rows = ''.join(f'{name},{fields}\n' for name in CHECKPOINTS)
        (folder / 'solid-storage.csv').write_text(header + rows, encoding='utf8')

    def worlds(self, retired, pending):
        line = ('Haikalat terrain transfers: directBytes=256 directLiveBytes=0 '
                'directRetiredBytes={} directPendingBytes={}\n')
        (self.case / 'console.log').write_text(line.format(256, 0) + line.format(retired, pending), encoding='utf8')

    def verify(self):
        with redirect_stdout(StringIO()):
            check_virtual_storage(self.ref, self.case)

    def test_mixed_private_and_shared(self):
        self.verify()

    def test_detect_duplicate_or_missing_storage(self):
        for size in (512, 0):
            with self.subTest(size=size), self.assertRaisesRegex(ValueError, 'storage mismatch'):
                self.write(self.case, f'2,1,{size},256,4096,true')
                self.verify()

    def test_external_draw_must_reach_shared_buffer(self):
        self.write(self.case, '2,1,256,256,4096,false')
        with self.assertRaisesRegex(ValueError, 'External draw'):
            self.verify()

    def test_each_world_must_drain(self):
        for retired, pending in ((128, 0), (256, 128)):
            with self.subTest(retired=retired, pending=pending), self.assertRaisesRegex(ValueError, 'Unbalanced'):
                self.worlds(retired, pending)
                self.verify()
