/**
 *
 * @file
 *
 * @brief  Module factory interface
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "binary/container.h"
#include "formats/chiptune/container.h"
#include "module/holder.h"
#include "parameters/accessor.h"
#include "parameters/container.h"

#include <utility>

namespace Formats::Multitrack
{
  class Container;
}

namespace Module
{
  template<class T>
  using WithSource = std::pair<T, Formats::Chiptune::Container::Ptr>;

  using FactoryResult = WithSource<Holder::Ptr>;

  template<class ContainerType, class ResultType = Holder::Ptr>
  class BaseFactory
  {
  public:
    using Ptr = std::unique_ptr<const BaseFactory>;
    virtual ~BaseFactory() = default;

    virtual ResultType CreateModule(Parameters::Accessor::Ptr params, const ContainerType& data,
                                    Parameters::Container::Ptr properties) const = 0;
  };

  using Factory = BaseFactory<Binary::Container, FactoryResult>;
  using ExternalParsingFactory = BaseFactory<Formats::Chiptune::Container>;

  class MultitrackFactory : public BaseFactory<Formats::Multitrack::Container>
  {
  public:
    using Ptr = std::shared_ptr<const MultitrackFactory>;
  };
}  // namespace Module
