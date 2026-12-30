/**
 *
 * @file
 *
 * @brief  SC68 playback plugin
 *
 **/

#include "core/plugins/player_plugins_registrator.h"
#include "core/plugins/players/multitrack_plugin.h"
#include "module/players/aym/sc68.h"

#include "core/plugin_attrs.h"
#include "formats/multitrack/decoders.h"

namespace ZXTune
{
  void RegisterSC68Support(PlayerPluginsRegistrator& players)
  {
    const auto id = "SC68"_id;
    const auto caps = Capabilities::Module::Type::MEMORYDUMP | Capabilities::Module::Device::AY38910;
    players.RegisterPlugin(
        CreateMultitrackPlugin(id, caps, Formats::Multitrack::CreateSC68Decoder(), Module::SC68::CreateFactory()));
  }
}  // namespace ZXTune
