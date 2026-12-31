binary_name := core_test_multitrack
dirs.root := ../../../..
source_dirs := .

libraries.common = analysis \
                   binary binary_compression binary_format \
                   core core_plugins_archives core_plugins_players \
                   debug devices_aym devices_aym_dumper devices_beeper devices_dac devices_fm devices_saa devices_z80 \
                   formats_archived formats_archived_multitrack formats_chiptune formats_multitrack formats_packed \
                   io \
                   l10n_stub \
                   module module_conversion \
                   parameters platform \
                   sound strings \
                   tools

#3rdparty
libraries.3rdparty = adplug asap atrac9 FLAC ffmpeg gme he ht hvl lazyusf2 lhasa lzma mgba mpg123 ogg openmpt opus sidplayfp sseqplayer snesspc unrar v2m vgm vgmstream vio2sf vorbis xmp z80ex zlib

include $(dirs.root)/makefile.mak
