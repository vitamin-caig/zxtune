/**
 *
 * @file
 *
 * @brief  SC68 disk format
 *
 **/

#pragma once

#include "formats/chiptune/common/builder_meta.h"

#include "binary/view.h"
#include "formats/multitrack/container.h"
#include "time/duration.h"

#include "string_view.h"

namespace Formats::Multitrack::SC68
{
  enum Hardware : uint32_t
  {
    YM = 1,
    DMA = 2,
    PAULA = 4,
    MICROWIRE = 16,
  };

  class Builder
  {
  public:
    virtual ~Builder() = default;

    // Callbacks follow chunk order. Metadata may precede the first StartTrack.
    // Data, title, and author carry forward until replaced, including empty text.
    // Views borrow the input. Discard builder results if Parse fails.
    virtual void StartTrack(uint_t /*index*/) {}
    virtual Chiptune::MetaBuilder& GetMetaBuilder() = 0;
    virtual void SetData(Binary::View /*data*/) {}
    virtual void SetReplay(StringView /*name*/) {}
    virtual void SetAddress(uint32_t /*address*/) {}      // Default: 0x10000.
    virtual void SetSelector(uint32_t /*selector*/) {}    // Default: track index + 1.
    virtual void SetFrequency(uint32_t /*frequency*/) {}  // Default: 50 Hz.
    virtual void SetHardware(uint32_t /*hardware*/) {}    // Default: YM.
    virtual void SetSeconds(Time::Seconds /*seconds*/) {}
    virtual void SetFrames(uint32_t /*frames*/) {}
    virtual void SetLoopFrames(uint32_t /*frames*/) {}
    virtual void SetTraversals(int32_t /*traversals*/) {}
  };

  Container::Ptr Parse(const Binary::Container& data, Builder& target);
  Builder& GetStubBuilder();
}  // namespace Formats::Multitrack::SC68
