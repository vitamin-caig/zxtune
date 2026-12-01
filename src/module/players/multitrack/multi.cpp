/**
 *
 * @file
 *
 * @brief  multidevice-based chiptunes support implementation
 *
 * @author vitamin.caig@gmail.com
 *
 **/

#include "module/players/multitrack/multi.h"

#include "module/players/properties_helper.h"

#include "module/attributes.h"
#include "parameters/container.h"
#include "parameters/identifiers_set.h"
#include "parameters/merged_accessor.h"
#include "parameters/visitor.h"

#include "contract.h"
#include "make_ptr.h"

#include <algorithm>

namespace Module
{
  using RenderersArray = std::vector<Renderer::Ptr>;

  class WideSample
  {
  public:
    WideSample() = default;

    explicit WideSample(const Sound::Sample& rh)
      : Left(rh.Left())
      , Right(rh.Right())
    {}

    void Add(const Sound::Sample& rh)
    {
      Left += rh.Left();
      Right += rh.Right();
    }

    Sound::Sample Convert(int_t divisor) const
    {
      static_assert(Sound::Sample::MID == 0, "Sound samples should be signed");
      return {Left / divisor, Right / divisor};
    }

  private:
    Sound::Sample::WideType Left = 0;
    Sound::Sample::WideType Right = 0;
  };

  class CumulativeChunk
  {
  public:
    explicit CumulativeChunk(uint_t streams)
    {
      Buffer.reserve(65536);
      Portions.resize(streams);
    }

    bool NeedStream(uint_t idx) const
    {
      return !Portions[idx];
    }

    void Reset()
    {
      std::fill(Portions.begin(), Portions.end(), 0);
      DoneStreams = 0;
    }

    void MixStream(uint_t idx, const Sound::Chunk& data)
    {
      auto offset = Portions[idx];
      if (data.empty())
      {
        // Empty data means preliminary stream end
        offset = Buffer.size();
      }
      else
      {
        Buffer.resize(std::max(Buffer.size(), offset + data.size()));
        for (const auto& smp : data)
        {
          Buffer[offset++].Add(smp);
        }
        ++DoneStreams;
      }
      Portions[idx] = offset;
    }

    Sound::Chunk Convert()
    {
      if (const auto avail = *std::min_element(Portions.begin(), Portions.end()))
      {
        Sound::Chunk result(avail);
        if (const uint_t divisor = DoneStreams)
        {
          std::transform(Buffer.begin(), Buffer.begin() + avail, result.begin(),
                         [divisor](WideSample in) { return in.Convert(divisor); });
        }
        Consume(avail);
        DoneStreams = 0;
        return result;
      }
      return {};
    }

  private:
    void Consume(std::size_t size)
    {
      for (auto& done : Portions)
      {
        done -= size;
      }
      if (size == Buffer.size())
      {
        Buffer.clear();
      }
      else
      {
        std::copy(Buffer.begin() + size, Buffer.end(), Buffer.begin());
        Buffer.resize(Buffer.size() - size);
      }
    }

  private:
    std::vector<WideSample> Buffer;
    std::vector<std::size_t> Portions;
    uint_t DoneStreams = 0;
  };

  class MultiRenderer : public Renderer
  {
  public:
    explicit MultiRenderer(RenderersArray delegates)
      : Delegates(std::move(delegates))
      , Target(Delegates.size())
    {}

    State GetState() const override
    {
      return Delegates.front()->GetState();
    }

    Sound::Chunk Render() override
    {
      for (std::size_t idx = 0, lim = Delegates.size(); idx != lim; ++idx)
      {
        if (Target.NeedStream(idx))
        {
          auto data = Delegates[idx]->Render();
          Target.MixStream(idx, data);
        }
      }
      return Target.Convert();
    }

    void Reset() override
    {
      for (const auto& renderer : Delegates)
      {
        renderer->Reset();
      }
      Target.Reset();
    }

    void SetPosition(Time::AtMillisecond request) override
    {
      for (const auto& renderer : Delegates)
      {
        renderer->SetPosition(request);
      }
      Target.Reset();
    }

    static Ptr Create(uint_t samplerate, Parameters::Accessor::Ptr params, const Multi::HoldersArray& holders)
    {
      const auto count = holders.size();
      Require(count > 0);
      if (count == 1)
      {
        const auto& holder = *holders.front();
        return holder.CreateRenderer(samplerate,
                                     Parameters::CreateMergedAccessor(holder.GetModuleProperties(), std::move(params)));
      }
      RenderersArray delegates(count);
      for (std::size_t idx = 0; idx != count; ++idx)
      {
        const auto& holder = *holders[idx];
        delegates[idx] =
            holder.CreateRenderer(samplerate, Parameters::CreateMergedAccessor(holder.GetModuleProperties(), params));
      }
      return MakePtr<MultiRenderer>(std::move(delegates));
    }

  private:
    const RenderersArray Delegates;
    CumulativeChunk Target;
  };

  class MultiHolder
    : public Holder
    , public Multi::DelegateHolder
  {
  public:
    MultiHolder(Parameters::Container::Ptr properties, Multi::HoldersArray delegates)
      : Properties(std::move(properties))
      , Delegates(std::move(delegates))
      , ModuleProperties(CreateModuleProperties(Properties, Delegates))
    {}

    Information GetModuleInformation() const override
    {
      return Delegates.front()->GetModuleInformation();
    }

    Parameters::Accessor::Ptr GetModuleProperties() const override
    {
      return ModuleProperties;
    }

    Renderer::Ptr CreateRenderer(uint_t samplerate, Parameters::Accessor::Ptr params) const override
    {
      return MultiRenderer::Create(samplerate, std::move(params), Delegates);
    }

    const Holder* GetDelegate() const override
    {
      return Delegates.size() == 1 ? Delegates.front().get() : nullptr;
    }

  private:
    static Parameters::Accessor::Ptr CreateModuleProperties(Parameters::Container::Ptr properties,
                                                            const Multi::HoldersArray& delegates)
    {
      if (delegates.size() == 1)
      {
        return Parameters::CreateMergedAccessor(std::move(properties), delegates.front()->GetModuleProperties());
      }
      return properties;
    }

  private:
    const Parameters::Container::Ptr Properties;
    const Multi::HoldersArray Delegates;
    const Parameters::Accessor::Ptr ModuleProperties;
  };
}  // namespace Module

namespace Module::Multi
{
  const Holder* GetDelegateHolder(const Holder& holder)
  {
    const auto* current = &holder;
    while (const auto* delegating = dynamic_cast<const DelegateHolder*>(current))
    {
      const auto* delegate = delegating->GetDelegate();
      if (!delegate)
      {
        break;
      }
      current = delegate;
    }
    return current;
  }

  Holder::Ptr CreateHolder(Parameters::Container::Ptr tuneProperties, HoldersArray holders)
  {
    Require(!holders.empty());
    // A composite supports everything its delegates do
    String supported;
    for (const auto& holder : holders)
    {
      const auto val = Parameters::GetString(*holder->GetModuleProperties(), ATTR_SUPPORTED_PARAMETERS);
      if (!val.empty())
      {
        if (!supported.empty())
        {
          supported += '\n';
        }
        supported += val;
      }
    }
    if (!supported.empty())
    {
      PropertiesHelper props(*tuneProperties);
      props.SetSupportedParameters(Parameters::IdentifiersSet::Parse(supported));
    }
    return MakePtr<MultiHolder>(std::move(tuneProperties), std::move(holders));
  }
}  // namespace Module::Multi
