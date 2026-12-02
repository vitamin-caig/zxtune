/**
 *
 * @file
 *
 * @brief  Data location interace and factories
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "analysis/path.h"
#include "binary/container.h"

namespace ZXTune
{
  //! Delimiters must match Module::SUBPATH_DELIMITER and Module::CONTAINERS_DELIMITER.
  using Subpath = Analysis::Path<'/'>;
  using PluginsChain = Analysis::Path<'>'>;

  //! @brief Description of a payload at a logical address
  //! @details Path is a source-relative address, not a filesystem path. Plugins chain is the
  //!          ordered sequence of container/player steps applied to reach the address.
  class DataLocation
  {
  public:
    using Ptr = std::shared_ptr<const DataLocation>;
    virtual ~DataLocation() = default;

    virtual Binary::Container::Ptr GetData() const = 0;
    virtual Subpath GetPath() const = 0;
    virtual PluginsChain GetPluginsChain() const = 0;
  };
}  // namespace ZXTune
