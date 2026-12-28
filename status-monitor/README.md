# CCTVfreeBox 实时频道状态监控面板（零自建服务器方案）

本目录包含一套**完全独立于 Android App、零自建服务器、真实中国大陆 IP 探测**的频道实时状态监控系统：

- **展示与存储层 (`worker/`)**：单个 **Cloudflare Worker + KV + Static Assets** 托管实时状态页、`/api/status`、`/api/ingest`、`/api/feedback` 和动态 SVG 徽章 `/api/badge.svg`（每 15 分钟上报一次仅耗 96 次 KV 写入/天，不到免费额度 10%）。
- **国内探测层 (`probe/`)**：直接解析仓库内的 `ChannelCatalog.java`（95 套频道单一数据源），支持两种免费国内算力运行方式：
  - **腾讯 CNB (`cnb.cool`) 定时流水线**（推荐，国内机房带 Chromium 容器，可跑 `--mode=browser` 全链路真实流媒体实测）；
  - **阿里云函数计算 FC / 腾讯云 SCF 免费额度**（杭州/上海/广州节点，Node.js 20 零依赖运行 `--mode=fast`，~5 秒测完 95 套）。

> 探针内置**大陆出口 IP 校验**，如果误在海外节点（如 GitHub Actions 美国机房）运行，会自动拒绝上报，彻底杜绝广电锁区导致的假红灯。

---

## 一、5 分钟部署 Cloudflare 状态面板

在 `status-monitor/worker` 目录下执行：

```bash
cd status-monitor/worker

# 1. 登录 Cloudflare（如尚未登录）
wrangler login

# 2. 创建免费 KV 命名空间，将返回的 id 填入 wrangler.jsonc 的 STATUS_KV.id
wrangler kv namespace create STATUS_KV

# 3. 生成并写入探针上报密钥（不要写进代码！）
wrangler secret put INGEST_TOKEN

# 4. 一键部署（同时上线状态网页 + API + 动态徽章）
wrangler deploy
```

部署完成后，在 Cloudflare 后台给这个 Worker 绑定你的自定义域名（如 `status.你的域名`），国内直连访问速度极快。

---

## 二、配置中国大陆免费定时探针（二选一）

### 方式 A：腾讯 CNB (`cnb.cool`) 国内免费 CI（支持真浏览器流探测）
1. 将本仓库同步/镜像到 `cnb.cool`；
2. 将 `status-monitor/probe/cnb.yml` 复制为仓库根目录 `.cnb.yml`；
3. 在 CNB 密钥仓库填入 `INGEST_URL`（如 `https://status.你的域名`）和 `INGEST_TOKEN`；
4. CNB 每 15 分钟在中国大陆机房自动启动容器实测全部频道并上报。

### 方式 B：阿里云函数计算 FC（杭州/上海节点免费额度）
1. 在阿里云 FC 新建事件函数（运行时选 **Node.js 20**，内存 256MB 即可）；
2. 上传 `status-monitor/probe/` 与 `ChannelCatalog.java`，入口函数填 `fc-handler.handler`；
3. 配置环境变量 `INGEST_URL`、`INGEST_TOKEN`、`PROBE_MODE=fast`；
4. 添加一个定时触发器（Cron：`0 */15 * * * *`）。

---

## 三、本地国内网络一键试跑

```bash
# 快速巡检（约 5 秒，纯 Node.js 零依赖，自动绕过代理）
node status-monitor/probe/probe.mjs --mode=fast --out=status-monitor/worker/public/snapshot.json

# 深度巡检（拉起本机无头 Chrome 实测省台流与分辨率，约 60 秒）
node status-monitor/probe/probe.mjs --mode=browser --out=status-monitor/worker/public/snapshot.json
```

在 README 中嵌入实时状态徽章：

```markdown
[![直播状态](https://你的状态面板域名/api/badge.svg)](https://你的状态面板域名)
```
