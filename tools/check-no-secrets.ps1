<#
    公开仓库体检（发布前 / 每次提交前跑一遍）

    本仓库策略：源码明文入库，只有“指纹类”文件加密。这份脚本做四件事：
      1. 在库文件的类型白名单：只允许源码 / 配置 / 文档 / 图片 / 脚本类后缀，
         其它类型一律判红。用白名单而不是枚举敏感后缀，公开仓库里就不会出现
         关于本机私用材料文件名的任何描述；
      2. 该加密的那几个文件是不是真的密文（git-crypt 覆盖面）——
         这一项专门防「过滤规则被改坏，参数台账整份裸奔」；
      3. 把源码逐个当明文扫：密钥特征串、外部地址、IPv4、长数字 ID。
         源码明文之后，端点只要还写在 .kt 里，这一项就会红；
      4. 给了 -Apk 且给了 -Sample 时，把 APK 里的 dex 拆出来，
         用样本首段做比对，确认产物里没有可直接抄走的明文材料。

    用法：
      powershell -ExecutionPolicy Bypass -File tools\check-no-secrets.ps1
      powershell -ExecutionPolicy Bypass -File tools\check-no-secrets.ps1 -Apk app\build\outputs\apk\release\app-release.apk -Sample <本机某样本文件>

    结果：全部通过 exit 0；命中任意一条 exit 1，并列出问题项。
    .git/hooks/pre-commit 已指向本脚本，提交前会自动跑（见 tools\install-hooks.ps1）。
#>
param(
    [string]$Apk = "",
    [string]$Sample = ""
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

# 允许入库的文件类型（白名单）
$allowSuffix = @(
    'kt', 'java', 'xml', 'kts', 'gradle', 'md', 'txt', 'csv', 'json', 'properties', 'pro', 'toml',
    'yml', 'yaml', 'html', 'css', 'js', 'c', 'h', 'cpp', 'hpp', 'sh', 'bat', 'ps1',
    'png', 'jpg', 'jpeg', 'webp', 'svg', 'ico', 'gif', 'ttf', 'otf', 'jar',
    'gitignore', 'gitattributes'
)
# 允许入库的无扩展名文件
$allowBareName = @('LICENSE', 'NOTICE', 'README', 'CHANGELOG', 'AUTHORS', 'GRADLEW')

# 该加密的文件（其余一律明文，可读可搜）
$encryptedByDesign = @(
    'app/src/main/assets/dev_params.csv'
)

# 不参与文本扫描的（三方许可、构建壳脚本里只有许可地址）
$skipScan = @('LICENSE', 'NOTICE', 'gradlew', 'gradlew.bat')
# 只放公钥的文件（授权校验用的公钥，本来就该公开）
$publicKeyOk = @('app/src/main/java/com/example/a666/license/LicenseKeys.kt')
# 二进制：不参与文本扫描
$binarySuffix = '\.(png|jpg|jpeg|webp|ico|gif|jar|so|aar|apk|aab|zip|dex|ttf|otf|woff2?)$'
# 允许出现在源码里的外链（公开引用、更新源、系统 schema）
$urlAllow = '^(https?://)?(github\.com|api\.github\.com|raw\.githubusercontent\.com|objects\.githubusercontent\.com|gh-proxy\.com|hk\.gh-proxy\.com|ghproxy\.net|ditu\.amap\.com|schemas\.android\.com|www\.w3\.org|xmlns\.android\.com|developer\.android\.com|d\.android\.com|gradle\.org|www\.gradle\.org|tile\.openstreetmap\.org|webrd[0-9]|docs\.oracle\.com|kotlinlang\.org|www\.kotlinlang\.org|json-schema\.org|schemas\.microsoft\.com|ns\.adobe\.com|purl\.org|creativecommons\.org|www\.apache\.org)(/|:|\.|$)'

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

    # ── 1. 在库文件的类型白名单 ──
    $badNames = @($tracked | Where-Object {
        $leaf = Split-Path -Leaf $_
        if ($leaf -match '\.([A-Za-z0-9]+)$') {
            -not ($allowSuffix -contains $Matches[1].ToLower())
        } else {
            -not ($allowBareName -contains $leaf.ToUpper())
        }
    })
    if ($badNames.Count -gt 0) {
        $fail += "在库文件类型不在白名单：" + ($badNames -join "、")
    }

    # ── 2. 覆盖面：该加密的必须真的是 GITCRYPT ──
    $leakPlain = @()
    foreach ($f in $tracked) {
        $shouldEnc = ($encryptedByDesign -contains $f) -or ($f -like 'docs/*.md')
        if (-not $shouldEnc) { continue }
        if ($f -match $binarySuffix) { continue }
        $head = Get-BlobHead $f
        if ($null -eq $head) { continue }
        if ($head -ne "GITCRYPT") { $leakPlain += $f }
    }
    if ($leakPlain) {
        $fail += "该加密的几个文件是明文入库：" + ($leakPlain -join "、") +
                 "；把它们的路径写回 .gitattributes 后 git add --renormalize ."
    }

    # ── 3. 源码明文扫描：密钥特征 / 外部地址 / 长 ID ──
    $keyPatterns = @(
        'BEGIN [A-Z ]{0,20}PRIVATE KEY',
        'ghp_[A-Za-z0-9]{20,}',
        'github_pat_[A-Za-z0-9_]{20,}',
        'AKIA[0-9A-Z]{16}',
        'sk-[A-Za-z0-9]{24,}',
        'xox[baprs]-[A-Za-z0-9-]{10,}',
        'MII[BK][A-Za-z0-9+/]{60,}'
    )
    $scanFiles = @($tracked | Where-Object {
        ($_ -notmatch $binarySuffix) -and
        ($skipScan -notcontains $_) -and
        ($_ -ne 'tools/check-no-secrets.ps1') -and
        (-not ($encryptedByDesign -contains $_)) -and
        ($_ -notlike 'docs/*.md')
    })
    foreach ($f in $scanFiles) {
        if (-not (Test-Path -LiteralPath $f)) { continue }
        if ((Get-Item -LiteralPath $f).Length -gt 4MB) { continue }
        $text = Get-Content -LiteralPath $f -Raw -ErrorAction SilentlyContinue
        if ($null -eq $text) { continue }
        foreach ($p in $keyPatterns) {
            if (($p -eq 'MII[BK][A-Za-z0-9+/]{60,}') -and ($publicKeyOk -contains $f)) { continue }
            if ($text -match $p) { $fail += "$f 命中密钥特征：$p" }
        }
        foreach ($m in [regex]::Matches($text, 'https?://[A-Za-z0-9\.\-/:%_=&?]+')) {
            $u = $m.Value -replace '^https?://', ''
            if ($u -notmatch $urlAllow) { $fail += "$f 里有外部地址：$($m.Value)" }
        }
        foreach ($m in [regex]::Matches($text, '\b\d{1,3}(\.\d{1,3}){3}(:\d{2,5})?\b')) {
            # 版本号（Chrome/120.0.0.0 之类）不是 IP：紧跟在 / 或 V 后面的跳过
            $prev = if ($m.Index -gt 0) { $text.Substring($m.Index - 1, 1) } else { '' }
            if ($prev -eq '/') { continue }
            if ($m.Value -notmatch '^0\.0\.0\.0$') { $fail += "$f 里有 IP：$($m.Value)" }
        }
        foreach ($m in [regex]::Matches($text, '\b\d{15,}\b')) {
            $warn += "$f 里有长数字 ID：$($m.Value)"
        }
    }

    # ── 4. APK 里有没有可直接抄走的明文材料 ──
    if ($Apk -ne "") {
        if (-not (Test-Path -LiteralPath $Apk)) {
            $fail += "APK 不存在：$Apk"
        } elseif ($Sample -eq "") {
            $warn += "没有给 -Sample，第 4 项跳过"
        } elseif (-not (Test-Path -LiteralPath $Sample)) {
            $warn += "样本文件不存在：$Sample，第 4 项跳过"
        } else {
            $kraw = [System.IO.File]::ReadAllText((Resolve-Path -LiteralPath $Sample)).Trim()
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
                $fail += "APK 的 " + ($hit -join "、") + " 里能直接搜到样本首段：下载包即可抄走明文材料"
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
Write-Host "通过：在库文件类型合规，该加密的文件仍是密文，源码里没有端点与地址" -ForegroundColor Green
exit 0
