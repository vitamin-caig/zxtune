/**
 *
 * @file
 *
 * @brief  AYM-based chiptune factories
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "module/players/aym/aym_factory.h"

#include "binary/container.h"

namespace Module::AYM
{
  class PropertiesHelper;

  ChiptuneResult CreateASCSoundMasterChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateASCSoundMaster0Chiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateAYCChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreatePSGChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateFastTrackerChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateGlobalTrackerChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateProSoundCreatorChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateProSoundMakerChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateProTracker1Chiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateProTracker2Chiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateSQTrackerChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateSoundTrackerChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateSoundTrackerCompiledChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateSoundTracker3Chiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateSoundTrackerProChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateYMChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateYMPackedChiptune(const Binary::Container& rawData, PropertiesHelper& props);
  ChiptuneResult CreateVTXChiptune(const Binary::Container& rawData, PropertiesHelper& props);
}  // namespace Module::AYM