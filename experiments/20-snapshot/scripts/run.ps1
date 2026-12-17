$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '../../../backend')
try {
    .\gradlew.bat test --rerun --tests "*SnapshotExperimentTest" --tests "*DiscussionControllerTest" --tests "*AttemptServiceTest" --console=plain --max-workers=3
    if ($LASTEXITCODE -ne 0) {throw "Gradle test failed"}
} finally {
    Pop-Location
}
