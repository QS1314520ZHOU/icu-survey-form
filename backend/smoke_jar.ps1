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
  $html = Invoke-WebRequest -Uri "http://127.0.0.1:8081/" -TimeoutSec 15 -UseBasicParsing
  Write-Host ("UI status=" + $html.StatusCode + " len=" + $html.Content.Length + " has_app_root=" + ($html.Content -match "app-root"))
} catch { Write-Host ("UI FAIL " + $_.Exception.Message) }

try {
  $def = Invoke-RestMethod -Uri "http://127.0.0.1:8081/api/survey-form/definition" -TimeoutSec 15
  $n=0; foreach($s in $def.sections){$n+=$s.fields.Count}
  Write-Host ("API DEF sections=" + $def.sections.Count + " fields=" + $n)
} catch { Write-Host ("API FAIL " + $_.Exception.Message) }

try {
  $js = Get-ChildItem "D:\icu-quality-dashboard\icu-survey-form\frontend\dist\icu-survey-form\browser\main-*.js" | Select-Object -First 1
  $url = "http://127.0.0.1:8081/" + $js.Name
  $r = Invoke-WebRequest -Uri $url -TimeoutSec 15 -UseBasicParsing
  Write-Host ("JS status=" + $r.StatusCode + " bytes=" + $r.RawContentLength)
} catch { Write-Host ("JS FAIL " + $_.Exception.Message) }

try { if (-not $proc.HasExited) { $proc.Kill() } } catch {}
Start-Sleep -Seconds 1
try {
  $err = $errTask.Result
  if ($err) { ($err -split "`n") | Select-Object -Last 15 | ForEach-Object { Write-Host $_ } }
} catch {}
Write-Host "DONE"
