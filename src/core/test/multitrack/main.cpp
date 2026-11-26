/**
 *
 * @file
 *
 * @brief  Multitrack plugin detection test
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "binary/container_factories.h"
#include "binary/data_builder.h"
#include "binary/view.h"
#include "core/data_location.h"
#include "core/module_detect.h"
#include "core/plugin.h"
#include "core/service.h"
#include "module/attributes.h"
#include "module/holder.h"
#include "parameters/accessor.h"
#include "parameters/container.h"
#include "time/duration.h"

#include "error.h"
#include "string_type.h"
#include "string_view.h"
#include "types.h"

#include <cstring>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

namespace CoreMultitrackTest
{
  using namespace ZXTune;

  constexpr auto SINGLE_TRACK = "Love_Is_a_Shield.sid"sv;
  constexpr auto MULTI_TRACK = "RoboCop_3.sid"sv;
  constexpr auto MPT_TRACK = "../../../../3rdparty/openmpt/test/test.mod"sv;
  constexpr auto SINGLE_TRACK_TITLE = "Love Is a Shield"sv;
  constexpr auto MULTI_TRACK_TITLE = "RoboCop 3"sv;
  constexpr uint_t MULTI_TRACKS_COUNT = 20;
  constexpr std::size_t PREFIX_SIZE = 128;

  String SamplePath(StringView name)
  {
    return String("../../../../samples/chiptunes/MOS6581/sid/") + String(name);
  }

  Binary::Container::Ptr ReadPath(StringView path)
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
    if (size)
    {
      stream.read(static_cast<char*>(data.Allocate(size)), size);
    }
    if (!stream)
    {
      throw std::runtime_error("Failed to read " + std::string(path));
    }
    return data.CaptureResult();
  }

  Binary::Container::Ptr ReadFile(StringView name)
  {
    return ReadPath(SamplePath(name));
  }

  Binary::Container::Ptr AddPrefix(const Binary::Container::Ptr& data, std::size_t prefixSize)
  {
    Binary::DataBuilder result(prefixSize + data->Size());
    std::memset(result.Allocate(prefixSize), 0, prefixSize);
    result.Add(Binary::View(*data));
    return result.CaptureResult();
  }

  struct DetectedModule
  {
    String Path;
    String Title;
    Time::Milliseconds Duration;
  };

  class CollectCallback : public Module::DetectCallback
  {
  public:
    Parameters::Container::Ptr CreateInitialProperties(StringView /*subpath*/) const override
    {
      return Parameters::Container::Create();
    }

    void ProcessModule(const DataLocation& location, const Plugin& /*decoder*/, Module::Holder::Ptr holder) override
    {
      Modules.push_back({location.GetPath()->AsString(),
                         Parameters::GetString(*holder->GetModuleProperties(), Module::ATTR_TITLE),
                         holder->GetModuleInformation().Duration});
    }

    Log::ProgressCallback* GetProgress() const override
    {
      return nullptr;
    }

    std::vector<DetectedModule> Modules;
  };

  std::vector<DetectedModule> Detect(const Service& service, const Binary::Container::Ptr& data)
  {
    CollectCallback callback;
    service.DetectModules(data, callback);
    return std::move(callback.Modules);
  }

  void Check(bool condition, StringView message)
  {
    if (!condition)
    {
      throw std::runtime_error("Failed: " + String(message));
    }
  }

  Module::Holder::Ptr CheckOpen(const Service& service, const Binary::Container::Ptr& data, StringView path,
                                StringView title)
  {
    const auto holder = service.OpenModule(data, path, Parameters::Container::Create());
    Check(!!holder, "Failed to open module");
    const auto actual = Parameters::GetString(*holder->GetModuleProperties(), Module::ATTR_TITLE);
    Check(actual == title, "Unexpected module title");
    return holder;
  }

  void CheckOpenFails(const Service& service, const Binary::Container::Ptr& data, StringView path)
  {
    try
    {
      service.OpenModule(data, path, Parameters::Container::Create());
    }
    catch (const Error&)
    {
      return;
    }
    throw std::runtime_error("Expected module open to fail");
  }

  void CheckOpenDataFails(const Service& service, const Binary::Container::Ptr& data, StringView path)
  {
    try
    {
      service.OpenData(data, path);
    }
    catch (const Error&)
    {
      return;
    }
    throw std::runtime_error("Expected data open to fail");
  }

  void CheckTrackPaths(const std::vector<DetectedModule>& modules, StringView prefix)
  {
    for (uint_t idx = 0; idx != modules.size(); ++idx)
    {
      const auto suffix = "#" + std::to_string(idx + 1);
      Check(modules[idx].Path.ends_with(suffix), "Unexpected track path");
      if (!prefix.empty())
      {
        Check(modules[idx].Path.starts_with(prefix), "Unexpected scan path");
      }
    }
  }

  void TestSingleTrack(const Service& service)
  {
    std::cout << "Testing single track" << std::endl;
    const auto data = ReadFile(SINGLE_TRACK);
    const auto modules = Detect(service, data);
    Check(modules.size() == 1, "Unexpected detected modules count");
    Check(modules.front().Path.empty(), "Unexpected single track path");
    CheckOpen(service, data, {}, SINGLE_TRACK_TITLE);
  }

  void TestMultipleTracks(const Service& service)
  {
    std::cout << "Testing multiple tracks" << std::endl;
    const auto data = ReadFile(MULTI_TRACK);
    const auto modules = Detect(service, data);
    Check(modules.size() == MULTI_TRACKS_COUNT, "Unexpected detected modules count");
    CheckTrackPaths(modules, {});
    const auto holder = CheckOpen(service, data, "#2", MULTI_TRACK_TITLE);
    Check(holder->GetModuleInformation().Duration == modules[1].Duration, "Opened wrong track");
  }

  void TestOpenMpt(const Service& service)
  {
    std::cout << "Testing OpenMPT multitrack plugin" << std::endl;
    const auto data = ReadPath(MPT_TRACK);
    const auto modules = Detect(service, data);
    Check(modules.size() == 2, "Unexpected detected modules count");
    CheckTrackPaths(modules, {});
    const auto first = CheckOpen(service, data, "#1", modules[0].Title);
    const auto second = CheckOpen(service, data, "#2", modules[1].Title);
    Check(first->GetModuleInformation().Duration == modules[0].Duration, "Opened wrong first subsong");
    Check(second->GetModuleInformation().Duration == modules[1].Duration, "Opened wrong second subsong");
  }

  void TestPrefixedSingleTrack(const Service& service)
  {
    std::cout << "Testing prefixed single track is not auto-detected" << std::endl;
    const auto data = AddPrefix(ReadFile(SINGLE_TRACK), PREFIX_SIZE);
    Check(Detect(service, data).empty(), "Unexpected detected modules count");
  }

  void TestPrefixedMultipleTracks(const Service& service)
  {
    std::cout << "Testing prefixed multiple tracks are not auto-detected" << std::endl;
    const auto data = AddPrefix(ReadFile(MULTI_TRACK), PREFIX_SIZE);
    Check(Detect(service, data).empty(), "Unexpected detected modules count");
  }

  void TestOpenFailures(const Service& service)
  {
    std::cout << "Testing open failures" << std::endl;
    const auto single = ReadFile(SINGLE_TRACK);
    const auto multi = ReadFile(MULTI_TRACK);
    const auto invalidPath = "#" + std::to_string(MULTI_TRACKS_COUNT + 1);
    CheckOpenFails(service, multi, {});
    CheckOpenFails(service, single, "#1");
    CheckOpenFails(service, multi, invalidPath);
    CheckOpenDataFails(service, single, "#1");
    CheckOpenDataFails(service, multi, invalidPath);
  }
}  // namespace CoreMultitrackTest

int main()
{
  try
  {
    using namespace CoreMultitrackTest;
    const auto params = Parameters::Container::Create();
    const auto service = Service::Create(params);
    TestSingleTrack(*service);
    TestMultipleTracks(*service);
    TestOpenMpt(*service);
    TestPrefixedSingleTrack(*service);
    TestPrefixedMultipleTracks(*service);
    TestOpenFailures(*service);
    std::cout << "Passed" << std::endl;
    return 0;
  }
  catch (const std::exception& e)
  {
    std::cerr << e.what() << std::endl;
    return 1;
  }
}
