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

    Analysis::Result::Ptr Detect(const Parameters::Accessor& params, DataLocation::Ptr inputData,
                                 Module::DetectCallback& callback) const override
    {
      auto data = inputData->GetData();
      if (Decoder->Check(*data))
      {
        auto properties = callback.CreateInitialProperties(inputData->GetPath()->AsString());
        Module::PropertiesHelper props(*properties);
        props.SetContainer(inputData->GetPluginsChain()->AsString());
        auto [holder, source] = Factory->CreateModule(params, *data, properties);
        if (const auto usedSize = source ? source->Size() : 0; holder && usedSize && usedSize <= data->Size())
        {
          props.SetSource(*source);
          props.SetType(Identifier);
          inputData = CreateTrimmedLocation(std::move(inputData), usedSize);
          callback.ProcessModule(*inputData, std::move(holder));
          return Analysis::CreateMatchedResult(usedSize);
        }
      }
      return ZXTune::CreateUnmatchedResult(params, Decoder->GetFormat(), std::move(data));
    }

    Module::FactoryResult TryOpen(const Parameters::Accessor& params, const Binary::Container& data,
                                  Parameters::Container::Ptr properties) const override
    {
      if (Decoder->Check(data))
      {
        auto result = Factory->CreateModule(params, data, properties);
        if (result.first && result.second)
        {
          Module::PropertiesHelper props(*properties);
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

    Analysis::Result::Ptr Detect(const Parameters::Accessor& params, DataLocation::Ptr inputData,
                                 Module::DetectCallback& callback) const override
    {
      auto data = inputData->GetData();
      if (const auto container = Decoder->Decode(*data))
      {
        auto properties = callback.CreateInitialProperties(inputData->GetPath()->AsString());
        Module::PropertiesHelper props(*properties);
        props.SetContainer(inputData->GetPluginsChain()->AsString());
        if (auto holder = Factory->CreateModule(params, *container, properties))
        {
          props.SetSource(*container);
          props.SetType(Identifier);
          const auto usedSize = container->Size();
          inputData = CreateTrimmedLocation(std::move(inputData), usedSize);
          callback.ProcessModule(*inputData, std::move(holder));
          return Analysis::CreateMatchedResult(usedSize);
        }
      }
      return ZXTune::CreateUnmatchedResult(params, Decoder->GetFormat(), std::move(data));
    }

    Module::FactoryResult TryOpen(const Parameters::Accessor& params, const Binary::Container& data,
                                  Parameters::Container::Ptr properties) const override
    {
      if (auto container = Decoder->Decode(data))
      {
        if (auto holder = Factory->CreateModule(params, *container, properties))
        {
          Module::PropertiesHelper props(*properties);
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
