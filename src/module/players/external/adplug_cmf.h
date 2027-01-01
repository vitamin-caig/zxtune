#pragma once

#include <algorithm>
#include <cstddef>
#include <span>
#include <string_view>

namespace Module::AdPlug
{
  inline std::size_t CmfMusicOffset(std::span<const unsigned char> data)
  {
    return data.size() >= 10 ? data[8] | (data[9] << 8) : 0;
  }

  inline std::size_t CmfPrefixSize(std::span<const unsigned char> data)
  {
    if (data.size() < 37 || std::string_view(reinterpret_cast<const char*>(data.data()), 4) != "CTMF")
    {
      return 0;
    }
    const auto word = [&](std::size_t pos) -> std::size_t { return data[pos] | (data[pos + 1] << 8); };
    const auto version = word(4);
    const std::size_t header = version == 0x100 ? 37 : version == 0x101 ? 40 : 0;
    if (!header || data.size() < header || !word(12))
    {
      return 0;
    }
    const auto instruments = word(6);
    const auto music = CmfMusicOffset(data);
    const auto count = version == 0x100 ? data[36] : word(36);
    if (instruments < header || instruments > music || music >= data.size() || count > (music - instruments) / 16)
    {
      return 0;
    }
    // Only accept tags in the same region that AdPlug recognizes, and require the terminator there too.
    for (const auto field : {14, 16, 18})
    {
      const auto offset = word(field);
      if (offset
          && (offset < header || offset >= instruments
              || std::find(data.begin() + offset, data.begin() + instruments, 0) == data.begin() + instruments))
      {
        return 0;
      }
    }

    auto events = data.subspan(music);
    unsigned status = 0;
    unsigned programs = 0;
    bool elapsed = false;
    while (!events.empty())
    {
      unsigned delta = 0;
      for (unsigned bytes = 0;; ++bytes)
      {
        if (bytes == 4 || events.empty())
        {
          return 0;
        }
        const auto byte = events.front();
        events = events.subspan(1);
        delta = (delta << 7) | (byte & 0x7f);
        if (byte < 0x80)
        {
          break;
        }
      }
      elapsed |= delta != 0;
      if (events.empty())
      {
        return 0;
      }
      if (events.front() == 0xff)
      {
        return elapsed && events.size() >= 3 && events[1] == 0x2f && events[2] == 0 ? data.size() - events.size() + 3
                                                                                    : 0;
      }
      if (events.front() >= 0x80)
      {
        status = events.front();
        events = events.subspan(1);
      }
      if (status < 0x80 || status >= 0xf0)
      {
        return 0;
      }
      const std::size_t length = status >= 0xc0 && status < 0xe0 ? 1 : 2;
      if (events.size() < length || std::ranges::any_of(events.first(length), [](auto byte) { return byte >= 0x80; }))
      {
        return 0;
      }
      const unsigned channel = 1u << (status & 15);
      if ((status & 0xf0) == 0xc0)
      {
        programs |= channel;
      }
      else if ((status & 0xf0) == 0x90 && events[1] && !(programs & channel))
      {
        // The pinned player requires a selected instrument before a note-on.
        return 0;
      }
      events = events.subspan(length);
    }
    return 0;
  }
}  // namespace Module::AdPlug
