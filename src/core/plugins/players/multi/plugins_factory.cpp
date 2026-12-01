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

#include "parameters/container.h"
#include "parameters/merged_accessor.h"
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
      for (const auto& plugin : PlayerPlugin::Enumerate())
      {
        auto targetProperties = Parameters::Container::Create();
        if (properties)
        {
          // Supplied stream/track/tune values must shadow decoder-derived ones.
          targetProperties = Parameters::CreateMergedContainer(properties, std::move(targetProperties));
        }
        auto parameters = Parameters::CreateMergedAccessor(targetProperties, params);
        if (auto result = plugin->TryOpen(std::move(parameters), data, std::move(targetProperties)); result.first)
        {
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
