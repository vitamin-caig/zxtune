library_name := adplug
dirs.root := ../..
include $(dirs.root)/make/default.mak

source_files := $(addprefix src/,a2m.cpp amd.cpp cmf.cpp cmfmcsop.cpp rad2.cpp raw.cpp sa2.cpp \
                protrack.cpp sixdepack.cpp player.cpp fprovide.cpp debug.c) \
                libbinio/src/binio.cpp stubs/database.cpp
includes.dirs += libbinio/src

defines.windows += stricmp=_stricmp
defines.mingw += stricmp=_stricmp
ifeq ($(filter windows mingw,$(platform)),)
defines += stricmp=strcasecmp
endif

include $(dirs.root)/makefile.mak
