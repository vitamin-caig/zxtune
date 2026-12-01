/**
 *
 * @file
 *
 * @brief  DAC-based modules factory implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/players/dac/dac_factory.h"

#include "module/players/dac/dac_base.h"
#include "module/players/dac/dac_properties_helper.h"

#include "make_ptr.h"

#include <utility>

namespace Module::DAC
{
  class GenericFactory : public Module::Factory
  {
  public:
    explicit GenericFactory(Factory create)
      : Create(create)
    {}

    Module::FactoryResult CreateModule(Parameters::Accessor::Ptr /*params*/, const Binary::Container& data,
                                       Parameters::Container::Ptr properties) const override
    {
      PropertiesHelper props(*properties);
      if (auto [chiptune, source] = Create(data, props); chiptune)
      {
        return {CreateHolder(std::move(chiptune), std::move(properties)), std::move(source)};
      }
      return {};
    }

  private:
    const Factory Create;
  };

  Module::Factory::Ptr CreateModuleFactory(Factory create)
  {
    return MakePtr<GenericFactory>(create);
  }
}  // namespace Module::DAC
