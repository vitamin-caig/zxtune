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

    // @throws Error if data cannot be resolved
    virtual Binary::Container::Ptr OpenData(Binary::Container::Ptr data, StringView subpath) const = 0;

    //! @brief Open single module; the returned location is bound to the detected/parsed source
    // @throws Error if no module found
    virtual OpenResult OpenModule(Binary::Container::Ptr data, StringView subpath,
                                  const Module::OverridesProvider* overrides = nullptr) const = 0;

    virtual void DetectModules(Binary::Container::Ptr data, Module::DetectCallback& callback) const = 0;

    //! @brief Open and report all modules at the resolved subpath
    // @throws Error if no module found
    virtual void OpenModule(Binary::Container::Ptr data, StringView subpath,
                            Module::DetectCallback& callback) const = 0;

    static Ptr Create(Parameters::Accessor::Ptr parameters);
  };
}  // namespace ZXTune
