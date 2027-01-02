/**
 *
 * @file
 *
 * @brief  libopenmpt-based formats support implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/players/external/openmpt.h"

#include "formats/chiptune/common/container.h"
#include "module/players/generic_presentation.h"
#include "module/players/properties_helper.h"

#include "binary/container_base.h"
#include "binary/format_factories.h"
#include "core/parameters.h"
#include "debug/log.h"
#include "formats/chiptune/container.h"
#include "formats/multitrack/container.h"
#include "math/numeric.h"
#include "module/holder.h"
#include "module/renderer.h"
#include "module/track_presentation.h"
#include "parameters/identifiers_set.h"
#include "parameters/tracking_helper.h"
#include "sound/render_params.h"
#include "strings/format.h"
#include "strings/sanitize.h"
#include "strings/split.h"
#include "time/duration.h"
#include "tools/xrange.h"

#include "contract.h"
#include "make_ptr.h"
#include "string_view.h"

#include "3rdparty/openmpt/libopenmpt/libopenmpt_ext.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <map>
#include <memory>
#include <mutex>
#include <shared_mutex>
#include <utility>
#include <vector>

namespace Module::MPT
{
  const Debug::Stream Dbg("Module::MPT");

  using ModulePtr = std::shared_ptr<openmpt::module_ext>;

  Time::Milliseconds ToDuration(double seconds)
  {
    return Time::Milliseconds{static_cast<uint_t>(seconds * Time::Milliseconds::PER_SECOND)};
  }

  struct LoopInfo
  {
    double Duration = 0.0;
    double Start = 0.0;
    std::int32_t Position = 0;
    std::int32_t Row = 0;
    bool HasEndBoundary = false;
  };

  LoopInfo GetLoopInfo(const openmpt::module_ext& mod)
  {
    LoopInfo result;
    result.Duration = mod.get_duration_seconds();
    const auto startOrder = std::max<std::int32_t>(mod.get_current_order(), 0);
    const auto startRow = std::max<std::int32_t>(mod.get_current_row(), 0);
    result.Position = startOrder;
    result.Row = startRow;

    const auto subsong = mod.get_selected_subsong();
    if (subsong >= 0)
    {
      const auto restartOrder = mod.get_restart_order(subsong);
      const auto restartRow = mod.get_restart_row(subsong);
      if (restartOrder >= startOrder && restartRow >= 0)
      {
        const auto startTime = startOrder || startRow ? mod.get_time_at_position(startOrder, startRow) : 0.0;
        const auto restartTime = mod.get_time_at_position(restartOrder, restartRow);
        if (startTime >= 0.0 && restartTime >= startTime)
        {
          if (restartTime < startTime + result.Duration)
          {
            result.Position = restartOrder;
            result.Row = restartRow;
            result.Start = restartTime - startTime;
          }
          else
          {
            // Restart metadata points to the next subsong
            result.HasEndBoundary = true;
          }
        }
      }
    }
    return result;
  }

  Information MakeInformation(const openmpt::module_ext& mod, const LoopInfo& loop)
  {
    TrackLayout track = {.ChannelsCount = static_cast<uint_t>(mod.get_num_channels()),
                         .PositionsCount = static_cast<uint_t>(mod.get_num_orders()),
                         .LoopPosition = static_cast<uint_t>(loop.Position)};
    return {.Duration = ToDuration(loop.Duration),
            .LoopDuration = ToDuration(loop.Duration > loop.Start ? loop.Duration - loop.Start : 0.0),
            .Track = std::move(track)};
  }

  class OpenMptParameters
  {
  public:
    inline static const Parameters::IdentifiersSet ALL{Parameters::ZXTune::Core::DAC::Interpolation::Key};

    explicit OpenMptParameters(Parameters::Accessor::Ptr params)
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

    int Interpolation() const
    {
      using namespace Parameters::ZXTune::Core;
      // cubic interpolation vs windowed sinc with 8 taps
      return Params.Get<DAC::Interpolation>() ? 8 : 3;
    }

    Module::LoopParameters GetLoopParameters() const
    {
      return Sound::GetLoopParameters(*Params);
    }

    auto ChannelsMask() const
    {
      return Params.Get<Parameters::ZXTune::Core::ChannelsMask>();
    }

  private:
    Parameters::TrackingHelper<Parameters::Accessor> Params;
  };

  class TrackState
  {
  public:
    explicit TrackState(openmpt::module_ext& track)
      : Track(track)
      , Loop(GetLoopInfo(track))
    {
      Reset();
    }

    Time::AtMillisecond At() const
    {
      return Time::AtMillisecond() + ToDuration(std::min(Loop.Duration, Current.Time));
    }

    Module::State Get() const
    {
      return {.At = At(),
              .LoopCount = LoopsDone,
              .Track = {{.Position = Current.Position,
                         .Pattern = static_cast<uint_t>(Track.get_current_pattern()),
                         .Line = static_cast<uint_t>(Track.get_current_row()),
                         .Tempo = static_cast<uint_t>(Track.get_current_tempo()),
                         .Channels = static_cast<uint_t>(Track.get_current_playing_channels())}}};
    }

    void Update()
    {
      Current.Position = static_cast<uint_t>(Track.get_current_order());
      Current.Time = Track.get_position_seconds() - TimeOffset;
    }

    bool HasPosition() const
    {
      return Current.Time > 0.0;
    }

    double Duration() const
    {
      return Loop.Duration;
    }

    uint_t GetLoopCount() const
    {
      return LoopsDone;
    }

    double GetLoopStart() const
    {
      return Loop.Start;
    }

    bool HasEndBoundary() const
    {
      return Loop.HasEndBoundary;
    }

    double GetCurrentTime() const
    {
      return Current.Time;
    }

    void Reset()
    {
      TimeOffset = 0.0;
      LoopsDone = 0;
      Update();
    }

    void RewindToLoop()
    {
      Track.set_position_order_row(Loop.Position, Loop.Row);
      TimeOffset = Track.get_position_seconds() - Loop.Start;
    }

    void ForcedLoop()
    {
      ++LoopsDone;
      Update();
      Dbg("Forced loop, {} total", LoopsDone);
    }

  private:
    openmpt::module_ext& Track;
    const LoopInfo Loop;
    double TimeOffset = 0.0;
    uint_t LoopsDone = 0;

    struct PositionIndex
    {
      uint_t Position = 0;
      double Time;
    };
    PositionIndex Current = {};
  };

  class Renderer : public Module::Renderer
  {
  public:
    Renderer(ModulePtr track, uint_t samplerate, Parameters::Accessor::Ptr params)
      : Track(std::move(track))
      , InteractiveTrack(*static_cast<openmpt::ext::interactive*>(Track->get_interface(openmpt::ext::interactive_id)))
      , State(*Track)
      , Params(std::move(params))
      , SoundFreq(samplerate)
    {
      SetPosition({});
    }

    Module::State GetState() const override
    {
      const std::shared_lock lock(Mutex);
      return State.Get();
    }

    Sound::Chunk Render() override
    {
      static_assert(Sound::Sample::CHANNELS == 2, "Incompatible sound channels count");
      static_assert(Sound::Sample::BITS == 16, "Incompatible sound bits count");
      static_assert(Sound::Sample::MID == 0, "Incompatible sound sample type");
      static_assert(sizeof(Sound::Sample) == 4, "Incompatible sound sample size");

      const std::unique_lock lock(Mutex);
      if (Finished)
      {
        return {};
      }
      ApplyParameters();
      if (State.GetLoopCount() && !Loop(State.GetLoopCount()))
      {
        Pending.clear();
        Finished = true;
        return {};
      }
      const auto samples = SoundFreq / 10;  // TODO
      // Rely on native song end unless metadata says the subsong ends elsewhere
      const auto totalFrames = State.HasEndBoundary()
                                   ? static_cast<uint64_t>(std::llround(State.Duration() * SoundFreq))
                                   : std::numeric_limits<uint64_t>::max();
      Sound::Chunk chunk(samples);
      std::size_t restarts = 0;
      const auto handleBoundary = [this] {
        Pending.clear();
        if (Loop(State.GetLoopCount() + 1))
        {
          Rewind();
          State.ForcedLoop();
        }
        else
        {
          Finished = true;
          State.ForcedLoop();
        }
      };
      for (;;)
      {
        State.Update();
        const auto pendingSize = Pending.size();
        const auto currentFrames = static_cast<uint64_t>(std::llround(State.GetCurrentTime() * SoundFreq));
        if (currentFrames >= totalFrames)
        {
          if (pendingSize)
          {
            chunk.resize(pendingSize);
            std::copy(Pending.begin(), Pending.end(), chunk.begin());
            handleBoundary();
            return chunk;
          }
          if (!State.HasPosition() || restarts)
          {
            Pending.clear();
            Finished = restarts != 0;
            return {};
          }
          ++restarts;
          if (!Loop(State.GetLoopCount() + 1))
          {
            Pending.clear();
            Finished = true;
            State.ForcedLoop();
            return {};
          }
          Rewind();
          State.ForcedLoop();
          continue;
        }
        const auto remaining = totalFrames - currentFrames;
        const auto toRead = static_cast<uint_t>(std::min<uint64_t>(samples - pendingSize, remaining));
        if (!toRead)
        {
          chunk.resize(pendingSize);
          std::copy(Pending.begin(), Pending.end(), chunk.begin());
          handleBoundary();
          return chunk;
        }
        std::copy(Pending.begin(), Pending.end(), chunk.begin());
        Pending.clear();
        const auto done =
            Track->read_interleaved_stereo(SoundFreq, toRead, safe_ptr_cast<int16_t*>(chunk.data() + pendingSize));
        State.Update();
        chunk.resize(pendingSize + done);
        if (done < toRead)
        {
          handleBoundary();
          if (!Finished && chunk.empty())
          {
            chunk.resize(samples);
            continue;
          }
          return chunk;
        }
        const auto framesAfter = static_cast<uint64_t>(std::llround(State.GetCurrentTime() * SoundFreq));
        if (toRead < samples - pendingSize || framesAfter >= totalFrames)
        {
          handleBoundary();
          return chunk;
        }
        Sound::Chunk probe(1);
        if (!Track->read_interleaved_stereo(SoundFreq, 1, safe_ptr_cast<int16_t*>(probe.data())))
        {
          handleBoundary();
          return chunk;
        }
        Pending = std::move(probe);
        return chunk;
      }
    }

    void Reset() override
    {
      const std::unique_lock lock(Mutex);
      Params.Reset();
      Seek({});
    }

    void SetPosition(Time::AtMillisecond request) override
    {
      const std::unique_lock lock(Mutex);
      Seek(request);
    }

  private:
    void Rewind()
    {
      // Order/row seeking lands exactly on the restart row, but resets channel state
      // so echo/reverb tails are cut at loop boundaries
      State.RewindToLoop();
      // libopenmpt latches the song-end flag until a read observes it; discard
      // at most one frame and restore the exact restart position
      std::int16_t dummy[2] = {};
      Track->read_interleaved_stereo(SoundFreq, 1, dummy);
      State.RewindToLoop();
    }

    void Seek(Time::AtMillisecond request)
    {
      Pending.clear();
      Finished = false;
      ApplyParameters();
      const auto pos = std::min(double(request.Get()) / request.PER_SECOND, State.Duration());
      Track->set_position_seconds(pos);
      State.Reset();
      if (!(pos < State.Duration()) && Loop(1))
      {
        Rewind();
        State.ForcedLoop();
      }
    }

    void ApplyParameters()
    {
      if (!Params.IsChanged())
      {
        return;
      }
      Loop = Params.GetLoopParameters();
      Track->set_render_param(openmpt::module::render_param::RENDER_INTERPOLATIONFILTER_LENGTH, Params.Interpolation());
      ApplyMuting(Params.ChannelsMask());
    }

    void ApplyMuting(uint64_t newMask)
    {
      // The mask is 64-bit, so only the first 64 channels can be muted,
      // though OpenMPT supports up to MAX_BASECHANNELS (192) channels
      uint_t chan = 0;
      for (uint64_t diff = MuteMask ^ newMask; diff != 0; ++chan, diff >>= 1)
      {
        if (diff & 1)
        {
          InteractiveTrack.set_channel_mute_status(chan, newMask & (uint64_t{1} << chan));
        }
      }
      MuteMask = newMask;
    }

  private:
    const ModulePtr Track;
    openmpt::ext::interactive& InteractiveTrack;
    TrackState State;
    OpenMptParameters Params;
    const uint_t SoundFreq;
    mutable std::shared_mutex Mutex;
    uint64_t MuteMask = 0;
    LoopParameters Loop;
    Sound::Chunk Pending;
    bool Finished = false;
  };

  namespace Presentation
  {
    using Delimiter = Module::Presentation::Delimiter;
    using Layout = Module::Presentation::Layout<'.'>;

    constexpr std::size_t PATTERN_CELL_WIDTH = 13;  // "NNN IIvVV EFF"

    struct Channel
    {
      Delimiter Separator;
      Layout::Text<PATTERN_CELL_WIDTH> Value;
    };

    struct Line
    {
      Module::Presentation::Layout<'0'>::Hex<2> Index;
    };
  }  // namespace Presentation

  String MakePattern(const openmpt::module_ext& track, uint_t index)
  {
    const auto pattern = static_cast<std::int32_t>(index);
    const auto lines = track.get_pattern_num_rows(pattern);
    if (lines <= 0)
    {
      return {};
    }
    const auto channels = track.get_num_channels();
    String result;
    result.reserve(static_cast<std::size_t>(lines)
                   * (1 + sizeof(Presentation::Line) + std::size_t(channels) * sizeof(Presentation::Channel)));
    for (std::int32_t line = 0; line != lines; ++line)
    {
      auto& dst = Module::Presentation::AppendLine<Presentation::Line>(result);
      dst.Index = static_cast<uint_t>(line);
      for (std::int32_t channel = 0; channel != channels; ++channel)
      {
        auto& cell = Module::Presentation::AppendTo<Presentation::Channel>(result);
        cell.Value = track.format_pattern_row_channel(pattern, line, channel, Presentation::PATTERN_CELL_WIDTH, true);
      }
    }
    return result;
  }

  using Controls = std::map<std::string, std::string>;

  ModulePtr MakeModule(Binary::View data)
  {
    Controls controls;
    controls.emplace("play.at_end", "continue");
    // TODO: specify type filter
    return std::make_shared<openmpt::module_ext>(data.Start(), data.Size(), nullptr, controls);
  }

  ModulePtr MakeModule(Binary::View data, uint_t subsong)
  {
    auto module = MakeModule(data);
    module->select_subsong(subsong);
    module->set_repeat_count(0);
    return module;
  }

  ModulePtr MakePlaybackModule(Binary::View data, uint_t subsong, uint_t samplerate)
  {
    Controls controls;
    controls.emplace("play.at_end", "continue");
    // Defer subsong discovery until the playback rate is applied
    controls.emplace("load.skip_subsongs_init", "1");
    auto module = std::make_shared<openmpt::module_ext>(data.Start(), data.Size(), nullptr, controls);
    std::int16_t dummy[2] = {};
    module->read_interleaved_stereo(samplerate, 0, dummy);
    module->select_subsong(subsong);
    module->set_repeat_count(0);
    return module;
  }

  class Holder
    : public Module::Holder
    , public TrackPresentation
  {
  public:
    using Ptr = Module::Holder::Ptr;

    Holder(std::shared_ptr<const openmpt::module_ext> track, Binary::Container::Ptr data, uint_t subsong,
           Parameters::Accessor::Ptr props)
      : Track(std::move(track))
      , Loop(GetLoopInfo(*Track))
      , Data(std::move(data))
      , SubsongIndex(subsong)
      , Properties(std::move(props))
    {}

    Information GetModuleInformation() const override
    {
      return MakeInformation(*Track, Loop);
    }

    Parameters::Accessor::Ptr GetModuleProperties() const override
    {
      return Properties;
    }

    Renderer::Ptr CreateRenderer(uint_t samplerate, Parameters::Accessor::Ptr params) const override
    {
      return MakePtr<Renderer>(MakePlaybackModule(*Data, SubsongIndex, samplerate), samplerate, std::move(params));
    }

    String GetPattern(uint_t index) const override
    {
      return MakePattern(*Track, index);
    }

  private:
    const std::shared_ptr<const openmpt::module_ext> Track;
    const LoopInfo Loop;
    const Binary::Container::Ptr Data;
    const uint_t SubsongIndex;
    const Parameters::Accessor::Ptr Properties;
  };

  void FillMetadata(StringView type, uint_t subsong, openmpt::module_ext& module, PropertiesHelper& props)
  {
    const auto names = module.get_subsong_names();
    auto title = names.size() > 1 && static_cast<std::size_t>(subsong) < names.size()
                     ? Strings::Sanitize(names[subsong])
                     : String{};
    if (title.empty())
    {
      title = Strings::Sanitize(module.get_metadata("title"));
    }
    props.SetTitle(std::move(title));
    props.SetAuthor(Strings::Sanitize(module.get_metadata("artist")));
    const auto tracker = Strings::Sanitize(module.get_metadata("tracker"));
    if (!tracker.empty())
    {
      props.SetProgram(tracker);
    }
    else
    {
      props.SetProgram(Strings::Sanitize(module.get_metadata("type_long")));
    }
    props.SetDate(Strings::Sanitize(module.get_metadata("date")));
    props.SetComment(Strings::SanitizeMultiline(module.get_metadata("message_raw")));
    {
      const auto metadata = module.get_metadata("message_heuristic");
      if (const auto splitted = Strings::Split(metadata, "\r\n"sv); !splitted.empty())
      {
        std::vector<String> strings(splitted.size());
        std::transform(splitted.begin(), splitted.end(), strings.begin(), &Strings::SanitizeKeepPadding);
        props.SetStrings(strings);
      }
    }
    if (module.get_interface(openmpt::ext::interactive_id))
    {
      const auto chans = module.get_num_channels();
      auto names = module.get_channel_names();
      names.resize(chans);
      for (auto i : xrange(chans))
      {
        if (names[i].empty())
        {
          names[i] = Strings::Format("{} {}"sv, type, i + 1);
        }
      }
      props.SetChannels(names);
    }
  }

  const double MIN_DURATION = 0.1;
  const double MAX_DURATION = 4 * 3600;  // 4 hours

  class Multitrack : public MultitrackFactory
  {
  public:
    explicit Multitrack(StringView id)
      : Id(id)
    {}

    Holder::Ptr CreateModule(Parameters::Accessor::Ptr /*params*/, const Formats::Multitrack::Container& data,
                             Parameters::Container::Ptr properties) const override
    {
      try
      {
        const auto subsong = data.StartTrackIndex();
        auto track = MakeModule(data, subsong);
        if (!track->get_num_orders() || !Math::InRange(track->get_duration_seconds(), MIN_DURATION, MAX_DURATION))
        {
          return {};
        }
        PropertiesHelper props(*properties);
        FillMetadata(Id, subsong, *track, props);
        props.SetSupportedParameters(OpenMptParameters::ALL);
        return MakePtr<Holder>(std::move(track), data.GetSubcontainer(0, data.Size()), subsong, std::move(properties));
      }
      catch (const std::exception& e)
      {
        Dbg("Failed to create OpenMPT module: {}", e.what());
      }
      return {};
    }

  private:
    const String Id;
  };

  MultitrackFactory::Ptr CreateMultitrackFactory(StringView id)
  {
    return MakePtr<Multitrack>(id);
  }
}  // namespace Module::MPT

namespace Formats::Multitrack
{
  namespace MPT
  {
    class Container : public Binary::BaseContainer<Multitrack::Container, Chiptune::Container>
    {
    public:
      Container(const Binary::Container& data, uint_t totalTracks)
        : BaseContainer(Chiptune::CreateCalculatingCrcContainer(data))
        , TotalTracks(totalTracks)
      {}

      uint_t Checksum() const override
      {
        return Delegate->Checksum();
      }

      uint_t FixedChecksum() const override
      {
        return Delegate->FixedChecksum();
      }

      uint_t TracksCount() const override
      {
        return TotalTracks;
      }

      uint_t StartTrackIndex() const override
      {
        return 0;
      }

    private:
      const uint_t TotalTracks;
    };

    class Decoder : public Multitrack::Decoder
    {
    public:
      Decoder(StringView format, StringView description)
        : Format(Binary::CreateMatchOnlyFormat(format))
        , Description(description)
      {}

      StringView GetDescription() const override
      {
        return Description;
      }

      Binary::Format::Ptr GetFormat() const override
      {
        return Format;
      }

      bool Check(Binary::View rawData) const override
      {
        return Format->Match(rawData);
      }

      Multitrack::Container::Ptr Decode(const Binary::Container& rawData) const override
      {
        if (!Check(rawData))
        {
          return {};
        }
        try
        {
          const auto module = Module::MPT::MakeModule(rawData);
          const auto subsongs = static_cast<uint_t>(module->get_num_subsongs());
          if (subsongs > 0)
          {
            return MakePtr<Container>(rawData, subsongs);
          }
        }
        catch (const std::exception& e)
        {
          Module::MPT::Dbg("Failed to detect OpenMPT subsongs: {}", e.what());
        }
        return {};
      }

    private:
      const Binary::Format::Ptr Format;
      const StringView Description;
    };
  }  // namespace MPT

  Decoder::Ptr CreateMPTDecoder(StringView format, StringView description)
  {
    return MakePtr<MPT::Decoder>(format, description);
  }
}  // namespace Formats::Multitrack
