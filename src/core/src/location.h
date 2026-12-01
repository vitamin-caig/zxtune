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

#include "string_view.h"

namespace ZXTune
{
  //! @param coreParams Parameters for plugins processing
  //! @param data Source data to be processed
  //! @param subpath Subpath in source data to be resolved
  //! @return Object if path is valid. No object elsewhere
  DataLocation::Ptr CreateLocation(Binary::Container::Ptr data);

  DataLocation::Ptr CreateNestedLocation(DataLocation::Ptr parent, Binary::Container::Ptr subData, PluginId subPlugin,
                                         StringView subPath);
  //! @brief Replace location data, preserving its path and plugins chain
  DataLocation::Ptr CreateLocationWithData(DataLocation::Ptr location, Binary::Container::Ptr data);
  DataLocation::Ptr CreateLocation(Binary::Container::Ptr data, StringView pluginsChain, StringView path);

}  // namespace ZXTune
