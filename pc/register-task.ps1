# 15分ごとの送信をタスク スケジューラに登録する。-WhatIf を付けると登録せずに内容だけを確かめる
[CmdletBinding(SupportsShouldProcess)]
param(
    [Parameter(Mandatory)][string]$OpScript
)
$ErrorActionPreference = 'Stop'
$opPath = (Resolve-Path $OpScript).Path
$envFile = Join-Path $PSScriptRoot '.env.local'
if (-not (Test-Path $envFile)) { throw "$envFile がありません" }
$runner = Join-Path $PSScriptRoot 'run.ps1'

# conhost --headless で、ウィンドウを出さずに動かす
$arguments = "--headless powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File `"$runner`" -OpScript `"$opPath`""
$task = @{
    TaskName  = 'ai-usage-widget'
    Action    = New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\conhost.exe" -Argument $arguments -WorkingDirectory $PSScriptRoot
    Trigger   = New-ScheduledTaskTrigger -Once -At (Get-Date) -RepetitionInterval (New-TimeSpan -Minutes 15)
    Principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Limited
    Settings  = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 5) `
        -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
}
if ($PSCmdlet.ShouldProcess($task.TaskName, '15分ごとのタスクを登録')) {
    Register-ScheduledTask @task -Force | Out-Null
    '登録しました'
}
