/**
 *
 * @file
 *
 * @brief  libopenmpt-based formats support
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "module/players/factory.h"

#include "formats/multitrack/decoder.h"

#include "string_view.h"

namespace Module::MPT
{
  MultitrackFactory::Ptr CreateMultitrackFactory(StringView id);
}  // namespace Module::MPT

namespace Formats::Multitrack
{
  Decoder::Ptr CreateMPTDecoder(StringView format, StringView description);
}  // namespace Formats::Multitrack
