#!/usr/bin/env python3
"""Membuat efek suara tambahan (sintetis, bebas hak cipta) untuk Asphalt Urban GT2 port:
crash.wav (tabrakan keras), hit.wav (senggolan), skid.wav (rem / ban berdecit),
finish.wav (lonceng garis finish). Format sama dengan sfx lain: mono 16-bit 22050 Hz.

Pakai:  python3 make_sfx_extra.py [folder_keluaran]   (default: folder skrip ini)
"""
import os
import sys
import wave
import numpy as np

RATE = 22050
OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.dirname(os.path.abspath(__file__))
rng = np.random.default_rng(7)


def t_axis(dur):
    return np.arange(int(RATE * dur)) / RATE


def lowpass(x, k):
    """penapis rata-rata bergerak sederhana (k sampel)."""
    if k <= 1:
        return x
    return np.convolve(x, np.ones(k) / k, mode="same")


def save(name, x):
    x = np.asarray(x, dtype=np.float64)
    x = x / (np.max(np.abs(x)) + 1e-9) * 0.9
    fade = int(RATE * 0.01)
    x[:fade] *= np.linspace(0, 1, fade)
    x[-fade:] *= np.linspace(1, 0, fade)
    pcm = (x * 32767).astype("<i2")
    with wave.open(os.path.join(OUT, name), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(pcm.tobytes())
    print("dibuat", name, "%.2f dtk" % (len(x) / RATE))


def crash():
    t = t_axis(1.0)
    noise = rng.standard_normal(len(t))
    crunch = lowpass(noise, 3) * np.exp(-t * 7.0)                 # remuk logam
    thud = np.sin(2 * np.pi * (70 - 25 * t) * t) * np.exp(-t * 9.0) * 1.6   # dentuman bodi
    glass = lowpass(noise, 1) * np.exp(-t * 18.0) * (t > 0.03) * 0.25         # pecahan kecil
    tail = lowpass(noise, 40) * np.exp(-t * 3.0) * 0.5            # gemuruh
    save("crash.wav", crunch + thud + glass + tail)


def hit():
    t = t_axis(0.35)
    noise = rng.standard_normal(len(t))
    thump = np.sin(2 * np.pi * (140 - 200 * t) * t) * np.exp(-t * 16.0) * 1.4
    click = lowpass(noise, 4) * np.exp(-t * 40.0)
    save("hit.wav", thump + click * 0.8)


def skid():
    t = t_axis(1.2)
    noise = rng.standard_normal(len(t))
    # decit ban: pita sempit derau + nada tinggi bergetar yang turun perlahan
    band = lowpass(noise, 2) - lowpass(noise, 9)
    freq = 1250 - 380 * t + 55 * np.sin(2 * np.pi * 9 * t)
    tone = np.sin(2 * np.pi * np.cumsum(freq) / RATE) * 0.55
    env = np.minimum(1.0, t / 0.08) * np.exp(-np.maximum(0, t - 0.5) * 2.4)
    save("skid.wav", (band * 1.2 + tone) * env)


def finish():
    t = t_axis(1.1)
    out = np.zeros(len(t))
    for start, f in ((0.0, 784.0), (0.14, 988.0), (0.28, 1319.0)):
        m = t >= start
        tt = t[m] - start
        out[m] += (np.sin(2 * np.pi * f * tt) + 0.35 * np.sin(2 * np.pi * 2 * f * tt)) * np.exp(-tt * 3.2)
    save("finish.wav", out)


if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    crash()
    hit()
    skid()
    finish()
