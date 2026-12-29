# Hands-free voice

Hands-free is off by default. When enabled, it listens in the foreground chat and **sends recognized speech automatically**. There is no wake word or confirmation step. Nearby conversations can become messages.

1. Open **Settings → Voice & Speech**. Download Parakeet TDT v3 and Silero VAD (644 KB).
2. For spoken answers, install a reply voice and enable [Read replies aloud](offline-tts.md). Without it, the loop resumes listening after the text reply.
3. Enable **Hands-free**, return to chat and allow microphone access. Wait for **Listening**, speak, then pause. Typed drafts are kept separate.
4. Tap **Stop** in the hands-free chip to turn the setting off. Leaving chat or backgrounding the app releases the microphone and discards unfinished input. Returning to chat resumes listening if the setting is still on.

## Turn timing

Silero scores 32 ms frames of 16 kHz mono audio. Astra requires at least 256 ms of voiced audio and ends the utterance after 640 ms of silence or about 90 seconds of capture. Parakeet transcribes it locally. Empty results are discarded. Only the transcript follows the normal chat send path.

During spoken replies, at least 300 ms of continuous detected speech interrupts the current reply. With 32 ms frames, this takes ten frames (320 ms). Those frames are kept for the new utterance. If the previous turn is still streaming, Astra waits for it to finish before sending. Later replies can still play.

Use headphones if the speaker triggers interruptions. Echo cancellation varies by device. If microphone access is denied, grant it in Android app settings and re-enable hands-free.

## Model

The optional [Silero VAD model](https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx) is stored under `voice-models/silero-vad/` in app-private storage. The downloader verifies the 643,854-byte file against SHA-256 `9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6`. Detection and transcription need no network after installation.
