/**
 *
 * @file
 *
 * @brief  V2M chiptune factory implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/players/dac/v2m.h"

#include "core/plugins/parameters.h"
#include "formats/chiptune/digital/v2m.h"
#include "module/players/platforms.h"
#include "module/players/properties_meta.h"
#include "module/players/streaming.h"

#include "debug/log.h"
#include "parameters/tracking_helper.h"
#include "sound/resampler.h"

#include "contract.h"
#include "make_ptr.h"

#include "3rdparty/v2m/src/sounddef.h"
#include "3rdparty/v2m/src/v2mconv.h"
#include "3rdparty/v2m/src/v2mplayer.h"

#include <algorithm>
#include <array>

namespace Module::V2M
{
  const Debug::Stream Dbg("Core::V2MSupp");

  using DataPtr = std::shared_ptr<const uint8_t>;

  // Different versions of stdlib has different traits...
  void Deleter(const uint8_t* data)
  {
    delete[] data;
  }

  struct V2mSoundDef
  {
    V2mSoundDef()
    {
      ::sdInit();
    }

    ~V2mSoundDef()
    {
      ::sdClose();
    }
  };

  class V2mEngine
  {
  public:
    static const uint_t SAMPLERATE = 44100;

    static DataPtr Convert(Binary::View in)
    {
      static const V2mSoundDef SOUNDDEF;
      uint8_t* outData = nullptr;
      int outSize = 0;
      ::ConvertV2M(static_cast<const uint8_t*>(in.Start()), in.Size(), &outData, &outSize);
      Require(outData != nullptr && outSize != 0);
      return {outData, &Deleter};
    }

    explicit V2mEngine(DataPtr data)
      : Data(std::move(data))
    {
      Player.Init();
      Require(Player.Open(Data.get(), SAMPLERATE));
      Reset();
    }

    ~V2mEngine()
    {
      Player.Close();
    }

    void Reset()
    {
      Player.Play(0);
      Require(Player.IsPlaying());
    }

    void SetChannelsMask(uint_t mask)
    {
      Player.SetChannelsMask(mask);
    }

    Sound::Chunk RenderFrame(uint_t samples)
    {
      RenderImpl(samples);
      Sound::Chunk result(samples);
      std::transform(Buffer.data(), Buffer.data() + samples, result.data(), &ConvertSample);
      return result;
    }

    void SkipFrame(uint_t samples)
    {
      RenderImpl(samples);
    }

  private:
    void RenderImpl(uint_t samples)
    {
      Buffer.resize(std::max<uint_t>(samples, Buffer.size()));
      Player.Render(Buffer.front().data(), samples);
    }

    using FloatPair = std::array<float, 2>;

    static Sound::Sample ConvertSample(const FloatPair& input)
    {
      static_assert(Sound::Sample::CHANNELS == 2, "Incompatible sound channels count");
      return {ConvertSingleSample(input[0]), ConvertSingleSample(input[1])};
    }

    static Sound::Sample::Type ConvertSingleSample(float input)
    {
      // Peaks may exceed the range, avoid overflow
      return static_cast<Sound::Sample::Type>(std::clamp(input * 16384.0f, -32768.0f, 32767.0f));
    }

    const DataPtr Data;
    std::vector<FloatPair> Buffer;
    V2MPlayer Player;
  };

  const auto FRAME_DURATION = Time::Milliseconds(100);

  uint_t GetSamples(Time::Microseconds period)
  {
    return period.Get() * V2mEngine::SAMPLERATE / period.PER_SECOND;
  }

  class Renderer : public Module::Renderer
  {
  public:
    Renderer(DataPtr tune, Parameters::Accessor::Ptr params, Time::Milliseconds duration, Sound::Converter::Ptr target)
      : Engine(std::move(tune))
      , Params(std::move(params))
      , State(duration)
      , Target(std::move(target))
    {}

    Module::State GetState() const override
    {
      return State.Get();
    }

    Sound::Chunk Render() override
    {
      ApplyParameters();
      const auto loops = State.Get().LoopCount;
      const auto avail = State.ConsumeUpTo(FRAME_DURATION);
      auto frame = Target->Apply(Engine.RenderFrame(GetSamples(avail)));
      if (State.Get().LoopCount != loops)
      {
        ResetEngine();
      }
      return frame;
    }

    void Reset() override
    {
      State.Reset();
      ResetEngine();
    }

    void SetPosition(Time::AtMillisecond request) override
    {
      if (request < State.At())
      {
        ResetEngine();
      }
      const auto toSkip = State.Seek(request);
      for (auto samples = GetSamples(toSkip); samples != 0;)
      {
        const auto toSkip = std::min(samples, GetSamples(FRAME_DURATION));
        Engine.SkipFrame(toSkip);
        samples -= toSkip;
      }
    }

  private:
    void ResetEngine()
    {
      Engine.Reset();
      Params.Reset();
    }

    void ApplyParameters()
    {
      if (Params.IsChanged())
      {
        using namespace Parameters::ZXTune::Core;
        const auto val = Params.Get<ChannelsMask>();
        Engine.SetChannelsMask(val);
      }
    }

  private:
    V2mEngine Engine;
    Parameters::TrackingHelper<Parameters::Accessor> Params;
    TimedState State;
    const Sound::Converter::Ptr Target;
  };

  class Holder : public Module::Holder
  {
  public:
    Holder(DataPtr data, Time::Milliseconds duration, Parameters::Accessor::Ptr props)
      : Data(std::move(data))
      , Duration(duration)
      , Properties(std::move(props))
    {}

    Module::Information GetModuleInformation() const override
    {
      return CreateTimedInfo(Duration);
    }

    Parameters::Accessor::Ptr GetModuleProperties() const override
    {
      return Properties;
    }

    Renderer::Ptr CreateRenderer(uint_t samplerate, Parameters::Accessor::Ptr params) const override
    {
      return MakePtr<Renderer>(Data, std::move(params), Duration,
                               Sound::CreateResampler(V2mEngine::SAMPLERATE, samplerate));
    }

  private:
    const DataPtr Data;
    const Time::Milliseconds Duration;
    const Parameters::Accessor::Ptr Properties;
  };

  class DataBuilder : public Formats::Chiptune::V2m::Builder
  {
  public:
    explicit DataBuilder(PropertiesHelper& props)
      : Meta(props)
    {}

    Formats::Chiptune::MetaBuilder& GetMetaBuilder() override
    {
      return Meta;
    }

    void SetTotalDuration(Time::Milliseconds duration) override
    {
      Duration = duration;
    }

    Time::Milliseconds GetDuration() const
    {
      return Duration;
    }

  private:
    MetaProperties Meta;
    Time::Milliseconds Duration;
  };

  class Factory : public Module::Factory
  {
  public:
    Module::FactoryResult CreateModule(Parameters::Accessor::Ptr /*params*/, const Binary::Container& rawData,
                                       Parameters::Container::Ptr properties) const override
    {
      try
      {
        PropertiesHelper props(*properties);
        DataBuilder dataBuilder(props);
        if (auto container = Formats::Chiptune::V2m::Parse(rawData, dataBuilder))
        {
          Strings::Array channels;
          for (uint_t ch = 1; ch <= 15; ++ch)
          {
            channels.emplace_back("MIDI " + std::to_string(ch));
          }
          channels.emplace_back("Ronan");
          props.SetChannels(channels);
          auto data = V2mEngine::Convert(*container);
          return {MakePtr<Holder>(std::move(data), dataBuilder.GetDuration(), std::move(properties)),
                  std::move(container)};
        }
      }
      catch (const std::exception& e)
      {
        Dbg("Failed to create V2M: {}", e.what());
      }
      return {};
    }
  };

  Factory::Ptr CreateFactory()
  {
    return MakePtr<Factory>();
  }
}  // namespace Module::V2M
