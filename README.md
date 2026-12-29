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

面向 **Android TV / 电视盒子 / 手机平板** 的轻量级官方电视直播应用（APK 约 2.3 MB，兼容 Android 6.0+，仅申请 `INTERNET` 权限）。

应用直接加载各广电官网的公开直播页面（不爬取、不硬编码第三方盗链源），通过 **WebView 硬件加速全屏渲染 + ExoPlayer 原生硬解双引擎** 自动实现无边框全屏播放、极速防抖换台、常用频道收藏、画面比例切换与断流自动重连。

> **安装与升级说明（固定正式签名）**：自 **`v2.1.0`** 起，CI 构建统一使用永久固定的 Release 签名证书发布。所有 **`v2.1.0` 及以上版本**均可直接覆盖安装，保留上次观看频道与收藏列表，不再出现签名冲突；仅从 `v2.0.0` 及更早的 Debug 测试版升级时需先卸载旧版一次。

---

### 频道列表（共 96 套）

全部频道均经中国大陆直连网络（无代理）免登录实测可播，按「央视 / 卫视 / 地方」三大分类维护在 [ChannelCatalog.java](app/src/main/java/com/example/cctvofficialnavigator/ChannelCatalog.java)：

| 分类 | 数量 | 频道覆盖 | 官方来源 | 播放引擎 | UA 策略 |
|------|------|----------|----------|----------|---------|
| **央视** | 33 套 | CCTV-1 / CCTV-5 / CCTV-5+（主源央视频 1080P，含央视网备用源） | `yangshipin.cn` / `tv.cctv.com` | WebView (CMG WASM MSE) / WebView | 双源自动切 |
| | | CCTV-2/4(亚)/7/9~17（主源央视网，含央视频 1080P 备用源）、CCTV-4(欧/美) | `tv.cctv.com` / `yangshipin.cn` | WebView / CMG WASM MSE | 双源自动切 |
| | | CCTV-3/8/16(4K)/4K/8K、风云/第一/怀旧剧场（限免）、CGTN 6 套 | `yangshipin.cn` | WebView (CMG WASM MSE) | 桌面 UA |
| | | CCTV-6 电影、中国教育电视台 1 套 (CETV-1) | `yangshipin.cn` | ExoPlayer 原生硬解 | 桌面 UA |
| **卫视** | 29 套 | 北京/东方/江苏/浙江/湖南/广东/深圳/四川/山东/河南/湖北/安徽/辽宁/天津/重庆/黑龙江/吉林/河北/福建东南/江西/云南/贵州/广西/海南/新疆卫视 | `yangshipin.cn` | WebView WASM / ExoPlayer | 桌面 UA |
| | | 大湾区卫视、大湾区卫视（海外版）、山西卫视、海峡卫视 | `gdtv.cn` / `sxrtv.com` / `fjtv.net` | ExoPlayer 原生硬解 | 桌面 UA |
| **地方** | 34 套 | 广西新闻/综艺旅游/都市/影视/国际/移动数字 (6 套) | `tv.gxtv.cn` | WebView (DHYPlayer WebGL) | 移动 UA |
| | | 上海第一财经/都市/新纪实/哈哈炫动/魔都眼 (5 套) | `live.kankanews.com` | WebView 满屏视口 | 桌面 UA |
| | | 广东珠江/体育/新闻/民生/影视/4K超高清/少儿/嘉佳卡通/岭南戏曲 (9 套) | `www.gdtv.cn` | ExoPlayer 原生硬解 | 桌面 UA |
| | | 浙江钱江都市/经济生活/教科影视/民生休闲/新闻/少儿/之江纪录 (7 套) | `www.cztv.com` | ExoPlayer 原生硬解 | 桌面 UA |
| | | 福建综合/新闻 (2 套) | `live.fjtv.net` | ExoPlayer 原生硬解 | 桌面 UA |
| | | 河北经济生活/都市/文旅体育/少儿科教/三农频道 (5 套) | `www.hebtv.com` | ExoPlayer 原生硬解 | 桌面 UA |

> - 15 套核心央视频道内置「央视频 1080P / 央视网」双官方线路：CCTV-1 / CCTV-5 / CCTV-5+ 默认走央视频 1080P 主源以规避影视剧与赛事版权时段限制；任一线路遇官方版权提示或超时断流时，应用可在 1–2 秒内自动切换另一官方源，亦可在快捷栏手动切线路。
> - 少数单源频道（如福建综合、海峡卫视）在特定版权时段可能由官网提示“暂时无法观看”，可前往 [实时频道状态面板](https://cctvfreebox-status.pages.dev) 核对官方源状态。
> - 央视频 10 个 VIP 付费频道、港澳台锁区/直连不可达台站及无网页直播流的省台未收录。

---

### 遥控器与触屏操作

| 操作 | 遥控器按键 | 触屏手势 |
|------|------------|----------|
| 上一台 / 下一台（零黑屏防抖预览） | `▲` / `▼`（可在快捷栏反转方向）、`CH±`、`PgUp/Dn`（预览中按 `OK` 立即切、`返回` 取消） | 全屏下滑 / 上滑 |
| 打开频道列表（含收藏与地方分省） | 短按 `OK` / `Enter` | 点击屏幕左侧 1/3 |
| 呼出底部快捷栏（刷新/切线路/收藏/画幅/换台方向） | `▶` 右键 / 长按 `OK` / `菜单`（默认高亮「刷新」，按 `▶`+`OK` 极速刷新） | 点击屏幕中右侧 2/3 |
| 抽屉内切换分类（收藏/全部/央视/卫视/地方） | `◀` / `▶` | 点击顶部分类标签或两侧箭头 |
| 抽屉内快翻 / 选台播放 | `▲` / `▼`（支持长按连滚锁视野）、`CH±` / `PgUp/Dn` 翻页 + `OK` | 滑动并点击频道行 |
| 收藏 / 取消收藏频道 | 抽屉中按 `菜单` 或长按 `OK`；或按 `收藏` 键 | 点击频道右侧 `☆ / ★` 或快捷栏收藏 |
| 切换画面比例 / 上下键方向 | 快捷控制栏中选择「比例」或「按键 ▲减▼加」 | 点击快捷栏对应按钮 |
| 数字直跳（带频道名实时预览） | `0`–`9`（含小键盘，按 `OK` 立即跳转、`退格` 删位、`返回` 取消） | — |
| 查看当前频道信息 / 暂停恢复 | `信息 (INFO)` / `播放暂停` | 点击中右侧呼出信息胶囊 |
| 回看上一个频道 / 一键刷新 | `◀` 回看上台 / `▶`+`OK` 或 `F5` 刷新 | 快捷栏按钮 / 双击屏幕刷新 |
| 关闭浮层 / 退出应用 | `返回`（主页双按返回防误退） | 点击空白处关闭浮层 |

---

### 技术栈与项目结构

- **语言**：纯 Java（零 Kotlin 依赖，兼容旧款电视盒子）
- **Android API**：`minSdk 23`（Android 6.0）/ `targetSdk 34`（Android 14）
- **依赖**：仅引入 `exoplayer-core:2.19.1` 与 `exoplayer-hls:2.19.1`（无 AppCompat / Material 冗余依赖，APK 保持 ~2.3 MB）
- **构建与签名**：Gradle 8.7 + AGP 8.6.1，GitHub Actions 自动使用固定 Release 证书签名构建

```text
CCTVfreeBox/
├── app/src/main/
│   ├── java/com/example/cctvofficialnavigator/
│   │   ├── MainActivity.java          # 双引擎播放、断流自愈、防抖换台、收藏与双端交互
│   │   ├── ChannelCatalog.java        # 96 套官方频道目录（含分类与地方分省，与状态探针共享数据源）
│   │   └── Channel.java               # 频道数据模型 (name / officialUrl / category / group)
│   ├── res/
│   │   ├── layout/activity_main.xml   # WebView + 加载遮罩与恢复按钮 + 快捷控制栏 + 分类抽屉 + OSD
│   │   ├── drawable/                  # 半透明 HUD、按钮聚焦态、进度条样式与 Android TV Banner
│   │   ├── mipmap-xxhdpi/             # 全版本兼容应用图标
│   │   └── values/                    # 全屏无 ActionBar 主题
│   └── AndroidManifest.xml            # 横屏、应用图标/TV Banner、LEANBACK_LAUNCHER、仅申请 INTERNET 权限
├── status-monitor/
│   ├── worker/                        # Cloudflare Pages + KV 实时状态面板、/api/status 与动态 SVG 卡片
│   └── probe/                         # 中国大陆节点定时探针（真实官方 API 与 HLS 流巡检）
└── .github/workflows/android-build.yml # CI 自动签名构建 Release APK
```

---

### 核心架构与实现要点

1. **四路混合播放引擎与全生命周期自愈**
   - **ExoPlayer 原生硬解 (`TextureView`)**：在 `shouldInterceptRequest` 中拦截纯净 HTTPS `.m3u8`（CCTV-6、CETV-1、吉林/天津/新疆卫视，以及广东/浙江/福建/河北/山西官方页），透传桌面 Chrome 请求头切换 ExoPlayer 原生播放；内置全生命周期断流自愈（Token 过期报错、`STATE_ENDED`、持续缓冲超 16 秒自动退避重连，后台返回自动追齐最新直播点）与 `TextureView.setTransform(Matrix)` 无闪烁三档画幅切换；
   - **WebView CMG WASM MSE**：央视频加密 `_web.m3u8` 频道留在硬件加速 WebView 内通过官方 `cmg.worker.js` 解密播放，优先直接有声起播并持续防网页二次静音；
   - **WebView DHYPlayer WebGL**：广西网络台加密流（`source=2`）在 WebView 内全屏拉满 `#dhc-canvas canvas` 渲染，切台时主动释放 WebGL 上下文降低老盒子内存占用；
   - **WebView 原生/视口适配**：`tv.cctv.com` 移动页与上海看看新闻（CDN 校验浏览器环境）在 WebView 内强制重置视口并无边框满屏播放。
2. **原生 TV 换台遮罩与交互恢复**
   - 覆写 `WebChromeClient.getDefaultVideoPoster()` 返回 1×1 透明图，消除默认灰三角封面；
   - 通过 `CctvBridge.onVideoReady()` 与 ExoPlayer `onRenderedFirstFrame()` 在真正首帧出画后再平滑淡出遮罩；仅在起播前执行绿屏采样检测，超时或断网时提供可点击/遥控器可聚焦的「刷新重试 / 回看上台 / 切换下一台」按钮。
3. **三层防重定向与切台隔离**
   - 桌面端页面加载时覆盖 `X-Requested-With` 并反射清除底层 WebView 包名标识，拦截 `m.yangshipin.cn` 移动跳转；
   - 使用 `loadGeneration / committedGeneration` 与各平台频道标识校验（`pid` / 路径 / `id` / `index`），防止快速切台时旧页面残留 `.m3u8` 串台；`shouldOverrideUrlLoading` 仅允许官方广电页面域名顶层跳转。
4. **独立实时状态监控（`status-monitor/`）**
   - 由中国大陆节点每 15 分钟探测全部 96 套频道官方源并上报至 Cloudflare Pages + KV，不依赖 App 内置上报代码，详情见 [status-monitor/README.md](status-monitor/README.md)。

---

### 构建与调试

```powershell
# 本地编译 Debug 包（无正式密钥时自动回退本地 debug 签名）
.\gradlew.bat assembleDebug

# 查看应用与 WebView 日志
adb logcat -s "CCTV-TV" chromium
```

GitHub Actions（[.github/workflows/android-build.yml](.github/workflows/android-build.yml)）在推送至 `master` 或手动触发 `workflow_dispatch` 时自动使用仓库 Secrets 中的固定证书签名构建 `app-release.apk`，产物保留 30 天。

---

## English

Lightweight open-source **Android TV & Mobile** live television app (~2.3 MB APK, Android 6.0+, `INTERNET` permission only).

The app loads official Chinese broadcast web pages directly (no scraping or third-party pirated streams) and combines **hardware-accelerated WebView fullscreen rendering** with **native ExoPlayer HLS playback**, featuring debounced channel zapping, favorites, 3-mode aspect ratio switching, touch quick controls, and full-lifecycle stream self-healing.

> **Consistent Release Signing**: Starting with **`v2.1.0`**, CI builds are signed with a permanent Release keystore (`app-release.apk`). All future updates install seamlessly over `v2.1.0+` without uninstalling or losing your last-watched channel and favorites.

### Channel Lineup (96 Verified Direct-CN Channels)

All 96 channels are verified playable without login on direct Mainland China networks and organized into three categories in [ChannelCatalog.java](app/src/main/java/com/example/cctvofficialnavigator/ChannelCatalog.java):

| Category | Count | Coverage | Official Portals | Engine |
|----------|-------|----------|------------------|--------|
| **CCTV / CGTN / Edu** | 33 | CCTV-1 / 5 / 5+ (Yangshipin 1080P primary + CCTV.com backup), CCTV-2 / 4(Asia) / 7 / 9–17 (CCTV.com primary + Yangshipin 1080P backup), CCTV-3/4(EU/US)/6/8/16(4K)/4K/8K, 3 Limited-Free Theater channels, 6 CGTN channels, CETV-1 | `yangshipin.cn`, `tv.cctv.com` | Dual-source failover + WebView / WASM / ExoPlayer |
| **Provincial Satellite** | 29 | 25 major provincial satellite channels via Yangshipin (1080P) + Greater Bay Area Satellite (Domestic & Overseas), Shanxi TV, Haixia TV | `yangshipin.cn`, `gdtv.cn`, `sxrtv.com`, `fjtv.net` | WebView WASM / ExoPlayer |
| **Local / Regional** | 34 | Guangxi (6), Shanghai Kankanews (5), Guangdong GDTV (9), Zhejiang CZTV (7), Fujian FJTV (2), Hebei HEBTV (5) | `gxtv.cn`, `kankanews.com`, `gdtv.cn`, `cztv.com`, `fjtv.net`, `hebtv.com` | ExoPlayer / WebView / WebGL |

Live channel health is monitored every 15 minutes from a Mainland China node and published to the [Live Status Dashboard](https://cctvfreebox-status.pages.dev) (Cloudflare Pages + KV).

### Remote & Touch Controls

| Action | TV Remote | Touch |
|--------|-----------|-------|
| Prev / Next channel (zero-blackout preview zap) | `DPAD_UP` / `DPAD_DOWN` (reversible), `CH±`, `PgUp/Dn` (`OK` confirm / `BACK` cancel) | Swipe down / up |
| Open channel drawer (Favorites + Categories) | Short-press `OK` / `Enter` | Tap left 1/3 of screen |
| Quick control bar (Reload / Switch Source / Fav / Aspect / Key Dir) | `DPAD_RIGHT` / Long-press `OK` / `MENU` (`Reload` focused first) | Tap center/right 2/3 |
| Switch category (`Favorites / All / CCTV / Satellite / Local`) | `DPAD_LEFT` / `DPAD_RIGHT` (drawer open) | Tap category tab or arrows |
| Favorite / Unfavorite channel | `MENU` or long-press `OK` in drawer / `BOOKMARK` | Tap `☆ / ★` or quick bar |
| Direct number jump (live preview + backspace) | `0`–`9`, numpad, `DEL` backspace, `OK` confirm | — |
| Previous channel recall / Reload | `DPAD_LEFT` recall / `DPAD_RIGHT`+`OK` or `F5` reload | Quick bar / Double tap |
| Close overlay / Exit app | `BACK` (double-press to exit) | Tap outside overlay |

### Tech Stack & Build

- **Language**: Java (no Kotlin dependency)
- **SDK**: `minSdk 23` / `targetSdk 34`
- **Dependencies**: `exoplayer-core:2.19.1` + `exoplayer-hls:2.19.1` only
- **CI**: GitHub Actions (`.github/workflows/android-build.yml`) builds permanently signed `app-release.apk` on JDK 17 + Gradle 8.7 + Android SDK 34.
