"""Recorded sentences for the voice tests: espeak-ng -> 24 kHz PCM16 mono with a little silence around it."""
import audioop, subprocess, wave

def make(voice, text, out):
    subprocess.run(["espeak-ng", "-v", voice, "-s", "140", "-w", "/tmp/x.wav", text], check=True)
    w = wave.open("/tmp/x.wav"); pcm = w.readframes(w.getnframes()); rate = w.getframerate(); ch = w.getnchannels()
    if ch == 2: pcm = audioop.tomono(pcm, 2, 0.5, 0.5)
    pcm, _ = audioop.ratecv(pcm, 2, 1, rate, 24000, None)
    pcm = audioop.mul(pcm, 2, 2.5)
    pad = b"\x00\x00" * 12000
    open(out, "wb").write(pad + pcm + pad + pad)
    print("wrote", out, len(pcm) // 48, "ms of speech")

make("en-us", "Open the calculator and work out eight times seven", "/tmp/voice_en.pcm")
make("hi", "कैलकुलेटर खोलो और छह गुणा सात निकालो", "/tmp/voice_hi.pcm")
