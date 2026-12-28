import { runProbe } from "./probe.mjs";

/**
 * 阿里云函数计算 FC 3.0 (Node.js 20 ESM) / 腾讯云 SCF 定时触发器入口。
 * 请求处理程序 (Handler) 填写：fc-handler.handler
 * 环境变量：
 *   INGEST_URL   = https://<你的 Cloudflare Worker 域名或自定义域名>
 *   INGEST_TOKEN = <与 wrangler secret put INGEST_TOKEN 一致的密钥>
 *   PROBE_MODE   = fast
 */
export const handler = async (event, context) => {
  const reqId = context?.requestId || "local";
  console.log(`[FC] start requestId=${reqId}`);
  const snap = await runProbe({
    mode: process.env.PROBE_MODE || "fast",
    ingestUrl: process.env.INGEST_URL || "",
    ingestToken: process.env.INGEST_TOKEN || "",
  });
  return {
    statusCode: 200,
    headers: { "content-type": "application/json; charset=utf-8" },
    body: JSON.stringify({
      ok: true,
      requestId: reqId,
      region: snap.probeRegion,
      summary: snap.summary,
      durationMs: snap.durationMs,
    }),
  };
};
