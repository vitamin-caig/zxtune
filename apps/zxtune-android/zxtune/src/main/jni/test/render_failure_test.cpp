// Exercise the JNI boundary and its private scheduler without adding production test hooks.
#include <cstdio>
#include <cstdlib>
#include <stdexcept>

#include "apps/zxtune-android/zxtune/src/main/jni/player.cpp"

namespace RenderFailureTest
{
  constexpr jint WINDOW = 2048;
  constexpr jint BATCH = 4096;
  constexpr jshort UNWRITTEN = -1;
  int QueriesUntilFailure = 0;
  int AnalyzerCreations = 0;
  int AnalyzerCalls = 0;

  enum class CopyFailure
  {
    None,
    Pcm,
    PcmPending,
    Levels,
  };

  void Check(bool condition, const char* message)
  {
    if (!condition)
    {
      std::fprintf(stderr, "%s\n", message);
      std::exit(EXIT_FAILURE);
    }
  }

  class TestAnalyzer final : public Sound::FFTAnalyzer
  {
  public:
    void FeedSound(const Sound::Sample*, std::size_t) override
    {
      ++AnalyzerCalls;
    }

    void GetSpectrum(LevelType* result, std::size_t limit) const override
    {
      ++AnalyzerCalls;
      if (QueriesUntilFailure && --QueriesUntilFailure == 0)
      {
        throw std::runtime_error("Injected FFT failure");
      }
      std::fill_n(result, limit, LevelType(63, 100));
    }
  };

  class TestRenderer final : public Module::Renderer
  {
  public:
    Sound::Chunk Render() override
    {
      if (std::exchange(Rendered, true))
      {
        return {};
      }
      Sound::Chunk pcm;
      for (int pos = 0; pos != BATCH + WINDOW; ++pos)
      {
        pcm.emplace_back(pos, -pos - 2);
      }
      return pcm;
    }

    Module::State GetState() const override
    {
      return {};
    }

    void Reset() override
    {
      std::abort();
    }

    void SetPosition(Time::AtMillisecond) override
    {
      std::abort();
    }

  private:
    bool Rendered = false;
  };

  class TestModule final : public Module::Holder
  {
  public:
    Module::Information GetModuleInformation() const override
    {
      return {Time::Milliseconds(128), {}};
    }

    Parameters::Accessor::Ptr GetModuleProperties() const override
    {
      return {};
    }

    Module::Renderer::Ptr CreateRenderer(uint_t, Parameters::Accessor::Ptr) const override
    {
      return std::make_shared<TestRenderer>();
    }
  };

  struct TestJni : JNIEnv
  {
    TestJni()
    {
      functions = &Table;
      Table.GetIntField = [](JNIEnv* env, jobject, jfieldID) { return Self(env).Handle; };
      Table.GetArrayLength = [](JNIEnv* env, jarray array) -> jsize {
        const auto& self = Self(env);
        return array == &self.PcmArray ? self.Pcm.size() : self.Levels.size();
      };
      Table.GetPrimitiveArrayCritical = [](JNIEnv* env, jarray, jboolean*) -> void* {
        auto& self = Self(env);
        if (self.Failure == CopyFailure::PcmPending)
        {
          self.Pending = &self.AcquisitionError;
          return nullptr;
        }
        return self.Failure == CopyFailure::Pcm ? nullptr : self.Pcm.data();
      };
      Table.ReleasePrimitiveArrayCritical = [](JNIEnv*, jarray, void*, jint) {};
      Table.SetByteArrayRegion = [](JNIEnv* env, jbyteArray, jsize start, jsize count, const jbyte* levels) {
        auto& self = Self(env);
        Check(!self.Pending, "JNI wrote levels with a pending metadata exception");
        if (self.Failure == CopyFailure::Levels)
        {
          self.Pending = &self.MetadataError;
        }
        else
        {
          std::copy_n(levels, count, self.Levels.begin() + start);
        }
      };
      Table.FindClass = [](JNIEnv* env, const char* name) {
        Check(std::strcmp(name, "java/lang/OutOfMemoryError") == 0, "Expected an array acquisition error");
        return &Self(env).ErrorClass;
      };
      Table.ThrowNew = [](JNIEnv* env, jclass, const char*) -> jint {
        auto& self = Self(env);
        self.Pending = &self.CopyError;
        return JNI_OK;
      };
      Table.Throw = [](JNIEnv* env, jthrowable error) -> jint {
        Self(env).Pending = error;
        return JNI_OK;
      };
      Table.ExceptionOccurred = [](JNIEnv* env) { return Self(env).Pending; };
      Table.ExceptionDescribe = [](JNIEnv* env) { Self(env).Pending = nullptr; };
      Table.ExceptionClear = [](JNIEnv* env) { Self(env).Pending = nullptr; };
      Pcm.fill(UNWRITTEN);
      Levels.fill(UNWRITTEN);
    }

    ~TestJni()
    {
      Player::Storage::Instance().Fetch(Handle);
    }

    jint RenderPcm(jint frames)
    {
      return Java_app_zxtune_core_jni_JniPlayer_render(this, &Object, &PcmArray, 0, 2 * frames);
    }

    jint Analyze()
    {
      return Java_app_zxtune_core_jni_JniPlayer_analyze(this, &Object, &LevelsArray);
    }

    void CheckPcm(jint firstFrame, jint frames) const
    {
      for (jint idx = 0; idx != frames; ++idx)
      {
        Check(Pcm[2 * idx] == firstFrame + idx && Pcm[2 * idx + 1] == -firstFrame - idx - 2,
              "JNI did not copy the expected PCM");
      }
    }

    void CheckFreshWindow(jint firstFrame)
    {
      Check(RenderPcm(WINDOW - 1) == 2 * (WINDOW - 1) && Analyze() == 0, "FFT did not restart warm-up");
      CheckPcm(firstFrame, WINDOW - 1);
      Check(RenderPcm(1) == 2 && Analyze() == 1 && Levels[0] == 63 && !Pending,
            "Expected a new snapshot after 2048 fresh frames");
      CheckPcm(firstFrame + WINDOW - 1, 1);
    }

    jthrowable ExpectedError()
    {
      switch (Failure)
      {
      case CopyFailure::Pcm:
        return &CopyError;
      case CopyFailure::PcmPending:
        return &AcquisitionError;
      default:
        return &MetadataError;
      }
    }

    static TestJni& Self(JNIEnv* env)
    {
      return *static_cast<TestJni*>(env);
    }

    const Player::Control::Ptr Control = std::make_shared<PlayerJni::PlayerControl>(TestModule(), 48000, nullptr);
    const jint Handle = Player::Storage::Instance().Add(Control);
    JNINativeInterface_ Table{};
    _jobject Object;
    _jshortArray PcmArray;
    _jbyteArray LevelsArray;
    _jclass ErrorClass;
    _jthrowable CopyError, AcquisitionError, MetadataError;
    jthrowable Pending = nullptr;
    std::array<jshort, 2 * BATCH> Pcm;
    std::array<jbyte, 1> Levels;
    CopyFailure Failure = CopyFailure::None;
  };

  void PcmRetry(CopyFailure failure)
  {
    TestJni jni;
    jni.Failure = failure;
    Check(jni.RenderPcm(WINDOW) == 0 && jni.Pending == jni.ExpectedError(), "Expected the PCM acquisition exception");
    Check(jni.Control->GetPlaybackProgress() == 0 && jni.Pcm.front() == UNWRITTEN, "Failed copy consumed PCM");
    jni.Failure = CopyFailure::None;
    jni.ExceptionClear();
    Check(jni.Analyze() == 0 && !jni.Pending && jni.Levels[0] == UNWRITTEN, "Undelivered PCM must not be analyzable");
    Check(jni.RenderPcm(WINDOW) == 2 * WINDOW && !jni.Pending, "PCM retry failed");
    jni.CheckPcm(0, WINDOW);
    Check(jni.Analyze() == 1 && !jni.Pending && jni.Levels[0] == 63, "Retried PCM was not analyzed");
    Check(jni.Analyze() == 0 && !jni.Pending, "Retried PCM was analyzed twice");
    Check(jni.RenderPcm(2) == 4 && !jni.Pending, "PCM-only render after retry failed");
    jni.CheckPcm(WINDOW, 2);
  }

  void AnalysisFailure()
  {
    TestJni jni;
    QueriesUntilFailure = 3;  // Initialization, first snapshot, then throw on the second.
    Check(jni.RenderPcm(BATCH) == 2 * BATCH && jni.Analyze() == -1 && !jni.Pending,
          "Expected successful PCM and a recoverable analysis failure");
    const auto unwritten = [](auto value) { return value == UNWRITTEN; };
    Check(std::ranges::all_of(jni.Levels, unwritten), "Published partial spectrum metadata");
    jni.CheckPcm(0, BATCH);
    jni.CheckFreshWindow(BATCH);
  }

  void NoAnalysisWithoutDemand()
  {
    TestJni jni;
    const auto before = AnalyzerCreations;
    Check(jni.RenderPcm(WINDOW) == 2 * WINDOW && !jni.Pending, "Expected PCM without capture");
    Check(AnalyzerCreations == before, "PCM without capture created an analyzer");
    Check(jni.Levels[0] == UNWRITTEN, "Unexpected spectrum metadata");
    Check(jni.RenderPcm(WINDOW) == 2 * WINDOW && jni.Analyze() == 1 && !jni.Pending, "Expected analyzer warm-up");
    const auto calls = AnalyzerCalls;
    Check(jni.RenderPcm(WINDOW) == 2 * WINDOW && !jni.Pending, "Expected PCM after capture");
    Check(AnalyzerCreations == before + 1 && AnalyzerCalls == calls, "PCM without capture ran the analyzer");
  }

  void SpectrumCopyFailure(CopyFailure failure)
  {
    TestJni jni;
    Check(jni.RenderPcm(WINDOW - 1) == 2 * (WINDOW - 1) && jni.Analyze() == 0, "Initial warm-up failed");
    Check(jni.RenderPcm(1) == 2 && !jni.Pending, "Expected PCM before analysis");
    const auto progress = jni.Control->GetPlaybackProgress();
    jni.Failure = failure;
    Check(jni.Analyze() == 0 && jni.Pending == jni.ExpectedError(), "Expected the JNI copy exception");
    Check(jni.Control->GetPlaybackProgress() == progress && jni.Levels[0] == UNWRITTEN,
          "Failed spectrum copy must not rewind PCM or publish levels");
    jni.Failure = CopyFailure::None;
    jni.ExceptionClear();
    Check(jni.Analyze() == 0 && !jni.Pending, "Failed analysis must not leave a batch to retry");
    jni.CheckFreshWindow(WINDOW);
  }
}  // namespace RenderFailureTest

// Keep the standalone test independent of the engine pipeline and options.
Parameters::Container::Ptr Parameters::Container::Create()
{
  return {};
}

Parameters::Accessor::Ptr Parameters::CreateMergedAccessor(Accessor::Ptr, Accessor::Ptr)
{
  return {};
}

Module::Renderer::Ptr Module::CreatePipelinedRenderer(const Holder& holder, uint_t rate,
                                                      Parameters::Accessor::Ptr params)
{
  return holder.CreateRenderer(rate, std::move(params));
}

Sound::FFTAnalyzer::Ptr Sound::FFTAnalyzer::Create()
{
  ++RenderFailureTest::AnalyzerCreations;
  return std::make_shared<RenderFailureTest::TestAnalyzer>();
}

int main()
{
  using namespace RenderFailureTest;
  PcmRetry(CopyFailure::Pcm);
  PcmRetry(CopyFailure::PcmPending);
  NoAnalysisWithoutDemand();
  AnalysisFailure();
  SpectrumCopyFailure(CopyFailure::Levels);
  std::puts("JNI render failure checks passed");
}
