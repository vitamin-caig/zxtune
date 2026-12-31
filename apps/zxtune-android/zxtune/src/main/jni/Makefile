dynamic_name := zxtune
dirs.root := ../../../../../..

ifneq ($(platform),android)
# Host JNI build for Robolectric: use the JDK headers and drop the Android stub
source_files := $(filter-out ./stubs.cpp,$(wildcard ./*.cpp))
include $(dirs.root)/make/jni.mak
else
source_dirs := .
endif

libraries.common = analysis \
                   binary binary_compression binary_format_lite \
                   core core_plugins_archives_lite core_plugins_players \
                   devices_aym devices_beeper devices_dac devices_fm devices_m68k devices_saa devices_z80 \
                   formats_chiptune formats_packed formats_archived formats_archived_multitrack formats_multitrack \
                   module \
                   parameters \
                   sound strings \
                   tools
ifneq ($(platform),android)
# Host static libraries reference the debug and l10n implementations
libraries.common += debug l10n_stub
endif

libraries.3rdparty = adplug asap atrac9 ffmpeg FLAC gme he ht hvl lazyusf2 lhasa lzma mpg123 ogg openmpt opus mgba sidplayfp snesspc sseqplayer unrar v2m vgm vgmstream vio2sf vorbis xmp z80ex zlib

ld_flags += -Wl,--version-script=libzxtune.version

include $(dirs.root)/makefile.mak

install_$(platform):
	$(call copyfile_cmd,$(target),$(DESTDIR))

install_debug:
	$(call copyfile_cmd,$(target).pdb,$(DESTDIR))
