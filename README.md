# CCTVfreeBox | 开源电视直播盒子

[![直播状态](https://cctvfreebox-status.pages.dev/api/badge.svg)](https://cctvfreebox-status.pages.dev)

[实时频道状态面板](https://cctvfreebox-status.pages.dev) | [Releases 下载](https://github.com/combodevy/CCTVfreeBox/releases) | [中文](#中文) | [English](#english)

<a href="https://cctvfreebox-status.pages.dev">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://cctvfreebox-status.pages.dev/api/status-card.svg?theme=dark" />
    <source media="(prefers-color-scheme: light)" srcset="https://cctvfreebox-status.pages.dev/api/status-card.svg?theme=light" />
    <img alt="CCTVfreeBox 实时频道状态" src="https://cctvfreebox-status.pages.dev/api/status-card.svg?theme=light" width="100%" />
  </picture>
</a>

---

## 中文

面向 **Android TV / 电视盒子** 的轻量级官方电视直播应用（APK 约 2.9 MB，兼容 Android 6.0+，无需额外系统权限）。

应用直接加载各广电官网的公开直播页面（不爬取、不硬编码第三方盗链源），通过 **WebView 硬件加速全屏渲染 + ExoPlayer 原生硬解双引擎** 自动实现无边框全屏播放、原生换台遮罩和遥控器极速选台。

> **安装与升级说明（固定正式签名）**：自 **`v2.1.0`** 起，CI 构建统一使用永久固定的 Release 签名证书发布 `app-release.apk`。此后所有新版本均可**直接覆盖安装**，保留上次观看频道记录，不再出现签名冲突；仅从 `v2.0.0` 及更早的 Debug 测试版升级至 `v2.1.0` 时需先卸载旧版一次。

---

### 频道列表（共 95 套）

全部频道均经中国大陆直连网络（无代理）免登录实测可播，按「央视 / 卫视 / 地方」三大分类维护在 [ChannelCatalog.java](app/src/main/java/com/example/cctvofficialnavigator/ChannelCatalog.java)：

| 分类 | 数量 | 频道覆盖 | 官方来源 | 播放引擎 | UA 策略 |
|------|------|----------|----------|----------|---------|
| **央视** | 33 套 | CCTV-1/2/4(亚欧美)/5/5+/7/9~17 | `tv.cctv.com` | WebView | 移动 UA |
| | | CCTV-3/8/16(4K)/4K/8K、风云/第一/怀旧剧场（限免）、CGTN 6 套 | `yangshipin.cn` | WebView (CMG WASM MSE) | 桌面 UA |
| | | CCTV-6 电影、中国教育电视台 1 套 (CETV-1) | `yangshipin.cn` | ExoPlayer 原生硬解 | 桌面 UA |
| **卫视** | 28 套 | 北京/东方/江苏/浙江/湖南/广东/深圳/四川/山东/河南/湖北/安徽/辽宁/天津/重庆/黑龙江/吉林/河北/福建东南/江西/云南/贵州/广西/海南/新疆卫视 | `yangshipin.cn` | WebView WASM / ExoPlayer | 桌面 UA |
| | | 山西卫视、大湾区卫视、海峡卫视 | `sxrtv.com` / `gdtv.cn` / `fjtv.net` | ExoPlayer 原生硬解 | 桌面 UA |
| **地方** | 34 套 | 广西新闻/综艺旅游/都市/影视/国际/移动数字 (6 套) | `tv.gxtv.cn` | WebView (DHYPlayer WebGL) | 移动 UA |
| | | 上海第一财经/都市/新纪实/哈哈炫动/魔都眼 (5 套) | `live.kankanews.com` | WebView 满屏视口 | 桌面 UA |
| | | 广东珠江/体育/新闻/民生/影视/4K超高清/少儿/嘉佳卡通/岭南戏曲 (9 套) | `www.gdtv.cn` | ExoPlayer 原生硬解 | 桌面 UA |
| | | 浙江钱江都市/经济生活/教科影视/民生休闲/新闻/少儿/之江纪录 (7 套) | `www.cztv.com` | ExoPlayer 原生硬解 | 桌面 UA |
| | | 福建综合/新闻 (2 套) | `live.fjtv.net` | ExoPlayer 原生硬解 | 桌面 UA |
| | | 河北经济生活/都市/影视剧/少儿科教/农民频道 (5 套) | `www.hebtv.com` | ExoPlayer 原生硬解 | 桌面 UA |

> - 部分频道（如 CCTV-1、福建综合、海峡卫视）在特定影视剧或赛事时段会由官网提示“因版权问题暂时无法观看”，属官方源正常行为；可随时前往 [实时频道状态面板](https://cctvfreebox-status.pages.dev) 核对官方源状态。
> - 央视频 10 个 VIP 付费频道、港澳台锁区/直连不可达台站及无网页直播流的省台未收录。

---

### 遥控器与触屏操作

| 操作 | 遥控器按键 | 触屏手势 |
|------|------------|----------|
| 上一台 / 下一台 | `▲` / `▼`、`频道-` / `频道+`、`PageUp` / `PageDown` | 下滑 / 上滑 |
| 打开频道分类抽屉 | `OK` / `Enter` / `菜单` | 单击屏幕 |
| 抽屉内切换分类（全部/央视/卫视/地方） | `◀` / `▶` | 点击顶部分类标签 |
| 抽屉内选台并播放 | `▲` / `▼`（循环滚动）+ `OK` | 点击频道行 |
| 数字直跳（带频道名实时预览） | `0`–`9`（满 2 位自动跳转，按 `OK` 立即确认） | — |
| 回看上一个频道 | `◀`（抽屉关闭时） | — |
| 刷新当前频道 | `▶`（抽屉关闭时） | 双击屏幕 |
| 关闭抽屉 / 退出应用 | `返回`（主页双按返回防误退） | 点击抽屉外空白处 |

---

### 技术栈与项目结构

- **语言**：纯 Java（零 Kotlin 依赖，兼容旧款电视盒子）
- **Android API**：`minSdk 23`（Android 6.0）/ `targetSdk 34`（Android 14）
- **依赖**：仅引入 `exoplayer-core:2.19.1` 与 `exoplayer-hls:2.19.1`（无 AppCompat / Material 冗余依赖，APK 保持 ~2.9 MB）
- **构建与签名**：Gradle 8.7 + AGP 8.6.1，GitHub Actions 自动使用固定 Release 证书签名构建

```text
CCTVfreeBox/
├── app/src/main/
│   ├── java/com/example/cctvofficialnavigator/
│   │   ├── MainActivity.java          # 核心播放调度、双引擎拦截、TV HUD 与遥控器交互
│   │   ├── ChannelCatalog.java        # 95 套官方频道目录（含分类，与状态探针共享单一数据源）
│   │   └── Channel.java               # 频道数据模型 (name / officialUrl / category)
│   ├── res/
│   │   ├── layout/activity_main.xml   # WebView + 原生加载遮罩 + 分类抽屉 + 数字直跳 OSD + 胶囊提示
│   │   ├── drawable/                  # 半透明毛玻璃 HUD、加载进度条与高亮样式
│   │   └── values/                    # 全屏无 ActionBar 主题
│   └── AndroidManifest.xml            # 横屏、LEANBACK_LAUNCHER、仅申请 INTERNET 权限
├── status-monitor/
│   ├── worker/                        # Cloudflare Pages + KV 实时状态面板、/api/status 与动态 SVG 卡片
│   └── probe/                         # 中国大陆节点定时探针（支持 Linux systemd / 阿里云 FC / 腾讯 CNB）
└── .github/workflows/android-build.yml # CI 自动签名构建 Release APK
```

---

### 核心架构与实现要点

1. **四路混合播放引擎**
   - **ExoPlayer 原生硬解 (`TextureView`)**：在 `shouldInterceptRequest` 中拦截纯净 HTTPS `.m3u8`（CCTV-6、CETV-1、吉林/天津/新疆卫视，以及广东/浙江/福建/河北/山西官方页），透传与桌面 Chrome 一致的 `User-Agent / Referer / Origin` 后切换 ExoPlayer 原生播放，1.5–4 秒首帧出画，彻底绕开 WebView 广告与排版干扰；
   - **WebView CMG WASM MSE**：央视频加密 `_web.m3u8` 频道留在硬件加速 WebView 内通过官方 `cmg.worker.js` 解密播放，并通过 `window.__ysh` 将视频容器无边框全屏分离至 `body` 顶层；
   - **WebView DHYPlayer WebGL**：广西网络台加密流（`source=2`）在 WebView 内全屏拉满 `#dhc-canvas canvas` 渲染；
   - **WebView 原生/视口适配**：`tv.cctv.com` 移动页与上海看看新闻（CDN 校验浏览器环境）在 WebView 内强制重置视口并无边框满屏播放。
2. **原生 TV 换台遮罩与状态桥接**
   - 覆写 `WebChromeClient.getDefaultVideoPoster()` 返回 1×1 透明图，彻底消除 Chromium 默认灰色大三角播放封面；
   - 通过 `CctvBridge.onVideoReady()` 与 ExoPlayer `onRenderedFirstFrame()` 在真正首帧出画后再平滑淡出遮罩，并在后台定时监测空白页、卡顿暂停、持续绿屏帧（Canvas2D 采样）与断网自动重连。
3. **三层防重定向与切台隔离**
   - 桌面端页面加载时覆盖 `X-Requested-With` 并反射清除底层 WebView 包名标识，拦截 `m.yangshipin.cn` 移动跳转；
   - 使用 `loadGeneration / committedGeneration` 与各平台频道标识校验（`pid` / 路径 / `id` / `index`），防止快速切台时旧页面残留 `.m3u8` 串台。
4. **官方域名白名单**
   - 仅允许官方广电与配套 CDN 域名在 WebView 内加载：`cctv.com`、`cntv.cn`、`cctvpics.com`、`yangshipin.cn`、`ysp.cctv.cn`、`smtcdns.net`、`gxtv.cn`、`liangtv.cn`、`kankanews.com`、`kksmg.com`、`statickksmg.com`、`gdtv.cn`、`itouchtv.cn`、`cztv.com`、`fjtv.net`、`hebtv.com`、`hebrts.cn`、`sxrtv.com`、`alicdn.com`、`aliyun.com`。
5. **独立实时状态监控（`status-monitor/`）**
   - 由中国大陆节点每 15 分钟探测全部 95 套频道官方源并上报至 Cloudflare Pages + KV，不依赖 App 内置上报代码，详情见 [status-monitor/README.md](status-monitor/README.md)。

---

### 构建与调试

```powershell
# 本地编译 Debug 包（无正式密钥时自动回退本地 debug 签名）
.\gradlew.bat assembleDebug

# 查看应用与 WebView 日志
adb logcat -s "CCTV-TV" chromium
```

GitHub Actions（[.github/workflows/android-build.yml](.github/workflows/android-build.yml)）在推送至 `master` 时自动使用仓库 Secrets 中的固定证书签名构建 `app-release.apk`，产物保留 30 天。

---

## English

Lightweight open-source **Android TV** live television box app (~2.9 MB APK, Android 6.0+, `INTERNET` permission only).

The app loads official Chinese broadcast web pages directly (no scraping or third-party pirated streams) and combines **hardware-accelerated WebView fullscreen rendering** with **native ExoPlayer HLS playback**, complete with a native TV loading curtain, category channel drawer, and remote-first controls.

> **Consistent Release Signing**: Starting with **`v2.1.0`**, CI builds are signed with a permanent Release keystore (`app-release.apk`). All future updates can be installed directly over `v2.1.0+` without uninstalling or losing your last-watched channel. Upgrading from `v2.0.0` or earlier ephemeral debug builds requires a one-time uninstall.

### Channel Lineup (95 Verified Direct-CN Channels)

All 95 channels are verified playable without login on direct Mainland China networks and organized into three categories in [ChannelCatalog.java](app/src/main/java/com/example/cctvofficialnavigator/ChannelCatalog.java):

| Category | Count | Coverage | Official Portals | Engine |
|----------|-------|----------|------------------|--------|
| **CCTV / CGTN / Edu** | 33 | CCTV-1 to CCTV-17, CCTV-4 (Asia/EU/US), CCTV-5+, CCTV-16(4K), CCTV-4K, CCTV-8K, 3 Limited-Free Theater channels, 6 CGTN channels, CETV-1 | `tv.cctv.com`, `yangshipin.cn` | WebView / CMG WASM MSE / ExoPlayer |
| **Provincial Satellite** | 28 | 25 major provincial satellite channels via Yangshipin (1080P) + Shanxi TV, Greater Bay Area Satellite, Haixia TV | `yangshipin.cn`, `sxrtv.com`, `gdtv.cn`, `fjtv.net` | WebView WASM / ExoPlayer |
| **Local / Regional** | 34 | Guangxi (6), Shanghai Kankanews (5), Guangdong GDTV (9), Zhejiang CZTV (7), Fujian FJTV (2), Hebei HEBTV (5) | `gxtv.cn`, `kankanews.com`, `gdtv.cn`, `cztv.com`, `fjtv.net`, `hebtv.com` | ExoPlayer / WebView / WebGL |

Live channel health is monitored every 15 minutes from a Mainland China node and published to the [Live Status Dashboard](https://cctvfreebox-status.pages.dev) (Cloudflare Pages + KV).

### Remote & Touch Controls

| Action | TV Remote | Touch |
|--------|-----------|-------|
| Prev / Next channel | `DPAD_UP` / `DPAD_DOWN`, `CH-` / `CH+`, `PageUp` / `PageDown` | Swipe down / up |
| Open channel drawer | `OK` / `Enter` / `Menu` | Single tap |
| Switch category (`All / CCTV / Satellite / Local`) | `DPAD_LEFT` / `DPAD_RIGHT` (drawer open) | Tap category pill |
| Direct number jump (with live preview) | `0`–`9` (`OK` to confirm immediately) | — |
| Previous channel recall | `DPAD_LEFT` (drawer closed) | — |
| Reload current channel | `DPAD_RIGHT` (drawer closed) | Double tap |
| Close drawer / Exit app | `BACK` (double-press to exit) | Tap outside drawer |

### Tech Stack & Build

- **Language**: Java (no Kotlin dependency)
- **SDK**: `minSdk 23` / `targetSdk 34`
- **Dependencies**: `exoplayer-core:2.19.1` + `exoplayer-hls:2.19.1` only
- **CI**: GitHub Actions (`.github/workflows/android-build.yml`) builds permanently signed `app-release.apk` on JDK 17 + Gradle 8.7 + Android SDK 34.
