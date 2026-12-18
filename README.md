# BackendLab APM

Local APM plugin for IntelliJ IDEA - live requests, SQL, logs and errors for Tomcat and Spring Boot.

개발 기준과 결정사항은 [CLAUDE.md](CLAUDE.md).

## 화면

> 아래 화면은 저장소의 `sample/boot` 앱으로 만든 데이터다.

### 응답시간 분포도
요청 하나가 점 하나. 파랑은 정상, 빨강은 에러, 네모는 배치, 초록 점선은 WAS 재시작이다. 이력을 볼 때 "데이터 구간만"을 누르면 요청이 있는 구간으로 가로축을 좁힌다.

![응답시간 분포도](docs/images/overview.png)

### URL별 요약
드래그로 고른 요청을 "URL별"로 묶으면 건수, 에러, 평균, p95, 최대, 총 시간, SQL 평균이 나온다. "총 소요시간 순"으로 정렬하면 시간을 가장 많이 쓴 곳이 위로 온다.

![URL별 요약](docs/images/by-url.png)

### 흐름: 어디서 느렸는지
점을 드래그하면 요청 목록이 나오고, 요청을 누르면 메서드 흐름이 보인다. 가장 느린 메서드를 표시한다.

![메서드 흐름](docs/images/flow.png)

### SQL: 바인드 값과 N+1 의심
SQL마다 실행 시간과 바인드 값을 보여 준다. 같은 SQL이 반복되면 N+1 의심으로 묶는다.

![SQL과 N+1](docs/images/sql-n1.png)

### 에러
예외가 지나간 메서드와 예외 메시지, 그 요청에서 찍힌 로그를 같이 본다.

![에러 흐름](docs/images/error.png)

### 재시작 전후 비교
코드를 고치고 WAS를 다시 띄운 뒤, 같은 URL의 재시작 전후를 비교한다. 아래는 N+1을 고친 뒤 SQL 수가 7개에서 1개로 준 모습이다. 각 실행의 첫 요청은 JVM 워밍업이라 빼고 센다.

![재시작 전후 비교](docs/images/compare.png)

## 빌드

```
./gradlew build                 # 전체 빌드 + 테스트 (에이전트: 내장 Tomcat 9/10)
./gradlew :plugin:buildPlugin   # plugin/build/distributions/backendlab-apm-<버전>.zip
```

## 모듈

| 폴더 | 내용 |
| --- | --- |
| `agent/` | WAS에 붙는 에이전트 (Java 8 바이트코드, ByteBuddy relocate) |
| `plugin/` | IntelliJ 플러그인: `-javaagent` 주입, 웹 서버(localhost:7070) |
| `web/` | 화면 (순수 JS + Canvas). 플러그인 리소스 `/web`으로 포함 |
| `sample/war` | 외부 Tomcat 9용 시험 WAR (`/fast`, `/slow`, `/error`, `/status500`, `/random`) |
| `sample/boot` | Spring Boot 3.5 (내장 Tomcat 10.1) 시험 앱 |
| `sample/load.sh` | 부하 스크립트: `sample/load.sh http://localhost:8080/sample 60` |

데이터는 `~/.backendlab-apm/<WAS 이름>/<날짜>.jsonl` 에만 저장되고 외부로 보내지 않는다.
