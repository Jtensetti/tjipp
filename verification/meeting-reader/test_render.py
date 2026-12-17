import os
from pathlib import Path
import subprocess
import sys
import unittest
from unittest.mock import patch

import render_jp2 as renderer
from bounded_process import image_worker_environment
import cv2
import numpy as np


class RenderTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        # Pixel pattern only, no identity documents.
        pixels = np.arange(144 * 180 * 3, dtype=np.uint8).reshape((180, 144, 3))
        ok, data = cv2.imencode('.jp2', pixels)
        if not ok:
            raise RuntimeError('JPEG 2000 encoder unavailable')
        cls.jp2 = data.tobytes()

    def test_lossless_render_of_decoded_pixels(self):
        png = renderer.to_png(self.jp2)
        self.assertTrue(png.startswith(b'\x89PNG\r\n\x1a\n'))
        np.testing.assert_array_equal(renderer.decode_bounded_image(self.jp2),
                                      cv2.imdecode(np.frombuffer(png, np.uint8), cv2.IMREAD_COLOR))

    def test_rejects_jpeg_truncation_and_oversize(self):
        for data in (b'\xff\xd8\xff', self.jp2[:12], self.jp2 + bytes(2_000_000)):
            with self.assertRaises((ValueError, cv2.error)):
                renderer.to_png(data)

    def test_no_read_if_confinement_unavailable(self):
        with patch.object(renderer, 'disable_worker_core_dumps'), patch.object(renderer, 'limit_resources'), \
                patch.object(renderer, 'confine_image_worker', return_value=False), patch.object(sys, 'stdin') as stdin:
            with self.assertRaises(RuntimeError):
                renderer.main()
            stdin.buffer.read.assert_not_called()

    def test_confined_worker(self):
        probe = subprocess.run([sys.executable, '-I', '-B', '-c',
            'import sys; sys.path.insert(0,sys.argv[1]); '
            'from worker_confinement import confine_image_worker, ConfinementUnavailable\n'
            'try: sys.exit(0 if confine_image_worker() else 2)\n'
            'except ConfinementUnavailable: sys.exit(2)', str(Path(renderer.__file__).resolve().parents[1])],
            capture_output=True, env=image_worker_environment(), timeout=8)
        result = subprocess.run([sys.executable, '-I', '-B', str(Path(renderer.__file__).resolve())],
            input=self.jp2, capture_output=True, env=image_worker_environment(), timeout=8)
        if probe.returncode == 2 and not os.getenv('REQUIRE_JP2_WORKER'):
            self.assertEqual((result.returncode, result.stdout, result.stderr), (2, b'', b''))
            self.skipTest('No confined rendering. Set REQUIRE_JP2_WORKER=1 to require it.')
        self.assertEqual(probe.returncode, 0)
        self.assertEqual(result.returncode, 0)
        self.assertEqual(result.stdout, renderer.to_png(self.jp2))


if __name__ == '__main__':
    unittest.main()
