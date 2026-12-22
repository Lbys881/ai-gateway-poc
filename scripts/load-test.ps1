@echo off
REM AI Gateway 简单压测脚本（Windows PowerShell）
REM 使用方法: 先启动服务，然后: powershell -File load-test.ps1

param(
    [string]$BaseUrl = "http://localhost:8080",
    [int]$Concurrency = 5,
    [int]$DurationSec = 30,
    [string]$ApiKey = "sk-default",
    [string]$Model = "deepseek-chat"
)

Write-Host "========================================"
Write-Host "AI Gateway Load Test"
Write-Host "  Base URL:     $BaseUrl"
Write-Host "  Concurrency:  $Concurrency"
Write-Host "  Duration:     $DurationSec sec"
Write-Host "  Model:        $Model"
Write-Host "========================================"

$endpoint = "$BaseUrl/v1/chat/completions"
$payload = '{"model":"' + $Model + '","messages":[{"role":"user","content":"ping"}]}'
$headers = @{
    "Authorization" = "Bearer $ApiKey"
    "Content-Type"  = "application/json"
}

$results = [System.Collections.ArrayList]::new()
$stopwatch = [System.Diagnostics.Stopwatch]::StartNew()

$jobBlock = {
    param($Url, $Payload, $Headers, $DurationMs)
    $localResults = @()
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    while ($sw.ElapsedMilliseconds -lt $DurationMs) {
        $reqSw = [System.Diagnostics.Stopwatch]::StartNew()
        try {
            $resp = Invoke-WebRequest -Uri $Url -Method POST -Headers $Headers `
                    -Body $Payload -UseBasicParsing -TimeoutSec 30
            $reqSw.Stop()
            $localResults += [PSCustomObject]@{
                latencyMs = $reqSw.ElapsedMilliseconds
                status    = $resp.StatusCode
                success   = $true
            }
        } catch {
            $reqSw.Stop()
            $localResults += [PSCustomObject]@{
                latencyMs = $reqSw.ElapsedMilliseconds
                status    = $_.Exception.Response.StatusCode.value__
                success   = $false
            }
        }
    }
    return $localResults
}

Write-Host "Starting $Concurrency concurrent workers for ${DurationSec}s..."

$durationMs = $DurationSec * 1000
$jobs = @()
for ($i = 0; $i -lt $Concurrency; $i++) {
    $jobs += Start-Job -ScriptBlock $jobBlock `
             -ArgumentList $endpoint, $payload, $headers, $durationMs
}

$stopwatch.Start()

Write-Host "Progress..."
while ($jobs | Where-Object { $_.State -eq 'Running' }) {
    Start-Sleep -Seconds 5
    $done = ($jobs | Where-Object { $_.State -ne 'Running' }).Count
    Write-Host "  [$($stopwatch.Elapsed.ToString('ss'))s] Workers done: $done/$Concurrency"
}

Write-Host "Collecting results..."
foreach ($job in $jobs) {
    $jobResults = Receive-Job $job
    $results.AddRange($jobResults)
    Remove-Job $job
}

$stopwatch.Stop()

$total = $results.Count
$success = ($results | Where-Object { $_.success }).Count
$fail = $total - $success
$latencies = $results | ForEach-Object { $_.latencyMs } | Sort-Object

if ($latencies.Count -gt 0) {
    $p50 = $latencies[[math]::Floor($latencies.Count * 0.5)]
    $p90 = $latencies[[math]::Floor($latencies.Count * 0.9)]
    $p95 = $latencies[[math]::Floor($latencies.Count * 0.95)]
    $p99 = $latencies[[math]::Floor($latencies.Count * 0.99)]
    $max = $latencies[-1]
    $avg = [math]::Round(($latencies | Measure-Object -Average).Average, 1)
} else {
    $p50 = $p90 = $p95 = $p99 = $max = $avg = 0
}

$qps = [math]::Round($total / [math]::Max(1, $stopwatch.Elapsed.TotalSeconds), 1)

Write-Host ""
Write-Host "========================================"
Write-Host "RESULTS ($($stopwatch.Elapsed.ToString('ss'))s)"
Write-Host "========================================"
Write-Host "  Total requests:  $total"
Write-Host "  Success:         $success"
Write-Host "  Failed:          $fail"
Write-Host "  Success rate:    $([math]::Round($success / [math]::Max(1, $total) * 100, 1))%"
Write-Host "  QPS:             $qps"
Write-Host ""
Write-Host "LATENCY (ms):"
Write-Host "  Avg:   $avg"
Write-Host "  P50:   $p50"
Write-Host "  P90:   $p90"
Write-Host "  P95:   $p95"
Write-Host "  P99:   $p99"
Write-Host "  Max:   $max"
Write-Host "========================================"
