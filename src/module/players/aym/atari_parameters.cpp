#include "module/players/aym/atari_parameters.h"

#include "module/players/aym/atari/atari_playback.h"

#include "core/parameters.h"

#include "make_ptr.h"

namespace Module::AtariPlayer
{
  //! The stereo STe DMA stream is exposed as one channel after the five YM2149 voices
  const Strings::Array DMA_CHANNELS{"DMA"};
  const uint_t DMA_MASK = 1 << Devices::AYM::VOICES;

  //! Parameters adapter answering the device-specific settings from the Atari master clock and
  //! the STe wiring. The module properties (including the per-item ones) take priority, while
  //! global settings are shadowed by the fixed hardware defaults
  class AtariParametersAdapter : public Parameters::Accessor
  {
  public:
    AtariParametersAdapter(Parameters::Accessor::Ptr moduleProps, Parameters::Accessor::Ptr delegate,
                           uint_t defaultMasterClock = Parameters::ZXTune::Core::Atari::Clockrate::Default)
      : ModuleProps(std::move(moduleProps))
      , Delegate(std::move(delegate))
      , DefaultMasterClock(defaultMasterClock)
    {}

    uint_t Version() const override
    {
      return Delegate->Version();
    }

    std::optional<Parameters::IntType> FindInteger(Parameters::Identifier name) const override
    {
      if (IsHardwareFixed(name))
      {
        if (const auto val = ModuleProps->FindInteger(name))
        {
          return val;
        }
        if (name == Parameters::ZXTune::Core::AYM::Chip::Key)
        {
          return Parameters::IntType(Devices::AYM::TYPE_YM2149F);
        }
        if (name == Parameters::ZXTune::Core::AYM::Layout::Key)
        {
          // The STe wires the three YM2149 outputs to a single mono node feeding the LMC1992
          return Parameters::IntType(Devices::AYM::LAYOUT_MONO);
        }
        return Parameters::IntType(MasterClock() / Atari::YM_CLOCK_DIVISOR);
      }
      if (const auto val = Delegate->FindInteger(name))
      {
        return val;
      }
      if (name == Parameters::ZXTune::Core::M68K::Clockrate::Key)
      {
        return Parameters::IntType(MasterClock() / Atari::CPU_CLOCK_DIVISOR);
      }
      return std::nullopt;
    }

    std::optional<Parameters::StringType> FindString(Parameters::Identifier name) const override
    {
      return Delegate->FindString(name);
    }

    Binary::Data::Ptr FindData(Parameters::Identifier name) const override
    {
      return Delegate->FindData(name);
    }

    void Process(Parameters::Visitor& visitor) const override
    {
      Delegate->Process(visitor);
    }

  private:
    static bool IsHardwareFixed(Parameters::Identifier name)
    {
      return name == Parameters::ZXTune::Core::AYM::Chip::Key || name == Parameters::ZXTune::Core::AYM::Layout::Key
             || name == Parameters::ZXTune::Core::AYM::Clockrate::Key;
    }

    uint_t MasterClock() const
    {
      using Parameters::ZXTune::Core::Atari::Clockrate;
      const auto val = Delegate->FindInteger(Clockrate::Key).value_or(DefaultMasterClock);
      return Parameters::Validate<Clockrate>(val) ? val : DefaultMasterClock;
    }

  private:
    const Parameters::Accessor::Ptr ModuleProps;
    const Parameters::Accessor::Ptr Delegate;
    const uint_t DefaultMasterClock;
  };

  //! 68000 clock parameters passed through to the core. The core polls them, so the clockrate
  //! parameter applies on the fly.
  class M68KParameters : public Devices::M68K::ChipParameters
  {
  public:
    explicit M68KParameters(Parameters::Accessor::Ptr params)
      : Params(std::move(params))
    {}

    uint_t Version() const override
    {
      return Params->Version();
    }

    uint_t ClockFreq() const override
    {
      using Parameters::ZXTune::Core::M68K::Clockrate;
      const auto val = Parameters::Get<Clockrate>(*Params);
      return Parameters::Validate<Clockrate>(val) ? val : Clockrate::Default;
    }

  private:
    const Parameters::Accessor::Ptr Params;
  };

  const Parameters::IdentifiersSet CLOCK_PARAMETERS{Parameters::ZXTune::Core::M68K::Clockrate::Key,
                                                    Parameters::ZXTune::Core::Atari::Clockrate::Key};

  Parameters::Accessor::Ptr AdaptParameters(Parameters::Accessor::Ptr properties, Parameters::Accessor::Ptr params)
  {
    return MakePtr<AtariParametersAdapter>(std::move(properties), std::move(params));
  }

  Parameters::Accessor::Ptr AdaptParameters(Parameters::Accessor::Ptr properties, Parameters::Accessor::Ptr params,
                                            uint_t defaultMasterClock)
  {
    return MakePtr<AtariParametersAdapter>(std::move(properties), std::move(params), defaultMasterClock);
  }

  Devices::M68K::ChipParameters::Ptr CreateCpuParameters(Parameters::Accessor::Ptr params)
  {
    return MakePtr<M68KParameters>(std::move(params));
  }
}  // namespace Module::AtariPlayer
