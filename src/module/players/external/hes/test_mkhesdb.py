import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from mkhesdb import compile_table, read_sources


class HesDatabaseTest(unittest.TestCase):
    def read(self, *texts):
        with tempfile.TemporaryDirectory() as directory:
            paths = [Path(directory) / str(index) for index in range(len(texts))]
            for path, text in zip(paths, texts):
                path.write_text(text)
            return read_sources(paths)

    def test_merge(self):
        first = '12345678=3 0 9 0'
        second = '; Later source\n12345678=0 4 6'
        self.assertEqual(self.read(first, second), {0x12345678: [3000, 4000, 6000, 0]})
        self.assertEqual(self.read(second, first), {0x12345678: [3000, 4000, 9000, 0]})

    def test_positional_groups(self):
        table = compile_table(self.read('00000001=0 0 0.756 0\n00000002=0 0 0.756'))
        self.assertIn('0x0000000103800000, // 00000001, bound 4, 3@0x00', table)
        self.assertIn('0x0000000202800000, // 00000002, bound 3, 3@0x00', table)
        self.assertIn('0x02, 0x00, 0x00, 0x01,', table)
        self.assertIn('}; // 4 bytes total', table)
        self.assertIn('}; // 2 entries = 16 bytes', table)
        self.assertIn('// Table data total: 20 bytes', table)

    def test_inline_duration(self):
        table = compile_table(self.read('00000001=1.499\n00000002=1.500\n00000003=0\n00000004=0.323'))
        self.assertIn('0x0000000100000001, // 00000001, bound 1, 1 s', table)
        self.assertIn('0x0000000200000002, // 00000002, bound 1, 2 s', table)
        self.assertIn('0x0000000300000000, // 00000003, bound 1, no timing', table)
        self.assertIn('0x0000000400000001, // 00000004, bound 1, 1 s', table)

    def test_full_group(self):
        table = compile_table(self.read('12345678=' + '0 ' * 255 + '1'))
        self.assertIn('0x12345678ff800000, // 12345678, bound 256, 256@0x00', table)
        self.assertIn('0xff, 0x00,', table)
        self.assertIn('}; // 257 bytes total', table)

    def test_output_file(self):
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / 'source.txt'
            output = Path(directory) / 'data.h'
            text = '12345678=0 1.234'
            source.write_text(text)
            script = Path(__file__).with_name('mkhesdb.py')
            subprocess.run([sys.executable, script, '--output', output, source], check=True, timeout=10)
            self.assertEqual(output.read_bytes(), compile_table(self.read(text)).encode('ascii'))

    def test_invalid_input(self):
        for line in ('12345678=', '12345678=' + '0 ' * 257, '12345678=2.0001', '12345678=4294967.296',
                     '12345678=1\n12345678=2'):
            with self.subTest(line=line), self.assertRaises(ValueError):
                self.read(line)
        with self.assertRaises(ValueError):
            compile_table({})


if __name__ == '__main__':
    unittest.main()
