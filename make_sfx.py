#!/usr/bin/env python3
"""Bikin efek suara mesin/shift/nitro secara sintesis (original, bebas lisensi).

Hasil: sfx/engine_car.wav, sfx/engine_bike.wav, sfx/shift.wav, sfx/nitro.wav
Semua dibuat dari nol oleh skrip ini, jadi tidak ada hak cipta pihak lain.
Ganti file di folder sfx/ dengan rekaman asli (nama sama) kalau mau suara lebih nyata.
"""
import os
import sys
import wave

import numpy as np

SR = 22050
OUT = sys.argv[1] if len(sys.argv) > 1 else "sfx"
rng = np.random.default_rng(7)


def save(name, x):
    x = np.clip(x, -1, 1)
    pcm = (x * 32000).astype("<i2")
    with wave.open(os.path.join(OUT, name), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm.tobytes())


def periodic_noise(n, lo, hi):
    """noise pita-frekuensi yang periodik (ujung = awal) supaya loop mulus."""
    spec = np.fft.rfft(rng.standard_normal(n))
    f = np.fft.rfftfreq(n, 1.0 / SR)
    spec[(f < lo) | (f > hi)] = 0
    y = np.fft.irfft(spec, n)
    return y / (np.max(np.abs(y)) + 1e-9)


def engine(name, f0, dur, harmonics, noise_amt, jitter, cutoff):
    n = int(SR * dur)
    cycles = int(round(f0 * dur))          # jumlah siklus bulat -> loop mulus
    t = np.arange(n) / n * cycles           # fase dalam siklus
    sig = np.zeros(n)
    for k in range(1, harmonics + 1):
        amp = 1.0 / (k ** 1.15)
        # sedikit modulasi per-siklus agar tidak terlalu "mesin elektronik"
        mod = 1.0 + jitter * np.sin(2 * np.pi * (t / cycles) * (3 + k) + k)
        sig += amp * mod * np.sin(2 * np.pi * k * t + 0.6 * k * np.sin(2 * np.pi * t))
    # denyut pembakaran: amplitudo naik-turun tiap siklus
    pulse = 0.65 + 0.35 * np.maximum(0, np.cos(2 * np.pi * t)) ** 2
    sig *= pulse
    sig = sig / np.max(np.abs(sig))
    # desis/gemuruh
    sig += noise_amt * periodic_noise(n, 80, cutoff)
    # low-pass halus (di domain frekuensi, periodik)
    spec = np.fft.rfft(sig)
    f = np.fft.rfftfreq(n, 1.0 / SR)
    spec *= 1.0 / (1.0 + (f / cutoff) ** 2)
    sig = np.fft.irfft(spec, n)
    sig = np.tanh(1.8 * sig / np.max(np.abs(sig)))   # sedikit distorsi hangat
    save(name, 0.85 * sig / np.max(np.abs(sig)))


def shift():
    n = int(SR * 0.28)
    t = np.arange(n) / SR
    thud = np.sin(2 * np.pi * (70 - 25 * t) * t) * np.exp(-t * 28)
    click = periodic_noise(n, 1500, 7000) * np.exp(-t * 90)
    whoosh = periodic_noise(n, 400, 2500) * np.exp(-((t - 0.05) ** 2) / 0.0012) * 0.35
    x = 0.9 * thud + 0.6 * click + whoosh
    save("shift.wav", 0.9 * x / np.max(np.abs(x)))


def nitro():
    n = int(SR * 1.1)
    t = np.arange(n) / SR
    hiss = periodic_noise(n, 1200, 9000)
    env = np.minimum(1, t / 0.06) * np.exp(-t * 2.4)
    sweep = np.sin(2 * np.pi * (300 + 900 * t) * t) * 0.25
    x = (hiss * 0.9 + sweep) * env
    save("nitro.wav", 0.9 * x / np.max(np.abs(x)))


os.makedirs(OUT, exist_ok=True)
engine("engine_car.wav", f0=40, dur=2.0, harmonics=14, noise_amt=0.30, jitter=0.12, cutoff=2600)
engine("engine_bike.wav", f0=70, dur=2.0, harmonics=22, noise_amt=0.22, jitter=0.18, cutoff=4200)
shift()
nitro()
print("OK:", sorted(os.listdir(OUT)))
