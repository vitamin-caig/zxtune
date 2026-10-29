#pragma once

#include "devices/aym/chip.h"

#include "devices/m68k.h"
#include "sound/chunk.h"

namespace Module::Atari
{
  inline constexpr uint_t CPU_CLOCK_DIVISOR = 4;
  inline constexpr uint_t YM_CLOCK_DIVISOR = 16;

  class Machine
  {
  public:
    using Ptr = std::unique_ptr<Machine>;
    virtual ~Machine() = default;

    virtual void Reset() = 0;
    // The 68000 loader requires an even guest address.
    virtual void Load(uint32_t addr, Binary::View data) = 0;
    virtual bool Call(uint32_t addr, uint32_t d0, uint32_t budget) = 0;
    virtual void SetTimerC(uint32_t handler, uint32_t frequency) = 0;
    virtual void StartPlayback() = 0;
    virtual Time::AtMicrosecond GetTime() const = 0;
    virtual void Advance(Time::AtMicrosecond target) = 0;
    virtual void DiscardAudio(Time::AtMicrosecond target) = 0;
    virtual void SetDmaInterpolation(bool enabled) = 0;
    virtual Sound::Chunk RenderAudio(Time::AtMicrosecond target, bool dmaMuted) = 0;
  };

  Machine::Ptr CreateMachine(Devices::AYM::Chip::Ptr ay, uint_t rate, Devices::M68K::ChipParameters::Ptr cpu);
}  // namespace Module::Atari
