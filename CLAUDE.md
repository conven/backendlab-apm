# BackendLab APM

IntelliJ에서 WAS를 실행하면 브라우저에서 응답시간 분포도, SQL, 로그, 메서드 흐름을 볼 수 있는 **로컬 개발용 APM 플러그인**.
JetBrains Marketplace에 BackendLab 이름으로 공개할 예정이다.

이 파일이 최신 기준이다. 결정이 바뀌면 이 파일부터 고친다.

## 작업 규칙

- 사용자와는 한국어로, 짧게 대화한다. 긴 문서를 만들지 않는다.
- 한 번에 한 단계만 개발한다. 완료 기준을 실제 실행으로 확인한 뒤 사용자에게 보여주고 다음 단계로 간다.
- 실행해 보지 않은 것은 "확인 안 함"이라고 말한다.
- 라이브러리와 버전은 시작할 때 공식 문서에서 최신 안정 버전을 확인한다.
- 회사 코드, 실제 테이블명, 실제 SQL, 접속 정보를 저장소, 테스트, 스크린샷에 넣지 않는다.
- 회사 프로젝트는 테스트 대상으로 실행만 한다. 파일을 수정하지 않는다.
- 코드에 X-View, JENNIFER 같은 타사 제품명을 쓰지 않는다. 화면 용어는 "응답시간 분포도"로 한다.
- 사용자에게 VM 옵션을 넣으라고 안내하지 않고, VM 옵션을 전제로 기능을 설계하지 않는다. 설정은 플러그인이 정해서 에이전트 인자로 넘긴다. VM 옵션(`-Dbackendlab.apm.*`)은 테스트용 내부 수단일 뿐이다.

## 차별점 (우선순위 판단 기준)

1. 분포도에서 드래그해 요청을 고른다
2. 수정 전후 요청을 비교한다
3. MyBatis mapper ID를 누르면 IDE에서 XML이 열린다
4. 외부 Tomcat + 무료 IntelliJ 환경을 제대로 지원한다

## 개발환경

| 항목 | 결정 |
| --- | --- |
| 빌드 JDK | 21 |
| 빌드 도구 | Gradle Wrapper, Kotlin DSL, 멀티 모듈 |
| 플러그인 언어 | Java |
| 플러그인 빌드 | IntelliJ Platform Gradle Plugin 2.x |
| 지원 IDE | IntelliJ IDEA 2024.2(242) 이상, 무료 기능만으로 동작 |
| 에이전트 언어 | Java, **바이트코드 타깃 8** (레거시 프로젝트 지원) |
| 계측 | ByteBuddy, 패키지 relocate 필수 |
| 화면 | 순수 JavaScript + Canvas. 외부 CDN 금지 |
| 웹 서버 | JDK 내장 `com.sun.net.httpserver.HttpServer` |
| 테스트 | JUnit 5, 내장 Tomcat 9와 10, H2, MyBatis 3.2.8 |

에이전트는 ByteBuddy 외의 의존성을 두지 않는다.

## 구조

```
WAS(에이전트) ─→ 로컬 파일 ─→ 플러그인(웹 서버, localhost:7070) ─→ 브라우저
```

```
agent/    WAS에 붙는 에이전트. 파일에 쓰기만 한다
plugin/   에이전트 주입, 파일 읽기, 웹 서버, 설정, XML 이동
web/      화면. 빌드 결과를 plugin에 포함
sample/   테스트용 샘플 앱 (WAR + Spring Boot)
```

- 에이전트는 포트를 모른다. 그래서 포트를 바꿔도 WAS 재시작이 필요 없다.
- 플러그인은 파일에 추가된 내용을 0.5초 간격으로 읽어 SSE로 브라우저에 보낸다.
- 실시간과 이력은 같은 파일을 쓴다. WAS를 꺼도 이력이 보인다.
- 웹 서버는 application 단위 서비스로 하나만 띄운다. 프로젝트 창이 여러 개여도 공유한다.

### 저장

- 위치: `~/.backendlab-apm/<WAS 이름>/<날짜>.jsonl`, 요청 하나가 한 줄
- 기록은 별도 스레드에서 한다. 큐가 차면 WAS를 막지 말고 버린 뒤 버린 건수를 센다.
- 쓰는 중인 마지막 줄은 읽지 않는다.
- WAS 시작 시 PID와 시작 시각을 남기고, 플러그인은 PID로 실행 여부를 판단한다.
- 기본 보관 7일, 고정한 요청은 같은 폴더의 `pinned.jsonl`에 원본 줄을 복사해 보존한다(정리 대상 아님).
- WAS 시작 때 `{"t":"start"}` 줄을 남긴다. 요청 ID는 `pid-순번`이라 pid가 다르면 다른 실행(재시작 전후)이다.

## 계측 지점

| 대상 | 지점 | 비고 |
| --- | --- | --- |
| 요청 | `org.apache.catalina.core.StandardHostValve.invoke` | 리플렉션으로 읽어 javax/jakarta 모두 지원 |
| 앱이 처리한 예외 | `DispatcherServlet.processHandlerException` | 200으로 응답해도 에러로 표시 |
| mapper | `BaseExecutor.query`(인자 6개), `update` | `getId()`, `getResource()` |
| SQL | `prepareStatement`, `prepareCall`, `execute*` | 커넥션 풀 래퍼 중복은 호출 깊이로 제거 |
| 바인드 값 | `PreparedStatement.set*(int, …)`, `clearParameters` | 기본 켜짐(사용자 결정). 에이전트 인자 `bind=false`로 끈다(플러그인 설정에서 넘김). 끄면 계측하지 않는다. 값 200자, 이진/스트림은 `(binary)`. 화면에 "값 넣은 SQL 복사" |
| 로그 | Logback, Log4j2 | 요청 스레드의 로그만 |
| 외부 HTTP | Spring `AbstractClientHttpRequest.execute()`(RestTemplate, RestClient), Apache HttpClient 4/5 `InternalHttpClient`·`MinimalHttpClient.doExecute`, OkHttp `RealCall.execute()`(3.x `okhttp3.RealCall`, 4.x 이상 `okhttp3.internal.connection.RealCall`), Feign `Client$Default`·`DefaultClient.execute`(13 이상은 DefaultClient) | 겹치면(RestTemplate 안의 HttpClient 등) 호출 깊이로 가장 바깥만. `d.http`에 메서드·URL·상태·시간·`f`, 요약 `hc`(건수)·`ht`(시간). 응답 상태를 읽은 시점까지를 시간으로 잰다(HttpURLConnection은 상태를 읽을 때 응답을 기다림). WebClient(비동기), JDK `HttpURLConnection`·`java.net.http.HttpClient`(부트스트랩 클래스) 직접 호출은 제외 |
| 배치 | `@Scheduled` 메서드, Quartz `Job.execute`, Spring Batch `AbstractJob.execute` | 요청처럼 한 건으로 기록(`k:batch`), 분포도에 네모로 표시. Spring Batch는 스텝이 실패해도 예외 없이 FAILED로 끝나므로 잡 상태로 에러를 정하고, 잡 저장소(`SimpleJobRepository`) 안의 메타데이터 SQL은 남기지 않는다 |
| 앱 기동 | 한 건의 뿌리: `StandardContext.startInternal`(외부 Tomcat), `SpringApplication.run(String[])`. 단계: `createBean`, `invokeBeanFactoryPostProcessors`(컴포넌트 스캔), `refresh`, `DefaultLifecycleProcessor.doStart`, `callRunner`, `ContextConfig.webConfig`, `StandardJarScanner.scan`, `listenerStart`·`filterStart`·`loadOnStartup`, MyBatis `XMLMapperBuilder.parse`, JDBC `Driver.connect` | 요청과 같은 줄 형식(`k:startup`, 단계 종류는 흐름 노드의 `k`)으로 `startup.jsonl`에 따로 쓴다(최근 20~40건). `pre` = JVM 시작부터 기동 시작까지. 단계 상한 5,000, 1ms 미만이고 안이 빈 단계는 건수만(`small`). 접속 주소의 계정과 옵션은 지운다. 기동 스레드 밖의 작업은 안 보이고, 끝나지 않는 러너가 있으면 기록이 남지 않는다 |
| 메서드 흐름 | `@Controller`, `@RestController`, `@Service`, `@Repository`, `@Component`(메타 어노테이션 포함) | 기본 켜짐, 에이전트 인자 `flow=false`로 끈다. 같은 이름 필드가 있는 getter/setter, DTO/VO/Entity, 프록시, 프레임워크 패키지, 예외 클래스 제외. jar에서 읽은 클래스(라이브러리, 사내 공통 jar)는 빼고 빌드 폴더·`WEB-INF/classes`·`BOOT-INF/classes`(Spring Boot 3.2+ fat jar의 `jar:nested:…/!BOOT-INF/classes/!/` 포함)의 프로젝트 클래스만 넣는다. 어노테이션 없는 클래스는 `packages=`(프로젝트 자동, jar 제외)와 `extra=`(사용자가 넣은 패키지, jar 안도 포함)로 추가한다. SQL과 로그는 실행한 메서드 노드를 가리킨다(`f`) |

위 Tomcat 9, MyBatis 3.2.8, Spring 5.3 메서드는 소스에서 존재를 확인했다. 로그(Logback, Log4j2), 외부 HTTP(RestTemplate 기본·HttpClient 5 경유, HttpClient 4/5, OkHttp 3/5, Feign 13), `@Scheduled`, Quartz, 메서드 흐름, 에이전트를 붙인 상태의 디버거 핫스왑(JDI redefineClasses), Spring Batch 5.2(실제 JobRepository + H2)는 테스트로 확인했다.

필수 규칙:

- 계측 코드의 예외를 앱으로 전파하지 않는다. 에이전트가 실패해도 WAS는 기동해야 한다.
- 요청이 끝나면 ThreadLocal을 반드시 지운다.
- 클래스에 필드나 메서드를 추가하지 않는다. 디버그 핫스왑을 유지하기 위해서다.
- 요청당 상한을 둔다: SQL 500건, HTTP 호출 500건, 메서드 1,000건, 로그 1,000줄. 넘으면 건수만 센다.
- WAS 기동을 늦추지 않는다: 라이브러리 패키지는 이름으로 먼저 건너뛰고(`Skip`, 계측 지점만 예외), 타입 정보는 클래스로더별로 캐시한다(`TypeCache`). 클래스마다 콘솔 로그를 찍지 않는다. 커넥션 풀은 건너뛰어도 드라이버가 계측되어 SQL은 한 번만 기록된다.

1차 제외: 비동기 스레드(WebClient 포함), JDK 기본 HTTP 클라이언트 직접 호출, WebFlux, Tomcat 외 WAS, 운영 서버.

## 화면

한 페이지에서 실시간과 이력을 모두 본다.

- 위: WAS 선택, 기간(실시간, 10분, 1시간, 오늘, 날짜 선택), 에러만, URL 검색. 1366px 이상에서 한 줄. 연결 상태(실시간/이력)는 분포도 제목 줄
- 가운데: 분포도. 가로 시각, 세로 응답시간, 에러는 빨간 점. 통계(요청·에러·평균·p95·최대)는 제목 줄에 글자로 넣는다
- 위 탭(`#nav`): 분포도, 문제점(건수), 느린 요청, 에러(건수), URL별, SQL별, 로그, 기동(기동 중 표시), 고정됨. 드래그를 몰라도 모든 기능을 쓸 수 있게 한다. 분포도 탭은 분포도만(드래그하면 아래 목록), 나머지는 위 분포도 + 아래 목록(기간 전체, 드래그하면 그 구간만 `구간 ✕`). 기동·고정됨은 분포도를 숨긴다. 실시간 기간이면 1초마다 바뀐 것이 있을 때 목록을 다시 그리고, 상세를 보거나 글자를 고르는 중에는 멈춘다
- 로그 탭: 요청·배치·기동 기록에 든 로그를 `/api/logs`(`LogSearch`)로 찾는다. 띄어 쓰면 모두 포함, "따옴표"는 그대로, `-`는 제외. 로거 이름·메시지·예외가 대상이고 대소문자와 연속 공백은 무시. 레벨 버튼(건수)으로 거르고, 클래스 이름을 누르면 검색어에 넣고, 줄을 누르면 그 요청의 로그 탭이 그 줄을 강조해 열린다. 최근 5,000줄까지 받아 1,000줄까지 그린다. 요청 밖 스레드의 로그는 기록하지 않으므로 없다
- 문제점과 해결 가이드(`web/guide.js`, AI 없이 정해진 규칙): 요청 요약으로 종류를 고르고(에러, N+1, SQL 30개 이상, 500ms 이상이면서 SQL·외부 호출·앱 코드가 절반 이상, 1분 넘는 기동) 종류+URL로 묶어 많이 잃은 순. 펼치면 대표 요청의 상세를 읽어 근거(SQL·mapper ID, 반복하는 메서드, 스택의 첫 앱 줄)와 할 일을 보인다. 상세에는 "해결 가이드" 탭, 분포도 위에는 "먼저 볼 것" 3개(종류별 하나). 에러는 예외 종류·메시지·Caused by 를 규칙표(`ERRORS`)에서 위에서부터 찾는다. 확실하지 않은 것은 "추정", "~일 수 있습니다"로 쓴다. 규칙이나 문구를 넣으면 i18n.js 에 한국어도 넣는다
- 보기 설정(오른쪽 위): 세로 최대, 테마, 언어, 정적 파일, 배치. 세로 최대를 바꿨거나 배치를 껐으면 버튼에 색으로 표시
- 빈 화면: 필터에 가려졌는지, 실시간이면 서버 실행 → 기동 → 화면 열기 중 어디인지 보인다
- 상세는 팝업(같은 페이지 안, `#pop`)으로 띄운다. 위에 소요시간·앱 코드·SQL·외부 호출, 왼쪽에 비율 막대와 느린 곳 5개(누르면 그 탭), 오른쪽에 탭. 앱 코드 = 소요시간 - SQL - 외부 호출. 목록에서 열었으면 ‹ › 나 ←→ 로 앞뒤 요청(보던 탭 유지). Esc·바깥 누르기로 팝업만 닫고, 한 번 더 Esc 면 목록을 닫고 실시간으로. 폭 900px 이하면 왼쪽을 숨기고 화면을 채운다
- 흐름의 막대는 위 시간 눈금과 같은 자리에 맞춘다(들여쓰기는 첫 칸만). 색은 초록 앱 코드, 파랑 SQL, 주황 외부 호출
- 점 클릭은 상세로, 드래그는 요청 목록으로 간다. 드래그 네모와 마우스 표시 링은 캔버스가 아니라 HTML로 즉시 그린다(차트는 0.2초마다 다시 그림)
- "URL별" 탭: 고른 요청을 메서드+URL(쿼리 제외, WAS 전체면 WAS별)로 묶어 건수·에러·평균·p95·최대·총 시간(건수×평균)·SQL 평균을 보여준다. 줄을 누르면 그 URL 요청 목록으로 간다
- "SQL별" 탭: 고른 요청의 SQL을 문장별로 묶어 실행 횟수·요청 수·에러·평균·최대·총 시간과 mapper ID를 보여준다(재료는 `/api/sqls`, 묶기는 화면이 고른 요청으로). 요청당 5회 이상이면 `× N` 표시. 줄을 누르면 그 SQL을 실행한 요청 목록으로 가고, 상세는 SQL 탭에서 그 문장을 강조한다
- 검색창은 URL·쿼리 파라미터(`?a=1`)와 SQL 문·mapper ID를 함께 찾는다. SQL은 목록 요약에 없어서 서버가 기간 안 상세에서 찾는다(`/api/find`, 소문자·공백 무시). 실시간이면 3초마다 다시 찾는다
- URL 필터(검색창 옆 "URL 숨기기" 버튼): 기간 안의 메서드+URL(쿼리 제외, 배치는 `BATCH 이름`)을 많은 순으로 보이고 체크를 풀면 숨긴다. 찾은 글자로 "모두 숨기기"를 하면 `*글자*` 패턴으로 저장해 앞으로 들어올 URL도 숨긴다(`*` = 아무 글자, 대소문자 무시). 숨기면 분포도·통계·목록 모두에서 빠진다(에러도). 저장은 `~/.backendlab-apm/excludes.txt`(한 줄에 하나, `GET/POST /api/excludes`), 브라우저와 IDE 도구 창이 같이 쓴다. 요청에는 포트를 기록하지 않는다(WAS 선택으로 구분)
- 값 숨기기(IDE 설정 "화면에서 바인드 값 숨기기", 발표·화면 공유용): 켜면 서버가 상세를 보내기 전에 SQL 바인드 값(`"p"`)을 빼고 `"hv":1`을 붙인다. 바로 적용, 이미 기록된 요청에도 적용, 기록 파일은 그대로. URL 쿼리 문자열·로그·에러 메시지 속 값은 숨기지 않는다
- 기동 탭: 위에 WAS마다 마지막 기동 카드(JVM 시작부터의 총 시간, 지난번과의 차이, 뜨는 중이면 경과 시간), 아래에 지난 기동 목록. "기동 중"은 화면이 추정한다(실행 중인데 이번 pid의 기동 기록도 요청도 없음, 30분까지). 누르면 상세가 열린다. "느린 곳" 탭은 종류별 합(더하면 전체)과 안쪽 단계를 뺀 시간이 긴 30개, 앱 메서드·DB 연결은 만들던 Bean(← 이름)을 같이 보인다. 직전 기동과 비교는 5ms 이상 달라진 단계만. 목록은 `/api/startups`. 분포도와 통계에는 넣지 않는다
- 테마: 보기 설정에서 자동·라이트·다크(`apm.theme`에 저장). 자동은 IDE 도구 창이면 IDE 테마, 브라우저면 OS 설정
- SQL 색: 예약어·문자열·숫자·주석·`?`를 CSS 변수(`--sq-*`) 색으로. SQL 탭, N+1 안내, SQL별, 비교, 흐름의 SQL 줄. 글자는 textContent 로만 넣는다. 화면에 보일 때만 칠하고 한 줄로 잘리는 곳은 앞 400자만(펼치면 전체) 칠한다. 전부 칠하면 긴 SQL 수백 개에서 요소가 수십만 개가 된다
- 에러 탭의 스택트레이스 `파일.java:줄`을 누르면 IDE에서 그 줄을 연다(`kind=line`, 중첩 클래스는 바깥 클래스 파일, 소스가 없으면 메서드로). 라이브러리 줄은 흐리게
- 이력 보기의 "데이터 구간만": 가로축을 요청이 있는 구간(양옆 3%, 최소 1분)으로 좁힌다
- 드래그하거나 과거를 고르면 차트를 멈추고 "새 요청 N건"을 표시한다. 누르면 실시간으로 돌아간다.
- 상세 탭: 흐름(메서드 트리, 느린 곳과 에러 위치 강조, SQL·HTTP·경고 로그는 실행한 메서드 아래), SQL, HTTP(외부 호출이 있는 요청만, 400 이상·예외는 빨갛게, 부른 메서드 ↗), 로그, 에러
- 같은 SQL이 5회 이상이면 "N+1 의심"을 표시한다.
- 비교: 상세에서 "직전 요청과 비교", "재시작 전과 비교"(같은 메서드+URL, 다른 pid), "고정한 요청과 비교". 실행이 다르면 같은 URL 전체의 중앙값·평균·p95(`/api/same`)를 먼저 보이고(각 실행에 3건 이상이면 첫 요청은 워밍업이라 뺀다), 두 요청의 소요시간, SQL 문장별 횟수·시간, 외부 HTTP(메서드+URL 쿼리 제외별), 메서드별 시간을 전/후/변화로 보여준다
- 이력: 기간을 고르면 `/api/history`로 한 번에 읽고, 재시작 시점을 초록 점선으로 표시한다
- mapper ID와 흐름의 메서드(↗)를 누르면 `POST /api/open`(Origin + `X-APM` 헤더 검사)으로 플러그인이 열린 프로젝트에서 찾아 연다. XML은 resource 경로 → 파일 이름 → namespace 순으로 찾고, 소스(`/src/`)를 빌드 결과보다 먼저 연다
- 영어 기본, 한국어 지원
- 라이트/다크: 색은 전부 CSS 변수(`style.css` 맨 위), 캔버스도 같은 변수를 읽는다. `?theme=dark|light`가 있으면 그것, 없으면 OS 설정(`prefers-color-scheme`). IDE 도구 창은 `JBColor.isBright()`로 `?theme=`를 붙이고, IDE 테마를 바꾸면 `LafManagerListener`가 `apmSetTheme()`만 불러 다시 읽지 않는다

## 플러그인

- `com.intellij.java.programPatcher` 확장점으로 `-javaagent`를 추가한다.
- 대상: Smart Tomcat(메인 클래스 `org.apache.catalina.startup.Bootstrap`)과 Spring Boot
- Smart Tomcat의 Run/Debug 실행기는 IntelliJ 표준 실행기를 상속하므로 주입 가능한 구조다(소스 확인, 실제 IDE 실행은 확인 안 함).
- Gradle 작업(bootRun, appRun, tomcatRun 등)으로 띄우면 IntelliJ가 JVM을 직접 만들지 않아 주입되지 않는다. 실행할 때 한 번 알림을 띄운다(`GradleRunNotice`, "다시 보지 않기").
- 설정(Settings > Tools > BackendLab APM, `backendlab-apm.xml`, application 단위): 사용 여부, 포트(기본 7070), 보관 기간(7일), 메서드 흐름, 프로젝트 패키지 자동 추적(기본 켜짐), 추가 패키지, 바인드 값 저장(기본 켜짐)
- 에이전트 인자는 플러그인이 만든다: `name=실행구성,bind=false,flow=false,packages=a;b,extra=c`(extra = 설정의 추가 패키지). 자동 패키지는 모듈의 운영 소스 루트에서 폴더가 하나뿐인 동안 내려가 갈라지는 곳(두 단계 이상)이다(`ProjectPackages`).
- Tools > BackendLab APM 하위 메뉴: 대시보드 열기(IDE 도구 창, JCEF로 같은 localhost 화면. JCEF를 못 쓰면 브라우저), 브라우저로 열기, 기록 삭제. 도구 창 위에 새로고침·브라우저로 열기 버튼, 포트를 바꾸면 열린 도구 창도 새 주소로 다시 연다. 기록 삭제는 WAS(전체 또는 하나)를 골라 지운다. 고정한 요청은 선택해야 지운다. 실행 중인 WAS가 쓰는 파일은 지우지 않고 비운다(에이전트가 이어 쓰기로 열어 둠). 멈춘 WAS는 남는 것이 없으면 폴더째 지운다(`WasDirs.delete`).
- 포트 변경은 IDE 재시작 없이 적용한다. 사용 중이면 다른 포트로 바꾸지 말고 알림과 설정 열기 버튼을 띄운다.
- 에이전트 관련 설정은 다음 WAS 실행부터 적용된다고 안내한다.
- 문구: 플러그인은 `messages/ApmBundle(_ko).properties`, 화면은 `web/i18n.js`(키 = 영어 원문). 화면 언어는 IDE 언어(`/api/config`)를 따르고 화면 오른쪽 위에서 바꿀 수 있다.

## 보안

- `127.0.0.1`에만 바인딩한다. `Host` 헤더를 검사하고, POST는 `Origin`도 검사한다.
- 외부로 데이터를 보내지 않는다.
- SQL, 로그, 예외 메시지는 화면에 넣을 때 반드시 이스케이프한다.

## 개발 단계

| 단계 | 내용 | 완료 기준 |
| --- | --- | --- |
| 1 | 요청 계측, 파일 저장, 플러그인 최소판(주입 + 웹 서버), 분포도 | Smart Tomcat에서 Run과 Debug로 켜면 1초 안에 점이 찍히고 에러는 빨갛다 |
| 2 | 클릭, 드래그, SQL, mapper, 로그, 에러 상세, 배치, 바인드 값 | 느린 요청의 원인 SQL과 에러 로그를 화면에서 찾는다 |
| 3 | 메서드 흐름 | 흐름이 보이고 디버그 핫스왑이 그대로 된다 |
| 4 | 이력 조회, 비교, mapper XML 열기 | 수정하고 재시작한 뒤에도 전후를 비교한다 |
| 5 | 설정 완성, 영어/한국어, 마켓 등록 준비 | Plugin Verifier 통과, 새 환경에서 설치만으로 동작 |

공통 기준: 에이전트를 켰을 때 평균 응답시간 증가 5% 이내(메서드 추적 제외), WAS 추가 힙 50MB 이내.

## 다음 할 일 (0.9.4 후보)

1. 기동 중에 지금 하는 단계를 보이고, 끝나지 못한 기동도 남긴다(에이전트 변경 필요)
2. 기동 "느린 곳"에 클래스별 합계(같은 클래스의 메서드 여러 개가 흩어져 보임)
3. "화면에서 바인드 값 숨기기"를 켜면 DB 접속 주소도 가린다
4. 에이전트가 기동에 더하는 시간 줄이기(Bean 약 3,000개 WAR: 4.1초 → 5.7초)
5. 실제 Java 8에서 외부 Tomcat 시험(바이트코드만 8로 맞췄고 실행은 확인 안 함)

나중에: SQL 결과 건수·fetch 시간, 지금 처리 중인 요청, 커넥션 풀 대기, 트랜잭션, 요청을 글로 복사, 패키지별 작은 Bean 합계

## Git

- 저장소: `conven/backendlab-apm`. JSP Syntax Highlighter와 같은 방식으로 공개하고 MIT 라이선스(저작권 BackendLab)로 한다. Vendor는 `BackendLab`(이메일·홈페이지), 설명 끝에 GitHub 소스·이슈 링크. README는 영어 먼저, 아래에 한국어
- 새 버전을 올릴 때 README, 마켓 설명(`plugin.xml`), 홈페이지 위쪽의 "달라진 점"을 그 버전 내용으로 바꾼다
- 마켓용 스크린샷은 `docs/images`(영어 화면, `sample/boot` 데이터)를 쓴다
- `main`은 항상 설치 가능한 상태로 두고, 단계마다 `feature/1-chart`처럼 브랜치를 만든다.
- 단계가 끝나면 `main`에 합치고 `v0.1.0`부터 태그를 단다.
- 커밋과 푸시는 사용자가 요청할 때 한다.

## 시작할 때 할 일

1. PC의 OS, JDK, Git, IntelliJ 버전을 확인하고 부족한 것만 알려준다.
2. 이름은 **BackendLab APM**, 플러그인 ID는 `com.backendlab.apm`, Gradle group은 `com.backendlab`이다. 마켓 등록 후 ID는 바꿀 수 없으니 등록 전에 사용자에게 한 번 더 확인한다.
3. 테스트할 프로젝트의 실행 옵션에 제니퍼 등 다른 에이전트가 있는지 확인한다. 있으면 빼고 시험한다.
4. 프로젝트 뼈대를 만들고 빌드를 확인한 뒤 1단계를 시작한다.
