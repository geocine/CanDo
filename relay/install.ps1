# Run once as administrator: lets the phone reach the relay and keeps it running without anyone signed in.
param([string]$User = "$env:USERDOMAIN\$env:USERNAME", [string]$Bun = "$env:USERPROFILE\.bun\bin\bun.exe")
$ErrorActionPreference = 'Stop'
$name = 'ScreenLens relay'
# Tailscale devices only, on the Tailscale adapter only.
Get-NetFirewallRule -DisplayName $name -ErrorAction Ignore | Remove-NetFirewallRule
New-NetFirewallRule -DisplayName $name -Direction Inbound -Action Allow -Protocol TCP -LocalPort 8787 `
    -RemoteAddress 100.64.0.0/10 -InterfaceAlias Tailscale -Program $Bun | Out-Null
# Runs as the user with normal rights, without storing a password. The 5-minute repeat restarts it after a crash;
# while it is already running, the repeat does nothing.
$action = New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\cmd.exe" -Argument "/d /c `"`"$Bun`" server.ts >> relay.log 2>&1`"" -WorkingDirectory $PSScriptRoot
$boot = New-ScheduledTaskTrigger -AtStartup
$repeat = New-ScheduledTaskTrigger -Once -At (Get-Date) -RepetitionInterval (New-TimeSpan -Minutes 5)
$principal = New-ScheduledTaskPrincipal -UserId $User -LogonType S4U -RunLevel Limited
$settings = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -ExecutionTimeLimit ([TimeSpan]::Zero) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable
Register-ScheduledTask -TaskName $name -Action $action -Trigger $boot, $repeat -Principal $principal -Settings $settings -Force | Out-Null
& "$env:ProgramFiles\Tailscale\tailscale.exe" set --unattended=true
if ($LASTEXITCODE) { throw 'Could not turn on Tailscale unattended mode' }
Start-ScheduledTask -TaskName $name
'Installed'
