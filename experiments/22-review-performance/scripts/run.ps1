$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '../../../backend')
try {
    $env:REVIEW_RUN = 'full'
    .\gradlew.bat test --rerun --tests "*ReviewExperimentTest" --tests "*DiscussionConcurrencyTest" --tests "*ReviewScheduleWriterTest" --tests "*DiscussionServiceTest" --console=plain --max-workers=3
    if ($LASTEXITCODE -ne 0) {throw "Gradle test failed"}
    $env:REVIEW_RUN = 'stress'
    .\gradlew.bat test --rerun --tests "*ReviewExperimentTest" --tests "*DiscussionConcurrencyTest" --tests "*ReviewScheduleWriterTest" --tests "*DiscussionControllerTest" --console=plain --max-workers=3
    if ($LASTEXITCODE -ne 0) {throw "Stress test failed"}
} finally {
    Pop-Location
}
