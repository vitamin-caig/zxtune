import pathlib
import subprocess
import sys
import tempfile
import wave


RATE = 48000
FRAMES_PER_TICK = RATE // 128


def render(cli, directory, first_delta):
    source = directory / f'{first_delta}.cmf'
    output = source.with_suffix('.wav')
    header = bytes.fromhex('43544d46 0101 2800 3800 2000 8000 0000 0000 0000')
    header += bytes([1]) + bytes(15) + bytes.fromhex('0100 0000')
    instrument = bytes.fromhex('2121 3f00 f0f0 0808 0000 0100 00000000')
    events = bytes([first_delta]) + bytes.fromhex('c000 00903c7f 1f803c00 20ff2f00')
    source.write_bytes(header + instrument + events)
    result = subprocess.run([cli, '--frequency', str(RATE), '--wav', f'filename={output.with_suffix("")}',
                             str(source)], check=True, capture_output=True, text=True, timeout=10)
    assert 'Type:    CMF' in result.stdout, result.stdout + result.stderr
    with wave.open(str(output), 'rb') as wav:
        assert wav.getframerate() == RATE and wav.getnchannels() == 2 and wav.getsampwidth() == 2
        lead = max(first_delta, 1) * FRAMES_PER_TICK
        assert wav.getnframes() == lead + 63 * FRAMES_PER_TICK
        assert not any(wav.readframes(lead)), 'CMF note started before the first delta'
        assert any(wav.readframes(32)), 'CMF note did not start after the first delta'


if __name__ == '__main__':
    cli = str(pathlib.Path(sys.argv[1]).resolve(strict=True))
    with tempfile.TemporaryDirectory() as tmp:
        for first_delta in (0, 9):
            render(cli, pathlib.Path(tmp), first_delta)
