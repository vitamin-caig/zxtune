/**
 *
 * @file
 *
 * @brief  Location factories implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "core/src/location.h"

#include "module/attributes.h"

#include "string_view.h"

#include <utility>

namespace ZXTune
{
  static_assert(Subpath::DelimiterChar == Module::SUBPATH_DELIMITER);
  static_assert(PluginsChain::DelimiterChar == Module::CONTAINERS_DELIMITER);

  DataLocation CreateLocation(Binary::Container::Ptr data)
  {
    return CreateLocation(std::move(data), Subpath{}, PluginsChain{});
  }

  DataLocation CreateLocation(Binary::Container::Ptr data, Subpath path, PluginsChain pluginsChain)
  {
    return DataLocation::Create(std::move(data), std::move(path), std::move(pluginsChain));
  }

  DataLocation CreateLocation(Binary::Container::Ptr data, StringView path, StringView pluginsChain)
  {
    return CreateLocation(std::move(data), Subpath::Parse(path), PluginsChain::Parse(pluginsChain));
  }

  DataLocation CreateLocation(const ModuleLocation& location)
  {
    return DataLocation::Create(location.Data, location.Path, location.Plugins);
  }
}  // namespace ZXTune
