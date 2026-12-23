/**
 *
 * @file
 *
 * @brief  SC68 disk decoder
 *
 **/

#include "formats/multitrack/sc68.h"

#include "formats/chiptune/common/container.h"

#include "binary/container_base.h"
#include "binary/format.h"
#include "binary/input_stream.h"
#include "formats/multitrack/container.h"
#include "formats/multitrack/decoders.h"

#include "byteorder.h"
#include "contract.h"
#include "make_ptr.h"

namespace Formats::Multitrack::SC68
{
  constexpr auto MAGIC_V1 = "SC68 Music-file / (c) (BeN)jamin Gerard / SasHipA-Dev  \0"sv;
  constexpr auto MAGIC_V2 = "SC68 M2\0"sv;

  StringView AsString(Binary::View data)
  {
    return data ? StringView(static_cast<const char*>(data.Start()), data.Size()) : StringView();
  }

  std::size_t MagicSize(Binary::View data)
  {
    if (AsString(data).starts_with(MAGIC_V1))
    {
      return MAGIC_V1.size();
    }
    return AsString(data).starts_with(MAGIC_V2) ? MAGIC_V2.size() : 0;
  }

  uint32_t Number(Binary::View data, uint32_t fallback = 0)
  {
    Require(data.Size() == sizeof(uint32_t));
    const auto value = ReadLE<uint32_t>(data.Start());
    return value ? value : fallback;
  }

  StringView Text(Binary::DataInputStream& stream)
  {
    return stream.ReadCString(stream.GetRestSize());
  }

  class Container : public Binary::BaseContainer<Multitrack::Container, Chiptune::Container>
  {
  public:
    Container(Chiptune::Container::Ptr data, uint_t count, uint_t index)
      : BaseContainer(std::move(data))
      , Count(count)
      , Index(index)
    {}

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
      return Count;
    }
    uint_t StartTrackIndex() const override
    {
      return Index;
    }

  private:
    const uint_t Count;
    const uint_t Index;
  };

  Multitrack::Container::Ptr Parse(const Binary::Container& data, Builder& target)
  {
    try
    {
      const auto magic = MagicSize(data);
      if (!magic || data.Size() - magic < 8)
      {
        return {};
      }
      Binary::DataInputStream header(Binary::View(data).SubView(magic));
      Require(AsString(header.ReadData(4)) == "SC68"sv);
      const auto size = Number(header.ReadData(4));
      Require(size > 8);
      Binary::DataInputStream chunks(header.ReadData(size - 8));
      uint_t count = 0;
      uint_t defaultTrack = 0;
      bool hasData = false;
      while (chunks.GetRestSize())
      {
        const auto tag = AsString(chunks.ReadData(4));
        Require(tag.starts_with("SC"sv));
        const auto value = chunks.ReadData(Number(chunks.ReadData(4)));
        if (tag == "SCEF"sv)
        {
          break;
        }
        if (tag == "SCMU"sv)
        {
          Require(count < 63);
          Require(!count || hasData);
          target.StartTrack(count++);
        }
        else if (tag == "SCDF"sv)
        {
          defaultTrack = Number(value);
        }
        else if (tag == "SCFN"sv || tag == "SCMN"sv || tag == "SCAN"sv || tag == "SCTG"sv || tag == "SCRE"sv)
        {
          Require(value.Size() != 0);
          Binary::DataInputStream text(value);
          const auto key = Text(text);
          const auto contents = tag == "SCTG"sv ? Text(text) : key;
          if (tag == "SCFN"sv || tag == "SCMN"sv || (tag == "SCTG"sv && key == "title"sv))
          {
            target.GetMetaBuilder().SetTitle(contents);
          }
          else if (tag == "SCAN"sv || (tag == "SCTG"sv && (key == "artist"sv || key == "author"sv)))
          {
            target.GetMetaBuilder().SetAuthor(contents);
          }
          else if (tag == "SCRE"sv)
          {
            Require(count != 0 && !contents.empty());
            target.SetReplay(contents);
          }
        }
        else if (count)
        {
          if (tag == "SCDA"sv)
          {
            hasData = bool(value);
            target.SetData(value);
          }
          else if (tag == "SCAT"sv)
          {
            target.SetAddress(Number(value, 0x10000));
          }
          else if (tag == "SCD0"sv)
          {
            target.SetSelector(Number(value, count));
          }
          else if (tag == "SCFQ"sv)
          {
            target.SetFrequency(Number(value, 50));
          }
          else if (tag == "SCTY"sv)
          {
            target.SetHardware(Number(value, YM));
          }
          else if (tag == "SCTI"sv)
          {
            target.SetSeconds(Time::Seconds(Number(value)));
          }
          else if (tag == "SCFR"sv)
          {
            target.SetFrames(Number(value));
          }
          else if (tag == "SCLF"sv)
          {
            target.SetLoopFrames(Number(value));
          }
          else if (tag == "SCLP"sv)
          {
            target.SetTraversals(int32_t(Number(value)));
          }
        }
      }
      Require(count != 0 && hasData);
      const auto source = data.GetSubcontainer(0, magic + size);
      return MakePtr<Container>(Chiptune::CreateCalculatingCrcContainer(*source), count,
                                defaultTrack < count ? defaultTrack : 0);
    }
    catch (const std::exception&)
    {
      return {};
    }
  }

  class Signature : public Binary::Format
  {
  public:
    bool Match(Binary::View data) const override
    {
      return MagicSize(data) != 0;
    }
  };

  Builder& GetStubBuilder()
  {
    static class StubBuilder : public Builder
    {
      Chiptune::MetaBuilder& GetMetaBuilder() override
      {
        return Chiptune::GetStubMetaBuilder();
      }
    } stub;
    return stub;
  }

  class Decoder : public Multitrack::Decoder
  {
  public:
    StringView GetDescription() const override
    {
      return "SC68 Atari ST/Amiga disk"sv;
    }
    Binary::Format::Ptr GetFormat() const override
    {
      return Format;
    }
    bool Check(Binary::View data) const override
    {
      return Format->Match(data);
    }

    Multitrack::Container::Ptr Decode(const Binary::Container& data) const override
    {
      return Parse(data, GetStubBuilder());
    }

  private:
    const Binary::Format::Ptr Format = MakePtr<Signature>();
  };
}  // namespace Formats::Multitrack::SC68

namespace Formats::Multitrack
{
  Decoder::Ptr CreateSC68Decoder()
  {
    return MakePtr<SC68::Decoder>();
  }
}  // namespace Formats::Multitrack
