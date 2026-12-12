# Fold7 版本记录

简体中文 · [English](FOLD7-CHANGELOG.en.md)

## Android 测试版

### 0.1.12

Mac 确认是远程连接后，重连沿用之前请求的屏幕帧率。局域网恢复策略不变。虚拟屏移窗失败回退到实体屏，或串流确认窗口尺寸明显受限时，沿用实际画面，旋转和 Fit 不再触发重复移窗。切换来源后恢复按手机尺寸适配。

### 0.1.11

恢复早期按手机当前刷新率请求帧率的策略，用于对照虚拟屏表现。保留 0.1.10 的接收队列、解码和窗口适配。

### 0.1.10

恢复上报手机面板的实际尺寸，让移入虚拟屏的窗口按 Fold7 屏幕适配。移窗失败时，Mac 按真实窗口的现有尺寸串流。

### 0.1.9

保留紧凑虚拟屏并采用 iPhone 的默认尺寸策略。移入虚拟屏失败时，Mac 按真实窗口原有尺寸回退串流，避免调尺寸后反复重试移窗。

### 0.1.8

以更紧凑的逻辑视口向 Mac 上报，减少虚拟屏预留尺寸，同时保持适配请求的窗口尺寸与宽高比。

### 0.1.7

沿用原 Mac 虚拟屏行为。选窗尚未完成或当前窗口仍在列表时，避免自动切回桌面；待手机尺寸稳定后再上报适配。

### 0.1.6

选中 Mac 窗口时自动按手机尺寸适配。顶栏的 Fit 会显示请求提示；Draw 右侧的 Mute 可只静音手机端串流。

### 0.1.5

保留短时突发中的 HEVC 关键帧和参考帧，把视频直接写入解码缓冲区。默认请求 60 fps，持续积压重连后改为 30 fps。点击「适配」会结束惯性滚动并重发当前尺寸。 [查看对应提交](https://github.com/sunlightcandy/sill-android/commit/0e36cd2f37559d48c7f170dfbdcc5fa6b832a0cf)

### 0.1.4

支持接收并播放 Mac 的 AAC‑ELD 音频。顶栏增加「适配」，按当前屏幕尺寸请求调整 Mac 窗口。 [查看对应提交](https://github.com/sunlightcandy/sill-android/commit/14c5cfc0f2b0948236a810a327a3765d81878f32)

### 0.1.3

丢帧后主动请求关键帧，等待超时会重试。画面短暂变化后静止时请求一次完整画面，帮助恢复停在旧画面的问题。 [查看对应提交](https://github.com/sunlightcandy/sill-android/commit/a04c5c166104c6e0aa737cb27c5f129eb19be386)

### 0.1.2

发布可日常使用的 Fold7 构建，保留低延迟接收和自动重连。视频诊断默认关闭，可从设置手动开启并导出。 [查看对应提交](https://github.com/sunlightcandy/sill-android/commit/1235420fb5af0214ed085d6a61f3fc7705200032)

### 0.1.1

视频接收与解码分开处理。持续积压时自动重连，并降低请求帧率。 [查看对应提交](https://github.com/sunlightcandy/sill-android/commit/453be58c8c2f731003b41b9b9ae27d9e4c10e29a)

### 0.1.0

加入收帧、解码输出、队列溢出和等待关键帧的诊断。 [查看对应提交](https://github.com/sunlightcandy/sill-android/commit/5b292d747df0b0aee29e2526f609051aaf584002)
