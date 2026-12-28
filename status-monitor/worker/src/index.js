const SNAPSHOT_KEY = "snapshot_v1";
const FEEDBACK_KEY = "feedback_v1";
const MAX_HISTORY_POINTS = 48;
const MAX_INGEST_BYTES = 512 * 1024;
const FEEDBACK_WINDOW_MS = 30 * 60 * 1000;
const FEEDBACK_COOLDOWN_MS = 10 * 60 * 1000;

const ALLOWED_REASONS = new Set(["black", "copyright", "lag", "other"]);

function jsonResponse(data, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "access-control-allow-origin": "*",
      "access-control-allow-methods": "GET, POST, OPTIONS",
      "access-control-allow-headers": "content-type, authorization",
      ...extraHeaders,
    },
  });
}

async function hmacSha256(secret, message) {
  const enc = new TextEncoder();
  const key = await crypto.subtle.importKey(
    "raw",
    enc.encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"]
  );
  return new Uint8Array(await crypto.subtle.sign("HMAC", key, enc.encode(message)));
}

async function constantTimeBearerMatch(authHeader, expectedSecret) {
  if (!authHeader || !expectedSecret || !authHeader.startsWith("Bearer ")) {
    return false;
  }
  const provided = authHeader.slice(7).trim();
  const expected = String(expectedSecret).trim();
  if (!provided || !expected) return false;
  const salt = "cctvfreebox-ingest-v1";
  const [a, b] = await Promise.all([
    hmacSha256(salt, provided),
    hmacSha256(salt, expected),
  ]);
  if (typeof crypto.subtle.timingSafeEqual === "function") {
    return crypto.subtle.timingSafeEqual(a, b);
  }
  let diff = a.length ^ b.length;
  for (let i = 0; i < a.length && i < b.length; i++) {
    diff |= a[i] ^ b[i];
  }
  return diff === 0;
}

async function hashClientKey(ip, channelId) {
  const data = new TextEncoder().encode(`${ip || "unknown"}::${channelId}`);
  const buf = await crypto.subtle.digest("SHA-256", data);
  return Array.from(new Uint8Array(buf).slice(0, 8))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function statusCode(status) {
  if (status === "ok") return "o";
  if (status === "degraded") return "d";
  return "x";
}

function escapeXml(str) {
  return String(str)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

function renderBadgeSvg(label, value, color) {
  const lw = Math.max(58, label.length * 11 + 16);
  const vw = Math.max(76, value.length * 8 + 18);
  const total = lw + vw;
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${total}" height="20" role="img" aria-label="${escapeXml(label)}: ${escapeXml(value)}">
  <linearGradient id="s" x2="0" y2="100%"><stop offset="0" stop-color="#fff" stop-opacity=".1"/><stop offset="1" stop-opacity=".1"/></linearGradient>
  <clipPath id="r"><rect width="${total}" height="20" rx="4" fill="#fff"/></clipPath>
  <g clip-path="url(#r)">
    <rect width="${lw}" height="20" fill="#1e293b"/>
    <rect x="${lw}" width="${vw}" height="20" fill="${color}"/>
    <rect width="${total}" height="20" fill="url(#s)"/>
  </g>
  <g fill="#fff" text-anchor="middle" font-family="Verdana,Geneva,DejaVu Sans,sans-serif" font-size="11">
    <text x="${lw / 2}" y="14">${escapeXml(label)}</text>
    <text x="${lw + vw / 2}" y="14">${escapeXml(value)}</text>
  </g>
</svg>`;
}

function fmtBjTime(ts) {
  if (!ts) return "";
  const d = new Date(ts + 8 * 3600 * 1000);
  const p = (n) => String(n).padStart(2, "0");
  return `${p(d.getUTCMonth() + 1)}-${p(d.getUTCDate())} ${p(d.getUTCHours())}:${p(d.getUTCMinutes())} CST`;
}

function renderStatusCardSvg(rawSnap, theme = "light") {
  const dark = theme === "dark";
  const pal = dark
    ? {
        bg: "#0d1117",
        card: "#161b22",
        border: "#30363d",
        divider: "#21262d",
        text: "#e6edf3",
        sub: "#8b949e",
        muted: "#6e7681",
        pillBg: "#21262d",
        barEmpty: "#21262d",
        ok: "#22c55e",
        warn: "#f59e0b",
        down: "#ef4444",
        issueBg: "#2b1d12",
        issueBorder: "#6b3e16",
        issueText: "#fbbf24",
      }
    : {
        bg: "#ffffff",
        card: "#f9fafb",
        border: "#e5e7eb",
        divider: "#f1f5f9",
        text: "#111827",
        sub: "#4b5563",
        muted: "#9ca3af",
        pillBg: "#f3f4f6",
        barEmpty: "#e5e7eb",
        ok: "#16a34a",
        warn: "#d97706",
        down: "#dc2626",
        issueBg: "#fffbeb",
        issueBorder: "#fde68a",
        issueText: "#b45309",
      };

  const font = "-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei','Segoe UI',sans-serif";
  const W = 840;
  const latest = rawSnap?.latest;
  const history = Array.isArray(rawSnap?.history) ? rawSnap.history.slice(-24) : [];

  if (!latest || !Array.isArray(latest.channels)) {
    return `<svg xmlns="http://www.w3.org/2000/svg" width="${W}" height="96" viewBox="0 0 ${W} 96">
  <rect x="0.5" y="0.5" width="${W - 1}" height="95" rx="10" fill="${pal.bg}" stroke="${pal.border}"/>
  <circle cx="28" cy="48" r="5" fill="${pal.warn}"/>
  <text x="44" y="53" font-family="${font}" font-size="15" font-weight="600" fill="${pal.text}">等待中国大陆节点上报首份检测数据...</text>
</svg>`;
  }

  const sum = latest.summary || { total: 0, ok: 0, degraded: 0, down: 0 };
  const dotColor = sum.down > 0 ? pal.down : sum.degraded > 0 ? pal.warn : pal.ok;
  const headline =
    sum.down === 0 && sum.degraded === 0
      ? `全部 ${sum.total} 个官方频道正常`
      : sum.down === 0
      ? `${sum.ok} 个频道正常，${sum.degraded} 个受限或偏慢`
      : `${sum.down} 个频道异常，${sum.ok} 个正常`;

  const region = String(latest.probeRegion || "国内节点").replace(/^中国\s*/, "");
  const timeStr = fmtBjTime(latest.checkedAt);

  // Category counts
  const catOrder = ["央视", "卫视", "地方"];
  const catStats = catOrder.map((cat) => {
    const arr = latest.channels.filter((c) => c.category === cat);
    const ok = arr.filter((c) => c.status === "ok").length;
    return { cat, ok, total: arr.length };
  });

  // Platform counts (up to 9)
  const platMap = new Map();
  for (const ch of latest.channels) {
    const cur = platMap.get(ch.platform) || { name: ch.platform, ok: 0, degraded: 0, down: 0, total: 0, latSum: 0 };
    cur.total += 1;
    if (ch.status === "ok") cur.ok += 1;
    else if (ch.status === "degraded") cur.degraded += 1;
    else cur.down += 1;
    cur.latSum += Number(ch.latencyMs) || 0;
    platMap.set(ch.platform, cur);
  }
  const plats = Array.from(platMap.values()).slice(0, 9);
  const platRows = Math.ceil(plats.length / 3);

  const issues = latest.channels.filter((c) => c.status !== "ok");
  const hasIssues = issues.length > 0;

  const gridTop = 94;
  const rowH = 34;
  const gridH = platRows * rowH;
  const historyTop = gridTop + gridH + 16;
  const issueTop = historyTop + 42;
  const H = hasIssues ? issueTop + 44 : historyTop + 44;

  // Category pills on top-right
  let catPillsSvg = "";
  let px = W - 24;
  for (let i = catStats.length - 1; i >= 0; i--) {
    const cs = catStats[i];
    const label = `${cs.cat} ${cs.ok}/${cs.total}`;
    const pw = 92;
    px -= pw;
    catPillsSvg += `
    <rect x="${px}" y="22" width="${pw}" height="26" rx="6" fill="${pal.pillBg}"/>
    <text x="${px + pw / 2}" y="39" text-anchor="middle" font-family="${font}" font-size="12" font-weight="500" fill="${pal.text}">${escapeXml(label)}</text>`;
    px -= 8;
  }

  // Platform 3-column grid
  let platSvg = "";
  plats.forEach((p, idx) => {
    const col = idx % 3;
    const row = Math.floor(idx / 3);
    const x = 24 + col * 270;
    const y = gridTop + row * rowH;
    const c = p.down > 0 ? pal.down : p.degraded > 0 ? pal.warn : pal.ok;
    const avgLat = p.total ? Math.round(p.latSum / p.total) : 0;
    platSvg += `
    <rect x="${x}" y="${y}" width="252" height="26" rx="6" fill="${pal.card}" stroke="${pal.border}"/>
    <circle cx="${x + 14}" cy="${y + 13}" r="3.5" fill="${c}"/>
    <text x="${x + 25}" y="${y + 17}" font-family="${font}" font-size="12.5" font-weight="500" fill="${pal.text}">${escapeXml(p.name)}</text>
    <text x="${x + 240}" y="${y + 17}" text-anchor="end" font-family="${font}" font-size="11.5" fill="${pal.sub}">${p.ok}/${p.total}  ${avgLat}ms</text>`;
  });

  // 24-slot history uptime bar
  let barsSvg = "";
  const barStartX = 196;
  const barW = 14;
  const barGap = 4;
  for (let i = 0; i < 24; i++) {
    const offset = history.length - 24 + i;
    let fill = pal.barEmpty;
    if (offset >= 0) {
      const pt = history[offset];
      fill = pt.down > 0 ? pal.down : pt.degraded > 0 ? pal.warn : pal.ok;
    }
    barsSvg += `<rect x="${barStartX + i * (barW + barGap)}" y="${historyTop + 2}" width="${barW}" height="14" rx="2.5" fill="${fill}"/>`;
  }

  // Optional issues strip
  let issueSvg = "";
  if (hasIssues) {
    const names = issues
      .slice(0, 5)
      .map((c) => `${c.name}(${c.status === "degraded" ? "受限" : "异常"})`)
      .join("、");
    const suffix = issues.length > 5 ? ` 等 ${issues.length} 个频道` : "";
    issueSvg = `
    <rect x="24" y="${issueTop}" width="${W - 48}" height="28" rx="6" fill="${pal.issueBg}" stroke="${pal.issueBorder}"/>
    <text x="36" y="${issueTop + 18}" font-family="${font}" font-size="12" fill="${pal.issueText}">当前异常或受限：${escapeXml(names + suffix)}</text>`;
  }

  return `<svg xmlns="http://www.w3.org/2000/svg" width="${W}" height="${H}" viewBox="0 0 ${W} ${H}" role="img" aria-label="${escapeXml(headline)}">
  <rect x="0.5" y="0.5" width="${W - 1}" height="${H - 1}" rx="10" fill="${pal.bg}" stroke="${pal.border}"/>
  <circle cx="32" cy="34" r="5.5" fill="${dotColor}"/>
  <text x="48" y="39" font-family="${font}" font-size="16" font-weight="600" fill="${pal.text}">${escapeXml(headline)}</text>
  <text x="48" y="61" font-family="${font}" font-size="12" fill="${pal.sub}">检测节点 ${escapeXml(region)}    更新时间 ${escapeXml(timeStr)}</text>
  ${catPillsSvg}
  <line x1="24" y1="78" x2="${W - 24}" y2="78" stroke="${pal.divider}"/>
  ${platSvg}
  <line x1="24" y1="${historyTop - 10}" x2="${W - 24}" y2="${historyTop - 10}" stroke="${pal.divider}"/>
  <text x="24" y="${historyTop + 14}" font-family="${font}" font-size="12" fill="${pal.sub}">近期巡检（15分钟/次）</text>
  ${barsSvg}
  <text x="${W - 24}" y="${historyTop + 14}" text-anchor="end" font-family="${font}" font-size="12" fill="${pal.muted}">点击查看全部 95 台明细</text>
  ${issueSvg}
</svg>`;
}

function pruneFeedback(raw, now) {
  const cutoff = now - FEEDBACK_WINDOW_MS;
  const events = Array.isArray(raw?.events)
    ? raw.events.filter((e) => e && typeof e.ts === "number" && e.ts >= cutoff)
    : [];
  const counts = {};
  for (const e of events) {
    if (!counts[e.ch]) counts[e.ch] = { total: 0, reasons: {} };
    counts[e.ch].total += 1;
    counts[e.ch].reasons[e.r] = (counts[e.ch].reasons[e.r] || 0) + 1;
  }
  return { events: events.slice(-600), counts };
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const { pathname } = url;

    if (request.method === "OPTIONS" && pathname.startsWith("/api/")) {
      return new Response(null, {
        status: 204,
        headers: {
          "access-control-allow-origin": "*",
          "access-control-allow-methods": "GET, POST, OPTIONS",
          "access-control-allow-headers": "content-type, authorization",
        },
      });
    }

    if (pathname === "/api/status" && request.method === "GET") {
      try {
        const [rawSnap, rawFb] = await Promise.all([
          env.STATUS_KV.get(SNAPSHOT_KEY, "json"),
          env.STATUS_KV.get(FEEDBACK_KEY, "json"),
        ]);
        const now = Date.now();
        const fb = pruneFeedback(rawFb, now);
        if (!rawSnap) {
          return jsonResponse(
            {
              initialized: false,
              latest: null,
              history: [],
              feedback: fb.counts,
              serverTime: now,
            },
            200,
            { "cache-control": "public, max-age=15" }
          );
        }
        return jsonResponse(
          {
            initialized: true,
            latest: rawSnap.latest,
            history: rawSnap.history || [],
            feedback: fb.counts,
            serverTime: now,
          },
          200,
          { "cache-control": "public, max-age=30" }
        );
      } catch (err) {
        console.error(JSON.stringify({ event: "status_read_error", message: String(err) }));
        return jsonResponse({ error: "Failed to read status snapshot" }, 500);
      }
    }

    if (pathname === "/api/badge.svg" && request.method === "GET") {
      try {
        const rawSnap = await env.STATUS_KV.get(SNAPSHOT_KEY, "json");
        const sum = rawSnap?.latest?.summary;
        let value = "等待首次探测";
        let color = "#64748b";
        if (sum && sum.total > 0) {
          const okCount = sum.ok || 0;
          const degCount = sum.degraded || 0;
          const downCount = sum.down || 0;
          value = `${okCount}/${sum.total} 正常`;
          if (downCount === 0 && degCount === 0) color = "#10b981";
          else if (downCount <= 3) color = "#f59e0b";
          else color = "#ef4444";
        }
        return new Response(renderBadgeSvg("直播状态", value, color), {
          status: 200,
          headers: {
            "content-type": "image/svg+xml; charset=utf-8",
            "cache-control": "no-cache, max-age=60",
          },
        });
      } catch {
        return new Response(renderBadgeSvg("直播状态", "未知", "#64748b"), {
          status: 200,
          headers: { "content-type": "image/svg+xml; charset=utf-8" },
        });
      }
    }

    if (pathname === "/api/status-card.svg" && request.method === "GET") {
      try {
        const theme = url.searchParams.get("theme") === "dark" ? "dark" : "light";
        const rawSnap = await env.STATUS_KV.get(SNAPSHOT_KEY, "json");
        return new Response(renderStatusCardSvg(rawSnap, theme), {
          status: 200,
          headers: {
            "content-type": "image/svg+xml; charset=utf-8",
            "cache-control": "no-cache, max-age=60",
            "access-control-allow-origin": "*",
          },
        });
      } catch {
        return new Response(renderStatusCardSvg(null, "light"), {
          status: 200,
          headers: {
            "content-type": "image/svg+xml; charset=utf-8",
            "cache-control": "no-cache, max-age=30",
          },
        });
      }
    }

    if (pathname === "/api/ingest" && request.method === "POST") {
      const authorized = await constantTimeBearerMatch(
        request.headers.get("authorization"),
        env.INGEST_TOKEN
      );
      if (!authorized) {
        console.warn(JSON.stringify({ event: "ingest_unauthorized" }));
        return jsonResponse({ error: "Unauthorized" }, 401);
      }

      const contentLen = Number(request.headers.get("content-length") || "0");
      if (contentLen > MAX_INGEST_BYTES) {
        return jsonResponse({ error: "Payload too large" }, 413);
      }

      let payload;
      try {
        const rawText = await request.text();
        if (rawText.length > MAX_INGEST_BYTES) {
          return jsonResponse({ error: "Payload too large" }, 413);
        }
        payload = JSON.parse(rawText);
      } catch {
        return jsonResponse({ error: "Invalid JSON body" }, 400);
      }

      if (!payload || !Array.isArray(payload.channels) || payload.channels.length === 0) {
        return jsonResponse({ error: "Missing channels array" }, 400);
      }

      const checkedAt =
        typeof payload.checkedAt === "number" ? payload.checkedAt : Date.now();
      const channels = payload.channels.slice(0, 200).map((ch, idx) => ({
        num: Number(ch.num) || idx + 1,
        name: String(ch.name || "").slice(0, 48),
        category: String(ch.category || "其他").slice(0, 16),
        platform: String(ch.platform || "官方").slice(0, 24),
        engine: String(ch.engine || "WebView").slice(0, 24),
        status:
          ch.status === "ok" || ch.status === "degraded" || ch.status === "down"
            ? ch.status
            : "down",
        latencyMs: Math.max(0, Math.min(60000, Math.round(Number(ch.latencyMs) || 0))),
        detail: String(ch.detail || "").slice(0, 100),
      }));

      const summary = {
        total: channels.length,
        ok: channels.filter((c) => c.status === "ok").length,
        degraded: channels.filter((c) => c.status === "degraded").length,
        down: channels.filter((c) => c.status === "down").length,
      };

      const latest = {
        checkedAt,
        probeRegion: String(payload.probeRegion || "中国大陆节点").slice(0, 64),
        probeMode: String(payload.probeMode || "fast").slice(0, 24),
        durationMs: Math.max(0, Math.round(Number(payload.durationMs) || 0)),
        summary,
        platforms: Array.isArray(payload.platforms) ? payload.platforms.slice(0, 20) : [],
        channels,
      };

      const prev = await env.STATUS_KV.get(SNAPSHOT_KEY, "json");
      const history = Array.isArray(prev?.history) ? prev.history.slice(-(MAX_HISTORY_POINTS - 1)) : [];
      const compactStates = {};
      for (const c of channels) {
        compactStates[String(c.num)] = statusCode(c.status);
      }
      history.push({
        ts: checkedAt,
        ok: summary.ok,
        degraded: summary.degraded,
        down: summary.down,
        total: summary.total,
        s: compactStates,
      });

      await env.STATUS_KV.put(SNAPSHOT_KEY, JSON.stringify({ latest, history }));

      console.log(
        JSON.stringify({
          event: "ingest_ok",
          region: latest.probeRegion,
          mode: latest.probeMode,
          ...summary,
          historyLen: history.length,
        })
      );

      return jsonResponse({ ok: true, summary, historyLen: history.length }, 200);
    }

    if (pathname === "/api/feedback" && request.method === "POST") {
      let body;
      try {
        body = await request.json();
      } catch {
        return jsonResponse({ error: "Invalid JSON" }, 400);
      }
      const chNum = Number(body?.channelNum);
      const reason = String(body?.reason || "black");
      if (!Number.isInteger(chNum) || chNum < 1 || chNum > 200) {
        return jsonResponse({ error: "Invalid channelNum" }, 400);
      }
      if (!ALLOWED_REASONS.has(reason)) {
        return jsonResponse({ error: "Invalid reason" }, 400);
      }

      const now = Date.now();
      const ip = request.headers.get("cf-connecting-ip") || "local";
      const clientHash = await hashClientKey(ip, chNum);
      const rawFb = await env.STATUS_KV.get(FEEDBACK_KEY, "json");
      const pruned = pruneFeedback(rawFb, now);

      const recentSame = pruned.events.some(
        (e) => e.h === clientHash && now - e.ts < FEEDBACK_COOLDOWN_MS
      );
      if (recentSame) {
        return jsonResponse(
          { ok: false, rateLimited: true, message: "10 分钟内已提交过该频道反馈" },
          429
        );
      }

      pruned.events.push({ ts: now, ch: String(chNum), r: reason, h: clientHash });
      const updated = pruneFeedback({ events: pruned.events }, now);
      await env.STATUS_KV.put(FEEDBACK_KEY, JSON.stringify({ events: updated.events }));

      console.log(JSON.stringify({ event: "feedback_recorded", ch: chNum, reason }));
      return jsonResponse({ ok: true, count: updated.counts[String(chNum)]?.total || 1 }, 200);
    }

    if (env.ASSETS) {
      return env.ASSETS.fetch(request);
    }
    return new Response("Not Found", { status: 404 });
  },
};
