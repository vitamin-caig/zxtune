# AdPlug playback tests

The Linux test does not require a full ZXTune build.
It opens a synthetic, explicitly bounded CMF through `CcmfPlayer` and sends its register
writes to ZXTune's vendored libvgm YM3812 (AdLibEmu). It compares the key transitions
and frame count with the fixture's known timing, and compares rendered samples across
different block sizes, interleaved instances and rewind.
It also tests the production RAW renderer: seek, reset and looping must
reproduce the same PCM without affecting another renderer from the same holder.
RAD and Macs Opera expose tracker layout and state through the live renderer.
The probe checks tick boundaries, speed changes, the final row, and restart.
AMD, SA2, and A2M use the shared tracker row/tick reporting; Creative CMF and
RAW remain time-only. Active channels count key-on voices, not release tails.

The boundary probe accepts a strict Creative CMF 1.0/1.1 subset: bounded header,
instruments and pre-instrument tags, channel events (including running status), and a
complete End of Track. At least one delta must be positive: the pinned replayer
can restart at End of Track and keep processing until it sees a nonzero delay.
The probe passes only the measured prefix to AdPlug. Synthetic tests cover
appended junk and a second module, truncated input, and a tag pointing into the suffix.
This tests input boundaries, not compatibility with all CMF files.
The registered player also requires a program selection before note-on and limits the
input to 1 MiB and playback time to ten minutes. It validates the event stream before
passing the entire matched input to AdPlug.

```sh
timeout 120s make -C src/module/test/adplug -j4 test
```

The probe uses the same AdPlug archive as the standard player build.
Both pass explicit memory-backed providers; the vendored filesystem provider
is disabled. Clean the AdPlug archive once if it previously included `binfile.cpp`,
since updating an archive in place can retain removed members.
Both use the checked-in `3rdparty/adplug/libbinio/src/binio.h`, which retains
8-byte integer I/O and double precision. Do not run upstream libbinio `configure`
in this tree: it overwrites the header. Standalone builds of the vendored snapshot
are not supported.

If you built an earlier AdPlug revision that used `binio.h` outside `libbinio/src`,
clean these three targets once before rebuilding. Repeat for each affected build variant,
using the same platform, architecture, mode and output overrides as the original build:

```sh
make -C 3rdparty/adplug clean_self
make -C src/module clean_self
make -C src/module/test/adplug clean_self
```

The registered adapter measures duration with a bounded silent pass, without
storing register writes. Exhausting the write budget rejects only that candidate.
Each renderer loads its own player and runs it live
against its own YM3812. Looping repeats the entire measured pass from its first
played order; encoded tracker restart positions (including SA2's) are not used.
The native RAW probe covers modern tags and legacy comments at their length limits
and at EOF. The RAW CLI regression covers fractional timer ticks,
a clock change, and the end marker at exact EOF. The scheduler retains
fractional microseconds in an integer accumulator and schedules PCM against
absolute deadlines, including after a tempo change. Near a half-sample boundary,
rounding the deadline to a microsecond can shift a write or the end by one PCM frame.
The native RAW probe checks both duration limits before rounding to
microseconds. Both inclusive limits allow the clock's sub-microsecond error bound;
the native CMF probe checks an exact 1 ms duration whose periods round down.
The probe also releases the input and holder before exercising the live renderers.
The CMF CLI regression checks the initial delay, including AdPlug's one-tick
fallback for a zero first delta.

The standard build recognizes Reality AdLib Tracker 1.0 by its header and plays
it through the single-chip OPL2 adapter. The probe checks first and last row
timing and bank-zero writes at both timer rates, tempo reset on rewind, and
the zero-speed counter wrap. RAD 2.1 needs OPL3 and is not registered.

SoundFX Macs Opera CMF files use a separate signature and appear as `MCS`.
The CLI regression checks ninth-channel pitch and timing through the final row.
The pinned player does not apply pitch-column effects; rhythm playback has
not been verified against original hardware.

The CLI also supports AMUSIC AdLib Tracker (`AMD`, versions 0x10/0x11),
Surprise! AdLib Tracker 2 (`SA2`, versions 8/9), and the OPL2 versions of
AdLib Tracker II (`A2M`, versions 1/4). The later A2M formats are not registered.

## zxtune123 build (Linux)

```sh
make -C apps/zxtune123 platform=linux arch=x86_64 -j4 all
timeout 10s bin/linux_x86_64/release/zxtune123 --frequency 44100 --benchmark 1 /path/to/local.cmf
timeout 30s python3 src/module/test/adplug/cmf_cli.py bin/linux_x86_64/release/zxtune123
timeout 30s python3 src/module/test/adplug/macs_opera_cli.py bin/linux_x86_64/release/zxtune123
timeout 30s python3 src/module/test/adplug/raw_cli.py bin/linux_x86_64/release/zxtune123
timeout 60s python3 src/module/test/adplug/trackers_cli.py bin/linux_x86_64/release/zxtune123
```

For a low-disk-space Linux build, add `cxx_flags=-g0 ld_flags=-Wl,--strip-debug`.
