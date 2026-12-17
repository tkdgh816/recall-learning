$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '../../../backend')
try {
    $env:RUN_HTTP = 'true'
    .\gradlew.bat test --rerun --tests "*CompressionExperimentTest" --console=plain --max-workers=3
    if ($LASTEXITCODE -ne 0) {throw "Gradle test failed"}
    node ../experiments/08-compression/scripts/replay.mjs
    if ($LASTEXITCODE -ne 0) {throw "k6 replay failed"}
} finally {
    Pop-Location
}
