package com.backendlab.apm.agent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 요청(또는 배치 실행) 하나의 기록. 스레드마다 하나이고, 끝나면 ThreadLocal 에서 반드시 지운다.
 * 인라인된 advice 에서 호출하므로 public static 메서드만 진입점이다. 어떤 예외도 밖으로 던지지 않는다.
 */
public final class Trace {
    static final int MAX_SQL = 500;
    static final int MAX_LOG = 1000;
    static final int MAX_STMT_MAP = 2000;
    /**
     * SQL 은 자르지 않는다(사용자 결정). 같은 문장은 요청마다 한 번만 저장하므로 N+1 이어도 커지지 않는다.
     * 반복문으로 만든 거대한 IN 목록 같은 비정상 입력에서 WAS 메모리를 지키는 안전 상한만 둔다.
     */
    static final int MAX_SQL_TEXT = 1000000;
    static final int MAX_LOG_TEXT = 2000;
    static final int MAX_URI = 2000;
    static final int MAX_STACK_FRAMES = 40;
    static final int N_PLUS_ONE = 5;
    static final int MAX_METHODS = 1000;
    static final int MAX_PARAMS = 200;
    static final int MAX_PARAM_TEXT = 200;
    static final int MAX_HTTP = 500;
    /** 기동 기록의 단계(Bean 등) 상한 */
    static final int MAX_STARTUP_NODES = 5000;
    /** 기동 기록에서 이보다 짧고 안에 아무것도 없는 단계는 건수와 시간만 센다 */
    static final long STARTUP_MIN_NANOS = 1000000L;

    /** 외부 HTTP 호출 종류 (advice 가 넘긴다) */
    public static final int HTTP_SPRING = 1;
    public static final int HTTP_APACHE4 = 2;
    public static final int HTTP_APACHE5 = 3;
    public static final int HTTP_OKHTTP = 4;
    public static final int HTTP_FEIGN = 5;

    private static final ThreadLocal<Trace> CURRENT = new ThreadLocal<Trace>();
    private static final AtomicLong SEQ = new AtomicLong();
    private static final String[] ERROR_ATTRS = {
            "jakarta.servlet.error.exception", "javax.servlet.error.exception"
    };

    private final long startNanos = System.nanoTime();
    private final long startMillis = System.currentTimeMillis();
    private int depth = 1;

    private final StringBuilder sqls = new StringBuilder();
    private int sqlCount;
    private int sqlDropped;
    private long sqlNanos;
    private final Map<String, Integer> sqlRepeat = new HashMap<String, Integer>();
    /** SQL 문장 -> 처음 기록한 번호. 같은 문장은 두 번째부터 번호만 남긴다("qr") */
    private final Map<String, Integer> sqlFirst = new HashMap<String, Integer>();
    private final IdentityHashMap<Object, String> stmtSql = new IdentityHashMap<Object, String>();
    private final IdentityHashMap<Object, ArrayList<String>> stmtParams = new IdentityHashMap<Object, ArrayList<String>>();
    private int bindDepth;

    // 메서드 흐름: 호출 순서(전위)대로 쌓고, 스택에는 노드 번호(-1 = 상한 초과로 버림)를 둔다
    private final ArrayList<FlowNode> flow = new ArrayList<FlowNode>();
    private int[] flowStack = new int[32];
    private int flowTop;
    private int flowDropped;
    private Throwable flowLastThrown;
    private int prepDepth;
    /** 외부 HTTP 호출: 클라이언트가 겹치면(RestTemplate 안의 Apache HttpClient 등) 가장 바깥만 기록한다 */
    private int httpDepth;
    private final StringBuilder https = new StringBuilder();
    private int httpCount;
    private int httpDropped;
    private long httpNanos;
    private int execDepth;

    private final ArrayList<String> mapperStack = new ArrayList<String>();
    private final Map<String, String> mapperRes = new LinkedHashMap<String, String>();

    private final StringBuilder logs = new StringBuilder();
    private int logCount;
    private int logDropped;
    private int logDepth;

    /** 앱 기동 기록이면 단계 노드의 상한과 정리가 다르다 */
    private boolean startup;
    /** SQL, 로그, HTTP 가 가리키는 가장 큰 노드 번호. 이 노드까지는 지우지 않는다 */
    private int flowRef = -1;
    private int beans;
    private int smallNodes;
    private long smallNanos;

    private Throwable error;
    /** Spring Batch 잡 저장소(메타데이터 테이블) 안에서 실행한 SQL 은 앱 SQL 이 아니라 남기지 않는다 */
    private int quiet;
    private boolean errorHandled;

    private Trace() {
    }

    // ---------------------------------------------------------------- 요청 / 배치

    /** @return 시작 nanoTime, 이미 기록 중이면(중첩) 0 */
    public static long beginRequest() {
        return begin();
    }

    public static void endRequest(long start, Object request, Object response, Throwable thrown) {
        Trace t = end(start);
        if (t == null) {
            return;
        }
        try {
            t.finishRequest(request, response, thrown);
        } catch (Throwable ignore) {
            // 앱으로 전파하지 않는다
        }
    }

    public static long beginBatch() {
        return begin();
    }

    public static void endBatch(long start, String name, Throwable thrown) {
        Trace t = end(start);
        if (t == null) {
            return;
        }
        try {
            t.finishBatch(name, thrown);
        } catch (Throwable ignore) {
            // 앱으로 전파하지 않는다
        }
    }

    /** Quartz Job: 실제 Job 클래스 이름 */
    public static void endBatchOf(long start, Object job, Throwable thrown) {
        if (start != 0L) {
            endBatch(start, job == null ? "Quartz job" : "Quartz " + job.getClass().getName(), thrown);
        } else {
            end(0L);
        }
    }

    /** Spring Batch AbstractJob: Job 이름. 스텝이 실패하면 예외 없이 FAILED 로 끝나므로 잡 상태로 에러를 정한다 */
    public static void endSpringBatch(long start, Object job, Object execution, Throwable thrown) {
        if (start != 0L) {
            try {
                Trace t = CURRENT.get();
                if (t != null && t.error == null && thrown == null
                        && "FAILED".equals(String.valueOf(Reflect.call(execution, "getStatus")))) {
                    Object failures = Reflect.call(execution, "getAllFailureExceptions");
                    Object first = failures instanceof java.util.List && !((java.util.List<?>) failures).isEmpty()
                            ? ((java.util.List<?>) failures).get(0) : null;
                    t.error = first instanceof Throwable ? (Throwable) first : new IllegalStateException("Spring Batch job FAILED");
                }
            } catch (Throwable ignore) {
                // 상태를 못 읽으면 예외 여부로만 판단한다
            }
            String name = Reflect.str(job, "getName");
            endBatch(start, "Spring Batch " + (name != null ? name : job == null ? "job" : job.getClass().getName()), thrown);
        } else {
            end(0L);
        }
    }

    private static long begin() {
        Trace t = CURRENT.get();
        if (t != null) {
            t.depth++;
            return 0L;
        }
        t = new Trace();
        CURRENT.set(t);
        return t.startNanos;
    }

    /** 가장 바깥 호출이 끝나면 ThreadLocal 을 지우고 Trace 를 돌려준다. */
    private static Trace end(long start) {
        Trace t = CURRENT.get();
        if (t == null) {
            return null;
        }
        if (start == 0L) {
            t.depth--;
            return null;
        }
        CURRENT.remove();
        return t;
    }

    // ---------------------------------------------------------------- 앱 기동

    /** 뿌리(기동 한 건)의 enter 값. nanoTime 과 섞이지 않게 정해 둔 값 */
    private static final long STARTUP_ROOT = Long.MIN_VALUE;

    /** @return 뿌리면 STARTUP_ROOT, 기동 안의 단계면 시작 nanoTime, 기동 중이 아니면 0 */
    public static long startupEnter(String type, String method, Object self, Object[] args) {
        Trace t = CURRENT.get();
        try {
            if (t == null) {
                if (!"startInternal".equals(method) && !(type.endsWith(".SpringApplication") && "run".equals(method))) {
                    return 0L;
                }
                t = new Trace();
                t.startup = true;
                CURRENT.set(t);
                return STARTUP_ROOT;
            }
            if (!t.startup) {
                return 0L; // 요청 중에 만드는 Bean 등은 남기지 않는다
            }
            Object a0 = args != null && args.length > 0 ? args[0] : null;
            Object a1 = args != null && args.length > 1 ? args[1] : null;
            String kind;
            String cls = type;
            String label = method;
            if ("createBean".equals(method)) {
                kind = "bean";
                t.beans++;
                label = String.valueOf(a0);
                String bean = Reflect.str(a1, "getBeanClassName");
                String factory = Reflect.str(a1, "getFactoryMethodName");
                if (factory != null) {
                    // @Bean 메서드: 만든 설정 클래스를 보여준다
                    Object meta = Reflect.call(a1, "getFactoryMethodMetadata");
                    String declaring = Reflect.str(meta, "getDeclaringClassName");
                    cls = declaring != null ? declaring : bean != null ? bean : Reflect.str(a1, "getFactoryBeanName");
                } else {
                    cls = bean;
                }
            } else if ("connect".equals(method)) {
                kind = "connect";
                label = jdbcUrl(String.valueOf(a0));
            } else if ("parse".equals(method)) {
                kind = "mapper";
                label = String.valueOf(Reflect.field(self, "resource"));
            } else if ("scan".equals(method)) {
                kind = "jar";
                label = String.valueOf(a0);
            } else if ("webConfig".equals(method)) {
                kind = "web";
            } else if ("invokeBeanFactoryPostProcessors".equals(method)) {
                kind = "scan";
            } else if ("refresh".equals(method)) {
                kind = "context";
                cls = self == null ? type : self.getClass().getName();
            } else if ("doStart".equals(method)) {
                kind = "lifecycle";
                label = String.valueOf(a1);
            } else if ("callRunner".equals(method)) {
                kind = "runner";
                cls = a0 == null ? type : a0.getClass().getName();
                label = "run";
            } else if ("startInternal".equals(method)) {
                kind = "tomcat";
                label = contextName(self);
            } else if ("run".equals(method)) {
                kind = "context";
            } else {
                kind = "tomcat";
            }
            return t.push(cls == null ? "" : cls, cut(label, MAX_PARAM_TEXT), kind);
        } catch (Throwable e) {
            return 0L;
        }
    }

    public static void startupExit(long start, Object self, Throwable thrown) {
        if (start == 0L) {
            return;
        }
        if (start != STARTUP_ROOT) {
            flowExit(start, thrown);
            return;
        }
        Trace t = CURRENT.get();
        CURRENT.remove();
        if (t == null) {
            return;
        }
        try {
            // Spring Boot DevTools 는 main 스레드의 run 을 예외로 끝내고 다른 스레드에서 다시 띄운다
            if (thrown != null && thrown.getClass().getName().endsWith("SilentExitException")) {
                return;
            }
            t.finishStartup(self, thrown);
        } catch (Throwable ignore) {
            // 앱으로 전파하지 않는다
        }
    }

    private static String contextName(Object context) {
        String path = Reflect.str(context, "getPath");
        return path == null || path.isEmpty() ? "/" : path;
    }

    /** 접속 주소에서 옵션과 계정을 뺀다. jdbc:oracle:thin:user/pw@host, jdbc:x://user:pw@host */
    static String jdbcUrl(String url) {
        int end = url.length();
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == '?' || c == ';') {
                end = i;
                break;
            }
        }
        String u = url.substring(0, end);
        int at = u.lastIndexOf('@');
        if (at < 0) {
            return u;
        }
        int from = u.indexOf("//");
        if (from >= 0 && from < at) {
            from += 2;
        } else {
            from = 0;
            for (int n = 0; n < 3; n++) { // jdbc:제품:종류:
                int colon = u.indexOf(':', from);
                if (colon < 0 || colon > at) {
                    break;
                }
                from = colon + 1;
            }
        }
        return u.substring(0, from) + u.substring(at);
    }

    private void finishStartup(Object self, Throwable thrown) {
        long nanos = System.nanoTime() - startNanos;
        Object main = Reflect.call(self, "getMainApplicationClass");
        String name = main instanceof Class ? ((Class<?>) main).getName()
                : self != null && self.getClass().getName().endsWith("SpringApplication") ? "Spring Boot" : contextName(self);
        Throwable err = thrown;
        boolean failed = thrown != null;
        if (!failed && "FAILED".equals(Reflect.str(self, "getStateName"))) {
            // Tomcat 은 리스너 예외를 삼키고 상태만 FAILED 로 둔다
            failed = true;
            err = flowLastThrown;
        }
        StringBuilder sb = head(nanos);
        sb.append(",\"k\":\"startup\",\"m\":\"STARTUP\",\"u\":");
        Json.str(sb, cut(name, MAX_URI));
        sb.append(",\"s\":0,\"pre\":").append(Math.max(0L, startMillis - RecordWriter.jvmStart()))
                .append(",\"beans\":").append(beans);
        if (smallNodes > 0) {
            sb.append(",\"small\":").append(smallNodes).append(",\"smallMs\":");
            ms(sb, smallNanos);
        }
        tail(sb, err, failed);
    }

    // ---------------------------------------------------------------- 앱이 처리한 예외

    /**
     * DispatcherServlet.processHandlerException 이 끝날 때. 예외 리졸버가 처리했으면(다시 던지지 않았으면)
     * 응답이 200 이어도 에러로 표시하고, 다시 던졌으면 처리되지 않은 에러로 둔다.
     */
    public static void handlerException(Object ex, Throwable rethrown) {
        Trace t = CURRENT.get();
        if (t != null && t.error == null && ex instanceof Throwable) {
            t.error = (Throwable) ex;
            t.errorHandled = rethrown == null;
        }
    }

    // ---------------------------------------------------------------- JDBC

    /** Spring Batch JobRepository 안: 메타데이터 SQL 을 기록하지 않는다 */
    public static void quietEnter() {
        Trace t = CURRENT.get();
        if (t != null) {
            t.quiet++;
        }
    }

    public static void quietExit() {
        Trace t = CURRENT.get();
        if (t != null && t.quiet > 0) {
            t.quiet--;
        }
    }

    /** @return 가장 바깥 prepare 면 시작 nanoTime, 아니면 0 (커넥션 풀 래퍼 중복 제거) */
    public static long prepareEnter() {
        Trace t = CURRENT.get();
        if (t == null) {
            return 0L;
        }
        return t.prepDepth++ == 0 ? System.nanoTime() : 0L;
    }

    public static void prepareExit(long start, Object statement, Object sql, Throwable thrown) {
        Trace t = CURRENT.get();
        if (t == null) {
            return;
        }
        t.prepDepth--;
        if (start == 0L) {
            return;
        }
        try {
            if (thrown != null) {
                // 문법 오류 등은 prepare 에서 실패한다. execute 가 없으니 여기서 SQL 한 건으로 남긴다
                t.addSql(sql instanceof String ? (String) sql : null, start, System.nanoTime() - start, thrown, null);
            } else if (statement != null && sql instanceof String && t.stmtSql.size() < MAX_STMT_MAP) {
                t.stmtSql.put(statement, (String) sql);
            }
        } catch (Throwable ignore) {
            // 앱으로 전파하지 않는다
        }
    }

    public static long executeEnter() {
        Trace t = CURRENT.get();
        if (t == null) {
            return 0L;
        }
        return t.execDepth++ == 0 ? System.nanoTime() : 0L;
    }

    public static void executeExit(long start, Object statement, Object[] args, Throwable thrown) {
        Trace t = CURRENT.get();
        if (t == null) {
            return;
        }
        t.execDepth--;
        if (start == 0L) {
            return;
        }
        try {
            long nanos = System.nanoTime() - start;
            boolean direct = args != null && args.length > 0 && args[0] instanceof String;
            String sql = direct ? (String) args[0] : t.stmtSql.get(statement);
            t.addSql(sql, start, nanos, thrown, direct ? null : t.stmtParams.get(statement));
        } catch (Throwable ignore) {
            // 앱으로 전파하지 않는다
        }
    }

    /** PreparedStatement.set* / clearParameters. 커넥션 풀 래퍼 중복을 막으려고 가장 바깥 호출만 기록한다. */
    public static boolean bindEnter() {
        Trace t = CURRENT.get();
        return t != null && t.bindDepth++ == 0;
    }

    public static void bindExit(boolean outer, Object statement, String method, Object[] args) {
        Trace t = CURRENT.get();
        if (t == null) {
            return;
        }
        t.bindDepth--;
        if (!outer || statement == null) {
            return;
        }
        try {
            if ("clearParameters".equals(method)) {
                t.stmtParams.remove(statement);
                return;
            }
            if (args == null || args.length < 2 || !(args[0] instanceof Integer)) {
                return;
            }
            int index = (Integer) args[0];
            if (index < 1 || index > MAX_PARAMS) {
                return;
            }
            ArrayList<String> params = t.stmtParams.get(statement);
            if (params == null) {
                if (t.stmtParams.size() >= MAX_STMT_MAP) {
                    return;
                }
                params = new ArrayList<String>();
                t.stmtParams.put(statement, params);
            }
            while (params.size() < index) {
                params.add(null);
            }
            params.set(index - 1, literal(method, args[1]));
        } catch (Throwable ignore) {
            // 앱으로 전파하지 않는다
        }
    }

    /** 바인드 값을 SQL 리터럴 모양의 문자열로 바꾼다. 이진/스트림 값은 내용을 읽지 않는다. */
    static String literal(String method, Object v) {
        if ("setNull".equals(method) || v == null) {
            return "NULL";
        }
        if (method.endsWith("Stream") || method.endsWith("Reader") || "setBytes".equals(method)
                || method.endsWith("Blob") || method.endsWith("Clob") || v instanceof byte[]) {
            return "(binary)";
        }
        if (v instanceof Number || v instanceof Boolean) {
            return String.valueOf(v);
        }
        String text = String.valueOf(v);
        if (text.length() > MAX_PARAM_TEXT) {
            text = text.substring(0, MAX_PARAM_TEXT) + "...";
        }
        return "'" + text.replace("'", "''") + "'";
    }

    // ---------------------------------------------------------------- 메서드 흐름

    /** @return 시작 nanoTime, 기록 중인 요청/배치가 없으면 0 */
    public static long flowEnter(String type, String method) {
        Trace t = CURRENT.get();
        if (t == null) {
            return 0L;
        }
        try {
            return t.push(type, method, null);
        } catch (Throwable e) {
            return 0L;
        }
    }

    private long push(String type, String method, String kind) {
        long now = System.nanoTime();
        int index = -1;
        if (flow.size() < (startup ? MAX_STARTUP_NODES : MAX_METHODS)) {
            index = flow.size();
            flow.add(new FlowNode(now, type, method, flowTop, kind));
        } else {
            flowDropped++;
        }
        if (flowTop == flowStack.length) {
            int[] grown = new int[flowStack.length * 2];
            System.arraycopy(flowStack, 0, grown, 0, flowTop);
            flowStack = grown;
        }
        flowStack[flowTop++] = index;
        return now == 0L ? 1L : now;
    }

    public static void flowExit(long start, Throwable thrown) {
        if (start == 0L) {
            return;
        }
        Trace t = CURRENT.get();
        if (t == null || t.flowTop == 0) {
            return;
        }
        try {
            int index = t.flowStack[--t.flowTop];
            if (index < 0) {
                return;
            }
            FlowNode n = t.flow.get(index);
            n.nanos = System.nanoTime() - n.start;
            if (thrown != null) {
                // 같은 예외가 위로 전파되면 처음 던진 곳만 에러 위치로 표시한다
                if (thrown != t.flowLastThrown) {
                    t.flowLastThrown = thrown;
                    n.error = cut(String.valueOf(thrown), MAX_LOG_TEXT);
                } else {
                    n.passed = true;
                }
            } else if (t.startup && n.nanos < STARTUP_MIN_NANOS && index == t.flow.size() - 1 && index > t.flowRef) {
                // 기동은 단계가 수천 개다. 짧고 안에 아무것도 없는 끝 노드는 지우고 건수만 센다
                t.flow.remove(index);
                t.smallNodes++;
                t.smallNanos += n.nanos;
            }
        } catch (Throwable ignore) {
            // 앱으로 전파하지 않는다
        }
    }

    /** 지금 실행 중인 메서드 노드 번호, 없으면 -1 */
    private int currentNode() {
        int node = flowTop > 0 ? flowStack[flowTop - 1] : -1;
        flowRef = Math.max(flowRef, node);
        return node;
    }

    static final class FlowNode {
        final long start;
        final String type;
        final String method;
        final int depth;
        /** 기동 단계 종류(bean, mapper, jar ...). 앱 메서드면 null */
        final String kind;
        long nanos = -1L;
        String error;
        boolean passed;

        FlowNode(long start, String type, String method, int depth, String kind) {
            this.start = start;
            this.type = type;
            this.method = method;
            this.depth = depth;
            this.kind = kind;
        }
    }

    // ---------------------------------------------------------------- 외부 HTTP 호출

    /** @return 가장 바깥 호출이면 시작 nanoTime, 아니면 0 */
    public static long httpEnter() {
        Trace t = CURRENT.get();
        if (t == null) {
            return 0L;
        }
        if (t.httpDepth++ != 0) {
            return 0L;
        }
        long now = System.nanoTime();
        return now == 0L ? 1L : now;
    }

    /**
     * @param self 호출 객체(Spring ClientHttpRequest, OkHttp Call)
     * @param args 메서드 인자(Apache: 대상 호스트와 요청, Feign: 요청)
     * @param ret  응답
     */
    public static void httpExit(long start, int kind, Object self, Object[] args, Object ret, Throwable thrown) {
        Trace t = CURRENT.get();
        if (t == null) {
            return;
        }
        if (t.httpDepth > 0) {
            t.httpDepth--;
        }
        if (start == 0L) {
            return;
        }
        try {
            String method = null;
            String url = null;
            int status = 0;
            Object arg0 = args != null && args.length > 0 ? args[0] : null;
            Object arg1 = args != null && args.length > 1 ? args[1] : null;
            switch (kind) {
                case HTTP_SPRING:
                    method = Reflect.str(self, "getMethod");
                    url = Reflect.str(self, "getURI");
                    // HttpURLConnection 기반은 상태를 읽을 때 응답을 기다린다. 앱도 곧 읽으므로 여기서 읽어 시간에 넣는다
                    status = intOf(Reflect.call(Reflect.call(ret, "getStatusCode"), "value"));
                    if (status == 0) {
                        status = intOf(Reflect.call(ret, "getRawStatusCode"));
                    }
                    break;
                case HTTP_APACHE4: {
                    Object line = Reflect.call(arg1, "getRequestLine");
                    method = Reflect.str(line, "getMethod");
                    url = absolute(Reflect.str(arg0, "toURI"), Reflect.str(line, "getUri"));
                    status = intOf(Reflect.call(Reflect.call(ret, "getStatusLine"), "getStatusCode"));
                    break;
                }
                case HTTP_APACHE5:
                    method = Reflect.str(arg1, "getMethod");
                    // 대상 호스트가 없으면 요청에 scheme 과 authority 가 들어 있다
                    url = arg0 == null ? Reflect.str(arg1, "getUri")
                            : absolute(Reflect.str(arg0, "toURI"), Reflect.str(arg1, "getRequestUri"));
                    status = intOf(Reflect.call(ret, "getCode"));
                    break;
                case HTTP_OKHTTP: {
                    Object req = Reflect.call(self, "request");
                    method = Reflect.str(req, "method");
                    url = Reflect.str(req, "url");
                    status = intOf(Reflect.call(ret, "code"));
                    break;
                }
                case HTTP_FEIGN:
                    method = Reflect.str(arg0, "httpMethod");
                    url = Reflect.str(arg0, "url");
                    status = intOf(Reflect.call(ret, "status"));
                    break;
                default:
                    break;
            }
            t.addHttp(method, url, status, start, System.nanoTime() - start, thrown);
        } catch (Throwable ignore) {
            // 앱으로 전파하지 않는다
        }
    }

    private static int intOf(Object v) {
        return v instanceof Integer ? (Integer) v : 0;
    }

    /** Apache 요청 URI 는 경로만일 수 있다. 대상 호스트를 앞에 붙인다 */
    static String absolute(String host, String uri) {
        if (uri == null) {
            return host;
        }
        if (host == null || uri.contains("://")) {
            return uri;
        }
        return host + (uri.startsWith("/") ? "" : "/") + uri;
    }

    private void addHttp(String method, String url, int status, long start, long nanos, Throwable thrown) {
        httpNanos += nanos;
        if (httpCount >= MAX_HTTP) {
            httpDropped++;
            return;
        }
        httpCount++;
        if (https.length() > 0) {
            https.append(',');
        }
        https.append("{\"o\":");
        ms(https, start - startNanos);
        https.append(",\"ms\":");
        ms(https, nanos);
        https.append(",\"m\":");
        Json.str(https, method == null ? "?" : method);
        https.append(",\"u\":");
        Json.str(https, cut(url == null ? "(unknown URL)" : url, MAX_URI));
        if (status > 0) {
            https.append(",\"s\":").append(status);
        }
        int node = currentNode();
        if (node >= 0) {
            https.append(",\"f\":").append(node);
        }
        if (thrown != null) {
            https.append(",\"x\":");
            Json.str(https, cut(String.valueOf(thrown), MAX_LOG_TEXT));
        }
        https.append('}');
    }

    // ---------------------------------------------------------------- MyBatis

    /** @return 스택에 넣었는지 */
    public static boolean mapperEnter(Object mappedStatement) {
        Trace t = CURRENT.get();
        if (t == null) {
            return false;
        }
        try {
            String id = Reflect.str(mappedStatement, "getId");
            if (id == null) {
                return false;
            }
            if (!t.mapperRes.containsKey(id) && t.mapperRes.size() < MAX_SQL) {
                t.mapperRes.put(id, Reflect.str(mappedStatement, "getResource"));
            }
            t.mapperStack.add(id);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    public static void mapperExit(boolean pushed) {
        Trace t = CURRENT.get();
        if (pushed && t != null && !t.mapperStack.isEmpty()) {
            t.mapperStack.remove(t.mapperStack.size() - 1);
        }
    }

    // ---------------------------------------------------------------- 로그 (요청/배치 스레드의 로그만)

    /** Logback ILoggingEvent */
    public static void logback(Object event) {
        Trace t = CURRENT.get();
        if (t == null || event == null) {
            return;
        }
        try {
            Object tp = Reflect.call(event, "getThrowableProxy");
            String x = null;
            if (tp != null) {
                String msg = Reflect.str(tp, "getMessage");
                x = Reflect.str(tp, "getClassName") + (msg == null ? "" : ": " + msg);
            }
            t.addLog(Reflect.str(event, "getLevel"), Reflect.str(event, "getLoggerName"),
                    Reflect.str(event, "getFormattedMessage"), x);
        } catch (Throwable ignore) {
            // 앱으로 전파하지 않는다
        }
    }

    /** Log4j2 LoggerConfig.log(LogEvent, ...). 부모 LoggerConfig 로 재귀하므로 가장 바깥만 기록한다. */
    public static void log4jEnter(Object event) {
        Trace t = CURRENT.get();
        if (t == null || t.logDepth++ != 0 || event == null) {
            return;
        }
        try {
            Throwable thrown = (Throwable) Reflect.call(event, "getThrown");
            t.addLog(Reflect.str(event, "getLevel"), Reflect.str(event, "getLoggerName"),
                    Reflect.str(Reflect.call(event, "getMessage"), "getFormattedMessage"),
                    thrown == null ? null : thrown.toString());
        } catch (Throwable ignore) {
            // 앱으로 전파하지 않는다
        }
    }

    public static void log4jExit() {
        Trace t = CURRENT.get();
        if (t != null) {
            t.logDepth--;
        }
    }

    // ---------------------------------------------------------------- 기록

    private void addSql(String sql, long start, long nanos, Throwable thrown, ArrayList<String> params) {
        if (quiet > 0) {
            return;
        }
        sqlNanos += nanos;
        String text = sql == null ? "(unknown SQL)" : tidySql(sql);
        Integer c = sqlRepeat.get(text);
        if (c != null || sqlRepeat.size() < MAX_SQL) {
            sqlRepeat.put(text, c == null ? 1 : c + 1);
        }
        if (sqlCount >= MAX_SQL) {
            sqlDropped++;
            return;
        }
        int index = sqlCount++;
        if (sqls.length() > 0) {
            sqls.append(',');
        }
        sqls.append("{\"o\":");
        ms(sqls, start - startNanos);
        sqls.append(",\"ms\":");
        ms(sqls, nanos);
        Integer first = sqlFirst.get(text);
        if (first != null) {
            sqls.append(",\"qr\":").append(first.intValue());
        } else {
            sqlFirst.put(text, index);
            sqls.append(",\"q\":");
            Json.str(sqls, cut(text, MAX_SQL_TEXT));
        }
        if (!mapperStack.isEmpty()) {
            sqls.append(",\"mid\":");
            Json.str(sqls, mapperStack.get(mapperStack.size() - 1));
        }
        int node = currentNode();
        if (node >= 0) {
            sqls.append(",\"f\":").append(node);
        }
        if (params != null && !params.isEmpty()) {
            sqls.append(",\"p\":[");
            for (int i = 0; i < params.size(); i++) {
                if (i > 0) {
                    sqls.append(',');
                }
                String p = params.get(i);
                if (p == null) {
                    sqls.append("null");
                } else {
                    Json.str(sqls, p);
                }
            }
            sqls.append(']');
        }
        if (thrown != null) {
            sqls.append(",\"x\":");
            Json.str(sqls, cut(String.valueOf(thrown), MAX_LOG_TEXT));
        }
        sqls.append('}');
    }

    private void addLog(String level, String logger, String msg, String x) {
        if (logCount >= MAX_LOG) {
            logDropped++;
            return;
        }
        logCount++;
        if (logs.length() > 0) {
            logs.append(',');
        }
        logs.append("{\"o\":");
        ms(logs, System.nanoTime() - startNanos);
        logs.append(",\"lv\":");
        Json.str(logs, level);
        logs.append(",\"lg\":");
        Json.str(logs, logger);
        logs.append(",\"msg\":");
        Json.str(logs, cut(msg, MAX_LOG_TEXT));
        int node = currentNode();
        if (node >= 0) {
            logs.append(",\"f\":").append(node);
        }
        if (x != null) {
            logs.append(",\"x\":");
            Json.str(logs, cut(x, MAX_LOG_TEXT));
        }
        logs.append('}');
    }

    private void finishRequest(Object request, Object response, Throwable thrown) {
        long nanos = System.nanoTime() - startNanos;
        String method = Reflect.str(request, "getMethod");
        String uri = Reflect.str(request, "getRequestURI");
        String query = Reflect.str(request, "getQueryString");
        Object st = Reflect.call(response, "getStatus");
        int status = st instanceof Integer ? (Integer) st : 0;
        Object async = Reflect.call(request, "isAsync");

        Throwable err = error != null ? error : thrown;
        if (err == null) {
            for (String attr : ERROR_ATTRS) {
                Object v = Reflect.call(request, "getAttribute", String.class, attr);
                if (v instanceof Throwable) {
                    err = (Throwable) v;
                    break;
                }
            }
        }
        StringBuilder sb = head(nanos);
        sb.append(",\"m\":");
        Json.str(sb, method);
        sb.append(",\"u\":");
        Json.str(sb, cut(uri, MAX_URI));
        if (query != null) {
            sb.append(",\"q\":");
            Json.str(sb, cut(query, MAX_URI));
        }
        sb.append(",\"s\":").append(status);
        if (Boolean.TRUE.equals(async)) {
            sb.append(",\"async\":1");
        }
        tail(sb, err, err != null || status >= 500);
    }

    private void finishBatch(String name, Throwable thrown) {
        long nanos = System.nanoTime() - startNanos;
        StringBuilder sb = head(nanos);
        sb.append(",\"k\":\"batch\",\"m\":\"BATCH\",\"u\":");
        Json.str(sb, cut(name, MAX_URI));
        sb.append(",\"s\":0");
        Throwable err = error != null ? error : thrown;
        tail(sb, err, err != null);
    }

    private StringBuilder head(long nanos) {
        StringBuilder sb = new StringBuilder(512 + sqls.length() + logs.length() + https.length() + flow.size() * 96);
        sb.append("{\"t\":\"req\",\"id\":\"").append(RecordWriter.pid()).append('-').append(SEQ.incrementAndGet())
                .append("\",\"ts\":").append(startMillis)
                .append(",\"ms\":");
        ms(sb, nanos);
        return sb;
    }

    /** 요약 필드 다음에 상세("d")를 마지막 필드로 붙인다. 플러그인은 목록에서 ,"d": 앞까지만 보낸다. */
    private void tail(StringBuilder sb, Throwable err, boolean isError) {
        if (isError) {
            sb.append(",\"e\":1");
        }
        if (err != null) {
            sb.append(",\"x\":");
            String msg = err.getMessage();
            Json.str(sb, cut(err.getClass().getName() + (msg == null ? "" : ": " + msg), 500));
        }
        sb.append(",\"th\":");
        Json.str(sb, Thread.currentThread().getName());
        int sqlTotal = sqlCount + sqlDropped;
        if (sqlTotal > 0) {
            sb.append(",\"sc\":").append(sqlTotal).append(",\"st\":");
            ms(sb, sqlNanos);
        }
        int maxRepeat = 0;
        for (Integer c : sqlRepeat.values()) {
            maxRepeat = Math.max(maxRepeat, c);
        }
        if (maxRepeat >= N_PLUS_ONE) {
            sb.append(",\"n1\":").append(maxRepeat);
        }
        if (logCount + logDropped > 0) {
            sb.append(",\"lc\":").append(logCount + logDropped);
        }
        if (httpCount + httpDropped > 0) {
            sb.append(",\"hc\":").append(httpCount + httpDropped).append(",\"ht\":");
            ms(sb, httpNanos);
        }

        sb.append(",\"d\":{\"sql\":[").append(sqls).append(']');
        if (sqlDropped > 0) {
            sb.append(",\"sqlDrop\":").append(sqlDropped);
        }
        if (!mapperRes.isEmpty()) {
            sb.append(",\"res\":{");
            boolean first = true;
            for (Map.Entry<String, String> e : mapperRes.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                Json.str(sb, e.getKey());
                sb.append(':');
                Json.str(sb, e.getValue());
            }
            sb.append('}');
        }
        sb.append(",\"log\":[").append(logs).append(']');
        if (httpCount > 0) {
            sb.append(",\"http\":[").append(https).append(']');
        }
        if (httpDropped > 0) {
            sb.append(",\"httpDrop\":").append(httpDropped);
        }
        if (!flow.isEmpty()) {
            long now = System.nanoTime();
            sb.append(",\"flow\":[");
            for (int i = 0; i < flow.size(); i++) {
                FlowNode n = flow.get(i);
                if (i > 0) {
                    sb.append(',');
                }
                sb.append("{\"o\":");
                ms(sb, n.start - startNanos);
                sb.append(",\"ms\":");
                ms(sb, n.nanos >= 0 ? n.nanos : now - n.start);
                sb.append(",\"dp\":").append(n.depth).append(",\"c\":");
                Json.str(sb, n.type);
                sb.append(",\"m\":");
                Json.str(sb, n.method);
                if (n.kind != null) {
                    sb.append(",\"k\":\"").append(n.kind).append('"');
                }
                if (n.error != null) {
                    sb.append(",\"x\":");
                    Json.str(sb, n.error);
                } else if (n.passed) {
                    sb.append(",\"xp\":1");
                }
                sb.append('}');
            }
            sb.append(']');
        }
        if (flowDropped > 0) {
            sb.append(",\"flowDrop\":").append(flowDropped);
        }
        if (logDropped > 0) {
            sb.append(",\"logDrop\":").append(logDropped);
        }
        if (err != null) {
            sb.append(",\"err\":{\"type\":");
            Json.str(sb, err.getClass().getName());
            sb.append(",\"msg\":");
            Json.str(sb, cut(err.getMessage(), MAX_LOG_TEXT));
            if (errorHandled) {
                sb.append(",\"handled\":1");
            }
            sb.append(",\"stack\":");
            Json.str(sb, stack(err));
            sb.append('}');
        }
        sb.append("}}");
        if (startup) {
            RecordWriter.offerStartup(sb.toString());
        } else {
            RecordWriter.offer(sb.toString());
        }
    }

    static String stack(Throwable err) {
        StringBuilder sb = new StringBuilder(2048);
        Throwable cur = err;
        int guard = 0;
        while (cur != null && guard++ < 5) {
            if (cur != err) {
                sb.append("\nCaused by: ");
            }
            sb.append(cur);
            StackTraceElement[] st = cur.getStackTrace();
            int n = Math.min(st.length, MAX_STACK_FRAMES);
            for (int i = 0; i < n; i++) {
                sb.append("\n\tat ").append(st[i]);
            }
            if (st.length > n) {
                sb.append("\n\t... ").append(st.length - n).append(" more");
            }
            cur = cur.getCause() == cur ? null : cur.getCause();
        }
        return cut(sb.toString(), 16000);
    }

    /** nanos 를 소수 둘째 자리 ms 로 쓴다. */
    static void ms(StringBuilder sb, long nanos) {
        long v = Math.max(0, nanos) / 10000L;
        sb.append(v / 100).append('.');
        long frac = v % 100;
        if (frac < 10) {
            sb.append('0');
        }
        sb.append(frac);
    }

    /**
     * MyBatis XML 의 들여쓰기와 동적 SQL 이 남긴 빈 줄을 정리한다. 줄 구성은 유지한다.
     * 오른쪽 공백과 빈 줄을 지우고, 공통 들여쓰기(탭은 4칸)를 뺀 뒤 남은 들여쓰기는 공백으로 쓴다.
     * MyBatis 는 문장 앞 공백을 잘라서 첫 줄만 들여쓰기가 없으므로 그때는 둘째 줄부터 공통을 잰다.
     */
    static String tidySql(String sql) {
        String[] lines = sql.trim().split("\\r\\n|\\r|\\n", -1);
        int common = Integer.MAX_VALUE;
        for (int i = 0; i < lines.length; i++) {
            lines[i] = rtrim(lines[i]);
            if (i > 0 && !lines[i].isEmpty()) {
                common = Math.min(common, indent(lines[i]));
            }
        }
        if (common == Integer.MAX_VALUE) {
            return lines[0];
        }
        StringBuilder sb = new StringBuilder(sql.length());
        for (int n = 0; n < lines.length; n++) {
            String l = lines[n];
            if (l.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            int i = 0;
            int width = 0;
            while (i < l.length() && (l.charAt(i) == ' ' || l.charAt(i) == '\t')) {
                width += l.charAt(i) == '\t' ? 4 : 1;
                i++;
            }
            for (int w = n == 0 ? width : width - common; w > 0; w--) {
                sb.append(' ');
            }
            sb.append(l, i, l.length());
        }
        return sb.toString();
    }

    private static String rtrim(String s) {
        int end = s.length();
        while (end > 0 && Character.isWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end);
    }

    private static int indent(String s) {
        int w = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\t') {
                w += 4;
            } else if (c == ' ') {
                w++;
            } else {
                break;
            }
        }
        return w;
    }

    static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
