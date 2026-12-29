$ErrorActionPreference = "Continue"
$backend = Split-Path -Parent $MyInvocation.MyCommand.Path
$jar = Get-ChildItem "$backend\target\*.jar" | Where-Object { $_.Name -notlike "*sources*" -and $_.Name -notlike "*javadoc*" } | Select-Object -First 1
if (-not $jar) { Write-Host "NO_JAR"; exit 1 }
Write-Host ("JAR=" + $jar.FullName)

$psi = New-Object System.Diagnostics.ProcessStartInfo
$psi.FileName = "java"
$psi.Arguments = "-jar `"" + $jar.FullName + "`""
$psi.WorkingDirectory = $backend
$psi.RedirectStandardOutput = $true
$psi.RedirectStandardError = $true
$psi.UseShellExecute = $false
$psi.CreateNoWindow = $true
$proc = [System.Diagnostics.Process]::Start($psi)
Write-Host ("PID=" + $proc.Id)

$outTask = $proc.StandardOutput.ReadToEndAsync()
$errTask = $proc.StandardError.ReadToEndAsync()

Start-Sleep -Seconds 10

$defUrl = "http://127.0.0.1:8081/api/survey-form/definition"
try {
  $def = Invoke-RestMethod -Uri $defUrl -Method Get -TimeoutSec 15
  $n = 0
  foreach ($s in $def.sections) { $n += $s.fields.Count }
  Write-Host ("DEF sections=" + $def.sections.Count + " fields=" + $n + " formId=" + $def.meta.formId)
} catch {
  Write-Host ("DEF FAIL " + $_.Exception.Message)
}

$formUrl = "http://127.0.0.1:8081/api/survey-form?form_id=P01&dept_code=all"
try {
  $form = Invoke-RestMethod -Uri $formUrl -Method Get -TimeoutSec 15
  $vc = 0
  if ($form.values) { $vc = $form.values.PSObject.Properties.Count }
  Write-Host ("FORM db_ready=" + $form.db_ready + " values=" + $vc)
} catch {
  Write-Host ("FORM FAIL " + $_.Exception.Message)
}

try {
  # 保存冒烟只写 smoke-test 科室当月文档，不覆盖真实填报
  $period = Get-Date -Format "yyyy-MM"
  $json = '{"form_id":"P01","dept_code":"smoke-test","period":"' + $period + '","values":{"P01.S1.I001":"是","P01.S2.I001":"120"},"auto_sources":{"P01.S2.I001":"indicator:ICU-04:denominator"},"updated_by":"smoke"}'
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($json)
  $save = Invoke-RestMethod -Uri "http://127.0.0.1:8081/api/survey-form" -Method Post -ContentType "application/json; charset=utf-8" -Body $bytes -TimeoutSec 15
  Write-Host ("SAVE success=" + $save.success + " filled=" + $save.filled + " count=" + $save.count)
} catch {
  Write-Host ("SAVE FAIL " + $_.Exception.Message)
}

$afUrl = "http://127.0.0.1:8081/api/survey-form/autofill?period=2026-11&icu_unit=all&nocache=true"
try {
  $af = Invoke-RestMethod -Uri $afUrl -Method Get -TimeoutSec 60
  $vc = 0
  if ($af.values) { $vc = $af.values.PSObject.Properties.Count }
  Write-Host ("AF period=" + $af.period + " has_data=" + $af.has_data + " values=" + $vc + " cached=" + $af.cached)
} catch {
  Write-Host ("AF FAIL " + $_.Exception.Message)
}

try { if (-not $proc.HasExited) { $proc.Kill() } } catch {}
Start-Sleep -Seconds 1
try {
  $out = $outTask.Result
  $err = $errTask.Result
  if ($out) {
    Write-Host "---OUT---"
    ($out -split "`n") | Select-Object -Last 40 | ForEach-Object { Write-Host $_ }
  }
  if ($err) {
    Write-Host "---ERR---"
    ($err -split "`n") | Select-Object -Last 40 | ForEach-Object { Write-Host $_ }
  }
} catch {}
Write-Host "DONE"
