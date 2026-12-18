/*
 * Jembatan antara bytecode game dan lapisan Android.
 *
 * prepare.py mengalihkan dua panggilan di kelas game "e" ke sini:
 *   - e.y()      (satu frame balapan)  -> SfxHook.onRaceFrame()
 *   - d.a(II)V   (putar track MIDI)    -> SfxHook.onGameSound(int, int)
 * Keduanya lalu memanggil method aslinya lewat reflection, jadi perilaku game
 * tidak berubah. Hook ini hanya mengabarkan "sedang balapan" dan id suara ke
 * EngineSound/LandscapeControls.
 */
package javax.microedition.shell;

import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

public final class SfxHook {
    private static final String TAG = "AsphaltHook";

    private static Method origSound;
    private static Method origFrame;
    private static Field playerField;
    private static boolean playerSearched;
    private static long lastDump;

    private SfxHook() {
    }

    /** dipanggil game sebagai pengganti d.a(int, int). */
    public static void onGameSound(int id, int loop) {
        Log.d(TAG, "SOUND id=" + id + " loop=" + loop);
        try {
            EngineSound.onGameSound(id);
        } catch (Throwable t) {
            Log.w(TAG, "EngineSound.onGameSound", t);
        }
        try {
            if (origSound == null) {
                Method m = Class.forName("d").getDeclaredMethod("a", int.class, int.class);
                m.setAccessible(true);
                origSound = m;
            }
            origSound.invoke(null, Integer.valueOf(id), Integer.valueOf(loop));
        } catch (InvocationTargetException e) {
            sneaky(e.getCause());
        } catch (Exception e) {
            Log.e(TAG, "d.a(II) gagal", e);
        }
    }

    /** dipanggil game sebagai pengganti e.y() (satu frame balapan). */
    public static void onRaceFrame() {
        try {
            EngineSound.onFrame();
            long now = SystemClock.uptimeMillis();
            if (now - lastDump > 500) {
                lastDump = now;
                dumpPlayer();
            }
        } catch (Throwable t) {
            Log.w(TAG, "onRaceFrame", t);
        }
        try {
            if (origFrame == null) {
                Method m = Class.forName("e").getDeclaredMethod("y");
                m.setAccessible(true);
                origFrame = m;
            }
            origFrame.invoke(null);
        } catch (InvocationTargetException e) {
            sneaky(e.getCause());
        } catch (Exception e) {
            Log.e(TAG, "e.y() gagal", e);
        }
    }

    // Diagnostik: cetak semua field angka milik objek mobil pemain, supaya
    // variabel kecepatan asli bisa dikenali dari log (naik saat ngebut / nitro).
    private static void dumpPlayer() {
        try {
            Class<?> ec = Class.forName("e");
            if (!playerSearched) {
                playerSearched = true;
                for (Field f : ec.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) && f.getType().getName().equals("a")) {
                        f.setAccessible(true);
                        playerField = f;
                        break;
                    }
                }
            }
            if (playerField == null) {
                return;
            }
            Object p = playerField.get(null);
            if (p == null) {
                return;
            }
            StringBuilder sb = new StringBuilder("PLAYER");
            Field[] fs = p.getClass().getDeclaredFields();
            for (int i = 0; i < fs.length; i++) {
                Field f = fs[i];
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> t = f.getType();
                if (t == int.class || t == short.class || t == byte.class || t == long.class) {
                    f.setAccessible(true);
                    sb.append(' ').append(i).append(f.getName()).append('=').append(f.get(p));
                }
            }
            Log.d(TAG, sb.toString());
        } catch (Throwable t) {
            Log.w(TAG, "dumpPlayer", t);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void sneaky(Throwable t) throws T {
        throw (T) t;
    }
}
