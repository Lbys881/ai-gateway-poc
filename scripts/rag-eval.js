#!/usr/bin/env node
/**
 * RAG 检索评测脚本
 *
 * 用法：
 *   node scripts/rag-eval.js
 *
 * 环境变量：
 *   BASE_URL   网关地址（默认 http://localhost:8080）
 *   API_KEY    可选，调用 /v1/rag/ingest 时带 Bearer
 *   EMBED_MODEL Embedding 模型（默认 text-embedding-v2）
 *   TOP_K      检索返回条数（默认 5）
 *   THRESHOLD  相似度阈值（默认 0，评测时不过滤）
 *
 * 流程：文档入库 → 逐条问题检索 → 统计 Hit@1 / Hit@3 / Hit@5 / MRR / 平均耗时
 * 输出：控制台表格 + reports/rag-eval-report.md + reports/rag-eval-result.json
 */
const fs = require('fs');
const path = require('path');

const BASE_URL = (process.env.BASE_URL || 'http://localhost:8080').replace(/\/$/, '');
const API_KEY = process.env.API_KEY || '';
const EMBED_MODEL = process.env.EMBED_MODEL || 'text-embedding-v2';
const TOP_K = parseInt(process.env.TOP_K || '5', 10);
const THRESHOLD = parseFloat(process.env.THRESHOLD || '0');

const datasetPath = path.join(__dirname, 'rag-eval-dataset.json');
const dataset = JSON.parse(fs.readFileSync(datasetPath, 'utf8'));

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function authHeaders() {
  const h = { 'Content-Type': 'application/json' };
  if (API_KEY) h['Authorization'] = 'Bearer ' + API_KEY;
  return h;
}

async function postJson(url, body) {
  const res = await fetch(url, {
    method: 'POST',
    headers: authHeaders(),
    body: JSON.stringify(body),
  });
  const text = await res.text();
  let json;
  try {
    json = JSON.parse(text);
  } catch (e) {
    json = { raw: text };
  }
  if (!res.ok) {
    throw new Error(`HTTP ${res.status} ${url}: ${JSON.stringify(json)}`);
  }
  return json;
}

async function main() {
  console.log(`[rag-eval] 目标: ${BASE_URL}  模型: ${EMBED_MODEL}  文档数: ${Object.keys(dataset.documents).length}  问题数: ${dataset.questions.length}`);

  // 1. 文档入库
  console.log('[rag-eval] 1/2 文档入库...');
  try {
    const ingestResp = await postJson(`${BASE_URL}/v1/rag/ingest`, {
      model: EMBED_MODEL,
      documents: dataset.documents,
    });
    console.log(`[rag-eval] 入库成功: ${JSON.stringify(ingestResp)}`);
  } catch (e) {
    console.error('[rag-eval] 入库失败:', e.message);
    console.error('[rag-eval] 提示: 需要可用的 Embedding Provider，例如在 application.yml 启用 dashscope（models 包含 text-embedding-v2）并设置 DASHSCOPE_KEY 环境变量');
    process.exit(1);
  }
  await sleep(200);

  // 2. 逐条检索并统计
  console.log('[rag-eval] 2/2 逐条检索...');
  const rows = [];
  let hit1 = 0, hit3 = 0, hit5 = 0, rrSum = 0, latSum = 0;

  for (let i = 0; i < dataset.questions.length; i++) {
    const q = dataset.questions[i];
    const expected = q.expectedDocIds || [];
    const start = Date.now();
    let results = [];
    try {
      const resp = await postJson(`${BASE_URL}/v1/rag/retrieve`, {
        query: q.question,
        k: TOP_K,
        threshold: THRESHOLD,
      });
      results = resp.results || [];
    } catch (e) {
      console.error(`[rag-eval] Q${i + 1} 检索失败: ${e.message}`);
    }
    const latency = Date.now() - start;
    latSum += latency;

    const rank = results.findIndex((r) => expected.includes(r.docId)) + 1; // 0 表示未命中
    const hit = rank > 0;
    if (hit && rank === 1) hit1++;
    if (hit && rank <= 3) hit3++;
    if (hit && rank <= 5) hit5++;
    if (hit) rrSum += 1 / rank;

    rows.push({
      idx: i + 1,
      question: q.question,
      expected: expected.join(','),
      top1: results[0] ? `${results[0].docId} (${results[0].score})` : '-',
      rank: hit ? rank : '-',
      hit,
      latency,
    });

    const mark = hit ? (rank === 1 ? '✅' : '🟡') : '❌';
    console.log(`  Q${String(i + 1).padStart(2, '0')} ${mark} rank=${hit ? rank : '-'} ${latency}ms | ${q.question}`);

    await sleep(120); // 避免触发限流
  }

  const n = dataset.questions.length;
  const pct = (x) => ((x / n) * 100).toFixed(1) + '%';
  const summary = {
    total: n,
    hitAt1: hit1,
    hitAt3: hit3,
    hitAt5: hit5,
    hitAt1Rate: pct(hit1),
    hitAt3Rate: pct(hit3),
    hitAt5Rate: pct(hit5),
    mrr: (rrSum / n).toFixed(4),
    avgLatencyMs: Math.round(latSum / n),
    model: EMBED_MODEL,
    topK: TOP_K,
    threshold: THRESHOLD,
    evaluatedAt: new Date().toISOString(),
  };

  console.log('\n===== RAG 检索评测结果 =====');
  console.log(`问题数: ${n}`);
  console.log(`Hit@1: ${summary.hitAt1Rate}  (${hit1}/${n})`);
  console.log(`Hit@3: ${summary.hitAt3Rate}  (${hit3}/${n})`);
  console.log(`Hit@5: ${summary.hitAt5Rate}  (${hit5}/${n})`);
  console.log(`MRR:   ${summary.mrr}`);
  console.log(`平均检索耗时: ${summary.avgLatencyMs} ms`);

  // 写报告
  const reportsDir = path.join(__dirname, '..', 'reports');
  fs.mkdirSync(reportsDir, { recursive: true });

  const md = [];
  md.push('# RAG 检索评测报告');
  md.push('');
  md.push(`- 时间：${summary.evaluatedAt}`);
  md.push(`- Embedding 模型：${summary.model}`);
  md.push(`- 文档数：${Object.keys(dataset.documents).length}，问题数：${n}，TopK：${TOP_K}，阈值：${THRESHOLD}`);
  md.push('');
  md.push('## 汇总');
  md.push('');
  md.push('| 指标 | 数值 |');
  md.push('|---|---|');
  md.push(`| Hit@1 | ${summary.hitAt1Rate} (${hit1}/${n}) |`);
  md.push(`| Hit@3 | ${summary.hitAt3Rate} (${hit3}/${n}) |`);
  md.push(`| Hit@5 | ${summary.hitAt5Rate} (${hit5}/${n}) |`);
  md.push(`| MRR | ${summary.mrr} |`);
  md.push(`| 平均检索耗时 | ${summary.avgLatencyMs} ms |`);
  md.push('');
  md.push('## 明细');
  md.push('');
  md.push('| # | 问题 | 期望文档 | Top1 结果 | 命中排名 | 耗时(ms) |');
  md.push('|---|---|---|---|---|---|');
  for (const r of rows) {
    md.push(`| ${r.idx} | ${r.question} | ${r.expected} | ${r.top1} | ${r.rank} | ${r.latency} |`);
  }
  md.push('');
  fs.writeFileSync(path.join(reportsDir, 'rag-eval-report.md'), md.join('\n'), 'utf8');
  fs.writeFileSync(path.join(reportsDir, 'rag-eval-result.json'), JSON.stringify({ summary, rows }, null, 2), 'utf8');
  console.log('\n[rag-eval] 报告已写入 reports/rag-eval-report.md 和 reports/rag-eval-result.json');
}

main().catch((e) => {
  console.error('[rag-eval] 失败:', e);
  process.exit(1);
});
