package com.droiddeck.keybridge;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
 * Simple setup and diagnostic activity for DroidDeck KeyBridge IME.
 */
public class MainActivity extends Activity {

    private TextView statusText;
    private TextView clipPreview;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF12151C);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        root.setPadding(p, dp(40), p, p);

        TextView title = new TextView(this);
        title.setText("DroidDeck 直通键盘");
        title.setTextColor(0xFFECEFF4);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        root.addView(title);

        TextView desc = new TextView(this);
        desc.setText("专为 DroidDeck v0.8.0 桌面模式设计：绕过失效的 Wayland text-input 回退通道，将所有英文按键与手机剪贴板内容转译为硬件 KeyEvent 直通 wl_keyboard。");
        desc.setTextColor(0xFFAAB4C8);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(8);
        dlp.bottomMargin = dp(18);
        desc.setLayoutParams(dlp);
        root.addView(desc);

        statusText = new TextView(this);
        statusText.setTextColor(0xFF8BE9A8);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        statusText.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(0xFF1C2330);
        sbg.setCornerRadius(dp(8));
        statusText.setBackground(sbg);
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

        EditText testBox = new EditText(this);
        testBox.setHint("点这里可测试键盘弹出（进入 DroidDeck 会自动切到 DD直通 模式）");
        testBox.setHintTextColor(0xFF7B8599);
        testBox.setTextColor(0xFFECEFF4);
        testBox.setBackgroundColor(0xFF1C212D);
        testBox.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = dp(16);
        testBox.setLayoutParams(elp);
        root.addView(testBox);

        scroll.addView(root);
        setContentView(scroll);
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

        StringBuilder sb = new StringBuilder();
        sb.append("启用状态：").append(enabled ? "已启用" : "未启用（请点步骤1）").append("\n");
        sb.append("当前默认：").append(selected ? "DroidDeck 直通键盘" : "其他输入法（可在 DroidDeck 里切换）");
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
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(8));
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.topMargin = dp(12);
        b.setLayoutParams(lp);
        return b;
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
