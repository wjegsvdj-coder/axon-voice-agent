# AXON — voice-controlled device agent

Local-first voice assistant: Kokoro TTS (free, offline) + a fast intent router + optional LLM brains.
Controls an Android phone over ADB: apps, media, alarms, DND, brightness, Wi-Fi, battery,
notifications, screenshots, calls, SMS, WhatsApp, YouTube search and more.

## 1. Setup
```bash
python -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
sudo apt install portaudio19-dev adb      # Linux extras
```
Windows: install platform-tools (adb) and, if PyAudio fails, `pip install pipwin && pipwin install pyaudio`.

## 2. Phone bridge
1. Settings -> About phone -> tap *Build number* 7x -> Developer options.
2. Enable *USB debugging*, plug in, approve the prompt.
3. `adb devices` should list `device`.
4. Wireless: `adb tcpip 5555` then `adb connect <phone-ip>:5555`.

## 3. Run
```bash
python axon.py                     # voice mode
python axon.py --text              # typing mode
python axon.py --say "instagram kholo"   # one command
python axon.py --voice am_onyx --brain gemini
```

## 4. Wake words
`hey axon`, `hi axon`, `hello axon`, `morning axon`, `ok axon`, `axon`, `utho axon`,
`jago axon`, `axon suno`. Say `so jao` / `sleep` to send it back to sleep.

## 5. Brains (speed vs credits)

| Mode | What runs | Speed | Cost |
|---|---|---|---|
| `local` (default first pass) | regex intent router in `Router` | instant, ~0 ms | free, offline |
| `gemini` | Gemini 2.5 Flash with phone tools | 1-3 s | Gemini free tier |
| `agent` | this Base44 agent as the brain | 3-15 s | app credits |

`AXON_BRAIN=auto` (default) sends every device command to the router first — no LLM is
called at all — and only falls back to a brain for open-ended questions.

```bash
export AXON_BRAIN=auto
export GEMINI_API_KEY=AIza...          # for the gemini brain
export AGENT_API_KEY=...               # for the agent brain
export AGENT_ID=<superagent app id>
```
**Important:** the `agent` brain spends app credits on every message and needs the internet.
When credits run out the agent brain stops answering (device commands keep working through the
router). Web search, files and memory live on the agent side, so those features need the agent
brain plus available credits.

## 6. Kokoro voices (free, offline)
Default `af_heart`. Male: `am_michael`, `am_onyx`, `am_adam`, `bm_george` (British), `bm_fable`.
Hindi text is routed to `lang_code='h'` with `hf_alpha`.

Lightweight install without PyTorch:
```bash
pip install kokoro-onnx soundfile
# put in ~/.axon/kokoro/ : kokoro-v1.0.onnx (~325 MB), voices-v1.0.bin (~28 MB)
# https://github.com/thewh1teagle/kokoro-onnx/releases/tag/model-files-v1.0
```

## 7. Supported commands (examples)
"Instagram kholo" · "YouTube pe lofi search karo" · "next song" · "volume up" ·
"screenshot lo" · "alarm 6:30" · "5 minute ka timer" · "DND on" · "wifi off" ·
"brightness 80" · "battery batao" · "notifications padho" · "apps batao" ·
"whatsapp kal milte hain" · "google pe gold rate search karo"

## 8. Troubleshooting
- `ADB_ERROR: adb not found` — install platform-tools, add to PATH.
- `device timeout` — re-plug, `adb kill-server && adb start-server`.
- No sound — install `pygame`; the script falls back to `aplay`/`afplay`/`start`.
- Mic not found — `python -m speech_recognition` lists devices; PyAudio must match Python.


---

# Exon Android app (APK)

Download the latest build from Releases:
`https://github.com/wjegsvdj-coder/axon-voice-agent/releases/latest`

Install, then:
1. Open Exon -> allow **microphone** and **notifications**.
2. **Enable accessibility service** (needed for home/back/scroll/screenshot).
3. **Allow system writes** (screen timeout, brightness).
4. **Allow DND control** (optional).
5. Tap **Start always-on listening** — say `Exon` then a command.
6. One-time PC command for deep settings:
   `adb shell pm grant com.assistant.exon android.permission.WRITE_SECURE_SETTINGS`

## What runs offline (no API key, no credits)
- Commands: apps, volume, mute, DND, brightness, flashlight, battery, alarm, timer,
  call, WhatsApp, YouTube/Google search, home/back/recents, scroll, screenshot,
  screen timeout, refresh rate, Wi-Fi/Bluetooth panels.
- **Memory**: say `yaad rakho <fact>` / `bhool jao <fact>` / `kya yaad hai`. Stored locally.
- **Content pack**: say `script banao <topic>` (also `hooks`, `titles`, `caption`,
  `shot list`) and get hook lines, titles, a beat-by-beat script skeleton,
  a scene/shot list and a caption with hashtags.

## Optional brain
In the app: **Brain settings** -> paste your own endpoint + key. Exon sends
`{"message": ..., "context": <memory>}` and expects `{"reply": "..."}`.
Without it, everything above still works; only open-ended conversation needs the brain.

## Notes
- Continuous listening is battery heavy; Android may throttle background mic use.
  The service uses a partial wakelock and restarts with backoff on errors.
- On-device Kokoro TTS is not bundled (model is ~325 MB + native runtime);
  the app uses the system TTS for instant offline speech. The Python build uses Kokoro.

## Voice (TTS)

Axon speaks with two engines and never goes mute:

| Engine | How | Notes |
|---|---|---|
| Gemini TTS | `AXON_TTS=gemini` | natural Hindi, no local model, needs `GEMINI_API_KEY` with quota |
| Kokoro (local) | `AXON_TTS=kokoro` | free, offline, `af_heart` English / `hf_alpha` Hindi |

Default is `AXON_TTS=auto`: Gemini first, automatic fallback to Kokoro on a missing key or a 429 quota error.

```bash
export GEMINI_API_KEY=...          # or AXON_GEMINI_KEY
export AXON_TTS=gemini             # auto | gemini | kokoro
export AXON_GEMINI_VOICE=Aoede     # Aoede, Kore, Leda, Zephyr, Puck, Charon, Fenrir
python axon.py --tts gemini
python tts_gemini.py "रात दो बजे किसी ने मेरा नाम पुकारा।" Aoede   # one-off wav
```

The provider talks REST directly (`v1beta/models/gemini-omni-flash-preview:generateContent`)
because the `google-genai` SDK currently sends `speechConfig` to an endpoint that rejects it.
Audio is cached in `~/.axon/tts_cache` so repeated lines cost nothing.

## Listening (STT) and app size

Exon used to listen with the Android recogniser in English only, once per wake word.
It now has three listening engines and the engine is a setting, not a rebuild:

| Engine | How to turn on | Cost | Best for |
|---|---|---|---|
| `system` | default | free | quick commands, English or Hindi |
| `advanced` | `stt_engine=advanced` | free | continuous listening, auto language switch hi-IN <-> en-IN, partial text |
| `cloud` | `stt_engine=cloud` + `gemini_api_key` | Gemini quota | clean Hindi transcripts, names, numbers, works without Google speech service |

Set them on the device:
```kotlin
prefs.edit().putString("stt_engine", "advanced").apply()   // system | advanced | cloud
prefs.edit().putString("stt_lang", "hi-IN").apply()
```

### Why the APK is 4-5 MB, and what a "real program" size means

The slim build carries no models: it is Kotlin code plus AndroidX, so it is small because
it borrows the phone's speech service and the cloud for the heavy work. A 100-150 MB app is
not automatically better; that size is the price of putting models on the phone:

| Build | Size | What is inside |
|---|---|---|
| `slim` | ~5 MB | no models, STT via system or Gemini |
| `full` | ~60-90 MB | on-device Hindi STT model in `android/app/src/full/assets/`, works offline |

```bash
gradle assembleSlimDebug     # out: app-slim-debug.apk
gradle assembleFullDebug     # out: app-full-debug.apk (needs the model file)
```

The `full` model is not committed (git is for code, not 80 MB binaries). Drop a sherpa-onnx
or Vosk Hindi model into `android/app/src/full/assets/` before building that flavour, or use
`slim` and the cloud engine, which gives better Hindi accuracy than any small on-device model.
