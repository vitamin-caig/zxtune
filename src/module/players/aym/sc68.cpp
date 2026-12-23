#include "module/players/aym/sc68.h"

#include "module/players/aym/atari/atari_playback.h"
#include "module/players/aym/atari_parameters.h"
#include "module/players/aym/aym_base.h"
#include "module/players/aym/aym_properties_helper.h"
#include "module/players/duration.h"
#include "module/players/platforms.h"
#include "module/players/streaming.h"

#include "binary/dump.h"
#include "core/parameters.h"
#include "formats/multitrack/container.h"
#include "formats/multitrack/sc68.h"
#include "strings/encoding.h"

#include "make_ptr.h"

#include <algorithm>
#include <limits>

namespace Module::SC68
{
  const Time::Microseconds FRAME_DURATION = Time::Milliseconds(100);

  // Safety limits for burst CPU execution; generously sized because drivers may preprocess sample
  // data (e.g. the STe DMA ones) before returning from init
  const uint32_t INIT_CYCLES = 1 << 26;
  const uint32_t CALL_CYCLES = 1 << 22;

  const uint32_t SYSTEM_TIMER_C_ADDR = 0x1002;
  const uint8_t SYSTEM_TIMER_C[] = {
      0x08, 0xb8, 0x00, 0x05, 0xfa, 0x11,  // bclr.b #$5,$fffa11 (timer C end of interrupt)
      0x4e, 0x73,                          // rte
  };

  namespace Format = Formats::Multitrack::SC68;

  constexpr uint_t CPU_CLOCK = 8010612;

  struct Replay
  {
    using Ptr = std::shared_ptr<const Replay>;
    using RWPtr = std::shared_ptr<Replay>;

    // libsc68 rounds the YM budget to a multiple of 32 YM clocks.
    static uint_t PassCycles(uint_t hz, bool ym)
    {
      auto cycles = hz % 50 == 0 ? 160256 * 50 / hz : CPU_CLOCK / hz;
      if (ym)
      {
        cycles = ((cycles / 4 + 31) & ~31u) * 4;
      }
      return (cycles + 31) & ~31u;
    }

    Time::Microseconds TimeAt(uint64_t pass) const
    {
      const auto cycles = pass * CyclesPerPass;
      const auto seconds = cycles / CPU_CLOCK;
      return Time::Microseconds(seconds * Time::Microsecond::PER_SECOND)
             + Time::Microseconds::FromRatio(cycles % CPU_CLOCK, CPU_CLOCK);
    }

    Binary::Dump Image;
    uint_t Address;
    uint_t Selector;
    uint_t Frequency;
    uint_t CyclesPerPass;
    bool Ste;
    uint64_t DurationPasses;
    uint64_t LoopPasses;
    Time::Microseconds Duration;
    Time::Microseconds Loop;
  };

  class Renderer : public Module::Renderer
  {
  public:
    Renderer(Replay::Ptr replay, uint_t rate, Parameters::Accessor::Ptr params)
      : Tune(std::move(replay))
      , Rate(rate)
      , Params(std::move(params))
    {
      Reset();
    }

    Module::State GetState() const override
    {
      return {.At = Time::AtMicrosecond(Position.Get()).CastTo<Time::Millisecond>(), .LoopCount = Loops};
    }

    Sound::Chunk Render() override
    {
      while (!Failed && !SeekPastEnd)
      {
        const auto boundary = Tune->TimeAt(EndPass);
        const auto remaining = boundary - Elapsed;
        if (!remaining.Get())
        {
          break;
        }
        // Include a sub-sample tail so a short final chunk cannot signal premature EOF.
        const auto delta = FRAME_DURATION + SamplePeriod() < remaining ? FRAME_DURATION : remaining;
        auto result = RenderFor(delta);
        if (Failed)
        {
          break;
        }
        Position += delta;
        if (Elapsed == boundary)
        {
          FinishTraversal();
        }
        if (!result.empty())
        {
          return result;
        }
      }
      return {};
    }

    void Reset() override
    {
      SeekPastEnd = false;
      Engine = Atari::CreateMachine(AYM::CreateChip(Rate, Params), Rate, AtariPlayer::CreateCpuParameters(Params),
                                    Atari::PeripheralTiming::MachineClock);
      const auto base = Tune->Address;
      Engine->Load(base, Tune->Image);
      Engine->ResetMfpWithVectorRegister();
      Engine->Load(SYSTEM_TIMER_C_ADDR, SYSTEM_TIMER_C);
      Engine->SetTimerC(SYSTEM_TIMER_C_ADDR, 200, false);
      const uint32_t speed = Tune->Frequency < 75 ? 0 : Tune->Frequency < 150 ? 1 : 2;
      Engine->SetRegisters(
          {Tune->Selector, Tune->Ste ? 0u : 1u, uint32_t(Tune->Image.size()), 0x534e4450, 0, 0, speed, 0},
          {base, 0, 0, 0, 0, 0, base});
      Failed = !Engine->Call(base, std::nullopt, INIT_CYCLES, 16);
      // The reference switches the shifter after the replay initializer.
      Engine->Set60Hz(Tune->Frequency == 60);
      Engine->StartPlayback();
      Engine->TrackMixChanges();
      PlaybackStart = Engine->GetTime();
      Position = {};
      Elapsed = {};
      Loops = 0;
      Pass = 0;
      EndPass = Tune->DurationPasses;
    }

    void SetPosition(Time::AtMillisecond request) override
    {
      SeekPastEnd = request.Get() > Tune->Duration.CastTo<Time::Millisecond>().Get();
      if (SeekPastEnd)
      {
        return;
      }
      const auto target = Time::Microseconds(request.CastTo<Time::Microsecond>().Get());
      if (Loops || target < Position)
      {
        Reset();
      }
      while (!Failed && Position < target)
      {
        const auto delta = std::min(FRAME_DURATION, target - Position);
        RenderFor(delta);
        if (!Failed)
        {
          Position += delta;
        }
      }
      if (!Failed && !Engine->HasSamplesTill(PlaybackStart + Tune->Duration))
      {
        if (Position < Tune->Duration)
        {
          RenderFor(Tune->Duration - Position);
        }
        if (!Failed)
        {
          FinishTraversal();
        }
      }
    }

  private:
    Time::Microseconds SamplePeriod() const
    {
      return Time::Microseconds((Time::Microsecond::PER_SECOND + Rate - 1) / Rate);
    }

    void FinishTraversal()
    {
      ++Loops;
      Position = Tune->Duration - Tune->Loop;
      EndPass += Tune->LoopPasses;
    }

    Sound::Chunk RenderFor(Time::Microseconds delta)
    {
      const auto start = PlaybackStart;
      const auto target = Elapsed + delta;
      using namespace Parameters::ZXTune::Core;
      for (auto next = Tune->TimeAt(Pass); next < target; next = Tune->TimeAt(++Pass))
      {
        Engine->Advance(start + next);
        // A driver that continually misses its cadence must not accumulate queued audio.
        if (!Engine->Call(Tune->Address + 8, std::nullopt, CALL_CYCLES, 16)
            || start + next + FRAME_DURATION < Engine->GetTime())
        {
          Failed = true;
          return {};
        }
      }
      Engine->Advance(start + target);
      Elapsed = target;
      const bool muted = (Parameters::Get<ChannelsMask>(*Params) & AtariPlayer::DMA_MASK) != 0;
      return Engine->RenderTimedAudio(start + target, muted, Parameters::Get<DAC::Interpolation>(*Params));
    }

  private:
    const Replay::Ptr Tune;
    const uint_t Rate;
    const Parameters::Accessor::Ptr Params;
    Atari::Machine::Ptr Engine;
    Time::AtMicrosecond PlaybackStart;
    Time::Microseconds Position;
    Time::Microseconds Elapsed;
    uint64_t Pass = 0;
    uint64_t EndPass = 0;
    uint_t Loops = 0;
    bool Failed = false;
    bool SeekPastEnd = false;
  };

  class Holder : public Module::Holder
  {
  public:
    Holder(Replay::Ptr tune, Parameters::Accessor::Ptr props)
      : Tune(std::move(tune))
      , Properties(std::move(props))
    {}

    Module::Information GetModuleInformation() const override
    {
      return CreateTimedInfo(Tune->Duration.CastTo<Time::Millisecond>(), Tune->Loop.CastTo<Time::Millisecond>());
    }

    Parameters::Accessor::Ptr GetModuleProperties() const override
    {
      return Properties;
    }

    Renderer::Ptr CreateRenderer(uint_t samplerate, Parameters::Accessor::Ptr params) const override
    {
      auto adapted = AtariPlayer::AdaptParameters(Properties, std::move(params), CPU_CLOCK * Atari::CPU_CLOCK_DIVISOR);
      return MakePtr<Renderer>(Tune, samplerate, std::move(adapted));
    }

  private:
    const Replay::Ptr Tune;
    const Parameters::Accessor::Ptr Properties;
  };

  class TrackBuilder
    : public Format::Builder
    , private Formats::Chiptune::MetaBuilder
  {
  public:
    explicit TrackBuilder(uint_t index)
      : Selected(index)
    {}

    void StartTrack(uint_t index) override
    {
      Active = index == Selected;
      PastSelection = index > Selected;
      if (Active)
      {
        Selector = index + 1;
      }
    }

    Formats::Chiptune::MetaBuilder& GetMetaBuilder() override
    {
      if (!PastSelection)
      {
        return *this;
      }
      return Formats::Chiptune::GetStubMetaBuilder();
    }

    void SetProgram(StringView) override {}
    void SetStrings(const Strings::Array&) override {}
    void SetComment(StringView) override {}

    void SetData(Binary::View value) override
    {
      // Inherited properties come from earlier chunks; later tracks cannot change our selection.
      if (!PastSelection)
      {
        Data.emplace(value);
      }
    }

    void SetTitle(StringView value) override
    {
      Title = value;
    }
    void SetAuthor(StringView value) override
    {
      Author = value;
    }
    void SetReplay(StringView value) override
    {
      Set(ReplayName, value);
    }
    void SetAddress(uint32_t value) override
    {
      Set(Address, value);
    }
    void SetSelector(uint32_t value) override
    {
      Set(Selector, value);
    }
    void SetFrequency(uint32_t value) override
    {
      Set(Frequency, value);
    }
    void SetHardware(uint32_t value) override
    {
      Set(Hardware, value);
    }
    void SetSeconds(Time::Seconds value) override
    {
      Set(Seconds, value);
    }
    void SetFrames(uint32_t value) override
    {
      Set(Frames, value);
    }
    void SetLoopFrames(uint32_t value) override
    {
      Set(LoopFrames, value);
    }
    void SetTraversals(int32_t value) override
    {
      Set(Traversals, value);
    }

    std::optional<Binary::View> Data;
    StringView Title;
    StringView Author;
    StringView ReplayName;
    uint32_t Address = 0x10000;
    uint32_t Selector = 0;
    uint32_t Frequency = 50;
    uint32_t Hardware = Format::YM;
    Time::Seconds Seconds;
    uint32_t Frames = 0;
    std::optional<uint32_t> LoopFrames;
    int32_t Traversals = 0;

  private:
    template<class Field, class Value>
    void Set(Field& field, Value value)
    {
      if (Active)
      {
        field = value;
      }
    }

    const uint_t Selected;
    bool Active = false;
    bool PastSelection = false;
  };

  class Factory : public MultitrackFactory
  {
  public:
    Holder::Ptr CreateModule(Parameters::Accessor::Ptr params, const Formats::Multitrack::Container& data,
                             Parameters::Container::Ptr properties) const override
    {
      TrackBuilder track(data.StartTrackIndex());
      const auto parsed = Format::Parse(data, track);
      if (!parsed || data.StartTrackIndex() >= parsed->TracksCount() || !track.Data)
      {
        return {};
      }
      if (!track.ReplayName.empty() || (track.Hardware & Format::PAULA) || track.Data->Size() < 10
          || !Atari::CanLoadReplay(track.Address, track.Data->Size()) || track.Frequency > 10000)
      {
        return {};
      }
      auto tune = MakeRWPtr<Replay>();
      tune->Address = track.Address;
      tune->Selector = track.Selector;
      tune->Frequency = track.Frequency;
      tune->CyclesPerPass = Replay::PassCycles(track.Frequency, (track.Hardware & Format::YM) != 0);
      tune->Ste = (track.Hardware & (Format::DMA | Format::MICROWIRE)) != 0;
      const auto duration = track.Seconds ? track.Seconds : std::max(Time::Seconds(1), GetDefaultDuration(*params));
      const auto first = track.Frames ? uint64_t(track.Frames) : uint64_t(duration.Get()) * track.Frequency;
      const auto loop = track.LoopFrames ? uint64_t(*track.LoopFrames) : first;
      const auto firstMs = first * 1000 / track.Frequency;
      const auto loopMs = loop * 1000 / track.Frequency;
      uint64_t extra = 0;
      if (loopMs && track.Traversals == 0 && firstMs < 45000)
      {
        extra = std::min<uint64_t>(3, (45000 - firstMs + loopMs / 2) / loopMs);
      }
      if (loop && track.Traversals > 0)
      {
        extra = track.Traversals - 1;
      }
      // ZXTune's host loop setting controls continuation beyond the reported duration.
      if (first > std::numeric_limits<uint32_t>::max())
      {
        return {};
      }
      const auto passes = first + extra * loop;
      if (passes > std::numeric_limits<uint32_t>::max() || loop > passes)
      {
        return {};
      }
      tune->Duration = tune->TimeAt(passes);
      tune->Loop = tune->Duration - tune->TimeAt(passes - loop);
      tune->DurationPasses = passes;
      tune->LoopPasses = loop;
      if (tune->Duration.Get() / 1000 > std::numeric_limits<Time::Milliseconds::ValueType>::max())
      {
        return {};
      }
      const auto* const bytes = Binary::View(*track.Data).As<uint8_t>();
      tune->Image.assign(bytes, bytes + track.Data->Size());
      AYM::PropertiesHelper props(*properties);
      props.SetTitle(Strings::ToAutoUtf8(track.Title));
      props.SetAuthor(Strings::ToAutoUtf8(track.Author));
      props.SetPlatform(Platforms::ATARI);
      // Embedded replays can select DMA by probing the machine, regardless of the disk flags.
      props.SetExtraChannels(AtariPlayer::DMA_CHANNELS);
      return MakePtr<Holder>(std::move(tune), std::move(properties));
    }
  };

  MultitrackFactory::Ptr CreateFactory()
  {
    return MakePtr<Factory>();
  }
}  // namespace Module::SC68
