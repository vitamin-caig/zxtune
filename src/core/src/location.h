/**
 *
 * @file
 *
 * @brief  Data location internal factories
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "core/data_location.h"
#include "core/plugin_attrs.h"
#include "formats/chiptune/container.h"

#include "string_view.h"

namespace ZXTune
{
  DataLocation CreateLocation(Binary::Container::Ptr data);
  DataLocation CreateLocation(Binary::Container::Ptr data, Subpath path, PluginsChain pluginsChain);
  DataLocation CreateLocation(Binary::Container::Ptr data, StringView path, StringView pluginsChain);
  //! @brief Demote a source-bound location to a generic data location
  DataLocation CreateLocation(const ModuleLocation& location);

  //! @brief Archive extraction: replace data, append the container id and the extracted path
  DataLocation CreateNestedLocation(const DataLocation& parent, Binary::Container::Ptr subData, PluginId subPlugin,
                                    StringView subPath);
  //! @brief Subpath selection: replace data and advance path, keeping the plugins chain unchanged
  DataLocation CreateSubpathLocation(const DataLocation& parent, Binary::Container::Ptr subData, StringView subPath);
  //! @brief Bind the parsed source, keeping path and plugins chain unchanged
  ModuleLocation ReplaceLocationData(const DataLocation& location, Formats::Chiptune::Container::Ptr data);
  //! @brief Publish a successful module: bind the parsed source and append the player id
  ModuleLocation CreateModuleLocation(const DataLocation& location, Formats::Chiptune::Container::Ptr source,
                                      PluginId type);
  //! @brief Append the player id to an already source-bound location
  ModuleLocation CreateModuleLocation(const ModuleLocation& location, PluginId type);
}  // namespace ZXTune
