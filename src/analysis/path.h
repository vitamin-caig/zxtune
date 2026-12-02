/**
 *
 * @file
 *
 * @brief  Analyzed data path
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "string_type.h"
#include "string_view.h"

#include <optional>
#include <vector>

namespace Analysis
{
  namespace Details
  {
    std::vector<StringView> SplitPath(StringView str, char delimiter);
    String JoinPath(const std::vector<StringView>& parts, char delimiter);
  }  // namespace Details

  //! @brief Immutable sequence of components serialized with a fixed delimiter
  template<char Delimiter>
  class Path
  {
  public:
    static constexpr char DelimiterChar = Delimiter;

    Path() = default;

    //! @brief Check if path is empty
    //! @return true if no significant elements
    bool Empty() const
    {
      return Value.empty();
    }

    //! @brief Serialization
    const String& AsString() const
    {
      return Value;
    }

    //! @brief First path element, empty if the path is empty
    StringView Front() const
    {
      const StringView value = Value;
      return value.substr(0, value.find(Delimiter));
    }

    //! @brief Last path element, empty if the path is empty
    StringView Back() const
    {
      const StringView value = Value;
      const auto begin = value.rfind(Delimiter);
      return begin == StringView::npos ? value : value.substr(begin + 1);
    }

    //! @brief Path elements
    //! @details Views are valid while the path is alive and not moved.
    std::vector<StringView> Elements() const
    {
      return Details::SplitPath(Value, Delimiter);
    }

    //! @brief Append path to current
    //! @param part Subpath to be appended. May be complex
    //! @return New path object
    //! @invariant Current object is not changed
    Path Append(StringView part) const
    {
      const auto newParts = Details::SplitPath(part, Delimiter);
      if (newParts.empty())
      {
        return *this;
      }
      auto parts = Elements();
      parts.insert(parts.end(), newParts.begin(), newParts.end());
      return Path(parts);
    }

    //! @brief Extract subpath from current
    //! @param prefix Leading path components
    //! @return Suffix path if all prefix components match (even in full match case), nullopt elsewhere
    //! @details An empty path matches only an empty prefix; raw non-empty prefixes do not match.
    std::optional<Path> Extract(StringView prefix) const
    {
      if (Value.empty())
      {
        if (prefix.empty())
        {
          return Path{};
        }
        return std::nullopt;
      }
      const auto prefixParts = Details::SplitPath(prefix, Delimiter);
      const auto ownParts = Details::SplitPath(Value, Delimiter);
      if (prefixParts.size() > ownParts.size())
      {
        return std::nullopt;
      }
      for (std::size_t idx = 0; idx != prefixParts.size(); ++idx)
      {
        if (prefixParts[idx] != ownParts[idx])
        {
          return std::nullopt;
        }
      }
      const std::vector<StringView> suffix(ownParts.begin() + prefixParts.size(), ownParts.end());
      return Path(suffix);
    }

    //! @brief Return all the path elements but the last one
    //! @return nullopt if Empty(), empty path if there is only one element
    std::optional<Path> GetParent() const
    {
      if (Value.empty())
      {
        return std::nullopt;
      }
      auto parts = Elements();
      parts.pop_back();
      return Path(parts);
    }

    //! @brief Parse serialized path
    //! @return Object; never empty for non-empty normalized input
    static Path Parse(StringView str)
    {
      return Path(Details::SplitPath(str, Delimiter));
    }

  private:
    explicit Path(const std::vector<StringView>& parts)
      : Value(Details::JoinPath(parts, Delimiter))
    {}

  private:
    String Value;
  };
}  // namespace Analysis
