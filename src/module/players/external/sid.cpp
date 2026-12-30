/**
 *
 * @file
 *
 * @brief  SID support plugin implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/players/external/sid.h"

#include "core/plugins/parameters.h"
#include "module/players/duration.h"
#include "module/players/external/sid/roms.h"
#include "module/players/external/sid/songlengths.h"
#include "module/players/platforms.h"
#include "module/players/properties_helper.h"
#include "module/players/streaming.h"

#include "core/parameters.h"
#include "debug/log.h"
#include "formats/multitrack/container.h"
#include "module/attributes.h"
#include "parameters/identifiers_set.h"
#include "parameters/tracking_helper.h"
#include "strings/sanitize.h"

#include "contract.h"
#include "make_ptr.h"

#include "3rdparty/sidplayfp/src/builders/resid-builder/resid.h"
#include "3rdparty/sidplayfp/src/config.h"
#include "3rdparty/sidplayfp/src/sidmd5.h"
#include "3rdparty/sidplayfp/src/sidplayfp/SidInfo.h"
#include "3rdparty/sidplayfp/src/sidplayfp/SidTune.h"
#include "3rdparty/sidplayfp/src/sidplayfp/SidTuneInfo.h"
#include "3rdparty/sidplayfp/src/sidplayfp/sidplayfp.h"

namespace Module::Sid
{
  const Debug::Stream Dbg("Module::SID");

  const uint_t VOICES = 3;

  void CheckSidplayError(bool ok)
  {
    Require(ok);  // TODO
  }

  class Model : public SidTune
  {
  public:
    using Ptr = std::shared_ptr<Model>;

    Model(Binary::View data, uint_t idx)
      : SidTune(data.As<uint_least8_t>(), data.Size())
      , Index(selectSong(idx + 1))
      , MD5(GetMD5(data))
    {
      CheckSidplayError(getStatus());
    }

    void FillDuration(const Parameters::Accessor& params)
    {
      Duration = GetSongLength(MD5, Index - 1);
      if (!Duration)
      {
        Duration = GetDefaultDuration(params);
      }
      Dbg("Duration for {}/{} is {}ms", MD5, Index, Duration.Get());
    }

    Time::Milliseconds GetDuration() const
    {
      return Duration;
    }

  private:
    static std::string GetMD5(Binary::View data)
    {
      libsidplayfp::sidmd5 md5;
      md5.append(data.Start(), data.Size());
      md5.finish();
      return md5.getDigest();
    }

  private:
    const uint_t Index = 0;
    const std::string MD5;
    Time::Milliseconds Duration;
  };

  inline const uint8_t* GetData(const Binary::Data::Ptr& data, const uint8_t* defVal)
  {
    return !data || !data->Size() ? defVal : static_cast<const uint8_t*>(data->Start());
  }

  /*
   * Interpolation modes
   * 0 - fast sampling+interpolate
   * 1 - regular sampling+interpolate
   * 2 - regular sampling+interpolate+resample
   */

  class SidParameters
  {
  public:
    inline static const Parameters::IdentifiersSet ALL{Parameters::ZXTune::Core::SID::Filter::Key,
                                                       Parameters::ZXTune::Core::SID::Interpolation::Key};

    explicit SidParameters(Parameters::Accessor::Ptr params)
      : Params(std::move(params))
    {}

    bool IsChanged() const
    {
      return Params.IsChanged();
    }

    void Reset()
    {
      Params.Reset();
    }

    bool GetFastSampling() const
    {
      return 0 == GetInterpolation();
    }

    SidConfig::sampling_method_t GetSamplingMethod() const
    {
      return 2 == GetInterpolation() ? SidConfig::RESAMPLE_INTERPOLATE : SidConfig::INTERPOLATE;
    }

    bool GetUseFilter() const
    {
      using namespace Parameters::ZXTune::Core::SID;
      return Parameters::Get<Filter>(*Params);
    }

    uint_t GetMuteMask() const
    {
      using namespace Parameters::ZXTune::Core;
      return Parameters::Get<ChannelsMask>(*Params);
    }

  private:
    uint_t GetInterpolation() const
    {
      using namespace Parameters::ZXTune::Core::SID;
      return Parameters::Get<Interpolation>(*Params);
    }

  private:
    Parameters::TrackingHelper<Parameters::Accessor> Params;
  };

  class SidEngine
  {
  public:
    using Ptr = std::unique_ptr<SidEngine>;

    SidEngine()
      : Builder("resid")
      , Config(Player.config())
    {}

    void Init(uint_t samplerate, const Parameters::Accessor& params)
    {
      const auto kernal = Parameters::Find<Parameters::ZXTune::Core::Plugins::SID::Kernal>(params);
      const auto basic = Parameters::Find<Parameters::ZXTune::Core::Plugins::SID::Basic>(params);
      const auto chargen = Parameters::Find<Parameters::ZXTune::Core::Plugins::SID::Chargen>(params);
      Player.setRoms(GetData(kernal, GetKernalROM()), GetData(basic, GetBasicROM()), GetData(chargen, GetChargenROM()));
      const uint_t chipsCount = Player.info().maxsids();
      Builder.create(chipsCount);
      Config.frequency = samplerate;
      Config.powerOnDelay = SidConfig::MAX_POWER_ON_DELAY - 1;
    }

    void Load(SidTune& tune)
    {
      CheckSidplayError(Player.load(&tune));
      Rest.clear();
    }

    void ApplyParameters(const SidParameters& sidParams)
    {
      const auto newFastSampling = sidParams.GetFastSampling();
      const auto newSamplingMethod = sidParams.GetSamplingMethod();
      const auto newFilter = sidParams.GetUseFilter();
      const auto newMuteMask = sidParams.GetMuteMask();
      if (Config.fastSampling != newFastSampling || Config.samplingMethod != newSamplingMethod
          || UseFilter != newFilter)
      {
        Config.playback = Sound::Sample::CHANNELS == 1 ? SidConfig::MONO : SidConfig::STEREO;

        Config.fastSampling = newFastSampling;
        Config.samplingMethod = newSamplingMethod;
        Builder.filter(UseFilter = newFilter);
        Builder.bias(0.);

        Config.sidEmulation = &Builder;
        CheckSidplayError(Player.config(Config));
      }
      for (uint_t chan = 0, diff = MuteMask ^ newMuteMask; diff != 0; ++chan, diff >>= 1)
      {
        if (diff & 1)
        {
          const auto chip = chan / VOICES;
          const auto voice = chan % VOICES;
          Player.mute(chip, voice, newMuteMask & (1 << chan));
        }
      }
      MuteMask = newMuteMask;
    }

    uint_t GetSoundFreq() const
    {
      return Config.frequency;
    }

    Sound::Chunk Render(uint_t samples)
    {
      if (Rest.empty() && samples >= GetMinSamples())
      {
        return RenderEngine(samples);
      }
      if (Rest.size() < samples)
      {
        const auto toRender = std::max<uint_t>(samples - Rest.size(), GetMinSamples());
        const auto rendered = RenderEngine(toRender);
        Rest.insert(Rest.end(), rendered.begin(), rendered.end());
      }
      Sound::Chunk result(samples);
      std::copy_n(Rest.begin(), samples, result.begin());
      Rest.erase(Rest.begin(), Rest.begin() + samples);
      return result;
    }

    void Skip(uint_t samples)
    {
      const auto ready = std::min<uint_t>(samples, Rest.size());
      Rest.erase(Rest.begin(), Rest.begin() + ready);
      if (const auto toSkip = samples - ready; toSkip >= GetMinSamples())
      {
        Player.play(nullptr, toSkip * Sound::Sample::CHANNELS);
      }
      else if (toSkip != 0)
      {
        Render(toSkip);
      }
    }

  private:
    // Engine treats buffers shorter than 5ms as an error and restarts the tune
    uint_t GetMinSamples() const
    {
      return Config.frequency / 200 + 1;
    }

    Sound::Chunk RenderEngine(uint_t samples)
    {
      static_assert(Sound::Sample::BITS == 16, "Incompatible sound bits count");
      Sound::Chunk result(samples);
      Player.play(safe_ptr_cast<short*>(result.data()), samples * Sound::Sample::CHANNELS);
      return result;
    }

  private:
    sidplayfp Player;
    ReSIDBuilder Builder;
    SidConfig Config;
    // Rendered, but not requested yet
    std::vector<Sound::Sample> Rest;

    // cache filter flag
    bool UseFilter = false;
    uint_t MuteMask = 0;
  };

  const auto FRAME_DURATION = Time::Milliseconds(100);

  class Renderer : public Module::Renderer
  {
  public:
    Renderer(Model::Ptr tune, uint_t samplerate, const Parameters::Accessor::Ptr& params)
      : Tune(std::move(tune))
      , State(Tune->GetDuration())
      , Engine(MakePtr<SidEngine>())
      , SidParams(params)
    {
      Engine->Init(samplerate, *params);
      ApplyParameters();
      Reset();
    }

    Module::State GetState() const override
    {
      return State.Get();
    }

    Sound::Chunk Render() override
    {
      ApplyParameters();
      const auto avail = State.ConsumeUpTo(FRAME_DURATION);
      return Engine->Render(GetSamples(avail));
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
      if (const auto toSkip = State.Seek(request))
      {
        Engine->Skip(GetSamples(toSkip));
      }
    }

  private:
    void ResetEngine()
    {
      Engine->Load(*Tune);
      SidParams.Reset();
    }

    uint_t GetSamples(Time::Microseconds period) const
    {
      return period.Get() * Engine->GetSoundFreq() / period.PER_SECOND;
    }

    void ApplyParameters()
    {
      if (SidParams.IsChanged())
      {
        Engine->ApplyParameters(SidParams);
      }
    }

  private:
    const Model::Ptr Tune;
    TimedState State;
    const SidEngine::Ptr Engine;
    SidParameters SidParams;
  };

  class Holder : public Module::Holder
  {
  public:
    Holder(Model::Ptr tune, Parameters::Accessor::Ptr props)
      : Tune(std::move(tune))
      , Properties(std::move(props))
    {}

    Information GetModuleInformation() const override
    {
      return CreateTimedInfo(Tune->GetDuration());
    }

    Parameters::Accessor::Ptr GetModuleProperties() const override
    {
      return Properties;
    }

    Renderer::Ptr CreateRenderer(uint_t samplerate, Parameters::Accessor::Ptr params) const override
    {
      return MakePtr<Renderer>(Tune, samplerate, std::move(params));
    }

  private:
    const Model::Ptr Tune;
    const Parameters::Accessor::Ptr Properties;
  };

  class Factory : public MultitrackFactory
  {
  public:
    Holder::Ptr CreateModule(Parameters::Accessor::Ptr params, const Formats::Multitrack::Container& container,
                             Parameters::Container::Ptr properties) const override
    {
      try
      {
        auto tune = MakePtr<Model>(container, container.StartTrackIndex());

        const auto& tuneInfo = *tune->getInfo();
        Require(container.TracksCount() == tuneInfo.songs());

        PropertiesHelper props(*properties);
        switch (tuneInfo.numberOfInfoStrings())
        {
        default:
        case 3:
          // copyright/publisher really
          props.SetComment(Strings::SanitizeMultiline(tuneInfo.infoString(2)));
          [[fallthrough]];
        case 2:
          props.SetAuthor(Strings::Sanitize(tuneInfo.infoString(1)));
          [[fallthrough]];
        case 1:
          props.SetTitle(Strings::Sanitize(tuneInfo.infoString(0)));
          [[fallthrough]];
        case 0:
          break;
        }

        props.SetPlatform(Platforms::COMMODORE_64);
        props.SetChannels({"Voice 1"s, "Voice 2"s, "Voice 3"s}, tuneInfo.sidChips());
        props.SetSupportedParameters(SidParameters::ALL);

        tune->FillDuration(*params);
        return MakePtr<Holder>(std::move(tune), std::move(properties));
      }
      catch (const std::exception&)
      {
        return {};
      }
    }
  };

  MultitrackFactory::Ptr CreateFactory()
  {
    return MakePtr<Factory>();
  }
}  // namespace Module::Sid
