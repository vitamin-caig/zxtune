/**
 *
 * @file
 *
 * @brief  Nested location operations implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "core/src/location.h"

#include "string_view.h"

#include <utility>

namespace ZXTune
{
  DataLocation::Ptr CreateNestedLocation(DataLocation::Ptr parent, Binary::Container::Ptr subData, PluginId subPlugin,
                                         StringView subPath)
  {
    return CreateLocation(std::move(subData), parent->GetPath()->Append(subPath),
                          parent->GetPluginsChain()->Append(subPlugin));
  }

  DataLocation::Ptr CreateSubpathLocation(DataLocation::Ptr parent, Binary::Container::Ptr subData, StringView subPath)
  {
    return CreateLocation(std::move(subData), parent->GetPath()->Append(subPath), parent->GetPluginsChain());
  }

  DataLocation::Ptr ReplaceLocationData(DataLocation::Ptr location, Formats::Chiptune::Container::Ptr data)
  {
    return CreateLocation(std::move(data), location->GetPath(), location->GetPluginsChain());
  }

  DataLocation::Ptr CreateModuleLocation(DataLocation::Ptr location, Formats::Chiptune::Container::Ptr source,
                                         PluginId type)
  {
    return CreateLocation(std::move(source), location->GetPath(), location->GetPluginsChain()->Append(type));
  }

  DataLocation::Ptr CreateModuleLocation(DataLocation::Ptr location, PluginId type)
  {
    return CreateLocation(location->GetData(), location->GetPath(), location->GetPluginsChain()->Append(type));
  }
}  // namespace ZXTune
