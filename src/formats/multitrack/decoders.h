/**
 *
 * @file
 *
 * @brief  Multitrack decoders factories
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "formats/multitrack/decoder.h"

#include <optional>

namespace Formats::Multitrack
{
  Decoder::Ptr CreateSIDDecoder();
  Decoder::Ptr CreateNSFDecoder();
  Decoder::Ptr CreateNSFEDecoder();
  Decoder::Ptr CreateGBSDecoder();
  Decoder::Ptr CreateSAPDecoder();
  Decoder::Ptr CreateKSSXDecoder();
  using HESTrackBoundLookup = std::optional<uint_t> (*)(Binary::View);
  Decoder::Ptr CreateHESDecoder(HESTrackBoundLookup lookup);
  Decoder::Ptr CreateSNDHDecoder();
  Decoder::Ptr CreateSC68Decoder();
}  // namespace Formats::Multitrack
