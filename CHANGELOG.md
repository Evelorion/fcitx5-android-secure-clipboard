# 更新日志

## 1.6（2026-12-16）

### 新增

- **Gboard Material You (M3) 风格键盘 UI 重构**：
  - 新增 `GboardLight` / `GboardDark` Material 3 预设主题，Android 12+ 默认启用 Monet 动态取色（Material You），低版本自动回退至 Gboard M3 亮/暗配色。
  - 全面对齐 Gboard 视觉与交互细节：有边框圆角按键（`9dp` 圆角、`5dp` 纵向间距）、水波纹点击反馈、胶囊形回车键（`button_return`）与功能切换键（`button_layout_switch`）、右上角半透明符号角标与空格键方案标签、Gboard 九宫格展开图标（`ic_gboard_grid_24`）、胶囊形剪贴板建议气泡、紧凑圆角候选词高亮与水滴形按键气泡预览。
  - 默认展开工具栏并开启按键热区扩展，完整保留双通道安全剪贴板盾牌摘录、历史面板及遮罩交互。
- **单 APK 原生内置 Rime（中州韵）引擎 + 雾凇拼音（`rime-ice`）**：
  - 将 `fcitx5-rime`（`librime 1.16.1` + `librime-lua` + `librime-octagram` + `librime-predict`）直接静态编译整合进主应用 `:app`，无需额外安装外部 `plugin.rime` 插件包（自动跳过同名外部 Rime 插件避免冲突）。
  - 内置完整雾凇拼音（`iDvel/rime-ice`）词库、Lua 脚本、OpenCC 繁简/Emoji 滤镜及全拼 + 7 种双拼方案（自然码、小鹤、微软、搜狗、智能 ABC、拼音加加、紫光双拼）；首次安装启动自动启用并默认激活 `rime`。
- **可选按需启用「万象 LTS 语法模型」（默认关闭、零后台下载）**：
  - 在「设置 → 附加组件 → 中州韵 (Rime)」及主设置页新增「万象语法模型（可选）」独立管理页（`WanxiangSettingsFragment` + `WanxiangModelManager`）。
  - 默认关闭且 APK 不打包 366 MB 模型文件；仅在用户主动开启下载时通过 HTTPS 多镜像流式下载 `wanxiang-lts-zh-hans.gram`（`383,924,268` 字节），或由用户通过 SAF 选择本地 `.gram` 文件离线导入，强制校验完整 SHA-256（`8faf066988a00fdd31e0d80f231e0b8db8ea78f3412b3214c700fd3ebb53af0e`）后自动写入 `wanxiang_grammar.yaml` 并触发 Rime 重新部署，亦支持一键停用或彻底删除模型释放空间。
  - 为支持用户主动触发的模型下载，Manifest 新增 `android.permission.INTERNET` 权限（输入引擎与双通道安全剪贴板本身无任何联网行为）。

### 安全与隐私加固

- **`FcitxDataProvider` 沙箱边界校验与敏感目录隔离**：
  - 引入 `DataProviderSandbox`，对所有 `DocumentsProvider` 请求的 `documentId` 执行 `canonicalFile` 规范化路径校验，阻断 `../` 路径穿越、软链接越界以及 `isChildDocument` 字符串前缀碰撞（如 `files_evil`）。
  - 在目录列举、全文搜索、复制及读写接口中彻底隐藏并拦截安全剪贴板导出目录 `secure-exports`、`*.fcsc` 加密备份文件以及 `clbdb*` / `secure_clbdb*` 剪贴板数据库文件；对新建/重命名 `displayName` 做严格消毒并禁止删除、移动或重命名根目录。
- **用户输入事件日志全面脱敏与日志页防截屏**：
  - 重写 `FcitxEvent`（`CommitStringEvent`、`ClientPreeditEvent`、`CandidateListEvent`、`PagedCandidateEvent`、`InputPanelEvent`、`KeyEvent`、`UnknownEvent`）的 `toString()`，并清理 `FcitxInputMethodService` 中的 `updateComposingText` 与 `Skipped KeyEvent` 日志，仅保留长度、光标偏移与状态元数据，杜绝用户输入明文、拼音编码、候选词、按键 `KeySym` 及 Unicode 码点写入 Logcat。
  - `LogActivity`（实时日志与崩溃日志页）启用 `WindowManager.LayoutParams.FLAG_SECURE`，防止日志界面被截屏、录屏或在系统最近任务缩略图中泄露。
  - 新增 `SecurityHardeningTest` 单元测试覆盖沙箱路径穿越拦截、敏感文件隐藏及输入事件日志零明文泄露校验。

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
