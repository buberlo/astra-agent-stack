# Offline reply speech

Open **Settings → Voice & Speech**, choose a language, download its voice and turn on **Read replies aloud**. The switch defaults to off. English defaults to Heart. Bella, Michael and Fenrir are also available. **Setup & Models → Capability Packs** offers the same optional downloads. Each download can be cancelled, resumed, retried or removed independently.

Once installed, speech runs on the Android device with the app’s existing sherpa-onnx 2.0.4 runtime. No Android system voice or speech server is required. The app reads completed sentences from live assistant text as they arrive. History, reasoning, tool arguments, tool results and fenced code are excluded. Tap **Stop speaking** above the composer to silence the rest of that reply while text continues to arrive. Recording, cancelling, changing chats or voices, and sending another prompt also stop playback.

## Downloads and verification

Files live under `filesDir/voice-models/<directoryName>`. The SHA-256 values below are from the downloaded files at the pinned source revisions. The catalog in [SpeechModel.kt](../app/app/src/main/java/com/buberlo/astraagent/voice/SpeechModel.kt) supplies these lengths and digests to `VoiceModelManager`. It resumes partial downloads and verifies each completed download before renaming the file into place.

| Voice | Directory | Total bytes | Pinned sources |
| --- | --- | ---: | --- |
| Piper Thorsten (German) | `vits-piper-de_DE-thorsten-medium` | 93,928,728 | [Piper model and tokens](https://huggingface.co/csukuangfj/vits-piper-de_DE-thorsten-medium/tree/da8bed7888b27d17e1aa8fbd53e6703ab939583a), [German IPA dictionary](https://raw.githubusercontent.com/open-dict-data/ipa-dict/972cd67dd5f96bc5660e28070cde26e3928abcd7/data/de.txt) |
| Kokoro-82M (English) | `kokoro-int8-multi-lang-v1_0` | 148,419,067 | [Kokoro model, voices, tokens and US English lexicon](https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/tree/d384ef19c482b7ada4a247f3441a652c9c3a7c87) |

| Voice | File | Bytes | SHA-256 |
| --- | --- | ---: | --- |
| Thorsten | `de_DE-thorsten-medium.onnx` | 63,201,421 | `1c305abe13dda2f50a9783da3e7645396833cdf2d09f24fa9a823c91293d65a6` |
| Thorsten | `tokens.txt` | 907 | `2619c1a9de1bcf928162f40c583caf39368cfd6b2340c7bcad51dc634411ec36` |
| Thorsten | `de.txt` | 30,726,400 | `d36d11dbcc226468a22f0fb3a0794ee0ce142bf277e26e517a8bfd0de1ec2653` |
| Kokoro | `model.int8.onnx` | 114,260,535 | `6bd8278f9da7ef00b4efba1478b05a8d284187dc3de441685ffe23e96c13ec61` |
| Kokoro | `voices.bin` | 28,200,960 | `1c5a5b983d3d50d8586d437a51f3faa2da7919ce76a013c081e65671a3447c29` |
| Kokoro | `tokens.txt` | 687 | `6ebb6bb288f20f3ae8d004d3c2ca27697da27c037d75e81a60e2a6a663f95425` |
| Kokoro | `lexicon-us-en.txt` | 5,956,885 | `7daaab53a181be9885b853a8582bf1838186317e5dadacbcef9c426d6fa0da14` |

## GPL-free text processing and attribution

Sherpa-onnx 2.x removed espeak-ng and ignores `dataDir`. This app adds no GPL phonemizer, espeak-ng data or piper-phonemize dependency. Kotlin removes Markdown and expands numbers and common symbols before synthesis.

- **English** uses the [Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M) model (Apache-2.0). Kokoro receives plain text through `generate` and uses `lexicon-us-en.txt`. The US speakers are Heart (3, af_heart), Bella (2, af_bella), Michael (16, am_michael) and Fenrir (14, am_fenrir).
- **German** uses the [Thorsten-Voice](https://github.com/thorstenMueller/Thorsten-Voice) dataset (CC0). The IPA data comes from [devio-at/german-ipa-dict](https://github.com/devio-at/german-ipa-dict) via [open-dict-data/ipa-dict](https://github.com/open-dict-data/ipa-dict/tree/972cd67dd5f96bc5660e28070cde26e3928abcd7), based on [Wiktionary](https://de.wiktionary.org/) contributors’ work (CC BY-SA). The app downloads the dictionary unchanged. Its in-memory index folds case, filters entries and selects the first pronunciation. The Kotlin phonemizer adapts stress and IPA symbols to Piper’s token set. It calls `generateWithConfig` with phoneme code points, empty text and no VITS lexicon. Combining those phonemes with a VITS lexicon fails in 2.0.4.

## Limitations and follow-ups

- Choose the language manually. The first sentence can take longer while the engine and German dictionary load. Only one speech engine stays loaded at a time.
- Sentence splitting and Markdown cleanup are heuristic. English words outside the lexicon can be silent. German compounds, unfamiliar names and abbreviations can sound approximate. Integers above 999,999 are read digit by digit. A rewritten final answer that changes already spoken text is skipped to avoid repetition.
- On-device verification of pronunciation, start latency, memory use and stop behavior on the NP05J is pending.
- A hands-free loop using Silero voice activity detection (VAD) and barge-in on top of Parakeet are future work. Voice input still starts manually.
