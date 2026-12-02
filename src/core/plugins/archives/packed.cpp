/**
 *
 * @file
 *
 * @brief  Archive plugin implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "core/plugins/archives/packed.h"

#include "core/plugins/scan_result.h"

#include "core/plugin_attrs.h"

#include "make_ptr.h"
#include "string_view.h"

#include <utility>

namespace ZXTune
{
  const auto ARCHIVE_PLUGIN_PREFIX = "+un"sv;

  String EncodeArchivePluginToPath(PluginId pluginId)
  {
    // TODO: Concat(StringView...)
    return String{ARCHIVE_PLUGIN_PREFIX} + pluginId;
  }

  bool IsArchivePluginPathComponent(StringView component)
  {
    return 0 == component.find(ARCHIVE_PLUGIN_PREFIX);
  }

  StringView DecodeArchivePluginFromPathComponent(StringView component)
  {
    return IsArchivePluginPathComponent(component) ? component.substr(ARCHIVE_PLUGIN_PREFIX.size()) : StringView{};
  }

  class CommonArchivePlugin : public ArchivePlugin
  {
  public:
    CommonArchivePlugin(PluginId id, uint_t caps, Formats::Packed::Decoder::Ptr decoder)
      : Identifier(id)
      , Caps(caps)
      , Decoder(std::move(decoder))
    {}

    PluginId Id() const override
    {
      return Identifier;
    }

    StringView Description() const override
    {
      return Decoder->GetDescription();
    }

    uint_t Capabilities() const override
    {
      return Caps;
    }

    Binary::Format::Ptr GetFormat() const override
    {
      return Decoder->GetFormat();
    }

    Analysis::Result::Ptr Detect(Parameters::Accessor::Ptr params, const DataLocation& input,
                                 ArchiveCallback& callback) const override
    {
      if (auto subData = Decoder->Decode(*input.Data))
      {
        const auto packedSize = subData->PackedSize();
        auto subPath = EncodeArchivePluginToPath(Identifier);
        auto subLocation = CreateNestedLocation(input, std::move(subData), Identifier, subPath);
        callback.ProcessData(std::move(subLocation));
        return Analysis::CreateMatchedResult(packedSize);
      }
      return ZXTune::CreateUnmatchedResult(*params, Decoder->GetFormat(), input.Data);
    }

    std::optional<DataLocation> TryOpen(const Parameters::Accessor& /*params*/, const DataLocation& input,
                                        const Subpath& pathToOpen) const override
    {
      const auto pathComponent = pathToOpen.Front();
      const auto pluginId = DecodeArchivePluginFromPathComponent(pathComponent);
      if (pluginId != Identifier)
      {
        return {};
      }
      if (auto subData = Decoder->Decode(*input.Data))
      {
        return CreateNestedLocation(input, std::move(subData), Identifier, pathComponent);
      }
      return std::nullopt;
    }

  private:
    const PluginId Identifier;
    const uint_t Caps;
    const Formats::Packed::Decoder::Ptr Decoder;
  };
}  // namespace ZXTune

namespace ZXTune
{
  ArchivePlugin::Ptr CreateArchivePlugin(PluginId id, uint_t caps, Formats::Packed::Decoder::Ptr decoder)
  {
    return MakePtr<CommonArchivePlugin>(id, caps | Capabilities::Category::CONTAINER, std::move(decoder));
  }
}  // namespace ZXTune
