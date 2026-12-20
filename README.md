# DroidDeck KeyBridge (DroidDeck 直通键盘)

一款极简、零外部依赖的 Android 软键盘插件（IME），专为解决 **DroidDeck v0.8.0** 在桌面模式（KDE Plasma nested `kwin_wayland`）下手机输入法无法输入英文及剪贴板无法同步的问题。

## 原理

* DroidDeck v0.8.0 的 `KeyboardHost$KeyConnection.commitText()` 会把普通输入法提交的字符发送到 `WaylandCompositor.textInputCommit()`（`zwp_text_input_v3` → X11 `droiddeck-text-input` 回退），在嵌套 KWin 的原生 Wayland 桌面应用中会丢失输入。
* 本输入法在检测到 DroidDeck（`com.droiddeck.launcher`）时自动启用 **DD直通** 模式，将所有按键与剪贴板 ASCII 字符全部通过 `InputConnection.sendKeyEvent()` 转为硬件 `KeyEvent`，直通 `SessionActivity.dispatchKeyEvent()` → `GuestKeys.send()` → `WaylandCompositor.nativeSendKey()`（标准 `wl_keyboard` 通道）。
* 针对 `KeyboardHost.softControl()` 拦截的 4 个控制键：
  * `Enter` 使用 `KEYCODE_NUMPAD_ENTER (160)`（直接映射为 `evdev 28`）。
  * `Backspace / Tab / Delete` 通过附带 `META_SHIFT_ON`（且不按下物理 `KEY_LEFTSHIFT`）绕过 `softControl`，输出纯净控制键。

## 功能

* **清爽 5 行主键盘布局**：精简顶栏（`DD直通` / `粘贴` / `悬浮` / `扩展 ▾` / `切法` / `收起`）+ 标准 4 行 QWERTY（ASDF 行半键缩进、5 键宽松底行），长按 QWERTY 第一行直出数字 `1–0`，长按 `,` / `.` 直出 `/` / `-`。
* **悬浮映射按键与 8 向虚拟摇杆**：点击顶栏「悬浮」可将大键盘折叠为 0 遮挡透明通道，在屏幕任意位置显示半透明独立悬浮键（支持任意 ASCII 键、方向键、修饰键及 `F1–F12`）与可开关的 **8 向虚拟摇杆**（支持映射 `WASD` 或 `↑↓←→`，斜向自动同时按住两个方向键并平滑切换）。支持**按下即按住（DOWN）/ 松开即抬起（UP）**、**多指同时操作**、**保存/切换/删除自定义预设**（同时记录键位、摇杆模式、横竖屏坐标、尺寸与透明度），并支持临时**清空为 0 控件显示**（仅留顶部迷你控制条，空配置不可保存）。
* **一键折叠扩展栏**：点击顶栏「扩展 ▾」展开桌面快捷操作（`Ctrl+V`、`终端粘贴 Ctrl+Shift+V`、`Ctrl+C`、`Ctrl+A`、`Ctrl+Z`、`Esc / Tab / Del`）与粘滞修饰键/导航键（`Ctrl / Alt / Home / End / 方向键`），收起状态下若有修饰键激活仍会在按钮上高亮提示。
* **完整符号与功能键分页**：`?123` 数字与常用符号页 + `Fn/符` 扩展符号与 `F1–F12` 功能键页，覆盖全套 US-ASCII 字符，并支持长按连续退格。
* **手机剪贴板一键敲入**：顶栏点击「粘贴 / 粘贴剪贴板」，读取安卓剪贴板并将所有 ASCII 文本（含英文、数字、符号、命令、网址、换行）自动转译为硬件键码逐字敲入桌面端。
* **横屏自适应居中布局**：禁用全屏编辑模式，压低总高度并在超宽横屏下自动居中留边，减少桌面画面遮挡。

## 安装与使用

1. 安装 [DroidDeckKeyBridge.apk](./DroidDeckKeyBridge.apk)。
2. 若使用小米/红米（HyperOS/MIUI）、荣耀、华为等国产系统，先在系统「语言和输入法」设置中关闭 **安全键盘**（避免系统劫持 DroidDeck 的密码框属性）。
3. 打开 **DroidDeck KeyBridge**，按页面引导启用并切换为「DroidDeck 直通键盘」。
4. 在 DroidDeck 桌面模式呼出键盘，确认左上角显示绿色 **`DD直通`** 即可正常输入英文与粘贴剪贴板。
