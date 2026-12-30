/**
 *
 * @file
 *
 * @brief  SNDH modules support plugin
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "core/plugins/player_plugins_registrator.h"
#include "core/plugins/players/multitrack_plugin.h"
#include "module/players/aym/sndh.h"

#include "core/plugin_attrs.h"
#include "formats/multitrack/decoders.h"

#include <utility>

namespace ZXTune
{
  void RegisterSNDHSupport(PlayerPluginsRegistrator& players)
  {
    const auto ID = "SNDH"_id;
    const uint_t CAPS = Capabilities::Module::Type::MEMORYDUMP | Capabilities::Module::Device::AY38910;
    auto plugin =
        CreateMultitrackPlugin(ID, CAPS, Formats::Multitrack::CreateSNDHDecoder(), Module::SNDH::CreateFactory());
    players.RegisterPlugin(std::move(plugin));
  }
}  // namespace ZXTune
