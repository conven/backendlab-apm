# BackendLab APM

[![JetBrains Marketplace](https://img.shields.io/jetbrains/plugin/v/37487)](https://plugins.jetbrains.com/plugin/37487-backendlab-apm) [![Downloads](https://img.shields.io/jetbrains/plugin/d/37487)](https://plugins.jetbrains.com/plugin/37487-backendlab-apm) [![License: MIT](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

Local APM for IntelliJ IDEA: see every request of your Tomcat or Spring Boot app with its response time, SQL, logs, errors and method flow, while you develop.

> 🇰🇷 **인텔리제이(IntelliJ)에서 내 로컬 WAS의 요청·SQL·로그·에러를 한눈에** — [한국어 설명](#한국어)

No VM options to type, no server to install, no account. Records stay on your PC and nothing is sent over the network.

![Response time distribution](docs/images/overview.png)

## New in 0.9.3

- **Problems and how to fix them**: errors, N+1, slow SQL and slow calls are found for you, with the cause and what to try
- **Log search**: find log lines across all requests by words and level
- **Easier to use**: every feature has its own tab, and the options are together in View settings

## Screenshots

**Problems and how to fix them** — errors, N+1 and slow spots are found for you, with the evidence and what to try. Built-in rules, no AI service

![Problems and how to fix them](docs/images/problems.png)

**Search the logs** — across all recorded requests, by words and level. Click a line to open its request

![Log search](docs/images/logs.png)

**Find where the time went** — requests by URL, or their SQL by statement

| By URL | By SQL |
|---|---|
| ![By URL](docs/images/by-url.png) | ![By SQL](docs/images/by-sql.png) |

**Method flow** — Controller → Service → Repository with the slowest method marked

![Method flow](docs/images/flow.png)

**Startup analysis** — where the startup time went, and the slowest steps with the bean they belong to

![Startup analysis](docs/images/startup.png)

**SQL with bind values** — the same statement run again and again is flagged as N+1

![SQL and N+1](docs/images/sql-n1.png)

**Errors** — the method that threw, the message, and the stack trace (click a line to open it in the editor)

| Flow | Stack trace |
|---|---|
| ![Error flow](docs/images/error.png) | ![Stack trace](docs/images/stack.png) |

**Before and after a restart** — fix the code, restart, and compare the same URL. Here the N+1 fix took SQL from 7 to 1 per request. The first request of each run is left out (JVM warm-up).

![Compare before and after a restart](docs/images/compare.png)

Screenshots are made with the sample app in [`sample/boot`](sample/boot).

## Features

- **Response time distribution chart**: every request is a dot, errors are red, batch runs are squares, restarts are marked. Click a dot for details, drag to list requests. Live, or look back by period or date
- **Problems**: errors, N+1, slow SQL, slow outgoing calls and slow app code, most costly first, with the SQL, method or source line behind each one and suggestions on how to fix it. Built-in rules on your PC, nothing is sent anywhere
- **Log search** across all recorded requests: words, `"exact phrase"`, `-exclude` and level
- **Search** by URL, query parameter, SQL text or MyBatis mapper ID; filter by WAS and errors
- **URL filter**: hide polling or batch URLs from a list with counts or by `*` pattern; hidden URLs are saved
- **By URL / By SQL** summaries: count, errors, average, p95, max and total time
- **Request detail** in a popup: time split into app code, SQL and outgoing HTTP, the slowest spots, arrow keys to move between requests; method flow on a time axis, SQL with timing, keyword highlighting and bind values ("Copy SQL with values"; "Hide bind values on screen" setting for presentations), N+1 detection, outgoing HTTP calls (RestTemplate, RestClient, Apache HttpClient 4/5, OkHttp, Feign), logs of that request only (Logback, Log4j2), errors including ones handled by Spring MVC
- **Startup analysis**: component scan, beans, database connection, your own methods and SQL, slowest steps first; compare with the previous startup
- **Compare** with the previous request, the last one before a restart, or a pinned request
- **Jump to code**: mapper ID → statement in the mapper XML, flow method → source, stack trace line → that line
- **Batch jobs**: `@Scheduled`, Quartz and Spring Batch are recorded like requests
- **Debug and hot swap** keep working while the agent is attached
- English and Korean, light and dark (follows the IDE or OS, or pick one)

## Supported

- IntelliJ IDEA 2024.2 or later, Community edition included
- Tomcat 9 and 10 (javax and jakarta): external Tomcat with Smart Tomcat, embedded Tomcat in Spring Boot
- Applications on Java 8 or later. Any JDBC driver and connection pool, MyBatis 3.2.8 or later

Not covered yet: apps started by Gradle tasks (`bootRun`, `tomcatRun`), async threads (including WebClient), the JDK's own HTTP clients, WebFlux, servers other than Tomcat.

## Installation

### From [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/37487-backendlab-apm)

1. Open IntelliJ IDEA
2. Go to **Settings** > **Plugins** > **Marketplace**
3. Search for **BackendLab APM**
4. Click **Install**

### Install from Disk

1. Download the latest release `.zip` file
2. Go to **Settings** > **Plugins** > **⚙️** > **Install Plugin from Disk...**
3. Select the downloaded `.zip` file

### Use

1. Run or debug your app from IntelliJ IDEA as usual (Smart Tomcat, Spring Boot or Application run configuration). The agent is attached automatically
2. Open **Tools** > **BackendLab APM** > **Open Dashboard** (or **Open in Browser**: `http://localhost:7070`)

## Build

```
./gradlew build                 # build and test (agent tests use embedded Tomcat 9 and 10)
./gradlew :plugin:buildPlugin   # plugin/build/distributions/backendlab-apm-<version>.zip
```

| Folder | Contents |
| --- | --- |
| `agent/` | Java agent attached to the WAS (Java 8 bytecode, relocated ByteBuddy). Writes records only |
| `plugin/` | IntelliJ plugin: adds `-javaagent`, local web server (127.0.0.1:7070), jump to code |
| `web/` | Dashboard (plain JavaScript and Canvas, no CDN) |
| `sample/war` | Test WAR for an external Tomcat 9 |
| `sample/boot` | Spring Boot 3.5 test app |

Records are written to `~/.backendlab-apm/<WAS name>/<date>.jsonl`.

## Bug Reports & Suggestions

Found a bug or have a suggestion? Please [open an issue](https://github.com/conven/backendlab-apm/issues) or contact us at [koojaeken@gmail.com](mailto:koojaeken@gmail.com).

## Links

- **Author**: 구제근 · [BackendLab](https://backend-lab.com/about)
- **JetBrains Marketplace**: [plugins.jetbrains.com/plugin/37487-backendlab-apm](https://plugins.jetbrains.com/plugin/37487-backendlab-apm)
- **Homepage**: [backend-lab.com/tools/backendlab-apm](https://backend-lab.com/tools/backendlab-apm)
- **Source code**: [github.com/conven/backendlab-apm](https://github.com/conven/backendlab-apm)
- **Introduction post (Korean)**: [IntelliJ에서 바로 보는 무료 로컬 APM을 만들었습니다](https://velog.io/@backend-lab/IntelliJ%EC%97%90%EC%84%9C-%EB%B0%94%EB%A1%9C-%EB%B3%B4%EB%8A%94-%EB%AC%B4%EB%A3%8C-%EB%A1%9C%EC%BB%AC-APM%EC%9D%84-%EB%A7%8C%EB%93%A4%EC%97%88%EC%8A%B5%EB%8B%88%EB%8B%A4)

## License

This project is licensed under the [MIT License](LICENSE).

---

## 한국어

### 인텔리제이(IntelliJ)에서 쓰는 로컬 개발용 APM

평소처럼 IntelliJ에서 Tomcat이나 Spring Boot를 실행하면, 요청마다 응답시간·SQL·로그·에러·메서드 흐름을 볼 수 있습니다. VM 옵션 입력, 서버 설치, 계정이 필요 없고 기록은 내 PC(`~/.backendlab-apm`)에만 남습니다.

### 0.9.3에서 달라진 점

- **문제점과 해결 가이드**: 에러, N+1, 느린 SQL, 느린 호출을 찾아 원인과 해볼 일을 알려줍니다
- **로그 검색**: 모든 요청의 로그를 단어와 레벨로 찾습니다
- **쉬워진 화면**: 기능마다 탭이 생겼고, 옵션은 보기 설정에 모았습니다

### 지원 기능

- **응답시간 분포도**: 요청 하나가 점 하나. 파랑은 정상, 빨강은 에러, 네모는 배치, 초록 점선은 WAS 재시작. 점을 누르면 상세, 드래그하면 요청 목록
- **문제점과 해결 가이드**: 에러, N+1, 느린 SQL, 느린 외부 호출, 느린 앱 코드를 찾아 근거(SQL, 메서드, 소스 줄)와 해볼 일을 알려줍니다. 내 PC에서 정해진 규칙으로만 찾고 외부로 보내지 않습니다
- **로그 검색**: 기록된 모든 요청의 로그를 단어, `"정확한 문구"`, `-제외할 말`, 레벨로 찾기
- **검색**: URL, 쿼리 파라미터, SQL 문, MyBatis mapper ID로 찾기. WAS별·에러만 걸러 보기
- **URL 필터**: 계속 올라오는 폴링·배치 URL을 건수 목록이나 `*` 패턴으로 숨기기. 숨긴 URL은 저장
- **URL별 / SQL별 요약**: 건수, 에러, 평균, p95, 최대, 총 시간. 시간을 가장 많이 쓴 곳을 바로 찾습니다
- **요청 상세**(팝업): 시간을 앱 코드·SQL·외부 호출로 나눠 보기, 느린 곳, 방향키로 앞뒤 요청 이동. 시간 눈금이 있는 메서드 흐름(가장 느린 메서드 표시), SQL 예약어 색·바인드 값("값 넣은 SQL 복사", 발표용 "화면에서 바인드 값 숨기기" 설정), N+1 의심, 외부 HTTP 호출(RestTemplate, RestClient, Apache HttpClient 4/5, OkHttp, Feign), 그 요청의 로그만, 에러(Spring MVC가 처리한 예외 포함)
- **기동 분석**: 컴포넌트 스캔, Bean, DB 연결, 내 메서드, SQL 중 어디서 기동 시간이 걸렸는지, 느린 단계부터. 직전 기동과 비교
- **수정 전후 비교**: 직전 요청, 재시작 전 요청, 고정한 요청과 비교. 각 실행의 첫 요청은 JVM 워밍업이라 빼고 셉니다
- **코드로 이동**: mapper ID → XML 쿼리, 흐름의 메서드 → 소스, 스택트레이스 줄 → 그 줄
- **배치**: `@Scheduled`, Quartz, Spring Batch도 요청처럼 기록
- 에이전트를 붙여도 **디버그와 핫스왑**이 그대로 됩니다
- 영어/한국어, 라이트/다크(IDE·OS 설정을 따르거나 직접 선택)

### 지원 환경

- IntelliJ IDEA 2024.2 이상, 무료(Community) 버전 포함
- Tomcat 9, 10(javax, jakarta): Smart Tomcat으로 띄운 외부 Tomcat, Spring Boot 내장 Tomcat
- Java 8 이상 애플리케이션, 모든 JDBC 드라이버와 커넥션 풀, MyBatis 3.2.8 이상

아직 안 되는 것: Gradle 작업(`bootRun`, `tomcatRun`)으로 띄운 앱, 비동기 스레드(WebClient 포함), JDK 기본 HTTP 클라이언트, WebFlux, Tomcat 외 서버.

### 설치 방법

1. **Settings** > **Plugins** > **Marketplace**에서 **BackendLab APM**을 검색해 설치합니다. ([마켓 페이지](https://plugins.jetbrains.com/plugin/37487-backendlab-apm))
   또는 `.zip`을 받아 **Settings** > **Plugins** > **⚙️** > **Install Plugin from Disk...**로 설치합니다.
2. IntelliJ에서 평소처럼 실행(Run)하거나 디버그(Debug)합니다. 에이전트는 자동으로 붙습니다.
3. **Tools** > **BackendLab APM** > **대시보드 열기**(또는 **브라우저로 열기**: `http://localhost:7070`)

### 자주 묻는 질문

- **VM 옵션을 넣어야 하나요?** 아니요. 플러그인이 실행할 때 자동으로 붙입니다.
- **데이터가 밖으로 나가나요?** 아니요. 내 PC에만 저장하고, 화면 서버는 127.0.0.1에서만 접속을 받습니다.
- **운영 서버에 써도 되나요?** 로컬 개발용입니다. 운영 서버에는 붙이지 마세요.

버그 제보 · 기능 제안은 [GitHub 이슈](https://github.com/conven/backendlab-apm/issues)로 남겨 주세요.

📝 만든 이야기와 사용 예: [IntelliJ에서 바로 보는 무료 로컬 APM을 만들었습니다 (velog)](https://velog.io/@backend-lab/IntelliJ%EC%97%90%EC%84%9C-%EB%B0%94%EB%A1%9C-%EB%B3%B4%EB%8A%94-%EB%AC%B4%EB%A3%8C-%EB%A1%9C%EC%BB%AC-APM%EC%9D%84-%EB%A7%8C%EB%93%A4%EC%97%88%EC%8A%B5%EB%8B%88%EB%8B%A4)

만든 사람: 구제근 · [백엔드랩 backend-lab](https://backend-lab.com/about)
