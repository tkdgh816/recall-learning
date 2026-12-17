# 08 · API 응답 크기와 gzip 비용

gzip 5로 고정 본문 크기를 85.7% 줄였다. 9로 높여 추가로 줄인 비율은 원문 대비 약 1.0%p였다.

[브라우저 발표 자료](presentation.html) · [발표 순서와 예상 질문](PRESENTATION.md) · [검증 결과와 한계](RESULT.md) · [가설](PLAN.md) · [측정 자료](results/)

## 재현

워크트리 루트에서 Java 21, Docker Desktop과 PowerShell을 사용한다. 실험용 MySQL 8.4는 Testcontainers가 새로 띄운다. 기존 DB나 .env 복사가 필요 없다. Node.js, Docker의 nginx:1.27 및 grafana/k6:1.0.0 이미지, 비어 있는 8082와 8182 포트가 필요하다. 실험 스크립트는 임시 컨테이너와 네트워크를 종료한다. 실행 전 다른 실험 서버를 종료한다.

```powershell
pwsh -NoProfile -File .\experiments\08-compression\scripts\run.ps1
```

원본은 [results](results/)에 보존한다. 새 측정은 backend/build/experiment 아래에 기록하므로 저장한 결과를 덮어쓰지 않는다. 데이터 생성과 검증 코드는 [실험 테스트](../../backend/src/test/java/com/recall/experiment/)에 있다. [그래프](charts/comparison.svg)는 같은 측정값으로 제작했다.
