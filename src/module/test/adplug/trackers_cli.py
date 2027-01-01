import pathlib
import struct
import subprocess
import sys
import tempfile
import wave


def amd(version, last_note, delayed=False):
    header = bytearray(1072)
    header[71:82] = bytes([0x21, 63, 0xf0, 8, 0, 0x21, 0, 0xf0, 8, 0, 0])
    header[932] = 66
    header[934] = 0x80 | 65  # forward jump beyond the pattern table's 64-entry limit
    header[1062:] = b'MaDoKaN96' + bytes([version])
    first = bytes([0, 0x10, 0x18])
    last = bytes([0, 0x10, last_note * 16 + 8])
    if version == 0x10:
        if delayed:
            last = bytes([31, 0x17, last[2], 89, 9, 0])
            return header + first + bytes((63 * 9 - 1) * 3) + last + bytes(7 * 3)
        return header + first + bytes((63 * 9 - 1) * 3) + last + bytes(8 * 3)
    return (header + struct.pack('<11H', 0, *([1] * 8), 2, 0) + first + b'\xbe' + last
            + struct.pack('<HB', 1, 0xc0))


def sa2(version, last_note):
    header = bytearray(2188 if version == 8 else 2190)
    header[:5] = b'SAdT' + bytes([version])
    header[5:16] = bytes([0, 0x21, 0x21, 0xf0, 0xf0, 8, 8, 0, 0, 63, 0])
    struct.pack_into('<HBBH', header, 1094, 1, 1, 0, 125)
    header[1612] = 1
    if version == 9:
        struct.pack_into('<H', header, 2188, 0x8000)
    return header + bytes([49 * 2, 0x10, 0]) + bytes(62 * 3) + bytes([(48 + last_note) * 2, 0x10, 0])


def a2m(last_note):
    song = bytearray(43 * 2 + 250 * (33 + 13) + 130)
    instrument = 43 * 2 + 250 * 33
    song[instrument:instrument + 13] = bytes([0x21, 0x21, 63, 0, 0xf0, 0xf0, 8, 8, 0, 0, 0, 0, 0])
    song[-129] = 0x80 | 20  # order jump target exceeds the pattern count
    song[-110] = 16
    song[-109] = 0x80
    song[-2:] = bytes([50, 6])
    first = bytes([49, 1, 0, 0]) + bytes((16 * 64 * 9 - 1) * 4)
    last = bytes(63 * 9 * 4) + bytes([48 + last_note, 1, 0, 0]) + bytes(8 * 4) + b'pad'
    header = b'_A2module_' + bytes(4) + bytes([4, 17])
    return header + struct.pack('<5H', len(song), len(first), len(last), 0, 0) + song + first + last


def a2m_packed(last_note):
    # SixPack encoding of a synthetic song with orders 0, 16, repeat.
    # Pattern 0 starts the note, and pattern 16 changes it on row 63.
    song = bytes.fromhex('''
        7fbbe9ffffffffffffbfffbfffbffe7ffdfffbfff7ffefffdfffbfff7ffffffefffdfffbfff7ffefffdfffbffe7ffdfffbfff7ff
        efffdfffbfff7ffffffe1dfffdffbf10ab5bffce5e4bfff3fff7ffefffdfffbffe7ffdfffbfff7ffefffdfffcdffff6ffff4feefffdfcff7ebbe00c0
    ''')
    first_group = bytes.fromhex('0fc8df08f2ffff7fffffffeffff7fffbfffdfffefffcfffcfffcfffcfffcfffcfffcfffcfffcfffcfffcfffcfffcfffc'
                                + 'f' * 244
                                + '4ef970a0c107e0c0000000000000000000000000000000000400411010040441411010040441411010040441411010040441f00cbc19')
    last_group = bytes.fromhex('7fbbe9ffffffffffffbfffbfffbffe7ffeffff052'
                               + ('4' if last_note == 5 else '7') + 'f80040ff1ff0c6')
    header = b'_A2module_' + bytes(4) + bytes([1, 17])
    return (header + struct.pack('<5H', len(song), len(first_group), len(last_group), 0, 0)
            + song + first_group + last_group)


def render(cli, directory, plugin, fixture, variant, ticks):
    source = directory / f'{variant}.module'
    output = directory / f'{variant}.wav'
    source.write_bytes(fixture)
    result = subprocess.run([cli, '--frequency', '44100', '--wav', f'filename={output.with_suffix("")}',
                             str(source)], check=True, timeout=10, text=True, capture_output=True)
    assert f'Type:    {plugin}' in result.stdout, result.stdout + result.stderr
    with wave.open(str(output), 'rb') as wav:
        assert wav.getframerate() == 44100
        assert wav.getnchannels() == 2 and wav.getsampwidth() == 2
        assert wav.getnframes() == ticks * 882
        return wav.readframes(wav.getnframes())


def check(cli, plugin, make, ticks=384, last_tick=378):
    with tempfile.TemporaryDirectory() as tmp:
        directory = pathlib.Path(tmp)
        low = render(cli, directory, plugin, make(5), 'low', ticks)
        high = render(cli, directory, plugin, make(8), 'high', ticks)
    last_row = last_tick * 882 * 4
    assert any(low[:882 * 4]), 'row zero must sound before tick one'
    assert low[:last_row] == high[:last_row]
    assert low[last_row:] != high[last_row:], 'last row must affect output'


def check_whole_input(cli):
    data = amd(0x11, 5) + b'fixture suffix'
    with tempfile.TemporaryDirectory() as tmp:
        source = pathlib.Path(tmp) / 'whole.amd'
        index = pathlib.Path(tmp) / 'index.csv'
        source.write_bytes(data)
        subprocess.run([cli, '--index', f'filename={index},csv=[Size]', str(source)],
                       check=True, timeout=10, capture_output=True)
        assert index.read_text().splitlines() == ['[Size]', str(len(data))]


if __name__ == '__main__':
    cli = str(pathlib.Path(sys.argv[1]).resolve(strict=True))
    for version in (0x10, 0x11):
        check(cli, 'AMD', lambda note: amd(version, note))
    check(cli, 'AMD', lambda note: amd(0x10, note, delayed=True), 63 * 6 + 31 * 10)
    for version in (8, 9):
        check(cli, 'SA2', lambda note: sa2(version, note))
    check(cli, 'A2M', a2m, 768, 762)
    check(cli, 'A2M', a2m_packed, 768, 762)
    check_whole_input(cli)
