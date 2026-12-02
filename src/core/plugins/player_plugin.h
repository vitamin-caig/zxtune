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
#include "formats/chiptune/container.h"
#include "module/holder.h"
#include "parameters/accessor.h"
#include "parameters/container.h"

#include "string_view.h"

namespace ZXTune
{
  class PlayerDetectCallback
  {
  public:
    virtual ~PlayerDetectCallback() = default;

    virtual Parameters::Accessor::Ptr GetModuleOverrides(StringView subpath) const = 0;

    //! @param location Published location bound to the parsed source, with the player id as chain tail.
    //!        Borrowed for the duration of the call.
    //! @param properties Module properties to publish metadata into. Borrowed for the duration of the call.
    virtual void ProcessModule(const DataLocation& location, Module::Holder::Ptr holder,
                               Parameters::Container& properties) = 0;
  };

  class PlayerPlugin : public Plugin
  {
  public:
    using Ptr = std::shared_ptr<const PlayerPlugin>;

    static const std::vector<Ptr>& Enumerate();

    virtual Binary::Format::Ptr GetFormat() const = 0;

    //! @brief Detect modules in data
    virtual Analysis::Result::Ptr Detect(Parameters::Accessor::Ptr params, DataLocation::Ptr inputData,
                                         PlayerDetectCallback& callback) const = 0;

    //! @brief Open module directly
    //! @return Holder and the parsed source used as bound location data. On success both are
    //!         non-null and the source size is the consumed source size.
    virtual Module::FactoryResult TryOpen(Parameters::Accessor::Ptr params, Binary::Container::Ptr data,
                                          Parameters::Container::Ptr properties) const = 0;
  };
}  // namespace ZXTune
