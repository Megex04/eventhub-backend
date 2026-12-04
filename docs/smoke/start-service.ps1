# Starts a service jar in its own (hidden) console and writes the PID of the java process to a file.
# A console of its own is what lets stop-service.ps1 send it a console control event later.
param([string]$Jar, [string]$Log, [string]$PidFile, [string[]]$Arguments = @())
$ErrorActionPreference = 'Stop'
$err = [System.IO.Path]::ChangeExtension($Log, '.err.log')
$all = @('-jar', $Jar, '--spring.profiles.active=local') + $Arguments
$p = Start-Process -FilePath 'java' -ArgumentList $all -WindowStyle Hidden -PassThru `
  -RedirectStandardOutput $Log -RedirectStandardError $err
# The PID goes to a file, not to the output: the java child inherits the output pipe, and a caller
# that captured it would wait for the service to end.
Set-Content -Path $PidFile -Value $p.Id -Encoding ascii
