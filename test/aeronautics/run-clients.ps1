param(
    [Parameter(Mandatory)] [string] $JavaHome,
    [ValidateSet('control', 'host', 'control-fabulous', 'host-fabulous')] [string[]] $Cases = @('control', 'host'),
    [string] $ReportDir = (Join-Path $PSScriptRoot '../../build/reports/aeronautics-compat'),
    [int] $TimeoutSeconds = 300
)
$ErrorActionPreference = 'Stop'
foreach ($caseName in $Cases) {
    Push-Location -LiteralPath (Join-Path $ReportDir $caseName)
    try {
        $start = [datetime]::UtcNow
        Write-Output "Starting $caseName"
        $process = Start-Process -FilePath (Join-Path $JavaHome 'bin/java.exe') -ArgumentList '@java-args.txt' -PassThru `
            -WorkingDirectory $PWD -WindowStyle Hidden -RedirectStandardOutput console.log -RedirectStandardError stderr.log
        while (-not $process.WaitForExit(1000)) {
            if (([datetime]::UtcNow - $start).TotalSeconds -gt $TimeoutSeconds) {
                & (Join-Path $JavaHome 'bin/jcmd.exe') $process.Id Thread.print -l > threads.txt
                if (-not $process.HasExited) { $process.Kill(); $process.WaitForExit() }
                throw "$caseName timed out. See $PWD/threads.txt"
            }
        }
        if ($process.ExitCode -ne 0) { throw "$caseName exited with $($process.ExitCode). See $PWD/console.log and stderr.log" }
        $file = Get-Item -LiteralPath result.json
        if ($file.LastWriteTimeUtc -lt $start -or (Get-Content -Raw $file | ConvertFrom-Json).status -ne 'PASS') {
            throw "$caseName did not produce a fresh passing result"
        }
        Write-Output "Passed $caseName"
    } finally {
        Pop-Location
    }
}
