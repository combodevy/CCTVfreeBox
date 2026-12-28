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
            "cache-control": "public, max-age=60",
          },
        });
      } catch {
        return new Response(renderBadgeSvg("直播状态", "未知", "#64748b"), {
          status: 200,
          headers: { "content-type": "image/svg+xml; charset=utf-8" },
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
