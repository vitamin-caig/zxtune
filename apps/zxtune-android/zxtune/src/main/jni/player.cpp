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
#include "pointers.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstring>
#include <vector>

namespace PlayerJni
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
  constexpr uint_t MAX_SPECTRUM_BANDS = 96;
  constexpr jint CHANNELS = Sound::Sample::CHANNELS;
  constexpr uint_t SPECTRUM_HZ = 25;
  constexpr std::size_t FFT_WINDOW = 2048;
  using LinearSpectrum = std::array<Sound::Analyzer::LevelType, FFT_WINDOW / 2 - 1>;

  void MakeLogSpectrum(const LinearSpectrum& linear, std::span<jbyte> levels)
  {
    const auto total = linear.size();
    const auto logMax = std::log(double(total));
    std::size_t lo = 0;
    for (std::size_t band = 0; band != levels.size(); ++band)
    {
      const auto edge = band + 1 == levels.size() ? total : std::size_t(std::exp(logMax * (band + 1) / levels.size()));
      const auto hi = std::min(total, std::max(edge, lo + 1));
      uint_t level = 0;
      for (auto idx = lo; idx != hi; ++idx)
      {
        level = std::max(level, uint_t(linear[idx].Raw()));
      }
      levels[band] = static_cast<jbyte>(level);
      lo = hi;
    }
  }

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

    std::size_t Staged() const
    {
      return Chunk.size() - Consumed;
    }

    std::span<const Sound::Sample> Peek(std::size_t count) const
    {
      return std::span(Chunk.data(), Chunk.size()).subspan(Consumed).first(std::min(count, Staged()));
    }

    void Consume(std::size_t count)
    {
      TotalSamples.fetch_add(count);
      Consumed += count;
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
    void Accumulate(Time::Timer::NativeDuration duration, std::size_t samples)
    {
      RenderTime.fetch_add(duration.Get());
      DecodedSamples.fetch_add(samples);
    }

    uint_t Measure(uint_t sampleRate) const
    {
      const auto totalSamples = DecodedSamples.load();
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
    std::atomic<uint64_t> DecodedSamples = 0;
  };

  class RenderSpectrum
  {
  public:
    void Reset() noexcept
    {
      Analyzer.reset();
    }

    jint Capture(std::span<const Sound::Sample> frames, uint_t rate, std::span<jbyte> levels)
    {
      if (frames.empty())
      {
        return 0;
      }
      try
      {
        if (!Analyzer)
        {
          Analyzer = Sound::FFTAnalyzer::Create();
          Analyzer->GetSpectrum(Linear.data(), Linear.size());
          UntilNext = FFT_WINDOW;
          Phase = 0;
        }
        bool ready = false;
        while (!frames.empty())
        {
          const auto count = std::min(frames.size(), UntilNext);
          // At high rates, ignore frames outside the next window to keep the shared feed cap inactive.
          const auto skip = std::min(count, UntilNext - std::min(UntilNext, FFT_WINDOW));
          if (skip != count)
          {
            Analyzer->FeedSound(frames.data() + skip, count - skip);
          }
          frames = frames.subspan(count);
          UntilNext -= count;
          if (UntilNext == 0)
          {
            Analyzer->GetSpectrum(Linear.data(), Linear.size());
            ready = true;

            const uint64_t ticks = rate - Phase;
            UntilNext = (ticks + SPECTRUM_HZ - 1) / SPECTRUM_HZ;
            Phase = UntilNext * uint64_t(SPECTRUM_HZ) - ticks;
          }
        }
        if (ready)
        {
          MakeLogSpectrum(Linear, levels);
          return static_cast<jint>(levels.size());
        }
        return 0;
      }
      catch (const std::exception&)
      {
        // PCM was already consumed. None of this batch's metadata can preserve continuity.
        Reset();
        return -1;
      }
    }

  private:
    Sound::FFTAnalyzer::Ptr Analyzer;
    std::size_t UntilNext = 0;
    uint_t Phase = 0;
    LinearSpectrum Linear;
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

    void ResetScheduledSpectrum() noexcept override
    {
      ScheduledAnalyzer.Reset();
    }

    jint Analyze(std::span<jbyte> levels) override
    {
      if (!PendingSpectrum.empty())
      {
        Jni::CheckArgument(Samplerate >= SPECTRUM_HZ, "Invalid spectrum sample rate");
      }
      return ScheduledAnalyzer.Capture(std::exchange(PendingSpectrum, {}), Samplerate, levels);
    }

    uint_t Prime() override
    {
      DiscardPendingSpectrum();
      return !Buffer.Empty() || FillBuffer() ? static_cast<uint_t>(Buffer.Staged() * CHANNELS) : 0;
    }

    std::span<const Sound::Sample> Stage(uint_t frames) override
    {
      DiscardPendingSpectrum();
      if (!frames || (Buffer.Empty() && !FillBuffer()))
      {
        return {};
      }
      return Buffer.Peek(frames);
    }

    void Consume(std::size_t frames) override
    {
      if (frames == 0)
      {
        return;
      }
      if (Buffer.GetLoop() != Buffer.GetRenderedLoop())
      {
        ResetScheduledSpectrum();
      }
      Buffer.PublishState();
      PendingSpectrum = Buffer.Peek(frames);
      Buffer.Consume(PendingSpectrum.size());
    }

    void Seek(uint_t pos) override
    {
      const std::scoped_lock lock(RendererLock);
      Renderer->SetPosition(Time::Instant<Player::TimeBase>(pos));
      PendingSpectrum = {};
      Buffer.Reset(Renderer->GetState());
      ResetScheduledSpectrum();
    }

    uint_t GetPlaybackPerformance() const override
    {
      return RenderingPerformance.Measure(Samplerate);
    }

    // TODO: move to State
    uint_t GetPlaybackProgress() const override
    {
      const auto played = Time::Microseconds::FromRatio(Buffer.GetTotalSamplesDone(), Samplerate);
      return (played * 100).Divide<uint_t>(Duration);
    }

  private:
    void DiscardPendingSpectrum()
    {
      if (!PendingSpectrum.empty())
      {
        PendingSpectrum = {};
        ResetScheduledSpectrum();
      }
    }

    bool FillBuffer()
    {
      const std::scoped_lock lock(RendererLock);
      const auto preState = Renderer->GetState();
      const Time::Timer timer;
      auto chunk = Renderer->Render();
      RenderingPerformance.Accumulate(timer.Elapsed(), chunk.size());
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
    RenderSpectrum ScheduledAnalyzer;
    // Buffer retains the consumed samples until the next fill or seek.
    std::span<const Sound::Sample> PendingSpectrum;
  };

  Player::Control::Ptr CreateControl(const Module::Holder& module, uint_t samplerate)
  {
    return MakePtr<PlayerControl>(module, samplerate, MakeSingletonPointer(Parameters::GlobalOptions()));
  }
  void CheckRenderRange(JNIEnv* env, jshortArray buffer, jint offset, jint size)
  {
    Jni::CheckArgument(buffer != nullptr, "Null render buffer");
    const auto length = env->GetArrayLength(buffer);
    Jni::CheckArgument(offset >= 0 && size >= 0, "Invalid render range");
    Jni::CheckArgument(offset % CHANNELS == 0 && size % CHANNELS == 0, "Misaligned render range");
    Jni::CheckArgument(offset <= length && size <= length - offset, "Invalid render range");
  }

  jint CopyPcm(JNIEnv* env, jshortArray buffer, jint offset, std::span<const Sound::Sample> pcm)
  {
    if (!pcm.empty())
    {
      {
        const Jni::AutoShortArray dest(env, buffer);
        if (!dest)
        {
          Jni::ThrowIfError(env);
          throw Jni::Exception("java/lang/OutOfMemoryError", "Cannot access render buffer");
        }
        std::memcpy(dest.Data() + offset, pcm.data(), pcm.size_bytes());
      }
      Jni::ThrowIfError(env);
    }
    return static_cast<jint>(pcm.size() * CHANNELS);
  }
}  // namespace PlayerJni

using namespace PlayerJni;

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
  return Jni::Call(env, [=]() -> jint {
    const auto player = Player::Storage::Instance().Get(NativePlayerJni::GetHandle(env, self));
    CheckRenderRange(env, buffer, offset, size);
    if (size == 0)
    {
      return player->Prime();
    }
    const auto pcm = player->Stage(size / CHANNELS);
    // A failed destination acquisition must leave the staged PCM available for retry.
    const auto samples = CopyPcm(env, buffer, offset, pcm);
    player->Consume(pcm.size());
    return samples;
  });
}

EXPORTED jint JNICALL Java_app_zxtune_core_jni_JniPlayer_analyze(JNIEnv* env, jobject self, jbyteArray levels)
{
  return Jni::Call(env, [=]() -> jint {
    const auto player = Player::Storage::Instance().Get(NativePlayerJni::GetHandle(env, self));
    Jni::CheckArgument(levels != nullptr, "Null spectrum buffer");
    const auto bands = env->GetArrayLength(levels);
    Jni::CheckArgument(bands > 0 && bands <= static_cast<jsize>(MAX_SPECTRUM_BANDS), "Invalid spectrum band count");
    std::array<jbyte, MAX_SPECTRUM_BANDS> spectrum;
    const auto status = player->Analyze(std::span(spectrum).first(bands));
    try
    {
      if (status > 0)
      {
        env->SetByteArrayRegion(levels, 0, status, spectrum.data());
        Jni::ThrowIfError(env);
      }
      return status;
    }
    catch (...)
    {
      // The consumed batch was not delivered to the caller.
      player->ResetScheduledSpectrum();
      throw;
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
