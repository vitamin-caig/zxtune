# Sound Contract

`src/sound` defines the audio sample format, spectrum analysis, sound parameters, DSP
primitives, and the playback backend abstraction. The backend/service abstraction is
desktop-only; Android creates modules and renderers through the Engine Gateway, owns
transport, and writes to the system audio output.

## Sample format

- `Sample`: signed 16-bit, two channels interleaved in a 32-bit value; `MIN`, `MID`, `MAX`,
  `Left`, `Right`.
- `Chunk`: move-only sample vector; `ToS16` copies to a signed 16-bit buffer.
- `MultichannelSample<N>`: planar N-channel sample type for mixers.

Renderer output is a `Chunk`; sample rate is not part of `Sample`. Desktop `Frequency`
configures both renderer and backend. Android selects a bounded output rate from system
capabilities, creates renderers at that rate, and resamples fixed-rate plugins; the cap is
intentional because system rates can be high and cost CPU or exceed plugin limits.

## Analyzer

`Analyzer::GetSpectrum` fills `FixedPoint<uint8_t, 100>` levels in 0..100, bounded by the
requested limit. The FFT returns linear bins from low to high, excluding DC and Nyquist.
`FFTAnalyzer` selects its window size on the first spectrum query. A 1,023-bin request
selects a 2,048-frame window. The analyzer consumes the rendered stream and is not renderer state.

## Sound parameters

`Parameters::ZXTune::Sound`:
- `Frequency` (desktop, default 44100 Hz) and `Looped` (default false).
- `LoopLimit` (0..10; 0 unlimited) and `FadeIn`/`FadeOut` (0..30 seconds).
- `Gain` (percent, precision 100, 1..1000) and `SilenceLimit` (0..30 seconds).

`GetLoopParameters` and `GetSoundFrequency` read them. Mixer levels are percent-based;
backend parameters, including order, live in `src/sound/backends/parameters.h`.

## DSP primitives

- `FixedChannelsMixer<N>::ApplyData` mixes a planar sample to stereo.
- `FixedChannelsMatrixMixer<N>::SetMatrix` sets per-channel gains.
- `CreateResampler`, `Gain` (fixed-point precision 256), `Gainer`/`CreateGainer`,
  `Receiver`, and `Converter`.

## Backend

- `BackendInformation`: id, description, capabilities, status.
- `Backend`: analyzer, playback control, volume control.
- `PlaybackControl`: play/pause/stop, seek, module state, and playback state (`STOPPED`,
  `PAUSED`, `STARTED`).
- `VolumeControl`: get/set volume.
- `BackendCallback`: start, frame, stop, pause, resume, finish.
- `Service`: enumerate backends, list available by preference, create a backend; factories
  `CreateSystemService`, `CreateFileService`, `CreateGlobalService`.
- Capabilities: type (`STUB`, `SYSTEM`, `FILE`, `HARDWARE`) and hardware volume.

On desktop a backend owns output and playback control; the module renderer owns only
sample production on every platform.

## Invariants

- Render output is stereo signed 16-bit `Chunk`; other widths are not implied.
- Analyzer levels are 0..100 and bounded by the requested limit.
- The Android output rate is app-selected and may be capped below the system maximum.
- Loop, gain, fade, and silence are render-pipeline parameters, not backend settings.
- `Module::State` is renderer state; `PlaybackControl` is desktop backend state.

Related: `../module/CONTRACT.md`, `../parameters/CONTRACT.md`. Out of scope: device and chip
emulation (`src/devices`), concrete backends, mixer/FFT implementations, and file formats.
