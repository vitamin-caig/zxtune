/**
 *
 * @file
 *
 * @brief  Xsf-based files common code implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/players/xsf/xsf_factory.h"

#include "module/players/duration.h"
#include "module/players/properties_helper.h"
#include "module/players/xsf/xsf.h"

#include "debug/log.h"
#include "module/additional_files.h"

#include "contract.h"
#include "error_tools.h"
#include "make_ptr.h"
#include "string_view.h"

namespace Module::XSF
{
  const Debug::Stream Dbg("Module::xSF");

  class MultiFileHolder
    : public Module::Holder
    , public Module::AdditionalFiles
  {
  public:
    MultiFileHolder(Factory create, File head, Parameters::Container::Ptr properties)
      : Create(create)
      , Properties(std::move(properties))
      , Head(std::move(head))
    {
      LoadDependenciesFrom(Head);
    }

    Module::Information GetModuleInformation() const override
    {
      return GetDelegate().GetModuleInformation();
    }

    Parameters::Accessor::Ptr GetModuleProperties() const override
    {
      return GetDelegate().GetModuleProperties();
    }

    Renderer::Ptr CreateRenderer(uint_t samplerate, Parameters::Accessor::Ptr params) const override
    {
      return GetDelegate().CreateRenderer(samplerate, std::move(params));
    }

    Strings::Array Enumerate() const override
    {
      Strings::Array result;
      for (const auto& dep : Files)
      {
        if (0 == dep.second.Version)
        {
          result.push_back(dep.first);
        }
      }
      return result;
    }

    void Resolve(StringView name, Binary::Container::Ptr data) override
    {
      Dbg("Resolving dependency '{}'", name);
      auto& file = Files.at(name);
      Require(0 == file.Version);
      if (Parse(name, *data, file))
      {
        LoadDependenciesFrom(file);
      }
    }

  private:
    void LoadDependenciesFrom(const File& file)
    {
      Require(Head.Version == file.Version);
      for (const auto& dep : file.Dependencies)
      {
        Require(!dep.empty());
        if (Files.emplace(dep, File()).second)
        {
          Dbg("Found unresolved dependency '{}'", dep);
        }
        else
        {
          Dbg("Reuse already resolved dependency '{}'", dep);
        }
      }
    }

    const Module::Holder& GetDelegate() const
    {
      if (!Delegate)
      {
        Require(!Files.empty());
        FillStrings();
        Delegate = Create(Head, Files, std::move(Properties));
        Head = File();
      }
      return *Delegate;
    }

    void FillStrings() const
    {
      Strings::Array linear;
      linear.reserve(Files.size());
      for (const auto& dep : Files)
      {
        if (0 != dep.second.Version)
        {
          linear.push_back(dep.first);
        }
        else
        {
          Dbg("Unresolved '{}'", dep.first);
          throw MakeFormattedError(THIS_LINE, "Unresolved dependency '{}'", dep.first);
        }
      }
      PropertiesHelper(*Properties).SetStrings(linear);
    }

  private:
    const Factory Create;
    mutable Parameters::Container::Ptr Properties;
    mutable File Head;
    mutable FilesMap Files;

    mutable Holder::Ptr Delegate;
  };

  void FillDuration(const Parameters::Accessor& params, File& file)
  {
    const bool hasMeta = !!file.Meta;
    const bool hasDuration = hasMeta && file.Meta->Duration.Get();
    if (!hasDuration)
    {
      const MetaInformation::RWPtr newMeta = MakeRWPtr<MetaInformation>();
      newMeta->Duration = GetDefaultDuration(params);
      if (hasMeta)
      {
        newMeta->Merge(*file.Meta);
      }
      file.Meta = newMeta;
    }
  }

  class GenericFactory : public Module::Factory
  {
  public:
    explicit GenericFactory(Factory create)
      : Create(create)
    {}

    Module::FactoryResult CreateModule(Parameters::Accessor::Ptr params, const Binary::Container& rawData,
                                       Parameters::Container::Ptr properties) const override
    {
      try
      {
        Dbg("Try to parse");
        File file;
        if (auto source = Parse(rawData, file))
        {
          FillDuration(*params, file);
          if (file.Dependencies.empty())
          {
            Dbg("Singlefile");
            if (auto holder = Create(file, {}, std::move(properties)))
            {
              return {std::move(holder), std::move(source)};
            }
          }
          else
          {
            Dbg("Multifile");
            return {MakePtr<MultiFileHolder>(Create, std::move(file), std::move(properties)), std::move(source)};
          }
        }
      }
      catch (const std::exception&)
      {
        Dbg("Failed to parse");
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
}  // namespace Module::XSF
