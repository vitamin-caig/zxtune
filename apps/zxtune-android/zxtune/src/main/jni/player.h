/**
 *
 * @file
 *
 * @brief Player access interface
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#pragma once

#include "apps/zxtune-android/zxtune/src/main/jni/storage.h"

#include "module/holder.h"
#include "module/state.h"
#include "parameters/container.h"
#include "sound/sample.h"

#include <jni.h>

#include <span>

namespace Player
{
  using TimeBase = Time::Millisecond;

  class Control
  {
  public:
    using Ptr = std::shared_ptr<Control>;
    virtual ~Control() = default;

    virtual Parameters::Container& GetParameters() const = 0;

    virtual uint_t GetPosition() const = 0;
    virtual std::optional<Module::TrackState> GetTrackPosition() const = 0;
    virtual uint_t GetRenderedLoop() const = 0;
    virtual void ResetScheduledSpectrum() noexcept = 0;
    virtual jint Analyze(std::span<jbyte> levels) = 0;

    virtual uint_t Prime() = 0;
    // The span stays valid through Consume, until the next fill or seek.
    virtual std::span<const Sound::Sample> Stage(uint_t frames) = 0;
    virtual void Consume(std::size_t frames) = 0;
    virtual void Seek(uint_t frame) = 0;

    virtual uint_t GetPlaybackPerformance() const = 0;
    virtual uint_t GetPlaybackProgress() const = 0;
  };

  using Storage = ObjectsStorage<Control::Ptr>;

  jobject Create(JNIEnv* env, const Module::Holder& module, uint_t samplerate);

  void InitJni(JNIEnv*);
  void CleanupJni(JNIEnv*);
}  // namespace Player
