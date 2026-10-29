/**
 * @file
 * @brief SNDH playback tests
 **/

#include "module/players/aym/sndh.h"

#include "binary/container_factories.h"
#include "binary/data_builder.h"
#include "formats/multitrack/decoders.h"
#include "module/attributes.h"

#include "contract.h"

#include <algorithm>
#include <array>
#include <stdexcept>

namespace Test
{
  void CheckMetadata(StringView tags, uint_t tracks, StringView title, uint_t duration = 0)
  {
    Binary::DataBuilder data;
    const auto jump = static_cast<uint8_t>(14 + tags.size());
    const uint8_t header[] = {0x60, jump, 0,   0,   0x60, uint8_t(jump - 4), 0, 0, 0x60, uint8_t(jump - 8), 0,
                              0,    'S',  'N', 'D', 'H'};
    data.Add(Binary::View(header));
    data.Add(Binary::View(tags.data(), tags.size()));
    const uint8_t rts[] = {0x4e, 0x75};
    data.Add(Binary::View(rts));
    // Bytes beyond the init entry must not make a misread metadata offset valid.
    data.Resize(0x5000);
    const auto source = data.CaptureResult();
    const auto decoder = Formats::Multitrack::CreateSNDHDecoder();
    Require(decoder->Check(*source));
    const auto decoded = decoder->Decode(*source);
    Require(decoded && decoded->TracksCount() == tracks);
    const auto props = Parameters::Container::Create();
    const auto params = Parameters::Container::Create();
    const auto holder = Module::SNDH::CreateFactory()->CreateModule(params, *decoded, props);
    Require(holder != nullptr);
    if (!title.empty())
    {
      Require(props->FindString(Module::ATTR_TITLE) == title);
    }
    if (duration)
    {
      Require(holder->GetModuleInformation().Duration.Get() == duration);
    }
  }

  void CheckMetadataVariants()
  {
    CheckMetadata(
        "TIME\0\x53"
        "HDNS"sv,
        1, {}, 83000);
    CheckMetadata(
        "TIME\0\x53\0"
        "HDNS\0"sv,
        1, {}, 83000);
    CheckMetadata("TIME\0\x53 HDNS\0"sv, 1, {}, 83000);
    CheckMetadata(
        "TIME\0\0\x53"
        "HDNS"sv,
        1, {}, 83000);
    CheckMetadata(
        "##02!#SN\0\x08\0\x0e"
        "First\0Second\0HDNS\0"sv,
        2, "First");
    CheckMetadata(
        "##02\0!#SN\0\0\x09\0\x0f"
        "First\0Second\0HDNS\0"sv,
        2, "First");
    CheckMetadata(
        "##02\0!#02\0\0!#SN\0\0\x09\0\x0f"
        "First\0Second\0HDNS\0"sv,
        2, "Second");
    CheckMetadata("!#SNName\0HDNS\0"sv, 1, "Name");
    CheckMetadata("##02!#02\0!#SN\0\x04\0\x08Second\0HDNS\0"sv, 2, "Second");
    CheckMetadata("HDNS##02"sv, 1, {});
    CheckMetadata(
        "TITLName ##02\0TIME\0\x53"
        "HDNS"sv,
        1, "Name ##02", 83000);
    CheckMetadata("TIME\0\x53\0\x54##02HDNS##99"sv, 2, {}, 83000);
    CheckMetadata("TIME\0\x53##01HDNS##05HDNS##01"sv, 5, {}, 83000);
  }

  void CheckPlayTimerNesting(uint8_t vectorBase)
  {
    const auto timerAVector = 4 * (vectorBase | 0x0d);
    const bool relocate = vectorBase != 0x40;
    const std::array<uint8_t, 6> setVector = relocate ? std::array<uint8_t, 6>{0x11, 0xfc, 0, vectorBase, 0xfa, 0x17}
                                                      : std::array<uint8_t, 6>{0x4e, 0x71, 0x4e, 0x71, 0x4e, 0x71};
    // The first call primes playback. Only the first scheduled call runs long enough to overrun
    // Timer C. A later tick signals success through the PSG only if Timer A nested and Timer C
    // never re-entered. The saved stack pointer distinguishes that tick from late re-entry.
    // clang-format off
    const uint8_t replay[] = {
        0x60, 0x12, 0, 0, 0x60, 0x0e, 0, 0, 0x60, 0x0c, 0, 0,
        'S', 'N', 'D', 'H', 'H', 'D', 'N', 'S',
        0x4e, 0x75,                         // init and exit: rts
        0x0c, 0x38, 0, 0, 0x21, 0,         // play: cmpi.b #0,$2100.w
        0x66, 0x08,                         // bne.s scheduled
        0x11, 0xfc, 0, 1, 0x21, 0,          // mark primed
        0x4e, 0x75,
        0x0c, 0x38, 0, 1, 0x21, 0,         // scheduled: cmpi.b #1,$2100.w
        0x67, 0x40,                         // beq.s long_play
        0x0c, 0x38, 0, 3, 0x21, 0,         // has long_play finished?
        0x66, 0x30,                         // bne.s reentered
        0xbf, 0xf8, 0x21, 4,                // cmpa.l $2104.w,sp
        0x66, 0x2a,                         // bne.s reentered
        0x0c, 0x38, 0, 0, 0x21, 2,         // any re-entry recorded?
        0x66, 0x20,
        0x0c, 0x38, 0, 1, 0x21, 1,         // did Timer A nest?
        0x66, 0x18,
        0x11, 0xfc, 0, 7, 0x88, 0,          // disable tone/noise gates
        0x11, 0xfc, 0, 0x3f, 0x88, 2,
        0x11, 0xfc, 0, 8, 0x88, 0,          // raise channel A level
        0x11, 0xfc, 0, 0x0f, 0x88, 2,
        0x4e, 0x75,
        0x11, 0xfc, 0, 1, 0x21, 2,          // reentered: record sticky failure
        0x4e, 0x75,
        0x11, 0xfc, 0, 2, 0x21, 0,          // long_play: mark running
        0x21, 0xcf, 0x21, 4,                // save sp
        setVector[0], setVector[1], setVector[2], setVector[3], setVector[4], setVector[5],
        0x41, 0xfa, 0, 0x2e,                // lea timer_a(pc),a0
        0x21, 0xc8, uint8_t(timerAVector >> 8), uint8_t(timerAVector), // install Timer A at the selected vector
        0x11, 0xfc, 0, 0xff, 0xfa, 0x1f,    // Timer A data
        0x11, 0xfc, 0, 0x20, 0xfa, 0x07,    // enable Timer A
        0x11, 0xfc, 0, 0x20, 0xfa, 0x13,    // unmask Timer A
        0x11, 0xfc, 0, 7, 0xfa, 0x19,       // start Timer A (~21 ms)
        0x32, 0x3c, 0x9c, 0x40,             // delay ~50 ms (> two Timer C periods)
        0x51, 0xc9, 0xff, 0xfe,
        0x11, 0xfc, 0, 3, 0x21, 0,          // mark done
        0x4e, 0x75,
        0x08, 0x38, 0, 5, 0xfa, 0x11,       // timer_a: is Timer C in service?
        0x67, 0x06,
        0x11, 0xfc, 0, 1, 0x21, 1,          // record nesting
        0x11, 0xfc, 0, 0, 0xfa, 0x19,       // stop Timer A
        0x4e, 0x73,
    };
    // clang-format on
    const auto source = Binary::CreateContainer(Binary::View(replay));
    const auto decoded = Formats::Multitrack::CreateSNDHDecoder()->Decode(*source);
    Require(decoded != nullptr);
    const auto params = Parameters::Container::Create();
    const auto holder = Module::SNDH::CreateFactory()->CreateModule(params, *decoded, Parameters::Container::Create());
    Require(holder != nullptr);
    const auto audio = holder->CreateRenderer(44100, params)->Render();
    if (audio.empty() || std::ranges::all_of(audio, [&](auto sample) { return sample == audio.front(); }))
    {
      throw std::runtime_error("Expected PSG output after Timer A preempted a non-reentrant Timer C handler");
    }
  }

  void CheckPeripheralReset()
  {
    // Init produces a signal only if both registers are clean. Play dirties both.
    // clang-format off
    const uint8_t replay[] = {
        0x60, 0x12, 0, 0, 0x60, 0x32, 0, 0, 0x60, 0x30, 0, 0,
        'S', 'N', 'D', 'H', 'H', 'D', 'N', 'S',
        0x4a, 0x38, 0x8a, 0x00,              // tst.b $ffff8a00 (blitter)
        0x66, 0x1e,
        0x4a, 0x78, 0x89, 0x22,              // tst.w $ffff8922 (Microwire data)
        0x66, 0x18,
        0x11, 0xfc, 0, 7, 0x88, 0x00,         // disable tone/noise gates
        0x11, 0xfc, 0, 0x3f, 0x88, 0x02,
        0x11, 0xfc, 0, 8, 0x88, 0x00,         // raise channel A level
        0x11, 0xfc, 0, 0x0f, 0x88, 0x02,
        0x4e, 0x75,
        0x11, 0xfc, 0, 1, 0x8a, 0x00,         // play: set a blitter register
        0x31, 0xfc, 0x07, 0xff, 0x89, 0x24,   // set the Microwire mask
        0x31, 0xfc, 0x04, 0xe7, 0x89, 0x22,   // set master level to -2 dB
        0x4e, 0x75,
    };
    // clang-format on
    const auto source = Binary::CreateContainer(Binary::View(replay));
    const auto decoded = Formats::Multitrack::CreateSNDHDecoder()->Decode(*source);
    Require(decoded != nullptr);
    const auto params = Parameters::Container::Create();
    const auto holder = Module::SNDH::CreateFactory()->CreateModule(params, *decoded, Parameters::Container::Create());
    Require(holder != nullptr);
    const auto renderer = holder->CreateRenderer(44100, params);
    const auto audio = renderer->Render();
    Require(std::ranges::any_of(audio, [](auto sample) { return sample != Sound::Sample(); }));
    const auto end = holder->GetModuleInformation().Duration.Get();
    for (const auto request : {end, end + 1})
    {
      const auto state = renderer->GetState();
      renderer->SetPosition(Time::AtMillisecond(request));
      Require(renderer->GetState().At == state.At && renderer->GetState().LoopCount == state.LoopCount);
      Require(renderer->Render().empty());
    }
    renderer->SetPosition({});
    Require(renderer->Render() == audio);
    renderer->Reset();
    Require(renderer->Render() == audio);
    renderer->SetPosition({});
    Require(renderer->Render() == audio);
  }
}  // namespace Test

int main()
{
  Test::CheckMetadataVariants();
  Test::CheckPlayTimerNesting(0x40);
  Test::CheckPlayTimerNesting(0x50);
  Test::CheckPeripheralReset();
}
