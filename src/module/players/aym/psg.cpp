/**
 *
 * @file
 *
 * @brief  PSG chiptune factory implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "formats/chiptune/aym/psg.h"

#include "module/players/aym/all.h"
#include "module/players/aym/aym_base.h"
#include "module/players/aym/aym_base_stream.h"
#include "module/players/aym/aym_chiptune.h"
#include "module/players/aym/aym_properties_helper.h"

#include "binary/container.h"
#include "parameters/container.h"

#include "make_ptr.h"

namespace Module::PSG
{
  class DataBuilder : public Formats::Chiptune::PSG::Builder
  {
  public:
    DataBuilder()
      : Data(MakePtr<AYM::MutableStreamModel>())
    {}

    void AddChunks(std::size_t count) override
    {
      Data->Append(count);
    }

    void SetRegister(uint_t reg, uint_t val) override
    {
      if (reg < Devices::AYM::Registers::TOTAL)
      {
        if (auto* regs = Data->LastFrame())
        {
          (*regs)[static_cast<Devices::AYM::Registers::Index>(reg)] = val;
        }
      }
    }

    AYM::StreamModel::Ptr CaptureResult() const
    {
      return Data->IsEmpty() ? AYM::StreamModel::Ptr() : AYM::StreamModel::Ptr(Data);
    }

  private:
    AYM::MutableStreamModel::Ptr Data;
  };
}  // namespace Module::PSG

namespace Module::AYM
{
  ChiptuneResult CreatePSGChiptune(const Binary::Container& rawData, PropertiesHelper& props)
  {
    PSG::DataBuilder dataBuilder;
    if (auto container = Formats::Chiptune::PSG::Parse(rawData, dataBuilder))
    {
      if (auto data = dataBuilder.CaptureResult())
      {
        return {CreateStreamedChiptune(std::move(data)), std::move(container)};
      }
    }
    return {};
  }
}  // namespace Module::AYM
