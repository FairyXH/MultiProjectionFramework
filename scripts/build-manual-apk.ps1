param(
    [string]$SdkRoot = $env:ANDROID_HOME,
    [string]$JdkRoot = 'C:\Program Files\Java\jdk-17',
    [string]$KeyDirectory = 'D:\Files\Develop\Android\keystore'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$out = Join-Path $root "artifacts\manual\build-$PID"
$classes = Join-Path $out 'classes'
$dex = Join-Path $out 'dex'
$tools = Join-Path $SdkRoot 'build-tools\37.0.0'
$androidJar = Join-Path $SdkRoot 'platforms\android-37.1\android.jar'
$apiJar = rg --files "$env:USERPROFILE\.gradle\caches" -g 'api-102.0.0-api.jar' | Select-Object -First 1
if (!$apiJar) { throw 'libxposed API 102 jar not found in Gradle cache' }
New-Item -ItemType Directory -Force $classes, $dex | Out-Null

function Invoke-Checked([string]$program, [string[]]$arguments) {
    & $program @arguments
    if ($LASTEXITCODE -ne 0) { throw "$program failed with exit code $LASTEXITCODE" }
}

$manifest = Join-Path $out 'AndroidManifest.xml'
$xml = [System.IO.File]::ReadAllText((Join-Path $root 'app\src\main\AndroidManifest.xml'))
$xml = $xml.Replace('<manifest xmlns:android=', '<manifest package="com.fairyxh.multiprojection" xmlns:android=')
[System.IO.File]::WriteAllText($manifest, $xml, [System.Text.UTF8Encoding]::new($false))
$resources = Join-Path $out 'compiled.zip'
$unsigned = Join-Path $out 'unsigned.apk'
$aligned = Join-Path $out 'aligned.apk'
$signed = Join-Path $root 'artifacts\manual\mpfw-current.apk'
Invoke-Checked (Join-Path $tools 'aapt2.exe') @('compile', '--dir', (Join-Path $root 'app\src\main\res'), '-o', $resources)
Invoke-Checked (Join-Path $tools 'aapt2.exe') @(
    'link', '-o', $unsigned, '--manifest', $manifest, '-I', $androidJar,
    '--min-sdk-version', '28', '--target-sdk-version', '37',
    '--version-code', '65', '--version-name', '1.6.5-manual',
    '--auto-add-overlay', '-R', $resources
)
$src = @(rg --files (Join-Path $root 'app\src\main\java') -g '*.java')
Invoke-Checked (Join-Path $JdkRoot 'bin\javac.exe') (@(
    '-encoding', 'UTF-8', '--release', '17', '-cp', "$androidJar;$apiJar", '-d', $classes
) + $src + (Join-Path $root 'tests\host-stubs\com\fairyxh\multiprojection\BuildConfig.java'))
$classFiles = @(Get-ChildItem $classes -Recurse -Filter '*.class' | ForEach-Object FullName)
Invoke-Checked (Join-Path $tools 'd8.bat') (@('--min-api', '28', '--lib', $androidJar, '--output', $dex) + $classFiles)
Invoke-Checked (Join-Path $JdkRoot 'bin\jar.exe') @(
    'uf', $unsigned, '-C', $dex, 'classes.dex',
    '-C', (Join-Path $root 'app\src\main\resources'), 'META-INF/xposed'
)
Invoke-Checked (Join-Path $tools 'zipalign.exe') @('-f', '-p', '4', $unsigned, $aligned)

$credentials = @{}
Get-Content -LiteralPath (Join-Path $KeyDirectory 'Key信息.txt') | ForEach-Object {
    if ($_ -match '^\[([^\]]+)\](.*)$') { $credentials[$Matches[1]] = $Matches[2] }
}
if (!$credentials.alias -or !$credentials.pw1 -or !$credentials.pw2) { throw 'Incomplete signing key information' }
$env:MPFW_STORE_PASS = $credentials.pw1
$env:MPFW_KEY_PASS = $credentials.pw2
try {
    Invoke-Checked (Join-Path $tools 'apksigner.bat') @(
        'sign', '--ks', (Join-Path $KeyDirectory 'ZhangKey.jks'),
        '--ks-key-alias', $credentials.alias, '--ks-pass', 'env:MPFW_STORE_PASS',
        '--key-pass', 'env:MPFW_KEY_PASS', '--out', $signed, $aligned
    )
} finally {
    Remove-Item Env:MPFW_STORE_PASS, Env:MPFW_KEY_PASS -ErrorAction SilentlyContinue
}
Invoke-Checked (Join-Path $tools 'apksigner.bat') @('verify', $signed)
Write-Output $signed
