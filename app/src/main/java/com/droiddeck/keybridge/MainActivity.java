package com.droiddeck.keybridge;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * Simple setup, orientation-preview, and diagnostic activity for DroidDeck KeyBridge IME.
 */
public class MainActivity extends Activity {

    private TextView statusText;
    private TextView clipPreview;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        boolean isLandscape = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF12151C);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(isLandscape ? 16 : 20);
        root.setPadding(p, dp(isLandscape ? 14 : 36), p, dp(isLandscape ? 16 : 28));

        // Top bar: Title + Landscape/Portrait rotation toggle
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("DroidDeck 直通键盘");
        title.setTextColor(0xFFECEFF4);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, isLandscape ? 18f : 22f);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topBar.addView(title);

        TextView rotateBtn = new TextView(this);
        rotateBtn.setText(isLandscape ? "切回竖屏" : "横屏排布");
        rotateBtn.setTextColor(Color.WHITE);
        rotateBtn.setGravity(Gravity.CENTER);
        rotateBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        rotateBtn.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        rotateBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable rbg = new GradientDrawable();
        rbg.setColor(isLandscape ? 0xFF1E7E48 : 0xFF28486B);
        rbg.setCornerRadius(dp(8));
        rotateBtn.setBackground(rbg);
        rotateBtn.setOnClickListener(v -> {
            if (isLandscape) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            } else {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            }
        });
        topBar.addView(rotateBtn);
        root.addView(topBar);

        if (isLandscape) {
            // In landscape layout-tuning mode, put test input & orientation controls right at the top
            TextView landTip = new TextView(this);
            landTip.setText("当前为横屏排布模式：点击下方输入框呼出键盘 → 点顶栏「悬浮」→ 点顶部控制条「🔒」解锁拖动，即可直接调整并保存横屏下的悬浮键位预设。");
            landTip.setTextColor(0xFFAAB4C8);
            landTip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            LinearLayout.LayoutParams ltlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ltlp.topMargin = dp(8);
            landTip.setLayoutParams(ltlp);
            root.addView(landTip);

            root.addView(buildTestBox());

            LinearLayout flipRow = new LinearLayout(this);
            flipRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.topMargin = dp(10);
            flipRow.setLayoutParams(flp);

            TextView leftLandBtn = makeCompactBtn("正向横屏", 0xFF2B3244);
            leftLandBtn.setOnClickListener(v ->
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
            flipRow.addView(leftLandBtn);

            TextView rightLandBtn = makeCompactBtn("反向横屏", 0xFF2B3244);
            rightLandBtn.setOnClickListener(v ->
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE));
            flipRow.addView(rightLandBtn);

            TextView autoLandBtn = makeCompactBtn("自动横屏", 0xFF28486B);
            autoLandBtn.setOnClickListener(v ->
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE));
            flipRow.addView(autoLandBtn);

            root.addView(flipRow);
        } else {
            TextView desc = new TextView(this);
            desc.setText("专为 DroidDeck v0.8.0 桌面模式设计：绕过失效的 Wayland text-input 回退通道，将英文按键、剪贴板内容及悬浮映射按键转译为硬件 KeyEvent 直通 wl_keyboard。");
            desc.setTextColor(0xFFAAB4C8);
            desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = dp(8);
            dlp.bottomMargin = dp(14);
            desc.setLayoutParams(dlp);
            root.addView(desc);
        }

        statusText = new TextView(this);
        statusText.setTextColor(0xFF8BE9A8);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        statusText.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(0xFF1C2330);
        sbg.setCornerRadius(dp(8));
        statusText.setBackground(sbg);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.topMargin = dp(isLandscape ? 12 : 0);
        statusText.setLayoutParams(stlp);
        root.addView(statusText);

        Button btnEnable = makeBtn("1. 前往系统设置开启「DroidDeck 直通键盘」", 0xFF2F6FED);
        btnEnable.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        root.addView(btnEnable);

        Button btnPick = makeBtn("2. 切换当前输入法为「DroidDeck 直通键盘」", 0xFF1E7E48);
        btnPick.setOnClickListener(v -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showInputMethodPicker();
        });
        root.addView(btnPick);

        Button btnOverlay = makeBtn("3. 开启悬浮窗权限（悬浮按键模式必需）", 0xFF28486B);
        btnOverlay.setOnClickListener(v -> {
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        });
        root.addView(btnOverlay);

        Button btnClip = makeBtn("测试读取当前手机剪贴板", 0xFF2B3244);
        btnClip.setOnClickListener(v -> refreshClipboardPreview());
        root.addView(btnClip);

        clipPreview = new TextView(this);
        clipPreview.setTextColor(0xFFD8DEE9);
        clipPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        clipPreview.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(0xFF1A1F2B);
        cbg.setCornerRadius(dp(8));
        clipPreview.setBackground(cbg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(10);
        clipPreview.setLayoutParams(clp);
        clipPreview.setText("剪贴板预览：（点击上方按钮读取）");
        root.addView(clipPreview);

        if (!isLandscape) {
            root.addView(buildTestBox());
        }

        scroll.addView(root);
        setContentView(scroll);
    }

    private EditText buildTestBox() {
        EditText testBox = new EditText(this);
        testBox.setHint("点这里呼出键盘或测试悬浮按键（进入 DroidDeck 自动切 DD直通）");
        testBox.setHintTextColor(0xFF7B8599);
        testBox.setTextColor(0xFFECEFF4);
        testBox.setBackgroundColor(0xFF1C212D);
        testBox.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = dp(12);
        testBox.setLayoutParams(elp);
        return testBox;
    }

    private TextView makeCompactBtn(String text, int bgColor) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        tv.setPadding(dp(8), dp(10), dp(8), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(8));
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        tv.setLayoutParams(lp);
        return tv;
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStatus();
    }

    private void updateStatus() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        boolean enabled = false;
        if (imm != null) {
            List<InputMethodInfo> list = imm.getEnabledInputMethodList();
            for (InputMethodInfo info : list) {
                if (getPackageName().equals(info.getPackageName())) {
                    enabled = true;
                    break;
                }
            }
        }
        String current = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        boolean selected = current != null && current.startsWith(getPackageName() + "/");
        boolean overlayGranted = Settings.canDrawOverlays(this);

        StringBuilder sb = new StringBuilder();
        sb.append("输入法启用：").append(enabled ? "已启用" : "未启用（请点步骤1）").append("\n");
        sb.append("当前默认：").append(selected ? "DroidDeck 直通键盘" : "其他输入法（可在 DroidDeck 里切换）").append("\n");
        sb.append("悬浮窗权限：").append(overlayGranted ? "已授权（可使用悬浮按键）" : "未授权（如需悬浮按键请点步骤3）");
        statusText.setText(sb.toString());
    }

    private void refreshClipboardPreview() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            Toast.makeText(this, "无法获取剪贴板服务", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            clipPreview.setText("剪贴板预览：（空）");
            return;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        if (text == null) {
            clipPreview.setText("剪贴板预览：（非文本）");
            return;
        }
        String s = text.toString();
        int ascii = 0, skipped = 0;
        for (int i = 0; i < s.length(); i++) {
            if (AsciiKeyMapper.mapChar(s.charAt(i)) != null) ascii++;
            else skipped++;
        }
        String preview = s.length() > 160 ? s.substring(0, 160) + "..." : s;
        clipPreview.setText("剪贴板（可直通 " + ascii + " 字符，非ASCII " + skipped + "）：\n" + preview);
    }

    private Button makeBtn(String text, int bgColor) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(8));
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        lp.topMargin = dp(10);
        b.setLayoutParams(lp);
        return b;
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
