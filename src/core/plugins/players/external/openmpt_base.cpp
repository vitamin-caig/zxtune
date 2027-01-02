/**
 *
 * @file
 *
 * @brief  libopenmpt support plugin
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "core/plugins/player_plugins_registrator.h"
#include "core/plugins/players/multitrack_plugin.h"
#include "module/players/external/openmpt.h"

#include "core/plugin_attrs.h"

#include "string_view.h"

namespace ZXTune::MPT
{
  struct PluginDescription
  {
    const PluginId Id;
    const StringView Format;
    const StringView Description;
  };

  // clang-format off
  const PluginDescription PLUGINS[] =
  {
    {
      "XM"_id
      ,
      "'E'x't'e'n'd'e'd' 'M'o'd'u'l'e':' "sv
      ,
      "FastTracker II"sv
      //, "XM"
    },
    {
      "IT"_id
      ,
      "'I | 't"
      "'M | 'p"
      "'P | 'm"
      "'M | '."
      ""sv
      ,
      "Impulse Tracker"sv
      //, "IT"
    },
    {
      "S3M"_id
      ,
      "?{28}"    // title
      "?"        // eof
      "10"       // file type
      "??"       // reserved
      "?{10}"    // sizes, flags
      "01|02 00" // version
      "'S'C'R'M"
      ""sv
      ,
      "ScreamTracker 3"sv
      //, "S3M"
    },
    {
      "STM"_id
      ,
      "?{20}"    // songname
      "20-7e{8}" // trackername
      "02|1a"    // eof
      "02"       // type=module
      "02"       // major
      "00|0a|14|15" // minor
      "?"        // tempo
      "01-40"    // num patterns
      "00-40|58" // global volume or placeholder
      ""sv
      ,
      "ScreamTracker 2"sv
      //, STM
    },
    {
      "MED"_id
      ,
      "'M'M'D '0-'3" // signature
      ""sv
      ,
      "OctaMED / MED Soundstudio"sv
      //, MED
    },
    {
      "MTM"_id
      ,
      "'M'T'M" // signature
      "00-1f"  // version
      "?{20}"  // songName
      "??"     // numTracks
      "?"      // lastPattern
      "00-7f"  // lastOrder
      "??"     // commentSize
      "? ?"    // numSamples, attribute
      "00-40"  // beatsPerTrack
      "01-20"  // numChannels
      ""sv
      ,
      "MultiTracker"sv
      //, MTM
    },
    {
      "MDL"_id
      ,
      "'D'M'D'L" // signature
      "00-1f"    // version
      ""sv
      ,
      "Digitrakker"sv
      //, "MDL"
    },
    {
      "DBM"_id
      ,
      "'D'B'M'0" // signagure
      "00-03"    // trkVerHi
      ""sv
      ,
      "DigiBooster Pro"sv
      //, "DBM"
    },
    {
      "FAR"_id
      ,
      "'F'A'R fe"  // signature
      "?{40}"      // songName
      "0d0a1a"     // eof
      ""sv
      ,
      "Farandole Composer"sv
      //, "FAR"
    },
    {
      "AMS"_id
      ,
      "'E'x't'r'e'm'e"
      "?"  // versionLow
      "01" // versionHigh
      ""sv
      ,
      "Extreme's Tracker"sv
      //, "AMS"
    },
    {
      "AMS"_id
      ,
      "'A'M'S'h'd'r 1a"sv
      ,
      "Velvet Studio"sv
      //, "AMS2"
    },
    {
      "OKT"_id
      ,
      "'O'K'T'A'S'O'N'G" // signature
      "(20-7f){4}"  // iff id
      ""sv
      ,
      "Oktalyzer"sv
      //, "OKT"
    },
    {
      "PTM"_id
      ,
      "?{28}"    // songname
      "1a"       // dosEOF
      "? 00-02"  // version
      "?"        // reserved
      "? 00-01"  // numOrders 0..256
      "01-ff 00" // numSamples 1..255
      "01-80 00" // numPatterns 1..128
      "01-20 00" // numChannels 1..32
      "00 00 ??" // flags, reserved
      "'P'T'M'F" // magic
      ""sv
      ,
      "PolyTracker"sv
      //, "PTM"
    },
    {
      "ULT"_id
      ,
      "'M'A'S'_'U'T'r'a'c'k'_'V'0'0"
      "'1-'4"
      ""sv
      ,
      "UltraTracker"sv
      //, "ULT"
    },
    {
      "DMF"_id
      ,
      "'D'D'M'F"  // signature
      "01-0a"     // version
      ""sv
      ,
      "X-Tracker"sv
      //, "DMF"
    },
    {
      "DSM"_id
      ,
      // "RIFF ???? DSMF SONG"
      // no examples for second variant with "DSMF 0000/RIFF ????" 
      "'R'I'F'F ???? 'D'S'M'F"
      // song header should be located here
      "'S'O'N'G" //id
      "????"     //size
      "?{28}"    // title
      "??"       // version
      "??"       // flags
      "??"       // order pos
      "00-80 00" // restart pos <= 128
      "00-80 00" // num orders <= 128
      "??"       // num samples
      "? 00-01"  // num patterns <= 256
      "00-10 00" // num channels <= 16
      ""sv
      ,
      "Digital Sound Interface Kit RIFF"sv
      //, "DSM"
    },
    {
      "DSM"_id
      ,
      "'D'S'm 1a" // signature
      "20"        // version
      "?{20}"     // title
      "?{20}"     // artist
      "01-10"     // num channels 1..16
      "01-ff"     // num samples
      "01-ff"     // num orders
      "?"         // pack info
      "00-64"     // global volume 0..100
      ""sv
      ,
      "Dynamic Studio Professional"sv
    },
    {
      "AMF"_id
      ,
      "'A'S'Y'L'U'M' 'M'u's'i'c' 'F'o'r'm'a't' 'V'1'.'0 00" // signature
      "?{7}"  // the rest of signature, not checked
      "? ?"   // speed, tempo
      "00-40" // numSamples
      ""sv
      ,
      "ASYLUM Music Format"sv
      //, "AMF_Asylum"
    },
    {
      "AMF"_id
      ,
      "'A'M'F"  // signature
      "08-0e"   // version
      "?{32}"   // title
      "? ? ?"   // samples, orders, tracks
      "00-20"   // channels
      ""sv
      ,
      "DSMI / Digital Sound And Music Interface"sv
      //, "AMF_DSMI"
    },
    {
      "DMF"_id
      ,
      "'D'M'F"  // signature
      "0a-0e"   // version
      "01-ff"   // samples
      "01-ff"   // orders
      "??"      // tracks
      "01-20"   // channels
      ""sv
      ,
      "DSMI / Digital Sound And Music Interface (Compact)"sv
    },
    {
      "PSM"_id
      ,
      "'P'S'M' " // signature
      "????"     // fileSize
      "'F'I'L'E" // fileInfoID
      ""sv
      ,
      "Epic MegaGames MASI"sv
      //, "PSM"
    },
    {
      "PSM"_id
      ,
      "'P'S'M fe"  // formatID
      "?{59}"      // songTitle
      "1a"         // lineEnd
      "%xxxxxx00"  // songType
      "01|10"      // formatVersion
      "00"         // patternVersion
      "? ? ?"      // speed, tempo, masterVolume
      "?? ?? ?? ??" // length, orders, patterns, samples
      "? 00-01"    // channelsPlay
      "? 00-01"    // channelsReal
      ""sv
      ,
      "Epic MegaGames MASI (Old Version)"sv
      //, "PSM16"
    },
    {
      "MT2"_id
      ,
      "'M'T'2'0"  // signature
      "????"      // userID
      "? 02"      // version 0x200..0x2ff
      "?{32}"     // trackeName
      "?{64}"     // songName
      "? 00-01"   // numOrders <= 256
      "??"        // restartPos
      "??"        // numPatterns
      "01-40 00"  // numChannels
      ""sv
      ,
      "Mad Tracker 2.xx"sv
      //, "MT2"
    },
    // ITP not supported due to external files
    {
      "GDM"_id
      ,
      "'G'D'M fe"  // magic
      "?{32}"      // songTitle
      "?{32}"      // musician
      "0d 0a 1a"   // dosEOF
      "'G'M'F'S"   // magic2
      "01 00"      // format major, minor
      "?? ? ?"     // trackerId, tracker major, minor
      "?{32}"      // pan map
      "? ? ?"      // master vol, tempo, bpm
      "01-09 00"   // originalFormat
      ""sv
      ,
      "BWSB Soundsystem"sv
      //, "GDM"
    },
    {
      "IMF"_id
      ,
      "?{32}"   // title
      "? 00-01" // ordNum
      "??"      // patNum
      "? 00-01" // insNum 256?
      "?? ?{8}" // flags, unused
      "? ? ? ?" // tempo, bpm, master, amp
      "?{8}"    // unused2
      "'I'M'1'0" // signature
      "(?{15} 00-02){32}"  // channels
      ""sv
      ,
      "Imago Orpheus"sv
      //, "IMF"
    },
    {
      "DBM"_id
      ,
      "'D'I'G'I' 'B'o'o's't'e'r' 'm'o'd'u'l'e 00"
      "?{4} ?" // version + int
      "01-08"  // numChannels
      ""sv
      ,
      "Digi Booster"sv
      //, "DIGI"
    },
    {
      "DTM"_id
      ,
      "'D'.'T'." // magic
      "00 00 00 0e-ff" // headerSize
      "00"             // type
      ""sv
      ,
      "Digital Tracker / Digital Home Studio"sv
      //, "DTM"
    },
    {
      "PLM"_id
      ,
      "'P'L'M 1a" // signature
      "60-ff"     // header size 96+
      "10"        // version
      "?{48}"     // song name
      "01-20"     // num channels 1..32
      ""sv
      ,
      "Disorder Tracker 2"sv
      //, "PLM"
    },
    {
      "J2B"_id
      ,
      "'R'I'F'F ????"
      "'A'M 'F|'  'F|' "
      ""sv
      ,
      "Galaxy Sound System"sv
      //, "AM"
    },
    {
      "MOD"_id
      ,
      "'F'O'R'M"
      "????"
      "'M'O'D'L"
      ""sv
      ,
      "ProTracker 3.6"sv
      //, "PT36"
    },
    // no examples for MUS_KM
    {
      "FMT"_id
      ,
      "'F'M'T'r'a'c'k'e'r 01 01" // magic
      "?{20}" // trackerName
      "?{32}" // songName
      "(?{8} ?{8} %000000xx{2} 0x){8}" // channels
      ""sv
      ,
      "Davey W Taylor's FM Tracker"sv
      //, "FMT"
    },
    {
      "SFX"_id
      ,
      "(00 00-02 ?? ){15}" // samples offsets up to 131072 BE
      "'S 'O 'N 'G" // magic
      ""sv
      ,
      "SoundFX 1.x"sv
      //, "SFX"
    },
    {
      "SFX"_id
      ,
      "(00 00-02 ?? ){31}" // samples offsets up to 131072 BE
      "'S 'O '3 '1" // magic
      ""sv
      ,
      "SoundFX 2.0 / MultiMedia Sound"sv
      //, "SFX"
    },
    {
      "STP"_id
      ,
      "'S'T'P'3"
      "00 00-02" // be version
      "01-80"    // orders 1..128
      "? ?{128}" // patterns length, order list
      "?? ??"    // speed, speed frac
      "?? ??"    // timer count, flags
      "????"     // reserved
      "00 32"    // midi count == 50
      ""sv
      ,
      "Soundtracker Pro II"sv
      //, "STP"
    },
    {
      "MOD"_id
      ,
      "?{1080}" // skip
      "('M      |'P|'N|'L|'F|'N|'O   |'C   |'M|'8|'F   |'F|'E|'1-'9|'0-'9|'T)"
      "('.|'!|'&|'A|'S|'A|'E|'.|'C|'K|'D   |00   |'A   |'L|'X|'C   |'0-'9|'D)"
      "('K      |'T|'M|'R|'S|'T|'T   |'8|'6|00   |'0   |'T|'O|'H   |'C   |'Z)"
      "('.|'!   |'T|'S|'D|'T|'.|'A   |'1   |00   |'4-'8|'4-'9|'N   |'H|'N|'4-'9)"
      ""sv
      ,
      "Generic MOD-compatible"sv
      //, "MOD"
    },
    {
      "MOD"_id
      ,
      "?{1464}"
      "'M'T'N"
      "00"
      ""sv
      ,
      "MnemoTroN SoundTracker (MOD-compatible)"sv
      //, "ICE"
    },
    {
      "MOD"_id
      ,
      "?{1464}"
      "'I'T'1'0"
      ""sv
      ,
      "Ice Tracker (MOD-compatible)"sv
      //, "ICE"
    },
    {
      "669"_id
      ,
      "'i|'J 'f|'N" // magic
      "?{108}"      // message
      "01-40"       // samples
      "01-80"       // patterns
      "00-7f"       // restart pos
      "(00-7f|fe|ff){128}" // orders
      "?{128}"      // tempoList
      "(00-3f){128}"// breaks
      ""sv
      ,
      "669 Composer / UNIS 669"sv
      //, "669"
    },
    {
      "C67"_id
      ,
      "01-0f"  // speed 1..15
      "?"      // restart pos
      "(?{12} 00){32}" // samples names
      "("
       "00000000" // unknown = 0 
       "? ? 0000" // length < 0x10000
       "???? ????" // loops
      "){32}" // samples
      "(?{12} 00){32}" // instrument names
      "("
       "0x ? ? ? ? %000000xx ? ? ? ? %000000xx"
      "){32}" // instruments
      ""sv
      ,
      "Composer 670"sv
      //, "C67"
    },
    {
      "MO3"_id
      ,
      "'M'O'3" // signature
      "00-05"  // version
      ""sv
      ,
      "Un4seen MO3"sv
      //, "MO3"
    },
    {
      "MOD"_id
      ,
      "(00|08|20-7f){20}"  //name
      "("                  //instruments
       "?{22}"             // name
       "00-7f?"            // BE size
       "00"                // finetune
       "00-40"             // volume
       "??"                // BE loop start
       "00-7f?"            // BE loop size
      "){15}"
      "00-80"           //len
      "00-dc"           //restart
      "(00-3f){128}"    //order
      ""sv
      ,
      "Ultimate Soundtracker / etc (MOD Compatible)"sv
      //, "M15"
    },
    {
      "DSYM"_id
      ,
      "020113131412010b"  //magic
      "00-01"             //version
      "01-08"             //channels
      "? 00-10"           //le orders up to 4096
      "? 00-10"           //le tracks up to 4096
      ""sv
      ,
      "Digital Symphony"sv
      //, "DSYM"
    },
    {
      "SYMMOD"_id
      ,
      "'S'y'm'M"          //magic
      "00000001"          //be version==1
      ""sv
      ,
      "Symphonie"sv
      //, "SYMMOD"
    },
    {
      "667"_id
      ,
      "'g'f"              //magic
      "(20-ff{8}){64}"    //instruments
      "01-0f"             //speed
      "00-80"             //orders
      ""sv
      ,
      "Composer 667"sv
    },
    {
      "CBA"_id
      ,
      "'C'B'A f9"         //magic
      "?{32}"             //title
      "1a"                //eof
      "??"                //messagelength
      "01-20"             //numChannels
      "? ? ?"             //lastPattern, numOrders, numSamples
      "01-ff"             //speed
      "20-ff"             //tempo
      ""sv
      ,
      "Chuck Biscuits / Black Artist"sv
    },
    {
      "ETX"_id
      ,
      "'E'A'S'Y'T'R'A'X' '1'.'0 01 00" //magic
      "01-ff"                          //tempo
      "00-1f"                          //lastPattern
      "(??00-7f00){4}"                 //le offsets up to 0x800000
      ""sv
      ,
      "EasyTrax"sv
    },
    {
      "FC"_id
      ,
      "'S|'F"                  //magic
      "'M|'C"
      "'O|'1"
      "'D|'4"
      "????"                   //sequenceSize
      "("
      "00 00-08 ??"            //be offset up to 0x80000
      "0000 00-40 %xx000000"   //be size up to 0x4000, multiple of 0x40
      "){3}"                   //
      "(00 00-08 ? ?){2}"       //be offsets up to 0x80000
      ""sv
      ,
      "Future Composer 1.0 - 1.4"sv
    },
    {
      "FTM"_id
      ,
      "'F'T'M'N"              //magic
      "03"                    //version
      "00-3f"                 //numSamples
      "??"                    //numMeasures
      "10-4f?"                //be tempo 0x1000..0x4fff
      "00-0b"                 //tonality
      "?"                     //muteStatus
      "00-3f"                 //globalVolume
      "%000000xx"             //flags
      "01-18"                 //tickperrow
      "04-60"                 //rowspermeasure
      "?{64}"                 //title+author
      "00-40"                 //numEffects
      "00"                    //padding
      ""sv
      ,
      "Face The Music"sv
    },
    {
      "GMC"_id
      ,
      "("
      "00 00-1f ? %xxxxxxx0"  //be offset 0..0x1fffff, even
      "00-7f ?"               //be length up to 0x7fff
      "00"                    //zero
      "00-40"                 //volume
      "00 00-1f ? %xxxxxxx0"  //be address 0..0x1fffff, even
      "??"                    //loop length
      "00-7f ?"               //be data start up to 0x7fff
      "){15}"                 //samples
      "00 00 00"              //zeroes
      "01-64"                 //orders count 1..100
      "(%xxxxxx00 00){100}"   //orders, be multiple of 1024
      ""sv
      ,
      "Game Music Creator"sv
    },
    {
      "GTK"_id
      ,
      "'G'T'K"                //magic
      "01-04"                 //version
      "?{32}?{160}"           //name+comment
      "00 ?"                  //be samples up to 0xff
      "00-01 ?"               //be rows up to 0x100
      "00 01-20"              //be channels 1..0x20
      "00-01 ?"               //be orders up to 0x100
      ""sv
      ,
      "Graoumf Tracker 1/2"sv
    },
    {
      "GT2"_id
      ,
      "'G'T'2"                //magic
      "00-09"                 //version
      "0000 ??"               //be header size
      "?{32}?{160}"           //name+comment
      "? ?"                   //day, month
      "07-27 ?"               //be year 1980..9999
      ""sv
      ,
      "Graoumf Tracker 2"sv
    },
    {
      "IMS"_id
      ,
      "(00 | 20-ff){20}"       // song name
      "("
      "?{22}"                  //name
      "00-80 ?"                //be length
      "00"                     //finetune
      "?"                      //volume
      "?? ??"                  //loop start+length
      "){31}"                  //samples
      "01-80"                  //numOrders
      ""sv
      ,
      "Images Music System"sv
    },
    {
      "KRIS"_id
      ,
      "?{952}"
      "'K'R'I'S"              //magic
      "00-80"                 //numOrders
      "00-7f"                 //restartPos
      ""sv
      ,
      "ChipTracker"sv
    },
    /*{
      "NRU"_id
      ,
      "("
      "00 00-40"              //be volume
      "00 00-1f ? %xxxxxxx0"  //be addr up to 0x1fffff, even
      "00-7f ?"               //be length up to 0x7fff
      "?{4} ?{2} ?{2}"        //be loop addr,len, finetune
      "){31}"
      "?{454}"
      ""sv
      ,
      "NoiseRunner"sv
    },*/
    {
      "PUMA"_id
      ,
      "(00 | 20-ff){12}"      //songName
      "00 ?"                  //be lastOrder up to 0xff
      "00 01-80"              //be numPatterns 1..0x80
      "00 01-1f"              //be numInstruments 1..0x1f
      "00 00"                 //unknown
      "(00 00-10 ? ?){10}"    //be sampleOffset up to 0x10'0000
      ""sv
      ,
      "PumaTracker"sv
    },
    {
      "RTM"_id
      ,
      "'R'T'M'M"           //magic
      "20"                 //space
      "?{32}"              //name
      "1a"                 //eof
      "00-12 01"           //le version 0x100..0x112
      ""sv
      ,
      "Real Tracker 2"sv
    },
    /*{
      "SS"_id
      ,
      "'S|'I|'I"
      "'O|'A|'A"
      "'N|'N|'N"
      "'G|'9|'9"
      "'O|'O|'2"
      "'K|'K|'a"          //magic
      "03-ff %xx000000"   //be multiple of 64, from 14*64
      "00 00-1f"          //be speed up to 15
      "? 00-80"           //be numOrders with lo word up to 128
      ""sv
      ,
      "Apple IIgs SoundSmith / MegaTracker"sv
    },*/ // only w/external samples
    {
      "TCB"_id
      ,
      "'A'N' 'C'O'O'L '.|'!"  //magic
      "00 00 00 00-7f"        //be numPatterns up to 127
      "00-0e"                 //tempo
      "00"                    //unused
      "(00-7f){128}"          //orders
      "00-7f"                 //numOrders
      "00"                    //unused
      ""sv
      ,
      "TCB Tracker"sv
    },
    {
      "XMF"_id
      ,
      "02-04"                 //type
      "("
      "?{6}"                  //le24 loop start+end
      "?{6}"                  //le24 data start+end
      "?"                     //volume
      "%000xxx00"             //flags
      "??"                    //le sample rate
      "){256}"                //samples
      "?{256}"                //orders
      "00-1f"                 //last channel
      ""sv
      ,
      "Astroidea XMF"sv
    },
  };
  // clang-format on

}  // namespace ZXTune::MPT

namespace ZXTune
{
  void RegisterMPTPlugins(PlayerPluginsRegistrator& players)
  {
    const uint_t CAPS = Capabilities::Module::Type::TRACK | Capabilities::Module::Device::DAC;
    for (const auto& desc : MPT::PLUGINS)
    {
      auto decoder = Formats::Multitrack::CreateMPTDecoder(desc.Format, desc.Description);
      auto factory = Module::MPT::CreateMultitrackFactory(desc.Id);
      auto plugin = CreateMultitrackPlugin(desc.Id, CAPS, std::move(decoder), std::move(factory));
      players.RegisterPlugin(std::move(plugin));
    }
  }
}  // namespace ZXTune
