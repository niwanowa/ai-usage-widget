# 鍵を環境変数に入れて send.mjs を1回動かし、結果を last-run.log に上書きする
param(
    # op コマンドに引数を渡して実行するスクリプト
    [Parameter(Mandatory)][string]$OpScript
)
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$output = & $OpScript run --env-file (Join-Path $PSScriptRoot '.env.local') -- node (Join-Path $PSScriptRoot 'send.mjs')
$code = $LASTEXITCODE
# conhost 経由ではタスクの結果に終了コードが出ないので、ここに残す
@("$(Get-Date -Format s) 終了コード $code") + $output | Tee-Object -FilePath (Join-Path $PSScriptRoot 'last-run.log')
exit $code
