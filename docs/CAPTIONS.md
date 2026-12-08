# Live captions (CC) — experimental

Captions for **any** channel, built-in or from your own playlists: the app listens to the audio
of what is playing and writes it out as text, on the device. Broadcaster subtitles are still
used when a stream carries them (Options → Subtitles). On 2026-12-08 none of the 48 built-in
TV streams carried any, which is why captions are generated from the audio.

| Choice in the player (CC button, Options → Captions, or the remote's CAPTIONS key) | What you get |
|---|---|
| Off | no captions |
| Original language | what is said, in the language it is said (Malay stays Malay, English stays English, Chinese stays Chinese …) |
| English | English text. Speech in other languages is translated by Whisper itself (offline) |
| Bahasa Melayu | Malay text. Malay speech is shown as is; other languages (English, Indonesian, Chinese, Tamil …) are translated with Google ML Kit on the device |

## How it works

```
player audio ─► CaptionAudioTap (pass-through, 16 kHz mono copy)
             ─► chunker: 4–9 s, cut in a pause
             ─► whisper.cpp (on the CPU, model downloaded once)
             ─► filters: loops, credit lines, [MUSIC], silence
             ─► (Malay mode) ML Kit translation ─► overlay (last two lines)
```

* Engine: [whisper.cpp](https://github.com/ggml-org/whisper.cpp) 1.8.5 (MIT), vendored in
  `app/src/main/cpp/whisper.cpp` (CPU backend only). On arm64 there are seven CPU builds, from
  ARMv8.0 (old TV boxes) to ARMv9, and the fastest one the CPU supports is loaded at run time.
  32-bit ARM (`armeabi-v7a`, common on TV boxes) has its own build with NEON. x86 devices still
  install and play everything; only captions report "not supported".
* Models are downloaded from the whisper.cpp project on Hugging Face and checked with SHA-256:

  | Model | Size | Use |
  |---|---|---|
  | tiny (q5_1) | 31 MB | weak / old TV boxes. Good for English, **poor for Malay** |
  | base (q5_1) | 57 MB | default. Good for Malay and English speech |
  | small (q5_1) | 182 MB | best accuracy and translation, needs a fast phone |

* Language: detected for each chunk. After 3 of 5 chunks agree, the language is fixed (Whisper
  otherwise hears Malay as Indonesian now and then), and it is checked again every sixth chunk.
  Settings → Captions → *Spoken language* can fix it permanently.
* If the device is slower than real time, old audio is skipped (captions stay current) and the
  overlay suggests a smaller model.
* Privacy: audio never leaves the device. The only network use is the one-time model download
  and, for Malay mode, ML Kit's language packs (~30 MB each).

## What was tested (and what was not)

Tested in the build container:

* Unit tests (`app/src/test/.../caption/CaptionTest.kt`): resampling 22–48 kHz → 16 kHz, the
  pass-through tap leaves audio bit-identical, chunking at pauses, text filters, language lock,
  and the whole engine with a fake recogniser (original / English / Malay with and without a
  translation pack / silence / no model).
* End-to-end with the real whisper.cpp built for Linux (`CaptionNativeTest`, run with
  `-Pcaption.lib -Pcaption.model -Pcaption.audio`): 60 s recordings of Nasional FM, IKIMfm
  (Malay talk), BFM 89.9 (English talk), TraXX FM (English songs) and Ai FM (Chinese) went
  through the same tap, chunker, filters and engine as in the app.
  * English talk: near-verbatim.
  * Malay talk (base): understandable, with mistakes on names and fast speech.
  * Songs: lyrics are partly recognised; music-only parts show "♪".
  * Malay → English translation with *base* is rough; *small* is clearly better.
  * Speed on the container's x86 CPU: *base* needs ~0.2 s per second of audio with 2–4
    threads.
* The Android build compiles for arm64-v8a and armeabi-v7a, and the libraries are in the APK
  (CI checks this).

**Not tested:** running on a real phone or TV box. Speed there depends on the CPU. As a rough
guide, a Cortex-A53 TV box is several times slower than the test machine, so start with *tiny*
or *base* there and watch for the "device is slower than real time" note. ML Kit translation
needs Google Play services on some devices. Without them, Malay mode shows the original
language with a note.

## Limits

* Captions are 3–10 s behind the speech (a chunk has to be heard before it can be written).
* Accuracy drops with background music, several people talking at once, and dialects.
* Encoded audio pass-through to an amplifier (AC-3/E-AC-3 bitstream) bypasses the app's audio
  processing, so there are no captions in that mode.
* Captions use the CPU. On a 4-core box, one core is left for video and the interface.
