/**
 *
 * @file
 *
 * @brief  TFMMusicMaker chiptune factory implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "formats/chiptune/fm/tfmmusicmaker.h"

#include "module/players/generic_presentation.h"
#include "module/players/properties_helper.h"
#include "module/players/properties_meta.h"
#include "module/players/simple_orderlist.h"
#include "module/players/streaming.h"
#include "module/players/tfm/all.h"
#include "module/players/tfm/tfm_base.h"
#include "module/players/tfm/tfm_base_track.h"
#include "module/players/track_builder.h"

#include "binary/container.h"
#include "math/fixedpoint.h"
#include "parameters/container.h"

#include "make_ptr.h"

#include <algorithm>
#include <array>
#include <memory>
#include <optional>

namespace Module::TFMMusicMaker
{
  // Supported commands and their parameters
  enum CmdType
  {
    // Param1: add1, Param2: add2
    ARPEGGIO,
    // Param2: step
    TONESLIDE,
    // Param1: step
    PORTAMENTO,
    // Param1: speed, Param2: depth
    VIBRATO,
    // Param1: op, Param2: value
    LEVEL,
    // Param1: speedup, Param2: speeddown
    VOLSLIDE,
    // Param1: on/off
    SPECMODE,
    // Param1: op, Param2: offset
    TONEOFFSET,
    // Param1: op, Param2: value
    MULTIPLE,
    // Param1: mask
    MIXING,
    // Param1: value
    PANE,
    // Param1: period
    NOTERETRIG,
    // Param1: value
    NOTECUT,
    // Param1: value
    NOTEDELAY,
    // no parameters
    DROPEFFECTS,
    // Param1: value
    FEEDBACK,
    // Param1: value
    TEMPO_INTERLEAVE,
    // Param1: even, Param2: odd
    TEMPO_VALUES,
    // no parameters
    LOOP_START,
    // Param1: additional count
    LOOP_STOP
  };

  using Instrument = Formats::Chiptune::TFMMusicMaker::Instrument;

  class ModuleData : public TrackModel
  {
  public:
    using Ptr = std::shared_ptr<const ModuleData>;
    using RWPtr = std::shared_ptr<ModuleData>;

    ModuleData() = default;

    uint_t GetChannelsCount() const override
    {
      return TFM::TRACK_CHANNELS;
    }

    uint_t GetInitialTempo() const override
    {
      return EvenInitialTempo;
    }

    const OrderList& GetOrder() const override
    {
      return *Order;
    }

    const PatternsSet& GetPatterns() const override
    {
      return Patterns;
    }

    const Line* GetLine(const TrackState& state) const
    {
      if (const auto* pat = Patterns.Get(state.Pattern))
      {
        return pat->GetLine(state.Line);
      }
      return nullptr;
    }

    uint_t EvenInitialTempo = 0;
    uint_t OddInitialTempo = 0;
    uint_t InitialTempoInterleave = 0;
    OrderList::Ptr Order;
    PatternsSet Patterns;
    SparsedObjectsStorage<Instrument> Instruments;
  };

  class DataChannelBuilder : public TrackChannelBuilder<Formats::Chiptune::TFMMusicMaker::ChannelBuilder>
  {
  public:
    void SetKeyOff() override
    {
      GetCell().SetEnabled(false);
    }
    void SetNote(uint_t note) override
    {
      GetCell().SetNote(note);
    }
    void SetVolume(uint_t vol) override
    {
      GetCell().SetVolume(vol);
    }
    void SetInstrument(uint_t ins) override
    {
      GetCell().SetSample(ins);
    }
    void SetArpeggio(uint_t add1, uint_t add2) override
    {
      GetCommands().AddOrReplace(ARPEGGIO, add1, add2);
    }
    void SetSlide(int_t step) override
    {
      GetCommands().Add(TONESLIDE, 0, step);
    }
    void SetPortamento(int_t step) override
    {
      GetCommands().Add(PORTAMENTO, step);
    }
    void SetVibrato(uint_t speed, uint_t depth) override
    {
      GetCommands().Add(VIBRATO, speed, depth);
    }
    void SetTotalLevel(uint_t op, uint_t value) override
    {
      GetCommands().Add(LEVEL, op, value);
    }
    void SetVolumeSlide(uint_t up, uint_t down) override
    {
      GetCommands().Add(VOLSLIDE, up, down);
    }
    void SetSpecialMode(bool on) override
    {
      GetCommands().AddOrReplace(SPECMODE, on);
    }
    void SetToneOffset(uint_t op, uint_t offset) override
    {
      GetCommands().Add(TONEOFFSET, op, offset);
    }
    void SetMultiple(uint_t op, uint_t val) override
    {
      GetCommands().Add(MULTIPLE, op, val);
    }
    void SetOperatorsMixing(uint_t mask) override
    {
      GetCommands().AddOrReplace(MIXING, mask);
    }
    void SetLoopStart() override
    {
      GetCommands().Add(LOOP_START);
    }
    void SetLoopEnd(uint_t additionalCount) override
    {
      GetCommands().Add(LOOP_STOP, additionalCount);
    }
    void SetPane(uint_t pane) override
    {
      GetCommands().AddOrReplace(PANE, pane);
    }
    void SetNoteRetrig(uint_t period) override
    {
      GetCommands().AddOrReplace(NOTERETRIG, period);
    }
    void SetNoteCut(uint_t quirk) override
    {
      GetCommands().AddOrReplace(NOTECUT, quirk);
    }
    void SetNoteDelay(uint_t quirk) override
    {
      GetCommands().AddOrReplace(NOTEDELAY, quirk);
    }
    void SetDropEffects() override
    {
      GetCommands().AddOrReplace(DROPEFFECTS);
    }
    void SetFeedback(uint_t val) override
    {
      GetCommands().AddOrReplace(FEEDBACK, val);
    }
    void SetTempoInterleave(uint_t val) override
    {
      GetCommands().AddOrReplace(TEMPO_INTERLEAVE, val);
    }
    void SetTempoValues(uint_t even, uint_t odd) override
    {
      GetCommands().AddOrReplace(TEMPO_VALUES, even, odd);
    }
  };

  using LineBuilder = TrackLineBuilder<Formats::Chiptune::TFMMusicMaker::ChannelBuilder, DataChannelBuilder>;
  using PatternsBuilder = TrackPatternsBuilder<Formats::Chiptune::TFMMusicMaker::ChannelBuilder, DataChannelBuilder>;

  class DataBuilder : public TrackDataBuilder<Formats::Chiptune::TFMMusicMaker::Builder, ModuleData, PatternsBuilder>
  {
  public:
    explicit DataBuilder(PropertiesHelper& props)
      : TrackDataBuilder(props)
      , Properties(props)
    {}

    void SetTempo(uint_t evenTempo, uint_t oddTempo, uint_t interleavePeriod) override
    {
      Data->EvenInitialTempo = evenTempo;
      Data->OddInitialTempo = oddTempo;
      Data->InitialTempoInterleave = interleavePeriod;
    }

    void SetDate(const Formats::Chiptune::TFMMusicMaker::Date& /*created*/,
                 const Formats::Chiptune::TFMMusicMaker::Date& /*saved*/) override
    {}

    void SetInstrument(uint_t index, Formats::Chiptune::TFMMusicMaker::Instrument instrument) override
    {
      Data->Instruments.Add(index, instrument);
    }

    void SetPositions(Formats::Chiptune::TFMMusicMaker::Positions positions) override
    {
      Data->Order = MakePtr<SimpleOrderList>(positions.Loop, std::move(positions.Lines));
    }

  private:
    PropertiesHelper& Properties;
  };

  struct Halftones
  {
    using Type = Math::FixedPoint<int_t, 32>;

    static Type Min()
    {
      return FromFraction(0);
    }

    static Type Max()
    {
      return FromFraction(0xbff);
    }

    static Type Stub()
    {
      return FromFraction(-1);
    }

    static Type FromFraction(int_t val)
    {
      return {val, Type::PRECISION};
    }

    static Type FromInteger(int_t val)
    {
      return Type(val);
    }
  };

  struct Level
  {
    using Type = Math::FixedPoint<int_t, 8>;

    static Type Min()
    {
      return FromFraction(0);
    }

    static Type Max()
    {
      return FromFraction(0xf8);
    }

    static Type FromFraction(int_t val)
    {
      return {val, Type::PRECISION};
    }

    static Type FromInteger(int_t val)
    {
      return Type(val);
    }
  };

  struct ArpeggioState
  {
  public:
    ArpeggioState()
      : Addons()
    {}

    void Reset()
    {
      Position = 0;
      std::fill(Addons.begin(), Addons.end(), 0);
      Value = 0;
    }

    void SetAddons(uint_t add1, uint_t add2)
    {
      if (add1 == 0xf && add2 == 0xf)
      {
        Addons[1] = Addons[2] = 0;
      }
      else
      {
        Addons[1] = add1;
        Addons[2] = add2;
      }
    }

    bool Update()
    {
      const uint_t prev = Value;
      Value = Addons[Position];
      if (++Position >= Addons.size())
      {
        Position = 0;
      }
      return Value != prev;
    }

    Halftones::Type GetValue() const
    {
      return Halftones::FromInteger(Value);
    }

  private:
    uint_t Position = 0;
    std::array<uint_t, 3> Addons;
    uint_t Value = 0;
  };

  template<class Category>
  struct SlideState
  {
  public:
    SlideState() = default;

    void Disable()
    {
      Enabled = false;
    }

    void SetDelta(int_t delta)
    {
      Enabled = true;
      if (delta > 0)
      {
        UpDelta = delta;
      }
      else if (delta < 0)
      {
        DownDelta = delta;
      }
    }

    bool Update(typename Category::Type& val) const
    {
      if (!Enabled)
      {
        return false;
      }
      const typename Category::Type prev = val;
      if (UpDelta)
      {
        val += Category::FromFraction(UpDelta);
        val = std::min<typename Category::Type>(val, Category::Max());
      }
      if (DownDelta)
      {
        val += Category::FromFraction(DownDelta);
        val = std::max<typename Category::Type>(val, Category::Min());
      }
      return val != prev;
    }

  private:
    bool Enabled = false;
    int_t UpDelta = 0;
    int_t DownDelta = 0;
  };

  using ToneSlideState = SlideState<Halftones>;

  struct VibratoState
  {
  public:
    VibratoState() = default;

    void Disable()
    {
      Enabled = false;
    }

    void ResetValue()
    {
      Value = 0;
    }

    void SetParameters(uint_t speed, int_t depth)
    {
      Enabled = true;
      if (speed)
      {
        Speed = speed;
      }
      if (depth)
      {
        Depth = depth;
      }
      if (speed || depth)
      {
        Position = Value = 0;
      }
    }

    bool Update()
    {
      if (!Enabled)
      {
        if (Value != 0)
        {
          Value = 0;
          Position = 0;
          return true;
        }
        return false;
      }
      // use signed values
      const int_t PRECISION = 256;
      const int_t TABLE[] = {0, 49,  97,  142,  181,  212,  236,  251,  256,  251,  236,  212,  181,  142,  97,  49,
                             0, -49, -97, -142, -181, -212, -236, -251, -256, -251, -236, -212, -181, -142, -97, -49};
      const int_t prevVal = Value;
      Value = TABLE[Position / 2] * Depth / PRECISION;
      Position = (Position + Speed) & 0x3f;
      return prevVal != Value;
    }

    Halftones::Type GetValue() const
    {
      return Halftones::FromFraction(Value);
    }

  private:
    bool Enabled = false;
    uint_t Position = 0;
    uint_t Speed = 0;
    int_t Depth = 0;
    int_t Value = 0;
  };

  using VolumeSlideState = SlideState<Level>;

  struct PortamentoState
  {
  public:
    PortamentoState()
      : Target(Halftones::Stub())
    {}

    void Disable()
    {
      Enabled = false;
    }

    void SetTarget(Halftones::Type tgt)
    {
      Enabled = true;
      Target = tgt;
    }

    void SetStep(uint_t step)
    {
      Enabled = true;
      if (step)
      {
        Step = Halftones::FromFraction(step);
      }
    }

    bool Update(Halftones::Type& note) const
    {
      if (!Enabled || Target == Halftones::Stub() || Target == note || Step == Halftones::FromFraction(0))
      {
        return false;
      }
      else if (Target > note)
      {
        PortamentoUp(note);
      }
      else
      {
        PortamentoDown(note);
      }
      return true;
    }

  private:
    void PortamentoUp(Halftones::Type& note) const
    {
      const Halftones::Type next = note + Step;
      note = std::min(next, Target);
    }

    void PortamentoDown(Halftones::Type& note) const
    {
      const Halftones::Type next = note - Step;
      note = std::max(next, Target);
    }

  private:
    bool Enabled = false;
    Halftones::Type Step;
    Halftones::Type Target;
  };

  const uint_t NO_VALUE = ~uint_t(0);
  const uint_t SPECIAL_MODE_CHANNEL = 2;
  const uint_t OPERATORS_COUNT = 4;

  struct ChannelState
  {
    ChannelState()
      : Algorithm(NO_VALUE)
      , TotalLevel()
      , Note(Halftones::Stub())
      , Volume(Level::Max())
      , NoteRetrig(NO_VALUE)
      , NoteCut(NO_VALUE)
      , NoteDelay(NO_VALUE)
    {}

    const Instrument* CurInstrument = nullptr;
    uint_t Algorithm;
    std::array<uint_t, OPERATORS_COUNT> TotalLevel;
    Halftones::Type Note;
    Level::Type Volume;
    bool HasToneChange = false;
    bool HasVolumeChange = false;

    ArpeggioState Arpeggio;
    ToneSlideState ToneSlide;
    VibratoState Vibrato;
    VolumeSlideState VolumeSlide;
    PortamentoState Portamento;
    uint_t NoteRetrig;
    uint_t NoteCut;
    uint_t NoteDelay;
  };

  struct PlayerState
  {
    PlayerState()
      : ToneOffset()
    {}

    bool SpecialMode = false;
    std::array<int_t, OPERATORS_COUNT> ToneOffset;
    std::array<ChannelState, TFM::TRACK_CHANNELS> Channels;
  };

  class DataRenderer
  {
  public:
    explicit DataRenderer(const ModuleData& data)
      : Data(data)
    {}

    void Reset()
    {
      State = PlayerState();
    }

    void SynthesizeData(const TrackState& state, TFM::TrackBuilder& track)
    {
      const uint_t quirk = state.Quirk;
      if (0 == quirk)
      {
        GetNewLineState(state, track);
      }
      SynthesizeChannelsData(quirk, track);
    }

  private:
    void GetNewLineState(const TrackState& state, TFM::TrackBuilder& track)
    {
      ResetOneLineEffects();
      if (const auto* const line = Data.GetLine(state))
      {
        line->ForEachChannel([&](auto chan, const auto& src) {
          GetNewChannelState(src, State.Channels[chan], track, track.GetChannel(chan));
        });
      }
    }

    void ResetOneLineEffects()
    {
      for (auto& dst : State.Channels)
      {
        // portamento, vibrato, volume and tone slide are applicable only when effect is specified
        dst.ToneSlide.Disable();
        dst.Vibrato.Disable();
        dst.VolumeSlide.Disable();
        dst.Portamento.Disable();
        dst.NoteRetrig = dst.NoteCut = dst.NoteDelay = NO_VALUE;
      }
    }

    void GetNewChannelState(const Cell& src, ChannelState& dst, TFM::TrackBuilder& track, TFM::ChannelBuilder channel)
    {
      std::optional<int16_t> multiplies[OPERATORS_COUNT];
      bool dropEffects = false;
      bool hasPortamento = false;
      bool hasOpMixer = false;
      for (const auto& cmd : src.GetCommands())
      {
        switch (cmd.Type)
        {
        case PORTAMENTO:
          hasPortamento = true;
          break;
        case SPECMODE:
          SetSpecialMode(cmd.Param1 != 0, track);
          break;
        case TONEOFFSET:
          State.ToneOffset[cmd.Param1] = cmd.Param2;
          break;
        case MULTIPLE:
          multiplies[cmd.Param1] = cmd.Param2;
          break;
        case MIXING:
          hasOpMixer = true;
          break;
        case PANE:
          if (1 == cmd.Param1)
          {
            channel.SetPane(0x80);
          }
          else if (2 == cmd.Param1)
          {
            channel.SetPane(0x40);
          }
          else
          {
            channel.SetPane(0xc0);
          }
          break;
        case NOTERETRIG:
          dst.NoteRetrig = cmd.Param1;
          break;
        case NOTECUT:
          dst.NoteCut = cmd.Param1;
          break;
        case NOTEDELAY:
          dst.NoteDelay = cmd.Param1;
          break;
        case DROPEFFECTS:
          dropEffects = true;
          break;
        default:
          break;
        }
      }

      const bool hasNoteDelay = dst.NoteDelay != NO_VALUE;

      if (const bool* enabled = src.GetEnabled())
      {
        if (!*enabled)
        {
          channel.KeyOff();
        }
      }
      if (const uint_t* note = src.GetNote())
      {
        if (!hasPortamento)
        {
          channel.KeyOff();
        }
        const Instrument* newInstrument = GetNewInstrument(src);
        if (!dst.CurInstrument && !newInstrument)
        {
          newInstrument = &Data.Instruments.Get(1);
        }
        if (dropEffects && dst.CurInstrument && !newInstrument)
        {
          newInstrument = dst.CurInstrument;
        }
        if ((newInstrument && newInstrument != dst.CurInstrument) || dropEffects)
        {
          if (const uint_t* volume = src.GetVolume())
          {
            dst.Volume = Level::FromInteger(*volume);
          }
          dst.CurInstrument = newInstrument;
          LoadInstrument(multiplies, dst, channel);
          dst.HasVolumeChange = true;
        }
        if (hasPortamento)
        {
          dst.Portamento.SetTarget(Halftones::FromInteger(*note));
        }
        else
        {
          dst.Note = Halftones::FromInteger(*note);
          dst.Arpeggio.Reset();
          dst.Vibrato.ResetValue();
          dst.HasToneChange = true;
          if (!hasNoteDelay && !hasOpMixer)
          {
            channel.KeyOn();
          }
        }
      }
      if (const uint_t* volume = src.GetVolume())
      {
        const Level::Type newVol = Level::FromInteger(*volume);
        if (newVol != dst.Volume)
        {
          dst.Volume = newVol;
          dst.HasVolumeChange = true;
        }
      }
      for (const auto& cmd : src.GetCommands())
      {
        switch (cmd.Type)
        {
        case ARPEGGIO:
          dst.Arpeggio.SetAddons(cmd.Param1, cmd.Param2);
          break;
        case TONESLIDE:
          dst.ToneSlide.SetDelta(cmd.Param2);
          break;
        case PORTAMENTO:
          dst.Portamento.SetStep(cmd.Param1);
          break;
        case VIBRATO:
          // parameter in 1/16 of halftone
          dst.Vibrato.SetParameters(cmd.Param1, cmd.Param2 * Halftones::Type::PRECISION / 16);
          break;
        case LEVEL:
          dst.TotalLevel[cmd.Param1] = cmd.Param2;
          dst.HasVolumeChange = true;
          break;
        case VOLSLIDE:
          dst.VolumeSlide.SetDelta(cmd.Param1);
          dst.VolumeSlide.SetDelta(-cmd.Param2);
          break;
        case MULTIPLE:
          channel.SetDetuneMultiple(cmd.Param1, dst.CurInstrument->Operators[cmd.Param1].Detune, cmd.Param2);
          break;
        case MIXING:
          channel.SetKey(cmd.Param1);
          break;
        case FEEDBACK:
          channel.SetupConnection(dst.Algorithm, cmd.Param1);
          break;
        default:
          break;
        }
      }
    }

    void SetSpecialMode(bool enabled, TFM::TrackBuilder& track)
    {
      if (enabled != State.SpecialMode)
      {
        State.SpecialMode = enabled;
        track.GetChannel(SPECIAL_MODE_CHANNEL).SetMode(enabled ? 0x40 : 0x00);
      }
    }

    const Instrument* GetNewInstrument(const Cell& src) const
    {
      if (const uint_t* instrument = src.GetSample())
      {
        return &Data.Instruments.Get(*instrument);
      }
      else
      {
        return nullptr;
      }
    }

    static void LoadInstrument(const std::optional<int16_t> multiplies[], ChannelState& dst,
                               TFM::ChannelBuilder& channel)
    {
      const Instrument& ins = *dst.CurInstrument;
      channel.SetupConnection(dst.Algorithm = ins.Algorithm, ins.Feedback);
      for (uint_t opIdx = 0; opIdx != OPERATORS_COUNT; ++opIdx)
      {
        const Instrument::Operator& op = ins.Operators[opIdx];
        dst.TotalLevel[opIdx] = op.TotalLevel;
        const uint_t multiple = multiplies[opIdx] ? *multiplies[opIdx] : op.Multiple;
        channel.SetDetuneMultiple(opIdx, op.Detune, multiple);
        channel.SetRateScalingAttackRate(opIdx, op.RateScaling, op.Attack);
        channel.SetDecay(opIdx, op.Decay);
        channel.SetSustain(opIdx, op.Sustain);
        channel.SetSustainLevelReleaseRate(opIdx, op.SustainLevel, op.Release);
        channel.SetEnvelopeType(opIdx, op.EnvelopeType);
      }
    }

    void SynthesizeChannelsData(uint_t quirk, TFM::TrackBuilder& track)
    {
      for (uint_t chan = 0; chan != State.Channels.size(); ++chan)
      {
        TFM::ChannelBuilder channel = track.GetChannel(chan);
        SynthesizeChannel(chan, channel);
        ProcessNoteEffects(quirk, chan, channel);
      }
    }

    void SynthesizeChannel(uint_t idx, TFM::ChannelBuilder& channel)
    {
      ChannelState& state = State.Channels[idx];
      if (state.Portamento.Update(state.Note))
      {
        state.HasToneChange = true;
      }
      if (state.Vibrato.Update())
      {
        state.HasToneChange = true;
      }
      if (state.ToneSlide.Update(state.Note))
      {
        state.HasToneChange = true;
      }
      if (state.Arpeggio.Update())
      {
        state.HasToneChange = true;
      }

      if (state.HasToneChange)
      {
        SetTone(idx, state, channel);
        state.HasToneChange = false;
      }

      if (state.VolumeSlide.Update(state.Volume))
      {
        state.HasVolumeChange = true;
      }
      if (state.HasVolumeChange)
      {
        SetLevel(state, channel);
        state.HasVolumeChange = false;
      }
    }

    void ProcessNoteEffects(uint_t quirk, uint_t idx, TFM::ChannelBuilder& channel)
    {
      const auto& state = State.Channels[idx];
      if (state.NoteRetrig != NO_VALUE && 0 == quirk % state.NoteRetrig)
      {
        channel.KeyOff();
        channel.KeyOn();
      }
      if (quirk == state.NoteCut)
      {
        channel.KeyOff();
      }
      if (quirk == state.NoteDelay)
      {
        channel.KeyOff();
        channel.KeyOn();
      }
    }

    struct RawNote
    {
      RawNote() = default;

      RawNote(uint_t octave, uint_t freq)
        : Octave(octave)
        , Freq(freq)
      {}

      uint_t Octave = 0;
      uint_t Freq = 0;
    };

    void SetTone(uint_t idx, const ChannelState& state, TFM::ChannelBuilder& channel) const
    {
      const Halftones::Type note = state.Note + state.Arpeggio.GetValue() + state.Vibrato.GetValue();
      const RawNote rawNote = ConvertNote(Clamp(note));
      channel.SetTone(rawNote.Octave, rawNote.Freq);
      if (idx == SPECIAL_MODE_CHANNEL && State.SpecialMode)
      {
        for (uint_t op = 1; op != OPERATORS_COUNT; ++op)
        {
          const Halftones::Type opNote = note + Halftones::FromInteger(State.ToneOffset[op]);
          const RawNote rawOpNote = ConvertNote(Clamp(opNote));
          channel.SetTone(op, rawOpNote.Octave, rawOpNote.Freq);
        }
      }
    }

    static Halftones::Type Clamp(Halftones::Type val)
    {
      if (val > Halftones::Max())
      {
        return Halftones::Max();
      }
      else if (val < Halftones::Min())
      {
        return Halftones::Min();
      }
      else
      {
        return val;
      }
    }

    static RawNote ConvertNote(Halftones::Type note)
    {
      static const uint_t FREQS[] = {707, 749, 793, 840, 890, 943, 999, 1059, 1122, 1189, 1259, 1334, 1413, 1497};
      const uint_t totalHalftones = note.Integer();
      const uint_t octave = totalHalftones / 12;
      const uint_t halftone = totalHalftones % 12;
      const uint_t freq =
          FREQS[halftone]
          + ((FREQS[halftone + 1] - FREQS[halftone]) * note.Fraction() /* + note.PRECISION / 2*/) / note.PRECISION;
      return {octave, freq};
    }

    static void SetLevel(const ChannelState& state, TFM::ChannelBuilder& channel)
    {
      static const uint_t MIXER_TABLE[8] = {0x8, 0x8, 0x8, 0x8, 0x0c, 0xe, 0xe, 0x0f};
      static const uint_t LEVELS_TABLE[32] = {0x00, 0x00, 0x58, 0x5a, 0x5b, 0x5d, 0x5f, 0x60, 0x61, 0x62, 0x64,
                                              0x66, 0x68, 0x6a, 0x6b, 0x6d, 0x6e, 0x70, 0x71, 0x72, 0x73, 0x74,
                                              0x76, 0x77, 0x78, 0x79, 0x7a, 0x7b, 0x7c, 0x7d, 0x7e, 0x7f};
      if (state.Algorithm == NO_VALUE)
      {
        return;
      }
      const uint_t mix = MIXER_TABLE[state.Algorithm & 7];
      const uint_t level = LEVELS_TABLE[std::clamp<int_t>(state.Volume.Integer(), 0, 31)];
      for (uint_t op = 0; op != OPERATORS_COUNT; ++op)
      {
        const uint_t out = 0 != (mix & (1 << op)) ? ScaleTL(state.TotalLevel[op], level) : state.TotalLevel[op];
        channel.SetTotalLevel(op, out);
      }
    }

    static uint_t ScaleTL(uint_t tl, uint_t scale)
    {
      return 0x7f - ((0x7f - tl) * scale / 127);
    }

  private:
    const ModuleData& Data;
    PlayerState State;
  };

  class StubPattern : public Pattern
  {
    StubPattern() = default;

  public:
    static const Pattern* Create()
    {
      static const StubPattern instance;
      return &instance;
    }
  };

  struct ExtendedState
  {
    Module::TrackPosition Position;
    uint_t EvenTempo = 0;
    uint_t OddTempo = 0;
    uint_t TempoInterleavePeriod = 0;
    uint_t TempoInterleaveCounter = 0;
  };

  struct LoopState
  {
  public:
    LoopState() = default;

    void Start(const ExtendedState& state)
    {
      if (!Begin || Begin->Position.Line != state.Position.Line || Begin->Position.Position != state.Position.Position)
      {
        Begin = std::make_unique<const ExtendedState>(state);
        Counter = 0;
      }
    }

    const ExtendedState* Stop(uint_t repeatCount)
    {
      if (Counter >= repeatCount)
      {
        return nullptr;
      }
      else
      {
        // from original loop processing logic
        if (++Counter >= repeatCount)
        {
          Counter = 16;  // max repeat count+1
        }
        return Begin.get();
      }
    }

  private:
    std::unique_ptr<const ExtendedState> Begin;
    uint_t Counter = 0;
  };

  struct ExtendedPosition : Module::TrackPosition
  {
    void OnReset(const ModuleData& data)
    {
      EvenTempo = data.EvenInitialTempo;
      OddTempo = data.OddInitialTempo;
      TempoInterleavePeriod = data.InitialTempoInterleave;
      TempoInterleaveCounter = 0;
    }

    void OnResetDone(const ModuleData&)
    {
      NextLineState = nullptr;
    }

    void OnLineLoaded(const ModuleData& data)
    {
      CurPattern = data.Patterns.Get(Pattern);
      if (!CurPattern)
      {
        CurPattern = StubPattern::Create();
      }
      CurLine = CurPattern->GetLine(Line);
      if (CurLine)
      {
        CurLine->ForEachChannel([&](auto, const auto& chan) { LoadNewLoopTempoParameters(chan); });
      }
    }

    uint_t GetTempo(const ModuleData&) const
    {
      return TempoInterleaveCounter >= TempoInterleavePeriod ? OddTempo : EvenTempo;
    }

    bool AdvanceLine(const ModuleData& data)
    {
      if (NextLineState)
      {
        GoTo(data, *NextLineState);
        return true;
      }
      ++Line;
      Quirk = 0;
      if (++TempoInterleaveCounter >= 2 * TempoInterleavePeriod)
      {
        TempoInterleaveCounter -= 2 * TempoInterleavePeriod;
      }
      if (Line >= CurPattern->GetSize())
      {
        return false;
      }
      OnLineLoaded(data);
      return true;
    }

    uint_t CountChannels(const ModuleData&) const
    {
      return CurLine ? CurLine->CountActiveChannels() : 0;
    }

    void SaveLoop(const ModuleData&)
    {
      LoopEvenTempo = EvenTempo;
      LoopOddTempo = OddTempo;
      LoopTempoInterleavePeriod = TempoInterleavePeriod;
      LoopTempoInterleaveCounter = TempoInterleaveCounter;
    }

    void RestoreLoop(const ModuleData& data)
    {
      OnLineLoaded(data);
      EvenTempo = LoopEvenTempo;
      OddTempo = LoopOddTempo;
      TempoInterleavePeriod = LoopTempoInterleavePeriod;
      TempoInterleaveCounter = LoopTempoInterleaveCounter;
      NextLineState = nullptr;
    }

  private:
    void GoTo(const ModuleData& data, const ExtendedState& state)
    {
      SetPosition(data, state.Position.Position);
      assert(Pattern == state.Position.Pattern);
      SetLine(data, state.Position.Line);
      Quirk = state.Position.Quirk;
      Frame = state.Position.Frame;
      EvenTempo = state.EvenTempo;
      OddTempo = state.OddTempo;
      TempoInterleavePeriod = state.TempoInterleavePeriod;
      TempoInterleaveCounter = state.TempoInterleaveCounter;
      NextLineState = nullptr;
    }

    void SetPosition(const ModuleData& data, uint_t pos)
    {
      Position = pos;
      if (Position < data.Order->GetSize())
      {
        Pattern = data.Order->GetPatternIndex(pos);
      }
      else
      {
        Pattern = 0;
      }
      SetLine(data, 0);
    }

    void SetLine(const ModuleData& data, uint_t line)
    {
      Quirk = 0;
      Line = line;
      OnLineLoaded(data);
    }

    ExtendedState MakeCurrentState() const
    {
      return {*this, EvenTempo, OddTempo, TempoInterleavePeriod, TempoInterleaveCounter};
    }

    void LoadNewLoopTempoParameters(const Cell& chan)
    {
      for (const auto& cmd : chan.GetCommands())
      {
        switch (cmd.Type)
        {
        case TEMPO_INTERLEAVE:
          TempoInterleavePeriod = cmd.Param1;
          break;
        case TEMPO_VALUES:
          EvenTempo = cmd.Param1;
          OddTempo = cmd.Param2;
          break;
        case LOOP_START:
          Loop.Start(MakeCurrentState());
          break;
        case LOOP_STOP:
          NextLineState = Loop.Stop(cmd.Param1);
          break;
        default:
          break;
        }
      }
    }

  private:
    const Module::Pattern* CurPattern = nullptr;
    const Module::Line* CurLine = nullptr;
    uint_t EvenTempo = 0;
    uint_t OddTempo = 0;
    uint_t TempoInterleavePeriod = 0;
    uint_t TempoInterleaveCounter = 0;
    LoopState Loop;
    const ExtendedState* NextLineState = nullptr;
    // order-loop snapshot
    uint_t LoopEvenTempo = 0;
    uint_t LoopOddTempo = 0;
    uint_t LoopTempoInterleavePeriod = 0;
    uint_t LoopTempoInterleaveCounter = 0;
  };

  namespace Presentation
  {
    using Delimiter = Module::Presentation::Delimiter;
    using Layout = Module::Presentation::Layout<'0'>;

    // Zero-padded when set, dotted when absent
    template<uint_t Width>
    struct OptionalHex : Layout::Hex<Width>
    {
      using Base = Layout::Hex<Width>;

      constexpr OptionalHex()
      {
        this->fill('.');
      }

      OptionalHex& operator=(uint_t value)
      {
        for (uint_t idx = Width; idx; --idx)
        {
          (*this)[idx - 1] = Base::Digit(value & 0x0f);
          value >>= 4;
        }
        return *this;
      }
    };

    struct Command
    {
      OptionalHex<1> Code;
      OptionalHex<2> Param;
    };

    struct Channel
    {
      Delimiter Separator;
      Module::Presentation::NoteAndOctave Note;
      char Space = ' ';
      OptionalHex<2> Volume;
      char Space2 = ' ';
      OptionalHex<2> Sample;
      char Space3 = ' ';
      Command Cmd;
    };

    struct Row
    {
      Module::Presentation::Layout<'0'>::Hex<2> Number;
      Channel Channels[TFM::TRACK_CHANNELS];
    };

    struct Effect
    {
      uint_t Code = 0;
      uint_t Param = 0;
    };

    uint_t MakeParam(uint_t high, uint_t low)
    {
      return (high << 4) | (low & 0xf);
    }

    std::optional<Effect> FindEffect(const Cell& cell)
    {
      const auto& commands = cell.GetCommands();
      const auto* const end = commands.end();
      for (const auto* it = commands.begin(); it != end; ++it)
      {
        const auto& cmd = *it;
        const auto* next = it + 1 != end ? it + 1 : nullptr;
        switch (cmd.Type)
        {
        case ARPEGGIO:
          return Effect{0, MakeParam(cmd.Param1, cmd.Param2)};
        case TONESLIDE:
          return Effect{cmd.Param2 < 0 ? 2u : 1u, static_cast<uint_t>(cmd.Param2 < 0 ? -cmd.Param2 : cmd.Param2)};
        case PORTAMENTO:
          if (cmd.Param1 == 0 && next && next->Type == VOLSLIDE)
          {
            return Effect{5, MakeParam(next->Param1, next->Param2)};
          }
          return Effect{3, cmd.Param1};
        case VIBRATO:
          if (cmd.Param1 == 0 && cmd.Param2 == 0 && next && next->Type == VOLSLIDE)
          {
            return Effect{6, MakeParam(next->Param1, next->Param2)};
          }
          return Effect{4, MakeParam(cmd.Param1, cmd.Param2)};
        case LEVEL:
        {
          const uint_t op = cmd.Param1;
          return Effect{op < 2 ? 8u + op : 10u + op, static_cast<uint_t>(cmd.Param2)};
        }
        case VOLSLIDE:
          return Effect{10, MakeParam(cmd.Param1, cmd.Param2)};
        case SPECMODE:
          return Effect{11, cmd.Param1 ? 1u : 0u};
        case TONEOFFSET:
          return Effect{11, MakeParam(cmd.Param1, cmd.Param2)};
        case MULTIPLE:
          return Effect{14, MakeParam(cmd.Param1, cmd.Param2)};
        case MIXING:
          return Effect{14, MakeParam(5, cmd.Param1)};
        case PANE:
          return Effect{14, MakeParam(8, cmd.Param1)};
        case NOTERETRIG:
          return Effect{14, MakeParam(9, cmd.Param1)};
        case NOTECUT:
          return Effect{14, MakeParam(12, cmd.Param1)};
        case NOTEDELAY:
          return Effect{14, MakeParam(13, cmd.Param1)};
        case DROPEFFECTS:
          return Effect{14, MakeParam(14, 0)};
        case FEEDBACK:
          return Effect{14, MakeParam(15, cmd.Param1)};
        case TEMPO_INTERLEAVE:
          return Effect{15, cmd.Param1};
        case TEMPO_VALUES:
          return Effect{15, MakeParam(cmd.Param1, cmd.Param2)};
        case LOOP_START:
          return Effect{14, MakeParam(6, 0)};
        case LOOP_STOP:
          return Effect{14, MakeParam(6, cmd.Param1)};
        default:
          break;
        }
      }
      return std::nullopt;
    }

    void FillCommand(const Effect& effect, Command& txt)
    {
      txt.Code = effect.Code;
      txt.Param = effect.Param;
    }

    void FillCell(const Cell& cell, Channel& txt)
    {
      if (const auto* enabled = cell.GetEnabled(); enabled && !*enabled)
      {
        txt.Note.Note = {'*', '*'};
        txt.Note.Octave = '*';
      }
      else
      {
        txt.Note.Set(&cell);
      }
      if (const auto* volume = cell.GetVolume())
      {
        txt.Volume = *volume;
      }
      if (const auto* sample = cell.GetSample())
      {
        txt.Sample = *sample;
      }
      if (const auto& effect = FindEffect(cell))
      {
        FillCommand(*effect, txt.Cmd);
      }
    }

    void FillLine(const Line& line, Row& row)
    {
      for (uint_t channel = 0; channel != TFM::TRACK_CHANNELS; ++channel)
      {
        if (const auto* cell = line.GetChannel(channel))
        {
          FillCell(*cell, row.Channels[channel]);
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
        dst.Number = idx;
        if (const auto* line = pattern.GetLine(idx))
        {
          FillLine(*line, dst);
        }
      }
      return result;
    }
  }  // namespace Presentation

  //! TrackCursor backed by a TFM ModuleData
  using TrackCursor = Module::TrackCursor<ModuleData, ExtendedPosition>;

  Module::FramedInformation MakeInformation(const ModuleData& model)
  {
    const auto& order = model.Order;
    TrackLayout track = {.ChannelsCount = TFM::TRACK_CHANNELS,
                         .PositionsCount = order->GetSize(),
                         .LoopPosition = order->GetLoopPosition()};
    TrackCursor cursor(model);
    cursor.Seek(track.LoopPosition);
    const auto loopFrame = cursor.Get().At;
    cursor.Seek(track.PositionsCount);
    const auto totalFrame = cursor.Get().At;
    return {.Total = totalFrame, .Loop = loopFrame, .Track = std::move(track)};
  }

  class Chiptune : public TFM::TrackingChiptune
  {
  public:
    Chiptune(ModuleData::Ptr data, Module::Presentation::Generic::PresentPatternFunction presentPattern)
      : Data(std::move(data))
      , PresentPattern(presentPattern)
    {}

    Time::Microseconds GetFrameDuration() const override
    {
      return TFM::BASE_FRAME_DURATION;
    }

    std::unique_ptr<const TrackPresentation> CreatePresentation() const override
    {
      return std::make_unique<Module::Presentation::Generic>(*Data, PresentPattern);
    }

    FramedInformation GetInformation() const override
    {
      return MakeInformation(*Data);
    }

    TFM::DataIterator::Ptr CreateDataIterator() const override
    {
      return MakePtr<TrackIterator<ModuleData, TrackCursor, TFM::Synth<DataRenderer>>>(Data);
    }

  private:
    const ModuleData::Ptr Data;
    const Module::Presentation::Generic::PresentPatternFunction PresentPattern;
  };

}  // namespace Module::TFMMusicMaker

namespace Module::TFM
{
  ChiptuneResult CreateTFMMusicMakerChiptune(Formats::Chiptune::TFMMusicMaker::Parser parse,
                                             const Binary::Container& rawData, PropertiesHelper& props)
  {
    TFMMusicMaker::DataBuilder dataBuilder(props);
    if (auto container = parse(rawData, dataBuilder))
    {
      props.SetChannels("FM"sv, Devices::TFM::VOICES);
      return {MakePtr<TFMMusicMaker::Chiptune>(dataBuilder.CaptureResult(), &TFMMusicMaker::Presentation::ForPattern),
              std::move(container)};
    }
    return {};
  }

  ChiptuneResult CreateTFMMusicMaker05Chiptune(const Binary::Container& rawData, PropertiesHelper& props)
  {
    return CreateTFMMusicMakerChiptune(Formats::Chiptune::TFMMusicMaker::Ver05::Parse, rawData, props);
  }

  ChiptuneResult CreateTFMMusicMaker13Chiptune(const Binary::Container& rawData, PropertiesHelper& props)
  {
    return CreateTFMMusicMakerChiptune(Formats::Chiptune::TFMMusicMaker::Ver13::Parse, rawData, props);
  }
}  // namespace Module::TFM
