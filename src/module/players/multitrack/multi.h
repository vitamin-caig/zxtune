/**
 *
 * @file
 *
 * @brief  multidevice-based chiptunes support
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "module/holder.h"
#include "parameters/container.h"

#include <vector>

namespace Module::Multi
{
  using HoldersArray = std::vector<Holder::Ptr>;

  //! @brief Provides access to the single underlying holder of a wrapper
  class DelegateHolder
  {
  public:
    virtual ~DelegateHolder() = default;

    //! @return retained delegate, or null for a non-single wrapper
    virtual const Holder* GetDelegate() const = 0;
  };

  //! @brief Returns the innermost holder after unwrapping single-delegate wrappers
  const Holder* GetDelegateHolder(const Holder& holder);

  // first holder is used as a main one
  Module::Holder::Ptr CreateHolder(Parameters::Container::Ptr tuneProperties, HoldersArray holders);
}  // namespace Module::Multi
