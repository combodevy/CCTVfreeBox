import { runProbe } from "./probe.mjs";

/**
 * 阿里云函数计算 FC (Node.js 20) / 腾讯云 SCF 定时触发器入口。
 * 配置环境变量：
 *   INGEST_URL   = https://<your-worker-or-custom-domain>
 *   INGEST_TOKEN = <与 wrangler secret put INGEST_TOKEN 一致的密钥>
 *   PROBE_MODE   = fast（标准 Node 运行时，~5 秒跑完 95 频道，极省免费额度）
 */
export const handler = async () => {
  const snap = await runProbe({
    mode: process.env.PROBE_MODE || "fast",
    ingestUrl: process.env.INGEST_URL || "",
    ingestToken: process.env.INGEST_TOKEN || "",
  });
  return {
    statusCode: 200,
    body: JSON.stringify({
      ok: true,
      region: snap.probeRegion,
      summary: snap.summary,
      durationMs: snap.durationMs,
    }),
  };
};
