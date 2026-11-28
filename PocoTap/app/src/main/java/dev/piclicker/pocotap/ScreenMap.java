package dev.piclicker.pocotap;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

public class ScreenMap extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF frame = new RectF();
    private int screenWidth, screenHeight, anchorX, anchorY;
    private TapArea area, beforeDrag;
    private boolean dragging;
    private Bitmap screenshot;
    private Runnable changed;

    public ScreenMap(Context context, AttributeSet attrs) {
        super(context, attrs);
        setContentDescription("Screen map for selecting tap coordinates");
    }

    void configure(int width, int height, TapArea initial, Runnable changed) {
        screenWidth = width;
        screenHeight = height;
        area = initial;
        this.changed = changed;
        invalidate();
    }

    TapArea selection() { return area; }

    void setScreenshot(Bitmap bitmap) {
        screenshot = bitmap;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float scale = Math.min((float) getWidth() / screenWidth, (float) getHeight() / screenHeight);
        float w = screenWidth * scale, h = screenHeight * scale;
        frame.set((getWidth() - w) / 2, (getHeight() - h) / 2, (getWidth() + w) / 2, (getHeight() + h) / 2);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff095b8b);
        canvas.drawRect(frame, paint);
        if (screenshot != null) {
            paint.setColor(0xffffffff);
            canvas.drawBitmap(screenshot, null, frame, paint);
        } else {
            paint.setColor(0x50ffffff);
            paint.setStrokeWidth(1);
            for (int i = 1; i < 4; i++) {
                float x = frame.left + w * i / 4, y = frame.top + h * i / 4;
                canvas.drawLine(x, frame.top, x, frame.bottom, paint);
                canvas.drawLine(frame.left, y, frame.right, y, paint);
            }
        }
        if (area == null) return;
        float left = frame.left + scale * area.left, top = frame.top + scale * area.top;
        float right = frame.left + scale * (area.right + 1), bottom = frame.top + scale * (area.bottom + 1);
        paint.setColor(0x70e1ef4d);
        canvas.drawRect(left, top, right, bottom, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0xffeffc58);
        paint.setStrokeWidth(2 * getResources().getDisplayMetrics().density);
        canvas.drawRect(left, top, right, bottom, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(left, top, paint.getStrokeWidth(), paint);
        canvas.drawCircle(right, bottom, paint.getStrokeWidth(), paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) {
            if (dragging) { dragging = false; area = beforeDrag; changed.run(); invalidate(); }
            return true;
        }
        if (frame.isEmpty()) return false;
        int x = TapArea.screenPixel((event.getX() - frame.left) / frame.width(), screenWidth);
        int y = TapArea.screenPixel((event.getY() - frame.top) / frame.height(), screenHeight);
        if (action == MotionEvent.ACTION_DOWN) {
            if (!frame.contains(event.getX(), event.getY())) return false;
            beforeDrag = area;
            anchorX = x;
            anchorY = y;
            dragging = true;
        }
        if (!dragging) return false;
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            area = new TapArea(Math.min(anchorX, x), Math.min(anchorY, y), Math.max(anchorX, x), Math.max(anchorY, y));
            changed.run();
            invalidate();
            if (action == MotionEvent.ACTION_UP) { dragging = false; performClick(); }
        }
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }
}
