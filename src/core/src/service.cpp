/**
 *
 * @file
 *
 * @brief  Core service implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "core/service.h"

#include "core/plugins/archive_plugin.h"
#include "core/plugins/player_plugin.h"
#include "core/src/l10n.h"
#include "core/src/location.h"
#include "module/players/properties_helper.h"

#include "core/additional_files_resolve.h"
#include "debug/log.h"
#include "parameters/container.h"
#include "parameters/merged_container.h"
#include "strings/map.h"

#include "error_tools.h"
#include "make_ptr.h"
#include "string_view.h"

#include <cassert>
#include <memory>
#include <optional>
#include <utility>

namespace ZXTune
{
  const Debug::Stream Dbg("Core::Service");
  using Module::translate;

  class LocationSource
  {
  public:
    virtual ~LocationSource() = default;

    virtual DataLocation OpenLocation(Binary::Container::Ptr data, StringView subpath) const = 0;
  };

  class AdditionalFilesResolver
  {
  public:
    using Ptr = std::shared_ptr<const AdditionalFilesResolver>;

    AdditionalFilesResolver(const LocationSource& src, Binary::Container::Ptr data)
      : Source(std::make_unique<FullpathFilesSource>(src, std::move(data)))
    {}

    // @throws Error
    void Resolve(const Subpath& path, const Module::Holder& holder) const
    {
      if (const auto* const files = dynamic_cast<const Module::AdditionalFiles*>(&holder))
      {
        if (auto dir = path.GetParent())
        {
          const ArchivedFilesSource source(std::move(*dir), Source);
          ResolveAdditionalFiles(source, *files);
        }
      }
    }

  private:
    class ArchivedFilesSource : public Module::AdditionalFilesSource
    {
    public:
      ArchivedFilesSource(Subpath dir, const Module::AdditionalFilesSource& delegate)
        : Dir(std::move(dir))
        , Delegate(delegate)
      {}

      Binary::Container::Ptr Get(StringView name) const override
      {
        const auto subpath = Dir.Append(name).AsString();
        Dbg("Resolve '{}' as '{}'", name, subpath);
        return Delegate.Get(subpath);
      }

    private:
      const Subpath Dir;
      const AdditionalFilesSource& Delegate;
    };

    class CachedFilesSource : public Module::AdditionalFilesSource
    {
    public:
      CachedFilesSource(std::unique_ptr<const Module::AdditionalFilesSource> delegate)
        : Delegate(std::move(delegate))
      {}

      Binary::Container::Ptr Get(StringView name) const override
      {
        auto& cached = Cache[name];
        if (!cached)
        {
          cached = Delegate->Get(name);
        }
        else
        {
          Dbg("Use cached");
        }
        return cached;
      }

    private:
      const std::unique_ptr<const AdditionalFilesSource> Delegate;
      mutable Strings::ValueMap<Binary::Container::Ptr> Cache;
    };

    class FullpathFilesSource : public Module::AdditionalFilesSource
    {
    public:
      FullpathFilesSource(const LocationSource& src, Binary::Container::Ptr data)
        : Src(src)
        , Data(std::move(data))
      {}

      Binary::Container::Ptr Get(StringView name) const override
      {
        const auto location = Src.OpenLocation(Data, name);
        return location.Data;
      }

    private:
      const LocationSource& Src;
      const Binary::Container::Ptr Data;
    };

  private:
    const CachedFilesSource Source;
  };

  class ServiceImpl;

  class DetectionCallback : public ArchiveCallback
  {
  public:
    DetectionCallback(const ServiceImpl& svc, Binary::Container::Ptr data, Module::DetectCallback& delegate,
                      bool useProgress);

  private:
    DetectionCallback(const ServiceImpl& svc, AdditionalFilesResolver::Ptr resolver, Module::DetectCallback& delegate,
                      bool useProgress);

  public:
    Parameters::Accessor::Ptr GetModuleOverrides(StringView subpath) const override
    {
      return Delegate.GetModuleOverrides(subpath);
    }

    void ProcessUnknownData(const DataLocation& location) override
    {
      Delegate.ProcessUnknownData(location);
    }

    Log::ProgressCallback* GetProgress() const override
    {
      return UseProgress ? Delegate.GetProgress() : nullptr;
    }

    void ProcessData(DataLocation data) override;

    void ProcessModule(const ModuleLocation& location, Module::Holder::Ptr holder,
                       Parameters::Container& properties) override;

  private:
    const ServiceImpl& Svc;
    const AdditionalFilesResolver::Ptr Resolver;
    Module::DetectCallback& Delegate;
    const bool UseProgress;
  };

  class ServiceImpl
    : public Service
    , private LocationSource
  {
  public:
    explicit ServiceImpl(Parameters::Accessor::Ptr params)
      : Params(std::move(params))
      , CombinedArchives(EnumerateCombinedArchives())
    {}

    OpenResult OpenModule(Binary::Container::Ptr data, StringView subpath,
                          const Module::OverridesProvider* overrides) const override
    {
      auto location = OpenLocation(data, subpath);
      auto targetProperties = Parameters::Container::Create();
      if (auto moduleOverrides = overrides ? overrides->GetModuleOverrides(location.Path.AsString())
                                           : Parameters::Accessor::Ptr{})
      {
        targetProperties = Parameters::CreateMergedContainer(std::move(moduleOverrides), std::move(targetProperties));
      }
      Module::PropertiesHelper props(*targetProperties);
      for (const auto& plugin : PlayerPlugin::Enumerate())
      {
        // Failed plugins must not leak their properties into the result.
        auto pluginProperties = Parameters::Container::Create();
        auto result = plugin->TryOpen(Params, location.Data,
                                      Parameters::CreateMergedContainer(targetProperties, pluginProperties));
        if (!result.first)
        {
          continue;
        }
        // Must be after TryOpen so nested streams resolve their own type first.
        const auto type = plugin->Id();
        props.SetType(type);
        props.SetSource(*result.second);
        AdditionalFilesResolver resolver(*this, std::move(data));
        resolver.Resolve(location.Path, *result.first);
        props.SetContainer(location.Plugins.AsString());
        auto moduleLocation = CreateModuleLocation(location, std::move(result.second), type);
        return {std::move(result.first), std::move(moduleLocation)};
      }
      throw Error(THIS_LINE, translate("Failed to find module at specified location."));
    }

    void DetectModules(Binary::Container::Ptr data, Module::DetectCallback& callback) const override
    {
      DetectionCallback detection(*this, data, callback, true);
      DetectModules(CreateLocation(std::move(data)), detection);
    }

  private:
    static std::vector<ArchivePlugin::Ptr> EnumerateCombinedArchives()
    {
      std::vector<ArchivePlugin::Ptr> result;
      for (const auto& plugin : PlayerPlugin::Enumerate())
      {
        if (const auto* const archive = dynamic_cast<const ArchivePlugin*>(plugin.get()))
        {
          result.emplace_back(plugin, archive);
        }
      }
      return result;
    }

    DataLocation OpenLocation(Binary::Container::Ptr data, StringView subpath) const override
    {
      auto resolvedLocation = std::optional<DataLocation>{CreateLocation(std::move(data))};
      const auto sourcePath = Subpath::Parse(subpath);
      for (auto unresolved = sourcePath; !unresolved.Empty();)
      {
        Dbg("Resolving '{}'", unresolved.AsString());
        const auto nextLocation = TryToOpenLocation(*resolvedLocation, unresolved);
        const auto remainder = nextLocation ? sourcePath.Extract(nextLocation->Path.AsString()) : std::nullopt;
        if (!nextLocation || !remainder)
        {
          throw MakeFormattedError(THIS_LINE, translate("Failed to resolve subpath '{}'."), subpath);
        }
        unresolved = std::move(*remainder);
        resolvedLocation.emplace(std::move(*nextLocation));
      }
      Dbg("Resolved '{}'", subpath);
      return std::move(*resolvedLocation);
    }

    std::optional<DataLocation> TryToOpenLocation(const DataLocation& location, const Subpath& subPath) const
    {
      for (const auto& plugin : ArchivePlugin::Enumerate())
      {
        if (auto result = plugin->TryOpen(*Params, location, subPath))
        {
          return result;
        }
      }
      for (const auto& plugin : CombinedArchives)
      {
        if (auto result = plugin->TryOpen(*Params, location, subPath))
        {
          return result;
        }
      }
      return std::nullopt;
    }

    void DetectModules(const DataLocation& location, DetectionCallback& callback) const
    {
      if (!DetectInArchives(location, callback))
      {
        if (!DetectBy(PlayerPlugin::Enumerate(), location, callback))
        {
          callback.ProcessUnknownData(location);
        }
      }
    }

    bool DetectInArchives(const DataLocation& location, DetectionCallback& callback) const
    {
      return DetectBy(ArchivePlugin::Enumerate(), location, callback);
    }

    template<class PluginsSet, class CallbackType>
    std::size_t DetectBy(const PluginsSet& pluginsSet, const DataLocation& location, CallbackType& callback) const
    {
      for (const auto& plugin : pluginsSet)
      {
        const auto result = plugin->Detect(Params, location, callback);
        if (auto usedSize = result->GetMatchedDataSize())
        {
          Dbg("Detected {} in {} bytes at {}.", plugin->Id(), usedSize, location.Path.AsString());
          return usedSize;
        }
      }
      return 0;
    }

  private:
    friend class DetectionCallback;

    const Parameters::Accessor::Ptr Params;
    const std::vector<ArchivePlugin::Ptr> CombinedArchives;
  };

  DetectionCallback::DetectionCallback(const ServiceImpl& svc, Binary::Container::Ptr data,
                                       Module::DetectCallback& delegate, bool useProgress)
    : DetectionCallback(
        svc, std::make_shared<AdditionalFilesResolver>(static_cast<const LocationSource&>(svc), std::move(data)),
        delegate, useProgress)
  {}

  DetectionCallback::DetectionCallback(const ServiceImpl& svc, AdditionalFilesResolver::Ptr resolver,
                                       Module::DetectCallback& delegate, bool useProgress)
    : Svc(svc)
    , Resolver(std::move(resolver))
    , Delegate(delegate)
    , UseProgress(useProgress)
  {}

  void DetectionCallback::ProcessData(DataLocation data)
  {
    DetectionCallback nested(Svc, Resolver, Delegate, false);
    Svc.DetectModules(data, nested);
  }

  void DetectionCallback::ProcessModule(const ModuleLocation& location, Module::Holder::Ptr holder,
                                        Parameters::Container& properties)
  {
    const auto& chain = location.Plugins;
    const auto parent = chain.GetParent();
    if (!parent || chain.Empty())
    {
      assert(!"Player published a location without a player chain");
      Delegate.ProcessUnknownData(CreateLocation(location));
      return;
    }
    Module::PropertiesHelper props(properties);
    props.SetContainer(parent->AsString());
    props.SetSource(*location.Data);
    props.SetType(chain.Back());
    try
    {
      Resolver->Resolve(location.Path, *holder);
    }
    catch (const Error& e)
    {
      Dbg(e.ToString().c_str());
      Delegate.ProcessUnknownData(CreateLocation(location));
      return;
    }
    Delegate.ProcessModule(location, std::move(holder));
  }

  Service::Ptr Service::Create(Parameters::Accessor::Ptr parameters)
  {
    return MakePtr<ServiceImpl>(std::move(parameters));
  }
}  // namespace ZXTune
