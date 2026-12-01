/**
 *
 * @file
 *
 * @brief  PlayerPlugin interface declaration
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "core/src/location.h"
#include "module/players/factory.h"

#include "analysis/result.h"
#include "core/plugin.h"
#include "module/holder.h"
#include "parameters/container.h"

namespace Module
{
  class DetectCallback;
}

namespace ZXTune
{
  class PlayerPlugin : public Plugin
  {
  public:
    using Ptr = std::shared_ptr<const PlayerPlugin>;

    static const std::vector<Ptr>& Enumerate();

    virtual Binary::Format::Ptr GetFormat() const = 0;

    //! @brief Detect modules in data
    virtual Analysis::Result::Ptr Detect(const Parameters::Accessor& params, DataLocation::Ptr inputData,
                                         Module::DetectCallback& callback) const = 0;

    //! @brief Open module directly, returning parsed source to bound location data
    virtual Module::FactoryResult TryOpen(const Parameters::Accessor& params, const Binary::Container& data,
                                          Parameters::Container::Ptr initialProperties) const = 0;
  };
}  // namespace ZXTune
