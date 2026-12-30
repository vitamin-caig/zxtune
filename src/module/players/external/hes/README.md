# HES timing database

`HesM3u.txt` comes from JoshW HES playlists and extends through the highest
listed selector. `HesVgm.txt` uses the highest selector with nonconstant
output in the complete 30-second local render sweep, or the highest matched
selector when no sweep bound is available. Its nonzero timings come from
strong, unique-slot opening matches against local VGMRips captures. Those
matches do not verify HES endings or loops.

Each line is `crc32=duration duration ...` in selector order, starting at `#1`.
The number of values is the track count, including trailing zeros. Zero means
unknown duration, not an empty track. Durations are seconds with up to three
decimal places. Blank lines and `;` comments are allowed. The CRC32 covers
exactly the decoded HES bytes, including the header. On merge, the larger
count wins and each later nonzero duration replaces the earlier value for
that selector. Tracks are not renumbered.

`src/module/Makefile` passes sources to `mkhesdb.py` in ascending priority:
VGMRips first, JoshW M3U last. Like SID, the build uses the checked-in `hes.inc`
when `tools.python` is unset. Set `tools.python=python3` to regenerate it after
changing the timing inputs or generator. The build does not need the source
archives. Each 64-bit `ENTRIES` row holds the CRC32,
a track count minus one (eight bits), a group flag, and a 23-bit inline length
or group offset. A group starts
with its slot count minus one, then stores positional lengths in seconds as
varints. Lengths are rounded to the nearest second after merging (half rounds
up), with a 1-second minimum for present lengths and zero for missing lengths.
The generated include reports catalog statistics and the byte size of each
table. It does not store loop, fade, or repeat metadata.

The count is a selector bound, not a count of distinct songs. The decoder
falls back to 32 for a file absent from the catalog. A count of one opens raw
track zero at the root; larger counts use numbered selectors through the bound.

Run `python3 test_mkhesdb.py` in this directory to verify the merge and encoding.
