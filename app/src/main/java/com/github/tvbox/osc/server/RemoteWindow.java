package com.github.tvbox.osc.server;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.FocusFinder;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;

import org.json.JSONObject;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.ui.activity.DetailActivity;
import com.github.tvbox.osc.ui.activity.LivePlayActivity;

/** Main-thread input for the focused, registered CBox window. */
final class RemoteWindow {
    private final Handler main;
    private Window window;
    private long generation;
    private int keyCode;
    private int repeatCount;
    private long keyTime;
    private long touchTime;
    private double x = .5;
    private double y = .5;
    private int width;
    private int height;
    private final Cursor cursor = new Cursor();
    private final Runnable repeat = this::repeatKey;
    private final Runnable release = this::releaseInput;

    RemoteWindow(Handler main) {
        this.main = main;
    }

    void focus(Window candidate, boolean focused) {
        if (focused && candidate != window) {
            clear();
            window = candidate;
        } else if (!focused && candidate == window) {
            clear();
        }
    }

    Window active() {
        return window != null && window.getDecorView().hasWindowFocus() ? window : null;
    }

    long generation() {
        return generation;
    }

    private void clear() {
        releaseInput();
        window = null;
        generation++;
        x = y = .5;
    }

    void releaseInput() {
        main.removeCallbacks(release);
        endKey(KeyEvent.FLAG_CANCELED);
        if (touchTime != 0 && window != null) touch(MotionEvent.ACTION_CANCEL);
        touchTime = 0;
        hideCursor();
    }

    void prepareKeyFocus() {
        View decor = window.getDecorView();
        View focused = window.getCurrentFocus();
        if (!decor.isInTouchMode() && focused != null) return;
        View initial = focused != null ? focused : window.findViewById(R.id.labDialogBack);
        if (initial == null && decor instanceof ViewGroup) {
            initial = FocusFinder.getInstance().findNextFocus((ViewGroup) decor, null, View.FOCUS_FORWARD);
        }
        if (initial != null) initial.requestFocusFromTouch();
    }

    private void hideCursor() {
        if (window != null) window.getDecorView().getOverlay().remove(cursor);
    }

    boolean key(JSONObject command) {
        int code;
        switch (command.optString("key")) {
            case "up": code = KeyEvent.KEYCODE_DPAD_UP; break;
            case "down": code = KeyEvent.KEYCODE_DPAD_DOWN; break;
            case "left": code = KeyEvent.KEYCODE_DPAD_LEFT; break;
            case "right": code = KeyEvent.KEYCODE_DPAD_RIGHT; break;
            case "ok": code = KeyEvent.KEYCODE_DPAD_CENTER; break;
            case "back": code = KeyEvent.KEYCODE_BACK; break;
            case "media": code = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE; break;
            default: return false;
        }
        switch (command.optString("action")) {
            case "tap":
                endKey(KeyEvent.FLAG_CANCELED);
                hideCursor();
                if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                    KeyEvent media = new KeyEvent(KeyEvent.ACTION_DOWN, code);
                    if (window.getContext() instanceof DetailActivity) {
                        return ((DetailActivity) window.getContext()).handleRemotePlayback(media);
                    }
                    if (window.getContext() instanceof LivePlayActivity) {
                        return ((LivePlayActivity) window.getContext()).handleRemotePlayback();
                    }
                    return false;
                }
                keyCode = code;
                keyTime = SystemClock.uptimeMillis();
                sendKey(KeyEvent.ACTION_DOWN, 0);
                endKey(0);
                return true;
            case "up":
                if (keyCode == code) endKey(0);
                return true;
            case "down":
                if (code < KeyEvent.KEYCODE_DPAD_UP || code > KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                if (keyCode == code) return true;
                endKey(KeyEvent.FLAG_CANCELED);
                hideCursor();
                keyCode = code;
                keyTime = SystemClock.uptimeMillis();
                scheduleRelease();
                sendKey(KeyEvent.ACTION_DOWN, 0);
                if (keyCode >= KeyEvent.KEYCODE_DPAD_UP && keyCode <= KeyEvent.KEYCODE_DPAD_RIGHT) {
                    main.postDelayed(repeat, ViewConfiguration.getKeyRepeatTimeout());
                }
                return true;
            default: return false;
        }
    }

    private void endKey(int flags) {
        main.removeCallbacks(repeat);
        if (keyCode != 0 && window != null) {
            int code = keyCode;
            keyCode = 0;
            window.getCallback().dispatchKeyEvent(new KeyEvent(keyTime, SystemClock.uptimeMillis(),
                    KeyEvent.ACTION_UP, code, 0, 0, -1, 0, flags, InputDevice.SOURCE_DPAD));
        }
        repeatCount = 0;
    }

    private void repeatKey() {
        if (active() == null || keyCode == 0) return;
        repeatCount++;
        sendKey(KeyEvent.ACTION_DOWN, 0);
        if (keyCode != 0) main.postDelayed(repeat, ViewConfiguration.getKeyRepeatDelay());
    }

    private void sendKey(int action, int flags) {
        Window recipient = window;
        int code = keyCode;
        boolean handled = recipient.getCallback().dispatchKeyEvent(new KeyEvent(
                keyTime, SystemClock.uptimeMillis(), action, code, repeatCount, 0, -1, 0,
                flags, InputDevice.SOURCE_DPAD));
        if (!handled && action == KeyEvent.ACTION_DOWN && active() == recipient) {
            moveFocus(recipient, code);
        }
    }

    private void moveFocus(Window recipient, int code) {
        int direction;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: direction = View.FOCUS_UP; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: direction = View.FOCUS_DOWN; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: direction = View.FOCUS_LEFT; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: direction = View.FOCUS_RIGHT; break;
            default: return;
        }
        // Physical DPAD events get a focus-search fallback from ViewRootImpl.
        // A window-local event enters below that layer, so use the same public focus APIs here.
        View decor = recipient.getDecorView();
        View focused = recipient.getCurrentFocus();
        if (!(decor instanceof ViewGroup)) return;
        View next = focused == null
                ? FocusFinder.getInstance().findNextFocus((ViewGroup) decor, null, direction)
                : focused.focusSearch(direction);
        if (next != null && next != focused && next.getRootView() == decor.getRootView()) {
            next.requestFocus(direction);
        }
    }

    private void scheduleRelease() {
        main.removeCallbacks(release);
        main.postDelayed(release, 1800);
    }

    boolean pointer(JSONObject command) {
        View decor = window.getDecorView();
        String action = command.optString("action");
        if (decor.getWidth() < 1 || decor.getHeight() < 1) return false;
        if (touchTime != 0 && (width != decor.getWidth() || height != decor.getHeight())) {
            releaseInput();
            return false;
        }
        width = decor.getWidth();
        height = decor.getHeight();
        switch (action) {
            case "move":
                double dx = command.optDouble("dx");
                double dy = command.optDouble("dy");
                if (Double.isNaN(dx) || Double.isNaN(dy) || Math.abs(dx) > 1 || Math.abs(dy) > 1) return false;
                x = position(x + dx);
                y = position(y + dy);
                if (touchTime != 0) {
                    scheduleRelease();
                    touch(MotionEvent.ACTION_MOVE);
                }
                break;
            case "tap":
            case "down":
                if (touchTime != 0) return false;
                touchTime = SystemClock.uptimeMillis();
                scheduleRelease();
                touch(MotionEvent.ACTION_DOWN);
                if ("tap".equals(action) && touchTime != 0) {
                    touch(MotionEvent.ACTION_UP);
                    touchTime = 0;
                }
                break;
            case "scroll":
                double scroll = command.optDouble("dy");
                if (touchTime != 0 || Double.isNaN(scroll) || Math.abs(scroll) > 1) return false;
                scroll((float) scroll);
                break;
            case "up":
            case "cancel":
                if (touchTime != 0) {
                    touch("up".equals(action) ? MotionEvent.ACTION_UP : MotionEvent.ACTION_CANCEL);
                    touchTime = 0;
                }
                break;
            default: return false;
        }
        if (active() != null) {
            int px = (int) (x * width);
            int py = (int) (y * height);
            int radius = Math.max(8, Math.round(decor.getResources().getDisplayMetrics().density * 10));
            cursor.setBounds(px - radius, py - radius, px + radius, py + radius);
            decor.getOverlay().add(cursor);
        }
        return true;
    }

    private void scroll(float dy) {
        long now = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties pointer = new MotionEvent.PointerProperties();
        pointer.id = 0;
        pointer.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords coordinates = new MotionEvent.PointerCoords();
        coordinates.x = (float) (x * width);
        coordinates.y = (float) (y * height);
        coordinates.setAxisValue(MotionEvent.AXIS_VSCROLL, dy * 18);
        MotionEvent event = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1,
                new MotionEvent.PointerProperties[]{pointer}, new MotionEvent.PointerCoords[]{coordinates},
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            window.getCallback().dispatchGenericMotionEvent(event);
        } finally {
            event.recycle();
        }
    }

    private void touch(int action) {
        MotionEvent event = MotionEvent.obtain(touchTime, SystemClock.uptimeMillis(), action,
                (float) (x * width), (float) (y * height), 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            window.getCallback().dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    private static double position(double value) {
        return Math.max(.002, Math.min(.998, value));
    }

    private static final class Cursor extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Override public void draw(Canvas canvas) {
            float radius = getBounds().width() / 2f;
            paint.setColor(Color.BLACK);
            canvas.drawCircle(getBounds().exactCenterX(), getBounds().exactCenterY(), radius, paint);
            paint.setColor(Color.CYAN);
            canvas.drawCircle(getBounds().exactCenterX(), getBounds().exactCenterY(), radius * .7f, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
