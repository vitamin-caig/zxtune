#include "core/plugins/player_plugins_registrator.h"
#include "core/plugins/players/plugin.h"
#include "formats/chiptune/common/decoder.h"
#include "module/players/external/adplug.h"

#include "core/plugin_attrs.h"

namespace ZXTune::AdPlug
{
  struct PluginDescription
  {
    const PluginId Id;
    const StringView Format;
    const StringView Description;
    Module::ExternalParsingFactory::Ptr (*CreateFactory)();
  };

  const PluginDescription PLUGINS[] = {
      {"CMF"_id, "'C'T'M'F 00-01 01"sv, "Creative Music File"sv, &Module::AdPlug::CreateCmfFactory},
      {"MCS"_id, "'A'.'H'.00"sv, "SoundFX Macs Opera CMF"sv, &Module::AdPlug::CreateMacsOperaFactory},
      {"RAW"_id, "'R'A'W'A'D'A'T'A"sv, "Raw OPL Capture"sv, &Module::AdPlug::CreateRawFactory},
      {"RAD"_id, "'R'A'D' 'b'y' 'R'E'A'L'i'T'Y'!'! 10"sv, "Reality AdLib Tracker 1.0"sv,
       &Module::AdPlug::CreateRadFactory},
      {"AMD"_id, "?{1062} (3c|4d) (6f|61) (ef|44) (51|6f) (55|4b) (ee|61) (52|4e) (6f|39) (52|36) 10|11"sv,
       "AMUSIC AdLib Tracker"sv, &Module::AdPlug::CreateAmdFactory},
      {"SA2"_id, "'S'A'd'T 08|09"sv, "Surprise! AdLib Tracker 2 (v8/v9)"sv, &Module::AdPlug::CreateSa2Factory},
      {"A2M"_id, "'_'A'2'm'o'd'u'l'e'_ ?{4} 01|04"sv, "AdLib Tracker II (OPL2)"sv, &Module::AdPlug::CreateA2mFactory},
  };
}  // namespace ZXTune::AdPlug

namespace ZXTune
{
  void RegisterAdPlugPlugins(PlayerPluginsRegistrator& registrator)
  {
    constexpr uint_t CAPS = Capabilities::Module::Type::STREAM;
    for (const auto& desc : AdPlug::PLUGINS)
    {
      auto decoder = Formats::Chiptune::CreateFormatDecoder(desc.Format, desc.Description);
      auto factory = desc.CreateFactory();
      auto plugin = CreatePlayerPlugin(desc.Id, CAPS, std::move(decoder), std::move(factory));
      registrator.RegisterPlugin(std::move(plugin));
    }
  }
}  // namespace ZXTune
