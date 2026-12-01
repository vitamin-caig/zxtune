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
#include "core/src/callback.h"
#include "core/src/l10n.h"
#include "core/src/location.h"

#include "core/additional_files_resolve.h"
#include "debug/log.h"
#include "module/attributes.h"
#include "parameters/container.h"
#include "parameters/merged_accessor.h"
#include "parameters/merged_container.h"
#include "strings/map.h"

#include "error_tools.h"
#include "make_ptr.h"
#include "string_view.h"

#include <utility>

namespace ZXTune
{
  const Debug::Stream Dbg("Core::Service");
  using Module::translate;

  class LocationSource
  {
  public:
    virtual ~LocationSource() = default;

    virtual DataLocation::Ptr OpenLocation(Binary::Container::Ptr data, StringView subpath) const = 0;
  };

  class AdditionalFilesResolver
  {
  public:
    AdditionalFilesResolver(const LocationSource& src, Binary::Container::Ptr data)
      : Source(std::make_unique<FullpathFilesSource>(src, std::move(data)))
    {}

    // @throws Error
    void Resolve(const DataLocation& location, const Module::Holder& holder) const
    {
      if (const auto* const files = dynamic_cast<const Module::AdditionalFiles*>(&holder))
      {
        if (const auto dir = location.GetPath()->GetParent())
        {
          const ArchivedFilesSource source(dir, Source);
          ResolveAdditionalFiles(source, *files);
        }
      }
    }

  private:
    class ArchivedFilesSource : public Module::AdditionalFilesSource
    {
    public:
      ArchivedFilesSource(Analysis::Path::Ptr dir, const Module::AdditionalFilesSource& delegate)
        : Dir(std::move(dir))
        , Delegate(delegate)
      {}

      Binary::Container::Ptr Get(StringView name) const override
      {
        const auto subpath = Dir->Append(name)->AsString();
        Dbg("Resolve '{}' as '{}'", name, subpath);
        return Delegate.Get(subpath);
      }

    private:
      const Analysis::Path::Ptr Dir;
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
        return location->GetData();
      }

    private:
      const LocationSource& Src;
      const Binary::Container::Ptr Data;
    };

  private:
    const CachedFilesSource Source;
  };

  class ResolveAdditionalFilesAdapter : public Module::DetectCallbackDelegate
  {
  public:
    ResolveAdditionalFilesAdapter(const LocationSource& src, Binary::Container::Ptr data,
                                  Module::DetectCallback& delegate, bool propagateErrors = false)
      : DetectCallbackDelegate(delegate)
      , Resolver(src, std::move(data))
      , PropagateErrors(propagateErrors)
    {}

    void ProcessModule(const DataLocation& location, Module::Holder::Ptr holder) override
    {
      try
      {
        Resolver.Resolve(location, *holder);
      }
      catch (const Error& e)
      {
        if (PropagateErrors)
        {
          throw;
        }
        Dbg(e.ToString().c_str());
        Delegate.ProcessUnknownData(location);
        return;
      }
      Delegate.ProcessModule(location, std::move(holder));
    }

  private:
    const AdditionalFilesResolver Resolver;
    const bool PropagateErrors;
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
      auto sourceData = data;
      auto location = OpenLocation(std::move(data), subpath);
      auto moduleOverrides = overrides ? overrides->GetModuleOverrides(location->GetPath()->AsString())
                                       : Parameters::Accessor::Ptr{};
      const auto container = location->GetPluginsChain()->AsString();
      for (const auto& plugin : PlayerPlugin::Enumerate())
      {
        auto targetProperties = Parameters::Container::Create();
        if (!container.empty())
        {
          targetProperties->SetValue(Module::ATTR_CONTAINER, container);
        }
        if (moduleOverrides)
        {
          targetProperties = Parameters::CreateMergedContainer(moduleOverrides, std::move(targetProperties));
        }
        auto parameters = Parameters::CreateMergedAccessor(targetProperties, Params);
        if (auto result = plugin->TryOpen(std::move(parameters), *location->GetData(), std::move(targetProperties));
            result.first)
        {
          location = CreateLocationWithData(std::move(location), std::move(result.second));
          AdditionalFilesResolver resolver(*this, std::move(sourceData));
          resolver.Resolve(*location, *result.first);
          return {std::move(result.first), std::move(location)};
        }
      }
      throw Error(THIS_LINE, translate("Failed to find module at specified location."));
    }

    void DetectModules(Binary::Container::Ptr data, Module::DetectCallback& callback) const override
    {
      ResolveAdditionalFilesAdapter adapter(*this, data, callback);
      DetectModules(CreateLocation(data), adapter);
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

    DataLocation::Ptr OpenLocation(Binary::Container::Ptr data, StringView subpath) const override
    {
      auto resolvedLocation = CreateLocation(std::move(data));
      const auto sourcePath = Analysis::ParsePath(subpath, Module::SUBPATH_DELIMITER);
      for (auto unresolved = sourcePath; !unresolved->Empty();)
      {
        Dbg("Resolving '{}'", unresolved->AsString());
        resolvedLocation = TryToOpenLocation(resolvedLocation, *unresolved);
        if (resolvedLocation)
        {
          unresolved = sourcePath->Extract(resolvedLocation->GetPath()->AsString());
          if (unresolved)
          {
            continue;
          }
        }
        throw MakeFormattedError(THIS_LINE, translate("Failed to resolve subpath '{}'."), subpath);
      }
      Dbg("Resolved '{}'", subpath);
      return resolvedLocation;
    }

    DataLocation::Ptr TryToOpenLocation(const DataLocation::Ptr& location, const Analysis::Path& subPath) const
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
      return {};
    }

    void DetectModules(const DataLocation::Ptr& location, Module::DetectCallback& callback) const
    {
      if (!DetectInArchives(location, callback) && !DetectBy(PlayerPlugin::Enumerate(), location, callback))
      {
        callback.ProcessUnknownData(*location);
      }
    }

    class RecursiveDetectionAdapter : public ArchiveCallback
    {
    public:
      RecursiveDetectionAdapter(const ServiceImpl& svc, Module::DetectCallback& delegate, bool useProgress)
        : Svc(svc)
        , Delegate(delegate)
        , Progress(useProgress ? Delegate.GetProgress() : nullptr)
      {}

      Parameters::Accessor::Ptr GetModuleOverrides(StringView subpath) const override
      {
        return Delegate.GetModuleOverrides(subpath);
      }

      void ProcessModule(const ZXTune::DataLocation& location, Module::Holder::Ptr holder) override
      {
        Delegate.ProcessModule(location, std::move(holder));
      }

      void ProcessUnknownData(const ZXTune::DataLocation& location) override
      {
        Delegate.ProcessUnknownData(location);
      }

      Log::ProgressCallback* GetProgress() const override
      {
        return Progress;
      }

      void ProcessData(DataLocation::Ptr data) override
      {
        // TODO: proper progress
        Svc.DetectModules(data, Delegate);
      }

    private:
      const ServiceImpl& Svc;
      Module::DetectCallback& Delegate;
      Log::ProgressCallback* const Progress;
    };

    bool DetectInArchives(DataLocation::Ptr location, Module::DetectCallback& callback) const
    {
      // Track progress only for top-level container
      const auto useProgress = location->GetPath()->Empty();
      RecursiveDetectionAdapter adapter(*this, callback, useProgress);
      return DetectBy(ArchivePlugin::Enumerate(), std::move(location), adapter);
    }

    template<class PluginsSet, class CallbackType>
    std::size_t DetectBy(const PluginsSet& pluginsSet, DataLocation::Ptr location, CallbackType& callback) const
    {
      for (const auto& plugin : pluginsSet)
      {
        const auto result = plugin->Detect(Params, location, callback);
        if (auto usedSize = result->GetMatchedDataSize())
        {
          Dbg("Detected {} in {} bytes at {}.", plugin->Id(), usedSize, location->GetPath()->AsString());
          return usedSize;
        }
      }
      return 0;
    }

  private:
    const Parameters::Accessor::Ptr Params;
    const std::vector<ArchivePlugin::Ptr> CombinedArchives;
  };

  Service::Ptr Service::Create(Parameters::Accessor::Ptr parameters)
  {
    return MakePtr<ServiceImpl>(std::move(parameters));
  }
}  // namespace ZXTune
