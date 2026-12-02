/**
 *
 * @file
 *
 * @brief  Location open and resolving implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "core/src/location.h"

#include "module/attributes.h"

#include "make_ptr.h"
#include "string_view.h"

namespace ZXTune
{
  Analysis::Path::Ptr CreateEmptyPath()
  {
    static const auto instance = Analysis::ParsePath({}, Module::SUBPATH_DELIMITER);
    return instance;
  }

  Analysis::Path::Ptr CreateEmptyPluginsChain()
  {
    static const auto instance = Analysis::ParsePath({}, Module::CONTAINERS_DELIMITER);
    return instance;
  }

  class Location : public DataLocation
  {
  public:
    Location(Binary::Container::Ptr data, Analysis::Path::Ptr path, Analysis::Path::Ptr pluginsChain)
      : Data(std::move(data))
      , Path(std::move(path))
      , PluginsChain(std::move(pluginsChain))
    {}

    Binary::Container::Ptr GetData() const override
    {
      return Data;
    }

    Analysis::Path::Ptr GetPath() const override
    {
      return Path;
    }

    Analysis::Path::Ptr GetPluginsChain() const override
    {
      return PluginsChain;
    }

  private:
    const Binary::Container::Ptr Data;
    const Analysis::Path::Ptr Path;
    const Analysis::Path::Ptr PluginsChain;
  };
}  // namespace ZXTune

namespace ZXTune
{
  DataLocation::Ptr CreateLocation(Binary::Container::Ptr data)
  {
    return CreateLocation(std::move(data), CreateEmptyPath(), CreateEmptyPluginsChain());
  }

  DataLocation::Ptr CreateLocation(Binary::Container::Ptr data, Analysis::Path::Ptr path,
                                   Analysis::Path::Ptr pluginsChain)
  {
    return MakePtr<Location>(std::move(data), std::move(path), std::move(pluginsChain));
  }

  DataLocation::Ptr CreateLocation(Binary::Container::Ptr data, StringView plugin, StringView path)
  {
    return CreateLocation(std::move(data), Analysis::ParsePath(path, Module::SUBPATH_DELIMITER),
                          Analysis::ParsePath(plugin, Module::CONTAINERS_DELIMITER));
  }
}  // namespace ZXTune
