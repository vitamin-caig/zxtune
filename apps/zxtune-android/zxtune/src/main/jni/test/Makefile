dirs.root := ../../../../../../..
platform := linux
include $(dirs.root)/make/jni.mak

.PHONY: check
check:
	@set -eu; output=$$(mktemp -d); trap 'rm -rf "$$output"' EXIT; \
	$(CXX) $(CPPFLAGS) $(CXXFLAGS) -std=c++20 -ffunction-sections -fdata-sections \
	  -I$(dirs.root) -I$(dirs.root)/src -I$(dirs.root)/include \
	  $(addprefix -I,$(includes.dirs)) render_failure_test.cpp $(LDFLAGS) \
	  -Wl,--gc-sections -o "$$output/render_failure_test"; \
	"$$output/render_failure_test"
