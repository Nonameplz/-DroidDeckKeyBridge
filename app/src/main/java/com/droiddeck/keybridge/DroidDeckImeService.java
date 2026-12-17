package com.droiddeck.keybridge;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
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

    // Color palette (SteamOS / Dark slate)
    private static final int COL_BG = 0xFF12151C;
    private static final int COL_KEY = 0xFF232836;
    private static final int COL_KEY_PRESSED = 0xFF3A445C;
    private static final int COL_KEY_FN = 0xFF1C212D;
    private static final int COL_ACCENT = 0xFF2F6FED;
    private static final int COL_LOCKED = 0xFF00A8E8;
    private static final int COL_DD_ON = 0xFF1E7E48;
    private static final int COL_STD_ON = 0xFF5A4E2A;
    private static final int COL_PASTE_BG = 0xFF24549E;
    private static final int COL_PASTE_ACTIVE = 0xFFC0392B;
    private static final int COL_TEXT = 0xFFECEFF4;
    private static final int COL_TEXT_DIM = 0xFFAAB4C8;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private int shiftState = MOD_OFF;
    private int ctrlState = MOD_OFF;
    private int altState = MOD_OFF;
    private boolean symbolPage = false;
    private boolean directMode = true; // DD hardware KeyEvent direct mode

    private LinearLayout rootLayout;
    private LinearLayout alphaContainer;
    private LinearLayout symbolContainer;

    private TextView modeBadgeView;
    private TextView pasteBtnView;
    private TextView shiftKeyView;
    private TextView ctrlKeyView;
    private TextView altKeyView;
    private final List<TextView> letterViews = new ArrayList<>();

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
        boolean isLandscape = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;

        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setBackgroundColor(COL_BG);
        int padH = dp(4);
        int padV = dp(isLandscape ? 3 : 5);
        rootLayout.setPadding(padH, padV, padH, padV);

        // Row 0: Toolbar (DD mode badge + Paste Clipboard + Shortcuts + IME Switcher)
        rootLayout.addView(buildToolbar(isLandscape));

        // Row 1: Modifiers + Navigation arrows
        rootLayout.addView(buildModNavRow(isLandscape));

        // Main pages
        alphaContainer = buildAlphaPage(isLandscape);
        symbolContainer = buildSymbolPage(isLandscape);
        symbolContainer.setVisibility(View.GONE);

        rootLayout.addView(alphaContainer);
        rootLayout.addView(symbolContainer);

        refreshUiStates();
        return rootLayout;
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        cancelPasteSilently();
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
        refreshUiStates();
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        cancelPasteSilently();
        backspaceHeld = false;
        handler.removeCallbacks(backspaceRepeat);
        super.onFinishInputView(finishingInput);
    }

    private View buildToolbar(boolean isLandscape) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(isLandscape ? 32 : 38));
        slp.bottomMargin = dp(3);
        scroll.setLayoutParams(slp);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        // Mode indicator / toggle
        modeBadgeView = makeToolbarChip("DD直通", COL_DD_ON, isLandscape);
        modeBadgeView.setOnClickListener(v -> {
            directMode = !directMode;
            refreshUiStates();
            toast(directMode ? "已切换：DroidDeck 硬件键码直通" : "已切换：标准安卓输入模式");
        });
        bar.addView(modeBadgeView);

        // Paste clipboard (types ASCII via KeyEvents)
        pasteBtnView = makeToolbarChip("粘贴剪贴板", COL_PASTE_BG, isLandscape);
        pasteBtnView.setOnClickListener(v -> onPasteClipboardClicked());
        bar.addView(pasteBtnView);

        // Desktop shortcut buttons
        addShortcutChip(bar, "Ctrl+V", KeyEvent.KEYCODE_V, true, false, isLandscape);
        addShortcutChip(bar, "终端粘贴", KeyEvent.KEYCODE_V, true, true, isLandscape);
        addShortcutChip(bar, "Ctrl+C", KeyEvent.KEYCODE_C, true, false, isLandscape);
        addShortcutChip(bar, "Ctrl+A", KeyEvent.KEYCODE_A, true, false, isLandscape);
        addShortcutChip(bar, "Ctrl+Z", KeyEvent.KEYCODE_Z, true, false, isLandscape);

        // Esc / Tab / Del
        TextView escBtn = makeToolbarChip("Esc", COL_KEY_FN, isLandscape);
        escBtn.setOnClickListener(v -> sendSpecialKey(KeyEvent.KEYCODE_ESCAPE));
        bar.addView(escBtn);

        TextView tabBtn = makeToolbarChip("Tab", COL_KEY_FN, isLandscape);
        tabBtn.setOnClickListener(v -> sendSpecialKey(KeyEvent.KEYCODE_TAB));
        bar.addView(tabBtn);

        TextView delBtn = makeToolbarChip("Del", COL_KEY_FN, isLandscape);
        delBtn.setOnClickListener(v -> sendSpecialKey(KeyEvent.KEYCODE_FORWARD_DEL));
        bar.addView(delBtn);

        // Switch IME picker
        TextView imeBtn = makeToolbarChip("切输入法", COL_KEY_FN, isLandscape);
        imeBtn.setOnClickListener(v -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showInputMethodPicker();
            }
        });
        bar.addView(imeBtn);

        // Hide keyboard button
        TextView hideBtn = makeToolbarChip("收起", COL_KEY_FN, isLandscape);
        hideBtn.setOnClickListener(v -> requestHideSelf(0));
        bar.addView(hideBtn);

        scroll.addView(bar);
        return scroll;
    }

    private void addShortcutChip(LinearLayout bar, String label, int keyCode,
                                 boolean ctrl, boolean shift, boolean isLandscape) {
        TextView btn = makeToolbarChip(label, COL_KEY_FN, isLandscape);
        btn.setOnClickListener(v -> {
            InputConnection ic = getCurrentInputConnection();
            if (ic == null) return;
            sendComboShortcut(ic, keyCode, ctrl, shift, false);
        });
        bar.addView(btn);
    }

    private View buildModNavRow(boolean isLandscape) {
        LinearLayout row = makeKeyRow(isLandscape ? 30 : 36);

        ctrlKeyView = makeRowKey("Ctrl", 1.15f, COL_KEY_FN, isLandscape);
        ctrlKeyView.setOnClickListener(v -> {
            ctrlState = (ctrlState + 1) % 3;
            refreshUiStates();
        });
        row.addView(ctrlKeyView);

        altKeyView = makeRowKey("Alt", 1.0f, COL_KEY_FN, isLandscape);
        altKeyView.setOnClickListener(v -> {
            altState = (altState + 1) % 3;
            refreshUiStates();
        });
        row.addView(altKeyView);

        addSpecialRowKey(row, "Home", 1.0f, KeyEvent.KEYCODE_MOVE_HOME, isLandscape);
        addSpecialRowKey(row, "End", 1.0f, KeyEvent.KEYCODE_MOVE_END, isLandscape);
        addSpecialRowKey(row, "←", 0.95f, KeyEvent.KEYCODE_DPAD_LEFT, isLandscape);
        addSpecialRowKey(row, "↓", 0.95f, KeyEvent.KEYCODE_DPAD_DOWN, isLandscape);
        addSpecialRowKey(row, "↑", 0.95f, KeyEvent.KEYCODE_DPAD_UP, isLandscape);
        addSpecialRowKey(row, "→", 0.95f, KeyEvent.KEYCODE_DPAD_RIGHT, isLandscape);

        return row;
    }

    private LinearLayout buildAlphaPage(boolean isLandscape) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int rowH = isLandscape ? 34 : 44;

        // Number row
        LinearLayout r0 = makeKeyRow(isLandscape ? 30 : 38);
        for (char c : "1234567890".toCharArray()) {
            addCharRowKey(r0, c, 1f, false, isLandscape);
        }
        page.addView(r0);

        // QWERTY row
        LinearLayout r1 = makeKeyRow(rowH);
        for (char c : "qwertyuiop".toCharArray()) {
            addCharRowKey(r1, c, 1f, true, isLandscape);
        }
        page.addView(r1);

        // ASDF row
        LinearLayout r2 = makeKeyRow(rowH);
        for (char c : "asdfghjkl".toCharArray()) {
            addCharRowKey(r2, c, 1f, true, isLandscape);
        }
        page.addView(r2);

        // ZXCV row + Shift + Backspace
        LinearLayout r3 = makeKeyRow(rowH);
        shiftKeyView = makeRowKey("Shift", 1.45f, COL_KEY_FN, isLandscape);
        shiftKeyView.setOnClickListener(v -> {
            shiftState = (shiftState + 1) % 3;
            refreshUiStates();
        });
        r3.addView(shiftKeyView);

        for (char c : "zxcvbnm".toCharArray()) {
            addCharRowKey(r3, c, 1f, true, isLandscape);
        }

        r3.addView(makeBackspaceKey(1.45f, isLandscape));
        page.addView(r3);

        // Bottom row
        LinearLayout r4 = makeKeyRow(rowH);
        TextView symBtn = makeRowKey("?123", 1.35f, COL_KEY_FN, isLandscape);
        symBtn.setOnClickListener(v -> {
            symbolPage = true;
            refreshUiStates();
        });
        r4.addView(symBtn);

        addCharRowKey(r4, ',', 0.85f, false, isLandscape);
        addCharRowKey(r4, '/', 0.85f, false, isLandscape);

        TextView spaceBtn = makeRowKey("Space", 3.4f, COL_KEY, isLandscape);
        spaceBtn.setOnClickListener(v -> sendChar(' '));
        r4.addView(spaceBtn);

        addCharRowKey(r4, '.', 0.85f, false, isLandscape);
        addCharRowKey(r4, '-', 0.85f, false, isLandscape);

        TextView enterBtn = makeRowKey("Enter", 1.7f, COL_ACCENT, isLandscape);
        enterBtn.setOnClickListener(v -> sendSpecialKey(KeyEvent.KEYCODE_ENTER));
        r4.addView(enterBtn);

        page.addView(r4);
        return page;
    }

    private LinearLayout buildSymbolPage(boolean isLandscape) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int rowH = isLandscape ? 34 : 44;

        LinearLayout r0 = makeKeyRow(isLandscape ? 30 : 38);
        for (char c : "!@#$%^&*()".toCharArray()) {
            addCharRowKey(r0, c, 1f, false, isLandscape);
        }
        page.addView(r0);

        LinearLayout r1 = makeKeyRow(rowH);
        for (char c : "`~-_=+[]{}".toCharArray()) {
            addCharRowKey(r1, c, 1f, false, isLandscape);
        }
        page.addView(r1);

        LinearLayout r2 = makeKeyRow(rowH);
        for (char c : "\\|;:'\"<>/?".toCharArray()) {
            addCharRowKey(r2, c, 1f, false, isLandscape);
        }
        page.addView(r2);

        // F1 - F10 + Backspace
        LinearLayout r3 = makeKeyRow(rowH);
        for (int i = 1; i <= 8; i++) {
            addSpecialRowKey(r3, "F" + i, 1f, KeyEvent.KEYCODE_F1 + (i - 1), isLandscape);
        }
        r3.addView(makeBackspaceKey(1.5f, isLandscape));
        page.addView(r3);

        // Bottom row
        LinearLayout r4 = makeKeyRow(rowH);
        TextView abcBtn = makeRowKey("ABC", 1.4f, COL_KEY_FN, isLandscape);
        abcBtn.setOnClickListener(v -> {
            symbolPage = false;
            refreshUiStates();
        });
        r4.addView(abcBtn);

        addSpecialRowKey(r4, "F9", 0.9f, KeyEvent.KEYCODE_F9, isLandscape);
        addSpecialRowKey(r4, "F10", 0.9f, KeyEvent.KEYCODE_F10, isLandscape);
        addSpecialRowKey(r4, "F11", 0.9f, KeyEvent.KEYCODE_F11, isLandscape);
        addSpecialRowKey(r4, "F12", 0.9f, KeyEvent.KEYCODE_F12, isLandscape);

        TextView spaceBtn = makeRowKey("Space", 2.4f, COL_KEY, isLandscape);
        spaceBtn.setOnClickListener(v -> sendChar(' '));
        r4.addView(spaceBtn);

        TextView enterBtn = makeRowKey("Enter", 1.6f, COL_ACCENT, isLandscape);
        enterBtn.setOnClickListener(v -> sendSpecialKey(KeyEvent.KEYCODE_ENTER));
        r4.addView(enterBtn);

        page.addView(r4);
        return page;
    }

    private TextView makeBackspaceKey(float weight, boolean isLandscape) {
        TextView bs = makeRowKey("⌫", weight, COL_KEY_FN, isLandscape);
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

    private LinearLayout makeKeyRow(int heightDp) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp));
        lp.bottomMargin = dp(3);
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
                ? (text.length() > 2 ? 11f : 14f)
                : (text.length() > 2 ? 12f : 16f);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        setKeyBg(tv, bgColor);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
        int m = dp(2);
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

    private TextView makeToolbarChip(String text, int bgColor, boolean isLandscape) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COL_TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setAllCaps(false);
        tv.setSingleLine(true);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, isLandscape ? 11.5f : 12.5f);
        int padH = dp(isLandscape ? 9 : 11);
        tv.setPadding(padH, 0, padH, 0);
        setKeyBg(tv, bgColor);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        int m = dp(2);
        lp.setMargins(m, 0, m, 0);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void refreshKeyVisual(TextView tv, int defaultColor) {
        if (tv == shiftKeyView) {
            setKeyBg(tv, modColor(shiftState));
        } else if (tv == ctrlKeyView) {
            setKeyBg(tv, modColor(ctrlState));
        } else if (tv == altKeyView) {
            setKeyBg(tv, modColor(altState));
        } else {
            setKeyBg(tv, defaultColor);
        }
    }

    private int modColor(int state) {
        if (state == MOD_LOCK) return COL_LOCKED;
        if (state == MOD_LATCH) return COL_ACCENT;
        return COL_KEY_FN;
    }

    private void setKeyBg(View v, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(6));
        v.setBackground(d);
    }

    private void refreshUiStates() {
        if (alphaContainer != null && symbolContainer != null) {
            alphaContainer.setVisibility(symbolPage ? View.GONE : View.VISIBLE);
            symbolContainer.setVisibility(symbolPage ? View.VISIBLE : View.GONE);
        }
        if (modeBadgeView != null) {
            modeBadgeView.setText(directMode ? "DD直通" : "标准模式");
            setKeyBg(modeBadgeView, directMode ? COL_DD_ON : COL_STD_ON);
        }
        if (pasteBtnView != null) {
            pasteBtnView.setText(pasting ? "停止粘贴" : "粘贴剪贴板");
            setKeyBg(pasteBtnView, pasting ? COL_PASTE_ACTIVE : COL_PASTE_BG);
        }
        if (shiftKeyView != null) {
            shiftKeyView.setText(shiftState == MOD_LOCK ? "CAPS" : "Shift");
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
