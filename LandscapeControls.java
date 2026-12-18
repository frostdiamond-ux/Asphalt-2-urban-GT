/*
 * Kontrol sentuh landscape untuk Asphalt Urban GT2 (J2ME-Loader flavor "midlet").
 *
 * Dua mode, otomatis:
 *  - MENU   : layar bersih tanpa tombol. Ketuk = pilih (OK), geser atas/bawah =
 *             pindah pilihan, geser kiri/kanan = kiri/kanan, ketuk pojok kiri-bawah
 *             / kanan-bawah = soft key kiri / kanan (label "SELECT"/"BACK" di game).
 *  - BALAPAN: tombol kecil muncul (kemudi, nitro, drift, MENU/BACK mungil).
 *
 * Mode dideteksi dari SfxHook/EngineSound (game memanggil e.y() tiap frame balapan).
 * Cadangan kalau deteksi meleset: ketuk dua jari di area kosong untuk membalik mode.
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
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import java.util.Arrays;

public final class LandscapeControls extends View {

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

    private final Activity activity;
    private final RectF[] rects = new RectF[COUNT];
    private final int[] holds = new int[COUNT];
    private final int[] pointerBtn = new int[32];

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrowPath = new Path();

    private float density;
    private float slop;

    private boolean racing;      // mode yang sedang dipakai
    private boolean override;    // dibalik manual dengan ketuk dua jari
    private long hintUntil;

    // gestur mode menu
    private float downX, downY, anchorX, anchorY;
    private long downTime;
    private boolean moved;
    private int menuPointer = -1;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            boolean r = EngineSound.isRacing() ^ override;
            if (r != racing) {
                setMode(r);
            }
            postDelayed(this, 100);
        }
    };

    public static void attach(Activity activity) {
        EngineSound.init(activity.getApplicationContext());
        LandscapeControls v = new LandscapeControls(activity);
        activity.addContentView(v, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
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
        stroke.setStrokeWidth(1.5f * density);
        stroke.setColor(0x66FFFFFF);
        fill.setStyle(Paint.Style.FILL);
        ink.setStyle(Paint.Style.FILL);
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setFakeBoldText(true);
        ink.setShadowLayer(2f * density, 0f, 0f, 0xFF000000);
        setLayerType(LAYER_TYPE_SOFTWARE, null);
        hintUntil = SystemClock.uptimeMillis() + 5000;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(poll);
    }

    private void setMode(boolean r) {
        releaseAll();
        racing = r;
        if (!r) {
            hintUntil = SystemClock.uptimeMillis() + 4000;
        }
        invalidate();
    }

    // ---- tata letak (kecil) -------------------------------------------------

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float m = 14f * density;
        float s = Math.min(h * 0.17f, 52f * density);
        float gap = s * 0.14f;
        float bottom = h - m;
        slop = gap * 0.6f;

        set(STEER_L, m, bottom - s, s, s);
        set(STEER_R, m + s + gap, bottom - s, s, s);

        float n = s * 1.1f;
        float nitroTop = bottom - n;
        set(NITRO, w - m - n, nitroTop, n, n);

        float ds = s * 0.78f;
        float driftY = nitroTop - gap - ds;
        set(DRIFT_R, w - m - ds, driftY, ds, ds);
        set(DRIFT_L, w - m - 2f * ds - gap, driftY, ds, ds);

        float sw = s * 0.85f;
        float sh = s * 0.42f;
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
                ink.setColor(0xAAFFFFFF);
                ink.setTextSize(13f * density);
                c.drawText("Ketuk = pilih   Geser = pindah", getWidth() / 2f,
                        getHeight() - 10f * density, ink);
                postInvalidateDelayed(500);
            }
            return;
        }
        for (int i = 0; i < COUNT; i++) {
            RectF r = rects[i];
            boolean down = holds[i] > 0;
            fill.setColor(down ? 0x99FFFFFF : 0x2CFFFFFF);
            float radius = Math.min(r.width(), r.height()) * 0.28f;
            c.drawRoundRect(r, radius, radius, fill);
            c.drawRoundRect(r, radius, radius, stroke);

            ink.setColor(down ? 0xFF000000 : 0xCCFFFFFF);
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
                    ink.setTextSize(base * (i == NITRO ? 0.20f : 0.34f));
                    float y = r.centerY() - (ink.descent() + ink.ascent()) / 2f;
                    c.drawText(LABEL[i], r.centerX(), y, ink);
                }
            }
        }
    }

    private void drawArrow(Canvas c, RectF r, int dir) {
        float cx = r.centerX();
        float cy = r.centerY();
        float a = Math.min(r.width(), r.height()) * 0.24f;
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

        // cadangan: dua jari di area kosong = balik mode
        if (action == MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() == 2
                && hit(e.getX(0), e.getY(0)) < 0 && hit(e.getX(1), e.getY(1)) < 0) {
            override = !override;
            releaseAll();
            return true;
        }
        return racing ? touchRace(e, action) : touchMenu(e, action);
    }

    private boolean touchRace(MotionEvent e, int action) {
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex();
                int b = hit(e.getX(i), e.getY(i));
                if (b < 0) {
                    return false;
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
        float step = 38f * density;
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                menuPointer = e.getPointerId(0);
                downX = anchorX = e.getX();
                downY = anchorY = e.getY();
                downTime = SystemClock.uptimeMillis();
                moved = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                int i = e.findPointerIndex(menuPointer);
                if (i < 0) {
                    return true;
                }
                float x = e.getX(i);
                float y = e.getY(i);
                float dx = x - anchorX;
                float dy = y - anchorY;
                if (Math.abs(dy) >= step && Math.abs(dy) >= Math.abs(dx)) {
                    click(dy < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN);
                    anchorY = y;
                    anchorX = x;
                    moved = true;
                } else if (Math.abs(dx) >= step) {
                    click(dx < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT);
                    anchorX = x;
                    anchorY = y;
                    moved = true;
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                long dur = SystemClock.uptimeMillis() - downTime;
                boolean tapped = !moved && dur < 450
                        && Math.abs(e.getX() - downX) < 24f * density
                        && Math.abs(e.getY() - downY) < 24f * density;
                if (tapped) {
                    float w = getWidth();
                    float h = getHeight();
                    boolean bottom = downY > h * 0.80f;
                    if (bottom && downX < w * 0.22f) {
                        click(KeyEvent.KEYCODE_SOFT_LEFT);
                    } else if (bottom && downX > w * 0.78f) {
                        click(KeyEvent.KEYCODE_SOFT_RIGHT);
                    } else {
                        click(KeyEvent.KEYCODE_DPAD_CENTER);
                    }
                }
                menuPointer = -1;
                return true;
            }
            default:
                return true;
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
