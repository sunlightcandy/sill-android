# Fold7 changelog

English · [简体中文](FOLD7-CHANGELOG.zh-CN.md)

## Android test builds

### 0.1.18

Send only the real panel size. Remove automatic temporary resizes. On Mac build 5, Fit requests one fresh adjustment for the active window even at the same panel size.

### 0.1.17

Try one correction for any confirmed virtual window size mismatch, including large errors and matching aspect ratios. Fit can trigger the adjustment directly without another rotation. Failed moves still require a manual retry.

### 0.1.16

For small aspect ratio errors on the virtual display, try one slightly smaller size and then restore the exact panel request. Leave large differences alone. A failed move still requires manual Fit.

### 0.1.15

Pause automatic window placement after the Mac reports a failed move. Rotation fits the picture locally until you switch windows or retry with Fit. Windows that stay on the virtual display still follow rotation even when their size is constrained.

### 0.1.14

Restore the 0.1.11 window selection, rotation and Fit behavior. Keep the Remote reconnect frame rate fix from 0.1.12.

### 0.1.13

Restore rotation and manual Fit even when the actual window size differs. Suppress automatic repeats of a failed size only after the host reports a failed move and real capture. Keep Remote frame rate recovery.

### 0.1.12

Remote reconnects keep the panel frame rate requested before recovery when the Mac reports an away connection. LAN recovery stays unchanged. When virtual placement falls back to real capture, or the stream confirms a constrained window size, keep displaying the actual frame without retrying on rotation or Fit. Resume panel sizing on source change.

### 0.1.11

Restores the original frame-rate request based on the phone's current screen mode to compare virtual display behavior. Keeps the video queue, decoder and window sizing from 0.1.10.

### 0.1.10

Restores reporting the phone's actual panel dimensions so a staged window fits the Fold7's screen. If staging fails, the host captures the real window at its existing size.

### 0.1.9

Keeps the compact virtual display and follows the iPhone's default sizing. If placement fails, the Mac streams the original window at its existing size to avoid a resize and placement retry loop.

### 0.1.8

Reports a compact logical panel to the Mac so it can reserve a smaller virtual display. The fit still requests the same Mac window size and aspect ratio.

### 0.1.7

Keeps the existing Mac virtual-display behavior. Avoids automatic Desktop requests while a window pick is in flight or the watched window is still listed. Waits for the panel to settle before sending resize updates.

### 0.1.6

Fits the selected Mac window to the phone automatically. The Fit button confirms the request, and Mute beside Draw silences stream audio on the phone.

### 0.1.5

Keeps HEVC keyframes and reference frames through short bursts and writes video directly into decoder input buffers. Requests 60 fps by default and 30 fps after a reconnect caused by sustained backlog. Fit stops scroll momentum and resends the current panel size. [View commit](https://github.com/sunlightcandy/sill-android/commit/0e36cd2f37559d48c7f170dfbdcc5fa6b832a0cf)

### 0.1.4

Plays AAC-ELD audio from the Mac. Adds Fit to the stream toolbar to request resizing the Mac window to the current panel. [View commit](https://github.com/sunlightcandy/sill-android/commit/14c5cfc0f2b0948236a810a327a3765d81878f32)

### 0.1.3

Requests a keyframe after frame loss and retries when it times out. Requests one full picture after a burst goes quiet to help recover a stale view. [View commit](https://github.com/sunlightcandy/sill-android/commit/a04c5c166104c6e0aa737cb27c5f129eb19be386)

### 0.1.2

Makes the Fold7 build ready for daily use while retaining low-latency receiving and automatic reconnect. Video diagnostics start off and can be enabled and exported from settings. [View commit](https://github.com/sunlightcandy/sill-android/commit/1235420fb5af0214ed085d6a61f3fc7705200032)

### 0.1.1

Separates video receiving from decoding. Reconnects and lowers the requested frame rate when video builds up. [View commit](https://github.com/sunlightcandy/sill-android/commit/453be58c8c2f731003b41b9b9ae27d9e4c10e29a)

### 0.1.0

Adds diagnostics for received frames, decoder output, queue overflow, and keyframe waits. [View commit](https://github.com/sunlightcandy/sill-android/commit/5b292d747df0b0aee29e2526f609051aaf584002)
