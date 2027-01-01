binary_name := adplug-test
dirs.root := ../../../..
include $(dirs.root)/make/default.mak

source_files := test.cpp
libraries.common := binary formats_chiptune module parameters
libraries.3rdparty := adplug vgm
includes.dirs += $(dirs.root)/3rdparty/adplug/libbinio/src

include $(dirs.root)/makefile.mak
