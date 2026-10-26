param(
    [string]$KeyDirectory = 'D:\Files\Develop\Android\keystore'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$keyFile = Join-Path $KeyDirectory 'Key信息.txt'
$keyStore = Join-Path $KeyDirectory 'ZhangKey.jks'
$gradle = Join-Path $root 'gradlew.bat'
$outDir = Join-Path $root 'artifacts\release'
$log = Join-Path $outDir 'build.log'

if (!(Test-Path -LiteralPath $keyFile) -or !(Test-Path -LiteralPath $keyStore)) {
    throw "Signing files not found in $KeyDirectory"
}
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$credentials = @{}
Get-Content -LiteralPath $keyFile | ForEach-Object {
    if ($_ -match '^\[([^\]]+)\](.*)$') { $credentials[$Matches[1]] = $Matches[2] }
}
if (!$credentials.alias -or !$credentials.pw1 -or !$credentials.pw2) {
    throw 'Incomplete signing key information'
}

$env:TEMPLATE_KS_PATH = $keyStore
$env:TEMPLATE_KS_PASS = $credentials.pw1
$env:TEMPLATE_KEY_ALIAS = $credentials.alias
$env:TEMPLATE_KEY_PASS = $credentials.pw2
try {
    Push-Location $root
    try {
        & $gradle :app:assembleRelease --console=plain --no-daemon *> $log
        if ($LASTEXITCODE -ne 0) {
            Get-Content -LiteralPath $log -Tail 100
            throw "Release build failed with exit code $LASTEXITCODE"
        }
    } finally {
        Pop-Location
    }
} finally {
    Remove-Item Env:TEMPLATE_KS_PATH, Env:TEMPLATE_KS_PASS, Env:TEMPLATE_KEY_ALIAS, Env:TEMPLATE_KEY_PASS -ErrorAction SilentlyContinue
}

$metadata = Get-Content -LiteralPath (Join-Path $root 'app\build\outputs\apk\release\output-metadata.json') -Raw | ConvertFrom-Json
$version = $metadata.elements[0].versionName
$source = Join-Path $root 'app\build\outputs\apk\release\app-release.apk'
$target = Join-Path $outDir "MPFw-v$version.apk"
Copy-Item -LiteralPath $source -Destination $target -Force
$hash = (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash *$(Split-Path -Leaf $target)" | Set-Content -LiteralPath "$target.sha256" -Encoding ascii
Get-Content -LiteralPath $log -Tail 25
Write-Output "APK: $target"
Write-Output "SHA256: $hash"
