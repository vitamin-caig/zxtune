/**
 *
 * @file
 *
 * @brief  ProDigiTracker chiptune factory implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "formats/chiptune/digital/prodigitracker.h"

#include "devices/dac/sample_factories.h"
#include "module/players/dac/all.h"
#include "module/players/dac/dac_properties_helper.h"
#include "module/players/dac/dac_simple.h"
#include "module/players/generic_presentation.h"
#include "module/players/properties_meta.h"
#include "module/players/simple_orderlist.h"
#include "module/players/track_builder.h"
#include "module/players/tracking.h"

#include "binary/container.h"
#include "parameters/container.h"

#include "make_ptr.h"

#include <array>

namespace Module::ProDigiTracker
{
  const uint_t CHANNELS_COUNT = 4;

  const uint_t Z80_FREQ = 3500000;
  const uint_t TICKS_PER_CYCLE = 374;
  const uint_t C_1_STEP = 46;
  const uint_t SAMPLES_FREQ = Z80_FREQ * C_1_STEP / TICKS_PER_CYCLE / 256;

  using Formats::Chiptune::ProDigiTracker::Ornament;

  class ModuleData : public DAC::SimpleModuleData
  {
  public:
    using Ptr = std::shared_ptr<const ModuleData>;
    using RWPtr = std::shared_ptr<ModuleData>;

    ModuleData()
      : DAC::SimpleModuleData(CHANNELS_COUNT)
    {}

    SparsedObjectsStorage<Ornament> Ornaments;
  };

  class DataChannelBuilder : public TrackChannelBuilder<Formats::Chiptune::ProDigiTracker::ChannelBuilder>
  {
  public:
  };

  using LineBuilder = TrackLineBuilder<Formats::Chiptune::ProDigiTracker::ChannelBuilder, DataChannelBuilder>;
  using PatternsBuilder = TrackPatternsBuilder<Formats::Chiptune::ProDigiTracker::ChannelBuilder, DataChannelBuilder>;

  class DataBuilder : public TrackDataBuilder<Formats::Chiptune::ProDigiTracker::Builder, ModuleData, PatternsBuilder>
  {
  public:
    explicit DataBuilder(DAC::PropertiesHelper& props)
      : TrackDataBuilder(props)
      , Properties(props)
    {
      Properties.SetSamplesFrequency(SAMPLES_FREQ);
    }

    void SetInitialTempo(uint_t tempo) override
    {
      Data->InitialTempo = tempo;
    }

    void SetSample(uint_t index, std::size_t loop, Binary::View sample) override
    {
      Data->Samples.Add(index, Devices::DAC::CreateU8Sample(sample, loop));
    }

    void SetOrnament(uint_t index, Ornament ornament) override
    {
      Data->Ornaments.Add(index, std::move(ornament));
    }

    void SetPositions(Formats::Chiptune::ProDigiTracker::Positions positions) override
    {
      Data->Order = MakePtr<SimpleOrderList>(positions.Loop, std::move(positions.Lines));
    }

  private:
    DAC::PropertiesHelper& Properties;
  };

  struct OrnamentState
  {
    OrnamentState() = default;
    const Ornament* Object = nullptr;
    std::size_t Position = 0;

    int_t GetOffset() const
    {
      return Object ? Object->GetLine(Position) : 0;
    }

    void Update()
    {
      if (Object && Position++ >= Object->GetSize())
      {
        Position = Object->GetLoop();
      }
    }
  };

  class DataRenderer
  {
  public:
    explicit DataRenderer(const ModuleData& data)
      : Data(data)
    {
      Reset();
    }

    void Reset()
    {
      std::fill(Ornaments.begin(), Ornaments.end(), OrnamentState());
    }

    void SynthesizeData(const TrackState& state, DAC::TrackBuilder& track)
    {
      SynthesizeChannelsData(track);
      if (0 == state.Quirk)
      {
        GetNewLineState(state, track);
      }
    }

  private:
    void SynthesizeChannelsData(DAC::TrackBuilder& track)
    {
      for (uint_t chan = 0; chan != CHANNELS_COUNT; ++chan)
      {
        auto& ornament = Ornaments[chan];
        ornament.Update();
        auto builder = track.GetChannel(chan);
        builder.SetNoteSlide(ornament.GetOffset());
      }
    }

    void GetNewLineState(const TrackState& state, DAC::TrackBuilder& track)
    {
      if (const auto* const line = Data.GetLine(state))
      {
        line->ForEachChannel(
            [&](auto chan, const auto& src) { GetNewChannelState(src, Ornaments[chan], track.GetChannel(chan)); });
      }
    }

    void GetNewChannelState(const Cell& src, OrnamentState& ornamentState, DAC::ChannelDataBuilder builder)
    {
      if (const bool* enabled = src.GetEnabled())
      {
        builder.SetEnabled(*enabled);
        if (!*enabled)
        {
          builder.SetPosInSample(0);
        }
      }

      if (const uint_t* note = src.GetNote())
      {
        if (const uint_t* ornament = src.GetOrnament())
        {
          ornamentState.Object = &Data.Ornaments.Get(*ornament);
          ornamentState.Position = 0;
          builder.SetNoteSlide(ornamentState.GetOffset());
        }
        if (const uint_t* sample = src.GetSample())
        {
          builder.SetSampleNum(*sample);
        }
        builder.SetNote(*note);
        builder.SetPosInSample(0);
      }
    }

  private:
    const ModuleData& Data;
    std::array<OrnamentState, CHANNELS_COUNT> Ornaments;
  };

  namespace Presentation
  {
    using Delimiter = Module::Presentation::Delimiter;
    using Layout = Module::Presentation::Layout<'0'>;

    using Key = Module::Presentation::NoteAndOctave;

    // ccnnnnnn sssspppp: note(3) + marker(1) + sample(1) + parameter(1)
    struct Field
    {
      Delimiter Separator;
      Key Note;
      char Marker = ' ';
      Layout::Hex<1> Sample;
      Layout::Hex<1> Param;
    };

    struct Row
    {
      Layout::Hex<2> Index;
      Field Fields[CHANNELS_COUNT];
    };

    void FillCell(const Cell& cell, Field& txt)
    {
      if (const auto* note = cell.GetNote())
      {
        txt.Note.Set(*note);
        if (const auto* sample = cell.GetSample())
        {
          txt.Sample = *sample;
        }
        if (const auto* ornament = cell.GetOrnament(); ornament && *ornament)
        {
          txt.Marker = 'o';
          txt.Param = *ornament;
        }
      }
      else if (const auto* enabled = cell.GetEnabled(); enabled && !*enabled)
      {
        txt.Marker = 'b';
        txt.Param = 0x0e;
      }
      for (const auto& cmd : cell.GetCommands())
      {
        if (cmd.Type == TEMPO_COMMAND)
        {
          txt.Marker = 's';
          txt.Param = cmd.Param1;
          return;
        }
      }
    }

    void FillLine(const Line& line, Row& row)
    {
      for (uint_t chan = 0; chan != CHANNELS_COUNT; ++chan)
      {
        if (const auto* cell = line.GetChannel(chan))
        {
          FillCell(*cell, row.Fields[chan]);
        }
      }
    }

    String ForPattern(const Pattern& pattern, uint_t /*channels*/)
    {
      String result;
      const auto lines = pattern.GetSize();
      result.reserve(lines * (sizeof(Row) + 1));
      for (uint_t idx = 0; idx != lines; ++idx)
      {
        auto& dst = Module::Presentation::AppendLine<Row>(result);
        dst.Index = idx;
        if (const auto* line = pattern.GetLine(idx))
        {
          FillLine(*line, dst);
        }
      }
      return result;
    }
  }  // namespace Presentation
}  // namespace Module::ProDigiTracker

namespace Module::DAC
{
  ChiptuneResult CreateProDigiTrackerChiptune(const Binary::Container& rawData, PropertiesHelper& props)
  {
    props.SetChannels(ProDigiTracker::CHANNELS_COUNT);
    ProDigiTracker::DataBuilder dataBuilder(props);
    if (auto container = Formats::Chiptune::ProDigiTracker::Parse(rawData, dataBuilder))
    {
      return {CreateTrackingChiptune<ProDigiTracker::DataRenderer>(dataBuilder.CaptureResult(),
                                                                   &ProDigiTracker::Presentation::ForPattern),
              std::move(container)};
    }
    return {};
  }
}  // namespace Module::DAC
