# DroidDeck KeyBridge (DroidDeck 直通键盘)

一款极简、零外部依赖的 Android 软键盘插件（IME），专为解决 **DroidDeck v0.8.0** 在桌面模式（KDE Plasma nested `kwin_wayland`）下手机输入法无法输入英文及剪贴板无法同步的问题。

## 原理

* DroidDeck v0.8.0 的 `KeyboardHost$KeyConnection.commitText()` 会把普通输入法提交的字符发送到 `WaylandCompositor.textInputCommit()`（`zwp_text_input_v3` → X11 `droiddeck-text-input` 回退），在嵌套 KWin 的原生 Wayland 桌面应用中会丢失输入。
* 本输入法在检测到 DroidDeck（`com.droiddeck.launcher`）时自动启用 **DD直通** 模式，将所有按键与剪贴板 ASCII 字符全部通过 `InputConnection.sendKeyEvent()` 转为硬件 `KeyEvent`，直通 `SessionActivity.dispatchKeyEvent()` → `GuestKeys.send()` → `WaylandCompositor.nativeSendKey()`（标准 `wl_keyboard` 通道）。
* 针对 `KeyboardHost.softControl()` 拦截的 4 个控制键：
  * `Enter` 使用 `KEYCODE_NUMPAD_ENTER (160)`（直接映射为 `evdev 28`）。
  * `Backspace / Tab / Delete` 通过附带 `META_SHIFT_ON`（且不按下物理 `KEY_LEFTSHIFT`）绕过 `softControl`，输出纯净控制键。

## 功能

* **纯硬件键码英文键盘**：数字行、QWERTY、全套 US-ASCII 符号、`F1–F12`、方向键、`Home/End`、`Esc/Tab/Del`、粘滞修饰键（`Shift / Ctrl / Alt`）、长按连续退格。
* **手机剪贴板一键敲入**：顶栏点击「粘贴剪贴板」，读取安卓剪贴板并将所有 ASCII 文本（含英文、数字、符号、命令、网址、换行）自动转译为硬件键码逐字敲入桌面端。
* **桌面常用快捷键栏**：一键发送 `Ctrl+V`、`Ctrl+Shift+V`（终端粘贴）、`Ctrl+C`、`Ctrl+A`、`Ctrl+Z` 及一键切换输入法。
* **横屏紧凑布局**：禁用全屏编辑模式，适配桌面端横屏操作。

## 安装与使用

1. 安装 [DroidDeckKeyBridge.apk](./DroidDeckKeyBridge.apk)。
2. 若使用小米/红米（HyperOS/MIUI）、荣耀、华为等国产系统，先在系统「语言和输入法」设置中关闭 **安全键盘**（避免系统劫持 DroidDeck 的密码框属性）。
3. 打开 **DroidDeck KeyBridge**，按页面引导启用并切换为「DroidDeck 直通键盘」。
4. 在 DroidDeck 桌面模式呼出键盘，确认左上角显示绿色 **`DD直通`** 即可正常输入英文与粘贴剪贴板。
