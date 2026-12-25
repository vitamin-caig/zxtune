/**
 *
 * @file
 *
 * @brief  SQTracker chiptune factory implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "formats/chiptune/aym/sqtracker.h"

#include "module/players/aym/all.h"
#include "module/players/aym/aym_base.h"
#include "module/players/aym/aym_base_track.h"
#include "module/players/aym/aym_chiptune.h"
#include "module/players/aym/aym_properties_helper.h"
#include "module/players/properties_meta.h"
#include "module/players/simple_orderlist.h"
#include "module/players/track_builder.h"

#include "binary/container.h"
#include "debug/log.h"
#include "parameters/container.h"

#include "make_ptr.h"

#include <array>
#include <functional>
#include <optional>
#include <unordered_map>
#include <unordered_set>

namespace Module::SQTracker
{
  const Debug::Stream Dbg("Core::SQTSupp");

  // Supported commands and their parameters
  enum CmdType
  {
    // value
    TEMPO_ADDON,
    // type, tone
    ENVELOPE,
    // glissade
    GLISS,
    // value
    ATTENUATION,
    // value
    GLOBAL_ATTENUATION,
    // value
    ATTENUATION_ADDON,
    // value
    GLOBAL_ATTENUATION_ADDON
  };

  using Formats::Chiptune::SQTracker::Sample;
  using Formats::Chiptune::SQTracker::Ornament;

  class PositionsSet
  {
  public:
    uint_t Add(const Formats::Chiptune::SQTracker::PositionEntry& pos)
    {
      const auto newIdx = static_cast<uint_t>(Storage.size());
      const HashedPosition hashedPos(pos);
      return Storage.insert(std::make_pair(hashedPos, newIdx)).first->second;
    }

  private:
    struct HashedPosition : Formats::Chiptune::SQTracker::PositionEntry
    {
      std::size_t Hash = 0;

      HashedPosition() = default;

      explicit HashedPosition(const Formats::Chiptune::SQTracker::PositionEntry& pos)
        : Formats::Chiptune::SQTracker::PositionEntry(pos)
      {
        HashCombine(Hash, pos.Tempo);
        for (const auto& chan : pos.Channels)
        {
          HashCombine(Hash, chan.Pattern, chan.Transposition, chan.Attenuation, chan.EnabledEffects);
        }
      }

      bool operator==(const HashedPosition& rh) const
      {
        return Tempo == rh.Tempo && Equal(Channels[0], rh.Channels[0]) && Equal(Channels[1], rh.Channels[1])
               && Equal(Channels[2], rh.Channels[2]);
      }

    private:
      template<typename T, typename... Rest>
      static void HashCombine(std::size_t& seed, T v, Rest... rest)
      {
        seed ^= std::hash<T>{}(v) + 0x9e3779b9 + (seed << 6) + (seed >> 2);
        (HashCombine(seed, rest), ...);
      }

      static bool Equal(const Formats::Chiptune::SQTracker::PositionEntry::Channel& lh,
                        const Formats::Chiptune::SQTracker::PositionEntry::Channel& rh)
      {
        return lh.Pattern == rh.Pattern && lh.Transposition == rh.Transposition && lh.Attenuation == rh.Attenuation
               && lh.EnabledEffects == rh.EnabledEffects;
      }
    };

    struct PositionHash
    {
      std::size_t operator()(const HashedPosition& pos) const
      {
        return pos.Hash;
      }
    };

  private:
    using StorageType = std::unordered_map<HashedPosition, uint_t, PositionHash>;
    StorageType Storage;
  };

  class DataChannelBuilder : public TrackChannelBuilder<Formats::Chiptune::SQTracker::ChannelBuilder>
  {
  public:
    void SetNote(uint_t note) override
    {
      GetCell().SetNote(note);
    }

    void SetSample(uint_t sample) override
    {
      auto& cell = GetCell();
      cell.SetEnabled(true);
      cell.SetSample(sample);
    }

    void SetTempoAddon(uint_t addon) override
    {
      GetCommands().Add(TEMPO_ADDON, addon);
    }

    void SetEnvelope(uint_t type, uint_t value) override
    {
      GetCommands().AddOrUpdate(ENVELOPE, type, value);
    }

    void SetGlissade(int_t val) override
    {
      GetCommands().AddOrUpdate(GLISS, 0, val);
    }

    void SetAttenuation(uint_t att) override
    {
      GetCommands().AddOrUpdate(ATTENUATION, att);
    }

    void SetAttenuationAddon(int_t add) override
    {
      GetCommands().AddOrUpdate(ATTENUATION_ADDON, 0, add);
    }

    void SetGlobalAttenuation(uint_t att) override
    {
      GetCommands().AddOrUpdate(GLOBAL_ATTENUATION, att);
    }

    void SetGlobalAttenuationAddon(int_t add) override
    {
      GetCommands().AddOrUpdate(GLOBAL_ATTENUATION_ADDON, 0, add);
    }
  };

  using LineBuilder = TrackLineBuilder<Formats::Chiptune::SQTracker::ChannelBuilder, DataChannelBuilder>;
  using PatternsBuilder = TrackPatternsBuilder<Formats::Chiptune::SQTracker::ChannelBuilder, DataChannelBuilder>;

  class ModuleData : public TrackModel
  {
  public:
    using Ptr = std::shared_ptr<const ModuleData>;
    using RWPtr = std::shared_ptr<ModuleData>;

    uint_t GetChannelsCount() const override
    {
      return AYM::TRACK_CHANNELS;
    }

    uint_t GetInitialTempo() const override
    {
      return 0;
    }

    const OrderList& GetOrder() const override
    {
      if (!FlatOrder)
      {
        FlatOrder = CreateFlatOrderlist();
      }
      return *FlatOrder;
    }

    const PatternsSet& GetPatterns() const override
    {
      if (!FlatPatterns)
      {
        FlatPatterns = CreateFlatPatterns(GetOrder());
        RawPatterns = {};
      }
      return *FlatPatterns;
    }

    Formats::Chiptune::SQTracker::Positions Positions;
    mutable std::optional<PatternsSet> RawPatterns;
    SparsedObjectsStorage<Sample> Samples;
    SparsedObjectsStorage<Ornament> Ornaments;

  private:
    OrderList::Ptr CreateFlatOrderlist() const
    {
      Dbg("Convert order list");
      PositionsSet uniqPositions;
      const std::size_t count = Positions.GetSize();
      std::vector<uint_t> newIndices(count);
      for (std::size_t pos = 0; pos != count; ++pos)
      {
        const uint_t newIdx = uniqPositions.Add(Positions.GetLine(pos));
        newIndices[pos] = newIdx;
        Dbg("Position[{}] -> {}", pos, newIdx);
      }
      return MakePtr<SimpleOrderList>(Positions.Loop, std::move(newIndices));
    }

    PatternsSet CreateFlatPatterns(const OrderList& order) const
    {
      Dbg("Convert patterns");
      PatternsBuilder builder;
      std::unordered_set<uint_t> donePatterns;
      for (uint_t pos = 0, lim = order.GetSize(); pos != lim; ++pos)
      {
        const uint_t patIdx = order.GetPatternIndex(pos);
        if (donePatterns.insert(patIdx).second)
        {
          const Formats::Chiptune::SQTracker::PositionEntry& patAttrs = Positions.GetLine(pos);
          Dbg("Pattern {}", patIdx);
          builder.SetPattern(patIdx);
          ConvertPattern(patAttrs, builder);
        }
      }
      return builder.CaptureResult();
    }

    class MultiLine
    {
    public:
      MultiLine(const Line* chanA, const Line* chanB, const Line* chanC)
      {
        Delegates[0] = chanA;
        Delegates[1] = chanB;
        Delegates[2] = chanC;
      }

      bool HasData() const
      {
        return Delegates[0] || Delegates[1] || Delegates[2];
      }

      const Line* GetSubline(uint_t chan) const
      {
        return Delegates[chan];
      }

    private:
      std::array<const Line*, AYM::TRACK_CHANNELS> Delegates;
    };

    class MultiPattern
    {
    public:
      MultiPattern(const PatternsSet& rawPats, const Formats::Chiptune::SQTracker::PositionEntry& attrs)
      {
        for (uint_t chan = 0; chan != Delegates.size(); ++chan)
        {
          Delegates[chan] = rawPats.Get(attrs.Channels[chan].Pattern);
        }
      }

      uint_t GetSize() const
      {
        return Delegates[2]->GetSize();
      }

      MultiLine GetLine(uint_t row) const
      {
        return {Delegates[0]->GetLine(row), Delegates[1]->GetLine(row), Delegates[2]->GetLine(row)};
      }

    private:
      std::array<const Pattern*, AYM::TRACK_CHANNELS> Delegates;
    };

    class MutablePatternHelper
    {
    public:
      explicit MutablePatternHelper(PatternsBuilder& pat)
        : Pattern(pat)
      {}

      void SetRow(uint_t row)
      {
        if (Row != row)
        {
          CurrentLine = nullptr;
          Row = row;
        }
      }

      MutableLine& GetLine()
      {
        if (!CurrentLine)
        {
          Pattern.StartLine(Row);
          CurrentLine = &Pattern.GetLine();
        }
        return *CurrentLine;
      }

      void SetTempo(uint_t tempo)
      {
        const uint_t realTempo = 0 != tempo ? tempo : 32;
        if (realTempo != Tempo)
        {
          GetLine().SetTempo(Tempo = realTempo);
        }
      }

      void SetTempoDelta(uint_t delta)
      {
        SetTempo((Tempo + delta) & 31);
      }

    private:
      PatternsBuilder& Pattern;
      uint_t Tempo = 0;
      uint_t Row = 0;
      MutableLine* CurrentLine = nullptr;
    };

    void ConvertPattern(const Formats::Chiptune::SQTracker::PositionEntry& patAttrs, PatternsBuilder& builder) const
    {
      const MultiPattern inPattern(*RawPatterns, patAttrs);
      const uint_t maxLines = inPattern.GetSize();
      Dbg(" subpatterns ({}, {}, {}), size={}", patAttrs.Channels[0].Pattern, patAttrs.Channels[1].Pattern,
          patAttrs.Channels[2].Pattern, maxLines);
      MutablePatternHelper outPattern(builder);
      uint_t tempo = patAttrs.Tempo;
      for (uint_t row = 0; row != maxLines; ++row)
      {
        outPattern.SetRow(row);
        const MultiLine inLine = inPattern.GetLine(row);
        if (inLine.HasData())
        {
          auto& outLine = outPattern.GetLine();
          ConvertLine(inLine, patAttrs, tempo, builder.GetCommandsPool(), outLine);
        }
        outPattern.SetTempo(tempo);
      }
      builder.Finish(maxLines);
    }

    static void ConvertLine(const MultiLine& inLine, const Formats::Chiptune::SQTracker::PositionEntry& patAttrs,
                            uint_t& tempo, MutableCommandsPool& commandsPool, MutableLine& outLine)
    {
      for (uint_t idx = 0; idx != patAttrs.Channels.size(); ++idx)
      {
        const uint_t chan = patAttrs.Channels.size() - idx - 1;
        if (const auto* const line = inLine.GetSubline(chan))
        {
          const bool enabledEffects = patAttrs.Channels[chan].EnabledEffects;
          if (const uint_t newTempo = enabledEffects ? line->GetTempo() : 0)
          {
            tempo = newTempo;
          }
          if (const auto* const inCell = line->GetChannel(0))
          {
            auto& outCell = outLine.AddChannel(chan);
            outCell.SetCommandsPool(&commandsPool);
            if (const uint_t tempoAddon = ConvertChannel(*inCell, enabledEffects, outCell))
            {
              tempo = (tempo + tempoAddon) & 31;
            }
          }
        }
      }
    }

    static uint_t ConvertChannel(const Cell& src, bool effectsEnabled, MutableCell& dst)
    {
      uint_t tempoAddon = 0;
      if (const bool* enabled = src.GetEnabled())
      {
        dst.SetEnabled(*enabled);
      }
      if (const uint_t* note = src.GetNote())
      {
        dst.SetNote(*note);
      }
      if (const uint_t* sample = src.GetSample())
      {
        dst.SetSample(*sample);
      }
      if (const uint_t* ornament = src.GetOrnament())
      {
        dst.SetOrnament(*ornament);
      }
      for (const auto& cmd : src.GetCommands())
      {
        switch (cmd.Type)
        {
        case TEMPO_ADDON:
          if (effectsEnabled)
          {
            tempoAddon += cmd.Param1;
          }
          break;
        case ATTENUATION:
        case GLOBAL_ATTENUATION:
        case ATTENUATION_ADDON:
        case GLOBAL_ATTENUATION_ADDON:
          if (!effectsEnabled)
          {
            break;
          }
          [[fallthrough]];
        default:
          dst.GetCommands().Add(static_cast<CmdType>(cmd.Type), cmd.Param1, cmd.Param2);
          break;
        }
      }
      return tempoAddon;
    }

  private:
    mutable OrderList::Ptr FlatOrder;
    mutable std::optional<PatternsSet> FlatPatterns;
  };

  class DataBuilder : public TrackDataBuilder<Formats::Chiptune::SQTracker::Builder, ModuleData, PatternsBuilder>
  {
  public:
    explicit DataBuilder(AYM::PropertiesHelper& props)
      : TrackDataBuilder(props)
      , Properties(props)
    {
      Properties.SetFrequencyTable(AYM::TABLE_SQTRACKER);
    }

    void SetSample(uint_t index, Formats::Chiptune::SQTracker::Sample sample) override
    {
      Data->Samples.Add(index, Sample(std::move(sample)));
    }

    void SetOrnament(uint_t index, Formats::Chiptune::SQTracker::Ornament ornament) override
    {
      Data->Ornaments.Add(index, Ornament(std::move(ornament)));
    }

    void SetPositions(Formats::Chiptune::SQTracker::Positions positions) override
    {
      Data->Positions = std::move(positions);
    }

    ModuleData::Ptr CaptureResult()
    {
      Data->RawPatterns = Patterns.CaptureResult();
      return std::move(Data);
    }

  private:
    AYM::PropertiesHelper& Properties;
    std::vector<Formats::Chiptune::SQTracker::PositionEntry> Positions;
  };

  struct ChannelState
  {
    ChannelState() = default;
    uint_t Note = 0;
    uint_t Attenuation = 0;
    int_t Transposition = 0;
    // ornament presence means enabled channel
    const Sample* CurSample = nullptr;
    uint_t SampleTick = 0;
    uint_t SamplePos = 0;
    const Ornament* CurOrnament = nullptr;
    uint_t OrnamentTick = 0;
    uint_t OrnamentPos = 0;
    bool Envelope = false;
    int_t Sliding = 0;
    int_t Glissade = 0;

    void AddAttenuation(int_t delta)
    {
      Attenuation = (Attenuation + delta) & 15;
    }
  };

  class DataRenderer
  {
  public:
    explicit DataRenderer(const ModuleData& data)
      : Data(data)
    {}

    void Reset()
    {
      std::fill(PlayerState.begin(), PlayerState.end(), ChannelState());
    }

    void SynthesizeData(const TrackState& state, AYM::TrackBuilder& track)
    {
      if (0 == state.Quirk)
      {
        if (0 == state.Line)
        {
          StartNewPattern(Data.Positions.GetLine(state.Position));
        }
        GetNewLineState(state, track);
      }
      SynthesizeChannelsData(track);
    }

  private:
    void StartNewPattern(const Formats::Chiptune::SQTracker::PositionEntry& posAttrs)
    {
      for (uint_t chan = 0; chan != PlayerState.size(); ++chan)
      {
        PlayerState[chan].Attenuation = posAttrs.Channels[chan].Attenuation;
        PlayerState[chan].Transposition = posAttrs.Channels[chan].Transposition;
      }
    }

    void GetNewLineState(const TrackState& state, AYM::TrackBuilder& track)
    {
      if (const auto* const line = Data.GetLine(state))
      {
        for (uint_t idx = 0; idx != PlayerState.size(); ++idx)
        {
          const uint_t chan = PlayerState.size() - idx - 1;
          if (const auto* const src = line->GetChannel(chan))
          {
            GetNewChannelState(*src, PlayerState[chan], track);
          }
        }
      }
    }

    void GetNewChannelState(const Cell& src, ChannelState& dst, AYM::TrackBuilder& track)
    {
      if (const bool* enabled = src.GetEnabled())
      {
        if (!*enabled)
        {
          dst.CurSample = nullptr;
          dst.CurOrnament = nullptr;
        }
      }
      if (const uint_t* note = src.GetNote())
      {
        dst.Note = *note;
      }
      if (const uint_t* sample = src.GetSample())
      {
        dst.CurSample = &Data.Samples.Get(*sample);
        dst.SampleTick = 32;
        dst.SamplePos = 0;
        dst.CurOrnament = nullptr;
        dst.Envelope = false;
        dst.Glissade = 0;
      }
      if (const uint_t* ornament = src.GetOrnament())
      {
        dst.CurOrnament = &Data.Ornaments.Get(*ornament);
        dst.OrnamentTick = 32;
        dst.OrnamentPos = 0;
      }

      for (const auto& cmd : src.GetCommands())
      {
        switch (cmd.Type)
        {
        case ENVELOPE:
          track.SetEnvelopeType(cmd.Param1);
          track.SetEnvelopeTone(cmd.Param2);
          dst.Envelope = true;
          break;
        case GLISS:
          dst.Glissade = cmd.Param2;
          dst.Sliding = 0;
          break;
        case ATTENUATION:
          dst.Attenuation = cmd.Param1;
          break;
        case GLOBAL_ATTENUATION:
          for (auto& chan : PlayerState)
          {
            chan.Attenuation = cmd.Param1;
          }
          break;
        case ATTENUATION_ADDON:
          dst.AddAttenuation(cmd.Param2);
          break;
        case GLOBAL_ATTENUATION_ADDON:
          for (auto& chan : PlayerState)
          {
            chan.AddAttenuation(cmd.Param2);
          }
          break;
        default:
          break;
        }
      }
    }

    void SynthesizeChannelsData(AYM::TrackBuilder& track)
    {
      for (uint_t idx = 0; idx != PlayerState.size(); ++idx)
      {
        const uint_t chan = PlayerState.size() - idx - 1;
        AYM::ChannelBuilder channel = track.GetChannel(chan);
        SynthesizeChannel(PlayerState[chan], channel, track);
      }
    }

    static void SynthesizeChannel(ChannelState& dst, AYM::ChannelBuilder& channel, AYM::TrackBuilder& track)
    {
      if (!dst.CurSample)
      {
        channel.SetLevel(0);
        channel.DisableNoise();
        channel.DisableTone();
        return;
      }
      const Sample::Line& curSampleLine = dst.CurSample->GetLine(dst.SamplePos++);
      // level
      channel.SetLevel(int_t(curSampleLine.Level) - dst.Attenuation);
      if (0 == curSampleLine.Level && dst.Envelope)
      {
        channel.EnableEnvelope();
      }
      // noise
      if (curSampleLine.EnableNoise)
      {
        track.SetNoise(curSampleLine.Noise);
      }
      else
      {
        channel.DisableNoise();
      }
      // tone
      if (!curSampleLine.EnableTone)
      {
        channel.DisableTone();
      }

      int_t note = dst.Note;
      if (const Ornament* orn = dst.CurOrnament)
      {
        note += orn->GetLine(dst.OrnamentPos++);
        if (!--dst.OrnamentTick)
        {
          if (orn->GetLoop() != 32)
          {
            dst.OrnamentPos = orn->GetLoop();
            dst.OrnamentTick = orn->GetLoopLimit() - dst.OrnamentPos;
          }
          else
          {
            dst.OrnamentPos = dst.CurSample->GetLoop();
            dst.OrnamentTick = dst.CurSample->GetLoopLimit() - dst.OrnamentPos;
          }
        }
      }
      note += dst.Transposition;
      const int_t offset = curSampleLine.ToneDeviation + (0 != dst.Glissade ? dst.Sliding : 0);
      channel.SetTone(note, offset);

      if (!--dst.SampleTick)
      {
        dst.SamplePos = dst.CurSample->GetLoop();
        dst.SampleTick = dst.CurSample->GetLoopLimit() - dst.SamplePos;
        if (dst.SamplePos == 32)
        {
          dst.CurSample = nullptr;
          dst.CurOrnament = nullptr;
        }
      }
      dst.Sliding += dst.Glissade;
    }

  private:
    const ModuleData& Data;
    std::array<ChannelState, AYM::TRACK_CHANNELS> PlayerState;
  };

  namespace Presentation
  {
    using Delimiter = Module::Presentation::Delimiter;
    using Layout = Module::Presentation::Layout<'0'>;

    // SQ-Tracker names the natural B as H and keeps the accidental in a separate column
    constexpr auto TONES = std::array<std::array<char, 2>, 12>{{
        {'C', '-'},
        {'C', '#'},
        {'D', '-'},
        {'D', '#'},
        {'E', '-'},
        {'F', '-'},
        {'F', '#'},
        {'G', '-'},
        {'G', '#'},
        {'A', '-'},
        {'A', '#'},
        {'H', '-'},
    }};

    struct Note
    {
      char Letter = '-';
      char Accidental = '-';
      char Octave = '-';

      void Set(uint_t note)
      {
        const uint_t octave = 1 + note / TONES.size();
        if (octave > 9)
        {
          Letter = '?';
          return;
        }
        const auto& tone = TONES[note % TONES.size()];
        Letter = tone[0];
        Accidental = tone[1];
        Octave = static_cast<char>('0' + octave);
      }

      void Set(const Cell* cell)
      {
        if (!cell)
        {
          return;
        }
        if (const auto* enabled = cell->GetEnabled(); enabled && !*enabled)
        {
          Letter = 'R';
          return;
        }
        if (const auto* note = cell->GetNote())
        {
          Set(*note);
        }
      }
    };

    struct Channel
    {
      Delimiter Separator;
      Note Key;
      char Space = ' ';
      char Sample = '0';
      char Ornament = '0';
      char Command = '0';
      Layout::Hex<2> Data;
    };

    struct Row
    {
      Module::Presentation::Dec<2> Index;
      Channel Channels[AYM::TRACK_CHANNELS];
    };

    char ToLetter(uint_t value)
    {
      return value && value <= 26 ? static_cast<char>('A' + value - 1) : '0';
    }

    void FillCell(const Cell& cell, Channel& txt)
    {
      txt.Key.Set(&cell);
      if (const auto* sample = cell.GetSample())
      {
        txt.Sample = ToLetter(*sample);
      }
      if (const auto* ornament = cell.GetOrnament())
      {
        txt.Ornament = ToLetter(*ornament);
      }
      for (const auto& cmd : cell.GetCommands())
      {
        switch (cmd.Type)
        {
        case ATTENUATION:
          txt.Command = 'A';
          txt.Data = cmd.Param1;
          break;

        case ATTENUATION_ADDON:
          txt.Command = 'B';
          txt.Data = static_cast<uint8_t>(cmd.Param2);
          break;

        case GLOBAL_ATTENUATION:
          txt.Command = 'C';
          txt.Data = cmd.Param1;
          break;

        case GLOBAL_ATTENUATION_ADDON:
          txt.Command = 'D';
          txt.Data = static_cast<uint8_t>(cmd.Param2);
          break;

        case GLISS:
          if (cmd.Param2 < 0)
          {
            txt.Command = 'H';
            txt.Data = static_cast<uint_t>(-cmd.Param2);
          }
          else
          {
            txt.Command = 'G';
            txt.Data = static_cast<uint_t>(cmd.Param2);
          }
          break;

        case ENVELOPE:
          txt.Command = static_cast<char>('I' + (cmd.Param1 >= 8 ? cmd.Param1 - 8 : 0));
          txt.Data = cmd.Param2;
          break;

        default:
          break;
        }
      }
    }

    void FillLine(const Line& line, Row& row)
    {
      // The editor lays the single-channel patterns out in A/C/B order
      static constexpr auto DISPLAY_ORDER = std::array<uint_t, AYM::TRACK_CHANNELS>{1, 0, 2};
      for (uint_t idx = 0; idx != AYM::TRACK_CHANNELS; ++idx)
      {
        if (const auto* cell = line.GetChannel(DISPLAY_ORDER[idx]))
        {
          FillCell(*cell, row.Channels[idx]);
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
}  // namespace Module::SQTracker

namespace Module::AYM
{
  ChiptuneResult CreateSQTrackerChiptune(const Binary::Container& rawData, PropertiesHelper& props)
  {
    SQTracker::DataBuilder dataBuilder(props);
    if (auto container = Formats::Chiptune::SQTracker::ParseCompiled(rawData, dataBuilder))
    {
      return {CreateTrackingChiptune<SQTracker::DataRenderer>(dataBuilder.CaptureResult(),
                                                              &SQTracker::Presentation::ForPattern),
              std::move(container)};
    }
    return {};
  }
}  // namespace Module::AYM
