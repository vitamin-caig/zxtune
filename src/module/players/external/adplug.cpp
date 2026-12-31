/**
 *
 * @file
 *
 * @brief  AdPlug-based formats support
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/players/external/adplug.h"

#include "module/players/external/adplug_cmf.h"

#include "binary/input_stream.h"
#include "module/attributes.h"
#include "time/instant.h"

#include "contract.h"
#include "make_ptr.h"

#include "3rdparty/adplug/src/a2m.h"
#include "3rdparty/adplug/src/amd.h"
#include "3rdparty/adplug/src/cmf.h"
#include "3rdparty/adplug/src/cmfmcsop.h"
#include "3rdparty/adplug/src/rad2.h"
#include "3rdparty/adplug/src/raw.h"
#include "3rdparty/adplug/src/sa2.h"
#include "3rdparty/vgm/emu/EmuCores.h"
#include "3rdparty/vgm/emu/SoundDevs.h"
#include "3rdparty/vgm/emu/SoundEmu.h"

#include <algorithm>
#include <array>
#include <bit>
#include <cmath>
#include <limits>
#include <memory>
#include <optional>
#include <span>
#include <string>

namespace Module::AdPlug
{
  constexpr auto InputName = "input.adplug";
  using PlayerCreator = CPlayer* (*)(Copl*);
  using InputValidator = bool (*)(Binary::View);

  class MemoryStream : public binistream
  {
  public:
    explicit MemoryStream(Binary::View data)
      : Stream(data)
    {
      // binio expects the file's byte order, not the host's.
      setFlag(BigEndian, false);
    }

    void seek(long offset, Offset mode) override
    {
      const long size = Stream.GetPosition() + Stream.GetRestSize();
      const long base = mode == End ? size : mode == Add ? pos() : 0;
      const auto limited = std::clamp(offset, -base, size - base);
      if (limited != offset)
      {
        err |= Eof;
      }
      Stream.Seek(base + limited);
    }

    long pos() override
    {
      return Stream.GetPosition();
    }

  private:
    Byte getByte() override
    {
      if (Stream.GetRestSize() == 0)
      {
        err |= Eof;
        return 0;
      }
      return Stream.ReadByte();
    }

    Binary::DataInputStream Stream;
  };

  class Provider : public CFileProvider
  {
  public:
    Provider(Binary::View data, const std::string& name)
      : Data(data)
      , Name(name)
    {}

    binistream* open(std::string name) const override
    {
      if (Stream || name != Name || Data.Size() > std::numeric_limits<long>::max())
      {
        return nullptr;
      }
      return &Stream.emplace(Data);
    }

    void close(binistream*) const override
    {
      Stream.reset();
    }

  private:
    const Binary::View Data;
    const std::string& Name;
    mutable std::optional<MemoryStream> Stream;
  };

  struct Playback
  {
    PlayerCreator CreatePlayer;
    bool InitialDelay;
    std::string Name;
    Time::Microseconds Limit;

    std::unique_ptr<CPlayer> Load(Binary::View data, Copl& opl) const
    {
      const Provider provider(data, Name);
      std::unique_ptr<CPlayer> player(CreatePlayer(&opl));
      return player && player->load(Name, provider) ? std::move(player) : nullptr;
    }
  };

  class TickClock
  {
  public:
    bool Advance(CPlayer& player, Time::Microseconds limit)
    {
      const auto refresh = player.getrefresh();
      if (!(refresh > 0) || !std::isfinite(refresh))
      {
        return false;
      }
      int exponent = 0;
      const auto fraction = std::frexp(refresh, &exponent);
      // Below this rate a single tick would exceed any supported duration limit.
      if (exponent < -10)
      {
        return false;
      }
      const auto next = ElapsedUnits + Period(fraction, exponent);
      ++Ticks;
      if (next > limit.Get() * UnitsPerMicrosecond + RoundingError())
      {
        return false;
      }
      ElapsedUnits = next;
      return true;
    }

    bool IsShorterThan(Time::Microseconds duration) const
    {
      return ElapsedUnits + RoundingError() < duration.Get() * UnitsPerMicrosecond;
    }

    template<class Duration>
    Duration Elapsed() const
    {
      constexpr auto scale = UnitsPerSecond / Duration::PER_SECOND;
      return Duration((ElapsedUnits + scale / 2) / scale);
    }

  private:
    // Some RAW clocks tick faster than once per microsecond.
    static constexpr uint64_t UnitsPerMicrosecond = uint64_t{1} << 24;
    static constexpr uint64_t UnitsPerSecond = Time::Microseconds::PER_SECOND * UnitsPerMicrosecond;

    uint64_t RoundingError() const
    {
      // Each period can round up or down by at most half a clock unit.
      return (Ticks + 1) / 2;
    }

    static uint64_t Period(float fraction, int exponent)
    {
      constexpr int bits = std::numeric_limits<float>::digits;
      static_assert(std::numeric_limits<float>::radix == 2 && bits == 24);
      const auto significand = static_cast<uint64_t>(std::ldexp(fraction, bits));
      if (exponent >= 46)
      {
        // The period is smaller than half a clock unit.
        return 0;
      }
      if (exponent >= bits)
      {
        const auto divisor = significand << (exponent - bits);
        return (UnitsPerSecond + divisor / 2) / divisor;
      }
      const auto shift = bits - exponent;
      // Shift the quotient and remainder separately to avoid overflowing the numerator.
      const auto whole = (UnitsPerSecond / significand) << shift;
      const auto remainder = (UnitsPerSecond % significand) << shift;
      return whole + (remainder + significand / 2) / significand;
    }

    uint64_t ElapsedUnits = 0;
    uint64_t Ticks = 0;
  };

  struct SilentChip : Copl
  {
    struct WriteBudgetExceeded
    {};

    void write(int, int) override
    {
      if (Writes == 1024 * 1024)
      {
        throw WriteBudgetExceeded{};
      }
      ++Writes;
    }

    void init() override
    {
      if (Measuring)
      {
        ResetDuringUpdate = true;
      }
      else
      {
        Writes = 0;
      }
    }

    std::size_t Writes = 0;
    bool Measuring = false;
    bool ResetDuringUpdate = false;
  };

  class Chip : public Copl
  {
  public:
    explicit Chip(uint_t rate)
    {
      const DEV_GEN_CFG cfg{FCC_ADLE, DEVRI_SRMODE_CUSTOM, 0, 3579545, rate};
      Require(SndEmu_Start(DEVID_YM3812, &cfg, &Device) == EERR_OK);
      SndEmu_FreeDevLinkData(&Device);
      void* func = nullptr;
      if (Device.sampleRate != rate
          || SndEmu_GetDeviceFunc(Device.devDef, RWF_WRITE | RWF_REGISTER, DEVRW_A8D8, 0, &func) != EERR_OK)
      {
        SndEmu_Stop(&Device);
        Require(false);
      }
      WritePort = reinterpret_cast<DEVFUNC_WRITE_A8D8>(func);
    }

    Chip(const Chip&) = delete;
    Chip& operator=(const Chip&) = delete;

    ~Chip()
    {
      SndEmu_Stop(&Device);
    }

    void init() override
    {
      Device.devDef->Reset(Device.dataPtr);
      Keys = Rhythm = 0;
    }

    void write(int reg, int value) override
    {
      const auto address = static_cast<uint8_t>(reg);
      if (address >= 0xb0 && address <= 0xb8)
      {
        const auto bit = 1u << (address - 0xb0);
        Keys = (Keys & ~bit) | (value & 0x20 ? bit : 0);
      }
      else if (address == 0xbd)
      {
        Rhythm = value & 0x3f;
      }
      WritePort(Device.dataPtr, 0, address);
      WritePort(Device.dataPtr, 1, static_cast<uint8_t>(value));
    }

    uint_t CountActiveChannels() const
    {
      return Rhythm & 0x20 ? std::popcount(Keys & 0x3fu) + std::popcount(Rhythm & 0x1fu) : std::popcount(Keys);
    }

    void Render(std::span<Sound::Sample> output)
    {
      std::array<DEV_SMPL, 1024> left, right;
      DEV_SMPL* channels[] = {left.data(), right.data()};
      Device.devDef->Update(Device.dataPtr, output.size(), channels);
      const auto clip = [](DEV_SMPL value) {
        return std::clamp<DEV_SMPL>(value, Sound::Sample::MIN, Sound::Sample::MAX);
      };
      for (std::size_t idx = 0; idx < output.size(); ++idx)
      {
        output[idx] = {clip(left[idx]), clip(right[idx])};
      }
    }

  private:
    DEV_INFO Device{};
    DEVFUNC_WRITE_A8D8 WritePort = nullptr;
    unsigned Keys = 0;
    unsigned Rhythm = 0;
  };

  class Renderer : public Module::Renderer
  {
  public:
    Renderer(Binary::Container::Ptr data, Playback playback, Time::Microseconds duration, uint_t rate, bool tracked)
      : Data(std::move(data))
      , Format(playback)
      , Rate(rate)
      , Total(ToSample(duration))
      , Tracked(tracked)
      , Opl(std::in_place, rate)
    {
      Require(Total != 0);
      UpdateTrackState();
      FirstTrack = Track;
    }

    State GetState() const override
    {
      return {.At = Time::AtMillisecond() + Time::Milliseconds::FromRatio(Position, Rate),
              .LoopCount = Loops,
              .Track = Track};
    }

    Sound::Chunk Render() override
    {
      Sound::Chunk result(std::min<uint64_t>(Total - Position, 1024));
      Advance(result);
      if (Position == Total)
      {
        Rewind();
        ++Loops;
      }
      else
      {
        UpdateTrackState();
      }
      return result;
    }

    void Reset() override
    {
      Rewind();
      Loops = 0;
    }

    void SetPosition(Time::AtMillisecond request) override
    {
      const auto target = uint64_t(Rate) * request.Get() / request.PER_SECOND;
      if (target >= Total && request.Get() != 0)
      {
        return;
      }
      if (target < Position)
      {
        Rewind();
      }
      Loops = 0;
      std::array<Sound::Sample, 1024> scratch;
      while (Position < target)
      {
        Advance(std::span(scratch).first(std::min<uint64_t>(target - Position, scratch.size())));
      }
      if (Position)
      {
        UpdateTrackState();
      }
    }

  private:
    uint64_t ToSample(Time::Microseconds at) const
    {
      const auto whole = at.Get() / at.PER_SECOND;
      const auto fraction = at.Get() % at.PER_SECOND;
      return whole * Rate + (fraction * Rate + at.PER_SECOND / 2) / at.PER_SECOND;
    }

    void Rewind()
    {
      Position = 0;
      Clock = {};
      Player.reset();
      Opl.reset();
      Track = FirstTrack;
    }

    uint64_t PrepareNextSample()
    {
      if (!Player)
      {
        if (!Opl)
        {
          // AdLibEmu reset does not restore the initial modulation phase.
          Opl.emplace(Rate);
        }
        Opl->init();
        Player = Format.Load(*Data, *Opl);
        Require(Player != nullptr);
        if (Format.InitialDelay)
        {
          Require(Clock.Advance(*Player, Format.Limit));
        }
      }
      // The measured endpoint excludes the terminating update, which can rewind the player.
      auto next = ToSample(Clock.Elapsed<Time::Microseconds>());
      while (next <= Position)
      {
        Require(Player->update() && Clock.Advance(*Player, Format.Limit));
        next = ToSample(Clock.Elapsed<Time::Microseconds>());
        Require(next <= Total);
      }
      return next;
    }

    void UpdateTrackState()
    {
      if (Tracked)
      {
        PrepareNextSample();
        Track = TrackState{.Position = Player->getorder(),
                           .Pattern = Player->getpattern(),
                           .Line = Player->getrow(),
                           .Tempo = Player->getspeed(),
                           .Quirk = Player->gettick(),
                           .Channels = Opl->CountActiveChannels()};
      }
    }

    void Advance(std::span<Sound::Sample> output)
    {
      while (!output.empty())
      {
        const auto count = std::min<uint64_t>(output.size(), PrepareNextSample() - Position);
        Opl->Render(output.first(count));
        output = output.subspan(count);
        Position += count;
      }
    }

    const Binary::Container::Ptr Data;
    const Playback Format;
    const uint_t Rate;
    const uint64_t Total;
    const bool Tracked;
    std::optional<Chip> Opl;
    std::unique_ptr<CPlayer> Player;
    TickClock Clock;
    // Keep the restart state readable without starting another pass.
    std::optional<TrackState> FirstTrack;
    std::optional<TrackState> Track;
    uint64_t Position = 0;
    uint_t Loops = 0;
  };

  class Holder : public Module::Holder
  {
  public:
    Holder(Binary::Container::Ptr data, Playback playback, TickClock duration, std::optional<TrackLayout> track,
           Parameters::Accessor::Ptr properties)
      : Data(std::move(data))
      , Format(playback)
      , Duration(duration)
      , Track(track)
      , Properties(std::move(properties))
    {}

    Information GetModuleInformation() const override
    {
      const auto duration = Duration.Elapsed<Time::Milliseconds>();
      return {.Duration = duration, .LoopDuration = duration, .Track = Track};
    }

    Parameters::Accessor::Ptr GetModuleProperties() const override
    {
      return Properties;
    }

    Renderer::Ptr CreateRenderer(uint_t rate, Parameters::Accessor::Ptr /*params*/) const override
    {
      return MakePtr<Renderer>(Data, Format, Duration.Elapsed<Time::Microseconds>(), rate, Track.has_value());
    }

  private:
    const Binary::Container::Ptr Data;
    const Playback Format;
    const TickClock Duration;
    const std::optional<TrackLayout> Track;
    const Parameters::Accessor::Ptr Properties;
  };

  class Factory : public ExternalParsingFactory
  {
  public:
    Factory(PlayerCreator create, InputValidator validate, bool initialDelay, std::string name = InputName,
            Time::Seconds maxDuration = Time::Seconds(600))
      : Format{create, initialDelay, std::move(name), maxDuration}
      , ValidateInput(validate)
    {}

    Module::Holder::Ptr CreateModule(Parameters::Accessor::Ptr /*params*/, const Formats::Chiptune::Container& data,
                                      Parameters::Container::Ptr properties) const override
    try
    {
      if (!ValidateInput(data))
      {
        return {};
      }
      SilentChip opl;
      auto player = Format.Load(data, opl);
      if (!player)
      {
        return {};
      }
      TickClock clock;
      if (Format.InitialDelay && !clock.Advance(*player, Format.Limit))
      {
        return {};
      }
      opl.Measuring = true;
      const auto channels = player->getchannels();
      std::optional<TrackLayout> track;
      for (std::size_t remaining = 10 * 1024 * 1024; remaining; --remaining)
      {
        if (!player->update())
        {
          if (clock.IsShorterThan(Time::Milliseconds(1)))
          {
            return {};
          }
          const auto set = [&](auto key, const auto& value) {
            if (!value.empty())
            {
              properties->SetValue(key, value);
            }
          };
          set(ATTR_TITLE, player->gettitle());
          set(ATTR_AUTHOR, player->getauthor());
          set(ATTR_COMMENT, player->getdesc());
          return MakePtr<Holder>(data.GetSubcontainer(0, data.Size()), Format, clock, track, std::move(properties));
        }
        if (opl.ResetDuringUpdate || !clock.Advance(*player, Format.Limit))
        {
          return {};
        }
        if (channels && !track)
        {
          track = TrackLayout{.ChannelsCount = channels,
                              .PositionsCount = player->getorders(),
                              .LoopPosition = player->getorder()};
        }
      }
      return {};
    }
    catch (const SilentChip::WriteBudgetExceeded&)
    {
      return {};
    }

  private:
    const Playback Format;
    const InputValidator ValidateInput;
  };

  bool ValidateCmf(Binary::View data)
  {
    const auto bytes = std::span(static_cast<const unsigned char*>(data.Start()), data.Size());
    return bytes.size() <= 1024 * 1024 && CmfPrefixSize(bytes) != 0;
  }

  ExternalParsingFactory::Ptr CreateCmfFactory()
  {
    return MakePtr<Factory>(&CcmfPlayer::factory, &ValidateCmf, true);
  }

  ExternalParsingFactory::Ptr CreateMacsOperaFactory()
  {
    const auto validate = [](Binary::View data) { return data.Size() <= 1024 * 1024; };
    // The reader checks the extension even with a synthetic filename.
    // At the slowest timer, all 99 orders of 64 rows fit in 1393 seconds.
    return MakePtr<Factory>(&CcmfmacsoperaPlayer::factory, validate, false, "input.cmf", Time::Seconds(1393));
  }

  bool ValidateRaw(Binary::View data)
  {
    const auto bytes = std::span(static_cast<const uint8_t*>(data.Start()), data.Size());
    if (bytes.size() < 12 || bytes.size() > 1024 * 1024)
    {
      return false;
    }
    bool delayed = false;
    for (auto events = bytes.subspan(10); events.size() >= 2;)
    {
      const auto value = events[0];
      const auto command = events[1];
      events = events.subspan(2);
      if (command == 0xff && value == 0xff)
      {
        return delayed && (events.empty() || events.front() == 0 || events.front() == 0x1a);
      }
      if (command == 0)
      {
        if (!value)
        {
          return false;
        }
        delayed = true;
      }
      else if (command == 2)
      {
        if (!value && events.size() >= 2)
        {
          events = events.subspan(2);
        }
        else if (value != 1)
        {
          return false;
        }
      }
    }
    return false;
  }

  ExternalParsingFactory::Ptr CreateRawFactory()
  {
    return MakePtr<Factory>(&CrawPlayer::factory, &ValidateRaw, false);
  }

  ExternalParsingFactory::Ptr CreateRadFactory()
  {
    const auto validate = [](Binary::View data) {
      constexpr std::size_t VersionOffset = 16;
      return data.Size() > VersionOffset && data.Size() <= 1024 * 1024
             && static_cast<const uint8_t*>(data.Start())[VersionOffset] == 0x10;
    };
    return MakePtr<Factory>(&Crad2Player::factory, validate, false);
  }

  using Bytes = std::span<const uint8_t>;

  Bytes BoundedBytes(Binary::View data)
  {
    return data.Size() <= 1024 * 1024 ? Bytes(static_cast<const uint8_t*>(data.Start()), data.Size()) : Bytes{};
  }

  unsigned ReadWord(Bytes bytes, std::size_t offset)
  {
    return bytes[offset] | (unsigned(bytes[offset + 1]) << 8);
  }

  bool ValidateSa2(Binary::View data)
  {
    const auto bytes = BoundedBytes(data);
    if (bytes.size() < 2188 || (bytes[4] != 8 && bytes[4] != 9))
    {
      return false;
    }
    const auto trackStart = bytes[4] == 9 ? 2190u : 2188u;
    if (bytes.size() < trackStart || !ReadWord(bytes, 1098))
    {
      return false;
    }
    const auto patterns = ReadWord(bytes, 1094);
    if (!patterns || patterns > 64)
    {
      return false;
    }
    const auto tracks = (bytes.size() - trackStart) / (64 * 3);
    return std::ranges::all_of(bytes.subspan(1612, patterns * 9), [tracks](auto track) { return track <= tracks; });
  }

  bool ValidateA2m(Binary::View data)
  {
    const auto bytes = BoundedBytes(data);
    if (bytes.size() < 26 || (bytes[14] != 1 && bytes[14] != 4) || !bytes[15] || bytes[15] > 64)
    {
      return false;
    }
    const auto blocks = 1u + (bytes[15] + 15u) / 16u;
    auto remaining = bytes.size() - 26;
    for (unsigned block = 0; block != blocks; ++block)
    {
      const auto size = ReadWord(bytes, 16 + 2 * block);
      if (!size || size > remaining || (bytes[14] == 1 && size % 2))
      {
        return false;
      }
      if (bytes[14] == 4 && block != 0)
      {
        const auto patterns = std::min(16u, bytes[15] - 16u * (block - 1));
        const auto expected = patterns * 64 * 9 * 4;
        if (size < expected || (block + 1 != blocks && size != expected))
        {
          return false;
        }
      }
      remaining -= size;
    }
    return true;
  }

  ExternalParsingFactory::Ptr CreateAmdFactory()
  {
    return MakePtr<Factory>(&CamdLoader::factory, [](Binary::View data) { return !BoundedBytes(data).empty(); }, false);
  }

  ExternalParsingFactory::Ptr CreateSa2Factory()
  {
    return MakePtr<Factory>(&Csa2Loader::factory, &ValidateSa2, false);
  }

  ExternalParsingFactory::Ptr CreateA2mFactory()
  {
    return MakePtr<Factory>(&Ca2mLoader::factory, &ValidateA2m, false);
  }
}  // namespace Module::AdPlug
