<#
    公开仓库密钥体检（发布前 / 每次提交前跑一遍）

    做五件事：
      1. 看被跟踪的文件里有没有密钥类文件（jks / pkc8 / pem / keystore.properties / mapping …）；
      2. 看每个文本文件是不是真的以密文入库（git-crypt 覆盖面）——
         这一项专门防「.gitattributes 少写一个后缀，整份文件裸奔」；
      3. 扫明文入库的文件，找密钥特征串、外部地址、IPv4、长数字 ID；
      4. 给了 -Apk 时，把 APK 里的 dex 拆出来，用本机供热私钥的首段做比对，
         确认产物里没有可直接抄走的私钥明文；
      5. 反查：密文文件在库里不应该是明文，明文文件里不该出现端点。

    用法：
      powershell -ExecutionPolicy Bypass -File tools\check-no-secrets.ps1
      powershell -ExecutionPolicy Bypass -File tools\check-no-secrets.ps1 -Apk app\build\outputs\apk\release\app-release.apk

    结果：全部通过 exit 0；命中任意一条 exit 1，并列出问题项。
#>
param(
    [string]$Apk = "",
    [string]$SecretFile = "secrets\heatingpay_private_key.pkc8"
)

$ErrorActionPreference = "Stop"

if (-not (Get-Command git -ErrorAction SilentlyContinue)) {
    Write-Host "没有 git，跳过" -ForegroundColor Yellow
    exit 2
}

$root = (git rev-parse --show-toplevel).Trim()
Push-Location $root
$fail = @()
$warn = @()

# 明文入库是故意的文件（仓库门面、构建脚本、本脚本自己）
$plainByDesign = @(
    '.gitattributes', '.gitignore', 'app/.gitignore', 'README.md',
    'gradlew', 'gradlew.bat', 'LICENSE', 'NOTICE',
    'tools/check-no-secrets.ps1', 'tools/install-hooks.ps1'
)
# 二进制：不参与密文检查
$binarySuffix = '\.(png|jpg|jpeg|webp|ico|gif|jar|so|aar|apk|aab|zip|dex|ttf|otf|woff2?)$'
# 允许出现在明文里的外链（引用、更新源、系统 schema）
$urlAllow = '^(https?://)?(github\.com|api\.github\.com|raw\.githubusercontent\.com|gh-proxy\.com|hk\.gh-proxy\.com|ghproxy\.net|ditu\.amap\.com|schemas\.android\.com|www\.w3\.org|xmlns\.android\.com)(/|:|$)'

function Get-BlobHead([string]$rel, [int]$n = 24) {
    $tmp = Join-Path $env:TEMP ("blob_" + [Guid]::NewGuid().ToString("N").Substring(0, 8) + ".bin")
    $q = "git cat-file -p `":$rel`" > `"$tmp`" 2>nul"
    cmd /c $q
    if (-not (Test-Path -LiteralPath $tmp)) { return $null }
    $b = [System.IO.File]::ReadAllBytes($tmp)
    Remove-Item -LiteralPath $tmp -Force
    if ($b.Length -le 9) { return "" }
    return [System.Text.Encoding]::ASCII.GetString($b, 1, 8)
}

try {
    $tracked = @(git ls-files)

    # ── 1. 被跟踪的密钥类文件 ──
    $badNames = $tracked | Where-Object {
        $_ -match '\.(jks|keystore|jceks|bks|p12|pem|der|key|pkc8|req|b64)$' -or
        $_ -match 'keystore\.properties$' -or
        $_ -match 'key\.properties$' -or
        $_ -match '^secrets/' -or
        $_ -match 'mapping.*\.(txt|zip)$' -or
        $_ -match '^app/src/main/cpp/generated/'
    }
    if ($badNames) {
        $fail += "被跟踪的密钥类文件：" + ($badNames -join "、")
    }

    # ── 2. 密文覆盖面：文本文件必须真的是 GITCRYPT ──
    $leakPlain = @()
    foreach ($f in $tracked) {
        if ($f -match $binarySuffix) { continue }
        if ($plainByDesign -contains $f) { continue }
        $head = Get-BlobHead $f
        if ($null -eq $head) { continue }
        if ($head -ne "GITCRYPT") { $leakPlain += $f }
    }
    if ($leakPlain) {
        $fail += "明文入库（应为密文）：" + (($leakPlain | Select-Object -First 12) -join "、") +
                 $(if ($leakPlain.Count -gt 12) { " …共 $($leakPlain.Count) 个" } else { "" }) +
                 "；把这几个后缀补进 .gitattributes 后 git add --renormalize ."
    }

    # ── 3. 明文文件里的密钥特征 / 外部地址 / 长 ID ──
    $keyPatterns = @(
        'BEGIN [A-Z ]{0,20}PRIVATE KEY',
        'ghp_[A-Za-z0-9]{20,}',
        'github_pat_[A-Za-z0-9_]{20,}',
        'AKIA[0-9A-Z]{16}',
        'sk-[A-Za-z0-9]{24,}',
        'xox[baprs]-[A-Za-z0-9-]{10,}',
        'MII[BK][A-Za-z0-9+/]{60,}'
    )
    $plainFiles = @($tracked | Where-Object {
        ($plainByDesign -contains $_) -and
        ($_ -ne 'tools/check-no-secrets.ps1') -and
        ($_ -notmatch $binarySuffix)
    })
    foreach ($f in $plainFiles) {
        if (-not (Test-Path -LiteralPath $f)) { continue }
        if ((Get-Item -LiteralPath $f).Length -gt 2MB) { continue }
        $text = Get-Content -LiteralPath $f -Raw -ErrorAction SilentlyContinue
        if ($null -eq $text) { continue }
        foreach ($p in $keyPatterns) {
            if ($text -match $p) { $fail += "$f 命中密钥特征：$p" }
        }
        foreach ($m in [regex]::Matches($text, 'https?://[A-Za-z0-9\.\-/:%_=&?]+')) {
            $u = $m.Value -replace '^https?://', ''
            if ($u -notmatch $urlAllow) { $warn += "$f 里有外部地址：$($m.Value)" }
        }
        foreach ($m in [regex]::Matches($text, '\b\d{1,3}(\.\d{1,3}){3}(:\d{2,5})?\b')) {
            if ($m.Value -notmatch '^0\.0\.0\.0$') { $fail += "$f 里有 IP：$($m.Value)" }
        }
        foreach ($m in [regex]::Matches($text, '\b\d{15,}\b')) {
            $warn += "$f 里有长数字 ID：$($m.Value)"
        }
    }

    # ── 4. APK 的 dex 里有没有私钥明文 ──
    if ($Apk -ne "") {
        if (-not (Test-Path -LiteralPath $Apk)) {
            $fail += "APK 不存在：$Apk"
        } elseif (-not (Test-Path -LiteralPath $SecretFile)) {
            $warn += "本机没有 $SecretFile，第 4 项跳过"
        } else {
            $kraw = [System.IO.File]::ReadAllText((Resolve-Path -LiteralPath $SecretFile)).Trim()
            $body = ($kraw -split "`n" | Where-Object { $_ -notmatch '^-----' -and $_.Trim() -ne '' } | Select-Object -First 1)
            $probeLen = [Math]::Min(28, $body.Length)
            $probe = $body.Substring(0, $probeLen)

            $tmp = Join-Path $env:TEMP ("dexcheck_" + [Guid]::NewGuid().ToString("N").Substring(0, 8))
            New-Item -ItemType Directory -Force -Path $tmp | Out-Null
            Add-Type -AssemblyName System.IO.Compression.FileSystem
            $zip = [System.IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $Apk))
            try {
                foreach ($e in $zip.Entries) {
                    if ($e.FullName -like "classes*.dex") {
                        [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, (Join-Path $tmp $e.Name), $true)
                    }
                }
            } finally { $zip.Dispose() }

            $hit = @()
            Get-ChildItem $tmp -Filter *.dex | ForEach-Object {
                $txt = [System.Text.Encoding]::ASCII.GetString([System.IO.File]::ReadAllBytes($_.FullName))
                if ($txt.Contains($probe)) { $hit += $_.Name }
            }
            Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue
            if ($hit) {
                $fail += "APK 的 " + ($hit -join "、") + " 里能直接搜到供热私钥首段：下载包即可抄走私钥"
            }
        }
    }
} finally {
    Pop-Location
}

Write-Host ""
if ($warn.Count -gt 0) {
    Write-Host "提示：" -ForegroundColor Yellow
    $warn | ForEach-Object { Write-Host "  - $_" -ForegroundColor Yellow }
}
if ($fail.Count -gt 0) {
    Write-Host "不通过：" -ForegroundColor Red
    $fail | ForEach-Object { Write-Host "  - $_" -ForegroundColor Red }
    exit 1
}
Write-Host "通过：仓库与产物里没有发现密钥明文，也没有明文入库的文本文件" -ForegroundColor Green
exit 0
