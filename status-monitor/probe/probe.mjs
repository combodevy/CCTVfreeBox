import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { spawn } from "node:child_process";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
function resolveDefaultCatalogPath() {
  if (process.env.CATALOG_PATH && fs.existsSync(process.env.CATALOG_PATH)) {
    return process.env.CATALOG_PATH;
  }
  const localCopy = path.resolve(__dirname, "ChannelCatalog.java");
  if (fs.existsSync(localCopy)) return localCopy;
  return path.resolve(
    __dirname,
    "../../app/src/main/java/com/example/cctvofficialnavigator/ChannelCatalog.java"
  );
}
const DEFAULT_CATALOG_PATH = resolveDefaultCatalogPath();

// Always strip proxy environment variables so probes test direct China network.
for (const k of ["HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy"]) {
  delete process.env[k];
}

const UA_DESKTOP =
  "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

function parseArgs(argv) {
  const args = {
    mode: "fast",
    out: "",
    catalog: DEFAULT_CATALOG_PATH,
    allowOverseas: false,
    ingestUrl: process.env.INGEST_URL || "",
    ingestToken: process.env.INGEST_TOKEN || "",
  };
  for (const a of argv.slice(2)) {
    if (a.startsWith("--mode=")) args.mode = a.slice(7);
    else if (a.startsWith("--out=")) args.out = a.slice(6);
    else if (a.startsWith("--catalog=")) args.catalog = a.slice(10);
    else if (a === "--allow-overseas") args.allowOverseas = true;
    else if (a.startsWith("--ingest-url=")) args.ingestUrl = a.slice(13);
  }
  return args;
}

function extractChannelNumber(name) {
  const idx = name.indexOf("CCTV-");
  if (idx < 0) return 999;
  const rest = name.slice(idx + 5);
  const m = rest.match(/^(\d+)(K|k)?/);
  if (!m || m[2]) return 999;
  return Number(m[1]);
}

export function loadChannelsFromCatalog(catalogPath = DEFAULT_CATALOG_PATH) {
  const src = fs.readFileSync(catalogPath, "utf8");
  const catMap = { "Channel.CAT_CCTV": "央视", "Channel.CAT_WEISHI": "卫视", "Channel.CAT_LOCAL": "地方" };
  const raw = [];
  // Matches both 3-arg and 4-arg Channel constructors: new Channel(name, url, cat[, group])
  const re = /new\s+Channel\(\s*"([^"]+)"\s*,\s*"([^"]+)"\s*,\s*(Channel\.CAT_[A-Z]+|"[^"]+")(?:\s*,\s*"[^"]*")?\s*\)/g;
  let m;
  while ((m = re.exec(src)) !== null) {
    const category = catMap[m[3]] || m[3].replace(/^"|"$/g, "");
    raw.push({ name: m[1], url: m[2], category });
  }
  // Match MainActivity.buildSortedChannelList() order exactly
  const cctv = [];
  const other = [];
  for (const ch of raw) {
    if (extractChannelNumber(ch.name) === 999) other.push(ch);
    else cctv.push(ch);
  }
  cctv.sort((a, b) => extractChannelNumber(a.name) - extractChannelNumber(b.name));
  return [...cctv, ...other].map((ch, idx) => ({
    num: idx + 1,
    ...ch,
    ...classifyPlatform(ch.url),
  }));
}

function classifyPlatform(url) {
  const lc = url.toLowerCase();
  if (lc.includes("tv.cctv.com")) return { platform: "央视网", engine: "WebView" };
  if (lc.includes("yangshipin.cn")) return { platform: "央视频", engine: "WASM / ExoPlayer" };
  if (lc.includes("gxtv.cn")) return { platform: "广西网络台", engine: "WebGL" };
  if (lc.includes("kankanews.com")) return { platform: "上海看看新闻", engine: "WebView" };
  if (lc.includes("gdtv.cn")) return { platform: "广东荔枝网", engine: "ExoPlayer" };
  if (lc.includes("cztv.com")) return { platform: "浙江新蓝网", engine: "ExoPlayer" };
  if (lc.includes("fjtv.net")) return { platform: "福建海博TV", engine: "ExoPlayer" };
  if (lc.includes("hebtv.com") || lc.includes("hebrts.cn")) return { platform: "河北网络台", engine: "ExoPlayer" };
  if (lc.includes("sxrtv.com")) return { platform: "山西黄河台", engine: "ExoPlayer" };
  return { platform: "官方台", engine: "WebView" };
}

async function timedFetch(url, { timeoutMs = 8000, headers = {}, method = "GET" } = {}) {
  const start = Date.now();
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      method,
      redirect: "follow",
      signal: ctrl.signal,
      headers: { "user-agent": UA_DESKTOP, ...headers },
    });
    const latencyMs = Date.now() - start;
    return { ok: true, status: res.status, latencyMs, res };
  } catch (err) {
    return {
      ok: false,
      status: 0,
      latencyMs: Date.now() - start,
      error: err.name === "AbortError" ? "超时" : String(err.message || err),
    };
  } finally {
    clearTimeout(timer);
  }
}

async function detectProbeRegion() {
  const r = await timedFetch("https://myip.ipip.net", { timeoutMs: 6000 });
  if (!r.ok || r.status !== 200) return { region: "中国大陆节点(IP查询超时)", isChina: true };
  const txt = (await r.res.text()).trim();
  const m = txt.match(/来自于：([^\r\n]+)/);
  const region = m ? m[1].replace(/\s+/g, " ").trim() : txt.slice(0, 48);
  const isChina =
    region.includes("中国") &&
    !region.includes("香港") &&
    !region.includes("澳门") &&
    !region.includes("台湾");
  return { region, isChina };
}

// Lightweight protobuf decoder for Yangshipin PG00000004
function decodeVarint(buf, pos) {
  let res = 0;
  let shift = 0;
  while (pos < buf.length) {
    const b = buf[pos++];
    res += (b & 0x7f) * Math.pow(2, shift);
    if ((b & 0x80) === 0) return [res, pos];
    shift += 7;
  }
  throw new Error("EOF");
}

function parsePb(buf) {
  let pos = 0;
  const out = [];
  while (pos < buf.length) {
    const [tag, p1] = decodeVarint(buf, pos);
    pos = p1;
    const fn = Math.floor(tag / 8);
    const wt = tag & 7;
    if (wt === 0) {
      const [v, p2] = decodeVarint(buf, pos);
      pos = p2;
      out.push([fn, "v", v]);
    } else if (wt === 2) {
      const [ln, p2] = decodeVarint(buf, pos);
      pos = p2;
      if (pos + ln > buf.length) throw new Error("OOB");
      out.push([fn, "b", buf.subarray(pos, pos + ln)]);
      pos += ln;
    } else if (wt === 1) {
      pos += 8;
    } else if (wt === 5) {
      pos += 4;
    } else {
      throw new Error("WT");
    }
  }
  return out;
}

function decodeUtf8Printable(buf) {
  const s = Buffer.from(buf).toString("utf8");
  if (s.includes("\uFFFD")) return null;
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i);
    if (c < 32 && c !== 9 && c !== 10 && c !== 13) return null;
  }
  return s;
}

async function fetchYangshipinCatalog() {
  const map = new Map();
  const r = await timedFetch("https://capi.yangshipin.cn/api/oms/pc/page/PG00000004", {
    headers: { referer: "https://www.yangshipin.cn/" },
  });
  if (!r.ok || r.status !== 200)
    return { ok: false, latencyMs: r.latencyMs, map, error: r.error || `HTTP ${r.status}` };
  const raw = new Uint8Array(await r.res.arrayBuffer());
  function walk(buf) {
    let fs;
    try {
      fs = parsePb(buf);
    } catch {
      return;
    }
    const strs = {};
    for (const [fn, wt, val] of fs) {
      if (wt === "b") {
        const s = decodeUtf8Printable(val);
        if (s !== null) (strs[fn] ||= []).push(s);
      }
    }
    if (strs[1]?.includes("tv-channel-list")) {
      const pid = strs[4]?.[0];
      if (pid) {
        map.set(pid, {
          name: strs[2]?.[0] || "",
          vip: strs[19]?.[0] || "no",
          cat: strs[11]?.[0] || "",
        });
      }
      return;
    }
    for (const [, wt, val] of fs) {
      if (wt === "b" && val.length > 2) walk(val);
    }
  }
  walk(raw);
  return { ok: map.size > 0, latencyMs: r.latencyMs, map };
}

async function fetchGxtvCatalog() {
  const map = new Map();
  const r = await timedFetch("https://api2019.gxtv.cn/memberApi/channel/channelList", {
    headers: { referer: "https://tv.gxtv.cn/" },
  });
  if (!r.ok || r.status !== 200)
    return { ok: false, latencyMs: r.latencyMs, map, error: r.error || `HTTP ${r.status}` };
  const j = await r.res.json();
  for (const row of j?.data?.rows || []) {
    if (row.id) map.set(row.id, row);
  }
  return { ok: map.size > 0, latencyMs: r.latencyMs, map };
}

async function fetchCztvCatalog() {
  const map = new Map();
  const r = await timedFetch("https://p.cztv.com/api/paas/channel/tv", {
    headers: { referer: "https://www.cztv.com/liveTV" },
  });
  if (!r.ok || r.status !== 200)
    return { ok: false, latencyMs: r.latencyMs, map, error: r.error || `HTTP ${r.status}` };
  const j = await r.res.json();
  for (const item of j?.content?.list || []) {
    if (item.station_code) map.set(String(item.station_code), item);
  }
  return { ok: map.size > 0, latencyMs: r.latencyMs, map };
}

async function fetchHebtvCatalog() {
  const r = await timedFetch(
    "https://api.cmc.hebrts.cn/cmsback/api/com/article/getArticleList?catalogId=32557&siteId=1",
    { headers: { referer: "https://www.hebtv.com/" } }
  );
  if (!r.ok || r.status !== 200)
    return { ok: false, latencyMs: r.latencyMs, list: [], error: r.error || `HTTP ${r.status}` };
  try {
    const j = await r.res.json();
    const list = Array.isArray(j?.returnData?.news) ? j.returnData.news : [];
    return { ok: j?.returnCode === "0000" && list.length > 0, latencyMs: r.latencyMs, list };
  } catch {
    return { ok: false, latencyMs: r.latencyMs, list: [], error: "JSON解析异常" };
  }
}

async function probeCctvChannel(ch) {
  const slugMatch = ch.url.match(/\/live\/([^/]+)/i);
  const slug = slugMatch ? slugMatch[1] : "";
  const apiUrl = `https://vdn.live.cntv.cn/api2/liveHtml5.do?channel=pa://cctv_p2p_hd${slug}&client=html5`;
  const r = await timedFetch(apiUrl, { headers: { referer: "https://tv.cctv.com/" } });
  if (!r.ok || r.status !== 200) {
    return { status: "down", latencyMs: r.latencyMs, detail: r.error || `VDN HTTP ${r.status}` };
  }
  const txt = await r.res.text();
  const jm = txt.match(/html5VideoData\s*=\s*'([\s\S]*?)';/);
  if (!jm) {
    return { status: "degraded", latencyMs: r.latencyMs, detail: "VDN 响应格式异常" };
  }
  try {
    const info = JSON.parse(jm[1]);
    if (info.ack !== "yes") {
      return { status: "down", latencyMs: r.latencyMs, detail: `官方拒绝(${info.ack || "no"})` };
    }
    if (String(info.play) === "0" || info.tip_msg) {
      return { status: "degraded", latencyMs: r.latencyMs, detail: info.tip_msg || "官方时段版权限制" };
    }
    return { status: "ok", latencyMs: r.latencyMs, detail: "官方 VDN 信号正常" };
  } catch {
    return { status: "degraded", latencyMs: r.latencyMs, detail: "VDN JSON 解析异常" };
  }
}

async function probeYangshipinChannel(ch, yspCatalog, yspHomeOk) {
  const pid = new URL(ch.url).searchParams.get("pid") || "";
  if (!yspCatalog.ok) {
    return { status: "down", latencyMs: yspCatalog.latencyMs, detail: `央视频目录异常(${yspCatalog.error})` };
  }
  const entry = yspCatalog.map.get(pid);
  if (!entry) {
    return { status: "down", latencyMs: yspCatalog.latencyMs, detail: `PID ${pid} 已从央视频下架或变更` };
  }
  if (entry.vip && entry.vip !== "no") {
    return { status: "down", latencyMs: yspCatalog.latencyMs, detail: "已转为央视频 VIP 付费频道" };
  }
  if (!yspHomeOk) {
    return { status: "degraded", latencyMs: yspCatalog.latencyMs, detail: "目录正常但直播主页响应异常" };
  }
  return { status: "ok", latencyMs: yspCatalog.latencyMs, detail: "官方目录有效 免登录 1080P" };
}

async function probeGxtvChannel(ch, gxtvCatalog) {
  const m = ch.url.match(/channelivePlay_([a-f0-9]+)\.html/i);
  const id = m ? m[1] : "";
  const row = gxtvCatalog.map.get(id);
  if (!row) return { status: "down", latencyMs: gxtvCatalog.latencyMs, detail: "广西台频道 ID 不存在" };
  if (!row.encodeM3u8) return { status: "down", latencyMs: gxtvCatalog.latencyMs, detail: "缺少加密流地址" };
  const r = await timedFetch(row.encodeM3u8, { headers: { referer: "https://tv.gxtv.cn/" } });
  if (!r.ok || r.status !== 200) {
    return { status: "down", latencyMs: r.latencyMs, detail: `流地址 HTTP ${r.status || r.error}` };
  }
  const body = await r.res.text();
  if (!body.includes("#EXTM3U")) {
    return { status: "degraded", latencyMs: r.latencyMs, detail: "返回内容非标准 HLS" };
  }
  return { status: "ok", latencyMs: r.latencyMs, detail: "HLS 流 200 正常" };
}

async function probeCztvChannel(ch, cztvCatalog) {
  const m = ch.url.match(/\/liveTV\/(\d+)/);
  const code = m ? m[1] : "";
  const item = cztvCatalog.map.get(code);
  if (!item) return { status: "down", latencyMs: cztvCatalog.latencyMs, detail: `频道代码 ${code} 已下线` };
  const r = await timedFetch(ch.url, { headers: { referer: "https://www.cztv.com/" } });
  if (!r.ok || r.status !== 200) {
    return { status: "down", latencyMs: r.latencyMs, detail: `页面 HTTP ${r.status || r.error}` };
  }
  const prog = item.station_playing ? `在播：${item.station_playing.slice(0, 22)}` : "官方页面正常";
  return { status: "ok", latencyMs: r.latencyMs, detail: prog };
}

async function probeFjtvChannel(ch) {
  const pageRes = await timedFetch(ch.url, { headers: { referer: "https://live.fjtv.net/" } });
  if (!pageRes.ok || pageRes.status !== 200) {
    return { status: "down", latencyMs: pageRes.latencyMs, detail: pageRes.error || `页面 HTTP ${pageRes.status}` };
  }
  const html = await pageRes.res.text();
  const chId = html.match(/id=["']m2o_player["'][^>]*>([^<]+)</i)?.[1]?.trim();
  if (!chId) {
    return { status: "degraded", latencyMs: pageRes.latencyMs, detail: "未解析到福建台频道ID" };
  }
  const infoRes = await timedFetch(
    `https://live.fjtv.net/m2o/channel/channel_info.php?channel_id=${encodeURIComponent(chId)}`,
    { headers: { referer: ch.url } }
  );
  if (!infoRes.ok || infoRes.status !== 200) {
    return { status: "down", latencyMs: infoRes.latencyMs, detail: `接口 HTTP ${infoRes.status || infoRes.error}` };
  }
  try {
    const arr = await infoRes.res.json();
    const info = Array.isArray(arr) ? arr[0] : null;
    if (!info || !info.m3u8) {
      return { status: "down", latencyMs: infoRes.latencyMs, detail: "官方未返回直播流地址" };
    }
    if (String(info.is_control) === "1") {
      return { status: "degraded", latencyMs: infoRes.latencyMs, detail: "官方时段版权限制" };
    }
    const m3u8Url = String(info.m3u8).replace(/^http:\/\//i, "https://");
    const streamRes = await timedFetch(m3u8Url, { headers: { referer: "https://live.fjtv.net/" } });
    if (!streamRes.ok || streamRes.status !== 200) {
      return { status: "down", latencyMs: streamRes.latencyMs, detail: `HLS 流 HTTP ${streamRes.status || streamRes.error}` };
    }
    const body = await streamRes.res.text();
    if (!body.includes("#EXTM3U")) {
      return { status: "degraded", latencyMs: streamRes.latencyMs, detail: "返回内容非标准 HLS" };
    }
    const prog = info.cur_program?.program ? `在播：${String(info.cur_program.program).slice(0, 20)}` : "HLS 流 200 正常";
    return { status: "ok", latencyMs: streamRes.latencyMs, detail: prog };
  } catch {
    return { status: "degraded", latencyMs: infoRes.latencyMs, detail: "福建台接口解析异常" };
  }
}

async function probeHebtvChannel(ch, hebtvCatalog) {
  const idx = Number(new URL(ch.url).searchParams.get("index"));
  if (!hebtvCatalog.ok) {
    return { status: "down", latencyMs: hebtvCatalog.latencyMs, detail: `河北台目录异常(${hebtvCatalog.error})` };
  }
  const item = Number.isInteger(idx) ? hebtvCatalog.list[idx] : null;
  if (!item || !item.videoId) {
    return { status: "down", latencyMs: hebtvCatalog.latencyMs, detail: `频道索引 ${idx} 已下线` };
  }
  const pageRes = await timedFetch(ch.url, { headers: { referer: "https://www.hebtv.com/" } });
  if (!pageRes.ok || pageRes.status !== 200) {
    return { status: "down", latencyMs: pageRes.latencyMs, detail: pageRes.error || `页面 HTTP ${pageRes.status}` };
  }
  return { status: "ok", latencyMs: hebtvCatalog.latencyMs, detail: `官方信号源正常 (${item.title || "在播"})` };
}

async function probeSxrtvChannel(ch) {
  const [pageRes, shotRes] = await Promise.all([
    timedFetch(ch.url, { headers: { referer: "https://www.sxrtv.com/" } }),
    timedFetch("https://livehhhttps.sxrtv.com/lsdream/q8RVWgs/screenshot.jpg", {
      method: "HEAD",
      headers: { referer: "https://www.sxrtv.com/" },
    }),
  ]);
  if (!pageRes.ok || pageRes.status !== 200) {
    return { status: "down", latencyMs: pageRes.latencyMs, detail: pageRes.error || `页面 HTTP ${pageRes.status}` };
  }
  const html = await pageRes.res.text();
  if (!html.includes("q8RVWgs")) {
    return { status: "degraded", latencyMs: pageRes.latencyMs, detail: "官网频道配置已变更" };
  }
  if (!shotRes.ok || shotRes.status !== 200) {
    return { status: "degraded", latencyMs: shotRes.latencyMs, detail: `直播编码器异常 (${shotRes.status || shotRes.error})` };
  }
  return { status: "ok", latencyMs: shotRes.latencyMs, detail: "官方直播编码器在线" };
}

async function probeKankanewsChannel(ch) {
  const r = await timedFetch(ch.url, { headers: { referer: "https://live.kankanews.com/" } });
  if (!r.ok || r.status !== 200) {
    return { status: "down", latencyMs: r.latencyMs, detail: r.error || `页面 HTTP ${r.status}` };
  }
  const html = await r.res.text();
  const shortName = ch.name.replace(/^上海/, "");
  if (!html.includes("__NUXT__") || !html.includes(shortName)) {
    return { status: "degraded", latencyMs: r.latencyMs, detail: "SSR 页面未包含该频道条目" };
  }
  return { status: "ok", latencyMs: r.latencyMs, detail: "官方 SSR 频道页正常" };
}

async function probeGdtvChannel(ch) {
  const r = await timedFetch(ch.url, { headers: { referer: "https://www.gdtv.cn/" } });
  if (!r.ok || r.status !== 200) {
    return { status: "down", latencyMs: r.latencyMs, detail: r.error || `页面 HTTP ${r.status}` };
  }
  const html = await r.res.text();
  if (!html.includes("video.min.js") && !html.includes("gdtv")) {
    return { status: "degraded", latencyMs: r.latencyMs, detail: "荔枝网页面结构异常" };
  }
  return { status: "ok", latencyMs: r.latencyMs, detail: "荔枝网直播页正常" };
}

async function probeGenericPage(ch) {
  const origin = new URL(ch.url).origin;
  const r = await timedFetch(ch.url, { headers: { referer: origin + "/" } });
  if (!r.ok || r.status >= 400) {
    return { status: "down", latencyMs: r.latencyMs, detail: r.error || `HTTP ${r.status}` };
  }
  return { status: "ok", latencyMs: r.latencyMs, detail: `官网 HTTP ${r.status} 正常` };
}

function findChromeBinary() {
  const candidates = [
    process.env.CHROME_PATH,
    "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
    "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
    "/usr/bin/chromium",
    "/usr/bin/chromium-browser",
    "/usr/bin/google-chrome",
  ].filter(Boolean);
  for (const p of candidates) {
    if (fs.existsSync(p)) return p;
  }
  return null;
}

async function runBrowserDeepVerify(channels, results) {
  const chromePath = findChromeBinary();
  if (!chromePath) {
    console.warn("[PROBE] 未找到 Chrome/Chromium，已自动回退为 fast 模式");
    return false;
  }
  const port = 9330 + (process.pid % 500);
  const profileDir = path.join(__dirname, `.chrome_probe_${process.pid}_${Date.now()}`);
  const chrome = spawn(
    chromePath,
    [
      "--headless=new",
      "--no-sandbox",
      "--no-proxy-server",
      "--proxy-bypass-list=*",
      "--no-first-run",
      "--no-default-browser-check",
      "--remote-allow-origins=*",
      `--remote-debugging-port=${port}`,
      `--user-data-dir=${profileDir}`,
      `--user-agent=${UA_DESKTOP}`,
      "--autoplay-policy=no-user-gesture-required",
      "--disable-gpu",
      "--mute-audio",
      "about:blank",
    ],
    { stdio: "ignore" }
  );

  try {
    let wsUrl = null;
    for (let i = 0; i < 40; i++) {
      try {
        const list = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
        wsUrl = list.find((t) => t.type === "page")?.webSocketDebuggerUrl;
        if (wsUrl) break;
      } catch {}
      await new Promise((r) => setTimeout(r, 250));
    }
    if (!wsUrl) throw new Error("CDP 启动超时");

    const ws = new WebSocket(wsUrl);
    await new Promise((res, rej) => {
      const t = setTimeout(() => rej(new Error("WebSocket 连接超时")), 8000);
      ws.onopen = () => {
        clearTimeout(t);
        res();
      };
      ws.onerror = (e) => {
        clearTimeout(t);
        rej(e);
      };
    });
    let reqId = 0;
    const pending = new Map();
    const listeners = new Map();
    ws.onmessage = (ev) => {
      const m = JSON.parse(ev.data);
      if (m.id && pending.has(m.id)) {
        const p = pending.get(m.id);
        pending.delete(m.id);
        clearTimeout(p.timer);
        m.error ? p.reject(new Error(m.error.message)) : p.resolve(m.result);
      } else if (m.method && listeners.has(m.method)) {
        for (const fn of listeners.get(m.method)) fn(m.params);
      }
    };
    const send = (method, params = {}, timeoutMs = 12000) =>
      new Promise((resolve, reject) => {
        const id = ++reqId;
        const timer = setTimeout(() => {
          pending.delete(id);
          reject(new Error(`CDP ${method} 超时`));
        }, timeoutMs);
        pending.set(id, { resolve, reject, timer });
        ws.send(JSON.stringify({ id, method, params }));
      });
    const evalJs = (expr) =>
      send("Runtime.evaluate", { expression: expr, returnByValue: true, awaitPromise: true }).then(
        (r) => r?.result?.value
      );
    await send("Page.enable");
    await send("Network.enable");
    await send("Runtime.enable");

    const resultByNum = new Map(results.map((r, i) => [r.num, i]));
    const targets = channels.filter(
      (c) =>
        c.url.includes("gdtv.cn") ||
        c.url.includes("cztv.com") ||
        c.url.includes("kankanews.com") ||
        c.url.includes("fjtv.net") ||
        c.url.includes("hebtv.com") ||
        c.url.includes("sxrtv.com")
    );
    for (const ch of targets) {
      const t0 = Date.now();
      const m3u8s = [];
      listeners.set("Network.requestWillBeSent", [
        (p) => {
          const u = p.request?.url || "";
          const base = u.split("?")[0].split("#")[0].toLowerCase();
          if (base.endsWith(".m3u8")) m3u8s.push(u);
        },
      ]);
      try {
        await send("Page.navigate", { url: "about:blank" });
        await new Promise((r) => setTimeout(r, 120));
        await send("Page.navigate", { url: ch.url });

        const deadline = Date.now() + 6500;
        let vid = null;
        while (Date.now() < deadline) {
          await new Promise((r) => setTimeout(r, 450));
          vid = await evalJs(
            `(() => { const v=document.querySelector('video'); return v?{w:v.videoWidth,h:v.videoHeight,rs:v.readyState}:null; })()`
          ).catch(() => null);
          if ((vid && vid.w > 0 && vid.rs >= 2) || m3u8s.length > 0) break;
        }

        const idx = resultByNum.get(ch.num);
        if (idx === undefined) continue;
        const lat = Date.now() - t0;
        if (vid && vid.w > 0) {
          results[idx] = { ...results[idx], status: "ok", latencyMs: lat, detail: `实测可播 ${vid.w}×${vid.h}` };
        } else if (m3u8s.length > 0) {
          const origin = new URL(ch.url).origin;
          const r = await timedFetch(m3u8s[0], { headers: { referer: origin + "/", origin } });
          if (r.ok && r.status === 200) {
            results[idx] = { ...results[idx], status: "ok", latencyMs: lat, detail: "实测 HLS 流 200 可播" };
          } else {
            results[idx] = { ...results[idx], status: "degraded", latencyMs: lat, detail: `已取流但鉴权 ${r.status}` };
          }
        } else {
          results[idx] = { ...results[idx], status: "down", latencyMs: lat, detail: "浏览器未捕获到直播流" };
        }
      } catch (err) {
        const idx = resultByNum.get(ch.num);
        if (idx !== undefined) {
          results[idx] = { ...results[idx], status: "degraded", latencyMs: Date.now() - t0, detail: `深度探测超时(${err.message})` };
        }
      }
    }

    ws.close();
    return true;
  } finally {
    chrome.kill();
    fs.rmSync(profileDir, { recursive: true, force: true });
  }
}

async function mapLimit(items, limit, worker) {
  const out = new Array(items.length);
  let next = 0;
  await Promise.all(
    Array.from({ length: Math.min(limit, items.length) }, async () => {
      while (next < items.length) {
        const i = next++;
        out[i] = await worker(items[i], i);
      }
    })
  );
  return out;
}

export async function runProbe(options = {}) {
  const startAll = Date.now();
  const mode = options.mode || "fast";
  const channels = loadChannelsFromCatalog(options.catalog || DEFAULT_CATALOG_PATH);
  const { region, isChina } = await detectProbeRegion();
  console.log(`[PROBE] 出口位置: ${region} (isChina=${isChina}) | 模式=${mode} | 频道数=${channels.length}`);

  if (!isChina && !options.allowOverseas) {
    throw new Error(
      `当前探针出口位于非中国大陆(${region})，为防止广电锁区导致误报，已终止上报。本地调试可加 --allow-overseas`
    );
  }

  // Batch shared platform catalogs in parallel
  const [yspCatalog, yspHome, gxtvCatalog, cztvCatalog, hebtvCatalog] = await Promise.all([
    fetchYangshipinCatalog(),
    timedFetch("https://www.yangshipin.cn/tv/home?pid=600001801", {
      headers: { referer: "https://www.yangshipin.cn/" },
    }),
    fetchGxtvCatalog(),
    fetchCztvCatalog(),
    fetchHebtvCatalog(),
  ]);
  const yspHomeOk = yspHome.ok && yspHome.status === 200;

  const probed = await mapLimit(channels, 12, async (ch) => {
    let res;
    if (ch.url.includes("tv.cctv.com")) res = await probeCctvChannel(ch);
    else if (ch.url.includes("yangshipin.cn")) res = await probeYangshipinChannel(ch, yspCatalog, yspHomeOk);
    else if (ch.url.includes("gxtv.cn")) res = await probeGxtvChannel(ch, gxtvCatalog);
    else if (ch.url.includes("cztv.com")) res = await probeCztvChannel(ch, cztvCatalog);
    else if (ch.url.includes("fjtv.net")) res = await probeFjtvChannel(ch);
    else if (ch.url.includes("hebtv.com") || ch.url.includes("hebrts.cn")) res = await probeHebtvChannel(ch, hebtvCatalog);
    else if (ch.url.includes("sxrtv.com")) res = await probeSxrtvChannel(ch);
    else if (ch.url.includes("kankanews.com")) res = await probeKankanewsChannel(ch);
    else if (ch.url.includes("gdtv.cn")) res = await probeGdtvChannel(ch);
    else res = await probeGenericPage(ch);
    return {
      num: ch.num,
      name: ch.name,
      category: ch.category,
      platform: ch.platform,
      engine: ch.engine,
      ...res,
    };
  });

  let actualMode = "fast";
  if (mode === "browser") {
    const usedBrowser = await runBrowserDeepVerify(channels, probed);
    if (usedBrowser) actualMode = "browser";
  }

  const summary = {
    total: probed.length,
    ok: probed.filter((c) => c.status === "ok").length,
    degraded: probed.filter((c) => c.status === "degraded").length,
    down: probed.filter((c) => c.status === "down").length,
  };

  const snapshot = {
    checkedAt: Date.now(),
    probeRegion: region,
    probeMode: actualMode,
    durationMs: Date.now() - startAll,
    summary,
    channels: probed,
  };

  if (options.out) {
    fs.mkdirSync(path.dirname(path.resolve(options.out)), { recursive: true });
    fs.writeFileSync(options.out, JSON.stringify(snapshot, null, 2), "utf8");
    console.log(`[PROBE] 已写入本地快照: ${options.out}`);
  }

  if (options.ingestUrl && options.ingestToken) {
    const endpoint = options.ingestUrl.replace(/\/+$/, "") + "/api/ingest";
    const pushRes = await fetch(endpoint, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        authorization: `Bearer ${options.ingestToken}`,
      },
      body: JSON.stringify(snapshot),
    });
    const text = await pushRes.text();
    if (!pushRes.ok) {
      throw new Error(`上报 Cloudflare Worker 失败: HTTP ${pushRes.status} ${text}`);
    }
    console.log(`[PROBE] 已推送至状态面板: ${endpoint} -> ${text}`);
  }

  console.log(
    `[PROBE] 完成: ${summary.ok}/${summary.total} 正常, ${summary.degraded} 波动/版权, ${summary.down} 故障 (耗时 ${(snapshot.durationMs / 1000).toFixed(1)}s)`
  );
  return snapshot;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const args = parseArgs(process.argv);
  runProbe(args).catch((err) => {
    console.error("[PROBE_FATAL]", err.message || err);
    process.exit(1);
  });
}
