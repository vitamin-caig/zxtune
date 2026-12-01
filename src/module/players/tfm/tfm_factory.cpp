/**
 *
 * @file
 *
 * @brief  TFM-based modules factory implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/players/tfm/tfm_factory.h"

#include "module/players/properties_helper.h"
#include "module/players/tfm/tfm_base.h"
#include "module/players/tfm/tfm_parameters.h"

#include "make_ptr.h"

#include <utility>

namespace Module::TFM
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
        props.SetSupportedParameters(ChipParameters::ALL);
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
}  // namespace Module::TFM
