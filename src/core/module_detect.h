/**
 *
 * @file
 *
 * @brief  Modules detecting functionality
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "binary/container.h"
#include "module/holder.h"
#include "parameters/accessor.h"

#include "string_view.h"

namespace Log
{
  class ProgressCallback;
}

namespace ZXTune
{
  class DataLocation;
}  // namespace ZXTune

//! @brief Global library namespace
namespace Module
{
  class OverridesProvider
  {
  public:
    virtual ~OverridesProvider() = default;

    //! @return optional view over custom per-Holder properties and options
    virtual Parameters::Accessor::Ptr GetModuleOverrides(StringView subpath) const = 0;
  };

  class DetectCallback : public OverridesProvider
  {
  public:
    virtual ~DetectCallback() = default;

    Parameters::Accessor::Ptr GetModuleOverrides(StringView /*subpath*/) const override
    {
      return {};
    }

    //! @brief Process module
    //! @param location Location with data limited to detected module's container and the module
    //!                 type as the last plugins chain element
    virtual void ProcessModule(const ZXTune::DataLocation& location, Module::Holder::Ptr holder) = 0;
    virtual void ProcessUnknownData(const ZXTune::DataLocation& /*location*/){};
    virtual Log::ProgressCallback* GetProgress() const = 0;
  };
}  // namespace Module
