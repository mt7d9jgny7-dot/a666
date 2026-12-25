<#
    公开仓库密钥体检（发布前跑一遍）

    做四件事：
      1. 看被跟踪的文件里有没有密钥类后缀（jks / pkc8 / pem / mapping …）；
      2. 看 git-crypt 是否漏了文件（明文入库）；
      3. 扫未被 git-crypt 加密的文本文件，找密钥特征串；
      4. 给了 -Apk 时，把 APK 里的 dex 拆出来，用本机供热私钥的首段做比对，
         确认产物里没有可直接抄走的私钥明文。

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

try {
    # ── 1. 被跟踪文件里的密钥类后缀 ──
    $tracked = @(git ls-files)
    $badNames = $tracked | Where-Object {
        $_ -match '\.(jks|keystore|jceks|bks|p12|pem|der|key|pkc8|req|b64)$' -or
        $_ -match 'keystore\.properties$' -or
        $_ -match 'key\.properties$' -or
        $_ -match '^secrets/' -or
        $_ -match 'mapping.*\.(txt|zip)$'
    }
    if ($badNames) {
        $fail += "被跟踪的密钥类文件：" + ($badNames -join "、")
    }

    # ── 2. git-crypt 有没有漏文件（明文入库） ──
    if (Get-Command git-crypt -ErrorAction SilentlyContinue) {
        $unenc = @(git-crypt status -e 2>$null)
        $unencFiles = $unenc | Where-Object { $_ -match 'not encrypted' } |
            ForEach-Object { ($_ -replace '.*?\s+', '').Trim() } |
            Where-Object { $_ -and ($_ -notmatch '\.(md|yml|yaml|sh|ps1|gradle|gitignore|gitattributes|png|jpg|webp)$') }
        if ($unencFiles) {
            $warn += "git-crypt 未加密但被跟踪（确认里面没密钥）：" + ($unencFiles -join "、")
        }
    } else {
        $warn += "本机没装 git-crypt，第 2 项跳过"
    }

    # ── 3. 明文文本文件里的密钥特征 ──
    # 走 git-crypt 的类型（kt/kts/xml/json/properties/pro/json/txt/html/java/c/cpp/h/toml）跳过；
    # 剩下的（md/yml/sh/gradle/无后缀…）是明文入库的，必须自我审查。
    $plain = $tracked | Where-Object {
        $_ -notmatch '\.(kt|kts|xml|json|properties|pro|toml|html|java|c|cpp|h|txt)$' -and
        $_ -notmatch '\.(png|jpg|jpeg|webp|so|jar|aar|apk|aab|dex|zip)$'
    }
    $patterns = @(
        'BEGIN [A-Z ]{0,20}PRIVATE KEY',
        'ghp_[A-Za-z0-9]{20,}',
        'github_pat_[A-Za-z0-9_]{20,}',
        'AKIA[0-9A-Z]{16}',
        'sk-[A-Za-z0-9]{24,}',
        'xox[baprs]-[A-Za-z0-9-]{10,}'
    )
    foreach ($f in $plain) {
        if (-not (Test-Path -LiteralPath $f)) { continue }
        $size = (Get-Item -LiteralPath $f).Length
        if ($size -gt 2MB) { continue }
        $text = Get-Content -LiteralPath $f -Raw -ErrorAction SilentlyContinue
        if ($null -eq $text) { continue }
        foreach ($p in $patterns) {
            if ($text -match $p) { $fail += "$f 命中密钥特征：$p" }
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
Write-Host "通过：仓库与产物里没有发现密钥明文" -ForegroundColor Green
exit 0
