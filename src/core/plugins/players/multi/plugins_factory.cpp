/**
 *
 * @file
 *
 * @brief  Delegate factory implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "core/plugins/players/multi/plugins_factory.h"

#include "core/plugins/player_plugin.h"
#include "module/players/properties_helper.h"

#include "parameters/container.h"
#include "parameters/merged_container.h"

#include "make_ptr.h"

#include <utility>

namespace ZXTune
{
  class PluginsDelegateFactory : public Module::Factory
  {
  public:
    Module::FactoryResult CreateModule(Parameters::Accessor::Ptr params, const Binary::Container& data,
                                       Parameters::Container::Ptr properties) const override
    {
      // Share the parent storage; only plain parse-derived containers reach this factory.
      const auto input = data.GetSubcontainer(0, data.Size());
      if (!input)
      {
        return {};
      }
      for (const auto& plugin : PlayerPlugin::Enumerate())
      {
        // Supplied stream/track/tune values must shadow decoder-derived ones.
        auto targetProperties = Parameters::Container::Create();
        auto mergedProperties = Parameters::CreateMergedContainer(properties, targetProperties);
        if (auto result = plugin->TryOpen(params, input, std::move(mergedProperties)); result.first)
        {
          // Must be after TryOpen so nested streams resolve their own type first.
          Module::PropertiesHelper(*targetProperties).SetType(plugin->Id());
          return result;
        }
      }
      return {};
    }
  };

  Module::Factory::Ptr CreatePluginsDelegateFactory()
  {
    return MakePtr<PluginsDelegateFactory>();
  }
}  // namespace ZXTune
