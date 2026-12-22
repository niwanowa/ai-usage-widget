# 鍵を環境変数に入れて send.mjs を1回動かし、結果をログに上書きする
param(
    # op コマンドに引数を渡して実行するスクリプト
    [Parameter(Mandatory)][string]$OpScript,
    [string]$LogFile = (Join-Path $PSScriptRoot 'last-run.log')
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.Encoding]::UTF8

# conhost 経由ではタスクの結果に終了コードが出ないので、ログだけで失敗が分かるようにする。
# 途中で止められても前回の成功が残らないよう、先に上書きする
function Write-Result([string[]]$Lines) {
    @("$(Get-Date -Format s) $($Lines[0])") + @($Lines | Select-Object -Skip 1) | Set-Content -Path $LogFile -Encoding UTF8
}
Write-Result '実行中'

$output = @()
$code = 1
try {
    $global:LASTEXITCODE = $null
    $output = @(& $OpScript run --env-file (Join-Path $PSScriptRoot '.env.local') -- node (Join-Path $PSScriptRoot 'send.mjs'))
    if ($null -ne $LASTEXITCODE) { $code = $LASTEXITCODE }
} catch {
    # 例外の文には鍵の参照や URL が入りうるので残さない
}
if ($code -ne 0 -and -not $output) { $output = @('op か node を実行できません') }
Write-Result (@("終了コード $code") + $output)
Get-Content -Path $LogFile -Encoding UTF8
exit $code
