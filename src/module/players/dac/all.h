/**
 *
 * @file
 *
 * @brief  DAC-based chiptune factories
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "module/players/dac/dac_factory.h"

#include "binary/container.h"

namespace Module::DAC
{
  class PropertiesHelper;

  ChiptuneResult CreateChipTrackerChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateDigitalMusicMakerChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateDigitalStudioChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateExtremeTracker1Chiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateProDigiTrackerChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateSampleTrackerChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateSQDigitalTrackerChiptune(const Binary::Container& rawData, PropertiesHelper& props);
}  // namespace Module::DAC