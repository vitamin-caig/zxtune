/**
 *
 * @file
 *
 * @brief  Player plugin implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "core/plugins/players/plugin.h"

#include "core/plugins/scan_result.h"
#include "core/src/location.h"
#include "module/players/properties_helper.h"

#include "core/module_detect.h"
#include "core/plugin_attrs.h"
#include "parameters/container.h"
#include "parameters/merged_accessor.h"
#include "parameters/merged_container.h"

#include "make_ptr.h"

#include <utility>

namespace ZXTune
{
  class CommonPlayerPlugin : public PlayerPlugin
  {
  public:
    CommonPlayerPlugin(PluginId id, uint_t caps, Formats::Chiptune::Decoder::Ptr decoder, Module::Factory::Ptr factory)
      : Identifier(id)
      , Caps(caps)
      , Decoder(std::move(decoder))
      , Factory(std::move(factory))
    {}

    PluginId Id() const override
    {
      return Identifier;
    }

    StringView Description() const override
    {
      return Decoder->GetDescription();
    }

    uint_t Capabilities() const override
    {
      return Caps;
    }

    Binary::Format::Ptr GetFormat() const override
    {
      return Decoder->GetFormat();
    }

    Analysis::Result::Ptr Detect(Parameters::Accessor::Ptr params, DataLocation::Ptr inputData,
                                 Module::DetectCallback& callback) const override
    {
      auto data = inputData->GetData();
      if (Decoder->Check(*data))
      {
        auto targetProperties = Parameters::Container::Create();
        if (auto overrides = callback.GetModuleOverrides(inputData->GetPath()->AsString()))
        {
          targetProperties = Parameters::CreateMergedContainer(std::move(overrides), std::move(targetProperties));
        }
        auto parameters = Parameters::CreateMergedAccessor(targetProperties, params);
        Module::PropertiesHelper props(*targetProperties);
        props.SetContainer(inputData->GetPluginsChain()->AsString());
        auto result = Factory->CreateModule(std::move(parameters), *data, targetProperties);
        if (const auto usedSize = result.second ? result.second->Size() : 0;
            result.first && usedSize && usedSize <= data->Size())
        {
          props.SetSource(*result.second);
          props.SetType(Identifier);
          inputData = CreateLocationWithData(std::move(inputData), std::move(result.second));
          callback.ProcessModule(*inputData, std::move(result.first));
          return Analysis::CreateMatchedResult(usedSize);
        }
      }
      return ZXTune::CreateUnmatchedResult(*params, Decoder->GetFormat(), std::move(data));
    }

    Module::FactoryResult TryOpen(Parameters::Accessor::Ptr params, const Binary::Container& data,
                                  Parameters::Container::Ptr properties) const override
    {
      if (Decoder->Check(data))
      {
        auto targetProperties = std::move(properties);
        auto parameters = Parameters::CreateMergedAccessor(targetProperties, params);
        Module::PropertiesHelper props(*targetProperties);
        auto result = Factory->CreateModule(std::move(parameters), data, targetProperties);
        if (result.first && result.second)
        {
          props.SetSource(*result.second);
          props.SetType(Identifier);
          return result;
        }
      }
      return {};
    }

  private:
    const PluginId Identifier;
    const uint_t Caps;
    const Formats::Chiptune::Decoder::Ptr Decoder;
    const Module::Factory::Ptr Factory;
  };

  PlayerPlugin::Ptr CreatePlayerPlugin(PluginId id, uint_t caps, Formats::Chiptune::Decoder::Ptr decoder,
                                       Module::Factory::Ptr factory)
  {
    return MakePtr<CommonPlayerPlugin>(id, caps | Capabilities::Category::MODULE, std::move(decoder),
                                       std::move(factory));
  }

  class ExternalParsingPlayerPlugin : public PlayerPlugin
  {
  public:
    ExternalParsingPlayerPlugin(PluginId id, uint_t caps, Formats::Chiptune::Decoder::Ptr decoder,
                                Module::ExternalParsingFactory::Ptr factory)
      : Identifier(id)
      , Caps(caps)
      , Decoder(std::move(decoder))
      , Factory(std::move(factory))
    {}

    PluginId Id() const override
    {
      return Identifier;
    }

    StringView Description() const override
    {
      return Decoder->GetDescription();
    }

    uint_t Capabilities() const override
    {
      return Caps;
    }

    Binary::Format::Ptr GetFormat() const override
    {
      return Decoder->GetFormat();
    }

    Analysis::Result::Ptr Detect(Parameters::Accessor::Ptr params, DataLocation::Ptr inputData,
                                 Module::DetectCallback& callback) const override
    {
      auto data = inputData->GetData();
      if (const auto container = Decoder->Decode(*data))
      {
        auto targetProperties = Parameters::Container::Create();
        if (auto overrides = callback.GetModuleOverrides(inputData->GetPath()->AsString()))
        {
          targetProperties = Parameters::CreateMergedContainer(std::move(overrides), std::move(targetProperties));
        }
        auto parameters = Parameters::CreateMergedAccessor(targetProperties, params);
        Module::PropertiesHelper props(*targetProperties);
        props.SetContainer(inputData->GetPluginsChain()->AsString());
        if (auto holder = Factory->CreateModule(std::move(parameters), *container, targetProperties))
        {
          props.SetSource(*container);
          props.SetType(Identifier);
          const auto usedSize = container->Size();
          inputData = CreateLocationWithData(std::move(inputData), std::move(container));
          callback.ProcessModule(*inputData, std::move(holder));
          return Analysis::CreateMatchedResult(usedSize);
        }
      }
      return ZXTune::CreateUnmatchedResult(*params, Decoder->GetFormat(), std::move(data));
    }

    Module::FactoryResult TryOpen(Parameters::Accessor::Ptr params, const Binary::Container& data,
                                  Parameters::Container::Ptr properties) const override
    {
      if (auto container = Decoder->Decode(data))
      {
        auto targetProperties = std::move(properties);
        auto parameters = Parameters::CreateMergedAccessor(targetProperties, params);
        Module::PropertiesHelper props(*targetProperties);
        if (auto holder = Factory->CreateModule(std::move(parameters), *container, targetProperties))
        {
          props.SetSource(*container);
          props.SetType(Identifier);
          return {std::move(holder), std::move(container)};
        }
      }
      return {};
    }

  private:
    const PluginId Identifier;
    const uint_t Caps;
    const Formats::Chiptune::Decoder::Ptr Decoder;
    const Module::ExternalParsingFactory::Ptr Factory;
  };

  PlayerPlugin::Ptr CreatePlayerPlugin(PluginId id, uint_t caps, Formats::Chiptune::Decoder::Ptr decoder,
                                       Module::ExternalParsingFactory::Ptr factory)
  {
    return MakePtr<ExternalParsingPlayerPlugin>(id, caps | Capabilities::Category::MODULE, std::move(decoder),
                                                std::move(factory));
  }
}  // namespace ZXTune
