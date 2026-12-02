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

#include <optional>

namespace ZXTune
{
  class ArchiveCallback : public PlayerDetectCallback
  {
  public:
    ~ArchiveCallback() override = default;

    virtual void ProcessUnknownData(const DataLocation& location) = 0;
    virtual Log::ProgressCallback* GetProgress() const = 0;
    virtual void ProcessData(DataLocation data) = 0;
  };

  class ArchivePlugin : public Plugin
  {
  public:
    using Ptr = std::shared_ptr<const ArchivePlugin>;

    static const std::vector<Ptr>& Enumerate();

    virtual Binary::Format::Ptr GetFormat() const = 0;

    //! @brief Detect modules in data
    virtual Analysis::Result::Ptr Detect(Parameters::Accessor::Ptr params, const DataLocation& input,
                                         ArchiveCallback& callback) const = 0;

    virtual std::optional<DataLocation> TryOpen(const Parameters::Accessor& params, const DataLocation& input,
                                                const Subpath& pathToOpen) const = 0;
  };
}  // namespace ZXTune
