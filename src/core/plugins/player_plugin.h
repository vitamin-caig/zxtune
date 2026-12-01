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
#include "parameters/accessor.h"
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
    virtual Analysis::Result::Ptr Detect(Parameters::Accessor::Ptr params, DataLocation::Ptr inputData,
                                         Module::DetectCallback& callback) const = 0;

    //! @brief Open module directly
    //! @return Holder and the parsed source used as bound location data. On success both are
    //!         non-null and the source size is the consumed source size.
    virtual Module::FactoryResult TryOpen(Parameters::Accessor::Ptr params, const Binary::Container& data,
                                          Parameters::Container::Ptr properties) const = 0;
  };
}  // namespace ZXTune
