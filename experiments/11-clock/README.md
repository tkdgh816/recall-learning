# 11 · 인증과 학습 시각 분리

D+114까지 여섯 번 채점해 D+174의 다음 복습일을 확인했다. 시각을 분리하자 다섯 시점 모두 인증이 유지됐다.

[브라우저 발표 자료](presentation.html) · [발표 순서와 예상 질문](PRESENTATION.md) · [검증 결과와 한계](RESULT.md) · [가설](PLAN.md) · [측정 자료](results/)

## 재현

워크트리 루트에서 Java 21, Docker Desktop과 PowerShell을 사용한다. 실험용 MySQL 8.4는 Testcontainers가 새로 띄운다. 기존 DB나 .env 복사가 필요 없다. 시연용 패널은 개발 빌드에만 표시한다. 시연에는 local 프로필과 독립된 DB를 사용한다. PUT /dev/clock에 JSON {"offsetDays":3}을 보내고 DELETE /dev/clock으로 복원한다. 시계 복원은 저장된 기록에 영향을 주지 않는다.

```powershell
pwsh -NoProfile -File .\experiments\11-clock\scripts\run.ps1
```

원본은 [results](results/)에 보존한다. 새 측정은 backend/build/experiment 아래에 기록하므로 저장한 결과를 덮어쓰지 않는다. 데이터 생성과 검증 코드는 [실험 테스트](../../backend/src/test/java/com/recall/experiment/)에 있다. [그래프](charts/comparison.svg)는 같은 측정값으로 제작했다.
