# 22 · 공동 복습 처리 비용

20명과 안건 30개에서 SELECT는 64회에서 6회로, 완료 처리 중앙값은 170.56ms에서 130.04ms로 줄었다.

[브라우저 발표 자료](presentation.html) · [발표 순서와 예상 질문](PRESENTATION.md) · [검증 결과와 한계](RESULT.md) · [가설](PLAN.md) · [측정 자료](results/)

## 재현

워크트리 루트에서 Java 21, Docker Desktop과 PowerShell을 사용한다. 실험용 MySQL 8.4는 Testcontainers가 새로 띄운다. 기존 DB나 .env 복사가 필요 없다. 먼저 규모와 배치 크기별 비교를 수행하고 이어서 대량 변경과 메모리 측정을 진행한다. 측정 시 다른 빌드나 부하 테스트를 중지한다.

```powershell
pwsh -NoProfile -File .\experiments\22-review-performance\scripts\run.ps1
```

원본은 [results](results/)에 보존한다. 새 측정은 backend/build/experiment 아래에 기록하므로 저장한 결과를 덮어쓰지 않는다. 데이터 생성과 검증 코드는 [실험 테스트](../../backend/src/test/java/com/recall/experiment/)에 있다. [그래프](charts/comparison.svg)는 같은 측정값으로 제작했다.
