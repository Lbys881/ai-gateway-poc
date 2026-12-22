node --version 2>/dev/null || { echo "需要 Node.js 18+"; exit 1; }
echo "AI Gateway Node.js 压测工具"
echo "---"

const http = require('http');

const BASE_URL = process.env.BASE_URL || 'http://localhost:8080';
const CONCURRENCY = parseInt(process.env.CONCURRENCY || '10');
const DURATION_SEC = parseInt(process.env.DURATION || '30');
const API_KEY = process.env.API_KEY || 'sk-default';
const MODEL = process.env.MODEL || 'deepseek-chat';

const payload = JSON.stringify({
    model: MODEL,
    messages: [{ role: 'user', content: 'ping' }]
});

const stats = { total: 0, success: 0, fail: 0, latencies: [], startTime: Date.now() };

async function worker() {
    const deadline = Date.now() + DURATION_SEC * 1000;
    while (Date.now() < deadline) {
        const start = Date.now();
        try {
            const res = await new Promise((resolve, reject) => {
                const url = new URL(BASE_URL + '/v1/chat/completions');
                const req = http.request({
                    hostname: url.hostname,
                    port: url.port,
                    path: url.pathname + url.search,
                    method: 'POST',
                    headers: {
                        'Authorization': `Bearer ${API_KEY}`,
                        'Content-Type': 'application/json',
                        'Content-Length': payload.length
                    }
                }, resolve);
                req.on('error', reject);
                req.write(payload);
                req.end();
            });

            let chunks = [];
            for await (const chunk of res) chunks.push(chunk);

            stats.total++;
            const latency = Date.now() - start;
            stats.latencies.push(latency);
            if (res.statusCode >= 200 && res.statusCode < 400) {
                stats.success++;
            } else {
                stats.fail++;
            }
        } catch (e) {
            stats.total++;
            stats.fail++;
            stats.latencies.push(Date.now() - start);
        }
    }
}

console.log(`启动 ${CONCURRENCY} 个 worker, 运行 ${DURATION_SEC}s...`);
Promise.all(Array.from({ length: CONCURRENCY }, () => worker())).then(() => {
    const elapsed = (Date.now() - stats.startTime) / 1000;
    const qps = (stats.total / elapsed).toFixed(1);
    const lat = stats.latencies.sort((a, b) => a - b);
    const p50 = lat[Math.floor(lat.length * 0.5)] || 0;
    const p90 = lat[Math.floor(lat.length * 0.9)] || 0;
    const p95 = lat[Math.floor(lat.length * 0.95)] || 0;
    const p99 = lat[Math.floor(lat.length * 0.99)] || 0;
    const avg = lat.reduce((a, b) => a + b, 0) / Math.max(1, lat.length);

    console.log('\n========== RESULTS ==========');
    console.log(`总请求: ${stats.total}`);
    console.log(`成功: ${stats.success}  失败: ${stats.fail}`);
    console.log(`成功率: ${(stats.success / Math.max(1, stats.total) * 100).toFixed(1)}%`);
    console.log(`QPS: ${qps}`);
    console.log(`耗时: ${elapsed.toFixed(1)}s`);
    console.log(`\n延迟 (ms):`);
    console.log(`  Avg: ${avg.toFixed(1)}`);
    console.log(`  P50: ${p50}`);
    console.log(`  P90: ${p90}`);
    console.log(`  P95: ${p95}`);
    console.log(`  P99: ${p99}`);
    console.log(`  Max: ${lat[lat.length - 1] || 0}`);
    console.log('==============================');
});
