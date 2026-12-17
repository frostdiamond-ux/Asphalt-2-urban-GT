/*
 * Landscape touch controls for Asphalt Urban GT2 (J2ME-Loader "midlet" flavor).
 *
 * Draws on-screen buttons in the side areas of a landscape screen and turns
 * touches into ordinary Android KeyEvents, which are handed to the activity's
 * dispatchKeyEvent() just like a hardware keyboard would.
 *
 * Game keys (from the game's own help text):
 *   4 / 6   steer (press the same direction again to drift)
 *   7 / 9   drift
 *   5 / 2   nitro
 *
 * If a button does not react in the game, change its key code in KEYS below.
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

    // ---- button indexes -------------------------------------------------
    private static final int STEER_L = 0;
    private static final int STEER_R = 1;
    private static final int NITRO = 2;
    private static final int DRIFT_L = 3;
    private static final int DRIFT_R = 4;
    private static final int NAV_UP = 5;
    private static final int NAV_OK = 6;
    private static final int NAV_DOWN = 7;
    private static final int SOFT_L = 8;
    private static final int SOFT_R = 9;
    private static final int COUNT = 10;

    // ---- key codes (edit here if a button needs another mapping) ---------
    private static final int[] KEYS = {
            KeyEvent.KEYCODE_4,            // STEER_L
            KeyEvent.KEYCODE_6,            // STEER_R
            KeyEvent.KEYCODE_5,            // NITRO
            KeyEvent.KEYCODE_7,            // DRIFT_L
            KeyEvent.KEYCODE_9,            // DRIFT_R
            KeyEvent.KEYCODE_DPAD_UP,      // NAV_UP
            KeyEvent.KEYCODE_DPAD_CENTER,  // NAV_OK
            KeyEvent.KEYCODE_DPAD_DOWN,    // NAV_DOWN
            KeyEvent.KEYCODE_SOFT_LEFT,    // SOFT_L
            KeyEvent.KEYCODE_SOFT_RIGHT    // SOFT_R
    };

    // arrow directions: 0 left, 1 right, 2 up, 3 down, -1 = text label
    private static final int[] ARROW = {0, 1, -1, -1, -1, 2, -1, 3, -1, -1};
    private static final String[] LABEL = {
            "", "", "NITRO", "DRIFT", "DRIFT", "", "OK", "", "MENU", "BACK"
    };
    // small text under/over the drift buttons to show direction
    private static final String[] SUBLABEL = {
            "", "", "", "<", ">", "", "", "", "", ""
    };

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

    public static void attach(Activity activity) {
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
        stroke.setStrokeWidth(2f * density);
        stroke.setColor(0x88FFFFFF);

        fill.setStyle(Paint.Style.FILL);

        ink.setStyle(Paint.Style.FILL);
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setFakeBoldText(true);
        ink.setColor(0xEEFFFFFF);
        ink.setShadowLayer(3f * density, 0f, 0f, 0xFF000000);
        setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    // ---- layout ----------------------------------------------------------

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float m = 20f * density;
        // the portrait game sits in the middle; the free side areas hold the buttons
        float side = Math.max(0f, (w - h * 0.75f) / 2f);
        float s = Math.min(h * 0.28f, Math.max(side * 0.44f, 64f * density));
        float gap = s * 0.12f;
        float bottom = h - m;
        slop = gap * 0.5f;

        // steering, bottom-left
        set(STEER_L, m, bottom - s, s, s);
        set(STEER_R, m + s + gap, bottom - s, s, s);

        // menu navigation row, just above the steering buttons
        float ns = s * 0.55f;
        float navY = bottom - s - gap - ns;
        set(NAV_UP, m, navY, ns, ns);
        set(NAV_OK, m + (ns + gap), navY, ns, ns);
        set(NAV_DOWN, m + 2f * (ns + gap), navY, ns, ns);

        // nitro, bottom-right
        float ns2 = s * 1.25f;
        float nitroTop = bottom - ns2;
        set(NITRO, w - m - ns2, nitroTop, ns2, ns2);

        // drift buttons above nitro
        float ds = s * 0.8f;
        float driftY = nitroTop - gap - ds;
        set(DRIFT_R, w - m - ds, driftY, ds, ds);
        set(DRIFT_L, w - m - 2f * ds - gap, driftY, ds, ds);

        // soft keys in the top corners
        float sw = s * 1.1f;
        float sh = s * 0.5f;
        set(SOFT_L, m, m, sw, sh);
        set(SOFT_R, w - m - sw, m, sw, sh);
    }

    private void set(int i, float left, float top, float width, float height) {
        rects[i].set(left, top, left + width, top + height);
    }

    // ---- drawing ---------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        for (int i = 0; i < COUNT; i++) {
            RectF r = rects[i];
            if (r.isEmpty()) {
                continue;
            }
            boolean down = holds[i] > 0;
            fill.setColor(down ? 0xAAFFFFFF : 0x40FFFFFF);
            float radius = Math.min(r.width(), r.height()) * 0.28f;
            c.drawRoundRect(r, radius, radius, fill);
            c.drawRoundRect(r, radius, radius, stroke);

            if (ARROW[i] >= 0) {
                drawArrow(c, r, ARROW[i], down);
            } else {
                String text = LABEL[i];
                float base = Math.min(r.width(), r.height());
                ink.setColor(down ? 0xFF000000 : 0xEEFFFFFF);
                if (i == DRIFT_L || i == DRIFT_R) {
                    ink.setTextSize(base * 0.22f);
                    c.drawText(text, r.centerX(), r.centerY() - base * 0.02f, ink);
                    ink.setTextSize(base * 0.30f);
                    c.drawText(SUBLABEL[i], r.centerX(), r.centerY() + base * 0.30f, ink);
                } else {
                    ink.setTextSize(base * (i == NITRO ? 0.20f : 0.28f));
                    float y = r.centerY() - (ink.descent() + ink.ascent()) / 2f;
                    c.drawText(text, r.centerX(), y, ink);
                }
            }
        }
    }

    private void drawArrow(Canvas c, RectF r, int dir, boolean down) {
        float cx = r.centerX();
        float cy = r.centerY();
        float a = Math.min(r.width(), r.height()) * 0.24f;
        arrowPath.reset();
        switch (dir) {
            case 0: // left
                arrowPath.moveTo(cx - a, cy);
                arrowPath.lineTo(cx + a, cy - a * 1.2f);
                arrowPath.lineTo(cx + a, cy + a * 1.2f);
                break;
            case 1: // right
                arrowPath.moveTo(cx + a, cy);
                arrowPath.lineTo(cx - a, cy - a * 1.2f);
                arrowPath.lineTo(cx - a, cy + a * 1.2f);
                break;
            case 2: // up
                arrowPath.moveTo(cx, cy - a);
                arrowPath.lineTo(cx - a * 1.2f, cy + a);
                arrowPath.lineTo(cx + a * 1.2f, cy + a);
                break;
            default: // down
                arrowPath.moveTo(cx, cy + a);
                arrowPath.lineTo(cx - a * 1.2f, cy - a);
                arrowPath.lineTo(cx + a * 1.2f, cy - a);
                break;
        }
        arrowPath.close();
        ink.setColor(down ? 0xFF000000 : 0xEEFFFFFF);
        c.drawPath(arrowPath, ink);
    }

    // ---- touch handling --------------------------------------------------

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex();
                track(e.getPointerId(i), hit(e.getX(i), e.getY(i)));
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                for (int i = 0; i < e.getPointerCount(); i++) {
                    track(e.getPointerId(i), hit(e.getX(i), e.getY(i)));
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex();
                track(e.getPointerId(i), -1);
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                break;
            default:
                break;
        }
        return true;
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
                sendKey(KEYS[button], true);
                invalidate();
            }
        } else if (holds[button] > 0) {
            holds[button]--;
            if (holds[button] == 0) {
                sendKey(KEYS[button], false);
                invalidate();
            }
        }
    }

    private void releaseAll() {
        for (int i = 0; i < COUNT; i++) {
            if (holds[i] > 0) {
                holds[i] = 0;
                sendKey(KEYS[i], false);
            }
        }
        Arrays.fill(pointerBtn, -1);
        invalidate();
    }

    private void sendKey(int keyCode, boolean down) {
        long now = SystemClock.uptimeMillis();
        KeyEvent ev = new KeyEvent(now, now,
                down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, keyCode, 0);
        activity.dispatchKeyEvent(ev);
    }

    @Override
    protected void onDetachedFromWindow() {
        releaseAll();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != View.VISIBLE) {
            releaseAll();
        }
    }
}
