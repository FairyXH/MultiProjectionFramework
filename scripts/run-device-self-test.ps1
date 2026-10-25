param(
    [string]$TargetTaskLabel = 'MPFw Probe a',
    [string]$Package = 'com.fairyxh.multiprojection'
)

$ErrorActionPreference = 'Stop'
$OutputEncoding = [System.Text.Encoding]::UTF8
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$root = Split-Path -Parent $PSScriptRoot
$reportPath = "/sdcard/Android/data/$Package/files/projection-self-test.json"
$results = @()

function Invoke-Adb([string[]]$arguments) {
    $output = & adb @arguments
    if ($LASTEXITCODE -ne 0) { throw "adb $($arguments[0]) failed: $output" }
    return $output
}

function Read-Ui {
    Invoke-Adb @('shell', 'uiautomator', 'dump', '/sdcard/mpfw-window.xml') | Out-Null
    return [xml]((Invoke-Adb @('shell', 'cat', '/sdcard/mpfw-window.xml')) -join "`n")
}

function Find-Node($xml, [string]$text, [string]$attribute = 'text') {
    return @($xml.SelectNodes('//node') | Where-Object { $_.GetAttribute($attribute) -eq $text })[0]
}

function Tap-Node($node) {
    if (!$node) { throw 'Expected UI node is missing' }
    $bounds = $node.GetAttribute('bounds')
    if ($bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { throw "Invalid bounds: $bounds" }
    $x = [int](($Matches[1] -as [int]) + ($Matches[3] -as [int])) / 2
    $y = [int](($Matches[2] -as [int]) + ($Matches[4] -as [int])) / 2
    Invoke-Adb @('shell', 'input', 'tap', [string][int]$x, [string][int]$y) | Out-Null
}

function Read-Records {
    $raw = & adb shell cat $reportPath 2>$null
    if ($LASTEXITCODE -ne 0 -or !$raw) { return @() }
    return @(($raw -join "`n") | ConvertFrom-Json)
}

function Run-Case([string]$caseName, [string]$selection) {
    $before = @(Read-Records).Count
    Invoke-Adb @('shell', 'appops', 'set', $Package, 'PROJECT_MEDIA', 'default') | Out-Null
    Invoke-Adb @('shell', 'am', 'force-stop', $Package) | Out-Null
    Invoke-Adb @('shell', 'am', 'start', '-n', "$Package/.ui.ProjectionSelfTestActivity",
        '-a', 'com.fairyxh.multiprojection.action.RUN_SELF_TEST', '--es', 'case', $caseName) | Out-Null
    Start-Sleep -Milliseconds 500
    $ui = Read-Ui
    $full = Find-Node $ui '整个屏幕'
    $single = Find-Node $ui '单个应用'
    if (!$full -and !$single) { throw "No MediaProjection consent dialog for $caseName" }

    $optionSelectable = $null
    if ($selection -eq 'single' -and !$single) {
        Tap-Node $full
        $ui = Read-Ui
        $single = Find-Node $ui '单个应用'
    }
    if ($selection -eq 'single') {
        $optionSelectable = $single -and $single.GetAttribute('enabled') -eq 'true'
        if ($optionSelectable -and $full) { Tap-Node $single; $ui = Read-Ui }
    }

    if ($selection -eq 'cancel' -or $optionSelectable -eq $false) {
        if ($optionSelectable -eq $false) { Invoke-Adb @('shell', 'input', 'keyevent', '4') | Out-Null; $ui = Read-Ui }
        Tap-Node (Find-Node $ui '取消')
    } else {
        Tap-Node (Find-Node $ui '开始')
        if ($selection -eq 'single') {
            Start-Sleep -Milliseconds 500
            $ui = Read-Ui
            Tap-Node (Find-Node $ui $TargetTaskLabel 'content-desc')
        }
    }

    $record = $null
    for ($i = 0; $i -lt 30; $i++) {
        Start-Sleep -Milliseconds 500
        $records = @(Read-Records)
        if ($records.Count -gt $before) { $record = $records[-1]; break }
    }
    $result = [ordered]@{
        case = $caseName
        selection = $selection
        optionSelectable = $optionSelectable
        reportWritten = $null -ne $record
        captureVerdict = if ($record) { $record.verdict } else { 'timeout' }
        scopeVerified = if ($record) { $record.scopeVerified } else { $false }
    }
    $script:results += [pscustomobject]$result
    Write-Output ([pscustomobject]$result)
}

Run-Case 'full' 'full'
Run-Case 'choice' 'single'
Run-Case 'fixed_choice' 'single'
Run-Case 'full' 'cancel'

$out = Join-Path $root 'artifacts\device-tests'
New-Item -ItemType Directory -Force $out | Out-Null
$file = Join-Path $out ("self-test-{0:yyyyMMdd-HHmmss}.json" -f (Get-Date))
[pscustomobject]@{
    package = $Package
    device = (Invoke-Adb @('get-serialno'))
    time = (Get-Date).ToString('o')
    cases = $results
} | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $file -Encoding utf8
Write-Output $file
