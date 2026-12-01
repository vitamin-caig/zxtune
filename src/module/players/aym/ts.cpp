/**
 *
 * @file
 *
 * @brief  TurboSound containers support
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/players/aym/ts.h"

#include "formats/chiptune/aym/turbosound.h"
#include "module/players/aym/aym_base.h"
#include "module/players/aym/aym_properties_helper.h"
#include "module/players/aym/turbosound.h"
#include "module/players/multitrack/multi.h"
#include "module/players/properties_helper.h"

#include "debug/log.h"
#include "module/attributes.h"
#include "parameters/accessor.h"
#include "parameters/container.h"
#include "parameters/identifiers_set.h"
#include "parameters/merged_accessor.h"

#include "make_ptr.h"

#include <utility>

namespace Module::TS
{
  const Debug::Stream Dbg("Module::TS");

  class DataBuilder : public Formats::Chiptune::TurboSound::Builder
  {
  public:
    DataBuilder(Parameters::Accessor::Ptr params, const Binary::Container& data, const Factory& delegate)
      : Params(params)
      , Data(data)
      , Delegate(delegate)
    {}

    void SetFirstSubmoduleLocation(std::size_t offset, std::size_t size) override
    {
      if (!LoadChiptune(offset, size, First, FirstProperties))
      {
        Dbg("Failed to create first module");
      }
    }

    void SetSecondSubmoduleLocation(std::size_t offset, std::size_t size) override
    {
      if (!LoadChiptune(offset, size, Second, SecondProperties))
      {
        Dbg("Failed to create second module");
      }
    }

    bool HasResult() const
    {
      return First && Second;
    }

    AYM::Chiptune::Ptr GetFirst() const
    {
      return First;
    }

    AYM::Chiptune::Ptr GetSecond() const
    {
      return Second;
    }

    Parameters::Accessor::Ptr GetFirstProperties() const
    {
      return FirstProperties;
    }

    Parameters::Accessor::Ptr GetSecondProperties() const
    {
      return SecondProperties;
    }

  private:
    bool LoadChiptune(std::size_t offset, std::size_t size, AYM::Chiptune::Ptr& tune,
                      Parameters::Accessor::Ptr& properties) const
    {
      const auto content = Data.GetSubcontainer(offset, size);
      if (const auto opened = TryOpenAYModule(*content))
      {
        if (const auto* holder = dynamic_cast<const AYM::Holder*>(Multi::GetDelegateHolder(*opened)))
        {
          tune = holder->GetChiptune();
          properties = holder->GetModuleProperties();
          return true;
        }
      }
      return false;
    }

    Module::Holder::Ptr TryOpenAYModule(const Binary::Container& data) const
    {
      auto targetProperties = Parameters::Container::Create();
      auto parameters = Parameters::CreateMergedAccessor(targetProperties, Params);
      return Delegate.CreateModule(std::move(parameters), data, std::move(targetProperties)).first;
    }

  private:
    const Parameters::Accessor::Ptr Params;
    const Binary::Container& Data;
    const Factory& Delegate;
    AYM::Chiptune::Ptr First;
    AYM::Chiptune::Ptr Second;
    Parameters::Accessor::Ptr FirstProperties;
    Parameters::Accessor::Ptr SecondProperties;
  };

  class Factory : public Module::Factory
  {
  public:
    explicit Factory(Ptr delegate)
      : Delegate(std::move(delegate))
    {}

    Module::FactoryResult CreateModule(Parameters::Accessor::Ptr params, const Binary::Container& data,
                                       Parameters::Container::Ptr properties) const override
    {
      DataBuilder dataBuilder(params, data, *Delegate);
      if (auto container = Formats::Chiptune::TurboSound::Parse(data, dataBuilder))
      {
        if (dataBuilder.HasResult())
        {
          AYM::PropertiesHelper props(*properties);
          props.SetChipsCount(Devices::TurboSound::CHIPS);
          // A composite supports everything its parts do
          const auto firstIds = Parameters::GetString(*dataBuilder.GetFirstProperties(), ATTR_SUPPORTED_PARAMETERS);
          const auto secondIds = Parameters::GetString(*dataBuilder.GetSecondProperties(), ATTR_SUPPORTED_PARAMETERS);
          props.SetSupportedParameters(Parameters::IdentifiersSet::Parse(firstIds)
                                       | Parameters::IdentifiersSet::Parse(secondIds));
          auto moduleProperties = TurboSound::CreateModuleProperties(
              std::move(properties), dataBuilder.GetFirstProperties(), dataBuilder.GetSecondProperties());
          auto chiptune = TurboSound::CreateChiptune(dataBuilder.GetFirst(), dataBuilder.GetSecond());
          return {TurboSound::CreateHolder(std::move(chiptune), std::move(moduleProperties)), std::move(container)};
        }
      }
      return {};
    }

  private:
    const Ptr Delegate;
  };

  Factory::Ptr CreateFactory(Factory::Ptr delegate)
  {
    return MakePtr<Factory>(std::move(delegate));
  }
}  // namespace Module::TS
