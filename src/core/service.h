/**
 *
 * @file
 *
 * @brief  Core service interface
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "binary/container.h"
#include "core/data_location.h"
#include "core/module_detect.h"
#include "module/holder.h"

#include "string_view.h"

#include <utility>

namespace ZXTune
{
  class Service
  {
  public:
    using Ptr = std::shared_ptr<const Service>;
    using OpenResult = std::pair<Module::Holder::Ptr, DataLocation::Ptr>;

    virtual ~Service() = default;

    //! @brief Resolve a location and open a single module
    //! @param data Source data
    //! @param subpath Explicit path inside data; empty means the source root. The path is resolved
    //!                as-is, so nested multitrack tracks must be addressed explicitly (e.g. #1).
    //! @param overrides Optional per-module properties; queried with the resolved location path
    //! @return Holder and its resolved location. Location data is bound to the player's parsed
    //!         source, so its size is the consumed source size and does not need trimming.
    //!         Path and plugins chain describe the resolved location, not the raw source.
    //!         The plugins chain ends with the player plugin id.
    //! @throws Error if the subpath cannot be resolved, no player accepts the data, or required
    //!         additional files of a resolved non-root location cannot be resolved.
    virtual OpenResult OpenModule(Binary::Container::Ptr data, StringView subpath,
                                  const Module::OverridesProvider* overrides = nullptr) const = 0;

    //! @brief Detect and report all modules reachable from source data
    //! @param data Source data
    //! @param callback Receives module locations/holders, unknown data and optional progress
    //! @note Reported locations are bound to the detected modules' parsed sources and their
    //!       plugins chains end with the player plugin id.
    //! @throws Error on fatal detection failures; additional-file resolution failures are
    //!         reported through callback.ProcessUnknownData.
    virtual void DetectModules(Binary::Container::Ptr data, Module::DetectCallback& callback) const = 0;

    static Ptr Create(Parameters::Accessor::Ptr parameters);
  };
}  // namespace ZXTune
