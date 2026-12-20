/*
 * Suara mesin + perpindahan gigi untuk Asphalt Urban GT2.
 *
 * Game aslinya tidak punya suara mesin (SFX.pak kosong). Kelas ini memutar loop
 * mesin lewat SoundPool, nadanya naik mengikuti "kecepatan" lalu turun sebentar
 * tiap pindah gigi (disertai bunyi shift). Saat ini kecepatan masih MODEL waktu
 * (naik sejak balapan mulai, nitro menambah), karena variabel kecepatan asli di
 * dalam game belum ditemukan. SfxHook mencatat semua field angka mobil pemain ke
 * logcat (tag AsphaltHook) untuk menemukannya; setelah ketemu, ganti
 * modelSpeed() dengan nilai asli.
 *
 * File suara: assets/sfx/engine_car.wav, engine_bike.wav, shift.wav, nitro.wav
 */
package javax.microedition.shell;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

public final class EngineSound {
    private static final String TAG = "AsphaltEngine";
    private static final long FRAME_TIMEOUT_MS = 400;
    private static final long TICK_MS = 50;
    // batas kecepatan (0..1) tiap gigi
    private static final float[] GEAR_TOP = {0.20f, 0.38f, 0.55f, 0.72f, 1.01f};

    private static SoundPool pool;
    private static int idEngine;
    private static int idShift;
    private static int idNitro;
    private static int idCrash;
    private static int idHit;
    private static int idSkid;
    private static int idFinish;
    private static boolean loaded;
    private static int stream;

    private static volatile long lastFrame;
    private static volatile boolean racing;
    private static volatile boolean nitroHeld;
    private static boolean started;

    private static float speed;
    // kecepatan asli dari posisi lintasan (diperhalus), dinormalkan terhadap puncak yang pernah terlihat
    private static long lastPos = Long.MIN_VALUE;
    private static float vSmooth;
    private static float vRef;
    private static boolean posValid;
    private static long posChangedAt;
    private static float[] hist = new float[8];   // riwayat kecepatan ternormalisasi (~400 ms)
    private static long lastCrash;
    private static long lastHit;
    private static long lastSkid;
    private static int prevState = -1;
    private static int gear;
    private static long dipUntil;
    private static long raceStart;
    private static long lastTick;

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            tick();
            HANDLER.postDelayed(this, TICK_MS);
        }
    };

    private EngineSound() {
    }

    private static java.lang.reflect.Field modeField;
    private static boolean modeSearched;

    /**
     * Flag suara milik game (field statis int "j" di kelas e; ada juga field boolean "j",
     * jadi dipilih berdasarkan tipe). Diatur dari menu Options / menu jeda:
     * 0 = OFF, 1 = MUSIC, 2 = MUSIC+SFX, 3 = ALL+CAR (musik + sfx + suara kendaraan).
     */
    public static int soundMode() {
        try {
            if (!modeSearched) {
                modeSearched = true;
                for (java.lang.reflect.Field f : Class.forName("e").getDeclaredFields()) {
                    if (f.getName().equals("j") && f.getType() == int.class
                            && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        f.setAccessible(true);
                        modeField = f;
                        break;
                    }
                }
                Log.d(TAG, "field mode suara: " + modeField);
            }
            if (modeField != null) {
                return modeField.getInt(null);
            }
        } catch (Throwable t) {
            Log.w(TAG, "soundMode", t);
        }
        return 2;
    }

    private static java.lang.reflect.Field stateField;
    private static boolean stateSearched;
    /** state game saat balapan (e.bQ == 46); 47 = menu jeda, 45 = hitung mundur. */
    private static final int STATE_RACE = 46;

    /** nilai state game (field statis int "bQ" di kelas e), atau -1 bila tidak ketemu. */
    public static int gameState() {
        try {
            if (!stateSearched) {
                stateSearched = true;
                for (java.lang.reflect.Field f : Class.forName("e").getDeclaredFields()) {
                    if (f.getName().equals("bQ") && f.getType() == int.class
                            && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        f.setAccessible(true);
                        stateField = f;
                        break;
                    }
                }
                Log.d(TAG, "field state game: " + stateField);
            }
            if (stateField != null) {
                return stateField.getInt(null);
            }
        } catch (Throwable t) {
            Log.w(TAG, "gameState", t);
        }
        return -1;
    }

    private static java.lang.reflect.Field cursorField;
    private static boolean cursorSearched;

    /** indeks baris yang disorot game di menu (field statis int "f" di kelas e), atau -1. */
    public static int cursor() {
        try {
            if (!cursorSearched) {
                cursorSearched = true;
                for (java.lang.reflect.Field f : Class.forName("e").getDeclaredFields()) {
                    if (f.getName().equals("f") && f.getType() == int.class
                            && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        f.setAccessible(true);
                        cursorField = f;
                        break;
                    }
                }
            }
            if (cursorField != null) {
                return cursorField.getInt(null);
            }
        } catch (Throwable t) {
            Log.w(TAG, "cursor", t);
        }
        return -1;
    }

    private static java.lang.reflect.Field carField;
    private static java.lang.reflect.Field posField;
    private static boolean posSearched;

    /** posisi lintasan mobil/motor pemain (e.aL -> a.l), atau Long.MIN_VALUE bila tak ada. */
    private static long readPos() {
        try {
            if (!posSearched) {
                posSearched = true;
                Class<?> ec = Class.forName("e");
                for (java.lang.reflect.Field f : ec.getDeclaredFields()) {
                    if (f.getName().equals("aL") && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        f.setAccessible(true);
                        carField = f;
                        break;
                    }
                }
                if (carField != null) {
                    for (java.lang.reflect.Field f : carField.getType().getDeclaredFields()) {
                        if (f.getName().equals("l") && f.getType() == int.class) {
                            f.setAccessible(true);
                            posField = f;
                            break;
                        }
                    }
                }
                Log.d(TAG, "posisi pemain: " + carField + " / " + posField);
            }
            if (carField != null && posField != null) {
                Object car = carField.get(null);
                if (car != null) {
                    return posField.getInt(car);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "readPos", t);
        }
        return Long.MIN_VALUE;
    }

    /** sfx tambahan (nitro): MUSIC+SFX ke atas. */
    private static boolean sfxOn() {
        return soundMode() >= 2;
    }

    /** suara kendaraan (mesin + pindah gigi, masih prototype): hanya ALL+CAR. */
    private static boolean engineOn() {
        return soundMode() >= 3;
    }

    public static void init(Context ctx) {
        if (started) {
            return;
        }
        started = true;
        try {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
            pool = new SoundPool.Builder().setMaxStreams(6).setAudioAttributes(attrs).build();
            idEngine = load(ctx, "sfx/engine_car.wav");
            idShift = load(ctx, "sfx/shift.wav");
            idNitro = load(ctx, "sfx/nitro.wav");
            idCrash = load(ctx, "sfx/crash.wav");
            idHit = load(ctx, "sfx/hit.wav");
            idSkid = load(ctx, "sfx/skid.wav");
            idFinish = load(ctx, "sfx/finish.wav");
            loaded = true;
        } catch (Throwable t) {
            Log.e(TAG, "init gagal", t);
        }
        HANDLER.postDelayed(TICK, TICK_MS);
    }

    private static int load(Context ctx, String path) {
        try (AssetFileDescriptor fd = ctx.getAssets().openFd(path)) {
            return pool.load(fd, 1);
        } catch (Exception e) {
            Log.e(TAG, "tidak bisa memuat " + path, e);
            return 0;
        }
    }

    /** dari game thread, sekali per frame balapan. */
    public static void onFrame() {
        lastFrame = SystemClock.uptimeMillis();
    }

    /** id track MIDI yang diminta game (untuk pemetaan kejadian nanti). */
    public static void onGameSound(int id) {
        // belum dipetakan; SfxHook mencatatnya di logcat.
    }

    public static boolean isRacing() {
        return racing;
    }

    /** dari tombol NITRO. */
    public static void setNitro(boolean down) {
        if (down && !nitroHeld && racing && loaded && idNitro != 0 && sfxOn()) {
            pool.play(idNitro, 0.8f, 0.8f, 2, 0, 1f);
        }
        nitroHeld = down;
    }

    public static void pause() {
        stopEngine();
        racing = false;
    }

    private static void tick() {
        long now = SystemClock.uptimeMillis();
        int st = gameState();   // e.y() juga dipanggil saat jeda (state 47), jadi cek state juga
        // balapan = frame gambar jalan masih berjalan DAN bukan menu jeda (47) / dialog jeda (48).
        // Nilai state selama balapan bisa 45 atau 46 (hitung mundur / jalan), jadi tidak dipatok.
        boolean r = now - lastFrame < FRAME_TIMEOUT_MS && st != 47 && st != 48;
        if (r != racing) {
            racing = r;
            Log.d(TAG, "racing=" + r);
            if (!r && now - raceStart > 3000 && st != 47 && st != 48 && st >= 0) {
                if (loaded && sfxOn() && idFinish != 0) {
                    pool.play(idFinish, 0.8f, 0.8f, 3, 0, 1f);
                }
                if (loaded && engineOn() && idSkid != 0) {
                    pool.play(idSkid, 0.9f, 0.9f, 3, 0, 1f);   // mengerem di garis finish
                }
            }
            if (r) {
                speed = 0f;
                gear = 0;
                raceStart = now;
                lastPos = Long.MIN_VALUE;
                vSmooth = 0f;
                posValid = false;
                posChangedAt = now;
                java.util.Arrays.fill(hist, 0f);
                startEngine();
            } else {
                stopEngine();
            }
        }
        prevState = st;
        if (stream != 0 && !engineOn()) {
            stopEngine();   // mode diturunkan dari menu jeda saat balapan
        }
        if (racing && stream == 0 && loaded) {
            startEngine();  // SoundPool.load asinkron: play() gagal (0) sampai sampel siap, coba lagi
        }
        if (!racing || stream == 0 || !loaded) {
            lastTick = now;
            return;
        }
        float dt = Math.min(0.2f, (now - lastTick) / 1000f);
        lastTick = now;

        boolean real = updateRealSpeed(now, dt);
        if (real) {
            speed = Math.max(0f, Math.min(1f, vRefNorm()));
            detectEvents(now);
        } else {
            speed = modelSpeed(speed, dt);
        }
        int g = 0;
        while (g < GEAR_TOP.length - 1 && speed >= GEAR_TOP[g]) {
            g++;
        }
        if (g > gear) {
            if (idShift != 0) {
                pool.play(idShift, 0.7f, 0.7f, 2, 0, 1f);
            }
            dipUntil = now + 260;
        }
        gear = g;
        float lo = g == 0 ? 0f : GEAR_TOP[g - 1];
        float frac = (speed - lo) / (GEAR_TOP[g] - lo);
        frac = Math.max(0f, Math.min(1f, frac));
        if (now < dipUntil) {
            frac *= 0.45f;
        }
        float rate = 0.62f + 0.95f * frac + 0.08f * g;
        rate = Math.max(0.5f, Math.min(2f, rate));
        float vol = 0.30f + 0.40f * speed;
        pool.setRate(stream, rate);
        pool.setVolume(stream, vol, vol);
    }

    /** perbarui kecepatan asli dari posisi lintasan. true bila datanya dapat dipercaya. */
    private static boolean updateRealSpeed(long now, float dt) {
        long pos = readPos();
        if (pos == Long.MIN_VALUE) {
            return false;
        }
        if (lastPos != Long.MIN_VALUE && dt > 0f) {
            long dp = pos - lastPos;
            if (dp < 0 || dp > 200000) {
                dp = 0;                   // putaran lintasan / lompatan: abaikan
            }
            if (dp != 0) {
                posChangedAt = now;
                posValid = true;
            }
            float v = dp / dt;
            vSmooth += (v - vSmooth) * 0.35f;
            if (vSmooth > vRef) {
                vRef = vSmooth;
            }
        }
        lastPos = pos;
        // posisi tidak pernah bergerak selama 5 detik balapan: anggap tidak bisa dipakai
        if (!posValid && now - posChangedAt > 5000) {
            return false;
        }
        return posValid;
    }

    private static float vRefNorm() {
        return vRef > 0f ? vSmooth / vRef : 0f;
    }

    /** rem, senggolan, dan tabrakan dari penurunan kecepatan mendadak. */
    private static void detectEvents(long now) {
        float cur = speed;
        float past = hist[hist.length - 1];
        System.arraycopy(hist, 0, hist, 1, hist.length - 1);   // geser riwayat
        hist[0] = cur;
        float drop = past - cur;                                // selama ~400 ms
        if (!loaded) {
            return;
        }
        if (drop > 0.30f && past > 0.35f && now - lastCrash > 1200) {
            lastCrash = now;
            lastHit = now;
            if (sfxOn() && idCrash != 0) {
                pool.play(idCrash, 1f, 1f, 3, 0, 1f);
            }
            if (engineOn() && idSkid != 0) {
                pool.play(idSkid, 0.7f, 0.7f, 2, 0, 1f);
            }
            dipUntil = now + 500;
        } else if (drop > 0.12f && past > 0.25f && now - lastHit > 700) {
            lastHit = now;
            if (sfxOn() && idHit != 0) {
                pool.play(idHit, 0.9f, 0.9f, 3, 0, 1f);
            }
        } else if (drop > 0.10f && cur > 0.15f && !nitroHeld && now - lastSkid > 1800 && now - lastHit > 900) {
            lastSkid = now;
            if (engineOn() && idSkid != 0) {
                pool.play(idSkid, 0.6f + 0.4f * Math.min(1f, drop * 3f), 0.6f, 2, 0, 1f);   // mengerem
            }
        }
    }

    // Pengganti sementara kecepatan asli: naik perlahan, nitro mempercepat.
    private static float modelSpeed(float s, float dt) {
        float target = nitroHeld ? 1.0f : 0.80f;
        float k = 1f - (float) Math.exp(-dt / (nitroHeld ? 1.2f : 3.5f));
        return s + (target - s) * k;
    }

    private static void startEngine() {
        if (!loaded || idEngine == 0 || stream != 0 || !engineOn()) {
            return;
        }
        stream = pool.play(idEngine, 0.3f, 0.3f, 1, -1, 0.7f);
    }

    private static void stopEngine() {
        if (stream != 0 && pool != null) {
            pool.stop(stream);
        }
        stream = 0;
    }
}
