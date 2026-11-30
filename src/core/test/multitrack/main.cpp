/**
 *
 * @file
 *
 * @brief  Multitrack plugin detection test
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "core/plugins/player_plugin.h"
#include "core/src/location.h"

#include "binary/container_factories.h"
#include "binary/data_builder.h"
#include "binary/view.h"
#include "core/data_location.h"
#include "core/module_detect.h"
#include "core/service.h"
#include "formats/chiptune/decoders.h"
#include "module/attributes.h"
#include "module/holder.h"
#include "parameters/accessor.h"
#include "parameters/container.h"
#include "parameters/merged_container.h"
#include "time/duration.h"

#include "error.h"
#include "string_type.h"
#include "string_view.h"
#include "types.h"

#include <algorithm>
#include <cstdint>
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
  constexpr auto PT3_TRACK = "../../../../samples/chiptunes/AY-3-8910/pt3/Speccy2.pt3"sv;
  constexpr auto TS_TRACK = "../../../../samples/chiptunes/AY-3-8910/ts/INEEDREST.ts"sv;
  constexpr auto NSFE_TRACK = "../../../../samples/chiptunes/RP2A0X/nsfe/SuperContra.nsfe"sv;
  constexpr auto KSS_TRACK = "../../../../samples/chiptunes/Multi/kss/MSX_Fan.kss"sv;
  constexpr auto SINGLE_TRACK_TITLE = "Love Is a Shield"sv;
  constexpr auto MULTI_TRACK_TITLE = "RoboCop 3"sv;
  constexpr uint_t MULTI_TRACKS_COUNT = 20;
  constexpr uint_t NSFE_TRACKS_COUNT = 15;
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

  Binary::Container::Ptr AddTail(const Binary::Container::Ptr& data, std::size_t tailSize)
  {
    Binary::DataBuilder result(data->Size() + tailSize);
    result.Add(Binary::View(*data));
    std::memset(result.Allocate(tailSize), 0, tailSize);
    return result.CaptureResult();
  }

  Binary::Container::Ptr MakeBoundedKss(const Binary::Container::Ptr& data)
  {
    Binary::DataBuilder result(data->Size());
    auto* const bytes = static_cast<uint8_t*>(result.Allocate(data->Size()));
    std::memcpy(bytes, data->Start(), data->Size());
    // Drop the extra banks declaration so the decoder bounds the file to the initial data.
    constexpr std::size_t EXTRA_BANKS_OFFSET = 13;
    bytes[EXTRA_BANKS_OFFSET] = 0;
    return result.CaptureResult();
  }

  struct DetectedModule
  {
    String Path;
    String Title;
    Time::Milliseconds Duration;
    std::size_t DataSize;
    Binary::Container::Ptr Data;
  };

  class CollectCallback : public Module::DetectCallback
  {
  public:
    Parameters::Container::Ptr CreateInitialProperties(StringView /*subpath*/) const override
    {
      return Parameters::Container::Create();
    }

    void ProcessModule(const DataLocation& location, Module::Holder::Ptr holder) override
    {
      const auto data = location.GetData();
      Modules.push_back({location.GetPath()->AsString(),
                         Parameters::GetString(*holder->GetModuleProperties(), Module::ATTR_TITLE),
                         holder->GetModuleInformation().Duration, data->Size(), data});
    }

    Log::ProgressCallback* GetProgress() const override
    {
      return nullptr;
    }

    std::vector<DetectedModule> Modules;
  };

  class ShadowedSizeCallback : public CollectCallback
  {
  public:
    Parameters::Container::Ptr CreateInitialProperties(StringView /*subpath*/) const override
    {
      auto first = Parameters::Container::Create();
      first->SetValue(Module::ATTR_SIZE, 1);
      return Parameters::CreateMergedContainer(std::move(first), WrittenProperties);
    }

    const Parameters::Container::Ptr WrittenProperties = Parameters::Container::Create();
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

  void CheckDataSize(const std::vector<DetectedModule>& modules, std::size_t expected)
  {
    for (const auto& module : modules)
    {
      Check(module.DataSize == expected,
            "Unexpected module data size: " + std::to_string(module.DataSize) + " != " + std::to_string(expected));
    }
  }

  void CheckData(const Binary::Container::Ptr& actual, const Binary::Container::Ptr& expected)
  {
    Check(actual->Size() == expected->Size(), "Unexpected module data size");
    Check(std::memcmp(actual->Start(), expected->Start(), expected->Size()) == 0, "Unexpected module data");
  }

  void CheckTrailingData(const Service& service, const Binary::Container::Ptr& data, uint_t expectedCount,
                         std::size_t expectedDataSize)
  {
    const auto modules = Detect(service, AddTail(data, PREFIX_SIZE));
    Check(modules.size() == expectedCount, "Unexpected detected modules count");
    if (expectedCount > 1)
    {
      CheckTrackPaths(modules, {});
    }
    CheckDataSize(modules, expectedDataSize);
  }

  void TestSingleTrack(const Service& service)
  {
    std::cout << "Testing single track" << std::endl;
    const auto data = ReadFile(SINGLE_TRACK);
    const auto modules = Detect(service, data);
    Check(modules.size() == 1, "Unexpected detected modules count");
    Check(modules.front().Path.empty(), "Unexpected single track path");
    CheckDataSize(modules, data->Size());
    CheckOpen(service, data, {}, SINGLE_TRACK_TITLE);
  }

  void TestMultipleTracks(const Service& service)
  {
    std::cout << "Testing multiple tracks" << std::endl;
    const auto data = ReadFile(MULTI_TRACK);
    const auto modules = Detect(service, data);
    Check(modules.size() == MULTI_TRACKS_COUNT, "Unexpected detected modules count");
    CheckTrackPaths(modules, {});
    CheckDataSize(modules, data->Size());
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
    CheckDataSize(modules, data->Size());
    const auto first = CheckOpen(service, data, "#1", modules[0].Title);
    const auto second = CheckOpen(service, data, "#2", modules[1].Title);
    Check(first->GetModuleInformation().Duration == modules[0].Duration, "Opened wrong first subsong");
    Check(second->GetModuleInformation().Duration == modules[1].Duration, "Opened wrong second subsong");
  }

  void TestTrailingData(const Service& service)
  {
    std::cout << "Testing trailing data is excluded from module location" << std::endl;
    const auto pt3 = ReadPath(PT3_TRACK);
    CheckTrailingData(service, pt3, 1, pt3->Size());

    std::cout << "Testing multitrack plugin with trailing data" << std::endl;
    const auto sid = ReadFile(MULTI_TRACK);
    // SID header has no data size, so decoder treats all trailing bytes as SID data
    CheckTrailingData(service, sid, MULTI_TRACKS_COUNT, sid->Size() + PREFIX_SIZE);
    const auto nsfe = ReadPath(NSFE_TRACK);
    CheckTrailingData(service, nsfe, NSFE_TRACKS_COUNT, nsfe->Size());
  }

  void TestExternalParsingTrailingData(const Service& service)
  {
    std::cout << "Testing external-parsing trailing data" << std::endl;
    const auto kss = MakeBoundedKss(ReadPath(KSS_TRACK));
    const auto decoded = Formats::Chiptune::CreateKSSDecoder()->Decode(*kss);
    Check(!!decoded, "Failed to decode bounded KSS");
    Check(decoded->Size() < kss->Size(), "KSS fixture is not bounded");
    CheckTrailingData(service, kss, 1, decoded->Size());
  }

  void TestComposite(const Service& service)
  {
    std::cout << "Testing composite detection and opening" << std::endl;
    const auto ts = ReadPath(TS_TRACK);
    CheckTrailingData(service, ts, 1, ts->Size());
    const auto modules = Detect(service, ts);
    Check(modules.size() == 1, "Unexpected detected modules count");
    const auto holder = CheckOpen(service, ts, {}, modules.front().Title);
    Check(holder->GetModuleInformation().Duration == modules.front().Duration, "Opened wrong composite module");
  }

  void TestShadowedSourceSize(const Parameters::Accessor& params)
  {
    std::cout << "Testing callback-provided size does not limit module location" << std::endl;
    const auto pt3 = ReadPath(PT3_TRACK);
    const auto& plugins = PlayerPlugin::Enumerate();
    const auto plugin =
        std::find_if(plugins.begin(), plugins.end(), [](const auto& candidate) { return candidate->Id() == "PT3"_id; });
    Check(plugin != plugins.end(), "PT3 plugin not registered");
    ShadowedSizeCallback callback;
    const auto result = (*plugin)->Detect(params, CreateLocation(AddTail(pt3, PREFIX_SIZE)), callback);
    Check(result->GetMatchedDataSize() == pt3->Size(), "Unexpected matched size");
    Check(callback.Modules.size() == 1, "Unexpected detected modules count");
    CheckData(callback.Modules.front().Data, pt3);

    const auto properties = Parameters::Container::Create();
    const auto holder = (*plugin)->TryOpen(params, *pt3, properties);
    Check(!!holder, "Failed to open PT3");
    for (const auto* written : {properties.get(), callback.WrittenProperties.get()})
    {
      Check(written->FindInteger(Module::ATTR_SIZE) == pt3->Size(), "Source size was not published");
    }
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
    TestTrailingData(*service);
    TestExternalParsingTrailingData(*service);
    TestComposite(*service);
    TestShadowedSourceSize(*params);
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
