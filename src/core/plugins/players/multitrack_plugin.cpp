/**
 *
 * @file
 *
 * @brief  Multitrack player plugin implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "core/plugins/players/multitrack_plugin.h"

#include "core/plugins/archives/archived.h"
#include "core/plugins/scan_result.h"
#include "core/src/location.h"
#include "formats/archived/multitrack/filename.h"

#include "analysis/path.h"
#include "core/plugin_attrs.h"
#include "debug/log.h"
#include "parameters/accessor.h"
#include "parameters/container.h"
#include "parameters/merged_accessor.h"
#include "parameters/merged_container.h"
#include "tools/xrange.h"

#include "make_ptr.h"
#include "string_view.h"

#include <utility>

namespace ZXTune
{
  const Debug::Stream MultistreamDbg("Core::Multistream");

  struct Filename
  {
    static std::optional<std::size_t> FindIndex(StringView str)
    {
      auto res = Formats::Archived::MultitrackArchives::ParseFilename(str);
      if (res && *res > 0)
      {
        return *res - 1;
      }
      else
      {
        return {};
      }
    }

    static String FromIndex(uint_t idx)
    {
      return Formats::Archived::MultitrackArchives::CreateFilename(idx + 1);
    }
  };

  class SelectedTrackContainer : public Formats::Multitrack::Container
  {
  public:
    virtual const void* GetOrigin() const = 0;
  };

  class MultitrackCombinedPlugin
    : public PlayerPlugin
    , public ArchivePlugin
  {
  public:
    using Ptr = std::shared_ptr<const MultitrackCombinedPlugin>;

    MultitrackCombinedPlugin(PluginId id, uint_t caps, Formats::Multitrack::Decoder::Ptr decoder,
                             Module::MultitrackFactory::Ptr factory)
      : Identifier(id)
      , Caps(caps | Capabilities::Category::MODULE)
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

    // PlayerPlugin
    Analysis::Result::Ptr Detect(Parameters::Accessor::Ptr params, DataLocation::Ptr inputData,
                                 PlayerDetectCallback& callback) const override
    {
      return DetectModules(std::move(params), std::move(inputData), callback);
    }

    Module::FactoryResult TryOpen(Parameters::Accessor::Ptr params, Binary::Container::Ptr data,
                                  Parameters::Container::Ptr properties) const override
    {
      if (!Decoder->Check(*data))
      {
        return {};
      }
      // Single-use: consumes params/properties after the content branch is selected.
      const auto create = [&](Formats::Multitrack::Container::Ptr content) -> Module::FactoryResult {
        auto parameters = Parameters::CreateMergedAccessor(properties, std::move(params));
        if (auto holder = Factory->CreateModule(std::move(parameters), *content, std::move(properties)))
        {
          return {std::move(holder), std::move(content)};
        }
        return {};
      };
      if (auto selected = std::dynamic_pointer_cast<const SelectedTrackContainer>(data))
      {
        if (selected->GetOrigin() != Decoder.get())
        {
          return {};
        }
        return create(std::move(selected));
      }
      auto container = Decoder->Decode(*data);
      if (container && container->TracksCount() == 1)
      {
        return create(std::move(container));
      }
      return {};
    }

    // ArchivePlugin
    Analysis::Result::Ptr Detect(Parameters::Accessor::Ptr params, DataLocation::Ptr inputData,
                                 ArchiveCallback& callback) const override
    {
      return DetectModules(std::move(params), std::move(inputData), callback);
    }

    DataLocation::Ptr TryOpen(const Parameters::Accessor& /*params*/, DataLocation::Ptr inputData,
                              const Analysis::Path& pathToOpen) const override
    {
      if (const auto index = Filename::FindIndex(pathToOpen.AsString()))
      {
        if (auto container = Decoder->Decode(*inputData->GetData()))
        {
          const auto tracksCount = container->TracksCount();
          if (tracksCount > 1 && *index < tracksCount)
          {
            auto subData = MakePtr<ChangedTrackIndexAdapter>(std::move(container), *index, Decoder.get());
            return CreateSubpathLocation(std::move(inputData), std::move(subData), Filename::FromIndex(*index));
          }
        }
      }
      return {};
    }

  private:
    Analysis::Result::Ptr DetectModules(Parameters::Accessor::Ptr params, DataLocation::Ptr inputData,
                                        PlayerDetectCallback& callback) const
    {
      auto data = inputData->GetData();
      if (auto container = Decoder->Decode(*data))
      {
        const auto usedSize = container->Size();
        if (DetectModules(params, std::move(inputData), container, callback))
        {
          return Analysis::CreateMatchedResult(usedSize);
        }
      }
      return ZXTune::CreateUnmatchedResult(*params, Decoder->GetFormat(), std::move(data));
    }

    bool DetectModules(Parameters::Accessor::Ptr params, DataLocation::Ptr inputData,
                       const Formats::Multitrack::Container::Ptr& container, PlayerDetectCallback& callback) const
    {
      const auto tracksCount = container->TracksCount();
      if (tracksCount == 0)
      {
        return false;
      }
      if (tracksCount == 1)
      {
        MultistreamDbg("{}: detect in single track container", Identifier);
        return ProcessSubtrack(std::move(params), std::move(inputData), container, callback);
      }
      MultistreamDbg("{}: detect in all {} tracks", Identifier, tracksCount);
      return ProcessAllSubtracks(std::move(params), inputData, container, callback);
    }

    bool ProcessSubtrack(Parameters::Accessor::Ptr params, DataLocation::Ptr inputData,
                         Formats::Multitrack::Container::Ptr container, PlayerDetectCallback& callback) const
    {
      auto targetProperties = Parameters::Container::Create();
      if (auto overrides = callback.GetModuleOverrides(inputData->GetPath()->AsString()))
      {
        targetProperties = Parameters::CreateMergedContainer(std::move(overrides), std::move(targetProperties));
      }
      auto parameters = Parameters::CreateMergedAccessor(targetProperties, std::move(params));
      if (auto holder = Factory->CreateModule(std::move(parameters), *container, targetProperties))
      {
        auto location = CreateModuleLocation(std::move(inputData), std::move(container), Identifier);
        callback.ProcessModule(*location, std::move(holder), *targetProperties);
        return true;
      }
      return false;
    }

    bool ProcessAllSubtracks(Parameters::Accessor::Ptr params, const DataLocation::Ptr& inputData,
                             const Formats::Multitrack::Container::Ptr& container, PlayerDetectCallback& callback) const
    {
      bool result = false;
      for (auto index : xrange(container->TracksCount()))
      {
        const auto subData = MakePtr<ChangedTrackIndexAdapter>(container, index, Decoder.get());
        auto trackData = CreateSubpathLocation(inputData, subData, Filename::FromIndex(index));
        if (ProcessSubtrack(params, std::move(trackData), std::move(subData), callback))
        {
          result = true;
        }
      }
      return result;
    }

    class ChangedTrackIndexAdapter : public SelectedTrackContainer
    {
    public:
      ChangedTrackIndexAdapter(Formats::Multitrack::Container::Ptr delegate, uint_t index, const void* origin)
        : Delegate(std::move(delegate))
        , Index(index)
        , Origin(origin)
      {}

      const void* Start() const override
      {
        return Delegate->Start();
      }

      std::size_t Size() const override
      {
        return Delegate->Size();
      }

      Binary::Container::Ptr GetSubcontainer(std::size_t offset, std::size_t size) const override
      {
        return Delegate->GetSubcontainer(offset, size);
      }

      uint_t Checksum() const override
      {
        return Delegate->Checksum();
      }

      uint_t FixedChecksum() const override
      {
        return Delegate->FixedChecksum();
      }

      uint_t TracksCount() const override
      {
        return Delegate->TracksCount();
      }

      uint_t StartTrackIndex() const override
      {
        return Index;
      }

      const void* GetOrigin() const override
      {
        return Origin;
      }

    private:
      const Formats::Multitrack::Container::Ptr Delegate;
      const uint_t Index;
      const void* const Origin;
    };

    const PluginId Identifier;
    const uint_t Caps;
    const Formats::Multitrack::Decoder::Ptr Decoder;
    const Module::MultitrackFactory::Ptr Factory;
  };

  PlayerPlugin::Ptr CreateMultitrackPlugin(PluginId id, uint_t caps, Formats::Multitrack::Decoder::Ptr decoder,
                                           Module::MultitrackFactory::Ptr factory)
  {
    return MakePtr<MultitrackCombinedPlugin>(id, caps, std::move(decoder), std::move(factory));
  }
}  // namespace ZXTune
