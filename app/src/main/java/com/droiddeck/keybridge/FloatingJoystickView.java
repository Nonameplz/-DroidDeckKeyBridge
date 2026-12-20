package com.droiddeck.keybridge;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Custom 8-way virtual thumbstick view mapping to either WASD or Arrow keys.
 * Dispatches differential hardware KEY_DOWN / KEY_UP events so diagonal directions
 * hold two keys simultaneously without stuttering on transitions.
 */
public class FloatingJoystickView extends View {

    public interface DirectionListener {
        void onDirectionKeyDown(FloatingKeyConfig.KeySpec spec);
        void onDirectionKeyUp(FloatingKeyConfig.KeySpec spec);
    }

    private static final int COL_BASE = 0xFF1A2030;
    private static final int COL_BORDER = 0xFF5D7094;
    private static final int COL_MOVE_BORDER = 0xFF00C8FF;
    private static final int COL_KNOB_IDLE = 0xFF394662;
    private static final int COL_KNOB_ACTIVE = 0xFF2F6FED;
    private static final int COL_KNOB_RIM = 0xFF9AC0FF;
    private static final int COL_TEXT_IDLE = 0xFF95A3BC;
    private static final int COL_TEXT_ACTIVE = 0xFFFFFFFF;

    private static final float DEADZONE_RATIO = 0.22f;

    private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final DirectionListener listener;

    private int mappingMode = FloatingKeyConfig.JOYSTICK_WASD;
    private int opacityPct = FloatingKeyConfig.DEFAULT_OPACITY_PCT;
    private boolean moveMode = false;

    private FloatingKeyConfig.KeySpec upSpec;
    private FloatingKeyConfig.KeySpec downSpec;
    private FloatingKeyConfig.KeySpec leftSpec;
    private FloatingKeyConfig.KeySpec rightSpec;

    private boolean activeTouch = false;
    private float knobOffsetX = 0f;
    private float knobOffsetY = 0f;

    private boolean curUp = false;
    private boolean curDown = false;
    private boolean curLeft = false;
    private boolean curRight = false;

    public FloatingJoystickView(Context context, DirectionListener listener) {
        super(context);
        this.listener = listener;

        basePaint.setStyle(Paint.Style.FILL);
        borderPaint.setStyle(Paint.Style.STROKE);
        guidePaint.setStyle(Paint.Style.STROKE);
        knobPaint.setStyle(Paint.Style.FILL);
        knobRimPaint.setStyle(Paint.Style.STROKE);

        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        applyMappingSpecs();
    }

    public void setMappingMode(int mode) {
        if (this.mappingMode != mode) {
            releaseAll();
            this.mappingMode = mode;
            applyMappingSpecs();
            invalidate();
        }
    }

    public void setOpacityPercent(int pct) {
        this.opacityPct = pct;
        invalidate();
    }

    public void setMoveMode(boolean moveMode) {
        if (this.moveMode != moveMode) {
            if (moveMode) {
                releaseAll();
            }
            this.moveMode = moveMode;
            invalidate();
        }
    }

    public void releaseAll() {
        activeTouch = false;
        knobOffsetX = 0f;
        knobOffsetY = 0f;
        updateDirections(false, false, false, false);
        invalidate();
    }

    private void applyMappingSpecs() {
        if (mappingMode == FloatingKeyConfig.JOYSTICK_ARROWS) {
            upSpec = FloatingKeyConfig.parseToken("up");
            downSpec = FloatingKeyConfig.parseToken("down");
            leftSpec = FloatingKeyConfig.parseToken("left");
            rightSpec = FloatingKeyConfig.parseToken("right");
        } else {
            upSpec = FloatingKeyConfig.parseToken("w");
            downSpec = FloatingKeyConfig.parseToken("s");
            leftSpec = FloatingKeyConfig.parseToken("a");
            rightSpec = FloatingKeyConfig.parseToken("d");
        }
    }

    /**
     * Handles gameplay touch events when moveMode is false.
     * (When moveMode is true, the controller handles window dragging externally.)
     */
    public boolean handleStickTouch(MotionEvent event) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float outerR = Math.min(cx, cy) - dp(2);
        if (outerR <= 0f) return true;

        float knobR = outerR * 0.36f;
        float maxTravel = Math.max(1f, outerR - knobR - dp(2));

        switch (event.getAction()) {
            case MotionEvent.ACTION_DOWN:
                activeTouch = true;
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                processStickVector(event.getX() - cx, event.getY() - cy, outerR, maxTravel);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (activeTouch) {
                    processStickVector(event.getX() - cx, event.getY() - cy, outerR, maxTravel);
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                return true;
            default:
                return false;
        }
    }

    private void processStickVector(float dx, float dy, float outerR, float maxTravel) {
        float dist = (float) Math.hypot(dx, dy);
        if (dist > maxTravel) {
            float scale = maxTravel / dist;
            knobOffsetX = dx * scale;
            knobOffsetY = dy * scale;
        } else {
            knobOffsetX = dx;
            knobOffsetY = dy;
        }

        if (dist < outerR * DEADZONE_RATIO) {
            updateDirections(false, false, false, false);
        } else {
            // Angle in degrees [0, 360): 0 = Right, 90 = Down, 180 = Left, 270 = Up
            double deg = Math.toDegrees(Math.atan2(dy, dx));
            if (deg < 0) deg += 360.0;
            int sector = ((int) Math.floor((deg + 22.5) / 45.0)) & 7;
            boolean nUp = (sector == 5 || sector == 6 || sector == 7);
            boolean nDown = (sector == 1 || sector == 2 || sector == 3);
            boolean nLeft = (sector == 3 || sector == 4 || sector == 5);
            boolean nRight = (sector == 7 || sector == 0 || sector == 1);
            updateDirections(nUp, nDown, nLeft, nRight);
        }
        invalidate();
    }

    private void updateDirections(boolean nUp, boolean nDown, boolean nLeft, boolean nRight) {
        if (listener == null) {
            curUp = nUp;
            curDown = nDown;
            curLeft = nLeft;
            curRight = nRight;
            return;
        }
        // Release deactivated keys before pressing newly activated keys
        if (curUp && !nUp && upSpec != null) listener.onDirectionKeyUp(upSpec);
        if (curDown && !nDown && downSpec != null) listener.onDirectionKeyUp(downSpec);
        if (curLeft && !nLeft && leftSpec != null) listener.onDirectionKeyUp(leftSpec);
        if (curRight && !nRight && rightSpec != null) listener.onDirectionKeyUp(rightSpec);

        if (!curUp && nUp && upSpec != null) listener.onDirectionKeyDown(upSpec);
        if (!curDown && nDown && downSpec != null) listener.onDirectionKeyDown(downSpec);
        if (!curLeft && nLeft && leftSpec != null) listener.onDirectionKeyDown(leftSpec);
        if (!curRight && nRight && rightSpec != null) listener.onDirectionKeyDown(rightSpec);

        curUp = nUp;
        curDown = nDown;
        curLeft = nLeft;
        curRight = nRight;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) return;

        float cx = w / 2f;
        float cy = h / 2f;
        float stroke = moveMode ? dp(2) : Math.max(1f, dp(1));
        float outerR = Math.min(cx, cy) - stroke - 1f;
        float knobR = outerR * 0.35f;

        float alphaFactor = opacityPct / 100f;
        int baseAlpha = Math.round(175 * alphaFactor);
        int borderAlpha = Math.min(255, Math.round(220 * Math.max(0.45f, alphaFactor)));
        int guideAlpha = Math.round(90 * Math.max(0.4f, alphaFactor));

        // 1. Base outer disk
        basePaint.setColor(withAlpha(COL_BASE, baseAlpha));
        canvas.drawCircle(cx, cy, outerR, basePaint);

        // 2. Outer border
        borderPaint.setStrokeWidth(stroke);
        borderPaint.setColor(moveMode ? COL_MOVE_BORDER : withAlpha(COL_BORDER, borderAlpha));
        canvas.drawCircle(cx, cy, outerR, borderPaint);

        // 3. Subtle deadzone ring & 8-way diagonal tick marks
        guidePaint.setStrokeWidth(Math.max(1f, dp(1) * 0.8f));
        guidePaint.setColor(withAlpha(COL_BORDER, guideAlpha));
        canvas.drawCircle(cx, cy, outerR * DEADZONE_RATIO, guidePaint);
        for (int i = 0; i < 8; i++) {
            double rad = Math.toRadians(i * 45.0);
            float inner = outerR * ((i % 2 == 0) ? 0.88f : 0.91f);
            float outer = outerR * 0.98f;
            canvas.drawLine(
                    cx + (float) (Math.cos(rad) * inner),
                    cy + (float) (Math.sin(rad) * inner),
                    cx + (float) (Math.cos(rad) * outer),
                    cy + (float) (Math.sin(rad) * outer),
                    guidePaint);
        }

        // 4. Cardinal direction labels (W/A/S/D or ↑/←/↓/→)
        float textSize = Math.max(dp(10), outerR * 0.22f);
        labelPaint.setTextSize(textSize);
        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        float textBaselineOffset = -(fm.ascent + fm.descent) / 2f;
        float labelDist = outerR * 0.72f;

        String upTxt = mappingMode == FloatingKeyConfig.JOYSTICK_ARROWS ? "↑" : "W";
        String dnTxt = mappingMode == FloatingKeyConfig.JOYSTICK_ARROWS ? "↓" : "S";
        String ltTxt = mappingMode == FloatingKeyConfig.JOYSTICK_ARROWS ? "←" : "A";
        String rtTxt = mappingMode == FloatingKeyConfig.JOYSTICK_ARROWS ? "→" : "D";

        int idleTxtAlpha = Math.max(110, Math.round(215 * Math.max(0.55f, alphaFactor)));
        drawDirLabel(canvas, upTxt, cx, cy - labelDist + textBaselineOffset, curUp, idleTxtAlpha);
        drawDirLabel(canvas, dnTxt, cx, cy + labelDist + textBaselineOffset, curDown, idleTxtAlpha);
        drawDirLabel(canvas, ltTxt, cx - labelDist, cy + textBaselineOffset, curLeft, idleTxtAlpha);
        drawDirLabel(canvas, rtTxt, cx + labelDist, cy + textBaselineOffset, curRight, idleTxtAlpha);

        // 5. Movable inner thumb knob
        float kx = cx + knobOffsetX;
        float ky = cy + knobOffsetY;
        boolean anyDir = curUp || curDown || curLeft || curRight;
        int knobAlpha = activeTouch
                ? Math.min(255, Math.round(235 * Math.max(0.75f, alphaFactor)))
                : Math.round(200 * Math.max(0.55f, alphaFactor));
        knobPaint.setColor(withAlpha(anyDir ? COL_KNOB_ACTIVE : COL_KNOB_IDLE, knobAlpha));
        canvas.drawCircle(kx, ky, knobR, knobPaint);

        knobRimPaint.setStrokeWidth(Math.max(1f, dp(1.5f)));
        knobRimPaint.setColor(withAlpha(anyDir ? COL_KNOB_RIM : COL_BORDER,
                activeTouch ? 255 : borderAlpha));
        canvas.drawCircle(kx, ky, knobR, knobRimPaint);
    }

    private void drawDirLabel(Canvas canvas, String text, float x, float y, boolean active, int idleAlpha) {
        labelPaint.setColor(active ? COL_TEXT_ACTIVE : withAlpha(COL_TEXT_IDLE, idleAlpha));
        canvas.drawText(text, x, y, labelPaint);
    }

    private static int withAlpha(int rgb, int alpha) {
        int a = Math.max(0, Math.min(255, alpha));
        return Color.argb(a, Color.red(rgb), Color.green(rgb), Color.blue(rgb));
    }

    private float dp(float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }
}
