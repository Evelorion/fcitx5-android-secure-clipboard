# 更新日志

## 1.5（2026-12-02）

### 修复

- **修复 Android 16/17 及 OTA/重启后启动原生闪退（`AddonInstance::findCall` 空指针）**：
  - `DataManager.sync()` 在校验 `descriptor.json` 哈希一致时，补充检查实际落盘文件是否缺失、软链接是否失效或非空文件被截断为 0 字节；一旦发现异常自动重新解压修复，不再静默跳过。
  - `descriptor.json` 改用临时文件原子写入，并保护旧数据清理逻辑（`oldDataDir != dataDir`）以及插件资源读取容错。
  - `native-lib.cpp`（`Fcitx::startup` / `startupFcitx`）对 `androidfrontend` 判空并安全退出，不再直接空指针 `SIGSEGV`；`Fcitx.nativeStartup()` 在启动失败时自动执行 `DataManager.deleteAndSync()` 重建资源并重试一次，`FcitxDispatcher` 在异常退出时正确重置运行状态。
  - 修复 Windows 构建环境下 `DataDescriptorPlugin` 生成目录键未归一化反斜杠的问题，消除 `assets/descriptor.json` 中的 `\` 目录项。
- **修复安全剪贴板 3 项保护漏洞**：
  - `ClipboardEditActivity` 在安全模式下启用 `FLAG_SECURE`（防截屏/录屏/最近任务缩略图泄露），并在解密读取前强制通过设备锁屏认证（`secureClipboardRequireAuth`），认证期间阻止 `onStop()` 提前销毁或未认证误写库。
  - 剪贴板面板长按“查看明文”（`ClipboardWindow.revealSecureEntry`）与隐私历史页“查看明文”（`SecureHistoryActivity.revealRecord`）在启用 `secureClipboardRequireAuth` 时统一校验 `SecureUnlockGate`。
  - 无障碍悬浮按钮（`SecureSelectionAccessibilityService`）新增订阅 `typeWindowStateChanged`，切换应用窗口时立即销毁悬浮按钮并清空内存中的 `pendingText`。

## 1.4（2026-10-31）

### 修复

- 放宽文本选择菜单/分享的 MIME 匹配：ACTION_PROCESS_TEXT 和 ACTION_SEND 现在接受任意 text/... 类型（包括 text/html、带 charset 参数以及不提供 MIME 类型的情况），修复部分第三方 App（如 GitHub App、Edge 等）长按选中文字时菜单里不出现“保存选中文字”的问题。

### 说明

- 仍然无法把菜单项注入完全不使用 Android 标准文本选择菜单的自绘 App；这类 App 可使用 1.3 新增的无障碍悬浮“安全保存”按钮，或直接普通复制（自动加密捕获）。

## 1.3（2026-10-31）

### 新增

- 可选「全局安全复制按钮（无障碍）」：在系统无障碍设置中启用后，任意 App 选中文字时屏幕右上角会显示“安全保存”悬浮按钮，点击即可加密保存。适用于不支持 ACTION_PROCESS_TEXT 的第三方 App（例如 GitHub App 的自定义文本选择菜单）。

### 说明

- 该功能默认关闭，必须由用户在系统设置 → 无障碍 中手动启用小企鹅的服务；服务只读取当前选中文字，不记录、不联网。
- 部分 App 的自定义文本选择不会向无障碍服务暴露选区，此时悬浮按钮不会出现，可改用普通复制（自动加密捕获）或分享。

## 1.2（2026-10-31）

### 新增

- 虚拟键盘设置新增「长按空格键切换到语音输入」开关；开启后长按空格会切换到「首选语音输入」中选择的语音输入法。
- 新增功能界面支持多语言：跟随系统语言显示英语 / 简体中文 / 繁体中文（含香港）/ 日语。

### 修复

- 安全模式下剪贴板面板之前始终显示同一句遮罩文字；现在默认显示解密后的文本，「隐藏安全历史内容」开关也真正生效。
- 从其他 App 复制的富文本/混合剪贴板（同时含 text/plain 与 text/html 等）之前会被丢弃；现在会提取文字并加密保存。
- 打开剪贴板面板时会补读一次当前系统剪贴板，避免 Fcitx 进程未监听时漏掉复制。
- “首选语音输入”现在只打开长按空格语音开关也可选择，不再依赖“显示语音输入按钮”。

### 说明

- 部分第三方 App（例如 GitHub App）的文本选择菜单不实现 Android 标准 ACTION_PROCESS_TEXT，因此长按菜单里不会出现“保存选中文字/加密复制”。可以改用普通复制（本版本会自动加密捕获），或在输入框中选中文字后用输入法工具栏的盾牌按钮，或通过系统分享发送给小企鹅。
- 安全模式的自动捕获要求小企鹅为系统默认输入法。

## 1.1（2026-10-31）

- 首个正式发行版（release 签名，R8）：双通道加密安全剪贴板、加密存储、私有粘贴、隐私历史、加密备份、插件隔离、红队测试与审计文档。

## 1.0（2026-10-31）

- 初始实现与测试版本（debug 签名）：安全摘录、普通复制保护、加密 Room 库、旧明文迁移、JUnit 测试与模拟器实测。
