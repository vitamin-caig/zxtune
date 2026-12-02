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
#include "formats/chiptune/multidevice/multitrackcontainer.h"
#include "module/conversion/api.h"
#include "module/conversion/parameters.h"
#include "module/players/multitrack/multi.h"

#include "binary/container_factories.h"
#include "binary/data_builder.h"
#include "binary/view.h"
#include "core/data_location.h"
#include "core/module_detect.h"
#include "core/parameters.h"
#include "core/service.h"
#include "formats/chiptune/decoders.h"
#include "formats/multitrack/container.h"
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
  constexpr auto MTC_TRACKS = {
      "../../../../samples/chiptunes/Multi/mtc/mystical.mtc"sv,
      "../../../../samples/chiptunes/Multi/mtc/CyberMotion.mtc"sv,
  };
  constexpr auto ADDITIONAL_FILES_ZIP = "additional_files.zip"sv;
  constexpr auto ZIP_SATELLITE_TRACK = "satellite/track.psf"sv;
  constexpr auto ZIP_MISSING_TRACK = "missing/track.psf"sv;
  constexpr auto ZIP_MULTITRACK = "multitrack/test.mod"sv;
  constexpr auto MISSING_RAW_SATELLITE = "+1000"sv;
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

  Binary::Container::Ptr MakePsf(StringView lib, StringView title)
  {
    Binary::DataBuilder result;
    const char signature[] = {'P', 'S', 'F', 1};
    result.Add(Binary::View(signature, sizeof(signature)));
    std::memset(result.Allocate(3 * sizeof(uint32_t)), 0, 3 * sizeof(uint32_t));
    String tags;
    if (!lib.empty() || !title.empty())
    {
      tags = "[TAG]\n";
      if (!lib.empty())
      {
        tags += String("_lib=") + String(lib) + "\n";
      }
      if (!title.empty())
      {
        tags += String("title=") + String(title) + "\n";
      }
    }
    if (!tags.empty())
    {
      result.Add(Binary::View(tags.data(), tags.size()));
    }
    return result.CaptureResult();
  }

  struct AdditionalFilesData
  {
    Binary::Container::Ptr Data;
    String Path;
  };

  AdditionalFilesData MakeRawAdditionalFiles(bool available)
  {
    // Library data goes first and has no tags, so its parser stops at its own data end
    // instead of consuming the following track; the track refers to it by raw offset.
    constexpr std::size_t LIB_OFFSET = 64;
    constexpr std::size_t HEAD_OFFSET = 128;
    const auto lib = MakePsf({}, {});
    const auto track =
        MakePsf(available ? String("+") + std::to_string(LIB_OFFSET) : String(MISSING_RAW_SATELLITE), "Track"sv);
    Binary::DataBuilder result;
    if (available)
    {
      result.Resize(LIB_OFFSET);
      result.Add(Binary::View(*lib));
      result.Resize(HEAD_OFFSET);
    }
    result.Add(Binary::View(*track));
    return {result.CaptureResult(), available ? String("+") + std::to_string(HEAD_OFFSET) : String("+0")};
  }

  struct DetectedModule
  {
    String Path;
    String Chain;
    String Container;
    String Type;
    String Title;
    Time::Milliseconds Duration;
    std::size_t DataSize;
    Binary::Container::Ptr Data;
  };

  class CollectCallback : public Module::DetectCallback
  {
  public:
    void ProcessModule(const DataLocation& location, Module::Holder::Ptr holder) override
    {
      const auto data = location.GetData();
      const auto properties = holder->GetModuleProperties();
      const auto type = Parameters::GetString(*properties, Module::ATTR_TYPE);
      const auto chain = location.GetPluginsChain();
      if (chain->Empty() || chain->Elements().back() != type)
      {
        throw std::runtime_error("Module location does not end with the module type");
      }
      const auto containers = chain->GetParent();
      if (Parameters::GetString(*properties, Module::ATTR_CONTAINER) != containers->AsString())
      {
        throw std::runtime_error("Module containers do not match the location chain parent");
      }
      Modules.push_back({location.GetPath()->AsString(), chain->AsString(), containers->AsString(), type,
                         Parameters::GetString(*properties, Module::ATTR_TITLE),
                         holder->GetModuleInformation().Duration, data->Size(), data});
    }

    Log::ProgressCallback* GetProgress() const override
    {
      return nullptr;
    }

    std::vector<DetectedModule> Modules;
  };

  struct UnknownData
  {
    String Path;
    String Chain;
    Binary::Container::Ptr Data;
  };

  class CollectUnknownDataCallback : public CollectCallback
  {
  public:
    void ProcessUnknownData(const DataLocation& location) override
    {
      Unknown.push_back({location.GetPath()->AsString(), location.GetPluginsChain()->AsString(), location.GetData()});
    }

    std::vector<UnknownData> Unknown;
  };

  class ShadowedSizeCallback : public CollectCallback
  {
  public:
    Parameters::Accessor::Ptr GetModuleOverrides(StringView /*subpath*/) const override
    {
      auto overrides = Parameters::Container::Create();
      overrides->SetValue(Module::ATTR_SIZE, 1);
      overrides->SetValue(Module::ATTR_TITLE, "Overridden"sv);
      return overrides;
    }
  };

  std::vector<DetectedModule> Detect(const Service& service, const Binary::Container::Ptr& data)
  {
    CollectCallback callback;
    service.DetectModules(data, callback);
    return std::move(callback.Modules);
  }

  class OpenCallback : public Module::OverridesProvider
  {
  public:
    Parameters::Accessor::Ptr GetModuleOverrides(StringView subpath) const override
    {
      auto result = Parameters::Container::Create();
      result->SetValue(Module::ATTR_SUBPATH, String(subpath));
      return result;
    }
  };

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
    const OpenCallback callback;
    const auto holder = service.OpenModule(data, path, &callback).first;
    Check(!!holder, "Failed to open module");
    const auto actual = Parameters::GetString(*holder->GetModuleProperties(), Module::ATTR_TITLE);
    Check(actual == title, "Unexpected module title");
    return holder;
  }

  void CheckOpenFails(const Service& service, const Binary::Container::Ptr& data, StringView path)
  {
    try
    {
      const OpenCallback callback;
      service.OpenModule(data, path, &callback);
    }
    catch (const Error&)
    {
      return;
    }
    throw std::runtime_error("Expected module open to fail");
  }

  void CheckTrackPaths(const std::vector<DetectedModule>& modules, StringView prefix)
  {
    for (uint_t idx = 0; idx != modules.size(); ++idx)
    {
      const auto expected = String(prefix) + "#" + std::to_string(idx + 1);
      Check(modules[idx].Path == expected, "Unexpected track path");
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

  void CheckOpenData(const Service& service, const Binary::Container::Ptr& data, StringView path,
                     const Binary::Container::Ptr& expected)
  {
    const auto opened = service.OpenModule(data, path);
    Check(!!opened.first, "Failed to open module");
    CheckData(opened.second->GetData(), expected);
  }

  void CheckAdditionalFiles(const Service& service, const Binary::Container::Ptr& data, StringView path, bool available,
                            StringView missing = {})
  {
    try
    {
      const auto opened = service.OpenModule(data, path);
      Check(available, "Expected additional files resolution failure");
      Check(!!opened.first, "Failed to open module");
      const auto title = Parameters::GetString(*opened.first->GetModuleProperties(), Module::ATTR_TITLE);
      Check(title == "Track", String("Unexpected module title: ") + title);
      opened.first->GetModuleInformation();
    }
    catch (const Error& e)
    {
      const auto details = e.ToString();
      Check(!available, String("Unexpected additional files resolution failure: ") + details);
      Check(details.find("additional files") != String::npos, String("Unexpected error: ") + details);
      Check(details.find(missing) != String::npos, String("Missing satellite is not identified: ") + details);
    }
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

  class CollectPlayerPaths : public PlayerDetectCallback
  {
  public:
    Parameters::Accessor::Ptr GetModuleOverrides(StringView /*subpath*/) const override
    {
      return {};
    }

    void ProcessModule(const DataLocation& location, Module::Holder::Ptr /*holder*/,
                       Parameters::Container& /*properties*/) override
    {
      Paths.push_back(location.GetPath()->AsString());
    }

    std::vector<String> Paths;
  };

  void TestLiteralTrackPath(Parameters::Accessor::Ptr params)
  {
    std::cout << "Testing literal track-like path is not treated as selection" << std::endl;
    const auto data = ReadFile(MULTI_TRACK);
    const auto& plugins = PlayerPlugin::Enumerate();
    const auto plugin =
        std::find_if(plugins.begin(), plugins.end(), [](const auto& candidate) { return candidate->Id() == "SID"_id; });
    Check(plugin != plugins.end(), "SID plugin not registered");
    CollectPlayerPaths callback;
    const auto result = (*plugin)->Detect(std::move(params), CreateLocation(data, ""sv, "#2"sv), callback);
    Check(result->GetMatchedDataSize() == data->Size(), "Unexpected matched size");
    Check(callback.Paths.size() == MULTI_TRACKS_COUNT, "Unexpected detected modules count");
    for (uint_t idx = 0; idx != callback.Paths.size(); ++idx)
    {
      Check(callback.Paths[idx] == "#2/#" + std::to_string(idx + 1), "Unexpected detected track path");
    }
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
    CheckOpenData(service, AddTail(pt3, PREFIX_SIZE), {}, pt3);
    CheckOpenData(service, AddTail(pt3, PREFIX_SIZE), "+0"sv, pt3);

    std::cout << "Testing multitrack plugin with trailing data" << std::endl;
    const auto sid = ReadFile(MULTI_TRACK);
    // SID header has no data size, so decoder treats all trailing bytes as SID data
    CheckTrailingData(service, sid, MULTI_TRACKS_COUNT, sid->Size() + PREFIX_SIZE);
    const auto nsfe = ReadPath(NSFE_TRACK);
    CheckTrailingData(service, nsfe, NSFE_TRACKS_COUNT, nsfe->Size());
    CheckOpenData(service, AddTail(nsfe, PREFIX_SIZE), "#2", nsfe);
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

  void TestMtcWrapper(const Service& service)
  {
    std::cout << "Testing MTC wrapper metadata" << std::endl;
    for (const auto path : MTC_TRACKS)
    {
      const auto data = ReadPath(path);
      const auto opened = service.OpenModule(data, {});
      Check(!!opened.first, "Failed to open MTC");
      const auto properties = opened.first->GetModuleProperties();
      const auto size = Parameters::GetInteger<std::size_t>(*properties, Module::ATTR_SIZE);
      Check(size == opened.second->GetData()->Size(), "MTC holder size does not match location");
      const auto type = Parameters::GetString(*properties, Module::ATTR_TYPE);
      Check(!type.empty(), "MTC holder type is empty");
      const auto chain = opened.second->GetPluginsChain();
      Check(chain->Elements().back() == type, "MTC location does not end with the module type");
      Check(Parameters::GetString(*properties, Module::ATTR_CONTAINER) == chain->GetParent()->AsString(),
            "MTC module containers do not match the location chain parent");
    }
  }

  void TestNestedMtcConversion(const Service& service)
  {
    std::cout << "Testing nested MTC AY conversion" << std::endl;
    const auto pt3 = ReadPath(PT3_TRACK);
    const auto innerBuilder = Formats::Chiptune::MultiTrackContainer::CreateBuilder();
    innerBuilder->StartTrack(0);
    innerBuilder->SetData(pt3);
    innerBuilder->SetProperty("zxtune.core.frameduration", "50000");
    const auto inner = Binary::CreateContainer(innerBuilder->GetResult());
    const auto outerBuilder = Formats::Chiptune::MultiTrackContainer::CreateBuilder();
    outerBuilder->StartTrack(0);
    outerBuilder->SetData(inner);
    const auto outer = Binary::CreateContainer(outerBuilder->GetResult());
    const auto opened = service.OpenModule(outer, {});
    Check(!!opened.first, "Failed to open nested MTC");
    auto renderParams = Parameters::Container::Create();
    renderParams->SetValue("zxtune.core.frameduration", 100000);
    const auto renderer = opened.first->CreateRenderer(44100, renderParams);
    Check(!!renderer, "Failed to create nested MTC renderer");
    renderer->Render();
    Check(renderer->GetState().At.Get() == 50, "MTC child playback did not keep the override");
    const auto* delegate = Module::Multi::GetDelegateHolder(*opened.first);
    Check(!!delegate, "Failed to unwrap nested MTC holder");
    const auto frameDuration =
        Parameters::Find<Parameters::ZXTune::Core::FrameDuration>(*delegate->GetModuleProperties());
    Check(frameDuration && frameDuration->Get() == 50000, "MTC override did not reach the child");
    const auto converted =
        Module::Convert(*opened.first, Module::Conversion::PSGConvertParam{}, opened.first->GetModuleProperties());
    Check(!!converted, "Failed to convert nested MTC AY module");
  }

  void TestShadowedSourceSize(const Service& service, Parameters::Accessor::Ptr params)
  {
    std::cout << "Testing callback-provided size does not limit module location" << std::endl;
    const auto pt3 = ReadPath(PT3_TRACK);
    const auto& plugins = PlayerPlugin::Enumerate();
    const auto plugin =
        std::find_if(plugins.begin(), plugins.end(), [](const auto& candidate) { return candidate->Id() == "PT3"_id; });
    Check(plugin != plugins.end(), "PT3 plugin not registered");
    CollectPlayerPaths direct;
    const auto result = (*plugin)->Detect(params, CreateLocation(AddTail(pt3, PREFIX_SIZE)), direct);
    Check(result->GetMatchedDataSize() == pt3->Size(), "Unexpected matched size");
    Check(direct.Paths.size() == 1, "Unexpected detected modules count");
    ShadowedSizeCallback serviceCallback;
    service.DetectModules(AddTail(pt3, PREFIX_SIZE), serviceCallback);
    Check(serviceCallback.Modules.size() == 1, "Service ignored the module overrides");
    Check(serviceCallback.Modules.front().Title == "Overridden"sv, "Service ignored the module overrides");
    CheckData(serviceCallback.Modules.front().Data, pt3);

    const auto properties = Parameters::Container::Create();
    const auto opened = (*plugin)->TryOpen(std::move(params), pt3, properties);
    Check(!!opened.first, "Failed to open PT3");
    Check(opened.second && opened.second->Size() == pt3->Size(), "Unexpected source size");
    Check(!properties->FindInteger(Module::ATTR_SIZE), "TryOpen published source size");
    Check(!properties->FindInteger(Module::ATTR_CRC), "TryOpen published source CRC");
    Check(!properties->FindInteger(Module::ATTR_FIXEDCRC), "TryOpen published source fixed CRC");

    const auto viaService = service.OpenModule(pt3, {});
    Check(!!viaService.first, "Failed to open PT3 via service");
    const auto serviceProperties = viaService.first->GetModuleProperties();
    Check(Parameters::GetInteger<std::size_t>(*serviceProperties, Module::ATTR_SIZE) == pt3->Size(),
          "Service did not publish source size");
    Check(!!serviceProperties->FindInteger(Module::ATTR_CRC), "Service did not publish source CRC");
    Check(!!serviceProperties->FindInteger(Module::ATTR_FIXEDCRC), "Service did not publish source fixed CRC");
    const auto chain = viaService.second->GetPluginsChain();
    Check(chain->Elements().back() == Parameters::GetString(*serviceProperties, Module::ATTR_TYPE),
          "Service location does not end with the module type");
    Check(Parameters::GetString(*serviceProperties, Module::ATTR_CONTAINER) == chain->GetParent()->AsString(),
          "Service module containers do not match the location chain parent");

    const auto original = CreateLocation(AddTail(pt3, PREFIX_SIZE), "ZIP"sv, "track.pt3"sv);
    const auto sourceLocation = ReplaceLocationData(original, opened.second);
    const auto moduleLocation = CreateModuleLocation(sourceLocation, "PT3"_id);
    Check(moduleLocation->GetPluginsChain()->GetParent()->AsString() == "ZIP"sv, "Unexpected original module chain");
    Check(moduleLocation->GetPluginsChain()->Elements().back() == "PT3"sv, "Unexpected module type");
    Check(moduleLocation->GetPath()->AsString() == "track.pt3"sv, "Unexpected module path");
    CheckData(moduleLocation->GetData(), pt3);

    const auto subtrack = CreateSubpathLocation(original, pt3, "#1"sv);
    Check(subtrack->GetPluginsChain()->AsString() == "ZIP"sv, "Unexpected subtrack module chain");
    Check(subtrack->GetPath()->AsString() == "track.pt3/#1"sv, "Unexpected subtrack path");
    CheckData(subtrack->GetData(), pt3);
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

  void TestAdditionalFiles(const Service& service)
  {
    std::cout << "Testing available additional files in raw data" << std::endl;
    const auto availableRaw = MakeRawAdditionalFiles(true);
    CheckAdditionalFiles(service, availableRaw.Data, availableRaw.Path, true);
    std::cout << "Testing unavailable additional files in raw data" << std::endl;
    const auto unavailableRaw = MakeRawAdditionalFiles(false);
    CheckAdditionalFiles(service, unavailableRaw.Data, unavailableRaw.Path, false, MISSING_RAW_SATELLITE);
    std::cout << "Testing available additional files in zip archive" << std::endl;
    const auto archive = ReadPath(ADDITIONAL_FILES_ZIP);
    CheckAdditionalFiles(service, archive, ZIP_SATELLITE_TRACK, true);
    std::cout << "Testing unavailable additional files in zip archive" << std::endl;
    CheckAdditionalFiles(service, archive, ZIP_MISSING_TRACK, false, "lib.psf"sv);
    std::cout << "Testing unavailable additional files detection in zip archive" << std::endl;
    CollectUnknownDataCallback unknown;
    service.DetectModules(archive, unknown);
    const auto missing = std::find_if(unknown.Unknown.begin(), unknown.Unknown.end(),
                                      [](const auto& entry) { return entry.Path == ZIP_MISSING_TRACK; });
    Check(missing != unknown.Unknown.end(), "Missing module is not reported as unknown");
    Check(missing->Chain == "ZIP>PSF"sv, "Unexpected unknown module chain");
    CheckData(missing->Data, MakePsf("lib.psf"sv, "Track"sv));
    Check(std::none_of(unknown.Modules.begin(), unknown.Modules.end(),
                       [](const auto& entry) { return entry.Path == ZIP_MISSING_TRACK; }),
          "Failed module is reported as detected");
  }

  void TestMultitrackArchiveMember(const Service& service)
  {
    std::cout << "Testing explicit multitrack archive track path" << std::endl;
    const auto data = ReadPath(ADDITIONAL_FILES_ZIP);
    const auto detected = Detect(service, data);
    std::vector<DetectedModule> modules;
    for (const auto& module : detected)
    {
      if (module.Path.starts_with(String(ZIP_MULTITRACK) + "/"))
      {
        modules.push_back(module);
      }
    }
    Check(modules.size() == 2, "Unexpected detected modules count");
    for (const auto& module : modules)
    {
      const auto opened = service.OpenModule(data, module.Path);
      Check(!!opened.first, "Failed to open module");
      const auto path = opened.second->GetPath()->AsString();
      Check(path == module.Path, String("Location is not bound to the opened track: ") + path);
      Check(opened.first->GetModuleInformation().Duration == module.Duration, "Opened wrong track");
      const auto properties = opened.first->GetModuleProperties();
      const auto type = Parameters::GetString(*properties, Module::ATTR_TYPE);
      const auto chain = opened.second->GetPluginsChain();
      const auto& elements = chain->Elements();
      Check(elements.back() == type, "Archive module location does not end with the module type");
      Check(std::count(elements.begin(), elements.end(), type) == 1,
            "Archive module location contains duplicated module type");
      Check(chain->AsString() == module.Chain,
            String("Detection and open plugin chains differ: ") + chain->AsString() + " != " + module.Chain);
      Check(Parameters::GetString(*properties, Module::ATTR_CONTAINER) == module.Container,
            "Detection and open containers differ");
      Check(type == module.Type, "Detection and open module types differ");
      const auto openedSource = opened.second->GetData();
      CheckData(openedSource, module.Data);
      const auto* detectedTrack = dynamic_cast<const Formats::Multitrack::Container*>(module.Data.get());
      const auto* openedTrack = dynamic_cast<const Formats::Multitrack::Container*>(openedSource.get());
      Check(detectedTrack && openedTrack && detectedTrack->StartTrackIndex() == openedTrack->StartTrackIndex(),
            "Detection and open track indexes differ");
    }
    CheckOpenFails(service, data, ZIP_MULTITRACK);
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
    TestLiteralTrackPath(params);
    TestOpenMpt(*service);
    TestTrailingData(*service);
    TestExternalParsingTrailingData(*service);
    TestComposite(*service);
    TestMtcWrapper(*service);
    TestNestedMtcConversion(*service);
    TestAdditionalFiles(*service);
    TestMultitrackArchiveMember(*service);
    TestShadowedSourceSize(*service, params);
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
