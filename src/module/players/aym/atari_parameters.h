#pragma once

#include "devices/m68k.h"
#include "parameters/accessor.h"
#include "parameters/identifiers_set.h"
#include "strings/array.h"

namespace Module::AtariPlayer
{
  extern const Strings::Array DMA_CHANNELS;
  extern const uint_t DMA_MASK;
  extern const Parameters::IdentifiersSet CLOCK_PARAMETERS;

  Parameters::Accessor::Ptr AdaptParameters(Parameters::Accessor::Ptr properties, Parameters::Accessor::Ptr params);
  Parameters::Accessor::Ptr AdaptParameters(Parameters::Accessor::Ptr properties, Parameters::Accessor::Ptr params,
                                            uint_t defaultMasterClock);
  Devices::M68K::ChipParameters::Ptr CreateCpuParameters(Parameters::Accessor::Ptr params);
}  // namespace Module::AtariPlayer
