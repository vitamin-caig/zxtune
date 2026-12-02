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
  static_assert(Subpath::DelimiterChar == Module::SUBPATH_DELIMITER);
  static_assert(PluginsChain::DelimiterChar == Module::CONTAINERS_DELIMITER);

  class Location : public DataLocation
  {
  public:
    Location(Binary::Container::Ptr data, Subpath path, PluginsChain pluginsChain)
      : Data(std::move(data))
      , Path(std::move(path))
      , Chain(std::move(pluginsChain))
    {}

    Binary::Container::Ptr GetData() const override
    {
      return Data;
    }

    Subpath GetPath() const override
    {
      return Path;
    }

    PluginsChain GetPluginsChain() const override
    {
      return Chain;
    }

  private:
    const Binary::Container::Ptr Data;
    const Subpath Path;
    const PluginsChain Chain;
  };
}  // namespace ZXTune

namespace ZXTune
{
  DataLocation::Ptr CreateLocation(Binary::Container::Ptr data)
  {
    return CreateLocation(std::move(data), Subpath{}, PluginsChain{});
  }

  DataLocation::Ptr CreateLocation(Binary::Container::Ptr data, Subpath path, PluginsChain pluginsChain)
  {
    return MakePtr<Location>(std::move(data), std::move(path), std::move(pluginsChain));
  }

  DataLocation::Ptr CreateLocation(Binary::Container::Ptr data, StringView path, StringView pluginsChain)
  {
    return CreateLocation(std::move(data), Subpath::Parse(path), PluginsChain::Parse(pluginsChain));
  }
}  // namespace ZXTune
