$ErrorActionPreference = "Continue"
$jar = "D:\icu-quality-dashboard\icu-survey-form\backend\target\icu-survey-form-1.0.0.jar"
$psi = New-Object System.Diagnostics.ProcessStartInfo
$psi.FileName = "java"
$psi.Arguments = "-jar `"$jar`""
$psi.WorkingDirectory = "D:\icu-quality-dashboard\icu-survey-form\backend"
$psi.RedirectStandardOutput = $true
$psi.RedirectStandardError = $true
$psi.UseShellExecute = $false
$psi.CreateNoWindow = $true
$proc = [System.Diagnostics.Process]::Start($psi)
Write-Host ("PID=" + $proc.Id)
$outTask = $proc.StandardOutput.ReadToEndAsync()
$errTask = $proc.StandardError.ReadToEndAsync()
Start-Sleep -Seconds 9

try {
  $af = Invoke-RestMethod -Uri "http://127.0.0.1:8081/api/survey-form/autofill?period=2026-11&icu_unit=all&nocache=true" -TimeoutSec 30
  $vc = 0; if ($af.values) { $vc = $af.values.PSObject.Properties.Count }
  Write-Host ("AF period=" + $af.period + " has_data=" + $af.has_data + " values=" + $vc + " cached=" + $af.cached)
  # print a few sample keys
  if ($af.values) {
    $props = $af.values.PSObject.Properties | Select-Object -First 12
    foreach ($p in $props) { Write-Host ("  " + $p.Name + " = " + $p.Value) }
  }
  if ($af.sources) {
    $s = $af.sources.PSObject.Properties | Select-Object -First 5
    foreach ($p in $s) { Write-Host ("  src " + $p.Name + " = " + $p.Value) }
  }
} catch { Write-Host ("AF FAIL " + $_.Exception.Message) }

try { if (-not $proc.HasExited) { $proc.Kill() } } catch {}
Start-Sleep -Seconds 1
try {
  $err = $errTask.Result
  if ($err) { ($err -split "`n") | Select-Object -Last 20 | ForEach-Object { Write-Host $_ } }
} catch {}
Write-Host "DONE"
