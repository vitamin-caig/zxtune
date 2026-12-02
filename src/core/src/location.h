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
  //! @param coreParams Parameters for plugins processing
  //! @param data Source data to be processed
  //! @param subpath Subpath in source data to be resolved
  //! @return Object if path is valid. No object elsewhere
  DataLocation::Ptr CreateLocation(Binary::Container::Ptr data);

  //! @brief Archive extraction: replace data, append the container id and the extracted path
  DataLocation::Ptr CreateNestedLocation(DataLocation::Ptr parent, Binary::Container::Ptr subData, PluginId subPlugin,
                                         StringView subPath);
  //! @brief Subpath selection: replace data and advance path, keeping the plugins chain unchanged
  DataLocation::Ptr CreateSubpathLocation(DataLocation::Ptr parent, Binary::Container::Ptr subData, StringView subPath);
  //! @brief Replace location data, keeping path and plugins chain unchanged
  DataLocation::Ptr ReplaceLocationData(DataLocation::Ptr location, Formats::Chiptune::Container::Ptr data);
  //! @brief Publish a successful module: bind the parsed source and append the player id
  DataLocation::Ptr CreateModuleLocation(DataLocation::Ptr location, Formats::Chiptune::Container::Ptr source,
                                         PluginId type);
  //! @brief Append the player id to an already source-bound location
  DataLocation::Ptr CreateModuleLocation(DataLocation::Ptr location, PluginId type);
  DataLocation::Ptr CreateLocation(Binary::Container::Ptr data, Analysis::Path::Ptr path,
                                   Analysis::Path::Ptr pluginsChain);
  DataLocation::Ptr CreateLocation(Binary::Container::Ptr data, StringView pluginsChain, StringView path);

}  // namespace ZXTune
