package com.droiddeck.keybridge;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Manages individual TYPE_APPLICATION_OVERLAY floating key buttons, a compact
 * draggable control pill, and a non-focusable in-place quick config panel.
 *
 * Each key button lives in its own lightweight overlay window so multiple
 * fingers can press and hold different keys simultaneously without blocking
 * touches to the DroidDeck desktop canvas beneath.
 */
public class FloatingOverlayController {

    public interface Callback {
        void onFloatingKeyDown(FloatingKeyConfig.KeySpec spec);
        void onFloatingKeyUp(FloatingKeyConfig.KeySpec spec);
        void onRestoreFullKeyboard();
        void onCloseFloatingAndHide();
        boolean isInputConnected();
        boolean isDirectMode();
    }

    private static final String HANDLE_POS_ID = "__control_handle__";
    private static final String HANDLE_MINI_POS_ID = "__control_handle_mini__";

    // Palette matching DroidDeck dark theme
    private static final int COL_BTN_BASE = 0xFF1A2030;
    private static final int COL_BTN_BORDER = 0xFF5D7094;
    private static final int COL_BTN_PRESSED = 0xFF2F6FED;
    private static final int COL_BTN_PRESSED_BORDER = 0xFF9AC0FF;
    private static final int COL_BTN_MOVE_BORDER = 0xFF00C8FF;
    private static final int COL_HANDLE_BG = 0xD8141923;
    private static final int COL_HANDLE_BORDER = 0xFF39445C;
    private static final int COL_PANEL_BG = 0xF2141924;
    private static final int COL_CHIP_OFF = 0xFF22293A;
    private static final int COL_CHIP_ON = 0xFF2F6FED;
    private static final int COL_SAVE_ON = 0xFF1E7E48;
    private static final int COL_SAVE_DISABLED = 0xFF262C38;
    private static final int COL_DANGER = 0xFF6B2832;
    private static final int COL_TEXT = 0xFFECEFF4;
    private static final int COL_TEXT_DIM = 0xFFA5B0C4;
    private static final int COL_DOT_DD = 0xFF2ECC71;
    private static final int COL_DOT_STD = 0xFFF39C12;
    private static final int COL_DOT_DISCONNECTED = 0xFFE74C3C;

    private final Context appCtx;
    private final WindowManager wm;
    private final Callback callback;

    private boolean showing = false;
    private boolean moveMode = false;
    private boolean handleCollapsed = false;
    private boolean currentLandscape = false;

    private final List<FloatingKeyConfig.KeySpec> activeKeys = new ArrayList<>();
    private int activeJoystickMode = FloatingKeyConfig.JOYSTICK_OFF;
    private final List<KeyWindowHolder> keyHolders = new ArrayList<>();
    private final Set<FloatingKeyConfig.KeySpec> heldKeys = new LinkedHashSet<>();

    private FloatingJoystickView joystickView;
    private WindowManager.LayoutParams joystickLp;

    private View handleView;
    private WindowManager.LayoutParams handleLp;
    private View statusDotView;
    private TextView lockBtnView;
    private TextView gearBtnView;

    private View configPanelView;
    private TextView panelTitleView;
    private TextView panelSavePresetBtn;
    private TextView panelSizeLabel;
    private TextView panelOpacityLabel;
    private TextView panelJoySizeLabel;
    private TextView joyOffChip;
    private TextView joyWasdChip;
    private TextView joyArrowsChip;
    private LinearLayout customPresetsContainer;
    private final Map<String, TextView> pickerChipViews = new HashMap<>();

    private static final class KeyWindowHolder {
        final FloatingKeyConfig.KeySpec spec;
        final TextView view;
        final WindowManager.LayoutParams lp;
        boolean pressed = false;

        KeyWindowHolder(FloatingKeyConfig.KeySpec spec, TextView view, WindowManager.LayoutParams lp) {
            this.spec = spec;
            this.view = view;
            this.lp = lp;
        }
    }

    public FloatingOverlayController(Context context, Callback callback) {
        this.appCtx = context.getApplicationContext();
        this.wm = (WindowManager) this.appCtx.getSystemService(Context.WINDOW_SERVICE);
        this.callback = callback;
    }

    public boolean isShowing() {
        return showing;
    }

    public void show(boolean isLandscape) {
        if (wm == null) return;
        this.currentLandscape = isLandscape;
        if (showing) {
            rebuildKeyWindows();
            rebuildJoystickWindow();
            refreshHandleState();
            return;
        }
        showing = true;
        moveMode = false;
        handleCollapsed = false;
        activeKeys.clear();
        activeKeys.addAll(FloatingKeyConfig.loadKeys(appCtx));
        activeJoystickMode = FloatingKeyConfig.getJoystickMode(appCtx);
        buildAndAddHandle();
        rebuildKeyWindows();
        rebuildJoystickWindow();
        refreshHandleState();
    }

    public void hide() {
        releaseAllHeldKeys();
        closeConfigPanel();
        removeAllKeyWindows();
        removeJoystickWindow();
        removeHandle();
        showing = false;
        moveMode = false;
        handleCollapsed = false;
    }

    public void onOrientationChanged(boolean isLandscape) {
        if (!showing) return;
        this.currentLandscape = isLandscape;
        releaseAllHeldKeys();
        closeConfigPanel();
        removeHandle();
        buildAndAddHandle();
        rebuildKeyWindows();
        rebuildJoystickWindow();
        refreshHandleState();
    }

    public void refreshConnectionIndicator() {
        if (!showing || statusDotView == null) return;
        int dotColor;
        if (!callback.isInputConnected()) {
            dotColor = COL_DOT_DISCONNECTED;
        } else if (callback.isDirectMode()) {
            dotColor = COL_DOT_DD;
        } else {
            dotColor = COL_DOT_STD;
        }
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(dotColor);
        statusDotView.setBackground(d);
    }

    public void releaseAllHeldKeys() {
        if (joystickView != null) {
            joystickView.releaseAll();
        }
        if (heldKeys.isEmpty()) return;
        List<FloatingKeyConfig.KeySpec> snapshot = new ArrayList<>(heldKeys);
        heldKeys.clear();
        for (FloatingKeyConfig.KeySpec spec : snapshot) {
            callback.onFloatingKeyUp(spec);
        }
        for (KeyWindowHolder h : keyHolders) {
            if (h.pressed) {
                h.pressed = false;
                applyKeyVisual(h);
            }
        }
    }

    // ==================== Floating Key Windows ====================

    private void rebuildKeyWindows() {
        releaseAllHeldKeys();
        removeAllKeyWindows();
        if (!showing || wm == null) return;

        boolean isLandscape = isLandscape();
        int[] screen = getScreenSize();
        int screenW = screen[0];
        int screenH = screen[1];

        List<FloatingKeyConfig.KeySpec> specs = activeKeys;
        int sizeDp = FloatingKeyConfig.getButtonSizeDp(appCtx);
        int sizePx = dp(sizeDp);

        for (int i = 0; i < specs.size(); i++) {
            FloatingKeyConfig.KeySpec spec = specs.get(i);
            int[] saved = FloatingKeyConfig.loadPosition(appCtx, isLandscape, spec.id);
            int x;
            int y;
            if (saved != null) {
                x = clamp(saved[0], 0, Math.max(0, screenW - sizePx));
                y = clamp(saved[1], 0, Math.max(0, screenH - sizePx));
            } else {
                int[] def = computeDefaultKeyPosition(i, specs.size(), sizePx, screenW, screenH, isLandscape);
                x = def[0];
                y = def[1];
            }

            TextView tv = new TextView(appCtx);
            tv.setText(spec.label);
            tv.setTextColor(COL_TEXT);
            tv.setGravity(Gravity.CENTER);
            tv.setAllCaps(false);
            tv.setSingleLine(true);
            tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            float sp = spec.label.length() <= 1
                    ? Math.max(14f, sizeDp * 0.34f)
                    : (spec.label.length() <= 2 ? Math.max(12f, sizeDp * 0.27f) : Math.max(10f, sizeDp * 0.22f));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);

            WindowManager.LayoutParams lp = makeOverlayParams(sizePx, sizePx, x, y);
            KeyWindowHolder holder = new KeyWindowHolder(spec, tv, lp);
            applyKeyVisual(holder);
            attachKeyTouchListener(holder, isLandscape);

            try {
                wm.addView(tv, lp);
                keyHolders.add(holder);
            } catch (Exception e) {
                // Ignore if overlay permission was revoked mid-session
            }
        }
    }

    private void removeAllKeyWindows() {
        for (KeyWindowHolder h : keyHolders) {
            safeRemoveView(h.view);
        }
        keyHolders.clear();
    }

    private void attachKeyTouchListener(KeyWindowHolder holder, boolean isLandscape) {
        final float[] downRaw = new float[2];
        final int[] startPos = new int[2];

        holder.view.setOnTouchListener((v, event) -> {
            if (moveMode) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        downRaw[0] = event.getRawX();
                        downRaw[1] = event.getRawY();
                        startPos[0] = holder.lp.x;
                        startPos[1] = holder.lp.y;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int[] screen = getScreenSize();
                        int nx = startPos[0] + Math.round(event.getRawX() - downRaw[0]);
                        int ny = startPos[1] + Math.round(event.getRawY() - downRaw[1]);
                        holder.lp.x = clamp(nx, 0, Math.max(0, screen[0] - holder.lp.width));
                        holder.lp.y = clamp(ny, 0, Math.max(0, screen[1] - holder.lp.height));
                        safeUpdateView(holder.view, holder.lp);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        FloatingKeyConfig.savePosition(appCtx, isLandscape, holder.spec.id, holder.lp.x, holder.lp.y);
                        return true;
                    default:
                        return false;
                }
            } else {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        if (!holder.pressed) {
                            holder.pressed = true;
                            heldKeys.add(holder.spec);
                            applyKeyVisual(holder);
                            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                            callback.onFloatingKeyDown(holder.spec);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (holder.pressed) {
                            holder.pressed = false;
                            heldKeys.remove(holder.spec);
                            applyKeyVisual(holder);
                            callback.onFloatingKeyUp(holder.spec);
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private void applyKeyVisual(KeyWindowHolder holder) {
        int opacityPct = FloatingKeyConfig.getOpacityPercent(appCtx);
        float alphaFactor = opacityPct / 100f;
        int fillAlpha = holder.pressed
                ? Math.min(255, Math.round(235 * Math.max(0.75f, alphaFactor)))
                : Math.round(210 * alphaFactor);
        int borderAlpha = holder.pressed
                ? 255
                : Math.min(255, Math.round(220 * Math.max(0.45f, alphaFactor)));

        int fillColor = withAlpha(holder.pressed ? COL_BTN_PRESSED : COL_BTN_BASE, fillAlpha);
        int borderColor;
        int strokePx;
        if (moveMode) {
            borderColor = COL_BTN_MOVE_BORDER;
            strokePx = dp(2);
        } else if (holder.pressed) {
            borderColor = withAlpha(COL_BTN_PRESSED_BORDER, borderAlpha);
            strokePx = dp(2);
        } else {
            borderColor = withAlpha(COL_BTN_BORDER, borderAlpha);
            strokePx = Math.max(1, dp(1));
        }

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fillColor);
        bg.setCornerRadius(holder.lp.width / 2f);
        bg.setStroke(strokePx, borderColor);
        holder.view.setBackground(bg);

        int textAlpha = holder.pressed ? 255 : Math.max(120, Math.round(255 * Math.max(0.55f, alphaFactor)));
        holder.view.setTextColor(withAlpha(COL_TEXT, textAlpha));
        float scale = holder.pressed ? 0.92f : 1.0f;
        holder.view.setScaleX(scale);
        holder.view.setScaleY(scale);
    }

    private void refreshAllKeyVisuals() {
        for (KeyWindowHolder h : keyHolders) {
            applyKeyVisual(h);
        }
        if (joystickView != null) {
            joystickView.setOpacityPercent(FloatingKeyConfig.getOpacityPercent(appCtx));
            joystickView.setMoveMode(moveMode);
        }
    }

    // ==================== 8-Way Virtual Joystick Window ====================

    private void rebuildJoystickWindow() {
        removeJoystickWindow();
        if (!showing || wm == null || activeJoystickMode == FloatingKeyConfig.JOYSTICK_OFF) {
            return;
        }

        boolean isLandscape = isLandscape();
        int[] screen = getScreenSize();
        int[] safe = getSafeInsets();
        int sizePx = dp(FloatingKeyConfig.getJoystickSizeDp(appCtx));

        int[] saved = FloatingKeyConfig.loadPosition(appCtx, isLandscape, FloatingKeyConfig.JOYSTICK_POS_ID);
        int x;
        int y;
        if (saved != null) {
            x = clamp(saved[0], 0, Math.max(0, screen[0] - sizePx));
            y = clamp(saved[1], 0, Math.max(0, screen[1] - sizePx));
        } else {
            x = clamp(safe[0] + dp(isLandscape ? 28 : 20), 0, Math.max(0, screen[0] - sizePx));
            y = clamp(screen[1] - safe[3] - dp(isLandscape ? 24 : 56) - sizePx,
                    0, Math.max(0, screen[1] - sizePx));
        }

        FloatingJoystickView stick = new FloatingJoystickView(appCtx,
                new FloatingJoystickView.DirectionListener() {
                    @Override
                    public void onDirectionKeyDown(FloatingKeyConfig.KeySpec spec) {
                        callback.onFloatingKeyDown(spec);
                    }

                    @Override
                    public void onDirectionKeyUp(FloatingKeyConfig.KeySpec spec) {
                        callback.onFloatingKeyUp(spec);
                    }
                });
        stick.setMappingMode(activeJoystickMode);
        stick.setOpacityPercent(FloatingKeyConfig.getOpacityPercent(appCtx));
        stick.setMoveMode(moveMode);

        WindowManager.LayoutParams lp = makeOverlayParams(sizePx, sizePx, x, y);
        final float[] downRaw = new float[2];
        final int[] startPos = new int[2];
        stick.setOnTouchListener((v, event) -> {
            if (moveMode) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        downRaw[0] = event.getRawX();
                        downRaw[1] = event.getRawY();
                        startPos[0] = lp.x;
                        startPos[1] = lp.y;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int[] sc = getScreenSize();
                        int nx = startPos[0] + Math.round(event.getRawX() - downRaw[0]);
                        int ny = startPos[1] + Math.round(event.getRawY() - downRaw[1]);
                        lp.x = clamp(nx, 0, Math.max(0, sc[0] - lp.width));
                        lp.y = clamp(ny, 0, Math.max(0, sc[1] - lp.height));
                        safeUpdateView(stick, lp);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        FloatingKeyConfig.savePosition(appCtx, isLandscape,
                                FloatingKeyConfig.JOYSTICK_POS_ID, lp.x, lp.y);
                        return true;
                    default:
                        return false;
                }
            } else {
                return stick.handleStickTouch(event);
            }
        });

        try {
            wm.addView(stick, lp);
            joystickView = stick;
            joystickLp = lp;
        } catch (Exception ignored) {
            joystickView = null;
            joystickLp = null;
        }
    }

    private void removeJoystickWindow() {
        if (joystickView != null) {
            joystickView.releaseAll();
            safeRemoveView(joystickView);
            joystickView = null;
            joystickLp = null;
        }
    }

    /**
     * Arranges buttons cleanly along screen edges (split left/right when >= 4 keys)
     * so the central desktop viewport stays completely unobstructed.
     */
    private int[] computeDefaultKeyPosition(int index, int total, int sizePx,
                                            int screenW, int screenH, boolean isLandscape) {
        int marginX = dp(isLandscape ? 22 : 16);
        int marginBottom = dp(isLandscape ? 22 : 48);
        int gap = dp(12);

        if (total <= 3) {
            // Compact vertical/horizontal cluster near bottom-right
            int x = screenW - marginX - sizePx - (total - 1 - index) * (sizePx + gap);
            int y = screenH - marginBottom - sizePx;
            return new int[]{clamp(x, 0, screenW - sizePx), clamp(y, 0, screenH - sizePx)};
        }

        int leftCount = total / 2;
        if (index < leftCount) {
            // Left thumb ergonomic cluster (2 columns max)
            int col = index % 2;
            int row = index / 2;
            int rows = (leftCount + 1) / 2;
            int x = marginX + col * (sizePx + gap);
            int y = screenH - marginBottom - (rows - row) * sizePx - (rows - 1 - row) * gap;
            return new int[]{clamp(x, 0, screenW - sizePx), clamp(y, 0, screenH - sizePx)};
        } else {
            // Right thumb ergonomic cluster (2 columns max)
            int rIdx = index - leftCount;
            int rightCount = total - leftCount;
            int col = rIdx % 2;
            int row = rIdx / 2;
            int rows = (rightCount + 1) / 2;
            int x = screenW - marginX - (2 - col) * sizePx - (1 - col) * gap;
            int y = screenH - marginBottom - (rows - row) * sizePx - (rows - 1 - row) * gap;
            return new int[]{clamp(x, 0, screenW - sizePx), clamp(y, 0, screenH - sizePx)};
        }
    }

    // ==================== Mini Floating Control Handle ====================

    private void buildAndAddHandle() {
        removeHandle();
        if (wm == null) return;

        if (handleCollapsed) {
            buildAndAddCollapsedHandle();
            return;
        }

        boolean isLandscape = isLandscape();
        int[] screen = getScreenSize();

        LinearLayout pill = new LinearLayout(appCtx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dp(6);
        int padV = dp(4);
        pill.setPadding(padH, padV, padH, padV);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COL_HANDLE_BG);
        bg.setCornerRadius(dp(18));
        bg.setStroke(1, COL_HANDLE_BORDER);
        pill.setBackground(bg);

        // Drag grip + connection status dot
        LinearLayout grip = new LinearLayout(appCtx);
        grip.setOrientation(LinearLayout.HORIZONTAL);
        grip.setGravity(Gravity.CENTER_VERTICAL);
        grip.setPadding(dp(8), dp(6), dp(8), dp(6));

        statusDotView = new View(appCtx);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.rightMargin = dp(4);
        statusDotView.setLayoutParams(dotLp);
        grip.addView(statusDotView);

        TextView gripText = new TextView(appCtx);
        gripText.setText("⋮⋮");
        gripText.setTextColor(COL_TEXT_DIM);
        gripText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        grip.addView(gripText);
        pill.addView(grip);

        // 1. Restore full keyboard button
        TextView kbBtn = makeHandleButton("⌨", "返回键盘");
        kbBtn.setOnClickListener(v -> callback.onRestoreFullKeyboard());
        pill.addView(kbBtn);

        // 2. Lock / Drag mode toggle
        lockBtnView = makeHandleButton("🔒", "拖动位置");
        lockBtnView.setOnClickListener(v -> {
            moveMode = !moveMode;
            if (moveMode) {
                releaseAllHeldKeys();
                toast("已解锁：拖动各悬浮键调整位置，完成后点 ✋ 锁定");
            } else {
                toast("已锁定：进入悬浮按键操控模式");
            }
            refreshHandleState();
            refreshAllKeyVisuals();
        });
        pill.addView(lockBtnView);

        // 3. In-place quick config panel toggle
        gearBtnView = makeHandleButton("⚙", "按键设置");
        gearBtnView.setOnClickListener(v -> {
            if (configPanelView != null) {
                closeConfigPanel();
            } else {
                openConfigPanel();
            }
            refreshHandleState();
        });
        pill.addView(gearBtnView);

        // 4. Hide top bar into tiny translucent corner dot
        TextView collapseBtn = makeHandleButton("▴", "隐藏顶栏");
        collapseBtn.setOnClickListener(v -> {
            handleCollapsed = true;
            if (moveMode) {
                moveMode = false;
                refreshAllKeyVisuals();
            }
            closeConfigPanel();
            buildAndAddHandle();
            toast("已隐藏顶栏，轻点角落半透明小圆点可随时恢复");
        });
        pill.addView(collapseBtn);

        // 5. Close floating mode & hide IME
        TextView closeBtn = makeHandleButton("✕", "关闭悬浮");
        closeBtn.setOnClickListener(v -> callback.onCloseFloatingAndHide());
        pill.addView(closeBtn);

        int[] safe = getSafeInsets();
        int minSafeLeft = safe[0] + dp(8);
        int minSafeRight = safe[2] + dp(8);
        int minSafeTop = Math.max(safe[1] + dp(10), dp(isLandscape ? 44 : 50));

        int[] saved = FloatingKeyConfig.loadPosition(appCtx, isLandscape, HANDLE_POS_ID);
        int estW = dp(242);
        int maxX = Math.max(minSafeLeft, screen[0] - estW - minSafeRight);
        int maxY = Math.max(minSafeTop, screen[1] - dp(48) - safe[3]);
        int defX = clamp((screen[0] - estW) / 2, minSafeLeft, maxX);
        int defY = minSafeTop;
        int x = saved != null ? clamp(saved[0], minSafeLeft, maxX) : defX;
        int y = saved != null ? clamp(saved[1], minSafeTop, maxY) : defY;

        handleLp = makeOverlayParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                x, y);

        // Allow dragging the handle via the grip area
        final float[] downRaw = new float[2];
        final int[] startPos = new int[2];
        final boolean[] dragged = {false};
        grip.setOnTouchListener((v, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    downRaw[0] = e.getRawX();
                    downRaw[1] = e.getRawY();
                    startPos[0] = handleLp.x;
                    startPos[1] = handleLp.y;
                    dragged[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - downRaw[0];
                    float dy = e.getRawY() - downRaw[1];
                    if (Math.abs(dx) > dp(3) || Math.abs(dy) > dp(3)) {
                        dragged[0] = true;
                    }
                    int[] sc = getScreenSize();
                    int[] sf = getSafeInsets();
                    int dragMinLeft = sf[0] + dp(6);
                    int dragMinTop = Math.max(sf[1] + dp(10), dp(isLandscape ? 44 : 50));
                    int w = Math.max(dp(140), pill.getWidth());
                    int h = Math.max(dp(40), pill.getHeight());
                    int dragMaxX = Math.max(dragMinLeft, sc[0] - w - sf[2] - dp(6));
                    int dragMaxY = Math.max(dragMinTop, sc[1] - h - sf[3] - dp(6));
                    handleLp.x = clamp(startPos[0] + Math.round(dx), dragMinLeft, dragMaxX);
                    handleLp.y = clamp(startPos[1] + Math.round(dy), dragMinTop, dragMaxY);
                    safeUpdateView(handleView, handleLp);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragged[0]) {
                        FloatingKeyConfig.savePosition(appCtx, isLandscape, HANDLE_POS_ID, handleLp.x, handleLp.y);
                    } else if (!callback.isInputConnected()) {
                        toast("输入通道未连接，请在 DroidDeck 中呼出键盘");
                    } else {
                        toast(callback.isDirectMode() ? "DD硬件直通已连接" : "标准模式已连接");
                    }
                    return true;
                default:
                    return false;
            }
        });

        handleView = pill;
        try {
            wm.addView(handleView, handleLp);
        } catch (Exception ignored) {
        }
    }

    /**
     * Ultra-minimal translucent corner dot shown when the top control bar is hidden.
     * Tap once to restore the full control bar; drag to relocate anywhere within safe bounds.
     */
    private void buildAndAddCollapsedHandle() {
        boolean isLandscape = isLandscape();
        int[] screen = getScreenSize();
        int[] safe = getSafeInsets();
        int size = dp(26);

        int minSafeLeft = safe[0] + dp(6);
        int minSafeRight = safe[2] + dp(6);
        int minSafeTop = Math.max(safe[1] + dp(10), dp(isLandscape ? 44 : 50));
        int maxX = Math.max(minSafeLeft, screen[0] - size - minSafeRight);
        int maxY = Math.max(minSafeTop, screen[1] - size - safe[3] - dp(6));

        int[] saved = FloatingKeyConfig.loadPosition(appCtx, isLandscape, HANDLE_MINI_POS_ID);
        int x = saved != null ? clamp(saved[0], minSafeLeft, maxX) : maxX;
        int y = saved != null ? clamp(saved[1], minSafeTop, maxY) : minSafeTop;

        TextView dot = new TextView(appCtx);
        dot.setText("▾");
        dot.setContentDescription("显示顶栏");
        dot.setTextColor(0x99ECEFF4);
        dot.setGravity(Gravity.CENTER);
        dot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x48141923);
        bg.setCornerRadius(size / 2f);
        bg.setStroke(1, 0x665D7094);
        dot.setBackground(bg);

        handleLp = makeOverlayParams(size, size, x, y);

        final float[] downRaw = new float[2];
        final int[] startPos = new int[2];
        final boolean[] dragged = {false};
        dot.setOnTouchListener((v, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    downRaw[0] = e.getRawX();
                    downRaw[1] = e.getRawY();
                    startPos[0] = handleLp.x;
                    startPos[1] = handleLp.y;
                    dragged[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - downRaw[0];
                    float dy = e.getRawY() - downRaw[1];
                    if (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4)) {
                        dragged[0] = true;
                    }
                    if (dragged[0]) {
                        int[] sc = getScreenSize();
                        int[] sf = getSafeInsets();
                        int dMinL = sf[0] + dp(6);
                        int dMinT = Math.max(sf[1] + dp(10), dp(isLandscape ? 44 : 50));
                        int dMaxX = Math.max(dMinL, sc[0] - size - sf[2] - dp(6));
                        int dMaxY = Math.max(dMinT, sc[1] - size - sf[3] - dp(6));
                        handleLp.x = clamp(startPos[0] + Math.round(dx), dMinL, dMaxX);
                        handleLp.y = clamp(startPos[1] + Math.round(dy), dMinT, dMaxY);
                        safeUpdateView(handleView, handleLp);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (dragged[0]) {
                        FloatingKeyConfig.savePosition(appCtx, isLandscape, HANDLE_MINI_POS_ID, handleLp.x, handleLp.y);
                    } else {
                        handleCollapsed = false;
                        buildAndAddHandle();
                        refreshHandleState();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    return true;
                default:
                    return false;
            }
        });

        handleView = dot;
        try {
            wm.addView(handleView, handleLp);
        } catch (Exception ignored) {
        }
    }

    private TextView makeHandleButton(String symbol, String contentDesc) {
        TextView tv = new TextView(appCtx);
        tv.setText(symbol);
        tv.setContentDescription(contentDesc);
        tv.setTextColor(COL_TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        int size = dp(34);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.leftMargin = dp(5);
        tv.setLayoutParams(lp);
        setChipBg(tv, COL_CHIP_OFF, dp(17));
        return tv;
    }

    private void refreshHandleState() {
        refreshConnectionIndicator();
        if (lockBtnView != null) {
            lockBtnView.setText(moveMode ? "✋" : "🔒");
            setChipBg(lockBtnView, moveMode ? COL_CHIP_ON : COL_CHIP_OFF, dp(17));
        }
        if (gearBtnView != null) {
            setChipBg(gearBtnView, configPanelView != null ? COL_CHIP_ON : COL_CHIP_OFF, dp(17));
        }
    }

    private void removeHandle() {
        if (handleView != null) {
            safeRemoveView(handleView);
            handleView = null;
            handleLp = null;
            statusDotView = null;
            lockBtnView = null;
            gearBtnView = null;
        }
    }

    // ==================== Non-Focusable In-Place Quick Config Panel ====================

    private void openConfigPanel() {
        closeConfigPanel();
        if (wm == null) return;
        releaseAllHeldKeys();
        pickerChipViews.clear();

        int[] screen = getScreenSize();
        int[] safe = getSafeInsets();
        boolean isLandscape = isLandscape();
        int safeTop = Math.max(safe[1] + dp(10), dp(isLandscape ? 44 : 50));
        int availW = screen[0] - safe[0] - safe[2] - dp(24);
        int availH = screen[1] - safeTop - safe[3] - dp(16);
        int panelW = Math.min(dp(isLandscape ? 460 : 330), Math.max(dp(240), availW));
        int panelMaxH = Math.min(dp(isLandscape ? 260 : 420), Math.max(dp(180), availH));

        LinearLayout card = new LinearLayout(appCtx);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = dp(12);
        card.setPadding(p, dp(10), p, dp(10));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(COL_PANEL_BG);
        cardBg.setCornerRadius(dp(12));
        cardBg.setStroke(1, COL_HANDLE_BORDER);
        card.setBackground(cardBg);

        // Header row
        LinearLayout header = new LinearLayout(appCtx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        panelTitleView = new TextView(appCtx);
        panelTitleView.setTextColor(COL_TEXT);
        panelTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        panelTitleView.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        panelTitleView.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(panelTitleView);

        panelSavePresetBtn = makePanelActionBtn("+ 存预设", COL_SAVE_ON);
        LinearLayout.LayoutParams splp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        splp.rightMargin = dp(6);
        panelSavePresetBtn.setLayoutParams(splp);
        panelSavePresetBtn.setOnClickListener(v -> {
            if (!hasAnyActiveControl()) {
                toast("当前未显示任何按键或摇杆，至少保留 1 项才能保存预设");
                return;
            }
            FloatingKeyConfig.Preset saved = FloatingKeyConfig.saveCustomPreset(
                    appCtx, null, activeKeys, activeJoystickMode);
            if (saved != null) {
                rebuildCustomPresetsSection();
                toast("已保存预设：" + saved.name);
            }
        });
        header.addView(panelSavePresetBtn);

        TextView doneBtn = makePanelActionBtn("完成", COL_CHIP_ON);
        doneBtn.setOnClickListener(v -> {
            closeConfigPanel();
            refreshHandleState();
        });
        header.addView(doneBtn);
        card.addView(header);

        // Scrollable body
        ScrollView scroll = new ScrollView(appCtx);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, panelMaxH - dp(86));
        slp.topMargin = dp(8);
        scroll.setLayoutParams(slp);

        LinearLayout body = new LinearLayout(appCtx);
        body.setOrientation(LinearLayout.VERTICAL);

        // Row A: Size & Opacity adjusters
        LinearLayout slidersRow = new LinearLayout(appCtx);
        slidersRow.setOrientation(LinearLayout.HORIZONTAL);
        slidersRow.setGravity(Gravity.CENTER_VERTICAL);

        panelSizeLabel = new TextView(appCtx);
        panelSizeLabel.setTextColor(COL_TEXT_DIM);
        panelSizeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);

        TextView sizeMinus = makeMiniStepBtn("−");
        sizeMinus.setOnClickListener(v -> {
            FloatingKeyConfig.setButtonSizeDp(appCtx, FloatingKeyConfig.getButtonSizeDp(appCtx) - 4);
            updatePanelMetricLabels();
            rebuildKeyWindows();
        });
        TextView sizePlus = makeMiniStepBtn("+");
        sizePlus.setOnClickListener(v -> {
            FloatingKeyConfig.setButtonSizeDp(appCtx, FloatingKeyConfig.getButtonSizeDp(appCtx) + 4);
            updatePanelMetricLabels();
            rebuildKeyWindows();
        });

        slidersRow.addView(sizeMinus);
        slidersRow.addView(panelSizeLabel);
        slidersRow.addView(sizePlus);

        View midSpacer = new View(appCtx);
        midSpacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        slidersRow.addView(midSpacer);

        panelOpacityLabel = new TextView(appCtx);
        panelOpacityLabel.setTextColor(COL_TEXT_DIM);
        panelOpacityLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);

        TextView opMinus = makeMiniStepBtn("−");
        opMinus.setOnClickListener(v -> {
            FloatingKeyConfig.setOpacityPercent(appCtx, FloatingKeyConfig.getOpacityPercent(appCtx) - 10);
            updatePanelMetricLabels();
            refreshAllKeyVisuals();
        });
        TextView opPlus = makeMiniStepBtn("+");
        opPlus.setOnClickListener(v -> {
            FloatingKeyConfig.setOpacityPercent(appCtx, FloatingKeyConfig.getOpacityPercent(appCtx) + 10);
            updatePanelMetricLabels();
            refreshAllKeyVisuals();
        });

        slidersRow.addView(opMinus);
        slidersRow.addView(panelOpacityLabel);
        slidersRow.addView(opPlus);
        body.addView(slidersRow);

        // Row A2: 8-way Virtual Joystick mode & size
        body.addView(makeSectionLabel("8向虚拟摇杆"));
        LinearLayout joyRow = new LinearLayout(appCtx);
        joyRow.setOrientation(LinearLayout.HORIZONTAL);
        joyRow.setGravity(Gravity.CENTER_VERTICAL);

        joyOffChip = makeJoyModeChip("关闭", FloatingKeyConfig.JOYSTICK_OFF);
        joyWasdChip = makeJoyModeChip("WASD", FloatingKeyConfig.JOYSTICK_WASD);
        joyArrowsChip = makeJoyModeChip("↑↓←→", FloatingKeyConfig.JOYSTICK_ARROWS);
        joyRow.addView(joyOffChip);
        joyRow.addView(joyWasdChip);
        joyRow.addView(joyArrowsChip);

        View joySpacer = new View(appCtx);
        joySpacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        joyRow.addView(joySpacer);

        TextView joySizeMinus = makeMiniStepBtn("−");
        joySizeMinus.setOnClickListener(v -> {
            FloatingKeyConfig.setJoystickSizeDp(appCtx, FloatingKeyConfig.getJoystickSizeDp(appCtx) - 8);
            updatePanelMetricLabels();
            rebuildJoystickWindow();
        });
        panelJoySizeLabel = new TextView(appCtx);
        panelJoySizeLabel.setTextColor(COL_TEXT_DIM);
        panelJoySizeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        TextView joySizePlus = makeMiniStepBtn("+");
        joySizePlus.setOnClickListener(v -> {
            FloatingKeyConfig.setJoystickSizeDp(appCtx, FloatingKeyConfig.getJoystickSizeDp(appCtx) + 8);
            updatePanelMetricLabels();
            rebuildJoystickWindow();
        });
        joyRow.addView(joySizeMinus);
        joyRow.addView(panelJoySizeLabel);
        joyRow.addView(joySizePlus);
        body.addView(joyRow);

        updatePanelMetricLabels();

        // Row B: Saved Custom Presets
        body.addView(makeSectionLabel("已保存预设（含按键、位置与尺寸）"));
        customPresetsContainer = new LinearLayout(appCtx);
        customPresetsContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(customPresetsContainer);
        rebuildCustomPresetsSection();

        // Row C: Letter & Number & Special key toggles
        body.addView(makeSectionLabel("字母键（点击添加 / 移除）"));
        addKeyPickerGrid(body, new String[]{
                "a", "b", "c", "d", "e", "f", "g", "h", "i",
                "j", "k", "l", "m", "n", "o", "p", "q", "r",
                "s", "t", "u", "v", "w", "x", "y", "z"
        }, 9);

        body.addView(makeSectionLabel("常用功能 / 方向 / 数字"));
        addKeyPickerGrid(body, new String[]{
                "up", "down", "left", "right", "space", "enter", "esc", "tab",
                "shift", "ctrl", "alt", "bs", "del", "pgup", "pgdn", "home",
                "1", "2", "3", "4", "5", "6", "7", "8", "9", "0"
        }, 7);

        scroll.addView(body);
        card.addView(scroll);

        // Footer actions
        LinearLayout footer = new LinearLayout(appCtx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(8);
        footer.setLayoutParams(flp);

        TextView clearKeysBtn = makePanelActionBtn("清空键位", COL_DANGER);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = dp(6);
        clearKeysBtn.setLayoutParams(clp);
        clearKeysBtn.setOnClickListener(v -> {
            activeKeys.clear();
            activeJoystickMode = FloatingKeyConfig.JOYSTICK_OFF;
            rebuildKeyWindows();
            rebuildJoystickWindow();
            refreshPickerHighlights();
            toast("已清空所有悬浮键与摇杆（仅临时隐藏，不可保存为空预设）");
        });
        footer.addView(clearKeysBtn);

        TextView resetPosBtn = makePanelActionBtn("重置位置", COL_CHIP_OFF);
        resetPosBtn.setOnClickListener(v -> {
            FloatingKeyConfig.resetAllPositions(appCtx);
            rebuildKeyWindows();
            rebuildJoystickWindow();
            toast("已重置悬浮按键与摇杆位置");
        });
        footer.addView(resetPosBtn);

        View fSpacer = new View(appCtx);
        fSpacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        footer.addView(fSpacer);

        TextView dragNowBtn = makePanelActionBtn(moveMode ? "锁定按键" : "拖动排布", COL_CHIP_OFF);
        dragNowBtn.setOnClickListener(v -> {
            moveMode = !moveMode;
            closeConfigPanel();
            refreshHandleState();
            refreshAllKeyVisuals();
            toast(moveMode ? "已解锁：请直接拖动各悬浮键" : "已锁定：进入操控模式");
        });
        footer.addView(dragNowBtn);
        card.addView(footer);

        refreshPickerHighlights();

        int x = safe[0] + Math.max(dp(12), (screen[0] - safe[0] - safe[2] - panelW) / 2);
        int y = safeTop + Math.max(0, (availH - panelMaxH) / 2);
        WindowManager.LayoutParams lp = makeOverlayParams(panelW, ViewGroup.LayoutParams.WRAP_CONTENT, x, y);
        configPanelView = card;
        try {
            wm.addView(configPanelView, lp);
        } catch (Exception ignored) {
            configPanelView = null;
        }
    }

    private void closeConfigPanel() {
        if (configPanelView != null) {
            safeRemoveView(configPanelView);
            configPanelView = null;
            panelTitleView = null;
            panelSavePresetBtn = null;
            panelSizeLabel = null;
            panelOpacityLabel = null;
            panelJoySizeLabel = null;
            joyOffChip = null;
            joyWasdChip = null;
            joyArrowsChip = null;
            customPresetsContainer = null;
            pickerChipViews.clear();
        }
    }

    private TextView makeJoyModeChip(String label, int mode) {
        TextView tv = new TextView(appCtx);
        tv.setText(label);
        tv.setTextColor(COL_TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        tv.setPadding(dp(10), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(4);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> {
            activeJoystickMode = mode;
            if (!FloatingKeyConfig.saveActiveLayout(appCtx, activeKeys, activeJoystickMode)) {
                toast("当前 0 个悬浮控件（临时隐藏，不可保存为空预设）");
            }
            rebuildJoystickWindow();
            refreshPickerHighlights();
        });
        return tv;
    }

    private boolean hasAnyActiveControl() {
        return !activeKeys.isEmpty() || activeJoystickMode != FloatingKeyConfig.JOYSTICK_OFF;
    }

    private void rebuildCustomPresetsSection() {
        if (customPresetsContainer == null) return;
        customPresetsContainer.removeAllViews();
        List<FloatingKeyConfig.Preset> customs = FloatingKeyConfig.loadCustomPresets(appCtx);
        if (customs.isEmpty()) {
            TextView empty = new TextView(appCtx);
            empty.setText("暂无已保存预设，配好键位与位置后点击上方「+ 存预设」");
            empty.setTextColor(0xFF77839A);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            empty.setPadding(dp(2), dp(2), dp(2), dp(4));
            customPresetsContainer.addView(empty);
            return;
        }
        for (FloatingKeyConfig.Preset preset : customs) {
            LinearLayout row = new LinearLayout(appCtx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(4);
            row.setLayoutParams(rlp);

            TextView applyBtn = new TextView(appCtx);
            applyBtn.setText(preset.name + "  (" + preset.sizeDp + "dp · " + preset.opacityPct + "%)");
            applyBtn.setTextColor(COL_TEXT);
            applyBtn.setSingleLine(true);
            applyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            applyBtn.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            applyBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
            setChipBg(applyBtn, COL_CHIP_OFF, dp(6));
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            alp.rightMargin = dp(6);
            applyBtn.setLayoutParams(alp);
            applyBtn.setOnClickListener(v -> {
                List<FloatingKeyConfig.KeySpec> applied = FloatingKeyConfig.applyPreset(appCtx, preset);
                activeKeys.clear();
                activeKeys.addAll(applied);
                activeJoystickMode = preset.joystickMode;
                updatePanelMetricLabels();
                rebuildKeyWindows();
                rebuildJoystickWindow();
                refreshPickerHighlights();
                toast("已载入预设：" + preset.name);
            });
            row.addView(applyBtn);

            TextView delBtn = new TextView(appCtx);
            delBtn.setText("✕");
            delBtn.setTextColor(COL_TEXT);
            delBtn.setGravity(Gravity.CENTER);
            delBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            delBtn.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            delBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
            setChipBg(delBtn, COL_DANGER, dp(6));
            delBtn.setOnClickListener(v -> {
                FloatingKeyConfig.deleteCustomPreset(appCtx, preset.id);
                rebuildCustomPresetsSection();
                toast("已删除预设：" + preset.name);
            });
            row.addView(delBtn);

            customPresetsContainer.addView(row);
        }
    }

    private void addKeyPickerGrid(LinearLayout parent, String[] tokens, int cols) {
        LinearLayout currentRow = null;
        for (int i = 0; i < tokens.length; i++) {
            if (i % cols == 0) {
                currentRow = new LinearLayout(appCtx);
                currentRow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(4);
                currentRow.setLayoutParams(rlp);
                parent.addView(currentRow);
            }
            FloatingKeyConfig.KeySpec spec = FloatingKeyConfig.parseToken(tokens[i]);
            if (spec == null) continue;

            TextView chip = new TextView(appCtx);
            chip.setText(spec.label);
            chip.setTextColor(COL_TEXT);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, spec.label.length() > 2 ? 10.5f : 12.5f);
            chip.setPadding(0, dp(7), 0, dp(7));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.setMargins(dp(2), 0, dp(2), 0);
            chip.setLayoutParams(clp);

            final String tokenId = spec.id;
            chip.setOnClickListener(v -> {
                toggleActiveKey(tokenId);
                rebuildKeyWindows();
                refreshPickerHighlights();
            });
            pickerChipViews.put(spec.id, chip);
            currentRow.addView(chip);
        }
        // Pad final partial row for uniform chip widths
        int rem = tokens.length % cols;
        if (rem != 0 && currentRow != null) {
            for (int j = rem; j < cols; j++) {
                View spacer = new View(appCtx);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, 1, 1f);
                slp.setMargins(dp(2), 0, dp(2), 0);
                spacer.setLayoutParams(slp);
                currentRow.addView(spacer);
            }
        }
    }

    private void toggleActiveKey(String tokenId) {
        FloatingKeyConfig.KeySpec target = FloatingKeyConfig.parseToken(tokenId);
        if (target == null) return;
        int idx = -1;
        for (int i = 0; i < activeKeys.size(); i++) {
            if (activeKeys.get(i).id.equals(target.id)) {
                idx = i;
                break;
            }
        }
        if (idx >= 0) {
            activeKeys.remove(idx);
            if (!FloatingKeyConfig.saveActiveLayout(appCtx, activeKeys, activeJoystickMode)) {
                toast("当前 0 个悬浮控件（临时隐藏，不可保存为空预设）");
            }
        } else {
            activeKeys.add(target);
            FloatingKeyConfig.saveActiveLayout(appCtx, activeKeys, activeJoystickMode);
        }
    }

    private void updatePanelMetricLabels() {
        if (panelSizeLabel != null) {
            panelSizeLabel.setText(" 键 " + FloatingKeyConfig.getButtonSizeDp(appCtx) + " ");
        }
        if (panelOpacityLabel != null) {
            panelOpacityLabel.setText(" 透明 " + FloatingKeyConfig.getOpacityPercent(appCtx) + "% ");
        }
        if (panelJoySizeLabel != null) {
            panelJoySizeLabel.setText(" 径 " + FloatingKeyConfig.getJoystickSizeDp(appCtx) + " ");
        }
    }

    private void refreshPickerHighlights() {
        Set<String> activeIds = new HashSet<>();
        for (FloatingKeyConfig.KeySpec s : activeKeys) {
            activeIds.add(s.id);
        }
        for (Map.Entry<String, TextView> e : pickerChipViews.entrySet()) {
            boolean active = activeIds.contains(e.getKey());
            setChipBg(e.getValue(), active ? COL_CHIP_ON : COL_CHIP_OFF, dp(6));
        }
        if (joyOffChip != null) {
            setChipBg(joyOffChip, activeJoystickMode == FloatingKeyConfig.JOYSTICK_OFF ? COL_CHIP_ON : COL_CHIP_OFF, dp(6));
        }
        if (joyWasdChip != null) {
            setChipBg(joyWasdChip, activeJoystickMode == FloatingKeyConfig.JOYSTICK_WASD ? COL_CHIP_ON : COL_CHIP_OFF, dp(6));
        }
        if (joyArrowsChip != null) {
            setChipBg(joyArrowsChip, activeJoystickMode == FloatingKeyConfig.JOYSTICK_ARROWS ? COL_CHIP_ON : COL_CHIP_OFF, dp(6));
        }
        boolean canSave = hasAnyActiveControl();
        if (panelTitleView != null) {
            if (!canSave) {
                panelTitleView.setText("悬浮配置（空 · 不可保存）");
            } else {
                String joyTxt = activeJoystickMode == FloatingKeyConfig.JOYSTICK_WASD
                        ? "摇杆WASD + "
                        : (activeJoystickMode == FloatingKeyConfig.JOYSTICK_ARROWS ? "摇杆方向 + " : "");
                panelTitleView.setText("悬浮配置（" + joyTxt + activeKeys.size() + " 键）");
            }
        }
        if (panelSavePresetBtn != null) {
            setChipBg(panelSavePresetBtn, canSave ? COL_SAVE_ON : COL_SAVE_DISABLED, dp(6));
            panelSavePresetBtn.setTextColor(canSave ? COL_TEXT : 0xFF6B758A);
        }
    }

    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(appCtx);
        tv.setText(text);
        tv.setTextColor(COL_TEXT_DIM);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView makeMiniStepBtn(String text) {
        TextView tv = new TextView(appCtx);
        tv.setText(text);
        tv.setTextColor(COL_TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        int sz = dp(28);
        tv.setLayoutParams(new LinearLayout.LayoutParams(sz, sz));
        setChipBg(tv, COL_CHIP_OFF, dp(6));
        return tv;
    }

    private TextView makePanelActionBtn(String text, int bgColor) {
        TextView tv = new TextView(appCtx);
        tv.setText(text);
        tv.setTextColor(COL_TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        tv.setPadding(dp(12), dp(6), dp(12), dp(6));
        setChipBg(tv, bgColor, dp(6));
        return tv;
    }

    // ==================== WindowManager Helpers ====================

    private WindowManager.LayoutParams makeOverlayParams(int w, int h, int x, int y) {
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h, type, flags, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = x;
        lp.y = y;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        return lp;
    }

    private int[] getSafeInsets() {
        int left = 0, top = 0, right = 0, bottom = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            android.graphics.Insets ins = wm.getCurrentWindowMetrics()
                    .getWindowInsets()
                    .getInsetsIgnoringVisibility(
                            WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout());
            left = ins.left;
            top = ins.top;
            right = ins.right;
            bottom = ins.bottom;
        } else {
            int resId = appCtx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                top = appCtx.getResources().getDimensionPixelSize(resId);
            }
        }
        return new int[]{left, top, right, bottom};
    }

    private void safeRemoveView(View v) {
        if (v == null || wm == null) return;
        try {
            wm.removeViewImmediate(v);
        } catch (Exception ignored) {
        }
    }

    private void safeUpdateView(View v, WindowManager.LayoutParams lp) {
        if (v == null || lp == null || wm == null) return;
        try {
            wm.updateViewLayout(v, lp);
        } catch (Exception ignored) {
        }
    }

    private void setChipBg(View v, int color, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        v.setBackground(d);
    }

    private boolean isLandscape() {
        return currentLandscape;
    }

    private int[] getScreenSize() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            Rect bounds = wm.getCurrentWindowMetrics().getBounds();
            return new int[]{bounds.width(), bounds.height()};
        }
        DisplayMetrics dm = appCtx.getResources().getDisplayMetrics();
        return new int[]{dm.widthPixels, dm.heightPixels};
    }

    private static int withAlpha(int rgbColor, int alpha) {
        return Color.argb(clamp(alpha, 0, 255), Color.red(rgbColor), Color.green(rgbColor), Color.blue(rgbColor));
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }

    private void toast(String msg) {
        Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, appCtx.getResources().getDisplayMetrics()));
    }
}
