/**
 *
 * @file
 *
 * @brief  SID support plugin
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "core/plugins/player_plugins_registrator.h"
#include "core/plugins/players/multitrack_plugin.h"
#include "core/plugins/players/plugin.h"
#include "module/players/external/sid.h"

#include "core/plugin_attrs.h"
#include "formats/multitrack/decoders.h"

namespace ZXTune
{
  void RegisterSIDPlugins(PlayerPluginsRegistrator& players)
  {
    const auto ID = "SID"_id;
    const uint_t CAPS = Capabilities::Module::Type::MEMORYDUMP | Capabilities::Module::Device::MOS6581;
    auto plugin =
        CreateMultitrackPlugin(ID, CAPS, Formats::Multitrack::CreateSIDDecoder(), Module::Sid::CreateFactory());
    players.RegisterPlugin(std::move(plugin));
  }
}  // namespace ZXTune
