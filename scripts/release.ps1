param([string]$Version, [int]$Code)

# 一键发布：改版本号 → release 构建 → 提交打 tag → 推送 → 建 GitHub Release
$ErrorActionPreference = 'Stop'
$proj = 'D:\works\app\superwaking'
Set-Location $proj

$PROXIES = @('http://127.0.0.1:6616', 'http://127.0.0.1:17890')

function Push-Ref([string]$ref) {
    git push origin $ref
    if ($LASTEXITCODE -eq 0) { return }
    foreach ($proxy in $PROXIES) {
        Write-Host "直连失败，尝试代理 $proxy"
        git -c "http.proxy=$proxy" push origin $ref
        if ($LASTEXITCODE -eq 0) { return }
    }
    throw "推送 $ref 失败：直连与代理均不可用"
}

$vp = 'version.properties'
$cur = Get-Content $vp
$curName = (($cur | Where-Object { $_ -match '^versionName=' }) -replace '^versionName=', '')
$curCode = [int]((($cur | Where-Object { $_ -match '^versionCode=' }) -replace '^versionCode=', ''))

if (-not $Version) {
    $p = $curName -split '\.'
    $p[-1] = [string]([int]$p[-1] + 1)
    $Version = $p -join '.'
}
if (-not $Code) { $Code = $curCode + 1 }

"versionName=$Version`nversionCode=$Code" | Set-Content -Encoding ASCII $vp -NoNewline
Write-Host "版本 -> $Version (code $Code)"

& powershell -NoProfile -ExecutionPolicy Bypass -File "$proj\scripts\build.ps1" -Release
$apk = "$proj\dist\superwaking-$Version.apk"
if (-not (Test-Path $apk)) { throw "没有找到 $apk" }

git add version.properties
git -c user.name="openagent" -c user.email="agent@localhost" commit -q --allow-empty -m "release: v$Version ($Code)"
if (-not (git tag -l "v$Version")) { git tag "v$Version" }

Push-Ref 'main'
Push-Ref "v$Version"

gh release create "v$Version" $apk --title "v$Version" --notes "构建自 $((git rev-parse --short HEAD))"
if ($LASTEXITCODE -ne 0) {
    Write-Host "Release 创建失败，带代理重试"
    $env:HTTPS_PROXY = $PROXIES[0]
    gh release create "v$Version" $apk --title "v$Version" --notes "构建自 $((git rev-parse --short HEAD))"
}
if ($LASTEXITCODE -ne 0) { throw "创建 GitHub Release 失败（tag 已推送，可稍后手动 gh release create）" }

Write-Host "已发布：https://github.com/javaochen/superwaking/releases/tag/v$Version"
