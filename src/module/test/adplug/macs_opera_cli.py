import pathlib
import struct
import subprocess
import sys
import tempfile
import wave


def render(cli, directory, name, final_note):
    header = b'A.H.\0' + struct.pack('<103H', 0, *([99] * 98), 1, 1, 0, 0)
    rows = bytes([0, 8, 24, 0, 127, 0])
    if final_note is not None:
        rows += bytes([63, 8, final_note, 0, 127, 0])
    source = directory / f'{name}.cmf'
    output = directory / f'{name}.wav'
    source.write_bytes(header + rows + b'\xff')
    subprocess.run([cli, '--frequency', '44100', '--wav', f'filename={output.with_suffix("")}',
                    str(source)], check=True, timeout=10)
    with wave.open(str(output), 'rb') as wav:
        assert wav.getframerate() == 44100
        assert wav.getnchannels() == 2 and wav.getsampwidth() == 2
        assert wav.getnframes() == 155077
        return wav.readframes(wav.getnframes())


if __name__ == '__main__':
    cli = str(pathlib.Path(sys.argv[1]).resolve(strict=True))
    with tempfile.TemporaryDirectory() as tmp:
        directory = pathlib.Path(tmp)
        sustain = render(cli, directory, 'sustain', None)
        release = render(cli, directory, 'release', 4)
        low = render(cli, directory, 'low', 24)
        high = render(cli, directory, 'high', 36)
        first_row_end = round(44100 / 18.2) * 4
        last_row_start = round(44100 * 63 / 18.2) * 4
        assert any(sustain[:first_row_end]), 'row zero must sound before tick one'
        assert sustain[:last_row_start] == release[:last_row_start] == low[:last_row_start] == high[:last_row_start]
        assert sustain[last_row_start:] != release[last_row_start:], 'final-row key-off must affect output'
        assert low[last_row_start:] != high[last_row_start:], 'final-row pitch on channel nine must affect output'
