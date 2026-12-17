# 11 · 인증과 학습 시각 분리

D+114까지 여섯 번 채점해 D+174의 다음 복습일을 확인했다. 시각을 분리하자 다섯 시점 모두 인증이 유지됐다.

![인증과 학습 시각 분리](charts/comparison.svg)

## 인증과 날짜 검증

main의 실제 시각을 기준으로 두고, 동일 토큰을 전역 이동 방식과 분리 방식으로 확인했다. 기존 demo/clock의 개발 패널과 날짜 처리 파일을 이 브랜치에서 재사용했다. 전역 이동은 테스트 내 동일한 JwtProvider와 AuthService에 이동 시계를 주입한 비교군이다.

| 경과 일수 | 공통 액세스 | 공통 갱신 | 분리 액세스 | 분리 갱신 |
|---|---|---|---|---|
| 0 | 성공 | 성공 | 성공 | 성공 |
| 3 | 만료 | 성공 | 성공 | 성공 |
| 14, 30, 60 | 만료 | 만료 | 성공 | 성공 |

실제 만료 규칙은 유지한다. 학습 시간만 움직여도 인증이 유지되는지를 검증했다. 날짜 오프셋은 ±365일이고 범위를 벗어난 정수 최솟값은 400으로 거절했다.

## 장기 시나리오

| 채점일 | 단계 | 다음 복습일 | 누적 실행 ms |
|---:|---:|---:|---:|
| 0 | 1 | 3 | 16 |
| 3 | 2 | 10 | 80 |
| 10 | 3 | 24 | 115 |
| 24 | 4 | 54 | 146 |
| 54 | 5 | 114 | 176 |
| 114 | 5 | 174 | 203 |

첫 실행의 203ms는 데이터 준비 이후 한 번의 루프 시간이다. scripts/run.ps1로 [다시 실행](results/schedule-repeat.csv)했을 때 161ms가 걸렸다. 두 실행의 인증 5행, 모임 1행, 일정 6행을 비교해 누적 실행 시간 열을 제외한 값이 모두 일치했다. 실제 대기 시간 대비 처리 성능으로 해석하지 않는다. 별도 사용자의 D+10 오답은 단계 0과 D+11 복습으로, 다음 정답은 D+14 복습으로 연결됐다. 모임은 D+3 완료가 거절됐고 D+4에 완료됐다. 회원 1명의 예정일이 12월 28일에서 25일로 이동했다. 한국 연말 자정 직전, 정각, 직후의 고정 시각 3건도 확인했다.

학습 시계가 기본 Clock이므로 공통 JPA 감사 시각도 움직인다. 인증, 마지막 로그인 등 실제 시각이 필요한 기존 주입부는 원본을 지정했다. 시연 중 날짜를 되돌려도 이전 기록은 남는다. frontend에서 npm ci와 npm run build가 통과했고 500 kB 초과 번들 경고가 있었다. 브라우저 조작은 검증 범위에서 빠졌다.

## 검증 기록

로컬 main 3d06d46에서 분기한 e777e3d의 코드 기준이다. Windows, JDK 21, Spring Boot 4.1.2, MySQL 8.4를 사용했다. 변경 전 전체 Gradle 테스트 465건을 별도 실행했다. 아래 수치는 해당 브랜치의 선택 테스트다.

```powershell
# backend
.\gradlew.bat test --tests "*ClockExperimentTest" --tests "*DevLoginControllerTest" --tests "*JwtProviderTest" --tests "*AuthControllerTest" --console=plain --max-workers=3
if ($LASTEXITCODE -ne 0) {throw "Gradle test failed"}
```

테스트별 건수는 전체 / 실패 / 오류 / 건너뜀 순이다.

- ClockExperimentTest 4/0/0/0
- JwtProviderTest 8/0/0/0
- AuthControllerTest 9/0/0/0
- DevLoginControllerTest 1/0/0/0
- DevLoginControllerTest$LocalProfile 6/0/0/0

[원자료](results/) · [요약 CSV](results/summary.csv) · [발표용 원고](PRESENTATION.md)
