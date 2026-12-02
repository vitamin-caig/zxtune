/**
 *
 * @file
 *
 * @brief  Data location description
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "analysis/path.h"
#include "binary/container.h"
#include "formats/chiptune/container.h"

#include "contract.h"

#include <utility>

namespace ZXTune
{
  //! Delimiters must match Module::SUBPATH_DELIMITER and Module::CONTAINERS_DELIMITER.
  using Subpath = Analysis::Path<'/'>;
  using PluginsChain = Analysis::Path<'>'>;

  //! @brief Payload at a logical address
  //! @details Path is a source-relative address, not a filesystem path. Plugins chain is the
  //!          ordered sequence of container/player steps applied to reach the address.
  //! @invariant Data is non-null.
  template<class ContainerType>
  struct BaseLocation
  {
    using DataType = typename ContainerType::Ptr;

    static BaseLocation Create(DataType data, Subpath path, PluginsChain plugins)
    {
      Require(data != nullptr);
      return BaseLocation(std::move(data), std::move(path), std::move(plugins));
    }

    const DataType Data;
    const Subpath Path;
    const PluginsChain Plugins;

  private:
    BaseLocation(DataType data, Subpath path, PluginsChain plugins)
      : Data(std::move(data))
      , Path(std::move(path))
      , Plugins(std::move(plugins))
    {}
  };

  using DataLocation = BaseLocation<Binary::Container>;
  using ModuleLocation = BaseLocation<Formats::Chiptune::Container>;
}  // namespace ZXTune
