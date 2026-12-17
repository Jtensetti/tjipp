"""Render a verified JPEG 2000 portrait locally. No files or network required."""
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from bounded_process import disable_worker_core_dumps
from image_input import MAX_ENCODED_BYTES, decode_bounded_image
from profile_worker import limit_resources
from worker_confinement import confine_image_worker


def to_png(raw):
    if not raw.startswith((b'\x00\x00\x00\x0cjP  \r\n\x87\n', b'\xff\x4f\xff\x51')):
        raise ValueError('JPEG 2000 required')
    image = decode_bounded_image(raw)
    import cv2
    cv2.setNumThreads(1)
    ok, output = cv2.imencode('.png', image)
    if not ok or not 0 < output.nbytes <= 25_000_000:
        raise ValueError('PNG conversion failed')
    return output.tobytes()


def main():
    disable_worker_core_dumps()
    limit_resources()
    if confine_image_worker() is not True:
        raise RuntimeError('image isolation required')
    raw = sys.stdin.buffer.read(MAX_ENCODED_BYTES + 1)
    sys.stdout.buffer.write(to_png(raw))


if __name__ == '__main__':
    try:
        main()
    except Exception:
        raise SystemExit(2) from None
