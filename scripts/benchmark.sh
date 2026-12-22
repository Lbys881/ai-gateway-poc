#!/bin/bash
# 一键生成性能基准报告
# 需要: Node.js + 已运行的 AI Gateway

BASE_URL="${1:-http://localhost:8080}"
echo "=== AI Gateway 性能基准 ==="
echo "目标: $BASE_URL"

# 1. 执行压测
echo "1/3 执行压测 (并发 20, 30秒)..."
node scripts/load-test.js 20 30 > /tmp/load-test-result.json

# 2. 采集网关指标
echo "2/3 采集网关指标..."
curl -s "$BASE_URL/v1/admin/overview" > /tmp/overview.json
curl -s "$BASE_URL/v1/admin/circuit-breakers" > /tmp/circuit-breakers.json

# 3. 生成报告
echo "3/3 打开 HTML 报告..."
echo "报告模板: reports/benchmark-report.html"
echo "打开: open reports/benchmark-report.html (Mac) / start reports/benchmark-report.html (Windows)"
echo ""
echo "压测结果已保存到 /tmp/load-test-result.json"
echo "网关指标已保存到 /tmp/overview.json"
