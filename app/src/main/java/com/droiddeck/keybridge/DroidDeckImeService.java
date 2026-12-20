package com.droiddeck.keybridge;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight Android IME that bypasses DroidDeck v0.8.0's broken textInputCommit()
 * path in Desktop Mode (nested KWin Wayland) by dispatching pure hardware KeyEvents
 * directly through KeyboardHost$KeyConnection.sendKeyEvent() -> GuestKeys -> wl_keyboard.
 */
public class DroidDeckImeService extends InputMethodService {

    private static final String DROIDDECK_PKG = "com.droiddeck.launcher";

    // Modifier sticky states
    private static final int MOD_OFF = 0;
    private static final int MOD_LATCH = 1;
    private static final int MOD_LOCK = 2;

    // Keyboard pages
    private static final int PAGE_ALPHA = 0;
    private static final int PAGE_SYMBOL = 1;
    private static final int PAGE_FN = 2;

    // Long-press threshold for dual-legend keys (ms)
    private static final long LONG_PRESS_DELAY_MS = 320L;

    // Color palette (SteamOS / Dark slate)
    private static final int COL_BG = 0xFF10131A;
    private static final int COL_TRAY_BG = 0xFF151923;
    private static final int COL_KEY = 0xFF252B3B;
    private static final int COL_KEY_STROKE = 0xFF30384C;
    private static final int COL_KEY_PRESSED = 0xFF3E4A66;
    private static final int COL_KEY_FN = 0xFF1B202C;
    private static final int COL_KEY_FN_STROKE = 0xFF262D3E;
    private static final int COL_ACCENT = 0xFF2F6FED;
    private static final int COL_LOCKED = 0xFF00A8E8;
    private static final int COL_DD_ON = 0xFF1E7E48;
    private static final int COL_STD_ON = 0xFF5A4E2A;
    private static final int COL_PASTE_BG = 0xFF24549E;
    private static final int COL_PASTE_ACTIVE = 0xFFC0392B;
    private static final int COL_FLOAT_BG = 0xFF28486B;
    private static final int COL_TEXT = 0xFFECEFF4;
    private static final int COL_TEXT_DIM = 0xFF8B96AC;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private int shiftState = MOD_OFF;
    private int ctrlState = MOD_OFF;
    private int altState = MOD_OFF;
    private int currentPage = PAGE_ALPHA;
    private boolean extExpanded = false;
    private boolean directMode = true; // DD hardware KeyEvent direct mode
    private boolean floatingMode = false;
    private int floatingShiftRefCount = 0;

    private FrameLayout imeRootWrapper;
    private View floatingStubView;
    private LinearLayout rootLayout;
    private LinearLayout extTrayContainer;
    private LinearLayout alphaContainer;
    private LinearLayout symbolContainer;
    private LinearLayout fnContainer;

    private FloatingOverlayController floatingOverlay;

    private TextView modeBadgeView;
    private TextView pasteBtnView;
    private TextView floatBtnView;
    private TextView extToggleView;
    private TextView shiftKeyView;
    private TextView ctrlKeyView;
    private TextView altKeyView;
    private final List<TextView> letterViews = new ArrayList<>();

    // Active dual-key long-press callback (tracked so it can be cancelled on hide)
    private Runnable activeLongPressRunnable = null;

    // Paced clipboard typing queue
    private final List<AsciiKeyMapper.KeyStroke> pasteQueue = new ArrayList<>();
    private int pasteIndex = 0;
    private boolean pasting = false;
    private int pasteSkippedCount = 0;
    private int pasteTotalCount = 0;

    private final Runnable pasteTick = new Runnable() {
        @Override
        public void run() {
            if (!pasting) return;
            if (pasteIndex >= pasteQueue.size()) {
                finishPaste(false);
                return;
            }
            InputConnection ic = getCurrentInputConnection();
            if (ic == null) {
                finishPaste(true);
                return;
            }
            AsciiKeyMapper.KeyStroke stroke = pasteQueue.get(pasteIndex++);
            if (directMode) {
                dispatchDirectKeyStroke(ic, stroke, false, false);
            } else {
                dispatchStandardKeyStroke(ic, stroke);
            }
            // 10ms pacing keeps KWin / Xwayland / terminals from dropping rapid keys
            handler.postDelayed(this, 10L);
        }
    };

    // Backspace long-press repeat
    private boolean backspaceHeld = false;
    private final Runnable backspaceRepeat = new Runnable() {
        @Override
        public void run() {
            if (!backspaceHeld) return;
            sendSpecialKey(KeyEvent.KEYCODE_DEL);
            handler.postDelayed(this, 55L);
        }
    };

    @Override
    public boolean onEvaluateFullscreenMode() {
        // Keep desktop visible above the keyboard in landscape mode
        return false;
    }

    @Override
    public View onCreateInputView() {
        letterViews.clear();
        cancelActiveLongPress();
        boolean isLandscape = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;

        imeRootWrapper = new FrameLayout(this);
        imeRootWrapper.setBackgroundColor(Color.TRANSPARENT);

        floatingStubView = new View(this);
        floatingStubView.setBackgroundColor(Color.TRANSPARENT);
        floatingStubView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));
        floatingStubView.setVisibility(View.GONE);
        imeRootWrapper.addView(floatingStubView);

        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setBackgroundColor(COL_BG);

        // Keep landscape keyboards ergonomically centered on ultra-wide screens
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int padH = isLandscape
                ? Math.max(dp(10), (screenW - dp(720)) / 2)
                : dp(6);
        int padTop = dp(isLandscape ? 4 : 6);
        int padBottom = dp(isLandscape ? 5 : 8);
        rootLayout.setPadding(padH, padTop, padH, padBottom);

        // Row 0: Clean 6-button toolbar (Mode + Paste + Float + Expand Tray + IME Switcher + Hide)
        rootLayout.addView(buildToolbar(isLandscape));

        // Collapsible Extension Tray (Shortcuts + Ctrl/Alt + Home/End + Arrows)
        extTrayContainer = buildExtensionTray(isLandscape);
        extTrayContainer.setVisibility(extExpanded ? View.VISIBLE : View.GONE);
        rootLayout.addView(extTrayContainer);

        // Main 4-row keyboard pages
        alphaContainer = buildAlphaPage(isLandscape);
        symbolContainer = buildSymbolPage(isLandscape);
        fnContainer = buildFnPage(isLandscape);

        rootLayout.addView(alphaContainer);
        rootLayout.addView(symbolContainer);
        rootLayout.addView(fnContainer);

        imeRootWrapper.addView(rootLayout, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        applyFloatingHostCollapseState();
        refreshUiStates();
        return imeRootWrapper;
    }

    @Override
    public void onComputeInsets(Insets outInsets) {
        super.onComputeInsets(outInsets);
        if (floatingMode && getWindow() != null && getWindow().getWindow() != null) {
            int decorH = getWindow().getWindow().getDecorView().getHeight();
            outInsets.contentTopInsets = decorH;
            outInsets.visibleTopInsets = decorH;
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION;
            outInsets.touchableRegion.setEmpty();
        }
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        cancelPasteSilently();
        cancelActiveLongPress();
        shiftState = MOD_OFF;
        ctrlState = MOD_OFF;
        altState = MOD_OFF;

        // Auto-engage DD direct mode for DroidDeck; also default to DD direct if package is unknown
        if (info != null && info.packageName != null) {
            directMode = DROIDDECK_PKG.equals(info.packageName)
                    || info.packageName.contains("droiddeck");
            // Keep DD direct mode active for DroidDeck; standard mode for normal Android test apps
            // (user can tap the top-left badge at any time to override)
        } else {
            directMode = true;
        }
        applyFloatingHostCollapseState();
        if (floatingMode && floatingOverlay != null) {
            floatingOverlay.refreshConnectionIndicator();
        }
        refreshUiStates();
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        cancelPasteSilently();
        cancelActiveLongPress();
        backspaceHeld = false;
        handler.removeCallbacks(backspaceRepeat);
        if (floatingOverlay != null) {
            if (finishingInput) {
                exitFloatingMode(false);
            } else {
                floatingOverlay.releaseAllHeldKeys();
                floatingShiftRefCount = 0;
            }
        }
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (floatingMode && floatingOverlay != null) {
            boolean isLand = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE;
            floatingOverlay.onOrientationChanged(isLand);
        }
    }

    @Override
    public void onDestroy() {
        exitFloatingMode(false);
        super.onDestroy();
    }

    private void ensureFloatingOverlay() {
        if (floatingOverlay != null) return;
        floatingOverlay = new FloatingOverlayController(this, new FloatingOverlayController.Callback() {
            @Override
            public void onFloatingKeyDown(FloatingKeyConfig.KeySpec spec) {
                sendFloatingKeyDown(spec);
            }

            @Override
            public void onFloatingKeyUp(FloatingKeyConfig.KeySpec spec) {
                sendFloatingKeyUp(spec);
            }

            @Override
            public void onRestoreFullKeyboard() {
                exitFloatingMode(false);
            }

            @Override
            public void onCloseFloatingAndHide() {
                exitFloatingMode(true);
            }

            @Override
            public boolean isInputConnected() {
                return getCurrentInputConnection() != null;
            }

            @Override
            public boolean isDirectMode() {
                return directMode;
            }
        });
    }

    private void enterFloatingMode() {
        if (!Settings.canDrawOverlays(this)) {
            toast("请先开启「显示在其他应用上层」权限后再使用悬浮按键");
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception e) {
                toast("请打开 DroidDeck KeyBridge 应用开启悬浮窗权限");
            }
            return;
        }
        cancelPasteSilently();
        cancelActiveLongPress();
        backspaceHeld = false;
        handler.removeCallbacks(backspaceRepeat);

        ensureFloatingOverlay();
        floatingMode = true;
        applyFloatingHostCollapseState();

        boolean isLand = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        floatingOverlay.show(isLand);
    }

    private void exitFloatingMode(boolean hideIme) {
        if (floatingOverlay != null) {
            floatingOverlay.hide();
        }
        floatingShiftRefCount = 0;
        floatingMode = false;
        applyFloatingHostCollapseState();
        refreshUiStates();
        if (hideIme) {
            requestHideSelf(0);
        }
    }

    private void applyFloatingHostCollapseState() {
        if (rootLayout != null) {
            rootLayout.setVisibility(floatingMode ? View.GONE : View.VISIBLE);
        }
        if (floatingStubView != null) {
            floatingStubView.setVisibility(floatingMode ? View.VISIBLE : View.GONE);
        }
        if (imeRootWrapper != null) {
            imeRootWrapper.requestLayout();
        }
    }

    private void cancelActiveLongPress() {
        if (activeLongPressRunnable != null) {
            handler.removeCallbacks(activeLongPressRunnable);
            activeLongPressRunnable = null;
        }
    }

    /**
     * Compact 6-button toolbar without cramped scrolling pills.
     */
    private View buildToolbar(boolean isLandscape) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(isLandscape ? 32 : 38));
        lp.bottomMargin = dp(isLandscape ? 4 : 6);
        bar.setLayoutParams(lp);

        // 1. Mode indicator / toggle
        modeBadgeView = makeToolbarButton("DD直通", 1.00f, COL_DD_ON, isLandscape);
        modeBadgeView.setOnClickListener(v -> {
            directMode = !directMode;
            refreshUiStates();
            toast(directMode ? "已切换：DroidDeck 硬件键码直通" : "已切换：标准安卓输入模式");
        });
        bar.addView(modeBadgeView);

        // 2. Paste clipboard (types ASCII via KeyEvents)
        pasteBtnView = makeToolbarButton(isLandscape ? "粘贴剪贴板" : "粘贴",
                isLandscape ? 1.30f : 0.90f, COL_PASTE_BG, isLandscape);
        pasteBtnView.setOnClickListener(v -> onPasteClipboardClicked());
        bar.addView(pasteBtnView);

        // 3. Floating button overlay mode
        floatBtnView = makeToolbarButton("悬浮", 0.90f, COL_FLOAT_BG, isLandscape);
        floatBtnView.setOnClickListener(v -> enterFloatingMode());
        bar.addView(floatBtnView);

        // 4. Collapsible desktop extension tray toggle (Ctrl/Alt/Arrows/Shortcuts)
        extToggleView = makeToolbarButton("扩展 ▾", 1.08f, COL_KEY_FN, isLandscape);
        extToggleView.setOnClickListener(v -> {
            extExpanded = !extExpanded;
            refreshUiStates();
        });
        bar.addView(extToggleView);

        // 5. Switch IME picker
        TextView imeBtn = makeToolbarButton(isLandscape ? "切输入法" : "切法",
                isLandscape ? 1.05f : 0.85f, COL_KEY_FN, isLandscape);
        imeBtn.setOnClickListener(v -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showInputMethodPicker();
            }
        });
        bar.addView(imeBtn);

        // 6. Hide keyboard button
        TextView hideBtn = makeToolbarButton("收起", 0.78f, COL_KEY_FN, isLandscape);
        hideBtn.setOnClickListener(v -> requestHideSelf(0));
        bar.addView(hideBtn);

        return bar;
    }

    /**
     * Collapsible desktop control tray containing shortcut chips and sticky Ctrl/Alt + navigation keys.
     */
    private LinearLayout buildExtensionTray(boolean isLandscape) {
        LinearLayout tray = new LinearLayout(this);
        tray.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COL_TRAY_BG);
        bg.setCornerRadius(dp(8));
        bg.setStroke(1, COL_KEY_FN_STROKE);
        tray.setBackground(bg);

        int pad = dp(isLandscape ? 3 : 4);
        tray.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = dp(isLandscape ? 4 : 6);
        tray.setLayoutParams(tlp);

        // Ext Row 0: Desktop shortcuts & quick control keys
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(isLandscape ? 30 : 34));
        slp.bottomMargin = dp(isLandscape ? 3 : 4);
        scroll.setLayoutParams(slp);

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);

        addShortcutChip(chips, "Ctrl+V", KeyEvent.KEYCODE_V, true, false, isLandscape);
        addShortcutChip(chips, "终端粘贴", KeyEvent.KEYCODE_V, true, true, isLandscape);
        addShortcutChip(chips, "Ctrl+C", KeyEvent.KEYCODE_C, true, false, isLandscape);
        addShortcutChip(chips, "Ctrl+A", KeyEvent.KEYCODE_A, true, false, isLandscape);
        addShortcutChip(chips, "Ctrl+Z", KeyEvent.KEYCODE_Z, true, false, isLandscape);

        TextView escBtn = makeTrayChip("Esc", COL_KEY_FN, isLandscape);
        escBtn.setOnClickListener(v -> sendSpecialKey(KeyEvent.KEYCODE_ESCAPE));
        chips.addView(escBtn);

        TextView tabBtn = makeTrayChip("Tab", COL_KEY_FN, isLandscape);
        tabBtn.setOnClickListener(v -> sendSpecialKey(KeyEvent.KEYCODE_TAB));
        chips.addView(tabBtn);

        TextView delBtn = makeTrayChip("Del", COL_KEY_FN, isLandscape);
        delBtn.setOnClickListener(v -> sendSpecialKey(KeyEvent.KEYCODE_FORWARD_DEL));
        chips.addView(delBtn);

        scroll.addView(chips);
        tray.addView(scroll);

        // Ext Row 1: Sticky modifiers + navigation arrows
        LinearLayout navRow = makeKeyRow(isLandscape ? 30 : 36, false);

        ctrlKeyView = makeRowKey("Ctrl", 1.15f, COL_KEY_FN, isLandscape);
        ctrlKeyView.setOnClickListener(v -> {
            ctrlState = (ctrlState + 1) % 3;
            refreshUiStates();
        });
        navRow.addView(ctrlKeyView);

        altKeyView = makeRowKey("Alt", 1.0f, COL_KEY_FN, isLandscape);
        altKeyView.setOnClickListener(v -> {
            altState = (altState + 1) % 3;
            refreshUiStates();
        });
        navRow.addView(altKeyView);

        addSpecialRowKey(navRow, "Home", 1.05f, KeyEvent.KEYCODE_MOVE_HOME, isLandscape);
        addSpecialRowKey(navRow, "End", 1.0f, KeyEvent.KEYCODE_MOVE_END, isLandscape);
        addSpecialRowKey(navRow, "←", 0.95f, KeyEvent.KEYCODE_DPAD_LEFT, isLandscape);
        addSpecialRowKey(navRow, "↓", 0.95f, KeyEvent.KEYCODE_DPAD_DOWN, isLandscape);
        addSpecialRowKey(navRow, "↑", 0.95f, KeyEvent.KEYCODE_DPAD_UP, isLandscape);
        addSpecialRowKey(navRow, "→", 0.95f, KeyEvent.KEYCODE_DPAD_RIGHT, isLandscape);

        tray.addView(navRow);
        return tray;
    }

    private void addShortcutChip(LinearLayout bar, String label, int keyCode,
                                 boolean ctrl, boolean shift, boolean isLandscape) {
        TextView btn = makeTrayChip(label, COL_KEY_FN, isLandscape);
        btn.setOnClickListener(v -> {
            InputConnection ic = getCurrentInputConnection();
            if (ic == null) return;
            sendComboShortcut(ic, keyCode, ctrl, shift, false);
        });
        bar.addView(btn);
    }

    /**
     * Clean 4-row QWERTY page. Top row supports long-press for digits 1-0;
     * ASDF row uses standard 0.5-key staggered side insets; bottom row has 5 spacious keys.
     */
    private LinearLayout buildAlphaPage(boolean isLandscape) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int rowH = isLandscape ? 36 : 46;

        // Row 1: QWERTY with long-press digit hints 1-0
        LinearLayout r1 = makeKeyRow(rowH, true);
        String row1Letters = "qwertyuiop";
        String row1Digits = "1234567890";
        for (int i = 0; i < row1Letters.length(); i++) {
            addDualCharRowKey(r1, row1Letters.charAt(i), row1Digits.charAt(i), 1f, true, isLandscape);
        }
        page.addView(r1);

        // Row 2: ASDF with balanced 0.5-key side spacers for true QWERTY stagger
        LinearLayout r2 = makeKeyRow(rowH, true);
        addRowSpacer(r2, 0.5f);
        for (char c : "asdfghjkl".toCharArray()) {
            addCharRowKey(r2, c, 1f, true, isLandscape);
        }
        addRowSpacer(r2, 0.5f);
        page.addView(r2);

        // Row 3: Shift + ZXCVBNM + Backspace (1.5 + 7 + 1.5 = 10)
        LinearLayout r3 = makeKeyRow(rowH, true);
        shiftKeyView = makeRowKey("⇧", 1.5f, COL_KEY_FN, isLandscape);
        shiftKeyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, isLandscape ? 16f : 19f);
        shiftKeyView.setOnClickListener(v -> {
            shiftState = (shiftState + 1) % 3;
            refreshUiStates();
        });
        r3.addView(shiftKeyView);

        for (char c : "zxcvbnm".toCharArray()) {
            addCharRowKey(r3, c, 1f, true, isLandscape);
        }

        r3.addView(makeBackspaceKey(1.5f, isLandscape));
        page.addView(r3);

        // Row 4: Spacious 5-key bottom row (1.6 + 1.0 + 4.4 + 1.0 + 2.0 = 10)
        // Long-press ',' -> '/', long-press '.' -> '-'
        LinearLayout r4 = makeKeyRow(rowH, false);
        TextView symBtn = makeRowKey("?123", 1.6f, COL_KEY_FN, isLandscape);
        symBtn.setOnClickListener(v -> {
            currentPage = PAGE_SYMBOL;
            refreshUiStates();
        });
        r4.addView(symBtn);

        addDualCharRowKey(r4, ',', '/', 1.0f, false, isLandscape);

        TextView spaceBtn = makeRowKey("Space", 4.4f, COL_KEY, isLandscape);
        spaceBtn.setTextColor(COL_TEXT_DIM);
        spaceBtn.setOnClickListener(v -> sendChar(' '));
        r4.addView(spaceBtn);

        addDualCharRowKey(r4, '.', '-', 1.0f, false, isLandscape);

        TextView enterBtn = makeRowKey("Enter", 2.0f, COL_ACCENT, isLandscape);
        enterBtn.setOnClickListener(v -> sendSpecialKey(KeyEvent.KEYCODE_ENTER));
        r4.addView(enterBtn);

        page.addView(r4);
        return page;
    }

    /**
     * 4-row Numbers & Primary Symbols page (?123).
     */
    private LinearLayout buildSymbolPage(boolean isLandscape) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int rowH = isLandscape ? 36 : 46;

        // Row 0: Full number row
        LinearLayout r0 = makeKeyRow(rowH, true);
        for (char c : "1234567890".toCharArray()) {
            addCharRowKey(r0, c, 1f, false, isLandscape);
        }
        page.addView(r0);

        // Row 1: Shifted number-row symbols
        LinearLayout r1 = makeKeyRow(rowH, true);
        for (char c : "!@#$%^&*()".toCharArray()) {
            addCharRowKey(r1, c, 1f, false, isLandscape);
        }
        page.addView(r1);

        // Row 2: Fn/More switch + common programming symbols + Backspace
        LinearLayout r2 = makeKeyRow(rowH, true);
        TextView fnBtn = makeRowKey("Fn/符", 1.5f, COL_KEY_FN, isLandscape);
        fnBtn.setOnClickListener(v -> {
            currentPage = PAGE_FN;
            refreshUiStates();
        });
        r2.addView(fnBtn);

        for (char c : "-_=+/:?".toCharArray()) {
            addCharRowKey(r2, c, 1f, false, isLandscape);
        }

        r2.addView(makeBackspaceKey(1.5f, isLandscape));
        page.addView(r2);

        // Row 3: Consistent spacious bottom row
        LinearLayout r3 = makeKeyRow(rowH, false);
        TextView abcBtn = makeRowKey("ABC", 1.6f, COL_KEY_FN, isLandscape);
        abcBtn.setOnClickListener(v -> {
            currentPage = PAGE_ALPHA;
            refreshUiStates();
        });
        r3.addView(abcBtn);

        addCharRowKey(r3, ',', 1.0f, false, isLandscape);

        TextView spaceBtn = makeRowKey("Space", 4.4f, COL_KEY, isLandscape);
        spaceBtn.setTextColor(COL_TEXT_DIM);
        spaceBtn.setOnClickListener(v -> sendChar(' '));
        r3.addView(spaceBtn);

        addCharRowKey(r3, '.', 1.0f, false, isLandscape);

        TextView enterBtn = makeRowKey("Enter", 2.0f, COL_ACCENT, isLandscape);
        enterBtn.setOnClickListener(v -> sendSpecialKey(KeyEvent.KEYCODE_ENTER));
        r3.addView(enterBtn);

        page.addView(r3);
        return page;
    }

    /**
     * 4-row Secondary Symbols & F1-F12 / Control Keys page (Fn/符).
     */
    private LinearLayout buildFnPage(boolean isLandscape) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int rowH = isLandscape ? 36 : 46;

        // Row 0: Brackets, quotes, pipes, backtick/tilde
        LinearLayout r0 = makeKeyRow(rowH, true);
        for (char c : "`~[]{}\\|'\"".toCharArray()) {
            addCharRowKey(r0, c, 1f, false, isLandscape);
        }
        page.addView(r0);

        // Row 1: F1 - F8 (8 roomy keys)
        LinearLayout r1 = makeKeyRow(rowH, true);
        for (int i = 1; i <= 8; i++) {
            addSpecialRowKey(r1, "F" + i, 1f, KeyEvent.KEYCODE_F1 + (i - 1), isLandscape);
        }
        page.addView(r1);

        // Row 2: ?123 + F9-F12 + ; < > + Backspace (1.5 + 7 + 1.5 = 10)
        LinearLayout r2 = makeKeyRow(rowH, true);
        TextView backSymBtn = makeRowKey("?123", 1.5f, COL_KEY_FN, isLandscape);
        backSymBtn.setOnClickListener(v -> {
            currentPage = PAGE_SYMBOL;
            refreshUiStates();
        });
        r2.addView(backSymBtn);

        for (int i = 9; i <= 12; i++) {
            addSpecialRowKey(r2, "F" + i, 1f, KeyEvent.KEYCODE_F1 + (i - 1), isLandscape);
        }
        for (char c : ";<>".toCharArray()) {
            addCharRowKey(r2, c, 1f, false, isLandscape);
        }

        r2.addView(makeBackspaceKey(1.5f, isLandscape));
        page.addView(r2);

        // Row 3: ABC + Esc + Tab + Space + Del + Enter (1.6 + 1.2 + 1.2 + 2.8 + 1.2 + 2.0 = 10)
        LinearLayout r3 = makeKeyRow(rowH, false);
        TextView abcBtn = makeRowKey("ABC", 1.6f, COL_KEY_FN, isLandscape);
        abcBtn.setOnClickListener(v -> {
            currentPage = PAGE_ALPHA;
            refreshUiStates();
        });
        r3.addView(abcBtn);

        addSpecialRowKey(r3, "Esc", 1.2f, KeyEvent.KEYCODE_ESCAPE, isLandscape);
        addSpecialRowKey(r3, "Tab", 1.2f, KeyEvent.KEYCODE_TAB, isLandscape);

        TextView spaceBtn = makeRowKey("Space", 2.8f, COL_KEY, isLandscape);
        spaceBtn.setTextColor(COL_TEXT_DIM);
        spaceBtn.setOnClickListener(v -> sendChar(' '));
        r3.addView(spaceBtn);

        addSpecialRowKey(r3, "Del", 1.2f, KeyEvent.KEYCODE_FORWARD_DEL, isLandscape);

        TextView enterBtn = makeRowKey("Enter", 2.0f, COL_ACCENT, isLandscape);
        enterBtn.setOnClickListener(v -> sendSpecialKey(KeyEvent.KEYCODE_ENTER));
        r3.addView(enterBtn);

        page.addView(r3);
        return page;
    }

    private void addRowSpacer(LinearLayout row, float weight) {
        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, weight));
        row.addView(spacer);
    }

    private TextView makeBackspaceKey(float weight, boolean isLandscape) {
        TextView bs = makeRowKey("⌫", weight, COL_KEY_FN, isLandscape);
        bs.setTextSize(TypedValue.COMPLEX_UNIT_SP, isLandscape ? 16f : 19f);
        bs.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    setKeyBg(bs, COL_KEY_PRESSED);
                    backspaceHeld = true;
                    sendSpecialKey(KeyEvent.KEYCODE_DEL);
                    handler.removeCallbacks(backspaceRepeat);
                    handler.postDelayed(backspaceRepeat, 380L);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    setKeyBg(bs, COL_KEY_FN);
                    backspaceHeld = false;
                    handler.removeCallbacks(backspaceRepeat);
                    return true;
                default:
                    return false;
            }
        });
        return bs;
    }

    /**
     * Adds a dual-legend key: tap sends primary char, long-press sends secondary hint char (e.g. q/1, ,//, ./-).
     */
    private void addDualCharRowKey(LinearLayout row, char primary, char secondary,
                                   float weight, boolean isLetter, boolean isLandscape) {
        FrameLayout keyBox = new FrameLayout(this);
        setKeyBg(keyBox, COL_KEY);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
        int m = dp(3);
        lp.setMargins(m, 0, m, 0);
        keyBox.setLayoutParams(lp);

        // Primary label (centered)
        TextView mainTv = new TextView(this);
        mainTv.setText(String.valueOf(primary));
        mainTv.setTextColor(COL_TEXT);
        mainTv.setGravity(Gravity.CENTER);
        mainTv.setAllCaps(false);
        mainTv.setSingleLine(true);
        mainTv.setTypeface(Typeface.SANS_SERIF, Typeface.NORMAL);
        mainTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, isLandscape ? 15f : 18f);
        mainTv.setPadding(0, dp(isLandscape ? 2 : 3), 0, 0);
        mainTv.setTag(primary);
        if (isLetter) {
            letterViews.add(mainTv);
        }
        keyBox.addView(mainTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Subtle secondary superscript hint (top-right)
        TextView hintTv = new TextView(this);
        hintTv.setText(String.valueOf(secondary));
        hintTv.setTextColor(COL_TEXT_DIM);
        hintTv.setAllCaps(false);
        hintTv.setSingleLine(true);
        hintTv.setTypeface(Typeface.SANS_SERIF, Typeface.NORMAL);
        hintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, isLandscape ? 8.5f : 9.5f);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.TOP | Gravity.END;
        hlp.topMargin = dp(2);
        hlp.rightMargin = dp(4);
        keyBox.addView(hintTv, hlp);

        final boolean[] longPressed = {false};
        final boolean[] cancelled = {false};
        final Runnable longPressTask = () -> {
            longPressed[0] = true;
            activeLongPressRunnable = null;
            keyBox.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            setKeyBg(keyBox, COL_ACCENT);
            sendChar(secondary);
        };

        keyBox.setOnTouchListener((v, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    longPressed[0] = false;
                    cancelled[0] = false;
                    setKeyBg(keyBox, COL_KEY_PRESSED);
                    cancelActiveLongPress();
                    activeLongPressRunnable = longPressTask;
                    handler.postDelayed(longPressTask, LONG_PRESS_DELAY_MS);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!longPressed[0] && !cancelled[0]) {
                        float x = e.getX();
                        float y = e.getY();
                        int slop = dp(12);
                        if (x < -slop || x > v.getWidth() + slop
                                || y < -slop || y > v.getHeight() + slop) {
                            cancelled[0] = true;
                            cancelActiveLongPress();
                            setKeyBg(keyBox, COL_KEY);
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    cancelActiveLongPress();
                    setKeyBg(keyBox, COL_KEY);
                    if (!longPressed[0] && !cancelled[0]) {
                        char out = primary;
                        if (isLetter && shiftState != MOD_OFF) {
                            out = Character.toUpperCase(primary);
                        }
                        sendChar(out);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    cancelled[0] = true;
                    cancelActiveLongPress();
                    setKeyBg(keyBox, COL_KEY);
                    return true;
                default:
                    return false;
            }
        });

        row.addView(keyBox);
    }

    private void addCharRowKey(LinearLayout row, char c, float weight, boolean isLetter, boolean isLandscape) {
        TextView tv = makeRowKey(String.valueOf(c), weight, COL_KEY, isLandscape);
        tv.setTag(c);
        if (isLetter) {
            letterViews.add(tv);
        }
        tv.setOnClickListener(v -> {
            char out = c;
            if (isLetter && shiftState != MOD_OFF) {
                out = Character.toUpperCase(c);
            }
            sendChar(out);
        });
        row.addView(tv);
    }

    private void addSpecialRowKey(LinearLayout row, String label, float weight, int keyCode, boolean isLandscape) {
        TextView tv = makeRowKey(label, weight, COL_KEY_FN, isLandscape);
        tv.setOnClickListener(v -> sendSpecialKey(keyCode));
        row.addView(tv);
    }

    private LinearLayout makeKeyRow(int heightDp, boolean withBottomMargin) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp));
        if (withBottomMargin) {
            boolean isLandscape = getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_LANDSCAPE;
            lp.bottomMargin = dp(isLandscape ? 4 : 6);
        }
        row.setLayoutParams(lp);
        return row;
    }

    private TextView makeRowKey(String text, float weight, int bgColor, boolean isLandscape) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COL_TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setAllCaps(false);
        tv.setSingleLine(true);
        tv.setTypeface(Typeface.SANS_SERIF, text.length() > 1 ? Typeface.BOLD : Typeface.NORMAL);
        float textSp = isLandscape
                ? (text.length() > 1 ? 11.5f : 15f)
                : (text.length() > 1 ? 13f : 18f);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        setKeyBg(tv, bgColor);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
        int m = dp(3);
        lp.setMargins(m, 0, m, 0);
        tv.setLayoutParams(lp);

        tv.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                setKeyBg(tv, COL_KEY_PRESSED);
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                refreshKeyVisual(tv, bgColor);
            }
            return false;
        });
        return tv;
    }

    private TextView makeToolbarButton(String text, float weight, int bgColor, boolean isLandscape) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COL_TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setAllCaps(false);
        tv.setSingleLine(true);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, isLandscape ? 11f : 11.5f);
        int padH = dp(3);
        tv.setPadding(padH, 0, padH, 0);
        setKeyBg(tv, bgColor);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
        int m = dp(3);
        lp.setMargins(m, 0, m, 0);
        tv.setLayoutParams(lp);

        tv.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                setKeyBg(tv, COL_KEY_PRESSED);
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                refreshKeyVisual(tv, bgColor);
            }
            return false;
        });
        return tv;
    }

    private TextView makeTrayChip(String text, int bgColor, boolean isLandscape) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COL_TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setAllCaps(false);
        tv.setSingleLine(true);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, isLandscape ? 11f : 12f);
        int padH = dp(isLandscape ? 11 : 13);
        tv.setPadding(padH, 0, padH, 0);
        setKeyBg(tv, bgColor);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        int m = dp(3);
        lp.setMargins(m, 0, m, 0);
        tv.setLayoutParams(lp);

        tv.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                setKeyBg(tv, COL_KEY_PRESSED);
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                setKeyBg(tv, bgColor);
            }
            return false;
        });
        return tv;
    }

    private void refreshKeyVisual(TextView tv, int defaultColor) {
        if (tv == shiftKeyView) {
            setKeyBg(tv, modColor(shiftState));
        } else if (tv == ctrlKeyView) {
            setKeyBg(tv, modColor(ctrlState));
        } else if (tv == altKeyView) {
            setKeyBg(tv, modColor(altState));
        } else if (tv == modeBadgeView) {
            setKeyBg(tv, directMode ? COL_DD_ON : COL_STD_ON);
        } else if (tv == pasteBtnView) {
            setKeyBg(tv, pasting ? COL_PASTE_ACTIVE : COL_PASTE_BG);
        } else if (tv == floatBtnView) {
            setKeyBg(tv, COL_FLOAT_BG);
        } else if (tv == extToggleView) {
            setKeyBg(tv, extToggleColor());
        } else {
            setKeyBg(tv, defaultColor);
        }
    }

    private int extToggleColor() {
        if (ctrlState == MOD_LOCK || altState == MOD_LOCK) return COL_LOCKED;
        if (ctrlState == MOD_LATCH || altState == MOD_LATCH) return COL_ACCENT;
        return extExpanded ? COL_KEY_PRESSED : COL_KEY_FN;
    }

    private int modColor(int state) {
        if (state == MOD_LOCK) return COL_LOCKED;
        if (state == MOD_LATCH) return COL_ACCENT;
        return COL_KEY_FN;
    }

    private void setKeyBg(View v, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(7));
        if (color == COL_KEY) {
            d.setStroke(1, COL_KEY_STROKE);
        } else if (color == COL_KEY_FN) {
            d.setStroke(1, COL_KEY_FN_STROKE);
        }
        v.setBackground(d);
    }

    private void refreshUiStates() {
        if (extTrayContainer != null) {
            extTrayContainer.setVisibility(extExpanded ? View.VISIBLE : View.GONE);
        }
        if (alphaContainer != null && symbolContainer != null && fnContainer != null) {
            alphaContainer.setVisibility(currentPage == PAGE_ALPHA ? View.VISIBLE : View.GONE);
            symbolContainer.setVisibility(currentPage == PAGE_SYMBOL ? View.VISIBLE : View.GONE);
            fnContainer.setVisibility(currentPage == PAGE_FN ? View.VISIBLE : View.GONE);
        }
        if (modeBadgeView != null) {
            modeBadgeView.setText(directMode ? "DD直通" : "标准模式");
            setKeyBg(modeBadgeView, directMode ? COL_DD_ON : COL_STD_ON);
        }
        if (pasteBtnView != null) {
            boolean isLand = getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_LANDSCAPE;
            pasteBtnView.setText(pasting
                    ? (isLand ? "停止粘贴" : "停止")
                    : (isLand ? "粘贴剪贴板" : "粘贴"));
            setKeyBg(pasteBtnView, pasting ? COL_PASTE_ACTIVE : COL_PASTE_BG);
        }
        if (extToggleView != null) {
            String arrow = extExpanded ? "▴" : "▾";
            String modHint = "";
            if (ctrlState != MOD_OFF && altState != MOD_OFF) {
                modHint = "·CA";
            } else if (ctrlState != MOD_OFF) {
                modHint = "·C";
            } else if (altState != MOD_OFF) {
                modHint = "·A";
            }
            String label = modHint.isEmpty()
                    ? ("扩展 " + arrow)
                    : ("扩展" + modHint + arrow);
            extToggleView.setText(label);
            setKeyBg(extToggleView, extToggleColor());
        }
        if (shiftKeyView != null) {
            shiftKeyView.setText(shiftState == MOD_LOCK ? "⇪" : "⇧");
            setKeyBg(shiftKeyView, modColor(shiftState));
        }
        if (ctrlKeyView != null) {
            ctrlKeyView.setText(ctrlState == MOD_LOCK ? "CTRL*" : "Ctrl");
            setKeyBg(ctrlKeyView, modColor(ctrlState));
        }
        if (altKeyView != null) {
            altKeyView.setText(altState == MOD_LOCK ? "ALT*" : "Alt");
            setKeyBg(altKeyView, modColor(altState));
        }
        boolean upper = shiftState != MOD_OFF;
        for (TextView tv : letterViews) {
            Object tag = tv.getTag();
            if (tag instanceof Character) {
                char c = (Character) tag;
                tv.setText(String.valueOf(upper ? Character.toUpperCase(c) : c));
            }
        }
    }

    // ==================== Core Key Dispatch Logic ====================

    private void sendFloatingKeyDown(FloatingKeyConfig.KeySpec spec) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            if (floatingOverlay != null) {
                floatingOverlay.refreshConnectionIndicator();
            }
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (spec.isModifier) {
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, spec.keyCode, 0, 0));
            return;
        }
        if (directMode) {
            if (spec.shift) {
                if (floatingShiftRefCount == 0) {
                    ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0));
                }
                floatingShiftRefCount++;
            }
            int mainMeta = (!spec.shift && (spec.bypassSoftControl || AsciiKeyMapper.isSoftControl(spec.keyCode)))
                    ? KeyEvent.META_SHIFT_ON : 0;
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, spec.keyCode, 0, mainMeta));
        } else {
            int meta = spec.shift ? (KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON) : 0;
            int code = spec.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ? KeyEvent.KEYCODE_ENTER : spec.keyCode;
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta));
        }
    }

    private void sendFloatingKeyUp(FloatingKeyConfig.KeySpec spec) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            floatingShiftRefCount = 0;
            if (floatingOverlay != null) {
                floatingOverlay.refreshConnectionIndicator();
            }
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (spec.isModifier) {
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, spec.keyCode, 0, 0));
            return;
        }
        if (directMode) {
            int mainMeta = (!spec.shift && (spec.bypassSoftControl || AsciiKeyMapper.isSoftControl(spec.keyCode)))
                    ? KeyEvent.META_SHIFT_ON : 0;
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, spec.keyCode, 0, mainMeta));
            if (spec.shift && floatingShiftRefCount > 0) {
                floatingShiftRefCount--;
                if (floatingShiftRefCount == 0) {
                    ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0));
                }
            }
        } else {
            int meta = spec.shift ? (KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON) : 0;
            int code = spec.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ? KeyEvent.KEYCODE_ENTER : spec.keyCode;
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta));
        }
    }

    private void sendChar(char c) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;

        boolean useCtrl = ctrlState != MOD_OFF;
        boolean useAlt = altState != MOD_OFF;
        boolean useShift = shiftState != MOD_OFF;

        AsciiKeyMapper.KeyStroke stroke = AsciiKeyMapper.mapChar(c);
        if (stroke == null) return;

        if (directMode) {
            boolean needShift = stroke.shift || (useShift && (useCtrl || useAlt));
            AsciiKeyMapper.KeyStroke effective = new AsciiKeyMapper.KeyStroke(
                    stroke.keyCode, needShift, stroke.bypassSoftControl);
            dispatchDirectKeyStroke(ic, effective, useCtrl, useAlt);
        } else {
            if (useCtrl || useAlt) {
                sendComboShortcut(ic, stroke.keyCode, useCtrl, stroke.shift || useShift, useAlt);
            } else {
                ic.commitText(String.valueOf(c), 1);
            }
        }
        consumeLatchedModifiers();
    }

    private void sendSpecialKey(int keyCode) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;

        boolean useCtrl = ctrlState != MOD_OFF;
        boolean useAlt = altState != MOD_OFF;
        boolean useShift = shiftState != MOD_OFF;

        if (directMode) {
            int effectiveCode = keyCode;
            boolean bypassSoftControl = false;
            if (keyCode == KeyEvent.KEYCODE_ENTER && !useCtrl && !useAlt && !useShift) {
                // Use NUMPAD_ENTER (160) -> evdev KEY_ENTER (28), avoids KeyboardHost.softControl()
                effectiveCode = KeyEvent.KEYCODE_NUMPAD_ENTER;
            } else if (AsciiKeyMapper.isSoftControl(keyCode)) {
                bypassSoftControl = true;
            }
            AsciiKeyMapper.KeyStroke stroke = new AsciiKeyMapper.KeyStroke(
                    effectiveCode, useShift, bypassSoftControl);
            dispatchDirectKeyStroke(ic, stroke, useCtrl, useAlt);
        } else {
            sendRawKeyPair(ic, keyCode, buildMeta(useCtrl, useShift, useAlt));
        }
        consumeLatchedModifiers();
    }

    private void sendComboShortcut(InputConnection ic, int keyCode,
                                   boolean ctrl, boolean shift, boolean alt) {
        if (directMode) {
            AsciiKeyMapper.KeyStroke stroke = new AsciiKeyMapper.KeyStroke(
                    keyCode, shift, AsciiKeyMapper.isSoftControl(keyCode));
            dispatchDirectKeyStroke(ic, stroke, ctrl, alt);
        } else {
            sendRawKeyPair(ic, keyCode, buildMeta(ctrl, shift, alt));
        }
    }

    /**
     * Dispatches a hardware keystroke straight through DroidDeck's:
     *   KeyboardHost$KeyConnection.sendKeyEvent()
     *   -> SessionActivity.dispatchKeyEvent()
     *   -> GuestKeys.send()
     *   -> WaylandCompositor.nativeSendKey() (wl_keyboard)
     */
    private void dispatchDirectKeyStroke(InputConnection ic, AsciiKeyMapper.KeyStroke stroke,
                                         boolean ctrl, boolean alt) {
        long now = SystemClock.uptimeMillis();

        // 1. Press physical modifier keys in wl_keyboard
        if (ctrl) {
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, 0, 0));
        }
        if (alt) {
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ALT_LEFT, 0, 0));
        }
        if (stroke.shift) {
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0));
        }

        // 2. Determine metaState on the main key event:
        //    - Normally 0 so GuestKeys.send() does not synthesize an extra Shift press.
        //    - For softControl keys (DEL / TAB / FORWARD_DEL / ENTER) without modifiers,
        //      attach META_SHIFT_ON WITHOUT pressing KEYCODE_SHIFT_LEFT so KeyboardHost.isModified()
        //      returns true (bypassing textInputCommit) while wl_keyboard sends an unmodified key!
        int mainMeta = 0;
        if (ctrl) mainMeta |= KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        if (alt)  mainMeta |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        if (mainMeta == 0 && (stroke.bypassSoftControl || AsciiKeyMapper.isSoftControl(stroke.keyCode))) {
            mainMeta = KeyEvent.META_SHIFT_ON;
        }

        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, stroke.keyCode, 0, mainMeta));
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, stroke.keyCode, 0, mainMeta));

        // 3. Release physical modifier keys in reverse order
        if (stroke.shift) {
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0));
        }
        if (alt) {
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ALT_LEFT, 0, 0));
        }
        if (ctrl) {
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0, 0));
        }
    }

    private void dispatchStandardKeyStroke(InputConnection ic, AsciiKeyMapper.KeyStroke stroke) {
        if (stroke.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            ic.commitText("\n", 1);
            return;
        }
        if (stroke.keyCode == KeyEvent.KEYCODE_TAB) {
            ic.commitText("\t", 1);
            return;
        }
        sendRawKeyPair(ic, stroke.keyCode, stroke.shift ? KeyEvent.META_SHIFT_ON : 0);
    }

    private void sendRawKeyPair(InputConnection ic, int keyCode, int meta) {
        long now = SystemClock.uptimeMillis();
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta));
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, meta));
    }

    private int buildMeta(boolean ctrl, boolean shift, boolean alt) {
        int meta = 0;
        if (ctrl)  meta |= KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        if (shift) meta |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
        if (alt)   meta |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        return meta;
    }

    private void consumeLatchedModifiers() {
        boolean changed = false;
        if (shiftState == MOD_LATCH) { shiftState = MOD_OFF; changed = true; }
        if (ctrlState == MOD_LATCH)  { ctrlState = MOD_OFF; changed = true; }
        if (altState == MOD_LATCH)   { altState = MOD_OFF; changed = true; }
        if (changed) refreshUiStates();
    }

    // ==================== Clipboard Bridge (Android -> wl_keyboard) ====================

    private void onPasteClipboardClicked() {
        if (pasting) {
            finishPaste(true);
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            toast("无法访问系统剪贴板");
            return;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            toast("剪贴板为空");
            return;
        }
        CharSequence raw = clip.getItemAt(0).coerceToText(this);
        if (raw == null || raw.length() == 0) {
            toast("剪贴板无文本内容");
            return;
        }
        String text = raw.toString().replace("\r\n", "\n").replace('\r', '\n');

        if (!directMode) {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                ic.commitText(text, 1);
                toast("已粘贴 " + text.length() + " 字符");
            }
            return;
        }

        pasteQueue.clear();
        pasteSkippedCount = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            AsciiKeyMapper.KeyStroke stroke = AsciiKeyMapper.mapChar(ch);
            if (stroke != null) {
                pasteQueue.add(stroke);
            } else {
                pasteSkippedCount++;
            }
        }

        if (pasteQueue.isEmpty()) {
            toast("剪贴板中无可直通的英文/ASCII字符（跳过 " + pasteSkippedCount + " 个非ASCII）");
            return;
        }

        pasteIndex = 0;
        pasteTotalCount = pasteQueue.size();
        pasting = true;
        refreshUiStates();
        handler.post(pasteTick);
    }

    private void finishPaste(boolean cancelled) {
        pasting = false;
        handler.removeCallbacks(pasteTick);
        int sent = pasteIndex;
        pasteQueue.clear();
        pasteIndex = 0;
        refreshUiStates();

        if (cancelled) {
            toast("已停止粘贴（已输入 " + sent + "/" + pasteTotalCount + "）");
        } else if (pasteSkippedCount > 0) {
            toast("已粘贴 " + sent + " 字符（跳过 " + pasteSkippedCount + " 个非ASCII）");
        } else {
            toast("已粘贴 " + sent + " 字符");
        }
    }

    private void cancelPasteSilently() {
        pasting = false;
        handler.removeCallbacks(pasteTick);
        pasteQueue.clear();
        pasteIndex = 0;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
