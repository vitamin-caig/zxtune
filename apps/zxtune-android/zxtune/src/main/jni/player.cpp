/**
 *
 * @file
 *
 * @brief Player access implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "apps/zxtune-android/zxtune/src/main/jni/player.h"

#include "apps/zxtune-android/zxtune/src/main/jni/array.h"
#include "apps/zxtune-android/zxtune/src/main/jni/debug.h"
#include "apps/zxtune-android/zxtune/src/main/jni/defines.h"
#include "apps/zxtune-android/zxtune/src/main/jni/exception.h"
#include "apps/zxtune-android/zxtune/src/main/jni/global_options.h"
#include "apps/zxtune-android/zxtune/src/main/jni/module.h"
#include "apps/zxtune-android/zxtune/src/main/jni/properties.h"

#include "module/players/pipeline.h"
#include "sound/impl/fft_analyzer.h"

#include "parameters/merged_accessor.h"
#include "sound/mixer_factory.h"
#include "time/timer.h"

#include "contract.h"
#include "make_ptr.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstring>
#include <deque>
#include <mutex>

namespace
{
  class NativePlayerJni
  {
  public:
    static void Init(JNIEnv* env)
    {
      auto* const tmpClass = env->FindClass("app/zxtune/core/jni/JniPlayer");
      Class = static_cast<jclass>(env->NewGlobalRef(tmpClass));
      Require(Class);
      Constructor = env->GetMethodID(Class, "<init>", "(I)V");
      Require(Constructor);
      Handle = env->GetFieldID(Class, "handle", "I");
      Require(Handle);
    }

    static void Cleanup(JNIEnv* env)
    {
      env->DeleteGlobalRef(Class);
      Class = nullptr;
      Constructor = 0;
      Handle = 0;
    }

    static Player::Storage::HandleType GetHandle(JNIEnv* env, jobject self)
    {
      return env->GetIntField(self, Handle);
    }

    static jobject Create(JNIEnv* env, Player::Storage::HandleType handle)
    {
      return env->NewObject(Class, Constructor, handle);
    }

  private:
    static jclass Class;
    static jmethodID Constructor;
    static jfieldID Handle;
  };

  jclass NativePlayerJni::Class;
  jmethodID NativePlayerJni::Constructor;
  jfieldID NativePlayerJni::Handle;

  static_assert(Sound::Sample::CHANNELS == 2, "Incompatible sound channels count");
  static_assert(Sound::Sample::BITS == 16, "Incompatible sound sample bits count");
  static_assert(Sound::Sample::MID == 0, "Incompatible sound sample type");

  class BufferTarget
  {
  public:
    void Reset(const Module::State& state)
    {
      Chunk.clear();
      Consumed = 0;
      State = state;
      PublishState();
    }

    void Add(Module::State state, Sound::Chunk chunk)
    {
      TotalSamples.fetch_add(chunk.size());
      State = std::move(state);
      Chunk = std::move(chunk);
      Consumed = 0;
    }

    bool Empty() const
    {
      return Consumed == Chunk.size();
    }

    uint_t GetLoop() const
    {
      return State.LoopCount;
    }

    std::size_t Consume(std::size_t count, int16_t* target)
    {
      if (!count || Empty())
      {
        return 0;
      }
      const auto toCopy = std::min(count, Chunk.size() - Consumed);
      std::memcpy(target, Chunk.data() + Consumed, toCopy * sizeof(Sound::Sample));
      Consumed += toCopy;
      return toCopy;
    }

    uint_t GetPositionMs() const
    {
      return CurrentPositionMs.load(std::memory_order_relaxed);
    }

    uint_t GetRenderedLoop() const
    {
      return RenderedLoop.load(std::memory_order_relaxed);
    }

    void PublishState()
    {
      CurrentPositionMs.store(State.At.Get(), std::memory_order_relaxed);
      RenderedLoop.store(GetLoop(), std::memory_order_relaxed);
    }

    uint64_t GetTotalSamplesDone() const
    {
      return TotalSamples.load();
    }

  private:
    Module::State State;
    Sound::Chunk Chunk;
    std::size_t Consumed = 0;
    std::atomic<uint32_t> CurrentPositionMs{0};
    std::atomic<uint32_t> RenderedLoop{0};
    std::atomic<uint64_t> TotalSamples = 0;
  };

  class RenderingPerformanceAccountant
  {
  public:
    void Accumulate(Time::Timer::NativeDuration duration)
    {
      RenderTime.fetch_add(duration.Get());
    }

    uint_t Measure(uint64_t totalSamples, uint_t sampleRate) const
    {
      const uint_t MIN_DURATION_SEC = 1;
      const uint_t minSamples = sampleRate * MIN_DURATION_SEC;
      if (totalSamples >= minSamples)
      {
        if (const Time::Timer::NativeDuration renderTime{RenderTime.load()})
        {
          const auto playbackTime = Time::Timer::NativeDuration::FromRatio(totalSamples, sampleRate);
          return (playbackTime * 100).Divide<uint_t>(renderTime);
        }
      }
      return 0;
    }

  private:
    std::atomic<uint64_t> RenderTime;
  };

  class AnalyzerControl
  {
    using LinearSpectrum = std::array<Sound::Analyzer::LevelType, 2048 / 2 - 1>;

  public:
    AnalyzerControl()
      : Delegate(Sound::FFTAnalyzer::Create())
    {
      // Select the window before FeedPart supplies the first samples.
      LinearSpectrum linear;
      Delegate->GetSpectrum(linear.data(), linear.size());
    }

    void FrameStarted()
    {
      const std::scoped_lock guard(Lock);
      Current.Buffer.swap(Next.Buffer);
      Next.Parts = Current.Parts;
      Current.Parts = 0;
    }

    void FrameReady(uint_t count, void* buffer)
    {
      if (count && ++IdleFrames < 10)
      {
        const std::scoped_lock guard(Lock);
        const auto samples = count / Sound::Sample::CHANNELS;
        Next.Buffer.resize(samples);
        std::memcpy(Next.Buffer.data(), buffer, samples * sizeof(Sound::Sample));
      }
    }

    void Analyze(std::span<uint8_t> levels) const
    {
      LinearSpectrum linear;
      IdleFrames = 0;
      {
        const std::scoped_lock guard(Lock);
        FeedPart();
        Delegate->GetSpectrum(linear.data(), linear.size());
      }
      MakeLogSpectrum(linear, levels);
    }

  private:
    static void MakeLogSpectrum(const LinearSpectrum& linear, std::span<uint8_t> output)
    {
      const auto bands = std::min(linear.size(), output.size());
      const auto logMax = std::log(double(linear.size()));
      std::size_t lo = 0;
      for (std::size_t band = 0; band < bands; ++band)
      {
        const auto edge = band + 1 == bands ? linear.size() : std::size_t(std::exp(logMax * (band + 1) / bands));
        const auto hi = std::min(linear.size(), std::max(edge, lo + 1));
        uint8_t peak = 0;
        for (; lo < hi; ++lo)
        {
          peak = std::max(peak, linear[lo].Raw());
        }
        output[band] = peak;
      }
      const auto tail = output.subspan(bands);
      std::fill(tail.begin(), tail.end(), 0);
    }

    struct State
    {
      Sound::Chunk Buffer;
      uint_t Parts = 0;
    };

    void FeedPart() const
    {
      const auto done = Current.Parts++;
      const auto total = std::max<uint_t>(Next.Parts, done + 1);
      if (const auto samples = Current.Buffer.size())
      {
        const auto start = samples * done / total;
        const auto end = samples * (done + 1) / total;
        Delegate->FeedSound(Current.Buffer.data() + start, end - start);
      }
      else
      {
        const Sound::Sample EMPTY[16];
        Delegate->FeedSound(EMPTY, 16);
      }
    }

  private:
    const Sound::FFTAnalyzer::Ptr Delegate;
    mutable std::mutex Lock;
    mutable State Current;
    State Next;
    mutable std::atomic<uint_t> IdleFrames = 0;
  };

  class PlayerControl : public Player::Control
  {
  public:
    PlayerControl(const Module::Holder& holder, uint_t samplerate, Parameters::Accessor::Ptr globalParams)
      : Duration(holder.GetModuleInformation().Duration)
      , Samplerate(samplerate)
      , LocalParameters(Parameters::Container::Create())
      , Renderer(Module::CreatePipelinedRenderer(
            holder, samplerate, Parameters::CreateMergedAccessor(LocalParameters, std::move(globalParams))))
      , Buffer()
    {
      Require(Duration.Get() != 0);
      Buffer.Reset(Renderer->GetState());
    }

    Parameters::Container& GetParameters() const override
    {
      return *LocalParameters;
    }

    uint_t GetPosition() const override
    {
      return Buffer.GetPositionMs();
    }

    uint_t GetRenderedLoop() const override
    {
      return Buffer.GetRenderedLoop();
    }

    std::optional<Module::TrackState> GetTrackPosition() const override
    {
      const std::scoped_lock lock(RendererLock);
      return Renderer->GetState().Track;
    }

    void Analyze(std::span<uint8_t> levels) const override
    {
      Analyzer.Analyze(levels);
    }

    uint_t Render(int16_t* buffer, uint_t offset, uint_t size) override
    {
      const auto frames = size / Sound::Sample::CHANNELS;
      if (!frames || (Buffer.Empty() && !FillBuffer()))
      {
        return 0;
      }
      Analyzer.FrameStarted();
      Buffer.PublishState();
      const auto doneFrames = Buffer.Consume(frames, buffer + offset);
      const auto doneSamples = static_cast<uint_t>(doneFrames * Sound::Sample::CHANNELS);
      Analyzer.FrameReady(doneSamples, buffer + offset);
      return doneSamples;
    }

    void Seek(uint_t pos) override
    {
      const std::scoped_lock lock(RendererLock);
      Renderer->SetPosition(Time::Instant<Player::TimeBase>(pos));
      Buffer.Reset(Renderer->GetState());
    }

    uint_t GetPlaybackPerformance() const override
    {
      return RenderingPerformance.Measure(Buffer.GetTotalSamplesDone(), Samplerate);
    }

    // TODO: move to State
    uint_t GetPlaybackProgress() const override
    {
      const auto played = Time::Microseconds::FromRatio(Buffer.GetTotalSamplesDone(), Samplerate);
      return (played * 100).Divide<uint_t>(Duration);
    }

  private:
    bool FillBuffer()
    {
      const std::scoped_lock lock(RendererLock);
      const auto preState = Renderer->GetState();
      const Time::Timer timer;
      auto chunk = Renderer->Render();
      RenderingPerformance.Accumulate(timer.Elapsed());
      if (chunk.empty())
      {
        return false;
      }
      Buffer.Add(preState, std::move(chunk));
      return true;
    }

  private:
    const Time::Milliseconds Duration;
    const uint_t Samplerate;
    const Parameters::Container::Ptr LocalParameters;
    const Module::Renderer::Ptr Renderer;
    mutable std::mutex RendererLock;
    BufferTarget Buffer;
    RenderingPerformanceAccountant RenderingPerformance;
    AnalyzerControl Analyzer;
  };

  Player::Control::Ptr CreateControl(const Module::Holder& module, uint_t samplerate)
  {
    return MakePtr<PlayerControl>(module, samplerate, MakeSingletonPointer(Parameters::GlobalOptions()));
  }
}  // namespace

namespace Player
{
  jobject Create(JNIEnv* env, const Module::Holder& module, uint_t samplerate)
  {
    auto ctrl = CreateControl(module, samplerate);
    Dbg("Player::Create(module={})={}", static_cast<const void*>(&module), static_cast<const void*>(ctrl.get()));
    const auto handle = Player::Storage::Instance().Add(std::move(ctrl));
    return NativePlayerJni::Create(env, handle);
  }

  void InitJni(JNIEnv* env)
  {
    NativePlayerJni::Init(env);
  }

  void CleanupJni(JNIEnv* env)
  {
    NativePlayerJni::Cleanup(env);
  }
}  // namespace Player

EXPORTED void JNICALL Java_app_zxtune_core_jni_JniPlayer_close(JNIEnv* /*env*/, jclass /*self*/, jint handle)
{
  if (Player::Storage::Instance().Fetch(handle))
  {
    Dbg("Player::Close(handle={})", handle);
  }
}

EXPORTED jint JNICALL Java_app_zxtune_core_jni_JniPlayer_render(JNIEnv* env, jobject self, jshortArray buffer,
                                                                jint offset, jint size)
{
  return Jni::Call(env, [=]() {
    const auto playerHandle = NativePlayerJni::GetHandle(env, self);
    const auto player = Player::Storage::Instance().Get(playerHandle);
    Jni::CheckArgument(buffer != nullptr, "Null render buffer");
    const jint length = env->GetArrayLength(buffer);
    constexpr jint CHANNELS = Sound::Sample::CHANNELS;
    Jni::CheckArgument(offset >= 0 && size >= 0, "Invalid render range");
    Jni::CheckArgument(0 == (offset % CHANNELS) && 0 == (size % CHANNELS), "Misaligned render range");
    Jni::CheckArgument(offset <= length && size <= length - offset, "Invalid render range");
    if (0 == size)
    {
      return jint(0);
    }
    const Jni::AutoShortArray buf(env, buffer);
    Jni::CheckArgument(!!buf, "Empty render buffer");
    return jint(player->Render(buf.Data(), static_cast<uint_t>(offset), static_cast<uint_t>(size)));
  });
}

EXPORTED void JNICALL Java_app_zxtune_core_jni_JniPlayer_analyze(JNIEnv* env, jobject self, jbyteArray levels)
{
  Jni::Call(env, [=]() {
    // Resolve the JNI handle before pinning the array.
    const auto playerHandle = NativePlayerJni::GetHandle(env, self);
    const auto player = Player::Storage::Instance().Find(playerHandle);
    const Jni::AutoByteArray rawLevels(env, levels);
    if (player && rawLevels)
    {
      player->Analyze({rawLevels.Data(), rawLevels.Size()});
    }
  });
}

EXPORTED jint JNICALL Java_app_zxtune_core_jni_JniPlayer_readTrackPosition(JNIEnv* env, jobject self, jintArray out)
{
  return Jni::Call(env, [=]() -> jint {
    Jni::CheckArgument(out, "Tracking state requires an output array");
    if (env->GetArrayLength(out) == 0)
    {
      return 0;
    }
    if (const auto player = Player::Storage::Instance().Find(NativePlayerJni::GetHandle(env, self)))
    {
      if (const auto state = player->GetTrackPosition())
      {
        const std::array values{static_cast<int32_t>(state->Position), static_cast<int32_t>(state->Pattern),
                                static_cast<int32_t>(state->Line),     static_cast<int32_t>(state->Tempo),
                                static_cast<int32_t>(state->Quirk),    static_cast<int32_t>(state->Channels)};
        if (const Jni::AutoIntArray fields{env, out})
        {
          const auto count = std::min(fields.Size(), values.size());
          std::copy_n(values.begin(), count, fields.Data());
          return static_cast<jint>(count);
        }
      }
    }
    return 0;
  });
}

EXPORTED jint JNICALL Java_app_zxtune_core_jni_JniPlayer_getPositionMs(JNIEnv* env, jobject self)
{
  return Jni::Call(env, [=]() {
    const auto playerHandle = NativePlayerJni::GetHandle(env, self);
    if (const auto player = Player::Storage::Instance().Find(playerHandle))
    {
      return player->GetPosition();
    }
    else
    {
      return uint_t(0);
    }
  });
}

EXPORTED jlong JNICALL Java_app_zxtune_core_jni_JniPlayer_getRenderedLoop(JNIEnv* env, jobject self)
{
  return Jni::Call(env, [=]() {
    const auto playerHandle = NativePlayerJni::GetHandle(env, self);
    if (const auto player = Player::Storage::Instance().Find(playerHandle))
    {
      return static_cast<jlong>(player->GetRenderedLoop());
    }
    else
    {
      return jlong(0);
    }
  });
}

EXPORTED void JNICALL Java_app_zxtune_core_jni_JniPlayer_setPositionMs(JNIEnv* env, jobject self, jint position)
{
  return Jni::Call(env, [=]() {
    const auto playerHandle = NativePlayerJni::GetHandle(env, self);
    if (const auto player = Player::Storage::Instance().Find(playerHandle))
    {
      player->Seek(position);
    }
  });
}

EXPORTED jint JNICALL Java_app_zxtune_core_jni_JniPlayer_getPerformance(JNIEnv* env, jobject self)
{
  return Jni::Call(env, [=]() {
    const auto playerHandle = NativePlayerJni::GetHandle(env, self);
    if (const auto player = Player::Storage::Instance().Find(playerHandle))
    {
      return player->GetPlaybackPerformance();
    }
    else
    {
      return uint_t(0);
    }
  });
}

EXPORTED jint JNICALL Java_app_zxtune_core_jni_JniPlayer_getProgress(JNIEnv* env, jobject self)
{
  return Jni::Call(env, [=]() {
    const auto playerHandle = NativePlayerJni::GetHandle(env, self);
    if (const auto player = Player::Storage::Instance().Find(playerHandle))
    {
      return player->GetPlaybackProgress();
    }
    else
    {
      return uint_t(0);
    }
  });
}

template<class T>
T JniPlayerGetProperty(JNIEnv* env, jobject self, jstring propName, T defVal)
{
  return Jni::Call(env, [=] {
    const auto playerHandle = NativePlayerJni::GetHandle(env, self);
    if (const auto player = Player::Storage::Instance().Find(playerHandle))
    {
      auto& params = player->GetParameters();
      const Jni::PropertiesReadHelper props(env, params);
      return props.Get(propName, defVal);
    }
    else
    {
      return defVal;
    }
  });
}

template<class T>
void JniPlayerSetProperty(JNIEnv* env, jobject self, jstring propName, T value)
{
  return Jni::Call(env, [=]() {
    const auto playerHandle = NativePlayerJni::GetHandle(env, self);
    if (const auto player = Player::Storage::Instance().Find(playerHandle))
    {
      auto& params = player->GetParameters();
      Jni::PropertiesWriteHelper helper(env, params);
      helper.Set(propName, value);
    }
  });
}

EXPORTED jlong JNICALL Java_app_zxtune_core_jni_JniPlayer_getProperty__Ljava_lang_String_2J(JNIEnv* env, jobject self,
                                                                                            jstring propName,
                                                                                            jlong defVal)
{
  return JniPlayerGetProperty(env, self, propName, defVal);
}

EXPORTED jstring JNICALL Java_app_zxtune_core_jni_JniPlayer_getProperty__Ljava_lang_String_2Ljava_lang_String_2(
    JNIEnv* env, jobject self, jstring propName, jstring defVal)
{
  return JniPlayerGetProperty(env, self, propName, defVal);
}

EXPORTED void JNICALL Java_app_zxtune_core_jni_JniPlayer_setProperty__Ljava_lang_String_2J(JNIEnv* env, jobject self,
                                                                                           jstring propName,
                                                                                           jlong value)
{
  return JniPlayerSetProperty(env, self, propName, value);
}

EXPORTED void JNICALL Java_app_zxtune_core_jni_JniPlayer_setProperty__Ljava_lang_String_2Ljava_lang_String_2(
    JNIEnv* env, jobject self, jstring propName, jstring value)
{
  return JniPlayerSetProperty(env, self, propName, value);
}
