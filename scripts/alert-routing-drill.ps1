#requires -Version 5.1
# 注意：本文件必须以 **UTF-8 with BOM** 保存。Windows PowerShell 5.1 对无 BOM 的文件按系统 ANSI（本机 GBK）
# 解码，中文注释会被拆成非法字节并吞掉换行，报出一堆与真正原因无关的 ParseError（2026-11-25 踩过）。
<#
.SYNOPSIS
    告警路由与送达演练：起本地 Alertmanager + Prometheus + Webhook Sink，把「规则 firing → 按 severity 路由 →
    抑制 → 送达 → 恢复」整条链跑一遍并落盘证据。

.DESCRIPTION
    背景：2026-11-24 的三次演练证明的是「Prometheus 规则会 firing」，没有证明「有人会收到」——
    仓库里没有 Alertmanager 配置、没有接收人、没有送达证据（见 docs/operations/alert-routing.md §1）。
    2026-11-25 把路由配置与本地接收端补齐后，本脚本把剩下的「送达」做成一条可重复执行的命令。

    它验证的是**配置与链路**，不是人的手机：接收端是本地 Sink（scripts/alert-webhook-sink.mjs），
    证据标 LOCAL-SINK。真实渠道（IM/电话/邮箱）的确认必须由值班人自己看到消息后回填
    docs/ACCEPTANCE.md 的告警验收记录。

    验证项（每项 PASS/FAIL 并写入 -OutDir）：
      0) 工具链与配置语法：promtool check rules（生产 alerts.yml 25 条）+ amtool check-config（渲染后的路由）
      1) critical 路由：TravelAgentServerDown → oncall-critical，规则 firing 后 ≤120s 送达，
         且 payload 含 summary / severity / runbook_url
      2) 抑制：同实例的 TravelPlanOutcomeFailed（critical）被 TravelAgentServerDown 抑制，不单独通知
      3) warning 路由：TravelRouteProbeWarning → oncall-group
      4) info 路由：TravelRouteProbeInfo → daily-digest
      5) 兜底路由：漏打 severity 的 TravelRouteProbeUnlabeled → oncall-group（不被静默丢弃）
      6) 恢复：critical / warning 收到 status=resolved，通常需等分组间隔 5 分钟
      7) info 恢复：daily-digest 收到 status=resolved，通常需等分组间隔 30 分钟

    两种模式：
      -Mode drill（默认）：本地 Sink 收消息，全自动判定，零成本、不碰业务、对外无请求。
      -Mode synthetic：使用三个真实 webhook，逐路确认 critical / warning / info 的 firing 和 resolved 投递。
        最慢的 info 路由约需 30 分钟。值班人分别确认消息与接收时间。

    进程安全：只停本脚本启动的 PID 及其子树（taskkill /PID <pid> /T /F），不枚举其它 java/node/prometheus 进程。

.PARAMETER Mode
    drill（默认）或 synthetic。synthetic 需要先设置 ALERT_WEBHOOK_CRITICAL/WARNING/INFO 三个环境变量。

.PARAMETER AlertmanagerBin / AmtoolBin / PrometheusBin
    可执行文件路径。默认依次取环境变量 ALERTMANAGER_BIN / AMTOOL_BIN / PROMETHEUS_BIN，
    再退回 .tools 下的本地解包目录（见 docs/operations/alert-routing.md §3.1 的下载命令）。

.PARAMETER SinkPort
    本地 Sink 端口，默认 19099。

.PARAMETER AlertmanagerPort
    Alertmanager 监听端口，默认 19093。

.PARAMETER PrometheusPort
    演练用 Prometheus 监听端口，默认 19090。

.PARAMETER WaitSeconds
    等待首次 firing 送达的上限，默认 240 秒（warning 组的 group_wait 就是 60s，不能太小）。

.PARAMETER ResolveWaitSeconds
    等待 resolved 送达的上限，默认 1920 秒。恢复通知遵循生产路由的 group_interval。

.PARAMETER OutDir
    证据目录，默认 .evidence\alert-routing-<yyyyMMdd-HHmmss>。

.PARAMETER DryRun
    只检查参数、工具链与配置渲染/语法，不启动任何进程；配置检查失败时退出码为 3。

.EXAMPLE
    # 全链路演练（本地 Sink）
    powershell -ExecutionPolicy Bypass -File scripts\alert-routing-drill.ps1

.EXAMPLE
    # 真实渠道确认（先给三个 webhook，协调接收人及演练时间）
    $env:ALERT_WEBHOOK_CRITICAL='https://...'; $env:ALERT_WEBHOOK_WARNING='https://...'; $env:ALERT_WEBHOOK_INFO='https://...'
    powershell -ExecutionPolicy Bypass -File scripts\alert-routing-drill.ps1 -Mode synthetic

.NOTES
    退出码：0 全部 PASS；3 存在 FAIL 检查项（含 DryRun 的配置语法检查失败）；
    1 未预期异常或前置条件失败（工具缺失、端口被占用等）。
    证据目录结构：alertmanager.yml / prometheus.yml / rules*.yml / alerts.jsonl / deliveries/ /
                  sink.log / alertmanager.log / prometheus.log / checks.json / summary.md
#>
[CmdletBinding()]
param(
    [ValidateSet('drill', 'synthetic')]
    [string]$Mode = 'drill',
    [string]$AlertmanagerBin = '',
    [string]$AmtoolBin = '',
    [string]$PrometheusBin = '',
    [int]$SinkPort = 19099,
    [int]$AlertmanagerPort = 19093,
    [int]$PrometheusPort = 19090,
    [int]$WaitSeconds = 240,
    [int]$ResolveWaitSeconds = 1920,
    [string]$OutDir = '',
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'

$script:RepoRoot = Split-Path -Parent $PSScriptRoot
$script:Checks = New-Object System.Collections.ArrayList
$script:Procs = New-Object System.Collections.ArrayList
$script:ExitCode = 0
$script:LocalSink = ($Mode -eq 'drill')
$script:TFire = $null
$script:TResolve = $null
$script:SensitiveFiles = @()
$script:ProbeHoldSeconds = 10

function Write-Step([string]$title) {
    Write-Host ''
    Write-Host ('== ' + $title) -ForegroundColor Cyan
}
function Write-Info([string]$msg) { Write-Host ('        ' + $msg) -ForegroundColor DarkGray }
function Write-Warn([string]$msg) { Write-Host ('  WARN  ' + $msg) -ForegroundColor Yellow }
function Write-Utf8NoBom([string]$path, [string]$text) {
    $enc = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($path, $text, $enc)
}
function Add-Check([string]$id, [string]$name, [string]$status, [string]$detail) {
    [void]$script:Checks.Add([pscustomobject]@{ id = $id; name = $name; status = $status; detail = $detail })
    $color = 'Gray'
    if ($status -eq 'PASS') { $color = 'Green' }
    if ($status -eq 'FAIL') { $color = 'Red' }
    if ($status -eq 'SKIP') { $color = 'Yellow' }
    Write-Host ('  ' + $status + '  ' + $id + ' ' + $name + '：' + $detail) -ForegroundColor $color
}

function Resolve-Tool([string]$explicit, [string]$envName, [string]$fallback, [string]$displayName) {
    if (-not [string]::IsNullOrWhiteSpace($explicit)) {
        if (Test-Path $explicit) { return (Resolve-Path $explicit).Path }
        throw "指定的可执行文件不存在：$explicit"
    }
    $fromEnv = [Environment]::GetEnvironmentVariable($envName)
    if (-not [string]::IsNullOrWhiteSpace($fromEnv)) {
        if (Test-Path $fromEnv) { return (Resolve-Path $fromEnv).Path }
        throw "$envName 指向的文件不存在：$fromEnv"
    }
    $candidate = Join-Path $script:RepoRoot $fallback
    if (Test-Path $candidate) { return (Resolve-Path $candidate).Path }
    throw "找不到 $displayName。下载与放置方式见 docs/operations/alert-routing.md §3.1；也可用环境变量 $envName 指定路径。"
}

function Test-PortFree([int]$port) {
    $listening = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue
    return ($null -eq $listening)
}

function Start-OwnedProcess([string]$file, [string]$argLine, [string]$label, [string]$stdout, [string]$stderr) {
    $p = Start-Process -FilePath $file -ArgumentList $argLine -PassThru -WindowStyle Hidden `
        -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    [void]$script:Procs.Add([pscustomobject]@{ Label = $label; Process = $p })
    Write-Info ("{0} 启动：PID {1}" -f $label, $p.Id)
    return $p
}

function Stop-OwnedProcesses {
    for ($i = $script:Procs.Count - 1; $i -ge 0; $i--) {
        $entry = $script:Procs[$i]
        $p = $entry.Process
        try {
            if ($p -and -not $p.HasExited) {
                [void](Invoke-Native 'taskkill.exe' @('/PID', "$($p.Id)", '/T', '/F'))
                Write-Info ("{0} 已停止：PID {1}" -f $entry.Label, $p.Id)
            }
        } catch {
            Write-Warn ("停止 {0}（PID {1}）失败：{2}" -f $entry.Label, $p.Id, $_.Exception.Message)
        }
    }
}

# 原生命令（promtool / amtool / node / taskkill）会把进度写到 stderr。PS 5.1 在
# $ErrorActionPreference='Stop' 下会把 stderr 变成终止性错误（NativeCommandError），
# 所以统一走这个包装：局部放宽 EAP、合并两条流、显式拿退出码。
function Invoke-Native([string]$exe, [string[]]$argList) {
    $previous = $ErrorActionPreference
    $previousEncoding = [Console]::OutputEncoding
    $ErrorActionPreference = 'Continue'
    try {
        # 子进程（node / amtool / promtool）输出 UTF-8，而 PS 5.1 默认按控制台代码页（本机 GBK）解码，
        # 中文会被解成乱码并原样写进证据。这里显式按 UTF-8 解码，收尾恢复。
        [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
        $lines = & $exe @argList 2>&1
        $code = $LASTEXITCODE
    } finally {
        [Console]::OutputEncoding = $previousEncoding
        $ErrorActionPreference = $previous
    }
    return [pscustomobject]@{ ExitCode = $code; Output = (($lines | Out-String).Trim()) }
}

function Wait-HttpReady([string]$url, [int]$timeoutSec, [string]$label) {
    $deadline = (Get-Date).AddSeconds($timeoutSec)
    while ((Get-Date) -lt $deadline) {
        try {
            $r = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 3
            if ($r.StatusCode -eq 200) { return $true }
        } catch {
            # 未就绪：继续等
        }
        Start-Sleep -Milliseconds 500
    }
    Write-Warn ("{0} 在 {1}s 内未就绪：{2}" -f $label, $timeoutSec, $url)
    return $false
}

function Get-SinkDeliveries {
    $path = Join-Path $script:OutDir 'alerts.jsonl'
    if (-not (Test-Path $path)) { return @() }
    $out = @()
    foreach ($line in @(Get-Content -Path $path -Encoding UTF8)) {
        if ([string]::IsNullOrWhiteSpace($line)) { continue }
        try { $out += ($line | ConvertFrom-Json) } catch { Write-Warn 'alerts.jsonl 有一行无法解析，已跳过' }
    }
    return $out
}

function Get-DeliveryAlertNames($delivery) {
    if ($null -eq $delivery.alerts) { return @() }
    return @($delivery.alerts | ForEach-Object { $_.alertname })
}

function ConvertTo-UtcDateTime($value) {
    if ($value -is [datetime]) { return $value.ToUniversalTime() }
    if ($value -is [datetimeoffset]) { return $value.UtcDateTime }
    return [datetimeoffset]::Parse([string]$value, [Globalization.CultureInfo]::InvariantCulture).UtcDateTime
}

function Get-DeliveryTime($delivery) {
    return ConvertTo-UtcDateTime $delivery.receivedAt
}

function Wait-Until([scriptblock]$Condition, [int]$timeoutSec, [string]$label) {
    $deadline = (Get-Date).AddSeconds($timeoutSec)
    while ((Get-Date) -lt $deadline) {
        if (& $Condition) { return $true }
        Start-Sleep -Milliseconds 1000
    }
    Write-Warn ("等待超时（{0}s）：{1}" -f $timeoutSec, $label)
    return $false
}

function Invoke-Json([string]$method, [string]$url, [string]$body) {
    $params = @{ Uri = $url; Method = $method; UseBasicParsing = $true; TimeoutSec = 15 }
    if (-not [string]::IsNullOrWhiteSpace($body)) {
        $params['ContentType'] = 'application/json'
        $params['Body'] = [System.Text.Encoding]::UTF8.GetBytes($body)
    }
    return Invoke-WebRequest @params
}

# ---------------------------------------------------------------- 演练用的 Prometheus 配置与规则

function New-PrometheusConfig([string]$alertmanagerTarget) {
    return @"
# 由 scripts/alert-routing-drill.ps1 生成：只在演练期使用，不是生产抓取配置。
global:
  scrape_interval: 5s
  evaluation_interval: 5s
  external_labels:
    cluster: alert-routing-drill
rule_files:
  - rules.yml
alerting:
  alertmanagers:
    - timeout: 10s
      static_configs:
        - targets: ['$alertmanagerTarget']
scrape_configs: []
"@
}

function New-DrillRules([string]$expr) {
    # 同一条规则文件生成 firing / resolved 两版：resolved 版把表达式换成恒空（vector(1) > 2），
    # 这样 Post /-/reload 后告警原样消失，走的是 Prometheus 的"恢复"路径而不是伪造状态。
    return @"
# 由 scripts/alert-routing-drill.ps1 生成：合成告警，非真实故障。
groups:
  - name: alert-routing-drill
    interval: 5s
    rules:
      - alert: TravelAgentServerDown
        expr: $expr
        for: ${script:ProbeHoldSeconds}s
        labels:
          severity: critical
          instance: 'drill-travel-agent:18088'
          service: travel-agent
        annotations:
          summary: '路由演练：后端整体不可用（合成 critical，非真实故障）'
          description: '由 alert-routing-drill.ps1 注入，用于验证 critical 路由、送达与抑制源。'
          runbook_url: 'https://github.com/Lukas-Ga06/-/blob/main/docs/operations/runbook.md'

      - alert: TravelPlanOutcomeFailed
        expr: $expr
        for: 10s
        labels:
          severity: critical
          instance: 'drill-travel-agent:18088'
          service: travel-agent
        annotations:
          summary: '路由演练：应被 TravelAgentServerDown 抑制（合成告警）'
          description: '与抑制源同 instance；若它单独出现在 critical 通知里，说明 inhibit_rules 没生效。'
          runbook_url: 'https://github.com/Lukas-Ga06/-/blob/main/docs/operations/runbook.md'

      - alert: TravelRouteProbeWarning
        expr: $expr
        for: 10s
        labels:
          severity: warning
          instance: 'drill-travel-agent:18088'
          service: travel-agent
        annotations:
          summary: '路由演练：warning 通道（合成告警，非真实故障）'
          description: '验证 severity=warning 进 oncall-group，且 group_wait 为 1m。'
          runbook_url: 'https://github.com/Lukas-Ga06/-/blob/main/docs/operations/runbook.md'

      - alert: TravelRouteProbeInfo
        expr: $expr
        for: 10s
        labels:
          severity: info
          instance: 'drill-travel-agent:18088'
          service: travel-agent
        annotations:
          summary: '路由演练：info 日报通道（合成告警）'
          description: '验证 severity=info 的触发与恢复通知均进入 daily-digest。'
          runbook_url: 'https://github.com/Lukas-Ga06/-/blob/main/docs/operations/runbook.md'

      - alert: TravelRouteProbeUnlabeled
        expr: $expr
        for: 10s
        labels:
          instance: 'drill-travel-agent:18088'
          service: travel-agent
        annotations:
          summary: '路由演练：漏打 severity 的告警（合成）'
          description: '验证兜底路由：新规则忘写 severity 时进值班群，而不是被静默丢弃。'
          runbook_url: 'https://github.com/Lukas-Ga06/-/blob/main/docs/operations/runbook.md'
"@
}

# ---------------------------------------------------------------- 渲染 + 语法校验

function Invoke-AmConfigRender([string]$outFile) {
    $node = (Get-Command node -ErrorAction SilentlyContinue)
    if (-not $node) { throw '找不到 node（渲染脚本需要 Node 18+）。' }
    $render = Join-Path $script:RepoRoot 'scripts/render-alertmanager-config.mjs'
    if (-not (Test-Path $render)) { throw "找不到渲染脚本：$render" }
    $run = Invoke-Native $node.Path @($render, '-Out', $outFile)
    if ($script:LocalSink) {
        foreach ($line in ($run.Output -split "`r?`n")) { if (-not [string]::IsNullOrWhiteSpace($line)) { Write-Info $line } }
    }
    if ($run.ExitCode -ne 0) { throw "渲染 Alertmanager 配置失败（exit $($run.ExitCode)）" }
}

function Invoke-AmtoolCheck([string]$configFile) {
    $run = Invoke-Native $script:Amtool @('check-config', $configFile)
    return [pscustomobject]@{ Ok = ($run.ExitCode -eq 0); Text = $run.Output }
}

function New-SensitiveFile {
    $path = (New-TemporaryFile).FullName
    $script:SensitiveFiles += $path
    return $path
}

function Get-ProbeDeliveryCount([string[]]$logs, [string]$alertName, [string]$receiver) {
    $hits = @(Select-String -LiteralPath $logs -Pattern 'Notify success' -SimpleMatch -ErrorAction SilentlyContinue)
    $receiverPattern = '(?:^|\s)receiver="?'+ [regex]::Escape($receiver) + '"?(?:\s|$)'
    return @($hits | Where-Object { $_.Line.Contains($alertName) -and $_.Line -match $receiverPattern }).Count
}

# ---------------------------------------------------------------- 主流程

try {
    if ([string]::IsNullOrWhiteSpace($OutDir)) {
        $OutDir = Join-Path $script:RepoRoot ('.evidence/alert-routing-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
    }
    $script:OutDir = $OutDir
    if (-not (Test-Path $script:OutDir)) { [void](New-Item -ItemType Directory -Path $script:OutDir -Force) }

    Write-Host ''
    Write-Host '告警路由与送达演练（drill 模式证据为 LOCAL-SINK，不等于真实渠道已送达）' -ForegroundColor White
    Write-Info ("模式：{0} ｜ 证据目录：{1}" -f $Mode, $script:OutDir)

    # ---- 0) 工具链
    Write-Step '0/8 工具链与配置语法'
    $script:Amtool = Resolve-Tool $AmtoolBin 'AMTOOL_BIN' '.tools/alertmanager/alertmanager-0.28.1.windows-amd64/amtool.exe' 'amtool'
    $amBin = Resolve-Tool $AlertmanagerBin 'ALERTMANAGER_BIN' '.tools/alertmanager/alertmanager-0.28.1.windows-amd64/alertmanager.exe' 'alertmanager'
    $promBin = Resolve-Tool $PrometheusBin 'PROMETHEUS_BIN' '.tools/prometheus/prometheus-3.16.0.windows-amd64/prometheus.exe' 'prometheus'
    $promtool = Join-Path (Split-Path -Parent $promBin) 'promtool.exe'
    if (-not (Test-Path $promtool)) { throw "找不到 promtool.exe（应与 prometheus.exe 同目录）：$promtool" }
    Write-Info ("amtool = {0}" -f $script:Amtool)
    Write-Info ("alertmanager = {0}" -f $amBin)
    Write-Info ("prometheus = {0}" -f $promBin)

    # 生产规则文件本身要能被同版本 Prometheus 解析（25 条规则，语法错会让整条告警链静默失效）。
    # alerts.yml 顶层是 PrometheusRule CRD（apiVersion/kind/spec），裸 Prometheus 只认 groups: ——
    # 先抽出 spec.groups 再校验；这一步以前靠手抄，少抄一条就是一条永久静默的告警。
    $extractedRules = Join-Path $script:OutDir 'alerts-rules.yml'
    $extractRun = Invoke-Native (Get-Command node).Path @((Join-Path $script:RepoRoot 'scripts/alerts-rules-extract.mjs'), '-Out', $extractedRules)
    $rulesText = $extractRun.Output
    $rulesOk = $false
    if ($extractRun.ExitCode -eq 0) {
        $rulesCheck = Invoke-Native $promtool @('check', 'rules', $extractedRules)
        $rulesText = ($rulesText + "`r`n" + $rulesCheck.Output).Trim()
        $rulesOk = ($rulesCheck.ExitCode -eq 0) -and ($rulesText -notmatch 'FAILED')
    }
    Add-Check 'C0a' '生产告警规则（抽出 spec.groups 后）可被 Prometheus 解析' $(if ($rulesOk) { 'PASS' } else { 'FAIL' }) ($rulesText -replace "`r?`n", ' ')
    Write-Utf8NoBom (Join-Path $script:OutDir 'promtool-check-rules.log') ($rulesText + "`r`n")

    # ---- 1) 渲染 Alertmanager 配置
    Write-Step '1/8 渲染 Alertmanager 配置'
    $amConfig = if ($script:LocalSink) { Join-Path $script:OutDir 'alertmanager.yml' } else { New-SensitiveFile }
    if ($script:LocalSink) {
        $sinkUrl = "http://127.0.0.1:$SinkPort/alert"
        $env:ALERT_WEBHOOK_CRITICAL = $sinkUrl
        $env:ALERT_WEBHOOK_WARNING = $sinkUrl
        $env:ALERT_WEBHOOK_INFO = $sinkUrl
        Write-Info ("三个 receiver 全指向本地 Sink：{0}" -f $sinkUrl)
    } else {
        foreach ($name in @('ALERT_WEBHOOK_CRITICAL', 'ALERT_WEBHOOK_WARNING', 'ALERT_WEBHOOK_INFO')) {
            if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
                throw "synthetic 模式需要 $name（真实 webhook）；见 docs/operations/alert-routing.md §3.2。"
            }
        }
        Write-Info '三个 receiver 使用环境变量里的真实 webhook（脚本不打印 URL 明文）'
    }
    Invoke-AmConfigRender $amConfig
    $amtoolResult = Invoke-AmtoolCheck $amConfig
    $configResult = if ($script:LocalSink) { $amtoolResult.Text } else { "check-config OK=$($amtoolResult.Ok)" }
    Add-Check 'C0b' '渲染后的 Alertmanager 配置通过 check-config' $(if ($amtoolResult.Ok) { 'PASS' } else { 'FAIL' }) ($configResult -replace "`r?`n", ' ')
    Write-Utf8NoBom (Join-Path $script:OutDir 'amtool-check-config.log') ($configResult + "`r`n")

    if ($DryRun) {
        Write-Step 'DryRun：跳过启动进程'
        $script:ExitCode = if ($rulesOk -and $amtoolResult.Ok) { 0 } else { 3 }
        exit $script:ExitCode
    }

    # ---- 2) 端口与工具自检
    Write-Step '2/8 端口可用性'
    # synthetic 模式只用 Alertmanager：Sink 与演练 Prometheus 不启动，也就不该因为它们被占用而拒绝执行
    # （本地 Sink 可能正开着收别的演练消息）。
    $portsToCheck = @(@{ Port = $AlertmanagerPort; Name = 'Alertmanager'; Param = '-AlertmanagerPort' })
    if ($Mode -eq 'drill') {
        $portsToCheck += @{ Port = $PrometheusPort; Name = 'Prometheus（演练实例）'; Param = '-PrometheusPort' }
        $portsToCheck += @{ Port = $SinkPort; Name = '本地 Sink'; Param = '-SinkPort' }
    }
    foreach ($pair in $portsToCheck) {
        if (-not (Test-PortFree $pair.Port)) {
            throw ("端口 {0} 已被占用（{1}）；换端口重跑，例：{2} 19xxx" -f $pair.Port, $pair.Name, $pair.Param)
        }
        Write-Info ("{0} 端口 {1} 空闲" -f $pair.Name, $pair.Port)
    }

    if ($Mode -eq 'drill') {
        $promConfig = Join-Path $script:OutDir 'prometheus.yml'
        $rulesFiring = Join-Path $script:OutDir 'rules-firing.yml'
        $rulesResolved = Join-Path $script:OutDir 'rules-resolved.yml'
        $rulesLive = Join-Path $script:OutDir 'rules.yml'
        Write-Utf8NoBom $promConfig (New-PrometheusConfig ("127.0.0.1:$AlertmanagerPort"))
        Write-Utf8NoBom $rulesFiring (New-DrillRules 'vector(1)')
        Write-Utf8NoBom $rulesResolved (New-DrillRules 'vector(1) > 2')
        Copy-Item -LiteralPath $rulesFiring -Destination $rulesLive -Force
        $promRun = Invoke-Native $promtool @('check', 'config', $promConfig)
        $promText = $promRun.Output
        Write-Utf8NoBom (Join-Path $script:OutDir 'promtool-check-config.log') ($promText + "`r`n")
        Add-Check 'C0c' '演练用 Prometheus 配置通过 promtool check config' $(if ($promRun.ExitCode -eq 0) { 'PASS' } else { 'FAIL' }) ($promText -replace "`r?`n", ' ')

        # ---- 3) 启动 Sink + Alertmanager + Prometheus
        Write-Step '3/8 启动 Sink / Alertmanager / Prometheus'
        $sinkScript = Join-Path $script:RepoRoot 'scripts/alert-webhook-sink.mjs'
        [void](Start-OwnedProcess (Get-Command node).Source "`"$sinkScript`" --out `"$($script:OutDir)`" --port $SinkPort" 'webhook-sink' `
                (Join-Path $script:OutDir 'sink.log') (Join-Path $script:OutDir 'sink.err.log'))
        [void](Start-OwnedProcess $amBin "--config.file=`"$amConfig`" --storage.path=`"$((Join-Path $script:OutDir 'am-data'))`" --web.listen-address=127.0.0.1:$AlertmanagerPort --cluster.listen-address= --log.level=debug" 'alertmanager' `
                (Join-Path $script:OutDir 'alertmanager.log') (Join-Path $script:OutDir 'alertmanager.err.log'))
        [void](Start-OwnedProcess $promBin "--config.file=`"$promConfig`" --storage.tsdb.path=`"$((Join-Path $script:OutDir 'prom-data'))`" --web.listen-address=127.0.0.1:$PrometheusPort --web.enable-lifecycle --log.level=info" 'prometheus' `
                (Join-Path $script:OutDir 'prometheus.log') (Join-Path $script:OutDir 'prometheus.err.log'))

        $sinkReady = Wait-HttpReady "http://127.0.0.1:$SinkPort/healthz" 20 '本地 Sink'
        $amReady = Wait-HttpReady "http://127.0.0.1:$AlertmanagerPort/-/ready" 40 'Alertmanager'
        $promReady = Wait-HttpReady "http://127.0.0.1:$PrometheusPort/-/ready" 40 'Prometheus'
        Add-Check 'C0d' '三个进程按顺序就绪' $(if ($sinkReady -and $amReady -and $promReady) { 'PASS' } else { 'FAIL' }) ("sink={0} alertmanager={1} prometheus={2}" -f $sinkReady, $amReady, $promReady)
        if (-not ($sinkReady -and $amReady -and $promReady)) {
            throw '本地进程没有全部就绪，见证据目录里的 *.log / *.err.log'
        }

        # ---- 4) 等规则 firing
        Write-Step '4/8 等待合成告警 firing（for: 10s）'
        $script:TFire = $null
        $fireOk = Wait-Until {
            try {
                $resp = Invoke-RestMethod -Uri "http://127.0.0.1:$PrometheusPort/api/v1/alerts" -TimeoutSec 3
                foreach ($alert in @($resp.data.alerts)) {
                    if ($alert.labels.alertname -eq 'TravelAgentServerDown' -and $alert.state -eq 'firing') {
                        $script:TFire = (ConvertTo-UtcDateTime $alert.activeAt).AddSeconds($script:ProbeHoldSeconds)
                        return $true
                    }
                }
            } catch { }
            return $false
        } 60 '规则进入 firing'
        if ($fireOk) { Write-Info ("TravelAgentServerDown 于 {0:HH:mm:ss} UTC 进入 firing" -f $script:TFire) }
        Add-Check 'C0e' '合成规则从 pending 进入 firing' $(if ($fireOk) { 'PASS' } else { 'FAIL' }) ($(if ($fireOk) { 'Prometheus /api/v1/alerts 观察到 state=firing' } else { '60s 内没有观察到 firing' }))

        # ---- 5) 等四路 firing 送达
        Write-Step '5/8 等待 firing 通知送达（warning / 兜底组 group_wait=1m）'
        $expectedAlertNames = @('TravelAgentServerDown', 'TravelRouteProbeWarning', 'TravelRouteProbeInfo', 'TravelRouteProbeUnlabeled')
        $deliverOk = Wait-Until {
            $seen = @{}
            foreach ($d in (Get-SinkDeliveries)) {
                if ($d.status -ne 'firing') { continue }
                foreach ($n in (Get-DeliveryAlertNames $d)) { $seen[$n] = $true }
            }
            foreach ($n in $expectedAlertNames) { if (-not $seen.ContainsKey($n)) { return $false } }
            return $true
        } $WaitSeconds '四路 firing 通知送达'
        Add-Check 'C0f' '四路 firing 通知全部到达本地 Sink' $(if ($deliverOk) { 'PASS' } else { 'FAIL' }) ("已收 {0} 条 delivery（上限 {1}s）" -f (@(Get-SinkDeliveries).Count), $WaitSeconds)

        # ---- 6) 判定 routing / 抑制 / 字段
        Write-Step '6/8 判定：severity 路由、抑制、通知字段、送达延迟'
        $all = @(Get-SinkDeliveries)
        $firing = @($all | Where-Object { $_.status -eq 'firing' })
        $resolved = @($all | Where-Object { $_.status -eq 'resolved' })

        $critical = @($firing | Where-Object { $_.receiver -eq 'oncall-critical' })
        $criticalNames = @()
        foreach ($d in $critical) { $criticalNames += (Get-DeliveryAlertNames $d) }
        $criticalDown = @($critical | Where-Object { (Get-DeliveryAlertNames $_) -contains 'TravelAgentServerDown' })
        $criticalFieldOk = $false
        $criticalLatency = $null
        if ($criticalDown.Count -gt 0) {
            $first = $criticalDown[0]
            $alert = @($first.alerts | Where-Object { $_.alertname -eq 'TravelAgentServerDown' })[0]
            $criticalFieldOk = ($alert.severity -eq 'critical') -and $alert.hasSummary -and $alert.hasRunbookUrl
            if ($script:TFire) {
                $criticalLatency = [math]::Round(((Get-DeliveryTime $first) - $script:TFire.ToUniversalTime()).TotalSeconds, 1)
            }
        }
        $latencyOk = ($null -ne $criticalLatency) -and ($criticalLatency -ge 0) -and ($criticalLatency -le 120)
        Add-Check 'C1' 'critical 路由到 oncall-critical 并在 120s 内送达' `
            $(if ($criticalDown.Count -gt 0 -and $latencyOk -and $criticalFieldOk) { 'PASS' } else { 'FAIL' }) `
            ("receiver=oncall-critical；送达延迟={0}s；summary/severity/runbook_url={1}" -f $criticalLatency, $(if ($criticalFieldOk) { '齐全' } else { '缺失' }))

        $inhibitedSeen = @($firing | Where-Object { (Get-DeliveryAlertNames $_) -contains 'TravelPlanOutcomeFailed' })
        $inhibitOk = ($inhibitedSeen.Count -eq 0) -and ($criticalNames -notcontains 'TravelPlanOutcomeFailed')
        Add-Check 'C2' '抑制规则生效（同实例 critical 不重复通知）' $(if ($inhibitOk) { 'PASS' } else { 'FAIL' }) `
            $(if ($inhibitOk) { 'TravelPlanOutcomeFailed 未出现在任何通知里' } else { '被抑制的告警仍被通知，核查 inhibit_rules.equal' })

        $warning = @($firing | Where-Object { $_.receiver -eq 'oncall-group' -and ((Get-DeliveryAlertNames $_) -contains 'TravelRouteProbeWarning') })
        Add-Check 'C3' 'warning 路由到 oncall-group' $(if ($warning.Count -gt 0) { 'PASS' } else { 'FAIL' }) ("命中 {0} 条" -f $warning.Count)

        $info = @($firing | Where-Object { $_.receiver -eq 'daily-digest' -and ((Get-DeliveryAlertNames $_) -contains 'TravelRouteProbeInfo') })
        Add-Check 'C4' 'info 路由到 daily-digest' $(if ($info.Count -gt 0) { 'PASS' } else { 'FAIL' }) ("命中 {0} 条" -f $info.Count)

        $fallback = @($firing | Where-Object { $_.receiver -eq 'oncall-group' -and ((Get-DeliveryAlertNames $_) -contains 'TravelRouteProbeUnlabeled') })
        Add-Check 'C7' '漏打 severity 的告警走兜底路由（进值班群）' $(if ($fallback.Count -gt 0) { 'PASS' } else { 'FAIL' }) ("命中 {0} 条" -f $fallback.Count)

        # ---- 7) 恢复路径
        Write-Step '7/8 恢复路径：规则恒空后 Post /-/reload，等 resolved'
        Copy-Item -LiteralPath $rulesResolved -Destination $rulesLive -Force
        $reloadOk = $false
        $script:TResolve = Get-Date
        try {
            $reload = Invoke-Json 'POST' "http://127.0.0.1:$PrometheusPort/-/reload" $null
            $reloadOk = ($reload.StatusCode -eq 200)
        } catch {
            Write-Warn ('Post /-/reload 失败：' + $_.Exception.Message)
        }
        Write-Info ("Prometheus reload：{0}" -f $(if ($reloadOk) { '200' } else { '失败' }))
        # Alertmanager 的 group_interval（critical / warning 组 5m，info 组 30m）同时约束恢复通知：
        # 刚发过 firing 的组，resolved 要等 group_interval 到点才会外发。默认最多等 1920 秒
        #（32 分钟），并把实测延迟写进证据 —— 这是聚合语义，不是丢消息。
        $resolvedWaitOk = Wait-Until {
            $r = @((Get-SinkDeliveries) | Where-Object { $_.status -eq 'resolved' })
            return ($r.Count -ge 4)
        } $ResolveWaitSeconds 'critical / warning / info / 兜底四条 resolved 送达'
        if (-not $resolvedWaitOk) {
            Add-Check 'C5a' 'resolved 在等待上限内收齐' 'FAIL' ("等待超时（{0}s）：critical / warning / info / 兜底四条 resolved 未全部送达" -f $ResolveWaitSeconds)
        }

        $allResolved = @((Get-SinkDeliveries) | Where-Object { $_.status -eq 'resolved' })
        $critResolved = @($allResolved | Where-Object { $_.receiver -eq 'oncall-critical' -and ((Get-DeliveryAlertNames $_) -contains 'TravelAgentServerDown') })
        $warnResolved = @($allResolved | Where-Object { $_.receiver -eq 'oncall-group' -and ((Get-DeliveryAlertNames $_) -contains 'TravelRouteProbeWarning') })
        $resolveLatency = $null
        if ($critResolved.Count -gt 0) {
            $resolveLatency = [math]::Round(((Get-DeliveryTime $critResolved[0]) - $script:TResolve.ToUniversalTime()).TotalSeconds, 1)
        }
        $resolveOk = $reloadOk -and ($null -ne $resolveLatency) -and ($resolveLatency -ge 0)
        Add-Check 'C5' 'critical / warning 收到 resolved' $(if ($resolveOk -and $warnResolved.Count -gt 0) { 'PASS' } else { 'FAIL' }) `
            ("critical resolved={0} 条；warning resolved={1} 条；reload→critical resolved 实测 {2}s" -f $critResolved.Count, $warnResolved.Count, $resolveLatency)

        $infoResolved = @($allResolved | Where-Object { $_.receiver -eq 'daily-digest' })
        Add-Check 'C6' 'info 收到 resolved' $(if ($infoResolved.Count -gt 0) { 'PASS' } else { 'FAIL' }) ("daily-digest resolved={0} 条" -f $infoResolved.Count)

        $fallbackResolved = @($allResolved | Where-Object { $_.receiver -eq 'oncall-group' -and ((Get-DeliveryAlertNames $_) -contains 'TravelRouteProbeUnlabeled') })
        Add-Check 'C8' '漏打 severity 的兜底告警收到 resolved（oncall-group）' $(if ($fallbackResolved.Count -gt 0) { 'PASS' } else { 'FAIL' }) ("oncall-group 兜底 resolved={0} 条" -f $fallbackResolved.Count)
    }
    else {
        # ---- synthetic：用真实 webhook 验证 Alertmanager 能送到真实端点
        Write-Step '2/4 启动 Alertmanager（真实 webhook）'
        if (-not (Test-PortFree $AlertmanagerPort)) { throw "端口 $AlertmanagerPort 已被占用" }
        $amLogs = @((New-SensitiveFile), (New-SensitiveFile))
        $dataPath = Join-Path $script:OutDir 'am-data'
        $argsLine = '--config.file="{0}" --storage.path="{1}" --web.listen-address=127.0.0.1:{2} --cluster.listen-address= --log.level=debug' -f $amConfig, $dataPath, $AlertmanagerPort
        [void](Start-OwnedProcess $amBin $argsLine 'alertmanager' $amLogs[0] $amLogs[1])
        $amReady = Wait-HttpReady "http://127.0.0.1:$AlertmanagerPort/-/ready" 40 'Alertmanager'
        Add-Check 'S1' 'Alertmanager 使用真实路由配置启动' $(if ($amReady) { 'PASS' } else { 'FAIL' }) "ready=$amReady"
        if (-not $amReady) { throw 'Alertmanager 未就绪，请检查配置和监听端口' }

        Write-Step '3/4 注入三种级别的合成告警'
        $amApi = "http://127.0.0.1:$AlertmanagerPort/api/v2/alerts"
        $instance = 'alert-routing-verify-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
        $startsAt = [DateTime]::UtcNow.AddSeconds(-2).ToString('o')
        $expiresAt = [DateTime]::UtcNow.AddSeconds($WaitSeconds + 30).ToString('o')
        $routes = [ordered]@{ critical = 'oncall-critical'; warning = 'oncall-group'; info = 'daily-digest' }
        $probes = foreach ($severity in $routes.Keys) {
            @{
                labels = @{ alertname = "TravelSyntheticProbe-$severity"; severity = $severity; instance = $instance; service = 'travel-agent' }
                annotations = @{
                    summary = "值班路由演练：合成 $severity 告警"
                    description = "核对编号 $instance 的送达和恢复时间。"
                    runbook_url = 'https://github.com/Lukas-Ga06/-/blob/main/docs/operations/runbook.md'
                }
                startsAt = $startsAt
                endsAt = $expiresAt
                generatorURL = 'https://github.com/Lukas-Ga06/-/blob/main/scripts/alert-routing-drill.ps1'
            }
        }
        $push = Invoke-Json 'POST' $amApi (ConvertTo-Json -InputObject $probes -Depth 6 -Compress)
        Add-Check 'S2' 'Alertmanager 接受合成告警' $(if ($push.StatusCode -eq 200) { 'PASS' } else { 'FAIL' }) "HTTP $($push.StatusCode)"

        Write-Step '4/4 核对三个接收端的 firing 和 resolved'
        [void](Wait-Until {
            foreach ($probe in $probes) {
                if ((Get-ProbeDeliveryCount $amLogs $probe.labels.alertname $routes[$probe.labels.severity]) -lt 1) { return $false }
            }
            return $true
        } $WaitSeconds '三路 firing 投递')
        $fired = @{}
        foreach ($probe in $probes) {
            $severity = $probe.labels.severity
            $receiver = $routes[$severity]
            $fired[$severity] = (Get-ProbeDeliveryCount $amLogs $probe.labels.alertname $receiver) -eq 1
            Add-Check "S3-$severity" "$severity firing 投递" $(if ($fired[$severity]) { 'PASS' } else { 'FAIL' }) "receiver=$receiver；编号=$instance"
            $probe.endsAt = [DateTime]::UtcNow.AddSeconds(-1).ToString('o')
        }
        [void](Invoke-Json 'POST' $amApi (ConvertTo-Json -InputObject $probes -Depth 6 -Compress))
        if ($fired.Values -contains $true) {
            [void](Wait-Until {
                foreach ($probe in $probes) {
                    $severity = $probe.labels.severity
                    if ($fired[$severity] -and (Get-ProbeDeliveryCount $amLogs $probe.labels.alertname $routes[$severity]) -lt 2) { return $false }
                }
                return $true
            } $ResolveWaitSeconds '已发送告警的恢复投递')
        }
        foreach ($probe in $probes) {
            $severity = $probe.labels.severity
            $receiver = $routes[$severity]
            $resolved = $fired[$severity] -and (Get-ProbeDeliveryCount $amLogs $probe.labels.alertname $receiver) -eq 2
            $unexpected = @($routes.Values | Where-Object { $_ -ne $receiver -and (Get-ProbeDeliveryCount $amLogs $probe.labels.alertname $_) -gt 0 })
            Add-Check "S4-$severity" "$severity resolved 投递和路由隔离" $(if ($resolved -and $unexpected.Count -eq 0) { 'PASS' } else { 'FAIL' }) "receiver=$receiver；额外接收端数量=$($unexpected.Count)"
        }
    }

    # ---- 结果
    $failed = @($script:Checks | Where-Object { $_.status -eq 'FAIL' })
    $script:ExitCode = $(if ($failed.Count -eq 0) { 0 } else { 3 })
}
catch {
    Write-Host ''
    Write-Host ('演练中断：' + $_.Exception.Message) -ForegroundColor Red
    [void]$script:Checks.Add([pscustomobject]@{ id = 'X'; name = '演练执行'; status = 'FAIL'; detail = $_.Exception.Message })
    $script:ExitCode = 1
}
finally {
    if (-not $DryRun) {
        Write-Step '收尾：只停本脚本启动的进程'
        Stop-OwnedProcesses
    }
    foreach ($path in $script:SensitiveFiles) {
        try {
            Remove-Item -LiteralPath $path -Force
        } catch {
            Write-Warn "无法删除临时配置或日志，请清理 $path"
            $script:ExitCode = 1
        }
    }

    # ---- 写证据
    if (-not [string]::IsNullOrWhiteSpace($script:OutDir) -and (Test-Path $script:OutDir)) {
        $checksJson = @($script:Checks) | ConvertTo-Json -Depth 5
        Write-Utf8NoBom (Join-Path $script:OutDir 'checks.json') ($checksJson + "`r`n")

        $deliveries = @()
        if ($Mode -eq 'drill') { $deliveries = @(Get-SinkDeliveries) }
        $lines = New-Object System.Collections.ArrayList
        [void]$lines.Add('# 告警路由与送达演练证据（' + $Mode.ToUpper() + '）')
        [void]$lines.Add('')
        [void]$lines.Add('> 生成时间：' + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz') + ' ｜ 脚本：`scripts/alert-routing-drill.ps1` ｜ 退出码：' + $script:ExitCode)
        if ($Mode -eq 'drill') {
            [void]$lines.Add('> **LOCAL-SINK**：接收端是本地 Sink，证明的是「配置与链路正确」，不等于真实渠道（IM/电话/邮箱）已送达；')
            [void]$lines.Add('> 真实渠道确认必须由值班人看到消息后回填 `docs/ACCEPTANCE.md` 的告警验收记录。')
        }
        else {
            [void]$lines.Add('> **REAL-ENDPOINT**：使用环境变量里的真实 webhook；PASS 表示 Alertmanager 收到 HTTP 2xx，')
            [void]$lines.Add('> 「人收到了」仍需值班人确认。')
        }
        [void]$lines.Add('')
        [void]$lines.Add('## 1. 检查项')
        [void]$lines.Add('')
        [void]$lines.Add('| # | 检查 | 结果 | 说明 |')
        [void]$lines.Add('| --- | --- | --- | --- |')
        foreach ($c in $script:Checks) {
            [void]$lines.Add('| ' + $c.id + ' | ' + $c.name + ' | ' + $c.status + ' | ' + ($c.detail -replace '\|', '\|') + ' |')
        }
        [void]$lines.Add('')
        if ($Mode -eq 'drill') {
            [void]$lines.Add('## 2. 送达记录（本地 Sink 收到的时间顺序）')
            [void]$lines.Add('')
            [void]$lines.Add('| # | 收到时间（UTC） | receiver | status | 告警 |')
            [void]$lines.Add('| --- | --- | --- | --- | --- |')
            foreach ($d in $deliveries) {
                [void]$lines.Add('| ' + $d.seq + ' | ' + $d.receivedAt + ' | ' + $d.receiver + ' | ' + $d.status + ' | ' + ((Get-DeliveryAlertNames $d) -join ', ') + ' |')
            }
            [void]$lines.Add('')
            [void]$lines.Add('首次 firing 时间（UTC）：' + $(if ($script:TFire) { $script:TFire.ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ') } else { '(未观察到)' }))
            [void]$lines.Add('')
            if ($script:TResolve) {
                $firstResolved = @((Get-SinkDeliveries) | Where-Object { $_.status -eq 'resolved' }) | Sort-Object seq | Select-Object -First 1
                if ($firstResolved) {
                    $firstResolveLatency = [math]::Round(((Get-DeliveryTime $firstResolved) - $script:TResolve.ToUniversalTime()).TotalSeconds, 1)
                    [void]$lines.Add('reload → 首条 resolved 实测：' + $firstResolveLatency + ' s（随路由分组间隔）')
                    [void]$lines.Add('')
                }
            }
            [void]$lines.Add('## 3. 证据文件')
            [void]$lines.Add('')
            foreach ($f in @('alertmanager.yml', 'alerts-rules.yml', 'prometheus.yml', 'rules-firing.yml', 'rules-resolved.yml', 'alerts.jsonl',
                    'sink.log', 'sink.err.log', 'alertmanager.log', 'alertmanager.err.log',
                    'prometheus.log', 'prometheus.err.log', 'promtool-check-rules.log',
                    'amtool-check-config.log', 'promtool-check-config.log', 'checks.json')) {
                if (Test-Path (Join-Path $script:OutDir $f)) { [void]$lines.Add('- `' + $f + '`') }
            }
            if (Test-Path (Join-Path $script:OutDir 'deliveries')) { [void]$lines.Add('- `deliveries/`（每个 webhook POST 的原始 payload）') }
            [void]$lines.Add('')
            [void]$lines.Add('复跑：`powershell -ExecutionPolicy Bypass -File scripts\alert-routing-drill.ps1`')
        }
        else {
            [void]$lines.Add('## 2. 人工确认（必须由值班人填）')
            [void]$lines.Add('')
            [void]$lines.Add('| 级别 | 接收人 | firing 时间 | resolved 时间 | 脱敏消息 ID |')
            [void]$lines.Add('| --- | --- | --- | --- | --- |')
            foreach ($severity in @('critical', 'warning', 'info')) {
                [void]$lines.Add("| $severity |  |  |  |  |")
            }
        }
        $verdict = $(if ($script:ExitCode -eq 0) { 'PASS' } else { 'FAIL' })
        [void]$lines.Add('')
        [void]$lines.Add('**判定：' + $verdict + '**')
        Write-Utf8NoBom (Join-Path $script:OutDir 'summary.md') (($lines -join "`r`n") + "`r`n")
        Write-Host ''
        Write-Host ('证据：' + (Join-Path $script:OutDir 'summary.md')) -ForegroundColor Green
    }
}

exit $script:ExitCode
