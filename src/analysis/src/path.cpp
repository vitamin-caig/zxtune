/**
 *
 * @file
 *
 * @brief  Analyzed data path implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "analysis/path.h"

#include "strings/join.h"
#include "strings/split.h"

#include <algorithm>

namespace Analysis::Details
{
  std::vector<StringView> SplitPath(StringView str, char delimiter)
  {
    auto parts = Strings::Split(str, delimiter);
    const auto newEnd = std::remove_if(parts.begin(), parts.end(), [](StringView part) { return part.empty(); });
    parts.erase(newEnd, parts.end());
    return parts;
  }

  String JoinPath(const std::vector<StringView>& parts, char delimiter)
  {
    const char delimiterStr[] = {delimiter, '\0'};
    return Strings::Join(parts, StringView(delimiterStr, 1));
  }
}  // namespace Analysis::Details
