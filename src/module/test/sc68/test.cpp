/**
 *
 * @file
 *
 * @brief  SC68 module playback and disk parsing tests
 *
 **/

#include "core/plugins/parameters.h"
#include "module/players/aym/atari_parameters.h"
#include "module/players/aym/sc68.h"

#include "binary/container_base.h"
#include "binary/data_builder.h"
#include "core/parameters.h"
#include "formats/multitrack/container.h"
#include "formats/multitrack/decoders.h"
#include "formats/multitrack/sc68.h"
#include "module/attributes.h"

#include "byteorder.h"
#include "contract.h"

#include <algorithm>
#include <iostream>
#include <optional>
#include <utility>
#include <vector>

namespace Test
{
  namespace SC68 = Formats::Multitrack::SC68;

  class TrackBuilder
    : public SC68::Builder
    , private Formats::Chiptune::MetaBuilder
  {
  public:
    Formats::Chiptune::MetaBuilder& GetMetaBuilder() override
    {
      return *this;
    }

    void SetProgram(StringView) override {}
    void SetStrings(const Strings::Array&) override {}
    void SetComment(StringView) override {}

    void StartTrack(uint_t index) override
    {
      Require(index == Data.size());
      const auto inheritedData = Data.empty() ? std::nullopt : Data.back();
      Data.push_back(inheritedData);
      Titles.push_back(Title);
      Authors.push_back(Author);
      Replays.emplace_back();
      Selectors.push_back(index + 1);
      Frequencies.push_back(50);
      LoopFrames.emplace_back();
    }

    void SetData(Binary::View value) override
    {
      Data.back().emplace(value);
      PropertyOrder += 'D';
    }
    void SetTitle(StringView value) override
    {
      Title = value;
      if (!Titles.empty())
      {
        Titles.back() = value;
      }
      TitleUpdates.emplace_back(Titles.size(), value);
      PropertyOrder += 'T';
    }
    void SetAuthor(StringView value) override
    {
      Author = value;
      if (!Authors.empty())
      {
        Authors.back() = value;
      }
    }
    void SetReplay(StringView value) override
    {
      Replays.back() = value;
    }
    void SetSelector(uint32_t value) override
    {
      Selectors.back() = value;
      SelectorUpdates.push_back(value);
    }
    void SetFrequency(uint32_t value) override
    {
      Frequencies.back() = value;
    }
    void SetLoopFrames(uint32_t value) override
    {
      LoopFrames.back() = value;
    }

    std::vector<std::optional<Binary::View>> Data;
    std::vector<StringView> Titles;
    std::vector<StringView> Authors;
    std::vector<StringView> Replays;
    std::vector<uint32_t> Selectors;
    std::vector<uint32_t> SelectorUpdates;
    std::vector<uint32_t> Frequencies;
    std::vector<std::optional<uint32_t>> LoopFrames;
    std::vector<std::pair<std::size_t, StringView>> TitleUpdates;
    String PropertyOrder;

  private:
    StringView Title;
    StringView Author;
  };

  class FirstTrack : public Binary::BaseContainer<Formats::Multitrack::Container, Formats::Multitrack::Container>
  {
  public:
    using BaseContainer::BaseContainer;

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
      return Delegate->TracksCount();
    }

    uint_t StartTrackIndex() const override
    {
      return 0;
    }
  };

  void AppendChunk(Binary::DataBuilder& data, StringView tag, Binary::View value)
  {
    data.Add({tag.data(), tag.size()});
    data.Add<le_uint32_t>(uint32_t(value.Size()));
    if (value)
    {
      data.Add(value);
    }
  }

  void AppendChunk(Binary::DataBuilder& data, StringView tag, StringView value = {})
  {
    AppendChunk(data, tag, Binary::View(value.data(), value.size()));
  }

  void AppendChunk(Binary::DataBuilder& data, StringView tag, uint32_t value)
  {
    const le_uint32_t encoded = value;
    AppendChunk(data, tag, Binary::View(encoded));
  }

  Binary::DataBuilder MakeDisk(StringView magic, const Binary::DataBuilder& chunks)
  {
    Binary::DataBuilder disk(magic.size() + 8 + chunks.Size());
    disk.Add({magic.data(), magic.size()});
    disk.Add({"SC68", 4});
    disk.Add<le_uint32_t>(uint32_t(chunks.Size() + 8));
    disk.Add(chunks.GetView());
    return disk;
  }

  void CheckValid(StringView magic)
  {
    Binary::DataBuilder chunks;
    AppendChunk(chunks, "SCFN"sv, "Disk\0"sv);
    AppendChunk(chunks, "SCDF"sv, 1);
    AppendChunk(chunks, "SCMU"sv);
    AppendChunk(chunks, "SC??"sv, "x"sv);
    AppendChunk(chunks, "SCAN"sv, "Artist\0"sv);
    AppendChunk(chunks, "SCRE"sv, "replay\0"sv);
    AppendChunk(chunks, "SCFQ"sv, 200);
    AppendChunk(chunks, "SCDA"sv, "12345"sv);
    AppendChunk(chunks, "SCMU"sv);
    AppendChunk(chunks, "SCD0"sv, 10);
    AppendChunk(chunks, "SCD0"sv, 0);
    AppendChunk(chunks, "SCLF"sv, 0);
    AppendChunk(chunks, "SCMU"sv);
    AppendChunk(chunks, "SCDA"sv);
    AppendChunk(chunks, "SCTG"sv, "title\0\0"sv);
    AppendChunk(chunks, "SCDA"sv, "replacement"sv);
    AppendChunk(chunks, "SCMU"sv);
    AppendChunk(chunks, "SCEF"sv);
    auto bytes = MakeDisk(magic, chunks);
    bytes.AddByte(0xff);
    const auto source = Binary::CreateContainer(bytes.GetView());
    TrackBuilder builder;
    const auto disk = SC68::Parse(*source, builder);
    Require(disk && builder.Data.size() == 4 && disk->StartTrackIndex() == 1 && disk->Size() == bytes.Size() - 1);
    Require(builder.Selectors[0] == 1 && builder.Selectors[1] == 2);
    Require(builder.SelectorUpdates == std::vector<uint32_t>{10, 2});
    Require(builder.Data[0] && builder.Data[0]->Size() == 5 && builder.Data[0] == builder.Data[1]);
    Require(builder.Frequencies[0] == 200 && builder.Frequencies[1] == 50);
    Require(builder.Replays[0] == "replay"sv && builder.Replays[1].empty());
    Require(builder.Titles[1] == "Disk"sv && builder.Authors[1] == "Artist"sv);
    Require(!builder.LoopFrames[0] && builder.LoopFrames[1] == 0);
    Require(builder.Data[2] && builder.Data[2]->Size() == 11 && builder.Data[2] == builder.Data[3]);
    Require(builder.Titles[2].empty() && builder.Titles[3].empty() && builder.Authors[3] == "Artist"sv);
    Require(builder.PropertyOrder == "TDDTD");
    Require(builder.TitleUpdates == std::vector<std::pair<std::size_t, StringView>>{{0, "Disk"sv}, {3, ""sv}});
    const auto decoder = Formats::Multitrack::CreateSC68Decoder();
    const auto container = decoder->Decode(*source);
    Require(container && container->TracksCount() == 4 && container->StartTrackIndex() == 1);
    Require(container->Size() == disk->Size());
    bytes.Resize(bytes.Size() - 2);
    Require(!decoder->Decode(*bytes.CaptureResult()));
  }

  void CheckInvalid()
  {
    constexpr auto magic = "SC68 M2\0"sv;
    Binary::DataBuilder chunks;
    const auto parse = [&] { return SC68::Parse(*MakeDisk(magic, chunks).CaptureResult(), SC68::GetStubBuilder()); };
    AppendChunk(chunks, "SCMU"sv);
    Require(!parse());
    AppendChunk(chunks, "SCDA"sv, "data"sv);
    Require(parse() != nullptr);
    AppendChunk(chunks, "SCMU"sv);
    AppendChunk(chunks, "SCFQ"sv, 60);
    AppendChunk(chunks, "SCAN"sv, "unterminated"sv);
    const auto data = MakeDisk(magic, chunks).CaptureResult();
    TrackBuilder builder;
    Require(!SC68::Parse(*data, builder) && builder.Data.size() == 2 && builder.Data[0]);
    Require(builder.Frequencies[1] == 60);

    Binary::DataBuilder emptyReplacement;
    AppendChunk(emptyReplacement, "SCMU"sv);
    AppendChunk(emptyReplacement, "SCDA"sv, "data"sv);
    AppendChunk(emptyReplacement, "SCMU"sv);
    AppendChunk(emptyReplacement, "SCDA"sv);
    Require(!SC68::Parse(*MakeDisk(magic, emptyReplacement).CaptureResult(), SC68::GetStubBuilder()));
    AppendChunk(emptyReplacement, "SCMU"sv);
    AppendChunk(emptyReplacement, "SCDA"sv, "data"sv);
    Require(!SC68::Parse(*MakeDisk(magic, emptyReplacement).CaptureResult(), SC68::GetStubBuilder()));
  }

  void CheckPlayback()
  {
    // Init waits for Timer C to move. Play steps PSG volume using D0 carried over from the previous call.
    // clang-format off
    const unsigned char replay[] = {
        0x60, 0x0a, 0, 0, 0x4e, 0x75, 0, 0, 0x60, 0x38, 0, 0,
        0x10, 0x38, 0xfa, 0x23,               // move.b $fffffa23.w,d0
        0xb0, 0x38, 0xfa, 0x23, 0x67, 0xfa,   // cmp.b $fffffa23.w,d0; beq.s to cmp
        0x13, 0xfc, 0, 0, 0, 0xff, 0x88, 0,
        0x13, 0xfc, 0, 64, 0, 0xff, 0x88, 2,
        0x13, 0xfc, 0, 7, 0, 0xff, 0x88, 0,
        0x13, 0xfc, 0, 0x3e, 0, 0xff, 0x88, 2,
        0x13, 0xfc, 0, 8, 0, 0xff, 0x88, 0,
        0x70, 0x06, 0x4e, 0x75,
        0x52, 0x80, 0x02, 0x00, 0, 0x0f,
        0x13, 0xc0, 0, 0xff, 0x88, 2, 0x4e, 0x75,
    };
    // clang-format on
    Binary::DataBuilder chunks;
    AppendChunk(chunks, "SCDF"sv, 1);
    AppendChunk(chunks, "SCMU"sv);
    AppendChunk(chunks, "SCFR"sv, 20);
    AppendChunk(chunks, "SCMN"sv, "First\0"sv);
    AppendChunk(chunks, "SCAN"sv, "First author\0"sv);
    AppendChunk(chunks, "SCLF"sv, 5);
    AppendChunk(chunks, "SCLP"sv, 2);
    AppendChunk(chunks, "SCDA"sv, Binary::View(replay));
    AppendChunk(chunks, "SCMU"sv);
    AppendChunk(chunks, "SCFR"sv, 5);
    AppendChunk(chunks, "SCMN"sv, "\0"sv);
    AppendChunk(chunks, "SCAN"sv, "Second author\0"sv);
    AppendChunk(chunks, "SCLP"sv, 1);
    AppendChunk(chunks, "SCMU"sv);
    AppendChunk(chunks, "SCDA"sv, "short"sv);
    const auto data = MakeDisk("SC68 M2\0"sv, chunks).CaptureResult();
    const auto decoded = Formats::Multitrack::CreateSC68Decoder()->Decode(*data);
    Require(decoded && decoded->TracksCount() == 3 && decoded->StartTrackIndex() == 1);
    const auto params = Parameters::Container::Create();
    const auto factory = Module::SC68::CreateFactory();
    const auto defaultTrack = factory->CreateModule(params, *decoded, Parameters::Container::Create());
    Require(defaultTrack && defaultTrack->GetModuleInformation().Duration.Get() == 100);
    const auto defaultProps = defaultTrack->GetModuleProperties();
    Require(defaultProps->FindString(Module::ATTR_TITLE).value_or("").empty());
    Require(defaultProps->FindString(Module::ATTR_AUTHOR) == "Second author");
    const auto holder = factory->CreateModule(params, FirstTrack(decoded), Parameters::Container::Create());
    Require(holder != nullptr);
    const auto firstProps = holder->GetModuleProperties();
    Require(firstProps->FindString(Module::ATTR_TITLE) == "First");
    Require(firstProps->FindString(Module::ATTR_AUTHOR) == "First author");
    const auto info = holder->GetModuleInformation();
    Require(info.Duration.Get() == 500 && info.LoopDuration.Get() == 100);
    const auto renderer = holder->CreateRenderer(44100, params);
    const auto first = renderer->Render();
    const auto second = renderer->Render();
    Require(!first.empty() && !second.empty() && first != second);
    renderer->Reset();
    Require(renderer->Render() == first);
    renderer->SetPosition(Time::AtMillisecond(0));
    Require(renderer->Render() == first);
    renderer->Reset();
    renderer->SetPosition(Time::AtMillisecond(100));
    Require(renderer->Render() == second);
    for (int idx = 0; idx != 4; ++idx)
    {
      Require(!renderer->Render().empty());
    }
    Require(renderer->GetState().LoopCount == 1);
  }

  void CheckDmaCompletions()
  {
    // Start a two-byte transfer in mono, then switch to stereo from an odd DMA pointer.
    // The next frame must complete the transfer even with no host PCM due.
    // Also check that a stopped IRQ source does not freeze the timer and that IPRA can be cleared.
    // clang-format off
    unsigned char replay[] = {
        0x60, 0x0a, 0, 0, 0x4e, 0x75, 0, 0, 0x60, 0, 0, 0,
        0x31, 0xfc, 0x40, 0x40, 0x20, 0x00,  // move.w #$4040,$2000.w
        0x11, 0xfc, 0, 16,   0xfa, 0x1f,     // count in delay mode with IERA still clear
        0x11, 0xfc, 0, 1,    0xfa, 0x19,
        0x0c, 0x38, 0, 16,   0xfa, 0x1f, 0x67, 0xf8, // wait for TADR to decrement
        0x4a, 0x38, 0xfa, 0x0b, 0x66, 0xfe, // IPRA must stay clear
        0x11, 0xfc, 0, 0,    0xfa, 0x19,
        0x11, 0xfc, 0, 2,    0xfa, 0x1f,     // exactly one completion must leave a count of one
        0x11, 0xfc, 0, 8,    0xfa, 0x19,     // Timer A event-count mode
        0x11, 0xfc, 0, 0x20, 0xfa, 0x07,     // enable Timer A, leave its interrupt masked
        0x11, 0xfc, 0, 0x20, 0x89, 0x05,     // DMA start $2000
        0x11, 0xfc, 0, 0x20, 0x89, 0x11,     // DMA end $2002
        0x11, 0xfc, 0, 2,    0x89, 0x13,
        0x11, 0xfc, 0, 0x83, 0x89, 0x21,     // mono, fastest rate
        0x11, 0xfc, 0, 1,    0x89, 0x01,     // start one-shot
        0x0c, 0x38, 0, 1,    0x89, 0x0d, 0x66, 0xf8, // wait for the odd counter
        0x11, 0xfc, 0, 3,    0x89, 0x21,     // stereo now steps over the end address
        0x70, 0x20, 0x51, 0xc8, 0xff, 0xfe, // moveq #32,d0; dbra d0,*
        0x4a, 0x38, 0x89, 0x01, 0x66, 0xfe, // completion clears control
        0x0c, 0x38, 0, 1,    0xfa, 0x1f, 0x66, 0xfe,
        0x11, 0xfc, 0, 1,    0x89, 0x01,     // a second one-shot now expires Timer A
        0x4a, 0x38, 0x89, 0x01, 0x66, 0xfa, // wait until DMA stops
        0x08, 0x38, 0, 5,    0xfa, 0x0b, 0x67, 0xfe, // masked Timer A must still latch pending
        0x11, 0xfc, 0, 0,    0xfa, 0x0b,     // clear the latched request before unmasking
        0x11, 0xfc, 0, 0x20, 0xfa, 0x13,
        0x4a, 0x38, 0xfa, 0x0b, 0x66, 0xfe,
        0x11, 0xfc, 0, 0,    0xfa, 0x13,     // keep playback IRQs masked
        0x0c, 0x38, 0, 0x20, 0x89, 0x0b, 0x66, 0xfe,
        0x0c, 0x38, 0, 0,    0x89, 0x0d, 0x66, 0xfe,
        0x31, 0xfc, 0x20, 0x20, 0x20, 2,    // second, quieter stereo frame
        0x11, 0xfc, 0, 4,    0x89, 0x13,
        0x11, 0xfc, 0, 3,    0x89, 0x01,     // resume in loop mode for audible output
        0x4e, 0x75,
        0x30, 0x3c, 0x03, 0x1f, 0x51, 0xc8, 0xff, 0xfe, 0x4e, 0x75, // play returns just after a 1 ms seek
    };
    // clang-format on
    replay[11] = sizeof(replay) - 10 - 10;
    Binary::DataBuilder chunks;
    AppendChunk(chunks, "SCMU"sv);
    AppendChunk(chunks, "SCFR"sv, 5);
    AppendChunk(chunks, "SCLP"sv, 1);
    AppendChunk(chunks, "SCDA"sv, Binary::View(replay));
    const auto data = MakeDisk("SC68 M2\0"sv, chunks).CaptureResult();
    const auto decoded = Formats::Multitrack::CreateSC68Decoder()->Decode(*data);
    Require(decoded != nullptr);
    const auto params = Parameters::Container::Create();
    const auto holder = Module::SC68::CreateFactory()->CreateModule(params, *decoded, Parameters::Container::Create());
    Require(holder != nullptr);
    for (const auto rate : {8000, 44100})
    {
      const auto renderer = holder->CreateRenderer(rate, params);
      const auto pcm = renderer->Render();
      Require(!pcm.empty() && pcm.back().Left() > 0 && pcm.back().Right() > 0);
    }
    // At this rate a sample is due after the last CPU observation and before the seek target.
    const auto renderer = holder->CreateRenderer(45000, params);
    auto continuous = renderer->Render();
    if (!renderer->GetState().LoopCount)
    {
      const auto tail = renderer->Render();
      continuous.insert(continuous.cend(), tail.begin(), tail.end());
    }
    renderer->Reset();
    renderer->SetPosition(Time::AtMillisecond(1));
    const auto suffix = renderer->Render();
    Require(!suffix.empty() && suffix.size() + 45 == continuous.size());
    Require(std::equal(suffix.rbegin(), suffix.rend(), continuous.rbegin()));
    using Parameters::ZXTune::Core::DAC::Interpolation;
    const auto seek = [&](bool before, bool after) {
      params->SetValue(Interpolation::Key, Parameters::IntType(before));
      auto renderer = holder->CreateRenderer(44100, params);
      renderer->SetPosition(Time::AtMillisecond(1));
      params->SetValue(Interpolation::Key, Parameters::IntType(after));
      return renderer->Render();
    };
    const auto held = seek(false, false);
    const auto linear = seek(true, true);
    Require(!linear.empty() && held != linear && seek(false, true) == linear);
  }

  void CheckXbtimer()
  {
    // Xbtimer must install the same Timer A vector that the MFP acknowledges.
    // clang-format off
    const unsigned char replay[] = {
        0x60, 0x0a, 0, 0, 0x4e, 0x75, 0, 0, 0x4e, 0x75, 0, 0,
        0x70, 2, 0x51, 0xc8, 0xff, 0xfe,     // place the Timer A writes between observations
        0x11, 0xfc, 0, 1,    0xfa, 0x1f,
        0x11, 0xfc, 0, 0x20, 0xfa, 0x07,
        0x11, 0xfc, 0, 1,    0xfa, 0x19,     // Timer A period: 4 MFP ticks (about 1.6 us)
        0x4e, 0x71, 0x4e, 0x71, 0x4e, 0x71,
        0x11, 0xfc, 0, 0,    0xfa, 0x19,     // stopping must preserve elapsed expirations
        0x08, 0x38, 0, 5,    0xfa, 0x0b, 0x67, 0xfe,
        0x11, 0xfc, 0, 0,    0xfa, 0x07,     // clear pending before setting up the handler
        0x48, 0x7a, 0, 0x3e,                // pea handler(pc)
        0x3f, 0x3c, 0, 16, 0x3f, 0x3c, 0, 1, // timer data and control
        0x3f, 0x3c, 0, 0,  0x3f, 0x3c, 0, 31,
        0x4e, 0x4e,                         // trap #14
        0x4f, 0xef, 0, 12,                   // lea 12(sp),sp
        0x0c, 0xb8, 0, 1, 0, 0x7e, 0x01, 0x34, 0x66, 0xfe, // verify vector
        0x11, 0xfc, 0, 0x48, 0xfa, 0x17,    // start in software EOI mode
        0x11, 0xfc, 0, 0x20, 0xfa, 0x07,     // enable Timer A
        0x11, 0xfc, 0, 0x20, 0xfa, 0x13,     // unmask Timer A
        0x0c, 0x38, 0, 2, 0x21, 0x00, 0x65, 0xf8, // wait for two interrupts
        0x4e, 0x75,
        0x52, 0x38, 0x21, 0,                // addq.b #1,$2100.w
        0x11, 0xfc, 0, 0x40, 0xfa, 0x17,    // switch to automatic EOI without clearing ISRA
        0x4e, 0x73,
    };
    // clang-format on
    Binary::DataBuilder chunks;
    AppendChunk(chunks, "SCMU"sv);
    AppendChunk(chunks, "SCFR"sv, 5);
    AppendChunk(chunks, "SCDA"sv, Binary::View(replay));
    const auto data = MakeDisk("SC68 M2\0"sv, chunks).CaptureResult();
    const auto decoded = Formats::Multitrack::CreateSC68Decoder()->Decode(*data);
    Require(decoded != nullptr);
    const auto params = Parameters::Container::Create();
    const auto holder = Module::SC68::CreateFactory()->CreateModule(params, *decoded, Parameters::Container::Create());
    Require(holder != nullptr);
    Require(!holder->CreateRenderer(44100, params)->Render().empty());
  }

  class InterruptEnvironment : public Devices::M68K::Environment
  {
  public:
    void OnCycles(const Devices::M68K::Oscillator&) override {}

    uint32_t GetInterruptVector(uint_t) override
    {
      Cpu->SetIrqLevel(0);
      return 0x45;
    }

    Devices::M68K::Chip::Ptr Cpu;
  };

  void CheckReplayCallBudget()
  {
    const auto run = [](uint32_t budget) {
      constexpr auto replay = "\x4e\x75"sv;
      Binary::DataBuilder handler;
      for (unsigned idx = 0; idx != 64; ++idx)
      {
        handler.Add(be_uint16_t(0x4e71));  // NOP
      }
      handler.Add(be_uint16_t(0x4e73));  // RTE
      InterruptEnvironment env;
      env.Cpu = Devices::M68K::CreateChip(
          env, Module::AtariPlayer::CreateCpuParameters(Parameters::Container::Create()), 0x10000);
      auto& cpu = *env.Cpu;
      cpu.Load(0x200, Binary::View(replay.data(), replay.size()));
      cpu.Load(0x300, *handler.CaptureResult());
      cpu.WriteDword(0x45 * 4, 0x300);
      Require(cpu.ExecuteSubroutine(0x200, 0, 100, 16));
      cpu.SetIrqLevel(6);
      cpu.RunUntil(cpu.GetOscillator().GetCurrentTime() + Time::Microseconds(1));
      const auto before = cpu.GetOscillator().GetCurrentTick();
      const bool ok = cpu.ExecuteSubroutine(0x200, 0, budget, 16);
      return std::pair{ok, cpu.GetOscillator().GetCurrentTick() - before};
    };
    const auto [ok, cycles] = run(1000);
    Require(ok && cycles > 256);
    Require(!run(uint32_t(cycles - 1)).first);
  }

  void CheckRenderBoundaries()
  {
    // Five passes are slightly longer than 100 ms, but the tail alone may have no sample at 8 kHz.
    constexpr auto normal = "\x4e\x75\0\0\x4e\x75\0\0\x4e\x75"sv;
    // The play routine returns normally, but a DBRA loop makes each call longer than its pass.
    constexpr auto slow = "\x4e\x75\0\0\x4e\x75\0\0\x30\x3c\x5d\xc0\x51\xc8\xff\xfe\x4e\x75"sv;
    const auto params = Parameters::Container::Create();
    const auto makeRenderer = [&](StringView replay, uint32_t frames, uint_t rate) {
      Binary::DataBuilder chunks;
      AppendChunk(chunks, "SCMU"sv);
      AppendChunk(chunks, "SCFR"sv, frames);
      AppendChunk(chunks, "SCLP"sv, 1);
      AppendChunk(chunks, "SCDA"sv, replay);
      const auto data = MakeDisk("SC68 M2\0"sv, chunks).CaptureResult();
      const auto decoded = Formats::Multitrack::CreateSC68Decoder()->Decode(*data);
      Require(decoded != nullptr);
      const auto holder =
          Module::SC68::CreateFactory()->CreateModule(params, *decoded, Parameters::Container::Create());
      Require(holder != nullptr);
      return holder->CreateRenderer(rate, params);
    };
    const auto looped = makeRenderer(normal, 5, 8000);
    for (uint_t loop = 1; loop <= 16; ++loop)
    {
      Require(!looped->Render().empty() && looped->GetState().LoopCount == loop);
    }
    looped->SetPosition(Time::AtMillisecond(100));
    Require(looped->GetState().LoopCount == 1);
    Require(!looped->Render().empty() && looped->GetState().LoopCount == 2);
    const auto oneSample = makeRenderer(normal, 11, 11025);
    oneSample->SetPosition(Time::AtMillisecond(220));
    Require(oneSample->GetState().LoopCount == 0);
    Require(oneSample->Render().size() == 1 && oneSample->GetState().LoopCount == 1);
    const auto state = oneSample->GetState();
    oneSample->SetPosition(Time::AtMillisecond(221));
    Require(oneSample->GetState().At == state.At && oneSample->GetState().LoopCount == state.LoopCount);
    Require(oneSample->Render().empty());
    oneSample->SetPosition(Time::AtMillisecond(220));
    Require(oneSample->Render().size() == 1);
    const auto overrun = makeRenderer(slow, 5, 8000);
    Require(!overrun->Render().empty());
    for (uint_t step = 0; step != 8; ++step)
    {
      if (overrun->Render().empty())
      {
        Require(overrun->Render().empty());
        return;
      }
    }
    Require(false);
  }

  void CheckPartialDmaFrame()
  {
    // The last stereo frame starts at $2003; the right byte at the exclusive end is not audio.
    // clang-format off
    const unsigned char replay[] = {
        0x4e, 0x75, 0, 0, 0x4e, 0x75, 0, 0,
        0x21, 0xfc, 0x20, 0x20, 0x20, 0x20, 0x20, 0,
        0x11, 0xfc, 0, 0x80, 0x20, 4,
        0x11, 0xfc, 0, 0x20, 0x89, 5,
        0x11, 0xfc, 0, 0x20, 0x89, 0x11,
        0x11, 0xfc, 0, 4,    0x89, 0x13,
        0x11, 0xfc, 0, 0x80, 0x89, 0x21,
        0x11, 0xfc, 0, 1,    0x89, 1,
        0x0c, 0x38, 0, 1,    0x89, 0x0d, 0x66, 0xf8,
        0x11, 0xfc, 0, 0,    0x89, 0x21,
        0x4e, 0x75,
    };
    // clang-format on
    Binary::DataBuilder chunks;
    AppendChunk(chunks, "SCMU"sv);
    AppendChunk(chunks, "SCFR"sv, 1);
    AppendChunk(chunks, "SCDA"sv, Binary::View(replay));
    const auto data = MakeDisk("SC68 M2\0"sv, chunks).CaptureResult();
    const auto decoded = Formats::Multitrack::CreateSC68Decoder()->Decode(*data);
    Require(decoded != nullptr);
    const auto params = Parameters::Container::Create();
    const auto holder = Module::SC68::CreateFactory()->CreateModule(params, *decoded, Parameters::Container::Create());
    Require(holder != nullptr);
    const auto pcm = holder->CreateRenderer(44100, params)->Render();
    bool partial = false;
    for (const auto sample : pcm)
    {
      Require(sample.Right() >= 0);
      partial |= sample.Left() > 0 && sample.Right() == 0;
    }
    Require(partial);
  }

  void CheckFallbackTraversals()
  {
    const auto params = Parameters::Container::Create();
    const auto factory = Module::SC68::CreateFactory();
    const auto duration = [&](uint32_t seconds, bool explicitTime, bool explicitTraversals) {
      Binary::DataBuilder chunks;
      AppendChunk(chunks, "SCMU"sv);
      if (explicitTraversals)
      {
        AppendChunk(chunks, "SCLP"sv, 2);
      }
      else
      {
        AppendChunk(chunks, "SCLF"sv, 500);
      }
      if (explicitTime)
      {
        AppendChunk(chunks, "SCTI"sv, seconds);
      }
      AppendChunk(chunks, "SCDA"sv, "\x4e\x75\0\0\x4e\x75\0\0\x4e\x75"sv);
      const auto data = MakeDisk("SC68 M2\0"sv, chunks).CaptureResult();
      const auto decoded = Formats::Multitrack::CreateSC68Decoder()->Decode(*data);
      Require(decoded != nullptr);
      const auto holder = factory->CreateModule(params, *decoded, Parameters::Container::Create());
      Require(holder != nullptr);
      return holder->GetModuleInformation().Duration.Get();
    };
    params->SetValue(Parameters::ZXTune::Core::Plugins::DefaultDuration::Key, Parameters::IntType(1));
    Require(duration(1, false, true) == 2000 && duration(1, true, true) == 2000);
    params->SetValue(Parameters::ZXTune::Core::Plugins::DefaultDuration::Key, Parameters::IntType(60));
    Require(duration(60, false, false) == 60016 && duration(60, true, false) == 60016);
  }
}  // namespace Test

int main()
{
  try
  {
    Test::CheckValid("SC68 M2\0"sv);
    Test::CheckValid("SC68 Music-file / (c) (BeN)jamin Gerard / SasHipA-Dev  \0"sv);
    Test::CheckInvalid();
    Test::CheckPlayback();
    Test::CheckDmaCompletions();
    Test::CheckXbtimer();
    Test::CheckReplayCallBudget();
    Test::CheckRenderBoundaries();
    Test::CheckPartialDmaFrame();
    Test::CheckFallbackTraversals();
    std::cout << "SC68 parser and playback checks passed\n";
  }
  catch (const std::exception& e)
  {
    std::cerr << e.what() << '\n';
    return 1;
  }
}
