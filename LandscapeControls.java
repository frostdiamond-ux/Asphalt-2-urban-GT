/*
 * Kontrol sentuh landscape untuk Asphalt Urban GT2 (J2ME-Loader flavor "midlet").
 *
 * Dua mode, otomatis (dari state game e.bQ lewat EngineSound.isRacing()):
 *  - MENU (termasuk menu jeda): layar bersih tanpa tombol.
 *        ketuk 1x pada sebuah baris = sorot baris itu (kursor pindah ke sana)
 *        ketuk lagi baris yang sama = masuk / pilih (baris nilai: ubah nilai)
 *        geser (lepas jari) = atas/bawah pindah, kiri/kanan ubah nilai
 *        ketuk label SELECT (kanan-bawah game) = soft key kanan, BACK (kiri-bawah) = soft key kiri
 *  - BALAPAN: tombol besar: kemudi, nitro, drift, MENU/BACK kecil di pojok.
 *
 * FILL_SCREEN diisi prepare.py: true = game diregangkan memenuhi layar,
 * false = game proporsional 3:4 di tengah dan tombol berada di ruang kosong kiri/kanan.
 *
 * Kode tombol game: 4/6 kemudi, 7/9 drift, 5 nitro. Ubah di KEYS bila perlu.
 */
package javax.microedition.shell;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Build;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;

import java.util.Arrays;

public final class LandscapeControls extends View {

    /** diisi oleh prepare.py (--fill). */
    private static final boolean FILL_SCREEN = true;

    // ---- tombol balapan ---------------------------------------------------
    private static final int STEER_L = 0;
    private static final int STEER_R = 1;
    private static final int NITRO = 2;
    private static final int DRIFT_L = 3;
    private static final int DRIFT_R = 4;
    private static final int SOFT_L = 5;
    private static final int SOFT_R = 6;
    private static final int COUNT = 7;

    private static final int[] KEYS = {
            KeyEvent.KEYCODE_4,            // STEER_L
            KeyEvent.KEYCODE_6,            // STEER_R
            KeyEvent.KEYCODE_5,            // NITRO
            KeyEvent.KEYCODE_7,            // DRIFT_L
            KeyEvent.KEYCODE_9,            // DRIFT_R
            KeyEvent.KEYCODE_SOFT_LEFT,    // SOFT_L
            KeyEvent.KEYCODE_SOFT_RIGHT    // SOFT_R
    };
    private static final int[] ARROW = {0, 1, -1, -1, -1, -1, -1};
    private static final String[] LABEL = {"", "", "NITRO", "DRIFT", "DRIFT", "MENU", "BACK"};
    private static final String[] SUBLABEL = {"", "", "", "<", ">", "", ""};

    private static final long DOUBLE_TAP_MS = 280;

    private final Activity activity;
    private final RectF[] rects = new RectF[COUNT];
    private final RectF gameRect = new RectF();
    private final int[] holds = new int[COUNT];
    private final int[] pointerBtn = new int[32];

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrowPath = new Path();

    private float density;
    private float slop;

    private boolean racing;      // mode yang sedang dipakai
    private long hintUntil;

    // gestur mode menu
    private float downX, downY;
    private long downTime;
    private int menuPointer = -1;
    private float lastTapX, lastTapY;
    private long lastTapTime;
    private Runnable pendingSingle;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            boolean r = EngineSound.isRacing();
            if (r != racing) {
                setMode(r);
            }
            int st = EngineSound.gameState();
            if (st != armedState) {
                armedState = -1;
                armedRow = -1;
            }
            postDelayed(this, 100);
        }
    };

    public static void attach(Activity activity) {
        EngineSound.init(activity.getApplicationContext());
        fullScreen(activity);
        LandscapeControls v = new LandscapeControls(activity);
        activity.addContentView(v, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    // ---- layar penuh: tembus area kamera (cutout), sembunyikan bilah sistem ------

    @SuppressWarnings("deprecation")
    private static void fullScreen(Activity a) {
        try {
            Window w = a.getWindow();
            if (Build.VERSION.SDK_INT >= 28) {
                WindowManager.LayoutParams lp = w.getAttributes();
                // 3 = ALWAYS (API 30+), 1 = SHORT_EDGES (API 28-29)
                lp.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30 ? 3 : 1;
                w.setAttributes(lp);
            }
            w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } catch (Throwable ignored) {
        }
    }

    /** Buang padding/inset yang membuat game tidak menyentuh tepi (area kamera). */
    private static void clearInsets(Activity a, View except) {
        try {
            View content = a.findViewById(android.R.id.content);
            unpad(content);
            if (content instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) content;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    if (c != except) {
                        unpad(c);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void unpad(View v) {
        v.setPadding(0, 0, 0, 0);
        v.setFitsSystemWindows(false);
        v.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                return insets;
            }
        });
    }

    private LandscapeControls(Activity activity) {
        super((Context) activity);
        this.activity = activity;
        this.density = activity.getResources().getDisplayMetrics().density;
        setFocusable(false);
        setFocusableInTouchMode(false);
        for (int i = 0; i < COUNT; i++) {
            rects[i] = new RectF();
        }
        Arrays.fill(pointerBtn, -1);

        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2f * density);
        stroke.setColor(0x88FFFFFF);
        fill.setStyle(Paint.Style.FILL);
        ink.setStyle(Paint.Style.FILL);
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setFakeBoldText(true);
        ink.setShadowLayer(2f * density, 0f, 0f, 0xFF000000);
        setLayerType(LAYER_TYPE_SOFTWARE, null);
        hintUntil = SystemClock.uptimeMillis() + 6000;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(poll);
        post(new Runnable() {
            @Override
            public void run() {
                clearInsets(activity, LandscapeControls.this);
            }
        });
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (hasWindowFocus) {
            fullScreen(activity);
            clearInsets(activity, this);
        }
    }

    private void setMode(boolean r) {
        releaseAll();
        cancelPending();
        racing = r;
        if (!r) {
            hintUntil = SystemClock.uptimeMillis() + 4000;
        }
        invalidate();
    }

    // ---- tata letak ---------------------------------------------------------

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);

        // area tampil game: penuh, atau 3:4 di tengah (tombol ditaruh di ruang kosong samping)
        float bar = 0f;
        if (FILL_SCREEN) {
            gameRect.set(0, 0, w, h);
        } else {
            float gw = Math.min(w, h * 0.75f);
            bar = (w - gw) / 2f;
            gameRect.set(bar, 0, bar + gw, h);
        }

        float m = 18f * density;
        float s = Math.min(h * 0.27f, 100f * density);   // tombol kemudi (besar)
        float gap = s * 0.16f;
        if (!FILL_SCREEN && bar > 0f) {
            // muat di ruang kosong kiri/kanan, minimal 64dp
            s = Math.max(Math.min(s, (bar - 2f * m) / (2f + 0.16f)), 64f * density);
            gap = s * 0.16f;
        }
        float bottom = h - m;
        slop = gap * 0.6f;

        set(STEER_L, m, bottom - s, s, s);
        set(STEER_R, m + s + gap, bottom - s, s, s);

        float n = s * 1.15f;
        float nitroTop = bottom - n;
        set(NITRO, w - m - n, nitroTop, n, n);

        float ds = s * 0.80f;
        float driftY = nitroTop - gap - ds;
        set(DRIFT_R, w - m - ds, driftY, ds, ds);
        set(DRIFT_L, w - m - 2f * ds - gap, driftY, ds, ds);

        float sw = s * 0.80f;
        float sh = s * 0.40f;
        set(SOFT_L, m, m, sw, sh);
        set(SOFT_R, w - m - sw, m, sw, sh);
    }

    private void set(int i, float left, float top, float width, float height) {
        rects[i].set(left, top, left + width, top + height);
    }

    // ---- gambar ---------------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        if (!racing) {
            if (SystemClock.uptimeMillis() < hintUntil) {
                ink.setColor(0xCCFFFFFF);
                ink.setTextSize(14f * density);
                c.drawText("Ketuk = sorot   Ketuk lagi = pilih   Geser = ubah nilai",
                        getWidth() / 2f, getHeight() - 12f * density, ink);
                postInvalidateDelayed(500);
            }
            return;
        }
        for (int i = 0; i < COUNT; i++) {
            RectF r = rects[i];
            boolean down = holds[i] > 0;
            fill.setColor(down ? 0xAAFFFFFF : 0x44FFFFFF);
            float radius = Math.min(r.width(), r.height()) * 0.28f;
            c.drawRoundRect(r, radius, radius, fill);
            c.drawRoundRect(r, radius, radius, stroke);

            ink.setColor(down ? 0xFF000000 : 0xEEFFFFFF);
            if (ARROW[i] >= 0) {
                drawArrow(c, r, ARROW[i]);
            } else {
                float base = Math.min(r.width(), r.height());
                if (i == DRIFT_L || i == DRIFT_R) {
                    ink.setTextSize(base * 0.20f);
                    c.drawText(LABEL[i], r.centerX(), r.centerY() - base * 0.02f, ink);
                    ink.setTextSize(base * 0.28f);
                    c.drawText(SUBLABEL[i], r.centerX(), r.centerY() + base * 0.28f, ink);
                } else {
                    ink.setTextSize(base * (i == NITRO ? 0.22f : 0.34f));
                    float y = r.centerY() - (ink.descent() + ink.ascent()) / 2f;
                    c.drawText(LABEL[i], r.centerX(), y, ink);
                }
            }
        }
    }

    private void drawArrow(Canvas c, RectF r, int dir) {
        float cx = r.centerX();
        float cy = r.centerY();
        float a = Math.min(r.width(), r.height()) * 0.26f;
        arrowPath.reset();
        if (dir == 0) {
            arrowPath.moveTo(cx - a, cy);
            arrowPath.lineTo(cx + a, cy - a * 1.2f);
            arrowPath.lineTo(cx + a, cy + a * 1.2f);
        } else {
            arrowPath.moveTo(cx + a, cy);
            arrowPath.lineTo(cx - a, cy - a * 1.2f);
            arrowPath.lineTo(cx - a, cy + a * 1.2f);
        }
        arrowPath.close();
        c.drawPath(arrowPath, ink);
    }

    // ---- sentuhan --------------------------------------------------------------

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();

        return racing ? touchRace(e, action) : touchMenu(e, action);
    }

    private boolean touchRace(MotionEvent e, int action) {
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex();
                int b = hit(e.getX(i), e.getY(i));
                if (b < 0) {
                    // Tetap "dikonsumsi": kalau tidak, jari kedua (POINTER_DOWN) tidak akan
                    // sampai ke view ini.
                    return true;
                }
                track(e.getPointerId(i), b);
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) {
                    int id = e.getPointerId(i);
                    if (id < pointerBtn.length && pointerBtn[id] >= 0) {
                        track(id, hit(e.getX(i), e.getY(i)));
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                track(e.getPointerId(e.getActionIndex()), -1);
                return true;
            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                return true;
            default:
                return true;
        }
    }

    private boolean touchMenu(MotionEvent e, int action) {
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                menuPointer = e.getPointerId(0);
                downX = e.getX();
                downY = e.getY();
                downTime = SystemClock.uptimeMillis();
                return true;
            case MotionEvent.ACTION_UP: {
                if (menuPointer < 0) {
                    return true;
                }
                menuPointer = -1;
                float dx = e.getX() - downX;
                float dy = e.getY() - downY;
                long now = SystemClock.uptimeMillis();
                float swipe = 44f * density;
                if (Math.max(Math.abs(dx), Math.abs(dy)) >= swipe) {
                    // geser cukup digeser lalu dilepas (tidak perlu ditahan)
                    cancelPending();
                    lastTapTime = 0;
                    if (Math.abs(dx) > Math.abs(dy)) {
                        click(dx < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT);
                    } else {
                        click(dy < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN);
                    }
                } else if (now - downTime < 600) {
                    onMenuTap(downX, downY, now);
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                menuPointer = -1;
                return true;
            default:
                return true;
        }
    }

    // geometri baris menu dalam koordinat game 240x320: {y baris pertama, jarak antar baris, jumlah}
    private static float[] rowGeom(int state) {
        switch (state) {
            case 9:  return new float[]{106.7f, 23.1f, 7};   // menu utama
            case 23: return new float[]{90f, 23f, 3};        // Options
            case 47: return new float[]{109.6f, 21.1f, 5};   // menu jeda
            default: return null;
        }
    }

    /** baris yang berisi nilai (kiri/kanan), bukan tombol masuk. */
    private static boolean isValueRow(int state, int row) {
        return (state == 23) || (state == 47 && (row == 1 || row == 2));
    }

    private int armedState = -1;
    private int armedRow = -1;
    private long armedTime;

    private void onMenuTap(float x, float y, long now) {
        // soft key yang digambar game (SELECT kanan-bawah, BACK kiri-bawah): langsung
        float gw = gameRect.width();
        float gh = gameRect.height();
        if (gw <= 0f || gh <= 0f) {
            return;
        }
        float gx = (x - gameRect.left) / gw;
        float gy = (y - gameRect.top) / gh;
        if (gx >= 0.62f && gx <= 1.05f && gy >= 0.62f) {
            cancelPending();
            lastTapTime = 0;
            click(KeyEvent.KEYCODE_SOFT_RIGHT);
            return;
        }
        if (gx >= -0.05f && gx <= 0.30f && gy >= 0.90f) {
            cancelPending();
            lastTapTime = 0;
            click(KeyEvent.KEYCODE_SOFT_LEFT);
            return;
        }

        int st = EngineSound.gameState();
        float[] g = rowGeom(st);
        if (g != null) {
            float gyy = gy * 320f;
            int row = Math.round((gyy - g[0]) / g[1]);
            if (row < 0 || row >= (int) g[2] || Math.abs(gyy - (g[0] + row * g[1])) > g[1] * 0.62f) {
                return;   // ketukan di luar baris menu
            }
            if (armedState == st && armedRow == row && now - armedTime < 4000) {
                // ketukan kedua pada baris yang sama = masuk / pilih
                armedRow = -1;
                click(isValueRow(st, row) ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_CENTER);
            } else {
                // ketukan pertama = sorot baris itu
                moveCursorTo(row);
                armedState = st;
                armedRow = row;
                armedTime = now;
            }
            return;
        }

        // layar yang belum dikenal: ketuk dua kali cepat = OK (geser tetap untuk berpindah)
        float near = 90f * density;
        if (pendingSingle != null && now - lastTapTime < DOUBLE_TAP_MS
                && Math.abs(x - lastTapX) < near && Math.abs(y - lastTapY) < near) {
            cancelPending();
            lastTapTime = 0;
            click(KeyEvent.KEYCODE_DPAD_CENTER);
            return;
        }
        lastTapTime = now;
        lastTapX = x;
        lastTapY = y;
        pendingSingle = new Runnable() {
            @Override
            public void run() {
                pendingSingle = null;
            }
        };
        postDelayed(pendingSingle, DOUBLE_TAP_MS);
    }

    /** pindahkan kursor game ke baris tujuan dengan menekan atas/bawah sejumlah selisihnya. */
    private void moveCursorTo(int row) {
        int cur = EngineSound.cursor();
        if (cur < 0 || cur == row) {
            return;
        }
        final int key = row > cur ? KeyEvent.KEYCODE_DPAD_DOWN : KeyEvent.KEYCODE_DPAD_UP;
        int n = Math.abs(row - cur);
        for (int i = 0; i < n; i++) {
            postDelayed(new Runnable() {
                @Override
                public void run() {
                    click(key);
                }
            }, i * 120L);
        }
    }

    private void cancelPending() {
        if (pendingSingle != null) {
            removeCallbacks(pendingSingle);
            pendingSingle = null;
        }
    }

    private int hit(float x, float y) {
        for (int i = 0; i < COUNT; i++) {
            RectF r = rects[i];
            if (x >= r.left - slop && x <= r.right + slop
                    && y >= r.top - slop && y <= r.bottom + slop) {
                return i;
            }
        }
        return -1;
    }

    private void track(int pointerId, int button) {
        if (pointerId < 0 || pointerId >= pointerBtn.length) {
            return;
        }
        int old = pointerBtn[pointerId];
        if (old == button) {
            return;
        }
        if (old >= 0) {
            hold(old, false);
        }
        pointerBtn[pointerId] = button;
        if (button >= 0) {
            hold(button, true);
        }
    }

    private void hold(int button, boolean down) {
        if (down) {
            holds[button]++;
            if (holds[button] == 1) {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                if (button == NITRO) {
                    EngineSound.setNitro(true);
                }
                sendKey(KEYS[button], true);
                invalidate();
            }
        } else if (holds[button] > 0) {
            holds[button]--;
            if (holds[button] == 0) {
                if (button == NITRO) {
                    EngineSound.setNitro(false);
                }
                sendKey(KEYS[button], false);
                invalidate();
            }
        }
    }

    private void releaseAll() {
        for (int i = 0; i < COUNT; i++) {
            if (holds[i] > 0) {
                holds[i] = 0;
                if (i == NITRO) {
                    EngineSound.setNitro(false);
                }
                sendKey(KEYS[i], false);
            }
        }
        Arrays.fill(pointerBtn, -1);
        invalidate();
    }

    // ketukan singkat (tekan lalu lepas) untuk navigasi menu
    private void click(final int keyCode) {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        sendKey(keyCode, true);
        postDelayed(new Runnable() {
            @Override
            public void run() {
                sendKey(keyCode, false);
            }
        }, 60);
    }

    private void sendKey(int keyCode, boolean down) {
        long now = SystemClock.uptimeMillis();
        KeyEvent ev = new KeyEvent(now, now,
                down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, keyCode, 0);
        activity.dispatchKeyEvent(ev);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(poll);
        cancelPending();
        releaseAll();
        EngineSound.pause();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != View.VISIBLE) {
            releaseAll();
            EngineSound.pause();
        }
    }
}
