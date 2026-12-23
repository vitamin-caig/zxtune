#include "module/players/aym/sndh.h"

#include "module/players/aym/atari/atari_playback.h"
#include "module/players/aym/atari_parameters.h"
#include "module/players/aym/aym_base.h"
#include "module/players/aym/aym_parameters.h"
#include "module/players/aym/aym_properties_helper.h"
#include "module/players/aym/sndh/timedb.h"
#include "module/players/duration.h"
#include "module/players/platforms.h"
#include "module/players/properties_meta.h"
#include "module/players/streaming.h"

#include "binary/dump.h"
#include "core/parameters.h"
#include "formats/multitrack/sndh.h"
#include "parameters/tracking_helper.h"

#include "contract.h"
#include "make_ptr.h"

namespace Module::SNDH
{
  const uint_t DEFAULT_FREQUENCY = 50;

  struct ModuleData
  {
    using Ptr = std::shared_ptr<const ModuleData>;
    using RWPtr = std::shared_ptr<ModuleData>;

    // FRMS/tickrate is usually not an integer number of seconds, so keep the full resolution
    Time::Microseconds Duration;
    uint_t Frequency = DEFAULT_FREQUENCY;
    //! 1-based subsong index
    uint_t Index = 1;
    Binary::Dump RAM;
  };

  const Time::Microseconds FRAME_DURATION = Time::Milliseconds(100);

  // Standard SNDH upload address (2 bytes past a 64k boundary)
  const uint32_t UPLOAD_ADDR = 0x10002;

  // Safety limits for burst CPU execution; generously sized because drivers may preprocess sample
  // data (e.g. the STe DMA ones) before returning from init
  const uint32_t INIT_CYCLES = 1 << 26;
  const uint32_t CALL_CYCLES = 1 << 22;

  // Handler installed as the MFP timer C interrupt: calls the driver play routine at UPLOAD_ADDR+8
  // and returns from the interrupt. The play routine is a plain subroutine for the drivers and may
  // run its own timer interrupts (e.g. a CPU-fed DAC needs the timer A handler to keep copying the
  // samples), so it runs at the reference player's VBL level: the level 6 MFP sources nest into it,
  // while the play timer itself stays in service until the explicit end-of-interrupt below, so it
  // cannot be re-entered even if it overruns its period (e.g. the Music Studio engine keeps its
  // state in the tick slot).
  const uint32_t PLAY_STUB_ADDR = 0x480;
  const uint8_t PLAY_STUB[] = {
      0x46, 0xfc, 0x24, 0x00,              // move.w #$2400,sr (allow the MFP sources to nest)
      0x42, 0x80,                          // clr.l d0
      0x4e, 0xb9, 0x00, 0x01, 0x00, 0x0a,  // jsr $0001000a
      0x08, 0xb8, 0x00, 0x05, 0xfa, 0x11,  // bclr.b #$5,$fffa11 (timer C end of interrupt)
      0x4e, 0x73,                          // rte
  };

  //! Renders the module: advances the machine in frame steps and mixes the YM2149 output with the
  //! rendered STe DMA stream through the LMC1992 coefficients.
  class Renderer : public Module::Renderer
  {
  public:
    Renderer(ModuleData::Ptr tune, Devices::AYM::Chip::Ptr chip, uint_t samplerate, Parameters::Accessor::Ptr params)
      : Tune(std::move(tune))
      , State(Tune->Duration)
      , Engine(Atari::CreateMachine(std::move(chip), samplerate, AtariPlayer::CreateCpuParameters(params),
                                    Atari::PeripheralTiming::OutputClock))
      , Params(std::move(params))
    {
      ApplyParameters();
      Restart();
    }

    Module::State GetState() const override
    {
      return State.Get();
    }

    Sound::Chunk Render() override
    {
      if (SeekPastEnd)
      {
        return {};
      }
      ApplyParameters();
      const auto consumed = State.ConsumeUpTo(FRAME_DURATION);
      // Anchor the chunk to an absolute output grid: a timer handler may overrun the boundary by
      // its CPU time, and the next chunk must absorb that overrun instead of shifting the grid
      const auto target = NextRenderTime + consumed;
      Engine->Advance(target);
      NextRenderTime = target;
      // Render the chip up to the output grid, not to the engine time: a timer handler may have
      // overrun the boundary, and re-rendering an already produced time would underflow
      return Engine->RenderAudio(target, (ChannelMask & AtariPlayer::DMA_MASK) != 0);
    }

    void Reset() override
    {
      SeekPastEnd = false;
      State.Reset();
      Params.Reset();
      ApplyParameters();
      Restart();
    }

    void SetPosition(Time::AtMillisecond request) override
    {
      SeekPastEnd = request.Get() > Tune->Duration.CastTo<Time::Millisecond>().Get();
      if (SeekPastEnd)
      {
        return;
      }
      const auto relative = Time::AtMicrosecond(request.CastTo<Time::Microsecond>());
      if (relative.Get() == Tune->Duration.Get())
      {
        SeekPastEnd = true;
        return;
      }
      auto target = Time::AtMicrosecond(RestartTime.Get() + relative.Get());
      if (target < NextRenderTime)
      {
        // Rewinding a native driver is only reliable by reinitializing it
        State.Reset();
        Restart();
        target = Time::AtMicrosecond(RestartTime.Get() + relative.Get());
      }
      SkipTo(target);
    }

  private:
    //! Advance the machine and the AY up to the target output time without producing output. The
    //! skipped part is replayed in bounded steps so the pending AY writes and the discarded render
    //! buffer stay bounded; the chip state at the target matches the one a normal playback pass
    //! reaches, unlike a reset-and-replay that would leave it at the initialization registers.
    void SkipTo(Time::AtMicrosecond target)
    {
      if (NextRenderTime < target)
      {
        // Discard the DMA stream while skipping; the machine still advances its replay state
        for (auto stamp = NextRenderTime + FRAME_DURATION; stamp < target; stamp += FRAME_DURATION)
        {
          Engine->Advance(stamp);
          Engine->DiscardAudio(stamp);
        }
        Engine->Advance(target);
        Engine->DiscardAudio(target);
      }
      // The module state is playback-relative; the machine timeline starts after the driver init
      State.Seek(Time::AtMicrosecond(target.Get() - RestartTime.Get()));
      NextRenderTime = target;
    }

    void Restart()
    {
      Engine->Reset();
      Engine->Load(UPLOAD_ADDR, Tune->RAM);
      if (Engine->Call(UPLOAD_ADDR, Tune->Index, INIT_CYCLES))
      {
        // Install the play routine as the MFP timer C interrupt handler and prime the AY registers.
        Engine->Load(PLAY_STUB_ADDR, PLAY_STUB);
        Engine->SetTimerC(PLAY_STUB_ADDR, Tune->Frequency, true);
        Engine->Call(UPLOAD_ADDR + 8, 0, CALL_CYCLES);
      }
      Engine->StartPlayback();
      // The track timeline starts at the end of the init, so the initialization (which runs on the
      // real CPU clock now) does not contribute to the output
      RestartTime = Engine->GetTime();
      NextRenderTime = RestartTime;
    }

    //! The channel mask and the DMA interpolation are live playback parameters and may be changed
    //! while the module is running
    void ApplyParameters()
    {
      if (Params.IsChanged())
      {
        ChannelMask = Params.Get<Parameters::ZXTune::Core::ChannelsMask>();
        Engine->SetDmaInterpolation(Params.Get<Parameters::ZXTune::Core::DAC::Interpolation>());
      }
    }

  private:
    const ModuleData::Ptr Tune;
    TimedState State;
    Atari::Machine::Ptr Engine;
    Parameters::TrackingHelper<Parameters::Accessor> Params;
    uint64_t ChannelMask = 0;
    // Machine time the track timeline starts at (the end of the init)
    Time::AtMicrosecond RestartTime = Time::AtMicrosecond();
    // Absolute output grid the render chunks are anchored to (absorbs timer handler overruns)
    Time::AtMicrosecond NextRenderTime = Time::AtMicrosecond();
    bool SeekPastEnd = false;
  };

  class Holder : public Module::Holder
  {
  public:
    Holder(ModuleData::Ptr tune, Parameters::Accessor::Ptr properties)
      : Tune(std::move(tune))
      , Properties(std::move(properties))
    {}

    Module::Information GetModuleInformation() const override
    {
      return CreateTimedInfo(Tune->Duration.CastTo<Time::Millisecond>());
    }

    Parameters::Accessor::Ptr GetModuleProperties() const override
    {
      return Properties;
    }

    Renderer::Ptr CreateRenderer(uint_t samplerate, Parameters::Accessor::Ptr params) const override
    {
      auto adapted = AtariPlayer::AdaptParameters(Properties, std::move(params));
      auto chip = AYM::CreateChip(samplerate, adapted);
      return MakePtr<Renderer>(Tune, std::move(chip), samplerate, std::move(adapted));
    }

  private:
    const ModuleData::Ptr Tune;
    const Parameters::Accessor::Ptr Properties;
  };

  class DataBuilder : public Formats::Multitrack::SNDH::Builder
  {
  public:
    explicit DataBuilder(AYM::PropertiesHelper& props)
      : Properties(props)
      , Meta(props)
      , Module(MakeRWPtr<ModuleData>())
    {}

    Formats::Chiptune::MetaBuilder& GetMetaBuilder() override
    {
      return Meta;
    }

    void SetYear(StringView year) override
    {
      Properties.SetDate(year);
    }

    void SetUnknownTag(StringView /*tag*/, StringView /*value*/) override {}

    void SetTimer(char /*type*/, uint_t freq) override
    {
      // Guard against malformed tags: too high a rate would make sub-microsecond ticks
      const uint_t MAX_FREQUENCY = 1000000;
      Module->Frequency = freq >= 1 && freq <= MAX_FREQUENCY ? freq : DEFAULT_FREQUENCY;
    }

    void SetSubtunes(Strings::Array names) override
    {
      Names = std::move(names);
    }

    void SetDurations(std::vector<Time::Seconds> durations) override
    {
      Durations = std::move(durations);
    }

    void SetFrames(std::vector<uint_t> frames) override
    {
      Frames = std::move(frames);
    }

    void SetFlags(StringView /*flags*/) override {}

    ModuleData::RWPtr CaptureResult(Binary::View module, uint_t index)
    {
      Module->Index = index + 1;  // SNDH subsongs are 1-based
      if (index < Frames.size() && Frames[index])
      {
        Module->Duration = Time::Microseconds::FromRatio(Frames[index], Module->Frequency);
      }
      // timedb overrides the unreliable TIME tag, but not an explicit FRMS
      else if (const auto timedbFrames = GetSndhFrames(module, index))
      {
        Module->Duration = Time::Microseconds::FromRatio(*timedbFrames, Module->Frequency);
      }
      else if (index < Durations.size())
      {
        Module->Duration = Durations[index];
      }
      if (index < Names.size())
      {
        Properties.SetTitle(Names[index]);
      }
      return Module;
    }

  private:
    AYM::PropertiesHelper& Properties;
    MetaProperties Meta;
    ModuleData::RWPtr Module;
    Strings::Array Names;
    std::vector<Time::Seconds> Durations;
    std::vector<uint_t> Frames;
  };

  Binary::Dump Copy(Binary::View data)
  {
    return {data.As<uint8_t>(), data.As<uint8_t>() + data.Size()};
  }

  class Factory : public MultitrackFactory
  {
  public:
    Holder::Ptr CreateModule(Parameters::Accessor::Ptr params, const Formats::Multitrack::Container& data,
                             Parameters::Container::Ptr properties) const override
    {
      AYM::PropertiesHelper props(*properties);
      props.SetPlatform(Platforms::ATARI);
      // The device clocks and the YM2149 wiring are answered by AtariParametersAdapter at renderer
      // creation, so they follow the master clockrate parameter
      props.SetExtraChannels(AtariPlayer::DMA_CHANNELS);
      props.SetSupportedParameters(Module::AYM::ChipParameters::ALL | AtariPlayer::CLOCK_PARAMETERS
                                   | Parameters::ZXTune::Core::DAC::Interpolation::Key);
      props.SetSource(data);
      DataBuilder builder(props);
      Require(Formats::Multitrack::SNDH::Parse(data, builder) != nullptr);
      auto tune = builder.CaptureResult(Binary::View(data.Start(), data.Size()), data.StartTrackIndex());
      if (!tune->Duration)
      {
        tune->Duration = GetDefaultDuration(*params);
      }
      tune->RAM = Copy(data);
      return MakePtr<Holder>(std::move(tune), std::move(properties));
    }
  };

  MultitrackFactory::Ptr CreateFactory()
  {
    return MakePtr<Factory>();
  }
}  // namespace Module::SNDH
