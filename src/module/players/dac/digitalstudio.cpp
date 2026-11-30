/**
 *
 * @file
 *
 * @brief  DigitalStudio chiptune factory implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "formats/chiptune/digital/digitalstudio.h"

#include "module/players/dac/all.h"
#include "module/players/dac/dac_simple.h"

#include "binary/container.h"
#include "parameters/container.h"

#include "make_ptr.h"

namespace Module::DigitalStudio
{
  const std::size_t CHANNELS_COUNT = 3;

  using ModuleData = DAC::SimpleModuleData;
  using DataBuilder = DAC::SimpleDataBuilder;

}  // namespace Module::DigitalStudio

namespace Module::DAC
{
  ChiptuneResult CreateDigitalStudioChiptune(const Binary::Container& rawData, PropertiesHelper& props)
  {
    props.SetChannels(DigitalStudio::CHANNELS_COUNT);
    DigitalStudio::DataBuilder::Ptr dataBuilder = CreateSimpleDataBuilder<DigitalStudio::CHANNELS_COUNT>(props);
    if (auto container = Formats::Chiptune::DigitalStudio::Parse(rawData, *dataBuilder))
    {
      return {CreateSimpleChiptune(dataBuilder->CaptureResult()), std::move(container)};
    }
    return {};
  }
}  // namespace Module::DAC
