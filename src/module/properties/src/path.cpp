/**
 *
 * @file
 *
 * @brief  Path properties support implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/properties/path.h"

#include "binary/data.h"
#include "binary/view.h"
#include "io/api.h"
#include "module/attributes.h"
#include "parameters/visitor.h"

#include "error_tools.h"
#include "make_ptr.h"
#include "string_view.h"

#include <array>
#include <cstdint>

namespace Module
{
  static bool IsPathProperty(Parameters::Identifier name)
  {
    return name == ATTR_FULLPATH || name == ATTR_PATH || name == ATTR_FILENAME || name == ATTR_EXTENSION
           || name == ATTR_SUBPATH;
  }

  static String GetPathProperty(Parameters::Identifier name, const IO::Identifier& id)
  {
    if (name == ATTR_SUBPATH)
    {
      return id.Subpath();
    }
    else if (name == ATTR_FILENAME)
    {
      return id.Filename();
    }
    else if (name == ATTR_EXTENSION)
    {
      return id.Extension();
    }
    else if (name == ATTR_PATH)
    {
      return id.Path();
    }
    else if (name == ATTR_FULLPATH)
    {
      return id.Full();
    }
    return {};
  }

  constexpr std::array<Parameters::Identifier, 5> PATH_PROPERTIES{ATTR_FULLPATH, ATTR_PATH, ATTR_FILENAME,
                                                                  ATTR_EXTENSION, ATTR_SUBPATH};

  class EmptyData : public Binary::Data
  {
  public:
    const void* Start() const override
    {
      static const uint8_t Dummy = 0;
      return &Dummy;
    }

    std::size_t Size() const override
    {
      return 0;
    }
  };

  Binary::Data::Ptr CreateEmptyData()
  {
    // A null Data pointer means "not found" and falls through to lower-priority accessors,
    // so protected path keys need a non-null empty value.
    return MakePtr<EmptyData>();
  }

  std::optional<Parameters::IntType> FindProtectedInteger(Parameters::Identifier name)
  {
    return IsPathProperty(name) ? std::optional<Parameters::IntType>{Parameters::IntType{}} : std::nullopt;
  }

  Binary::Data::Ptr FindProtectedData(Parameters::Identifier name)
  {
    return IsPathProperty(name) ? CreateEmptyData() : Binary::Data::Ptr{};
  }

  void SetPathProperty(Parameters::Visitor& visitor, Parameters::Identifier name, StringView value)
  {
    // Path values are strings; emit protective values for other types first so
    // a container copy still keeps the string after the last write.
    visitor.SetValue(name, Binary::View(nullptr, 0));
    visitor.SetValue(name, Parameters::IntType{});
    visitor.SetValue(name, value);
  }

  class UnresolvedPathPropertiesAccessor : public Parameters::Accessor
  {
  public:
    explicit UnresolvedPathPropertiesAccessor(StringView uri)
      : Uri(uri)
    {}

    uint_t Version() const override
    {
      return 1;
    }

    std::optional<Parameters::IntType> FindInteger(Parameters::Identifier name) const override
    {
      return FindProtectedInteger(name);
    }

    std::optional<Parameters::StringType> FindString(Parameters::Identifier name) const override
    {
      if (IsPathProperty(name))
      {
        return name == ATTR_FULLPATH ? Uri : String{};
      }
      return std::nullopt;
    }

    Binary::Data::Ptr FindData(Parameters::Identifier name) const override
    {
      return FindProtectedData(name);
    }

    void Process(Parameters::Visitor& visitor) const override
    {
      for (const auto name : PATH_PROPERTIES)
      {
        SetPathProperty(visitor, name, name == ATTR_FULLPATH ? Uri : String{});
      }
    }

  private:
    const String Uri;
  };

  class PathPropertiesAccessor : public Parameters::Accessor
  {
  public:
    explicit PathPropertiesAccessor(IO::Identifier::Ptr id)
      : Id(std::move(id))
    {}

    uint_t Version() const override
    {
      return 1;
    }

    std::optional<Parameters::IntType> FindInteger(Parameters::Identifier name) const override
    {
      return FindProtectedInteger(name);
    }

    std::optional<Parameters::StringType> FindString(Parameters::Identifier name) const override
    {
      if (IsPathProperty(name))
      {
        return GetPathProperty(name, *Id);
      }
      return std::nullopt;
    }

    Binary::Data::Ptr FindData(Parameters::Identifier name) const override
    {
      return FindProtectedData(name);
    }

    void Process(Parameters::Visitor& visitor) const override
    {
      for (const auto name : PATH_PROPERTIES)
      {
        SetPathProperty(visitor, name, GetPathProperty(name, *Id));
      }
    }

  private:
    const IO::Identifier::Ptr Id;
  };

}  // namespace Module

namespace Module
{
  Parameters::Accessor::Ptr CreatePathProperties(StringView fullpath)
  {
    try
    {
      auto id = IO::ResolveUri(fullpath);
      return CreatePathProperties(std::move(id));
    }
    catch (const Error&)
    {
      return MakePtr<UnresolvedPathPropertiesAccessor>(fullpath);
    }
  }

  Parameters::Accessor::Ptr CreatePathProperties(IO::Identifier::Ptr id)
  {
    return MakePtr<PathPropertiesAccessor>(std::move(id));
  }
}  // namespace Module
