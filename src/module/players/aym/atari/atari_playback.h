#pragma once

#include "devices/aym/chip.h"

#include "devices/m68k.h"
#include "sound/chunk.h"

namespace Module::Atari
{
  inline constexpr uint_t CPU_CLOCK_DIVISOR = 4;
  inline constexpr uint_t YM_CLOCK_DIVISOR = 16;

  enum class PeripheralTiming
  {
    OutputClock,
    MachineClock,
  };

  class Machine
  {
  public:
    using Ptr = std::unique_ptr<Machine>;
    virtual ~Machine() = default;

    virtual void Reset() = 0;
    // The 68000 loader requires an even guest address.
    virtual void Load(uint32_t addr, Binary::View data) = 0;
    virtual void SetRegisters(const std::array<uint32_t, 8>& data, const std::array<uint32_t, 7>& address) = 0;
    virtual bool Call(uint32_t addr, std::optional<uint32_t> d0, uint32_t budget, uint32_t stackReserve = 0) = 0;
    virtual void SetTimerC(uint32_t handler, uint32_t frequency, bool hostOwned) = 0;
    virtual void ResetMfpWithVectorRegister() = 0;
    virtual void Set60Hz(bool enabled) = 0;
    virtual void StartPlayback() = 0;
    virtual void TrackMixChanges() = 0;

    virtual Time::AtMicrosecond GetTime() const = 0;
    virtual void Advance(Time::AtMicrosecond target) = 0;
    virtual bool HasSamplesTill(Time::AtMicrosecond target) const = 0;
    virtual void DiscardAudio(Time::AtMicrosecond target) = 0;
    virtual void SetDmaInterpolation(bool enabled) = 0;
    virtual Sound::Chunk RenderAudio(Time::AtMicrosecond target, bool dmaMuted) = 0;
    // Use coefficients recorded by TrackMixChanges(), with interpolation selected at output time.
    virtual Sound::Chunk RenderTimedAudio(Time::AtMicrosecond target, bool dmaMuted, bool interpolate) = 0;
  };

  bool CanLoadReplay(uint32_t address, std::size_t size);
  Machine::Ptr CreateMachine(Devices::AYM::Chip::Ptr ay, uint_t rate, Devices::M68K::ChipParameters::Ptr cpu,
                             PeripheralTiming timing);
}  // namespace Module::Atari
