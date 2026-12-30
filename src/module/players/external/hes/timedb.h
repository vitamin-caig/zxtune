#pragma once

#include "binary/view.h"
#include "time/duration.h"

#include "types.h"

#include <optional>

namespace Module::Hes
{
  std::optional<uint_t> GetTrackBound(Binary::View data);
  std::optional<Time::Seconds> GetTrackDuration(Binary::View data, uint_t index);
}  // namespace Module::Hes
