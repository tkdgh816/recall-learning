$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '../../../backend')
try {
    $env:RUN_HTTP = 'true'
    $env:RUN_STREAM = 'full'
    .\gradlew.bat test --rerun --tests "*StreamExperimentTest" --tests "*JwtProviderTest" --tests "*MeetingControllerTest" --tests "*DiscussionControllerTest" --console=plain --max-workers=3
    if ($LASTEXITCODE -ne 0) {throw "Gradle test failed"}
    .\gradlew.bat test --rerun --tests "*StreamRestartExperimentTest" --console=plain --max-workers=3
    if ($LASTEXITCODE -ne 0) {throw "Restart failed"}
} finally {
    Pop-Location
}
