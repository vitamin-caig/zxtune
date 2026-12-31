#include "module/players/external/adplug.h"
#include "module/players/external/adplug_cmf.h"

#include "binary/container_factories.h"
#include "formats/chiptune/common/container.h"
#include "module/attributes.h"

#include "3rdparty/adplug/src/cmf.h"
#include "3rdparty/adplug/src/protrack.h"
#include "3rdparty/adplug/src/rad2.h"
#include "3rdparty/vgm/emu/SoundDevs.h"
#include "3rdparty/vgm/emu/SoundEmu.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <iostream>
#include <span>
#include <stdexcept>
#include <vector>

namespace AdPlugTest
{
  using Module::AdPlug::CmfPrefixSize;
  constexpr auto Name = "probe.cmf";
  // A synthetic single-note signal with leading silence and a release interval.
  constexpr unsigned char Fixture[] = {
      'C', 'T', 'M', 'F', 1, 1, 40, 0, 56, 0,    32, 0, 128,  0,  0,   0,  0,    0,    0,  0,  1,    0,    0,    0,
      0,   0,   0,   0,   0, 0, 0,  0, 0,  0,    0,  0, 1,    0,  0,   0,  0x21, 0x21, 63, 0,  0xf0, 0xf0, 0x08, 0x08,
      0,   0,   1,   0,   0, 0, 0,  0, 1,  0xc0, 0,  0, 0x90, 60, 127, 31, 0x80, 60,   0,  32, 0xff, 0x2f, 0,
  };

  void Check(bool valid, const char* message)
  {
    if (!valid)
    {
      throw std::runtime_error(message);
    }
  }

  class MemoryStream : public binistream
  {
  public:
    explicit MemoryStream(std::span<const unsigned char> bytes)
      : Bytes(bytes)
      , Size(static_cast<long>(bytes.size()))
    {
      setFlag(BigEndian, false);
    }

    void seek(long offset, Offset mode) override
    {
      const long base = mode == End ? Size : mode == Add ? Position : 0;
      if (offset < -base || offset > Size - base)
      {
        err |= Eof;
      }
      Position = base + std::clamp(offset, -base, Size - base);
    }

    long pos() override
    {
      return Position;
    }

  private:
    Byte getByte() override
    {
      if (Position == Size)
      {
        err |= Eof;
        return 0;
      }
      return Bytes[Position++];
    }

    const std::span<const unsigned char> Bytes;
    const long Size;
    long Position = 0;
  };

  class MemoryProvider : public CFileProvider
  {
  public:
    MemoryProvider(std::span<const unsigned char> bytes, std::size_t expectedSize)
      : Bytes(bytes)
      , ExpectedSize(expectedSize)
    {}

    binistream* open(std::string name) const override
    {
      if (name != Name)
      {
        return nullptr;
      }
      Check(Bytes.size() == ExpectedSize, "wrong stream size passed to AdPlug");
      return new MemoryStream(Bytes);
    }

    void close(binistream* stream) const override
    {
      delete stream;
    }

  private:
    const std::span<const unsigned char> Bytes;
    const std::size_t ExpectedSize;
  };

  class Opl : public Copl
  {
  public:
    explicit Opl(unsigned rate)
    {
      const DEV_GEN_CFG config{0, DEVRI_SRMODE_CUSTOM, 0, 3579545, rate};
      Check(SndEmu_Start(DEVID_YM3812, &config, &Device) == EERR_OK, "OPL2 start");
      SndEmu_FreeDevLinkData(&Device);
      void* write = nullptr;
      if (Device.sampleRate != rate
          || SndEmu_GetDeviceFunc(Device.devDef, RWF_WRITE | RWF_REGISTER, DEVRW_A8D8, 0, &write) != EERR_OK)
      {
        SndEmu_Stop(&Device);
        throw std::runtime_error("OPL2 rate or write interface");
      }
      WritePort = reinterpret_cast<DEVFUNC_WRITE_A8D8>(write);
    }

    Opl(const Opl&) = delete;
    Opl& operator=(const Opl&) = delete;

    ~Opl() override
    {
      SndEmu_Stop(&Device);
    }

    void write(int reg, int val) override
    {
      WritePort(Device.dataPtr, 0, reg);
      WritePort(Device.dataPtr, 1, val);
      if (reg == 0xb0)
      {
        const bool keyOn = (val & 0x20) != 0;
        if (keyOn != KeyOn)
        {
          KeyChanges.push_back(Frames);
          KeyOn = keyOn;
        }
      }
    }

    void init() override
    {
      Device.devDef->Reset(Device.dataPtr);
      Frames = 0;
      KeyChanges.clear();
      KeyOn = false;
    }

    void Render(std::span<DEV_SMPL> left, std::span<DEV_SMPL> right)
    {
      DEV_SMPL* outputs[] = {left.data(), right.data()};
      Device.devDef->Update(Device.dataPtr, left.size(), outputs);
      Frames += left.size();
    }

    std::vector<unsigned> KeyChanges;

  private:
    DEV_INFO Device{};
    DEVFUNC_WRITE_A8D8 WritePort = nullptr;
    unsigned Frames = 0;
    bool KeyOn = false;
  };

  struct Playback
  {
    Playback(unsigned rate, unsigned block, std::span<const unsigned char> candidate = Fixture,
             std::size_t expectedSize = sizeof(Fixture))
      : Chip(rate)
      , Rate(rate)
      , Block(block)
    {
      const auto size = CmfPrefixSize(candidate);
      Check(size != 0, "CMF source span");
      Check(Player.load(Name, MemoryProvider(candidate.first(size), expectedSize)), "CMF load");
    }

    bool Next()
    {
      if (Finished)
      {
        return false;
      }
      if (Left.size() == Target)
      {
        if (!First && !Player.update())
        {
          Finished = true;
          return false;
        }
        First = false;
        const float refresh = Player.getrefresh();
        Check(std::isfinite(refresh) && refresh > 0, "CMF refresh");
        ExactFrames += double(Rate) / refresh;
        Check(ExactFrames <= Rate, "unexpected duration for probe");
        Target = std::llround(ExactFrames);
      }
      const auto start = Left.size();
      const auto count = std::min<std::size_t>(Block, Target - start);
      Left.resize(start + count);
      Right.resize(start + count);
      if (count)
      {
        Chip.Render(std::span(Left).subspan(start), std::span(Right).subspan(start));
      }
      return true;
    }

    void Reset()
    {
      Player.rewind(0);
      Left.clear();
      Right.clear();
      ExactFrames = 0;
      Target = 0;
      First = true;
      Finished = false;
    }

    Opl Chip;
    CcmfPlayer Player{&Chip};
    const unsigned Rate;
    const unsigned Block;
    std::vector<DEV_SMPL> Left;
    std::vector<DEV_SMPL> Right;
    double ExactFrames = 0;
    std::size_t Target = 0;
    bool First = true;
    bool Finished = false;
  };

  void Finish(Playback& playback)
  {
    while (playback.Next())
    {}
  }

  void CheckOutput(const Playback& reference)
  {
    const auto rate = reference.Rate;
    const unsigned noteOn = (rate + 64) / 128;
    Check(reference.Chip.KeyChanges == std::vector<unsigned>{noteOn, rate / 4}, "key timing/order");
    Check(reference.Left.size() == rate / 2, "duration");
    Check(reference.Left == reference.Right, "dual-mono output");
    const auto samples = std::span(reference.Left);
    const auto audible = [](auto value) { return value != 0; };
    Check(!std::ranges::any_of(samples.first(noteOn), audible), "audible lead-in");
    Check(std::ranges::any_of(samples.subspan(noteOn, rate / 4 - noteOn), audible), "silent keyed interval");
    std::cout << rate << " Hz: " << samples.size() << " frames; key on/off at " << noteOn << '/' << rate / 4 << '\n';
  }

  void CheckSame(const Playback& playback, const Playback& reference)
  {
    Check(playback.Left == reference.Left && playback.Right == reference.Right, "different audio");
    Check(playback.Chip.KeyChanges == reference.Chip.KeyChanges, "different key timing");
  }

  void CheckBoundary(const Playback& reference, std::vector<unsigned char> file)
  {
    const auto size = file.size();
    Check(CmfPrefixSize(file) == size, "exact source size");
    Playback exact(reference.Rate, reference.Block, file, size);
    Finish(exact);
    CheckSame(exact, reference);

    file.insert(file.end(), {0xde, 0xad, 0xbe, 0xef});
    file.insert(file.end(), std::begin(Fixture), std::end(Fixture));
    Check(CmfPrefixSize(file) == size, "source size includes suffix");
    Check(CmfPrefixSize(std::span(file).subspan(size + 4)) == sizeof(Fixture), "second CMF source size");
    Playback embedded(reference.Rate, reference.Block, file, size);
    Finish(embedded);
    CheckSame(embedded, exact);
  }

  void TestBoundaries(const Playback& reference)
  {
    const std::span fixture(Fixture);
    CheckBoundary(reference, {fixture.begin(), fixture.end()});
    for (std::size_t size = 0; size < fixture.size(); ++size)
    {
      Check(CmfPrefixSize(fixture.first(size)) == 0, "truncated CMF has source size");
    }

    std::vector<unsigned char> v10(fixture.begin(), fixture.end());
    v10[4] = 0;
    v10[6] -= 3;
    v10[8] -= 3;
    v10.erase(v10.begin() + 37, v10.begin() + 40);
    CheckBoundary(reference, v10);

    std::vector<unsigned char> running(fixture.begin(), fixture.end());
    const auto noteOff = running.begin() + running[8] + 8;
    *(noteOff + 2) = 0;
    running.erase(noteOff);
    CheckBoundary(reference, running);

    std::vector<unsigned char> multiByte(fixture.begin(), fixture.end());
    const auto deltaOffset = multiByte[8] + 7;
    multiByte.insert(multiByte.begin() + deltaOffset, 0x80);
    CheckBoundary(reference, multiByte);
    Check(CmfPrefixSize(std::span(multiByte).first(deltaOffset + 1)) == 0, "incomplete multi-byte delta");

    std::vector<unsigned char> tagged(fixture.begin(), fixture.end());
    tagged.insert(tagged.begin() + 40, {'T', 0});
    tagged[14] = 40;
    tagged[6] += 2;
    tagged[8] += 2;
    CheckBoundary(reference, tagged);
    Playback withTag(reference.Rate, reference.Block, tagged, tagged.size());
    Check(withTag.Player.gettitle() == "T", "tag lost on bounded open");
    tagged[14] = static_cast<unsigned char>(tagged.size());
    tagged.insert(tagged.end(), {'X', 0});
    Check(CmfPrefixSize(tagged) == 0, "tag claims suffix");
  }

  class OplTrace : public Copl
  {
  public:
    void write(int reg, int val) override
    {
      Check(getchip() == 0, "write outside OPL2 bank");
      Check(reg >= 0 && reg <= 0xff, "invalid OPL2 register");
      if (reg == 0xb0 && bool(val & 0x20) != KeyOn)
      {
        KeyOn = !KeyOn;
        KeyChanges.push_back(Tick);
      }
    }

    void init() override {}

    unsigned Tick = 0;
    std::vector<unsigned> KeyChanges;

  private:
    bool KeyOn = false;
  };

  Module::Holder::Ptr Load(Binary::View bytes, const Module::ExternalParsingFactory::Ptr& factory)
  {
    const auto data = Binary::CreateContainer(bytes);
    const auto input = Formats::Chiptune::CreateKnownCrcContainer(data, 0);
    return factory->CreateModule({}, *input, Parameters::Container::Create());
  }

  void TestRad(bool slowTimer, unsigned char speed)
  {
    constexpr unsigned char header[] = {
        'R', 'A',  'D',  ' ', 'b', 'y',  ' ',  'R', 'E', 'A', 'L', 'i', 'T', 'Y', '!', '!', 0x10,
        2,                                                             // speed: two ticks per row
        1,   0x21, 0x21, 63,  0,   0xf0, 0xf0, 8,   8,   0,   0,   0,  // one instrument
        0,   1,    0,                                                  // instrument terminator and one order
    };
    const unsigned char rows[] = {
        0,    0x80, 0x41, 0x10,         // key on at row 0
        1,    0x80, 0,    0x0f, speed,  // change speed at row 1
        0xbf, 0x80, 0x0f, 0,            // key off at row 63
    };
    constexpr auto patternTable = sizeof(header);
    constexpr auto pattern = patternTable + 2 * 32;
    std::array<unsigned char, pattern + sizeof(rows)> file{};
    std::ranges::copy(header, file.begin());
    if (slowTimer)
    {
      file[17] |= 0x40;
    }
    file[patternTable] = static_cast<unsigned char>(pattern);
    std::ranges::copy(rows, file.begin() + pattern);

    OplTrace trace;
    Crad2Player player(&trace);
    Check(!player.load(Name, MemoryProvider(std::span(file).first(15), 15)), "RAD truncated signature");
    Check(player.load(Name, MemoryProvider(file, file.size())), "RAD load");
    Check(player.getrefresh() == (slowTimer ? 18.2f : 50.0f), "RAD refresh");
    const unsigned ticksPerRow = speed ? speed : 256;
    const unsigned end = 2 + 63 * ticksPerRow;
    for (int pass = 0; pass != 2; ++pass)
    {
      player.rewind(0);
      trace.KeyChanges.clear();
      for (trace.Tick = 0; trace.Tick != end; ++trace.Tick)
      {
        Check(player.update(), "RAD ended before the final row completed");
        const auto row = trace.Tick < 2 ? 0 : 1 + (trace.Tick - 2) / ticksPerRow;
        const auto quirk = trace.Tick < 2 ? trace.Tick : (trace.Tick - 2) % ticksPerRow;
        Check(player.getorder() == 0 && player.getpattern() == 0 && player.getrow() == row
                  && player.gettick() == quirk && player.getspeed() == (row ? ticksPerRow : 2),
              "RAD played row or tick");
      }
      Check(!player.update(), "RAD did not stop at the repeat boundary");
      Check(trace.KeyChanges == std::vector<unsigned>{0, end - ticksPerRow}, "RAD key timing");
    }

    if (!slowTimer && speed == 3)
    {
      const auto holder = Load({file.data(), file.size()}, Module::AdPlug::CreateRadFactory());
      Check(holder != nullptr, "RAD holder");
      const auto layout = holder->GetModuleInformation().Track;
      Check(layout && layout->ChannelsCount == 9 && layout->PositionsCount == 1 && layout->LoopPosition == 0,
            "RAD layout");
      const auto renderer = holder->CreateRenderer(48000, {});
      const auto checkState = [&](unsigned row, unsigned tick, unsigned tempo, unsigned channels) {
        const auto track = renderer->GetState().Track;
        Check(track && track->Position == 0 && track->Pattern == 0 && track->Line == row && track->Quirk == tick
                  && track->Tempo == tempo && track->Channels == channels,
              "live RAD state at PCM boundary");
      };
      checkState(0, 0, 2, 1);
      renderer->SetPosition(Time::AtMillisecond(20));
      checkState(0, 1, 2, 1);
      checkState(0, 1, 2, 1);
      renderer->SetPosition(Time::AtMillisecond(40));
      checkState(1, 0, 3, 1);
      renderer->SetPosition(Time::AtMillisecond((end - ticksPerRow) * 20));
      checkState(63, 0, 3, 0);
      while (renderer->GetState().LoopCount == 0)
      {
        Check(!renderer->Render().empty(), "live RAD ended without looping");
      }
      checkState(0, 0, 2, 1);
      renderer->Reset();
      checkState(0, 0, 2, 1);

      std::vector<unsigned char> jump(file.begin(), file.end());
      jump[patternTable - 2] = 2;
      jump[patternTable - 1] = 0x81;
      jump.insert(jump.begin() + patternTable, 0);
      jump[patternTable + 1] = pattern + 1;
      const auto jumped = Load(jump, Module::AdPlug::CreateRadFactory());
      Check(jumped != nullptr, "RAD jump holder");
      const auto jumpLayout = jumped->GetModuleInformation().Track;
      const auto jumpTrack = jumped->CreateRenderer(48000, {})->GetState().Track;
      Check(jumpLayout && jumpLayout->PositionsCount == 2 && jumpLayout->LoopPosition == 1
                && jumpTrack && jumpTrack->Position == 1 && jumpTrack->Pattern == 0 && jumpTrack->Line == 0,
            "RAD first order jump");
    }
  }

  class TrackerProbe : public CmodPlayer
  {
  public:
    TrackerProbe(Copl& chip, bool stop, bool delay = false)
      : CmodPlayer(&chip)
    {
      bpm = 125;
      nop = length = 2;
      restartpos = 0;
      order[0] = 0;
      order[1] = 1;
      init_trackord();
      if (delay)
      {
        tracks[0][0].command = 29;
        tracks[0][0].param2 = 2;
      }
      if (stop)
      {
        tracks[0][63].command = 15;
        tracks[1][63].command = 15;
        tracks[1][63].param2 = 2;
      }
      rewind(0);
    }

    bool load(const std::string&, const CFileProvider&) override
    {
      return false;
    }

    std::string gettype() override
    {
      return "tracker probe";
    }
  };

  void TestTrackerPosition()
  {
    for (const bool stop : {false, true})
    {
      OplTrace trace;
      TrackerProbe player(trace, stop);
      const unsigned end = stop ? 63 * 6 + 1 : 2 * 64 * 6;
      for (unsigned tick = 0; tick != end; ++tick)
      {
        Check(player.update(), "tracker ended early");
        Check(player.getorder() == tick / 384 && player.getpattern() == tick / 384
                  && player.getrow() == (tick / 6) % 64 && player.gettick() == tick % 6,
              "tracker position does not describe the active row");
      }
      Check(!player.update(), "tracker did not stop");
      Check(player.getorder() == (end - 1) / 384 && player.getpattern() == (end - 1) / 384 && player.getrow() == 63,
            "tracker lost the last played position");
    }
    OplTrace trace;
    TrackerProbe delayed(trace, false, true);
    for (unsigned tick = 0; tick < 8; ++tick)
    {
      Check(delayed.update() && delayed.getrow() == 0 && delayed.gettick() == tick, "tracker delayed tick");
    }
    Check(delayed.update() && delayed.getrow() == 1 && delayed.gettick() == 0, "tracker row after delay");
  }

  Module::Holder::Ptr LoadRaw(Binary::View bytes)
  {
    return Load(bytes, Module::AdPlug::CreateRawFactory());
  }

  void TestCmfMinimumDuration()
  {
    std::vector<uint8_t> file(std::begin(Fixture), std::begin(Fixture) + 56);
    file[12] = 0xb8;
    file[13] = 0x0b;  // 3000 Hz: three individually rounded ticks should still make 1 ms.
    file.insert(file.end(), {1, 0xc0, 0, 0, 0x90, 60, 127, 1, 0x80, 60, 0, 1, 0xff, 0x2f, 0});
    const auto holder = Load(file, Module::AdPlug::CreateCmfFactory());
    Check(holder && holder->GetModuleInformation().Duration.Get() == 1, "exact 1 ms CMF rejected");
  }

  void TestTruncatedAmd()
  {
    std::vector<uint8_t> file(1072);
    file[932] = 1;  // One order with one pattern, both at index zero.
    constexpr uint8_t signature[] = {'M', 'a', 'D', 'o', 'K', 'a', 'N', '9', '6', 0x11};
    std::ranges::copy(signature, file.begin() + 1062);
    file.insert(file.end(), 18, 0);  // Map all channels to track zero.
    file.insert(file.end(), {1, 0, 0, 0, 0xbf, 0, 0x10, 0x18});
    const auto factory = Module::AdPlug::CreateAmdFactory();
    Check(Load(file, factory) != nullptr, "live AMD rejected complete final track");
    file.pop_back();  // Missing note byte on row 63 of the last declared track.
    Check(!Load(file, factory), "live AMD accepted truncated final row");
  }

  void TestMacsOperaTracking()
  {
    std::vector<uint8_t> file{'A', '.', 'H', '.', 0, 0, 0};
    for (unsigned order = 1; order < 99; ++order)
    {
      file.insert(file.end(), {99, 0});
    }
    file.insert(file.end(), {1, 0, 1, 0, 0, 0, 0, 0, 0, 8, 24, 0, 127, 0, 63, 8, 4, 0, 127, 0, 0xff});
    const auto holder = Load(file, Module::AdPlug::CreateMacsOperaFactory());
    Check(holder != nullptr, "MCS holder");
    const auto layout = holder->GetModuleInformation().Track;
    Check(layout && layout->ChannelsCount == 9 && layout->PositionsCount == 1 && layout->LoopPosition == 0,
          "MCS layout");
    const auto renderer = holder->CreateRenderer(48000, {});
    const auto checkState = [&](unsigned row, unsigned channels) {
      const auto track = renderer->GetState().Track;
      Check(track && track->Position == 0 && track->Pattern == 0 && track->Line == row && track->Quirk == 0
                && track->Tempo == 1 && track->Channels == channels,
            "live MCS played row");
    };
    checkState(0, 1);
    renderer->SetPosition(Time::AtMillisecond(3462));
    checkState(63, 0);

    file[207] = 1;
    file.insert(file.begin() + 211, {0, 0, 24, 0, 127, 0});
    const auto rhythm = Load(file, Module::AdPlug::CreateMacsOperaFactory());
    Check(rhythm != nullptr, "MCS rhythm holder");
    const auto rhythmLayout = rhythm->GetModuleInformation().Track;
    const auto rhythmTrack = rhythm->CreateRenderer(48000, {})->GetState().Track;
    Check(rhythmLayout && rhythmLayout->ChannelsCount == 11 && rhythmTrack && rhythmTrack->Channels == 2,
          "MCS mixed melodic and rhythm channels");
  }

  void TestRawDurationBounds()
  {
    const auto load = [](unsigned ticks, unsigned divider, unsigned extraTicks) {
      std::vector<uint8_t> raw{'R', 'A', 'W', 'A', 'D', 'A', 'T', 'A', uint8_t(divider), uint8_t(divider >> 8)};
      const auto addWait = [&](unsigned count) {
        while (count)
        {
          const auto delay = std::min(count, 255u);
          raw.insert(raw.end(), {uint8_t(delay), 0});
          count -= delay;
        }
      };
      addWait(ticks);
      if (extraTicks)
      {
        raw.insert(raw.end(), {0, 2, 5, 0});
        addWait(extraTicks);
      }
      raw.insert(raw.end(), {0xff, 0xff});
      return LoadRaw(raw);
    };

    Check(!load(1193, 1, 0), "live RAW accepted duration below 1 ms");
    Check(load(1194, 1, 0) != nullptr, "live RAW rejected duration above 1 ms");
    const auto nearHalfMillis = load(4176, 1, 0);
    Check(nearHalfMillis && nearHalfMillis->GetModuleInformation().Duration.Get() == 3, "live RAW rounded twice");
    Check(load(17478, 40960, 1823) != nullptr, "live RAW rejected duration below the cap");
    Check(load(17478, 40960, 1824) != nullptr, "live RAW rejected duration at the cap");
    Check(load(2796515, 256, 32) != nullptr, "live RAW rejected exact cap after rounding up");
    Check(!load(17478, 40960, 1825), "live RAW accepted duration above the cap");
  }

  void TestLivePlayback()
  {
    constexpr unsigned char raw[] = {
        'R', 'A', 'W', 'A', 'D', 'A', 'T', 'A', 0xff, 0xff,
        0x21, 0x20, 0xe1, 0x23, 63, 0x40, 0, 0x43, 0xf0, 0x60, 0xf0, 0x63,
        8, 0x80, 8, 0x83, 0x57, 0xa0, 0x31, 0xb0, 8, 0, 0x90, 0xa0, 8, 0, 0xff, 0xff,
    };
    auto holder = LoadRaw({raw, sizeof(raw)});
    Check(holder != nullptr, "live RAW load");
    constexpr unsigned rate = 48000;
    const auto finishPass = [](Module::Renderer& player) {
      std::vector<Sound::Sample> result;
      const auto loop = player.GetState().LoopCount;
      while (player.GetState().LoopCount == loop)
      {
        const auto chunk = player.Render();
        Check(!chunk.empty() && result.size() + chunk.size() <= rate, "live RAW did not finish a bounded pass");
        result.insert(result.end(), chunk.begin(), chunk.end());
      }
      Check(player.GetState().At.Get() == 0, "live RAW did not return to time zero");
      return result;
    };

    auto first = holder->CreateRenderer(rate, {});
    auto second = holder->CreateRenderer(rate, {});
    Check(!holder->GetModuleInformation().Track && !first->GetState().Track, "RAW must remain untracked");
    holder.reset();
    const auto expected = finishPass(*first);
    Check(std::ranges::any_of(expected, [](auto sample) { return sample != Sound::Sample{}; }), "live RAW is silent");
    Check(finishPass(*first) == expected, "live RAW loop changed PCM");

    const auto checkTag = [&](std::initializer_list<uint8_t> prefix, unsigned length, auto key) {
      std::vector<uint8_t> tagged(std::begin(raw), std::end(raw));
      tagged.insert(tagged.end(), prefix);
      tagged.insert(tagged.end(), length, 'X');
      const auto track = LoadRaw(tagged);
      Check(track != nullptr, "live RAW tagged file rejected");
      const auto value = Parameters::GetString(*track->GetModuleProperties(), key);
      if (value != std::string(length, 'X'))
      {
        std::cerr << key << ": expected " << length << " bytes, got " << value.size() << '\n';
        throw std::runtime_error("live RAW tag metadata");
      }
      Check(finishPass(*track->CreateRenderer(rate, {})) == expected, "live RAW tag changed PCM");
    };
    checkTag({0x1a}, 40, Module::ATTR_TITLE);
    checkTag({0x1a, 0, 0x1b}, 40, Module::ATTR_AUTHOR);
    checkTag({0x1a, 0}, 60, Module::ATTR_AUTHOR);
    checkTag({0x1a, 0, 0x1c}, 1023, Module::ATTR_COMMENT);
    checkTag({0}, 1023, Module::ATTR_COMMENT);
    checkTag({0}, 7, Module::ATTR_COMMENT);

    std::vector<uint8_t> tagged(std::begin(raw), std::end(raw));
    tagged.push_back(0x1a);
    tagged.insert(tagged.end(), 40, 'T');
    tagged.insert(tagged.end(), {0, 0x1b});
    tagged.insert(tagged.end(), 40, 'A');
    tagged.insert(tagged.end(), {0, 0x1c, 'C', 0});
    const auto allTags = LoadRaw(tagged);
    Check(allTags != nullptr, "live RAW tagged file rejected");
    const auto props = allTags->GetModuleProperties();
    Check(Parameters::GetString(*props, Module::ATTR_TITLE) == std::string(40, 'T')
              && Parameters::GetString(*props, Module::ATTR_AUTHOR) == std::string(40, 'A')
              && Parameters::GetString(*props, Module::ATTR_COMMENT) == "C",
          "capped RAW fields hid later tags");

    const auto prefix = second->Render();
    Check(std::ranges::equal(prefix, std::span(expected).first(prefix.size())), "second renderer starts differently");
    const auto checkSeek = [&](unsigned millis, bool forward) {
      Check(!first->Render().empty(), "live RAW active before seek");
      const auto from = first->GetState().At.Get();
      Check(from != millis && (from < millis) == forward, "live RAW seek direction");
      first->SetPosition(Time::AtMillisecond(millis));
      Check(first->GetState().At.Get() == millis && first->GetState().LoopCount == 0, "live RAW seek state");
      const auto suffix = std::span(expected).subspan(millis * (rate / 1000));
      Check(std::ranges::equal(finishPass(*first), suffix), "live RAW seek changed PCM");
    };
    checkSeek(125, true);
    checkSeek(10, false);
    Check(!first->Render().empty() && first->GetState().At.Get() != 0, "live RAW active before reset");
    first->Reset();
    Check(finishPass(*first) == expected, "live RAW reset changed PCM");
    Check(std::ranges::equal(finishPass(*second), std::span(expected).subspan(prefix.size())), "renderers interfere");
  }

  void Test()
  {
    Playback reference44100(44100, 44100);
    Finish(reference44100);
    CheckOutput(reference44100);
    TestBoundaries(reference44100);
    Playback reference48000(48000, 48000);
    Finish(reference48000);
    CheckOutput(reference48000);

    Playback first(44100, 127);
    Playback second(48000, 251);
    while (first.Next() | second.Next())
    {}
    CheckSame(first, reference44100);
    CheckSame(second, reference48000);
    first.Reset();
    Finish(first);
    CheckSame(first, reference44100);
    TestRad(false, 3);
    TestRad(true, 3);
    TestRad(false, 0);
    TestTrackerPosition();
    TestCmfMinimumDuration();
    TestTruncatedAmd();
    TestMacsOperaTracking();
    TestRawDurationBounds();
    TestLivePlayback();
  }
}  // namespace AdPlugTest

int main()
try
{
  AdPlugTest::Test();
}
catch (const std::exception& failure)
{
  std::cerr << failure.what() << '\n';
  return 1;
}
