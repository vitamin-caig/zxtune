/**
 *
 * @file
 *
 * @brief  Multitrack player plugin factory
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "core/plugins/player_plugin.h"
#include "module/players/factory.h"

#include "formats/multitrack/decoder.h"

namespace ZXTune
{
  PlayerPlugin::Ptr CreateMultitrackPlugin(PluginId id, uint_t caps, Formats::Multitrack::Decoder::Ptr decoder,
                                           Module::MultitrackFactory::Ptr factory);
}  // namespace ZXTune
