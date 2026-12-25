<#
    装本仓库的 pre-commit 钩子（只作用于本机 .git/hooks，不进仓库）

    拦三类东西：
      1. 密钥类文件名（jks / pkc8 / pem / keystore.properties / mapping / secrets 目录）；
      2. 暂存内容里的密钥特征串（PRIVATE KEY、ghp_、github_pat_、AKIA…）；
      3. 超大 base64 块（一行 300+ 字符且像 base64 的，多半是硬编码密钥）。

    用法：
      powershell -ExecutionPolicy Bypass -File tools\install-hooks.ps1
#>
$ErrorActionPreference = "Stop"

$root = (git rev-parse --show-toplevel).Trim()
$hookDir = Join-Path $root ".git\hooks"
$hookPath = Join-Path $hookDir "pre-commit"

if (-not (Test-Path $hookDir)) {
    Write-Host "找不到 $hookDir，这个目录不是 git 仓库？" -ForegroundColor Red
    exit 1
}

$hook = @'
#!/bin/sh
# 公开仓库的提交闸门：密钥材料一律不许进库（由 tools/install-hooks.ps1 生成）

staged=$(git diff --cached --name-only --diff-filter=ACM)

# 1. 文件名
bad=$(printf '%s\n' "$staged" | grep -Ei '\.(jks|keystore|jceks|bks|p12|pem|der|key|pkc8|req|b64)$|keystore\.properties$|key\.properties$|mapping[^/]*\.(txt|zip)$|^secrets/')
if [ -n "$bad" ]; then
  echo "提交被拦下：这些文件属于密钥材料，不能进公开仓库"
  echo "$bad"
  echo "把它们放到本机 secrets/（已在 .gitignore 里），不要提交。"
  exit 1
fi

# 2. 内容特征
if git diff --cached -U0 --no-color | grep -Eiaq 'BEGIN [A-Z ]{0,20}PRIVATE KEY|ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AKIA[0-9A-Z]{16}|xox[baprs]-[A-Za-z0-9-]{10,}'; then
  echo "提交被拦下：暂存内容里出现密钥特征串（私钥 / GitHub token / AWS key / Slack token）"
  echo "确认不是误报后，用 git commit --no-verify 强制提交（谨慎）。"
  exit 1
fi

# 3. 超长 base64 单行
long_b64=$(git diff --cached -U0 --no-color | grep -Ea '^\+[^+].*[A-Za-z0-9+/]{300,}={0,2}$' | head -n 3)
if [ -n "$long_b64" ]; then
  echo "提交被拦下：出现 300+ 字符的 base64 长串，像硬编码密钥"
  echo "$long_b64"
  echo "确认不是密钥后，用 git commit --no-verify 强制提交。"
  exit 1
fi

exit 0
'@

# 钩子脚本必须是 LF，否则 Git for Windows 下 sh 可能报错
$hook = $hook -replace "`r`n", "`n"
[System.IO.File]::WriteAllText($hookPath, $hook, (New-Object System.Text.UTF8Encoding $false))

Write-Host "已写入 $hookPath" -ForegroundColor Green
Write-Host "试一次：故意暂存一个 .jks 会被拒；正常提交不受影响" -ForegroundColor Gray
