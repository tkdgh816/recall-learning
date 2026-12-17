# 02 · 실시간 모임 변경 전달

모임 변경부터 최신 값 확인까지 P95가 1초 폴링 982ms에서 SSE 88.2ms로 줄었다.

[브라우저 발표 자료](presentation.html) · [발표 순서와 예상 질문](PRESENTATION.md) · [검증 결과와 한계](RESULT.md) · [가설](PLAN.md) · [측정 자료](results/)

## 재현

워크트리 루트에서 Java 21, Docker Desktop과 PowerShell을 사용한다. 실험용 MySQL 8.4는 Testcontainers가 새로 띄운다. 기존 DB나 .env 복사가 필요 없다. 8082와 8182 포트가 비어 있어야 한다. Nginx 1.27을 사용한다. 부하 시나리오에만 약 8분이 필요하다. 한 번에 하나의 실험만 실행한다.

```powershell
pwsh -NoProfile -File .\experiments\02-sse\scripts\run.ps1
```

원본은 [results](results/)에 보존한다. 새 측정은 backend/build/experiment 아래에 기록하므로 저장한 결과를 덮어쓰지 않는다. 데이터 생성과 검증 코드는 [실험 테스트](../../backend/src/test/java/com/recall/experiment/)에 있다. [그래프](charts/comparison.svg)는 같은 측정값으로 제작했다.
