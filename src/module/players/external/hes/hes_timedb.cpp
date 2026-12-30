#include "module/players/external/hes/timedb.h"

#include "binary/crc.h"

#include <algorithm>
#include <iterator>

namespace Module::Hes
{
#include "module/players/external/hes/hes.inc"

  static std::optional<uint32_t> FindEntry(Binary::View data)
  {
    const auto hash = Binary::Crc32(data);
    const auto* const end = std::end(ENTRIES);
    const auto* const it = std::lower_bound(ENTRIES, end, uint64_t(hash) << 32);
    return it != end && (*it >> 32) == hash ? std::optional(uint32_t(*it)) : std::nullopt;
  }

  static uint32_t ReadVarint(const uint8_t*& cursor)
  {
    uint32_t value = 0;
    for (unsigned shift = 0;; shift += 7)
    {
      const auto byte = *cursor++;
      value |= uint32_t(byte & 0x7f) << shift;
      if (!(byte & 0x80))
      {
        return value;
      }
    }
  }

  std::optional<uint_t> GetTrackBound(Binary::View data)
  {
    const auto entry = FindEntry(data);
    return entry ? std::optional<uint_t>((*entry >> TRACK_COUNT_SHIFT) + 1) : std::nullopt;
  }

  std::optional<Time::Seconds> GetTrackDuration(Binary::View data, uint_t index)
  {
    const auto entry = FindEntry(data).value_or(0);
    const auto value = entry & VALUE_MASK;
    if (!(entry & GROUP_FLAG))
    {
      return index == 0 && value ? std::optional(Time::Seconds(value)) : std::nullopt;
    }
    const auto* cursor = GROUPS + value;
    const uint_t lastIndex = *cursor++;
    if (index > lastIndex)
    {
      return {};
    }
    for (uint_t pos = 0; pos != index; ++pos)
    {
      ReadVarint(cursor);
    }
    const auto length = ReadVarint(cursor);
    return length ? std::optional(Time::Seconds(length)) : std::nullopt;
  }
}  // namespace Module::Hes
