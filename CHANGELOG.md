# 更新日志

## 1.8.2（2026-12-18）

### 交互修复与体验优化

- **修复 AI 下词联想栏无法一键返回顶部工具栏的问题（`CandidateUi` + `KawaiiBarComponent` + `KeyboardWindow`）**：
  - **联想模式左侧常驻 Gboard 网格工具栏快捷圆钮（`⊞`）**：与常规顶栏左侧圆钮同位置、同胶囊样式，点击后立即收起联想胶囊并直接展开剪贴板 / AI 助手 / 表情等工具栏（正常拼音输入选词时自动隐藏，保持候选词全宽展示）。
  - **联想模式右侧新增 `✕` 一键关闭按钮（`ic_gboard_close_24`）**：点击即刻关闭当前联想栏返回默认顶栏，同时保留向下滑动收起键盘手势。
  - **联动 `?123` 数字符号切换键**：切换至数字/符号布局（`LayoutSwitchAction`）时自动收起 AI 下词联想栏。

## 1.8.1（2026-12-18）

### 修复与数据持久化加固

- **彻底解决应用覆盖升级时 AI 学习记忆丢失问题**：
  - **收起键盘即时加密刷盘与双文件断电自愈（`FcitxInputMethodService` + `SmartLearningEngine` + `EncryptedAiMemoryVault`）**：在 `onFinishInputView` / `onWindowHidden`（离开输入框或收起键盘瞬间）立即触发后台加密落盘，`onDestroy` 同步刷盘，打字防抖缩短至 `1.2 秒`；落盘采用 `.tmp` + `FileDescriptor.sync()` 强制刷存，并在替换前自动保留上一份完好密文至 `ai_memory.enc.bak`（若升级杀进程导致主文件截断，重启自动从 `.bak` 无损自愈）。
  - **冷启动加载异步屏障与 Keystore 防空覆盖保护**：读取阶段严格改用只读不覆盖别名的 `getExistingKey()`；后台训练与保存协程全部通过 `initialLoadJob.join()` 等待冷启动恢复完成后再叠加新输入；若磁盘已存在记忆库但 Keystore 暂态未就绪，自动进入防覆盖保护模式（拒绝空模型覆盖旧文件，就绪后自动将内存新词与历史记忆无损合并）；Direct Boot 解锁前不触碰凭据加密区记忆库。
  - **跨版本词条名称动态映射与维度自适应加载（`ContinualNeuralNetwork`）**：检查点恢复由固定下标改为按词条 `String` 名称精确映射合并 + 矩阵维度自适应校验，彻底杜绝后续版本扩充内置语义种子词或升级网络维度时造成个人词条错位或丢失；同时支持高达 5 字未登录专名/菜名（如「潮汕牛肉锅」）整体合并。
- **新增口令强加密 `.fcai` AI 记忆备份导出与无损合并导入（`AiSettingsFragment`）**：
  - 在「设置 → AI 智适应中心」新增 **「导出加密 AI 记忆备份 (`.fcai`)」** 与 **「导入并合并加密 AI 记忆备份」**，采用 `PBKDF2-HMAC-SHA256`（210,000 次迭代 + 16 字节随机盐）+ `AES-256-GCM` 口令加密（文件 0 明文，且在 `FcitxDataProvider` 沙箱中隔离），即使卸载重装或更换新手机也可一键迁移并与当前已学词汇按频次权重无损合并；同时接入记忆库异步加载完成实时 UI 刷新，全套 JVM 单测扩展至 **107 项**。

## 1.8（2026-12-18）

### 新增

- **端侧在线持续学习神经网络引擎（`ContinualNeuralNetwork` + `SmartLearningEngine`）**：
  - 原生实现零第三方推理框架膨胀的端侧持续学习神经网络：**词 + 精确无碰撞字级组合子词向量（`D=48`）** + **拼音字符 N-Gram 子词编码器（`D_phon=16`）** + **应用哈希桶与 5 大场景嵌入（`D_app=16`）** + **4 词前文因果自注意力池化（Causal Self-Attention）** + **2 层 SiLU 残差高速公路网络（`128 → 64 → 48`）**。
  - **真在线解析反向传播（Analytical Backpropagation）**：读取光标前文（`getTextBeforeCursor`）与用户实际选词反馈，在后台独立单并发协程中运行加性边距对比列表交叉熵损失（Additive-Margin Contrastive Listwise Softmax Cross-Entropy）、带衰减上界的二阶矩自适应优化器（防止长期使用学习率僵化）、L2-SP 先验锚定正则（防止灾难性遗忘）与行范数投影约束。
  - **极致性能与雾凇拼音深度协同**：单次 16 候选前向重排均值 **~0.06 ms**，后台单步反向传播均值 **~0.14 ms**，活跃内存 **< 2.5 MB**；100% 保留内置 `fcitx5-rime` + 雾凇拼音（`rime-ice`）原生解码与造词，通过 `nativeIndices` 无损回传真实候选序号。
- **零误扰智能下词联想与个人高频偏好关联**：
  - 引入**零上下文基线差分增益（Contextual Lift）+ 48 维余弦方向对齐门控**，对「好 / 嗯 / 好的 / 收到」等独立完结回复词静音保护，消除场景偏置导致的乱弹推荐。
  - 支持三字及以上短语自动分词、句末语气/动态助词（「吧 / 呢 / 点 / 个 / 些 / 了」）语义穿透与余弦门控个人频次加权（如输入「我们去吃」或「我们去吃吧」自动优先联想用户平时输入最多的美食，且绝不混入无关领域高频词）；同步消除长句上屏异步事件竞态与连续按键顶栏闪烁。
- **硬件级 AES-256-GCM 神经网络记忆金库（`EncryptedAiMemoryVault`）**：
  - 所有神经网络权重采用**按行对称 Int8 量化 + GZIP 压缩**（落盘体积 < 300 KB），由 **Android Keystore 硬件级 AES-256-GCM**（绑定 `v3` AAD）加密存储。
  - 密码框、验证码/纯数字框与无痕学习标记（`IME_FLAG_NO_PERSONALIZED_LEARNING`）自动静音跳过；记忆库彻底排除于 Android 云备份与 `FcitxDataProvider` 沙箱之外，支持一键销毁并轮换硬件密钥。
- **键盘工具栏 `✨ AI 智适应助手` 与「AI 智适应中心」设置面板**：
  - 新增离线毫秒级**盘古中英排版**、**隐私脱敏打码**（手机号 / 邮箱 / IPv4 / 证件号）、**安全读取剪贴板**（严格遵循安全剪贴板加密策略）以及可选的**自有接口（BYOK）润色 / 正式书面 / 精简 / 中英互译 / 顺着帮回**（公网强制 `https://`，本地 Ollama 允许回环或私网 IP，密钥硬件加密保存）。
  - 新增「设置 → AI 智适应中心」态势仪表盘（仅展示脱敏统计与损失收敛状态，绝不回显明文词条）及各子模块独立开关。

### 界面与交互优化

- **顶部工具栏恢复饱满大图标并支持横向平滑滑动（`ButtonsBarUi` + `ToolButton`）**：
  - 移除多图标拥挤压缩，每个工具按钮固定不低于 `52dp × 40dp` 的宽敞触控区与饱满图标尺寸；当工具栏图标较多时自动启用无滚动条、带柔和边缘渐隐提示的 `HorizontalScrollView` 横向顺滑滑动。
- **完善双语资源与单元测试覆盖**：补全 AI 设置中心与助手面板完整中英文资源；全套 JVM 单元测试扩展至 **106 项**（含 6 层解析梯度与数值有限差分校验、5000 步终身可塑性压测、餐饮偏好关联与零误荐回归测试）。

## 1.7（2026-12-18）

### 新增

- **Google 官方 HCT 动态色彩引擎（Material You）**：
  - 新增 `DynamicColorEngine`（基于 Google 官方 `Hct` / `CAM16` + `DynamicScheme` 色彩科学），同时支持 **跟随系统壁纸自动取色**（Android 12+ 换壁纸自动变色）与 **自定义动态种子色**（内置 12 款 Google Pixel 精选种子色 + 任意色相/Hex 取色器，全 Android 版本可用）。
  - 支持 **6 种 Google 官方 Material 3 调色板风格**：`柔和 Tonal`（Pixel 默认）、`鲜明 Vibrant`、`灵动 Expressive`、`极简 Neutral`、`纯粹黑白 Monochrome`、`高保真原色 Fidelity`，并提供 **4 档动态对比度**（柔和 / 标准 / 增强 / 高对比）与 **AMOLED 纯黑深色底**（`#000000`）。
  - 在「设置 → 主题」顶部新增 Google 动态色彩快捷控制面板，一键启用昼夜自动切换动态主题并实时预览。
  - 新增多款精调 Material 3 内置主题（`SakuraLight` 樱花粉 M3、`EmeraldDark` 翡翠暗夜 M3，并重调 `GboardLight`、`GboardDark`、`AMOLEDBlack` 层次）。
- **高自由度可视化「主题工作室」（`CustomThemeActivity` 重构）**：
  - 顶部常驻拟真键盘与中文候选胶囊实时预览卡片（`ScaledKeyboardPreviewCard` + `KeyboardPreviewUi`），任何参数改动即时生效，取消退出自动回滚未保存的全局造型改动。
  - **动态色彩一键生成 & 壁纸智能取色**：支持点选种子色或点击「从当前背景壁纸自动提取动态主色」（Celebi 色彩量化与评分算法）一键生成全套和谐配色。
  - **背景壁纸与毛玻璃透视**：支持纯色主题与图片主题自由互转（随时添加/重裁/移除背景图），实时拖动壁纸明暗遮罩与**按键表面透明度**（`15%–100%` 毛玻璃透视效果）。
  - **按键造型、立体感与字体字重深度定制**：支持 **4 种造型预设**（`Gboard 胶囊混搭` / `统一圆角卡片` / `全胶囊圆润` / `无边框极简`）、圆角半径（`0–28dp`）、立体阴影深度（`0–6dp`）、描边粗细（`0–3dp`）、横纵间距、全局按键不透明度、**4 档字体字重**（Light / Regular / Medium / Bold）与字号比例缩放（`80%–130%`）。
  - **21 项精细部位独立 ARGB 调色器（`ThemeColorPickerDialog`）**：支持色相（H）、饱和度（S）、明度（V）、不透明度（Alpha）、`#AARRGGBB` 色值直输及 Material You 动态和谐色板点选，100% 兼容 `.zip` 主题导入导出。

### 视觉优化与修复

- **重绘全套 2dp 圆角现代按键图标**：重新设计 Shift 三态（普通/单次大写/大写锁定）、退格键、回车键及工具栏收起箭头矢量图标，消除旧版直角实心大块图标的笨重感，光学尺寸统一收敛至 `22dp`。
- **修复多处键盘与候选栏视觉细节**：
  - 修复深色动态主题下功能键（Shift/退格/`?123`）比字母键更亮发紫的反常层次，严格对齐真实 Gboard 深浅表面色阶；
  - 默认隐藏逗号键上方拥挤的小表情角标使底行 `,` 与 `.` 对称干净（长按菜单完整保留，可在主题配置中重新开启小图标）；
  - 修复有边框模式下空格键未独立应用 `spaceBarColor` 的问题；
  - 默认隐藏候选词之间生硬的 1px 竖向分割线（可在主题配置中开关），加宽单字候选胶囊内边距，消除拼音栏 `0.8f` 半透明发灰割裂感并改用强调色光标；
  - 将整个设置应用升级为 `Theme.Material3.DayNight.NoActionBar` + `DynamicColors`，并新增旧版配置一次性平滑升级迁移与 `DynamicColorEngineTest` 单元测试。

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
