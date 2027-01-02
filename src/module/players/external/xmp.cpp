/**
 *
 * @file
 *
 * @brief  XMP support plugin implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/players/external/xmp.h"

#include "formats/chiptune/common/decoder.h"
#include "module/players/generic_presentation.h"
#include "module/players/properties_helper.h"

#include "core/parameters.h"
#include "module/track_presentation.h"
#include "parameters/identifiers_set.h"
#include "parameters/tracking_helper.h"
#include "strings/sanitize.h"
#include "time/duration.h"

#include "contract.h"
#include "make_ptr.h"

#include "3rdparty/xmp/include/xmp.h"
#include "3rdparty/xmp/src/common.h"
#include "3rdparty/xmp/src/xmp_private.h"

#include <algorithm>
#include <limits>
#include <optional>
#include <utility>

namespace Module::Xmp
{
  class BaseContext
  {
  public:
    BaseContext()
      : Data(::xmp_create_context())
    {}

    ~BaseContext()
    {
      ::xmp_free_context(Data);
    }

    BaseContext(const BaseContext& rh) = delete;
    BaseContext& operator=(const BaseContext& rh) = delete;

    template<class... P>
    void Call(void (*func)(xmp_context, P...), P... p)
    {
      func(Data, p...);
    }

    template<class... P>
    void Call(int (*func)(xmp_context, P...), P... p)
    {
      CheckError(func(Data, p...));
    }

    bool PlayFrame()
    {
      const auto result = ::xmp_play_frame(Data);
      if (result == -XMP_END)
      {
        return false;
      }
      CheckError(result);
      return true;
    }

  private:
    static void CheckError(int code)
    {
      // TODO
      Require(code >= 0);
    }

  protected:
    xmp_context Data;
  };

  class Context : public BaseContext
  {
  public:
    using Ptr = std::shared_ptr<Context>;

    Context(const Binary::Container& rawData, const struct format_loader* loader)
    {
      Call(&::xmp_load_typed_module_from_memory, const_cast<void*>(rawData.Start()), static_cast<long>(rawData.Size()),
           loader);
    }

    ~Context()
    {
      ::xmp_release_module(Data);
    }

    void StartPlayer(int sampleRate)
    {
      Call(&::xmp_start_player, sampleRate, 0);
      // The bundled libxmp leaves pending row and pattern effects across restarts.
      auto& flow = static_cast<context_data*>(static_cast<void*>(Data))->p.flow;
      flow.delay = 0;
      flow.skip_fetch = 0;
      flow.loop_chn = 0;
      flow.rowdelay = 0;
    }
  };

  using DurationType = Time::Milliseconds;

  Information MakeInformation(xmp_module info, DurationType duration)
  {
    TrackLayout track{.ChannelsCount = static_cast<uint_t>(info.chn),
                      .PositionsCount = static_cast<uint_t>(info.len),
                      .LoopPosition = static_cast<uint_t>(info.rst)};
    return {.Duration = duration, .LoopDuration = duration /*TODO*/, .Track = std::move(track)};
  }

  State MakeTrackState(const xmp_frame_info& info)
  {
    State result{.At = Time::AtMillisecond() + DurationType(info.time),
                 .LoopCount = static_cast<uint_t>(info.loop_count)};
    if (info.row >= 0 && info.row < info.num_rows)
    {
      result.Track = {.Position = static_cast<uint_t>(info.pos),
                      .Pattern = static_cast<uint_t>(info.pattern),
                      .Line = static_cast<uint_t>(info.row),
                      .Tempo = static_cast<uint_t>(info.speed),
                      .Quirk = static_cast<uint_t>(std::max(0, info.frame)),
                      .Channels = static_cast<uint_t>(info.virt_used)};
    }
    return result;
  }

  class XmpParameters
  {
  public:
    inline static const Parameters::IdentifiersSet ALL{Parameters::ZXTune::Core::DAC::Interpolation::Key};

    explicit XmpParameters(Parameters::Accessor::Ptr params)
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
      return Params.Get<DAC::Interpolation>() ? XMP_INTERP_SPLINE : XMP_INTERP_LINEAR;
    }

    auto ChannelsMask() const
    {
      return Params.Get<Parameters::ZXTune::Core::ChannelsMask>();
    }

  private:
    Parameters::TrackingHelper<Parameters::Accessor> Params;
  };

  class Renderer : public Module::Renderer
  {
  public:
    Renderer(uint_t channels, Context::Ptr ctx, uint_t samplerate, Parameters::Accessor::Ptr params)
      : Ctx(std::move(ctx))
      , Params(std::move(params))
      , ChannelsCount(channels)
      , SampleRate(static_cast<int>(samplerate))
    {
      // Required in order to perform initial seeking
      Ctx->StartPlayer(SampleRate);
      CurrentState = InitialState = ReadInitialState();
    }

    ~Renderer() override
    {
      Ctx->Call(&::xmp_end_player);
    }

    Module::State GetState() const override
    {
      return CurrentState;
    }

    Sound::Chunk Render() override
    {
      if (PendingPosition && Params.IsChanged())
      {
        SetPosition(*PendingPosition);
      }
      auto frame = std::exchange(PendingPosition, {}) ? std::move(PendingFrame) : RenderFrame();
      if (!frame.Audio.empty())
      {
        CurrentState = frame.EndState;
      }
      return std::move(frame.Audio);
    }

    void Reset() override
    {
      Params.Reset();
      Ctx->StartPlayer(SampleRate);
      CurrentState = InitialState;
      PendingPosition.reset();
      PendingFrame = {};
    }

    void SetPosition(Time::AtMillisecond request) override
    {
      static_assert(request.PER_SECOND == DurationType::PER_SECOND, "Fail");
      // This libxmp only applies repositioning when the native order changes.
      Reset();
      const auto time = std::min<uint_t>(request.Get(), std::numeric_limits<int>::max());
      Ctx->Call(&::xmp_seek_time, static_cast<int>(time));
      // The backend reads the state before Render(). Keep the matching PCM for that call.
      PendingFrame = RenderFrame();
      // libxmp seeks only to the beginning of the order, so skip the rest of it
      while (!PendingFrame.Audio.empty() && PendingFrame.EndState.At.Get() <= time)
      {
        auto next = RenderFrame();
        if (next.Audio.empty() || next.EndState.At < PendingFrame.EndState.At)
        {
          break;
        }
        PendingFrame = std::move(next);
      }
      PendingPosition = request;
      CurrentState = PendingFrame.EndState;
      const auto end = CurrentState.At.Get();
      CurrentState.At = Time::AtMillisecond(end - std::min(end, PendingFrame.Duration.Get()));
    }

  private:
    struct RenderedFrame
    {
      Module::State EndState;
      DurationType Duration;
      Sound::Chunk Audio;
    };

    RenderedFrame RenderFrame()
    {
      static_assert(Sound::Sample::CHANNELS == 2, "Incompatible sound channels count");
      static_assert(Sound::Sample::BITS == 16, "Incompatible sound bits count");
      static_assert(Sound::Sample::MID == 0, "Incompatible sound sample type");
      static_assert(sizeof(Sound::Sample) == 4, "Incompatible sound sample size");

      ApplyParameters();
      while (Ctx->PlayFrame())
      {
        xmp_frame_info frame;
        Ctx->Call(&::xmp_get_frame_info, &frame);
        if (const std::size_t bytes = frame.buffer_size)
        {
          const std::size_t samples = bytes / sizeof(Sound::Sample);
          Sound::Chunk chunk(samples);
          std::memcpy(chunk.data(), frame.buffer, samples * sizeof(Sound::Sample));
          const auto duration = Time::Microseconds(std::max(0, frame.frame_time)).CastTo<Time::Millisecond>();
          return {MakeTrackState(frame), duration, std::move(chunk)};
        }
      }
      return {};
    }

    Module::State ReadInitialState() const
    {
      xmp_frame_info frame;
      Ctx->Call(&::xmp_get_frame_info, &frame);
      if (!frame.num_rows)
      {
        // libxmp can still report order zero when the sequence starts after a skip marker.
        xmp_module_info info;
        Ctx->Call(&::xmp_get_module_info, &info);
        if (frame.sequence >= 0 && frame.sequence < info.num_sequences)
        {
          const auto& mod = *info.mod;
          constexpr int END_MARKER = 0xff;
          for (int pos = info.seq_data[frame.sequence].entry_point; pos >= 0 && pos < mod.len; ++pos)
          {
            const auto pattern = mod.xxo[pos];
            if (pattern < mod.pat && mod.xxp[pattern])
            {
              frame.pos = pos;
              frame.pattern = pattern;
              frame.num_rows = mod.xxp[pattern]->rows;
              break;
            }
            if (pattern == END_MARKER)
            {
              break;
            }
          }
        }
      }
      return MakeTrackState(frame);
    }

    void ApplyParameters()
    {
      if (Params.IsChanged())
      {
        Ctx->Call(&::xmp_set_player, int(XMP_PLAYER_INTERP), Params.Interpolation());
        ApplyMuting(Params.ChannelsMask());
      }
    }

    void ApplyMuting(uint64_t mask)
    {
      // The mask is 64-bit, matching XMP_MAX_CHANNELS, so every module channel can be muted
      for (uint_t chan = 0; chan != ChannelsCount; ++chan)
      {
        const int mute = (mask & (uint64_t{1} << chan)) ? 1 : 0;
        Ctx->Call(&::xmp_channel_mute, static_cast<int>(chan), mute);
      }
    }

  private:
    const Context::Ptr Ctx;
    Module::State InitialState;
    Module::State CurrentState;
    RenderedFrame PendingFrame;
    std::optional<Time::AtMillisecond> PendingPosition;
    XmpParameters Params;
    const uint_t ChannelsCount;
    const int SampleRate;
  };

  namespace Presentation
  {
    using Delimiter = Module::Presentation::Delimiter;
    using NoteAndOctave = Module::Presentation::NoteAndOctave;
    using Layout = Module::Presentation::Layout<'.'>;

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

    struct Channel
    {
      Delimiter Separator;
      NoteAndOctave Note;
      char Space = ' ';
      Layout::Hex<2> Instrument;
      char VolumeMarker = ' ';
      Layout::Hex<2> Volume;
      char Space2 = ' ';
      Layout::Hex<2> Effect;
      OptionalHex<2> Param;
    };

    struct Line
    {
      Module::Presentation::Layout<'0'>::Hex<2> Index;
    };

    void FillNote(NoteAndOctave& txt, uint_t note)
    {
      switch (note)
      {
      case 0:
        break;
      case XMP_KEY_OFF:
        txt.Note = {'=', '='};
        txt.Octave = '=';
        break;
      case XMP_KEY_CUT:
        txt.Note = {'^', '^'};
        txt.Octave = '^';
        break;
      case XMP_KEY_FADE:
        txt.Note = {'~', '~'};
        txt.Octave = '~';
        break;
      default:
        txt.Set(note - 1);
      }
    }

    void FillChannel(const xmp_event& event, Channel& txt)
    {
      FillNote(txt.Note, event.note);
      if (event.ins)
      {
        txt.Instrument = event.ins;
      }
      if (event.vol)
      {
        txt.VolumeMarker = 'v';
        txt.Volume = event.vol;
      }
      const uint_t effectType = event.fxt ? event.fxt : event.f2t;
      if (effectType)
      {
        txt.Effect = effectType;
        txt.Param = event.fxt ? event.fxp : event.f2p;
      }
    }
  }  // namespace Presentation

  class Holder
    : public Module::Holder
    , public TrackPresentation
  {
  public:
    using Ptr = Module::Holder::Ptr;

    Holder(Context::Ptr ctx, const xmp_module& mod, Information info, Parameters::Accessor::Ptr props)
      : Ctx(std::move(ctx))
      , Mod(mod)
      , Info(std::move(info))
      , Properties(std::move(props))
    {}

    Information GetModuleInformation() const override
    {
      return Info;
    }

    Parameters::Accessor::Ptr GetModuleProperties() const override
    {
      return Properties;
    }

    Renderer::Ptr CreateRenderer(uint_t samplerate, Parameters::Accessor::Ptr params) const override
    {
      return MakePtr<Renderer>(Info.Track->ChannelsCount, Ctx, samplerate, std::move(params));
    }

    String GetPattern(uint_t index) const override
    {
      if (index >= static_cast<uint_t>(Mod.pat))
      {
        return {};
      }
      const auto* pattern = Mod.xxp[index];
      if (!pattern || pattern->rows <= 0)
      {
        return {};
      }
      const auto channels = static_cast<uint_t>(Mod.chn);
      String result;
      result.reserve(static_cast<std::size_t>(pattern->rows)
                     * (1 + sizeof(Presentation::Line) + std::size_t(channels) * sizeof(Presentation::Channel)));
      for (int row = 0; row != pattern->rows; ++row)
      {
        auto& dst = Module::Presentation::AppendLine<Presentation::Line>(result);
        dst.Index = static_cast<uint_t>(row);
        for (uint_t channel = 0; channel != channels; ++channel)
        {
          auto& cell = Module::Presentation::AppendTo<Presentation::Channel>(result);
          const auto trackIndex = pattern->index[channel];
          if (trackIndex >= 0 && trackIndex < Mod.trk)
          {
            if (const auto* track = Mod.xxt[trackIndex]; track && row < track->rows)
            {
              Presentation::FillChannel(track->event[row], cell);
            }
          }
        }
      }
      return result;
    }

  private:
    const Context::Ptr Ctx;
    const xmp_module& Mod;
    const Information Info;
    const Parameters::Accessor::Ptr Properties;
  };

  void ParseStrings(const xmp_module& mod, PropertiesHelper& props)
  {
    Strings::Array strings;
    for (int idx = 0; idx < mod.smp; ++idx)
    {
      strings.emplace_back(Strings::SanitizeKeepPadding(mod.xxs[idx].name));
    }
    for (int idx = 0; idx < mod.ins; ++idx)
    {
      strings.emplace_back(Strings::SanitizeKeepPadding(mod.xxi[idx].name));
    }
    props.SetStrings(strings);
  }

  class Factory : public ExternalParsingFactory
  {
  public:
    explicit Factory(const format_loader* loader)
      : Loader(loader)
    {}

    Module::Holder::Ptr CreateModule(Parameters::Accessor::Ptr /*params*/,
                                     const Formats::Chiptune::Container& container,
                                     Parameters::Container::Ptr properties) const override
    {
      try
      {
        auto ctx = MakePtr<Context>(container, Loader);
        xmp_module_info modInfo;
        ctx->Call(&::xmp_get_module_info, &modInfo);
        xmp_frame_info frmInfo;
        ctx->Call(&::xmp_get_frame_info, &frmInfo);

        PropertiesHelper props(*properties);
        props.SetTitle(Strings::Sanitize(modInfo.mod->name));
        props.SetAuthor(Strings::Sanitize(modInfo.mod->author));
        props.SetProgram(Strings::Sanitize(modInfo.mod->type));
        if (const char* comment = modInfo.comment)
        {
          props.SetComment(Strings::SanitizeMultiline(comment));
        }
        ParseStrings(*modInfo.mod, props);
        props.SetChannels("Ch"sv, modInfo.mod->chn);
        props.SetSupportedParameters(XmpParameters::ALL);
        auto info = MakeInformation(*modInfo.mod, DurationType(frmInfo.total_time));
        return MakePtr<Holder>(std::move(ctx), *modInfo.mod, std::move(info), std::move(properties));
      }
      catch (const std::exception&)
      {}
      return {};
    }

  private:
    const format_loader* const Loader;
  };

  struct Description
  {
    const StringView Format;
    const struct format_loader* const Loader;
  };

  // clang-format off
  //Desktop Tracker
  const Description DTT_DESC =
  {
    "'D's'k'T"sv,
    &dtt_loader
  };

  //Quadra Composer
  const Description EMOD_DESC =
  {
    "'F'O'R'M"
    "????"
    "'E'M'O'D"
    ""sv,
    &emod_loader
  };

  //Funktracker
  const Description FNK_DESC =
  {
    "'F'u'n'k"
    "?"
    "14-ff"     //(year-1980)*2
    "00-79"     //cpu and card (really separate)
    "?"
    ""sv,
    &fnk_loader
  };

  //Liquid Tracker
  const Description LIQ_DESC =
  {
    "'L'i'q'u'i'd' 'M'o'd'u'l'e':"
    ""sv,
    &liq_loader
  };

  //MED 1.12 MED2
  const Description MED2_DESC =
  {
    "'M'E'D"
    "02"
    ""sv,
    &med2_loader
  };

  //MED 2.00 MED3
  const Description MED3_DESC =
  {
    "'M'E'D"
    "03"
    ""sv,
    &med3_loader
  };

  const Description MED4_DESC =
  {
    "'M'E'D"
    "04"
    ""sv,
    &med4_loader
  };

  //Liquid Tracker NO
  const Description LIQ_NO_DESC =
  {
    "'N'O"
    "0000"
    ""sv,
    &no_loader
  };

  //Slamtilt
  const Description STIM_DESC =
  {
    "'S'T'I'M"         //signature
    "00???"            //BE samples offsets (assume 16Mb is enough)
    "?{8}"             //unknown
    "00?"              //BE number of samples (assume 255 is enough)
    "0001-80"          //BE count of positions (1-128)
    "0001-80"          //BE count of saved patterns (1-128)
    ""sv,
    &stim_loader
  };

  //STMIK 0.2
  const Description STX_DESC =
  {
    "?{20}"
    "('!|'B)"
    "('S|'M)"
    "('c|'O)"
    "('r|'D)"
    "('e|'2)"
    "('a|'S)"
    "('m|'T)"
    "('!|'M)"
    //+28
    "?{32}"
    //+60
    "'S'C'R'M"
    ""sv,
    &stx_loader
  };

  // known but not implemented formats
  //{"ARCH"_id, &arch_loader},
  //{"COCO"_id, &coco_loader},
  //{"MFP"_id, &mfp_loader},//requires additional files
  //{"MGT"_id, &mgt_loader},experimental
  //{"MOD"_id, &polly_loader},//rle packed, too weak structure
  //{"MOD"_id, &pw_loader},//requires depacking
  //{"MTP"_id, &mtp_loader},//experimental
  //{"SYM"_id, &sym_loader},
  // clang-format on

  ExternalParsingFactory::Ptr CreateDTTFactory()
  {
    return MakePtr<Factory>(DTT_DESC.Loader);
  }

  ExternalParsingFactory::Ptr CreateEMODFactory()
  {
    return MakePtr<Factory>(EMOD_DESC.Loader);
  }

  ExternalParsingFactory::Ptr CreateFNKFactory()
  {
    return MakePtr<Factory>(FNK_DESC.Loader);
  }

  ExternalParsingFactory::Ptr CreateLIQFactory()
  {
    return MakePtr<Factory>(LIQ_DESC.Loader);
  }

  ExternalParsingFactory::Ptr CreateMED2Factory()
  {
    return MakePtr<Factory>(MED2_DESC.Loader);
  }

  ExternalParsingFactory::Ptr CreateMED3Factory()
  {
    return MakePtr<Factory>(MED3_DESC.Loader);
  }

  ExternalParsingFactory::Ptr CreateMED4Factory()
  {
    return MakePtr<Factory>(MED4_DESC.Loader);
  }

  ExternalParsingFactory::Ptr CreateNOFactory()
  {
    return MakePtr<Factory>(LIQ_NO_DESC.Loader);
  }

  ExternalParsingFactory::Ptr CreateSTIMFactory()
  {
    return MakePtr<Factory>(STIM_DESC.Loader);
  }

  ExternalParsingFactory::Ptr CreateSTXFactory()
  {
    return MakePtr<Factory>(STX_DESC.Loader);
  }
}  // namespace Module::Xmp

namespace Formats::Chiptune
{
  Decoder::Ptr CreateDecoder(const Module::Xmp::Description& desc)
  {
    return CreateFormatDecoder(desc.Format, ::xmp_get_loader_name(desc.Loader));
  }

  Decoder::Ptr CreateDTTDecoder()
  {
    return CreateDecoder(Module::Xmp::DTT_DESC);
  }

  Decoder::Ptr CreateEMODDecoder()
  {
    return CreateDecoder(Module::Xmp::EMOD_DESC);
  }

  Decoder::Ptr CreateFNKDecoder()
  {
    return CreateDecoder(Module::Xmp::FNK_DESC);
  }

  Decoder::Ptr CreateLIQDecoder()
  {
    return CreateDecoder(Module::Xmp::LIQ_DESC);
  }

  Decoder::Ptr CreateMED2Decoder()
  {
    return CreateDecoder(Module::Xmp::MED2_DESC);
  }

  Decoder::Ptr CreateMED3Decoder()
  {
    return CreateDecoder(Module::Xmp::MED3_DESC);
  }

  Decoder::Ptr CreateMED4Decoder()
  {
    return CreateDecoder(Module::Xmp::MED4_DESC);
  }

  Decoder::Ptr CreateNODecoder()
  {
    return CreateDecoder(Module::Xmp::LIQ_NO_DESC);
  }

  Decoder::Ptr CreateSTIMDecoder()
  {
    return CreateDecoder(Module::Xmp::STIM_DESC);
  }

  Decoder::Ptr CreateSTXDecoder()
  {
    return CreateDecoder(Module::Xmp::STX_DESC);
  }
}  // namespace Formats::Chiptune
