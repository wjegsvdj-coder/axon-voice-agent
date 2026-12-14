#!/usr/bin/env python3
"""
Gemini TTS provider for AXON.

Why this exists: Kokoro is local and free but sounds flat in Hindi. Gemini TTS
(gemini-omni-flash-preview) speaks Hindi natively, follows voice direction, and
needs no local model download.

API shape (verified against generativelanguage v1beta):
    POST /v1beta/models/{model}:generateContent
    {"contents":[{"parts":[{"text": ...}]}],
     "generationConfig":{"responseModalities":["AUDIO"],
       "speechConfig":{"voiceConfig":{"prebuiltVoiceConfig":{"voiceName":"Aoede"}}}}}
Response: candidates[0].content.parts[0].inlineData.{mimeType,data(base64)}

The google-genai SDK currently sends speechConfig to an endpoint that rejects it
for these models, so this provider talks REST directly and stays dependency free.
"""
import os, io, json, base64, hashlib, subprocess, tempfile, wave, urllib.request, urllib.error

DEFAULT_MODEL = os.getenv("AXON_GEMINI_TTS_MODEL", "gemini-omni-flash-preview")
DEFAULT_VOICE = os.getenv("AXON_GEMINI_VOICE", "Aoede")
API_ROOT = "https://generativelanguage.googleapis.com/v1beta"
CACHE_DIR = os.path.join(os.path.expanduser("~"), ".axon", "tts_cache")

VOICES = ("Aoede", "Kore", "Leda", "Zephyr", "Puck", "Charon", "Fenrir")


class QuotaError(RuntimeError):
    """Raised when the Gemini key has no TTS quota left (429). Caller should fall back."""


class GeminiTTS:
    KEY_ENVS = ("AXON_GEMINI_KEY", "GEMINI_API_KEY_2", "GEMINI_API_KEY")

    def __init__(self, api_key=None, model=DEFAULT_MODEL, voice=DEFAULT_VOICE, style=None):
        keys = [api_key] if api_key else [os.getenv(k) for k in self.KEY_ENVS]
        self.keys = [k for k in dict.fromkeys(keys) if k]
        self.key = self.keys[0] if self.keys else None
        self.model, self.voice, self.style = model, voice, style
        os.makedirs(CACHE_DIR, exist_ok=True)

    # ---------------------------------------------------------------- helpers
    def available(self):
        return bool(self.keys)

    def _prompt(self, text):
        style = self.style or ("calm, low, intimate, unhurried, natural Hindi pronunciation, "
                               "slight tension; do not add or translate any words")
        return (f"Read this text aloud. Voice direction: {style}. "
                f"Speak only the text, nothing else.\n\n{text}")

    def _cache_path(self, text):
        h = hashlib.sha1(f"{self.model}|{self.voice}|{self.style}|{text}".encode()).hexdigest()[:16]
        return os.path.join(CACHE_DIR, f"g_{h}.wav")

    @staticmethod
    def _pcm_to_wav(pcm, out, rate=24000):
        with wave.open(out, "wb") as wf:
            wf.setnchannels(1)
            wf.setsampwidth(2)
            wf.setframerate(rate)
            wf.writeframes(pcm)
        return out

    @staticmethod
    def _transcode(raw, out):
        src = out + ".src"
        with open(src, "wb") as f:
            f.write(raw)
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", src,
                        "-ar", "24000", "-ac", "1", out], check=True)
        os.remove(src)
        return out

    # ---------------------------------------------------------------- main API
    def synth(self, text, voice=None, out=None):
        """Return a wav path for `text`. Raises QuotaError on 429, RuntimeError otherwise."""
        text = (text or "").strip()
        if not text:
            raise RuntimeError("empty text")
        if not self.keys:
            raise RuntimeError("no Gemini API key set (AXON_GEMINI_KEY / GEMINI_API_KEY_2 / GEMINI_API_KEY)")

        cached = self._cache_path(text)
        if os.path.exists(cached):
            return cached

        body = {
            "contents": [{"parts": [{"text": self._prompt(text)}]}],
            "generationConfig": {
                "responseModalities": ["AUDIO"],
                "speechConfig": {"voiceConfig": {"prebuiltVoiceConfig": {
                    "voiceName": voice or self.voice}}},
            },
        }
        payload, last_quota, last_err = None, None, None
        for key in self.keys:
            url = f"{API_ROOT}/models/{self.model}:generateContent?key={key}"
            req = urllib.request.Request(url, data=json.dumps(body).encode(),
                                         headers={"Content-Type": "application/json"})
            try:
                with urllib.request.urlopen(req, timeout=120) as r:
                    payload = json.loads(r.read())
                self.key = key          # remember the key that worked
                break
            except urllib.error.HTTPError as e:
                raw = e.read().decode(errors="replace")
                try:
                    msg = json.loads(raw)["error"]["message"]
                except Exception:
                    msg = raw[:200]
                if e.code == 429:
                    last_quota = msg
                    continue            # try the next key
                if e.code in (400, 403) and "API key" in msg:
                    last_err = f"gemini tts {e.code}: {msg}"
                    continue            # invalid key, try the next one
                raise RuntimeError(f"gemini tts {e.code}: {msg}") from None
            except Exception as e:
                raise RuntimeError(f"gemini tts network: {e}") from None

        if payload is None:
            if last_quota:
                raise QuotaError(last_quota)
            raise RuntimeError(last_err or "gemini tts: no usable API key")

        try:
            part = payload["candidates"][0]["content"]["parts"][0]
        except (KeyError, IndexError):
            raise RuntimeError("gemini tts: no audio part in response") from None

        inline = part.get("inlineData") or part.get("inline_data") or {}
        data, mime = inline.get("data"), (inline.get("mimeType") or inline.get("mime_type") or "")
        if not data:
            raise RuntimeError("gemini tts: response had no audio bytes")

        raw = base64.b64decode(data)
        target = out or cached
        if "L16" in mime or "pcm" in mime.lower():
            rate = 24000
            for tok in mime.split(";"):
                tok = tok.strip()
                if tok.startswith("rate="):
                    try:
                        rate = int(tok.split("=", 1)[1])
                    except ValueError:
                        pass
            return self._pcm_to_wav(raw, target, rate)
        return self._transcode(raw, target)


if __name__ == "__main__":
    import sys
    t = GeminiTTS(voice=(sys.argv[2] if len(sys.argv) > 2 else DEFAULT_VOICE))
    text = sys.argv[1] if len(sys.argv) > 1 else "रात दो बजे किसी ने मेरा नाम पुकारा।"
    try:
        p = t.synth(text)
        print("wrote", p, os.path.getsize(p), "bytes")
    except QuotaError as e:
        print("QUOTA:", str(e)[:160])
        sys.exit(2)
