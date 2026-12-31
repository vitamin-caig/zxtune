/**
 *
 * @file
 *
 * @brief  ASAP-based formats support implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/players/external/asap.h"

#include "module/players/duration.h"
#include "module/players/platforms.h"
#include "module/players/properties_helper.h"
#include "module/players/streaming.h"

#include "binary/dump.h"
#include "binary/input_stream.h"
#include "core/parameters.h"
#include "debug/log.h"
#include "formats/multitrack/container.h"
#include "math/numeric.h"
#include "module/attributes.h"
#include "module/holder.h"
#include "module/renderer.h"
#include "parameters/tracking_helper.h"
#include "sound/resampler.h"
#include "strings/optimize.h"
#include "tools/xrange.h"

#include "byteorder.h"
#include "contract.h"
#include "error.h"
#include "make_ptr.h"

#include "3rdparty/asap/asap.h"

namespace Module::ASAP
{
  const Debug::Stream Dbg("Module::ASAP");

  using TimeUnit = Time::Millisecond;

  class AsapTune
  {
  public:
    using Ptr = std::shared_ptr<AsapTune>;

    AsapTune(StringView id, Binary::View data, int track)
      : Module(::ASAP_New())
      , Filename("dummy."s.append(id))
      , Data(data.As<uint8_t>(), data.As<uint8_t>() + data.Size())
      , Track(track)
    {
      Load();
      Start();  // required for subsequential calls
      Info = ::ASAP_GetInfo(Module);
      Duration = ::ASAPInfo_GetDuration(Info, Track);
      Channels = ::ASAPInfo_GetChannels(Info);
      Dbg("Track {}, {} channels", Track, Channels);
      Require(Channels == 1 || Channels == 2);
    }

    // The same track with own playback state
    AsapTune(const AsapTune& rh)
      : Module(::ASAP_New())
      , Filename(rh.Filename)
      , Data(rh.Data.data(), rh.Data.data() + rh.Data.size())
      , Track(rh.Track)
      , Channels(rh.Channels)
      , Duration(rh.Duration)
    {
      Reset();
      Info = ::ASAP_GetInfo(Module);
    }

    ~AsapTune()
    {
      ::ASAP_Delete(Module);
    }

    int GetSongsCount() const
    {
      return ::ASAPInfo_GetSongs(Info);
    }

    void FillDuration(const Parameters::Accessor& params)
    {
      if (Duration <= 0)
      {
        Duration = GetDefaultDuration(params).CastTo<TimeUnit>().Get();
      }
    }

    Time::Duration<TimeUnit> GetDuration() const
    {
      return Time::Duration<TimeUnit>{static_cast<unsigned>(Duration)};
    }

    void GetProperties(Binary::View data, PropertiesHelper& props) const
    {
      const auto title = Strings::OptimizeAscii(::ASAPInfo_GetTitle(Info));
      const auto author = Strings::OptimizeAscii(::ASAPInfo_GetAuthor(Info));
      const auto date = Strings::OptimizeAscii(::ASAPInfo_GetDate(Info));

      props.SetTitle(title);
      props.SetAuthor(author);
      props.SetDate(date);
      props.SetStrings(GetInstruments(data));
      props.SetChannels(GetChannels());
    }

    void Reset()
    {
      // Memory is changed by player, some tunes can't be restarted without reloading
      Load();
      Start();
    }

    Sound::Chunk Render(uint_t samples)
    {
      static_assert(Sound::Sample::BITS == 16, "Incompatible sound bits count");
      static_assert(Sound::Sample::CHANNELS == 2, "Incompatible sound channels count");
      Sound::Chunk result(samples);
      const auto fmt = isLE() ? ASAPSampleFormat_S16_L_E : ASAPSampleFormat_S16_B_E;
      auto* const stereo = result.data();
      if (Channels == 2)
      {
        const auto bytes = static_cast<int>(samples * sizeof(*stereo));
        CheckError(bytes == ::ASAP_Generate(Module, safe_ptr_cast<unsigned char*>(stereo), bytes, fmt),
                   "ASAP_Generate");
      }
      else
      {
        auto* const mono = safe_ptr_cast<Sound::Sample::Type*>(stereo) + samples;
        const auto bytes = static_cast<int>(samples * sizeof(*mono));
        CheckError(bytes == ::ASAP_Generate(Module, safe_ptr_cast<unsigned char*>(mono), bytes, fmt), "ASAP_Generate");
        std::transform(mono, mono + samples, stereo, [](Sound::Sample::Type val) { return Sound::Sample(val, val); });
      }
      return result;
    }

    void Seek(Time::Instant<TimeUnit> request)
    {
      // Position in milliseconds is rounded, so compare samples
      const auto block = static_cast<int>(uint64_t(request.Get()) * ASAP_SAMPLE_RATE / request.PER_SECOND);
      if (block < ::ASAP_GetBlocksPlayed(Module))
      {
        Reset();
        ::ASAP_MutePokeyChannels(Module, MuteMask);
      }
      // ASAP_SeekSample ignores already played part of the frame while seeking forward
      while (const auto toSkip = block - ::ASAP_GetBlocksPlayed(Module))
      {
        Render(std::min(toSkip, ASAP_SAMPLE_RATE));
      }
    }

    void MuteChannels(int mask)
    {
      MuteMask = mask;
      ::ASAP_MutePokeyChannels(Module, mask);
    }

  private:
    void Load()
    {
      CheckError(::ASAP_Load(Module, Filename.c_str(), Data.data(), static_cast<int>(Data.size())), "ASAP_Load");
    }

    void Start()
    {
      CheckError(::ASAP_PlaySong(Module, Track, -1), "ASAP_PlaySong");
    }

    Strings::Array GetInstruments(Binary::View data) const
    {
      Strings::Array instruments;
      if (const auto offset = ::ASAPInfo_GetInstrumentNamesOffset(Info, data.As<unsigned char>(), data.Size());
          offset != -1)
      {
        Binary::DataInputStream stream(data.SubView(offset));
        uint_t count = 0;
        while (const auto rest = stream.GetRestSize())
        {
          const auto ins = stream.ReadCString(rest);
          instruments.emplace_back(Strings::OptimizeAscii(ins));
          if (!instruments.back().empty())
          {
            count = instruments.size();
          }
        }
        instruments.resize(count);
      }
      return instruments;
    }

    Strings::Array GetChannels() const
    {
      constexpr auto CHANNELS_PER_CHIP = 4;
      const auto chipsCount = ::ASAPInfo_GetChannels(Info);
      Strings::Array channels;
      channels.reserve(chipsCount * CHANNELS_PER_CHIP);
      for (auto chip : xrange(chipsCount))
      {
        for (auto chan : xrange(CHANNELS_PER_CHIP))
        {
          // As in RasterMusicTracker
          const auto pfx = chipsCount == 1 ? "C"sv : (chip == 0 ? "L"sv : "R"sv);
          channels.emplace_back(pfx + std::to_string(chan + 1));
        }
      }
      return channels;
    }

    static void CheckError(bool ok, const char* msg)
    {
      if (!ok)
      {
        throw Error(THIS_LINE, msg);
      }
    }

  private:
    struct ASAP* const Module;
    const struct ASAPInfo* Info = nullptr;
    const String Filename;
    const Binary::Dump Data;
    const int Track;
    int Channels = 0;
    int Duration = 0;
    int MuteMask = 0;
  };

  const auto FRAME_DURATION = Time::Milliseconds(100);

  uint_t GetSamples(Time::Microseconds period)
  {
    return period.Get() * ASAP_SAMPLE_RATE / period.PER_SECOND;
  }

  class Renderer : public Module::Renderer
  {
  public:
    Renderer(AsapTune::Ptr tune, Sound::Converter::Ptr target, Parameters::Accessor::Ptr params)
      : Tune(std::move(tune))
      , State(Tune->GetDuration())
      , Target(std::move(target))
      , Params(std::move(params))
    {}

    Module::State GetState() const override
    {
      return State.Get();
    }

    Sound::Chunk Render() override
    {
      ApplyParameters();
      const auto avail = State.ConsumeUpTo(FRAME_DURATION);
      return Target->Apply(Tune->Render(GetSamples(avail)));
    }

    void Reset() override
    {
      try
      {
        Params.Reset();
        State.Reset();
        Tune->Reset();
      }
      catch (const std::exception& e)
      {
        Dbg(e.what());
      }
    }

    void SetPosition(Time::AtMillisecond request) override
    {
      State.Seek(request);
      try
      {
        Tune->Seek(State.At());
      }
      catch (const std::exception& e)
      {
        Dbg(e.what());
      }
    }

  private:
    void ApplyParameters()
    {
      if (Params.IsChanged())
      {
        using namespace Parameters::ZXTune::Core;
        const auto mask = Params.Get<ChannelsMask>();
        Tune->MuteChannels(mask);
      }
    }

  private:
    const AsapTune::Ptr Tune;
    TimedState State;
    const Sound::Converter::Ptr Target;
    Parameters::TrackingHelper<Parameters::Accessor> Params;
  };

  class Holder : public Module::Holder
  {
  public:
    Holder(AsapTune::Ptr tune, Parameters::Accessor::Ptr props)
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
      try
      {
        return MakePtr<Renderer>(MakePtr<AsapTune>(*Tune), Sound::CreateResampler(ASAP_SAMPLE_RATE, samplerate),
                                 std::move(params));
      }
      catch (const std::exception& e)
      {
        throw Error(THIS_LINE, e.what());
      }
    }

  private:
    const AsapTune::Ptr Tune;
    const Parameters::Accessor::Ptr Properties;
  };

  class MultitrackFactory : public Module::MultitrackFactory
  {
  public:
    explicit MultitrackFactory(StringView id)
      : Id(id)
    {}

    Holder::Ptr CreateModule(Parameters::Accessor::Ptr params, const Formats::Multitrack::Container& container,
                             Parameters::Container::Ptr properties) const override
    {
      try
      {
        auto tune = MakePtr<AsapTune>(Id, container, container.StartTrackIndex());

        PropertiesHelper props(*properties);
        props.SetPlatform(Platforms::ATARI);
        tune->GetProperties(container, props);

        tune->FillDuration(*params);
        return MakePtr<Holder>(std::move(tune), std::move(properties));
      }
      catch (const std::exception& e)
      {
        Dbg("Failed to create {}: {}", Id, e.what());
      }
      catch (const Error& e)
      {
        Dbg("Failed to create {}: {}", Id, e.ToString());
      }
      return {};
    }

  private:
    const String Id;
  };

  class Factory : public Module::ExternalParsingFactory
  {
  public:
    explicit Factory(StringView id)
      : Id(id)
    {}

    Holder::Ptr CreateModule(Parameters::Accessor::Ptr params, const Formats::Chiptune::Container& container,
                             Parameters::Container::Ptr properties) const override
    {
      try
      {
        auto tune = MakePtr<AsapTune>(Id, container, 0);

        Require(tune->GetSongsCount() == 1);

        PropertiesHelper props(*properties);
        props.SetPlatform(Platforms::ATARI);
        tune->GetProperties(container, props);

        tune->FillDuration(*params);
        return MakePtr<Holder>(std::move(tune), std::move(properties));
      }
      catch (const std::exception& e)
      {
        Dbg("Failed to create {}: {}", Id, e.what());
      }
      catch (const Error& e)
      {
        Dbg("Failed to create {}: {}", Id, e.ToString());
      }
      return {};
    }

  private:
    const String Id;
  };

  MultitrackFactory::Ptr CreateMultitrackFactory(StringView id)
  {
    return MakePtr<MultitrackFactory>(id);
  }

  ExternalParsingFactory::Ptr CreateFactory(StringView id)
  {
    return MakePtr<Factory>(id);
  }
}  // namespace Module::ASAP
