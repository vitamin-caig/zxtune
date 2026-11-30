/**
 *
 * @file
 *
 * @brief  TFM-based chiptune factories
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "module/players/tfm/tfm_factory.h"

#include "binary/container.h"

namespace Module
{
  class PropertiesHelper;
}

namespace Module::TFM
{
  ChiptuneResult CreateTFCChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateTFDChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateTFMMusicMaker05Chiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateTFMMusicMaker13Chiptune(const Binary::Container& rawData, PropertiesHelper& props);
}  // namespace Module::TFM