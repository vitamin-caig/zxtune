library_name := module
dirs.root := ../..
source_dirs := players players/aym players/aym/atari players/aym/sndh players/dac players/external players/external/hes players/external/sid players/external/wav players/multitrack players/saa players/tfm players/xsf

po_files := module

includes.dirs.adplug.cpp = $(dirs.root)/3rdparty/adplug/libbinio/src
includes.dirs.gsf.cpp = $(dirs.root)/3rdparty/mgba/include $(dirs.root)/3rdparty/mgba/src
includes.files.gsf.cpp = $(dirs.root)/3rdparty/mgba/defines.h
includes.dirs.vgmstream.cpp = $(dirs.root)/3rdparty/vgmstream/ext_includes
includes.dirs.sid.cpp = $(dirs.root)/3rdparty/sidplayfp/src
includes.dirs.ffmpeg.cpp = $(dirs.root)/3rdparty/ffmpeg
includes.dirs.ogg.cpp = $(dirs.root)/3rdparty
includes.dirs.xmp.cpp = $(dirs.root)/3rdparty/xmp/include

defines.gme.cpp = HAVE_STDINT_H
defines.openmpt.cpp = BUILDING_STATIC
defines.xmp.cpp = BUILDING_STATIC
defines.flac.cpp = FLAC__NO_DLL
defines.mp3.cpp = MINIMP3_IMPLEMENTATION MINIMP3_NONSTANDARD_BUT_LOGICAL
defines.ogg.cpp = OV_EXCLUDE_STATIC_CALLBACKS

jumbo.name := $(library_name)
jumbo.excludes := $(addprefix players/, \
                   $(addprefix external/, adplug.cpp asap.cpp flac.cpp gme.cpp libvgm.cpp mp3.cpp ogg.cpp openmpt.cpp sid.cpp spc.cpp vgmstream.cpp wav/ffmpeg.cpp xmp.cpp) \
                   dac/abysshighestexperience.cpp \
                   $(addprefix xsf/, 2sf.cpp gsf.cpp ncsf.cpp psf.cpp sdsf.cpp usf.cpp) \
                  )

include $(dirs.root)/makefile.mak

ifdef tools.python
players/external/sid/songlengths_db.inc: players/external/sid/mksonglength.py $(sort $(wildcard players/external/sid/Songlengths*.md5))
	$(tools.python) $^ > $@
endif

players/external/sid/songlengths.cpp: players/external/sid/songlengths_db.inc

ifdef tools.python
# Later inputs take precedence; Makefile changes can reorder them.
players/external/hes/hes.inc: players/external/hes/mkhesdb.py \
                             players/external/hes/HesVgm.txt players/external/hes/HesM3u.txt Makefile
	$(tools.python) $(filter-out Makefile,$^) --output $@
endif

players/external/hes/hes_timedb.cpp: players/external/hes/hes.inc

ifdef tools.python
players/aym/sndh/sndh.inc: players/aym/sndh/mksndhtimedb.py players/aym/sndh/timedb.inc.h
	$(tools.python) $^ > $@
endif

players/aym/sndh/timedb.cpp: players/aym/sndh/sndh.inc
