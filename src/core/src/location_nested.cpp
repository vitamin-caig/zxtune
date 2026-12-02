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
  DataLocation CreateNestedLocation(const DataLocation& parent, Binary::Container::Ptr subData, PluginId subPlugin,
                                    StringView subPath)
  {
    return CreateLocation(std::move(subData), parent.Path.Append(subPath), parent.Plugins.Append(subPlugin));
  }

  DataLocation CreateSubpathLocation(const DataLocation& parent, Binary::Container::Ptr subData, StringView subPath)
  {
    return CreateLocation(std::move(subData), parent.Path.Append(subPath), parent.Plugins);
  }

  ModuleLocation ReplaceLocationData(const DataLocation& location, Formats::Chiptune::Container::Ptr data)
  {
    return ModuleLocation::Create(std::move(data), location.Path, location.Plugins);
  }

  ModuleLocation CreateModuleLocation(const DataLocation& location, Formats::Chiptune::Container::Ptr source,
                                      PluginId type)
  {
    return ModuleLocation::Create(std::move(source), location.Path, location.Plugins.Append(type));
  }

  ModuleLocation CreateModuleLocation(const ModuleLocation& location, PluginId type)
  {
    return ModuleLocation::Create(location.Data, location.Path, location.Plugins.Append(type));
  }
}  // namespace ZXTune
