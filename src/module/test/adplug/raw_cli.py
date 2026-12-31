import pathlib
import struct
import subprocess
import sys
import tempfile
import wave


RATE = 44100


def seconds(ticks, divider):
    refresh, = struct.unpack('<f', struct.pack('<f', 1193180 / divider))
    return ticks / refresh


def frame_at(elapsed):
    microseconds = int(elapsed * 1_000_000 + 0.5)
    return (microseconds * RATE + 500_000) // 1_000_000


def waits(ticks):
    blocks, tail = divmod(ticks, 255)
    return b'\xff\x00' * blocks + (bytes([tail, 0]) if tail else b'')


def render(cli, directory, note, first_ticks, divider, second_ticks):
    source = directory / f'{note}.raw'
    output = source.with_suffix('.wav')
    source.write_bytes(
        b'RAWADATA\x01\x00'
        + bytes([0x21, 0x20, 0x21, 0x23, 63, 0x40, 0, 0x43, 0xf0, 0x60, 0xf0, 0x63,
                 8, 0x80, 8, 0x83, 0x57, 0xa0, 0x31, 0xb0])
        + waits(first_ticks)
        + struct.pack('<BBHBB', 0, 2, divider, note, 0xa0)
        + waits(second_ticks)
        + b'\xff\xff')
    result = subprocess.run([cli, '--frequency', str(RATE), '--wav', f'filename={output.with_suffix("")}',
                             str(source)], check=True, capture_output=True, text=True, timeout=10)
    assert 'Type:    RAW' in result.stdout, result.stdout + result.stderr
    with wave.open(str(output), 'rb') as wav:
        assert wav.getframerate() == RATE
        assert wav.getnchannels() == 2 and wav.getsampwidth() == 2
        assert wav.getnframes() == frame_at(seconds(first_ticks, 1) + seconds(second_ticks, divider))
        return wav.readframes(wav.getnframes())


if __name__ == '__main__':
    cli = str(pathlib.Path(sys.argv[1]).resolve(strict=True))
    with tempfile.TemporaryDirectory() as tmp:
        directory = pathlib.Path(tmp)
        first = render(cli, directory, 0x80, 65280, 65535, 10)
        second = render(cli, directory, 0xb0, 65280, 65535, 10)
        boundary = 4 * frame_at(seconds(65280, 1))
        assert any(first[:boundary]) and first[:boundary] == second[:boundary]
        # The pitch write affects the already sounding note within a few samples.
        assert first[boundary:boundary + 16 * 4] != second[boundary:boundary + 16 * 4]
        # Rounding to whole microseconds moves this endpoint below a half-sample boundary.
        edge = render(cli, directory, 0x90, 50030, 3, 5000)
        assert len(edge) == 2403 * 4
