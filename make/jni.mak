# Host JNI build settings for Robolectric tests.

jdk.include ?= $(JAVA_HOME)/include
ifeq ($(wildcard $(jdk.include)/jni.h),)
$(error Set jdk.include to a JDK include directory)
endif
jdk.os := $(if $(filter linux,$(platform)),linux,$(if $(filter windows mingw,$(platform)),win32,$(if $(filter darwin,$(platform)),darwin,$(platform))))
ifeq ($(wildcard $(jdk.include)/$(jdk.os)/jni_md.h),)
$(error Missing JNI platform headers under $(jdk.include)/$(jdk.os))
endif
includes.dirs += $(jdk.include) $(jdk.include)/$(jdk.os)
