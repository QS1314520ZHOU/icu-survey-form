# 一键打单个 JAR：先 Angular build，再 Maven package（前端打进 static）
# 用法：powershell -ExecutionPolicy Bypass -File build-all.ps1
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$fe = Join-Path $root "frontend"
$be = Join-Path $root "backend"

Write-Host "==> [1/3] Angular build (production)"
Push-Location $fe
try {
  if (-not (Test-Path "node_modules\@angular\core\package.json")) {
    Write-Host "npm.cmd install ..."
    & npm.cmd install --no-audit --no-fund --legacy-peer-deps
    if ($LASTEXITCODE -ne 0) { throw "npm install failed" }
  }
  & npm.cmd run build
  if ($LASTEXITCODE -ne 0) { throw "ng build failed" }
} finally {
  Pop-Location
}

$index = Join-Path $fe "dist\icu-survey-form\browser\index.html"
if (-not (Test-Path $index)) {
  throw "Angular dist missing: $index"
}
Write-Host "Frontend OK: $index"

Write-Host "==> [2/3] Maven package (embed frontend static)"
Push-Location $be
try {
  & mvn -q -DskipTests clean package
  if ($LASTEXITCODE -ne 0) { throw "mvn package failed" }
} finally {
  Pop-Location
}

$jar = Get-ChildItem (Join-Path $be "target\*.jar") |
  Where-Object { $_.Name -notlike "*sources*" -and $_.Name -notlike "*javadoc*" } |
  Sort-Object LastWriteTime -Descending |
  Select-Object -First 1

if (-not $jar) { throw "jar not found" }

Write-Host "==> [3/3] Single JAR ready"
Write-Host ("  " + $jar.FullName)
Write-Host ("  size: {0:N1} MB" -f ($jar.Length / 1MB))
Write-Host ""
Write-Host "Run:"
Write-Host ("  java -jar `"" + $jar.FullName + "`"")
Write-Host "Config: backend/src/main/resources/application.yml (mongo.host/port/database/...)"
Write-Host "Open: http://127.0.0.1:8081/"
