/**
 *
 * @file
 *
 * @brief  OpenMPT module player test
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/players/external/openmpt.h"
#include "module/players/pipeline.h"

#include "binary/container_factories.h"
#include "binary/data_builder.h"
#include "module/attributes.h"
#include "module/holder.h"
#include "module/renderer.h"
#include "parameters/container.h"
#include "sound/parameters.h"
#include "time/instant.h"

#include "string_view.h"
#include "types.h"

#include <algorithm>
#include <cmath>
#include <fstream>
#include <iostream>
#include <memory>
#include <stdexcept>
#include <string>

namespace
{
  constexpr uint_t SAMPLE_RATE = 48000;
  constexpr uint_t CHUNK_DURATION_MS = 100;

  // Signatures from the production plugin descriptions in openmpt_base.cpp
  constexpr auto MOD_FORMAT =
      "?{1080}"
      "('M      |'P|'N|'L|'F|'N|'O   |'C   |'M|'8|'F   |'F|'E|'1-'9|'0-'9|'T)"
      "('.|'!|'&|'A|'S|'A|'E|'.|'C|'K|'D   |00   |'A   |'L|'X|'C   |'0-'9|'D)"
      "('K      |'T|'M|'R|'S|'T|'T   |'8|'6|00   |'0   |'T|'O|'H   |'C   |'Z)"
      "('.|'!   |'T|'S|'D|'T|'.|'A   |'1   |00   |'4-'8|'4-'9|'N   |'H|'N|'4-'9)"sv;
  constexpr auto S3M_FORMAT = "?{28}?10???{10}01|02 00'S'C'R'M"sv;
  constexpr auto IT_FORMAT = "'I | 't'M | 'p'P | 'm'M | '."sv;
  constexpr auto XM_FORMAT = "'E'x't'e'n'd'e'd' 'M'o'd'u'l'e':' "sv;

  struct SampleInfo
  {
    StringView Name;
    StringView Id;
    StringView Format;
    StringView Title;
    StringView Author;
    StringView Program;
    StringView Date;
    StringView Comment;
    StringView Strings;
    uint_t Channels = 0;
    uint_t Positions = 0;
    uint_t LoopPosition = 0;
    uint_t DurationMs = 0;
    uint_t LoopDurationMs = 0;
    StringView FirstChannel;
    StringView LastChannel;
  };

  const SampleInfo SAMPLES[] = {
      {.Name = "test.mod"sv,
       .Id = "MOD"sv,
       .Format = MOD_FORMAT,
       .Title = "MOD_Test___________X"sv,
       .Author = ""sv,
       .Program = "Generic ProTracker or compatible"sv,
       .Date = ""sv,
       .Comment = ""sv,
       .Strings = "Sample_1_____________X\n"
                  "OpenMPT Module Loader\n"
                  "Test Suite Version 1"sv,
       .Channels = 4,
       .Positions = 4,
       .LoopPosition = 0,
       .DurationMs = 2040,
       .LoopDurationMs = 1800,
       .FirstChannel = "MOD 1"sv,
       .LastChannel = "MOD 4"sv},
      {.Name = "test.s3m"sv,
       .Id = "S3M"sv,
       .Format = S3M_FORMAT,
       .Title = "S3M_Test__________________X"sv,
       .Author = ""sv,
       .Program = "OpenMPT 1.32.00.32"sv,
       .Date = ""sv,
       .Comment = ""sv,
       .Strings = "Sample_1__________________X\n"
                  "Empty\n"
                  "Stereo / 16-Bit\n"
                  "adlib"sv,
       .Channels = 4,
       .Positions = 5,
       .LoopPosition = 0,
       .DurationMs = 1231392,
       .LoopDurationMs = 1231392,
       .FirstChannel = "S3M 1"sv,
       .LastChannel = "S3M 4"sv},
      {.Name = "test.mptm"sv,
       .Id = "IT"sv,
       .Format = IT_FORMAT,
       .Title = "First Sequence"sv,
       .Author = "Tester"sv,
       .Program = "OpenMPT 1.33.00.12 (test build)"sv,
       .Date = "2025-09-02T21:36:34"sv,
       .Comment = "OpenMPT Module Loader Test Suite\n"
                  "Version 17\n"
                  "by Saga Musix\n"
                  "Version History\n"
                  "---------------\n"
                  "Version 17\n"
                  "Added pattern colors\n"
                  "Version 16\n"
                  "Shortened first extended envelope to test for alignment issues and added a custom tuning\n"
                  "Version 15\n"
                  "Added tests for min/max and special notes in pattern data\n"
                  "Version 14\n"
                  "Added tests for sample map instrument extension (sample references > 255)\n"
                  "Version 13\n"
                  "Added per-sequence default tempo / speed tests\n"
                  "Version 12\n"
                  "Some instrument extensions that are only written conditionally are now tested\n"
                  "Version 11\n"
                  "Channel colors\n"
                  "Version 10\n"
                  "Per-sequence restart position\n"
                  "Version 9\n"
                  "Tempo Swing\n"
                  "Version 9\n"
                  "Fixed point tempo\n"
                  "Version 8\n"
                  "Added song artist and global resampling mode\n"
                  "Version 7\n"
                  "Added sample cues\n"
                  "Version 6\n"
                  "Added external sample\n"
                  "Version 5\n"
                  "Added pitch wheel depth to instrument settings\n"
                  "Version 4\n"
                  "Increased number of channels to test ChnS extension, duplicated instrument\n"
                  "to check extended instrument property decoding\n"
                  "Version 3\n"
                  "Added Stereo / 16-Bit and empty sample, poly aftertouch macro\n"
                  "Version 2\n"
                  "Changed PC note, added normal pattern command\n"
                  "Version 1\n"
                  "initial test suite"sv,
       .Strings = "Stereo / 16-Bit\n"
                  "Empty\n"
                  "Overridden Name"sv,
       .Channels = 70,
       .Positions = 3,
       .LoopPosition = 1,
       .DurationMs = 6038,
       .LoopDurationMs = 6038,
       .FirstChannel = "First Channel"sv,
       .LastChannel = "Last Channel______X"sv},
      {.Name = "test.xm"sv,
       .Id = "XM"sv,
       .Format = XM_FORMAT,
       .Title = "Test Module"sv,
       .Author = ""sv,
       .Program = "OpenMPT 1.32.00.32"sv,
       .Date = ""sv,
       .Comment = "OpenMPT Module Loader Test Suite\n"
                  "Version 4\n"
                  "by Saga Musix\n"
                  "Version History\n"
                  "---------------\n"
                  "Version 4\n"
                  "Added min/max/note off pattern note tests\n"
                  "Version 3\n"
                  "Added pitch wheel depth to instrument settings\n"
                  "Version 2\n"
                  "Added unassigned sample\n"
                  "Version 1\n"
                  "initial test suite"sv,
       .Strings = "Pulse Sample\n"
                  "Empty Sample\n"
                  "Unassigned Sample"sv,
       .Channels = 2,
       .Positions = 2,
       .LoopPosition = 1,
       .DurationMs = 6906,
       .LoopDurationMs = 2302,
       .FirstChannel = "First Channel"sv,
       .LastChannel = "Second Channel"sv},
  };

  std::string SamplePath(StringView name)
  {
    return std::string("../../../../3rdparty/openmpt/test/") + std::string(name);
  }

  Binary::Container::Ptr ReadFile(StringView path)
  {
    std::ifstream stream(std::string(path), std::ios::binary);
    if (!stream)
    {
      throw std::runtime_error("Failed to open " + std::string(path));
    }
    stream.seekg(0, std::ios::end);
    const std::size_t size = stream.tellg();
    stream.seekg(0);
    Binary::DataBuilder data(size);
    stream.read(static_cast<char*>(data.Allocate(size)), size);
    if (!stream)
    {
      throw std::runtime_error("Failed to read " + std::string(path));
    }
    return data.CaptureResult();
  }

  const SampleInfo& FindSample(StringView name)
  {
    for (const auto& sample : SAMPLES)
    {
      if (sample.Name == name)
      {
        return sample;
      }
    }
    throw std::runtime_error("Unknown sample " + std::string(name));
  }

  Module::Holder::Ptr OpenModule(const SampleInfo& sample)
  {
    auto decoder = Formats::Multitrack::CreateMPTDecoder(sample.Format, sample.Id);
    const auto container = decoder->Decode(*ReadFile(SamplePath(sample.Name)));
    if (!container)
    {
      throw std::runtime_error("Failed to decode module from " + SamplePath(sample.Name));
    }
    auto factory = Module::MPT::CreateMultitrackFactory(sample.Id);
    const auto params = Parameters::Container::Create();
    auto holder = factory->CreateModule(*params, *container, Parameters::Container::Create());
    if (!holder)
    {
      throw std::runtime_error("Failed to create module from " + SamplePath(sample.Name));
    }
    return holder;
  }

  class TrackContainer : public Formats::Multitrack::Container
  {
  public:
    TrackContainer(const Formats::Multitrack::Container& delegate, uint_t index)
      : Delegate(delegate)
      , Index(index)
    {}

    const void* Start() const override
    {
      return Delegate.Start();
    }

    std::size_t Size() const override
    {
      return Delegate.Size();
    }

    Binary::Container::Ptr GetSubcontainer(std::size_t offset, std::size_t size) const override
    {
      return Delegate.GetSubcontainer(offset, size);
    }

    uint_t Checksum() const override
    {
      return Delegate.Checksum();
    }

    uint_t FixedChecksum() const override
    {
      return Delegate.FixedChecksum();
    }

    uint_t TracksCount() const override
    {
      return Delegate.TracksCount();
    }

    uint_t StartTrackIndex() const override
    {
      return Index;
    }

  private:
    const Formats::Multitrack::Container& Delegate;
    const uint_t Index;
  };

  Module::Holder::Ptr OpenMultitrack(const Formats::Multitrack::Container& container, uint_t index)
  {
    const auto params = Parameters::Container::Create();
    auto factory = Module::MPT::CreateMultitrackFactory("MPT");
    auto holder = factory->CreateModule(*params, TrackContainer(container, index), Parameters::Container::Create());
    if (!holder)
    {
      throw std::runtime_error("Failed to create multitrack module");
    }
    return holder;
  }

  void Check(bool condition, StringView message)
  {
    if (!condition)
    {
      throw std::runtime_error(std::string(message));
    }
  }

  uint_t CountLines(StringView value)
  {
    return value.empty() ? 0 : 1 + std::count(value.begin(), value.end(), '\n');
  }

  std::string GetAttribute(const Module::Holder& holder, StringView name)
  {
    return Parameters::GetString(*holder.GetModuleProperties(), name);
  }

  void CheckAttribute(const Module::Holder& holder, StringView name, StringView expected)
  {
    const auto actual = GetAttribute(holder, name);
    if (actual != expected)
    {
      throw std::runtime_error("Invalid " + std::string(name) + ": '" + actual + "' instead of '"
                               + std::string(expected) + "'");
    }
  }

  struct LoopResult
  {
    uint_t Chunks = 0;
    uint64_t Frames = 0;
    Module::State State;
  };

  LoopResult RenderUntilLoop(Module::Renderer& renderer, uint_t loops, uint_t maxChunks)
  {
    LoopResult result;
    for (uint_t chunk = 0; chunk != maxChunks; ++chunk)
    {
      result.Frames += renderer.Render().size();
      ++result.Chunks;
      const auto state = renderer.GetState();
      if (state.LoopCount >= loops)
      {
        result.State = state;
        return result;
      }
    }
    throw std::runtime_error("Module did not loop in time");
  }

  uint64_t ToFrames(Time::Milliseconds duration)
  {
    return uint64_t(duration.Get()) * SAMPLE_RATE / duration.PER_SECOND;
  }

  void CheckFrames(uint64_t actual, Time::Milliseconds expected, StringView message)
  {
    const auto expectedFrames = ToFrames(expected);
    const auto tolerance = expectedFrames / 20 + SAMPLE_RATE / 10;
    if (actual + tolerance < expectedFrames || actual > expectedFrames + tolerance)
    {
      throw std::runtime_error(std::string(message) + ": actual=" + std::to_string(actual)
                               + " expected=" + std::to_string(expectedFrames));
    }
  }

  void TestInformation()
  {
    std::cout << "Testing module information and attributes" << std::endl;
    for (const auto& sample : SAMPLES)
    {
      std::cout << "Testing " << sample.Name << std::endl;
      const auto holder = OpenModule(sample);
      const auto info = holder->GetModuleInformation();
      Check(!!info.Track, "No track information");
      Check(info.Track->ChannelsCount == sample.Channels, "Invalid channels count");
      Check(info.Track->PositionsCount == sample.Positions, "Invalid positions count");
      Check(info.Track->LoopPosition == sample.LoopPosition, "Invalid loop position");
      Check(info.Duration.Get() == sample.DurationMs, "Invalid duration");
      Check(info.LoopDuration.Get() == sample.LoopDurationMs, "Invalid loop duration");
      CheckAttribute(*holder, Module::ATTR_TITLE, sample.Title);
      CheckAttribute(*holder, Module::ATTR_AUTHOR, sample.Author);
      CheckAttribute(*holder, Module::ATTR_PROGRAM, sample.Program);
      CheckAttribute(*holder, Module::ATTR_DATE, sample.Date);
      CheckAttribute(*holder, Module::ATTR_COMMENT, sample.Comment);
      CheckAttribute(*holder, Module::ATTR_SUPPORTED_PARAMETERS, "zxtune.core.dac.interpolation"sv);
      CheckAttribute(*holder, Module::ATTR_STRINGS, sample.Strings);
      const auto channels = GetAttribute(*holder, Module::ATTR_CHANNELS_NAMES);
      Check(CountLines(channels) == sample.Channels, "Invalid channel names count");
      Check(StringView(channels).starts_with(sample.FirstChannel), "Invalid first channel name");
      Check(StringView(channels).ends_with(sample.LastChannel), "Invalid last channel name");
    }
  }

  void TestMultitrack(StringView name, uint_t tracks)
  {
    std::cout << "Testing multitrack playback for " << name << std::endl;
    const auto& sample = FindSample(name);
    const auto data = ReadFile(SamplePath(name));
    auto decoder = Formats::Multitrack::CreateMPTDecoder(sample.Format, sample.Id);
    const auto container = decoder->Decode(*data);
    Check(container && container->TracksCount() == tracks, "Invalid tracks count");
    const auto first = OpenMultitrack(*container, 0);
    const auto last = OpenMultitrack(*container, tracks - 1);
    const auto firstInfo = first->GetModuleInformation();
    const auto lastInfo = last->GetModuleInformation();
    Check(firstInfo.Duration.Get() && lastInfo.Duration.Get(), "Invalid subsong duration");
    Check(firstInfo.Duration.Get() != lastInfo.Duration.Get(), "Subsongs have same duration");
    if (name == "test.mptm"sv)
    {
      Check(GetAttribute(*first, Module::ATTR_TITLE) != GetAttribute(*last, Module::ATTR_TITLE),
            "Subsong names are ignored");
    }
    const auto renderer = last->CreateRenderer(SAMPLE_RATE, Parameters::Container::Create());
    Check(!renderer->Render().empty(), "No subsong audio");
  }

  void TestSubsongLoopIsolation()
  {
    std::cout << "Testing subsong loop isolation" << std::endl;
    const auto& sample = FindSample("test.s3m"sv);
    const auto data = ReadFile(SamplePath(sample.Name));
    auto decoder = Formats::Multitrack::CreateMPTDecoder(sample.Format, sample.Id);
    const auto container = decoder->Decode(*data);
    Check(container && container->TracksCount() == 2, "Invalid tracks count");
    const auto holder = OpenMultitrack(*container, 1);
    const auto info = holder->GetModuleInformation();
    Check(info.Track && info.Track->LoopPosition == 3, "Loop points to another subsong");
    Check(info.LoopDuration == info.Duration, "Invalid fallback loop duration");
    const auto params = Parameters::Container::Create();
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, true);
    const auto renderer = holder->CreateRenderer(SAMPLE_RATE, params);
    const auto seek = Time::AtMillisecond() + info.Duration - Time::Milliseconds{500};
    renderer->SetPosition(seek);
    const auto result = RenderUntilLoop(*renderer, 1, 20);
    Check(result.State.Track && result.State.Track->Position == info.Track->LoopPosition,
          "Loop restarted in another subsong");
  }

  void TestSeekBeyondDuration()
  {
    std::cout << "Testing seek beyond duration" << std::endl;
    const auto holder = OpenModule(FindSample("test.xm"sv));
    const auto info = holder->GetModuleInformation();
    const auto params = Parameters::Container::Create();
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, true);
    const auto renderer = holder->CreateRenderer(SAMPLE_RATE, params);
    const auto request = Time::AtMillisecond() + info.Duration + Time::Milliseconds{1000};
    renderer->SetPosition(request);
    const auto actual = renderer->GetState().At.Get();
    Check(actual <= info.Duration.Get(), "Seek is not clamped");
    Check(!renderer->Render().empty(), "No playback after seek");
    const auto state = renderer->GetState();
    Check(state.Track && state.Track->Position == info.Track->LoopPosition, "Seek resumed at wrong position");
  }

  void TestSingleTrack()
  {
    std::cout << "Testing single-track module" << std::endl;
    const auto& sample = FindSample("test.xm"sv);
    const auto data = ReadFile(SamplePath(sample.Name));
    auto decoder = Formats::Multitrack::CreateMPTDecoder(sample.Format, sample.Id);
    const auto container = decoder->Decode(*data);
    Check(container && container->TracksCount() == 1, "Invalid single-track container");
    const auto holder = OpenMultitrack(*container, 0);
    Check(holder->GetModuleInformation().Duration.Get(), "Invalid single-track duration");
  }

  void TestSingleSubsongLoop()
  {
    std::cout << "Testing single-subsong loop" << std::endl;
    const auto holder = OpenModule(FindSample("test.xm"sv));
    const auto info = holder->GetModuleInformation();
    Check(info.Track && info.Track->LoopPosition, "Invalid loop position");
    const auto loopStart = info.Duration.Get() - info.LoopDuration.Get();
    Check(loopStart, "Invalid loop duration");
    const auto params = Parameters::Container::Create();
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, true);
    const auto renderer = holder->CreateRenderer(SAMPLE_RATE, params);
    const uint_t maxChunks = info.Duration.Get() / CHUNK_DURATION_MS + 2;
    const auto first = RenderUntilLoop(*renderer, 1, maxChunks);
    CheckFrames(first.Frames, info.Duration, "Invalid first pass duration");
    Check(first.State.LoopCount == 1, "Invalid loop count");
    Check(first.State.Track && first.State.Track->Position == info.Track->LoopPosition,
          "Loop restarted at wrong position");
    const auto at = first.State.At.Get();
    Check(at >= loopStart && at <= loopStart + CHUNK_DURATION_MS, "Invalid loop time");
    const auto second = RenderUntilLoop(*renderer, 2, maxChunks);
    Check(second.State.LoopCount == 2, "Invalid loop count");
    CheckFrames(second.Frames, info.LoopDuration, "Invalid looped pass duration");
  }

  void TestLoopAtDifferentRate()
  {
    std::cout << "Testing loop at 44100Hz" << std::endl;
    const auto holder = OpenModule(FindSample("test.mod"sv));
    const auto info = holder->GetModuleInformation();
    const auto params = Parameters::Container::Create();
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, true);
    const uint_t maxChunks = info.Duration.Get() / CHUNK_DURATION_MS + 2;
    const auto referenceRenderer = holder->CreateRenderer(SAMPLE_RATE, params);
    const auto reference = RenderUntilLoop(*referenceRenderer, 1, maxChunks);
    const auto renderer = holder->CreateRenderer(44100, params);
    const auto different = RenderUntilLoop(*renderer, 1, maxChunks);
    Check(different.State.LoopCount == 1, "Invalid loop count");
    Check(reference.State.Track && different.State.Track, "No track state");
    Check(different.State.Track->Position == reference.State.Track->Position, "Loop restarted at wrong order");
    Check(reference.State.Track->Line == 1, "Loop restarted at wrong reference row");
    Check(different.State.Track->Line == 1, "Loop restarted at wrong row");
  }

  void TestBoundaryFrames()
  {
    std::cout << "Testing exact boundary frames" << std::endl;
    const auto holder = OpenModule(FindSample("test.mod"sv));
    const auto info = holder->GetModuleInformation();
    const auto params = Parameters::Container::Create();
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, true);
    const auto renderer = holder->CreateRenderer(44100, params);
    const auto expected =
        static_cast<uint64_t>(std::llround(double(info.Duration.Get()) * 44100 / info.Duration.PER_SECOND));
    uint64_t frames = 0;
    const uint_t maxChunks = info.Duration.Get() / CHUNK_DURATION_MS + 2;
    for (uint_t chunk = 0; chunk != maxChunks; ++chunk)
    {
      const auto data = renderer->Render();
      frames += data.size();
      if (renderer->GetState().LoopCount)
      {
        Check(!data.empty(), "Loop count advanced without a boundary chunk");
        Check(frames == expected, "Boundary frame lost or duplicated");
        return;
      }
    }
    throw std::runtime_error("Module did not loop in time");
  }

  void CheckBoundaryTransition(StringView name, uint_t index, uint_t rate, uint64_t expectedFrames)
  {
    const auto& sample = FindSample(name);
    const auto data = ReadFile(SamplePath(sample.Name));
    auto decoder = Formats::Multitrack::CreateMPTDecoder(sample.Format, sample.Id);
    const auto container = decoder->Decode(*data);
    const auto holder = OpenMultitrack(*container, index);
    const auto info = holder->GetModuleInformation();
    const auto params = Parameters::Container::Create();
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, true);
    const auto renderer = holder->CreateRenderer(rate, params);
    uint64_t frames = 0;
    const uint_t maxChunks = info.Duration.Get() / CHUNK_DURATION_MS + 2;
    for (uint_t chunk = 0; chunk != maxChunks; ++chunk)
    {
      const auto rendered = renderer->Render();
      frames += rendered.size();
      if (renderer->GetState().LoopCount)
      {
        Check(!rendered.empty(), "Loop count advanced without a boundary chunk");
        Check(frames == expectedFrames, "Unexpected native boundary frame count");
        return;
      }
    }
    throw std::runtime_error("Module did not loop in time");
  }

  void TestRendererIndependence()
  {
    std::cout << "Testing renderer independence" << std::endl;
    const auto holder = OpenModule(FindSample("test.xm"sv));
    const auto params = Parameters::Container::Create();
    const auto first = holder->CreateRenderer(SAMPLE_RATE, params);
    for (uint_t chunk = 0; chunk != 10; ++chunk)
    {
      first->Render();
    }
    const auto firstState = first->GetState();
    Check(firstState.At.Get(), "Renderer did not advance");
    const auto second = holder->CreateRenderer(SAMPLE_RATE, params);
    const auto secondState = second->GetState();
    Check(!secondState.At.Get(), "Renderer did not rewind");
    Check(!secondState.LoopCount, "Invalid loop count");
    Check(secondState.Track && !secondState.Track->Position, "Renderer did not rewind track position");
    first->Render();
    Check(first->GetState().At.Get() > firstState.At.Get(), "New renderer disturbed the first one");
  }

  void TestLoopDisabled()
  {
    std::cout << "Testing loop-disabled playback" << std::endl;
    const auto holder = OpenModule(FindSample("test.xm"sv));
    const auto info = holder->GetModuleInformation();
    const auto params = Parameters::Container::Create();
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, false);
    const auto renderer = Module::CreatePipelinedRenderer(*holder, SAMPLE_RATE, params);
    uint64_t frames = 0;
    const uint_t maxChunks = info.Duration.Get() / CHUNK_DURATION_MS + 2;
    for (uint_t chunk = 0; chunk != maxChunks; ++chunk)
    {
      auto data = renderer->Render();
      if (data.empty())
      {
        break;
      }
      frames += data.size();
    }
    const auto expectedFrames = ToFrames(info.Duration);
    Check(frames + SAMPLE_RATE / 100 >= expectedFrames, "Playback ended early");
    Check(frames <= expectedFrames + SAMPLE_RATE / 100, "Loop restart chunk leaked");
    Check(renderer->GetState().LoopCount == 1, "Invalid loop count");
  }

  void TestLoopDisabledAfterRewind()
  {
    std::cout << "Testing loop disabled after rewind" << std::endl;
    const auto holder = OpenModule(FindSample("test.xm"sv));
    const auto info = holder->GetModuleInformation();
    const auto params = Parameters::Container::Create();
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, true);
    const auto maxChunks = info.Duration.Get() / CHUNK_DURATION_MS + 2;
    const auto renderer = holder->CreateRenderer(SAMPLE_RATE, params);
    RenderUntilLoop(*renderer, 1, maxChunks);
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, false);
    Check(renderer->Render().empty(), "Rendered repeat after loop was disabled");
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, true);
    Check(renderer->Render().empty(), "Finished state is not latched");
    const auto pipelined = Module::CreatePipelinedRenderer(*holder, SAMPLE_RATE, params);
    RenderUntilLoop(*pipelined, 1, maxChunks);
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, false);
    Check(pipelined->Render().empty(), "Pipeline rendered repeat after loop was disabled");
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, true);
    Check(pipelined->Render().empty(), "Pipeline stopped state is not latched");
  }

  void TestLoopDisabledAtBoundary()
  {
    std::cout << "Testing loop-disabled playback at chunk boundary" << std::endl;
    const auto holder = OpenModule(FindSample("test.xm"sv));
    const auto info = holder->GetModuleInformation();
    const auto params = Parameters::Container::Create();
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, false);
    const auto direct = holder->CreateRenderer(SAMPLE_RATE, params);
    direct->SetPosition(Time::AtMillisecond() + info.Duration);
    Check(direct->Render().empty(), "Loop restart chunk leaked");
    Check(direct->Render().empty(), "Finished state is not latched");
    Check(direct->GetState().LoopCount == 1, "Invalid loop count");
    const auto renderer = Module::CreatePipelinedRenderer(*holder, SAMPLE_RATE, params);
    renderer->SetPosition(Time::AtMillisecond() + info.Duration);
    Check(renderer->Render().empty(), "Loop restart chunk leaked");
    Check(renderer->GetState().LoopCount == 1, "Invalid loop count");
  }

  void TestLoopLimit()
  {
    std::cout << "Testing finite loop limit" << std::endl;
    const auto holder = OpenModule(FindSample("test.xm"sv));
    const auto info = holder->GetModuleInformation();
    const auto params = Parameters::Container::Create();
    Parameters::Set<Parameters::ZXTune::Sound::Looped>(*params, true);
    Parameters::Set<Parameters::ZXTune::Sound::LoopLimit>(*params, 1);
    const auto renderer = Module::CreatePipelinedRenderer(*holder, SAMPLE_RATE, params);
    uint64_t frames = 0;
    const uint_t maxChunks = (info.Duration + info.LoopDuration).Get() / CHUNK_DURATION_MS + 4;
    for (uint_t chunk = 0; chunk != maxChunks; ++chunk)
    {
      auto data = renderer->Render();
      if (data.empty())
      {
        break;
      }
      frames += data.size();
    }
    CheckFrames(frames, info.Duration + info.LoopDuration, "Invalid loop limit duration");
    Check(renderer->GetState().LoopCount == 2, "Invalid loop count");
  }
}  // namespace

int main()
{
  try
  {
    TestInformation();
    TestMultitrack("test.mod"sv, 2);
    TestMultitrack("test.s3m"sv, 2);
    TestMultitrack("test.mptm"sv, 2);
    TestSubsongLoopIsolation();
    TestSeekBeyondDuration();
    TestSingleTrack();
    TestSingleSubsongLoop();
    TestLoopAtDifferentRate();
    TestBoundaryFrames();
    CheckBoundaryTransition("test.mptm"sv, 1, 44100, 114313);
    TestRendererIndependence();
    TestLoopDisabled();
    TestLoopDisabledAfterRewind();
    TestLoopDisabledAtBoundary();
    TestLoopLimit();
    std::cout << "Passed" << std::endl;
    return 0;
  }
  catch (const std::exception& e)
  {
    std::cout << e.what() << std::endl;
    return 1;
  }
}
