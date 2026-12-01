/**
 *
 * @file
 *
 * @brief  Detect callback helpers
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "core/module_detect.h"

#include "string_view.h"

#include <utility>

namespace Module
{
  // Helper classes
  class DetectCallbackDelegate : public DetectCallback
  {
  public:
    explicit DetectCallbackDelegate(DetectCallback& delegate)
      : Delegate(delegate)
    {}

    Parameters::Accessor::Ptr GetModuleOverrides(StringView subpath) const override
    {
      return Delegate.GetModuleOverrides(subpath);
    }

    void ProcessModule(const ZXTune::DataLocation& location, Module::Holder::Ptr holder) override
    {
      return Delegate.ProcessModule(location, std::move(holder));
    }

    void ProcessUnknownData(const ZXTune::DataLocation& location) override
    {
      return Delegate.ProcessUnknownData(location);
    }

    Log::ProgressCallback* GetProgress() const override
    {
      return Delegate.GetProgress();
    }

  protected:
    DetectCallback& Delegate;
  };
}  // namespace Module
