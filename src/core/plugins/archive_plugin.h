/**
 *
 * @file
 *
 * @brief  ArchivePlugin interface
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "core/plugins/player_plugin.h"
#include "core/src/location.h"

#include "analysis/result.h"
#include "core/plugin.h"
#include "parameters/accessor.h"
#include "tools/progress_callback.h"

namespace ZXTune
{
  class ArchiveCallback : public PlayerDetectCallback
  {
  public:
    ~ArchiveCallback() override = default;

    virtual void ProcessUnknownData(const DataLocation& location) = 0;
    virtual Log::ProgressCallback* GetProgress() const = 0;
    virtual void ProcessData(DataLocation::Ptr data) = 0;
  };

  class ArchivePlugin : public Plugin
  {
  public:
    using Ptr = std::shared_ptr<const ArchivePlugin>;

    static const std::vector<Ptr>& Enumerate();

    virtual Binary::Format::Ptr GetFormat() const = 0;

    //! @brief Detect modules in data
    virtual Analysis::Result::Ptr Detect(Parameters::Accessor::Ptr params, DataLocation::Ptr inputData,
                                         ArchiveCallback& callback) const = 0;

    virtual DataLocation::Ptr TryOpen(const Parameters::Accessor& params, DataLocation::Ptr inputData,
                                      const Analysis::Path& pathToOpen) const = 0;
  };
}  // namespace ZXTune
