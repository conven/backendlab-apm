package com.backendlab.apm.agent;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 요청 시작/끝 처리. Catalina Request/Response 는 리플렉션으로 읽어 javax/jakarta 모두 지원한다.
 * 인라인된 advice 에서 호출하므로 public 이어야 한다.
 */
public final class RequestTracker {
    private static final ThreadLocal<int[]> DEPTH = new ThreadLocal<int[]>();
    private static final AtomicLong SEQ = new AtomicLong();
    private static final int MAX_URI = 2000;
    private static final int MAX_MSG = 500;

    private static final String[] ERROR_ATTRS = {
            "jakarta.servlet.error.exception", "javax.servlet.error.exception"
    };

    private static final ClassValue<Accessors> ACCESSORS = new ClassValue<Accessors>() {
        @Override
        protected Accessors computeValue(Class<?> type) {
            return new Accessors(type);
        }
    };

    private RequestTracker() {
    }

    /** @return 시작 nanoTime, 중첩 호출이면 0 */
    public static long enter() {
        int[] d = DEPTH.get();
        if (d == null) {
            d = new int[1];
            DEPTH.set(d);
        }
        return d[0]++ == 0 ? System.nanoTime() : 0L;
    }

    public static void exit(long start, Object request, Object response, Throwable thrown) {
        int[] d = DEPTH.get();
        if (d != null && --d[0] <= 0) {
            DEPTH.remove(); // 요청이 끝나면 반드시 지운다
        }
        if (start == 0L) {
            return;
        }
        try {
            record(System.nanoTime() - start, request, response, thrown);
        } catch (Throwable t) {
            // 앱으로 전파하지 않는다
        }
    }

    private static void record(long nanos, Object request, Object response, Throwable thrown) {
        Accessors rq = ACCESSORS.get(request.getClass());
        Accessors rs = ACCESSORS.get(response.getClass());
        String method = (String) Accessors.call(rq.getMethod, request);
        String uri = (String) Accessors.call(rq.getRequestURI, request);
        String query = (String) Accessors.call(rq.getQueryString, request);
        Object statusObj = Accessors.call(rs.getStatus, response);
        int status = statusObj instanceof Integer ? (Integer) statusObj : 0;
        Object async = Accessors.call(rq.isAsync, request);

        Throwable error = thrown;
        if (error == null && rq.getAttribute != null) {
            for (String attr : ERROR_ATTRS) {
                Object v = Accessors.call(rq.getAttribute, request, attr);
                if (v instanceof Throwable) {
                    error = (Throwable) v;
                    break;
                }
            }
        }
        boolean isError = error != null || status >= 500;

        long ms100 = nanos / 10000L; // 0.01ms 단위
        long now = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"t\":\"req\",\"id\":\"").append(RecordWriter.pid()).append('-').append(SEQ.incrementAndGet())
                .append("\",\"ts\":").append(now - nanos / 1000000L)
                .append(",\"ms\":").append(ms100 / 100).append('.');
        long frac = ms100 % 100;
        if (frac < 10) {
            sb.append('0');
        }
        sb.append(frac);
        sb.append(",\"m\":");
        Json.str(sb, method);
        sb.append(",\"u\":");
        Json.str(sb, cut(uri, MAX_URI));
        if (query != null) {
            sb.append(",\"q\":");
            Json.str(sb, cut(query, MAX_URI));
        }
        sb.append(",\"s\":").append(status);
        if (isError) {
            sb.append(",\"e\":1");
        }
        if (error != null) {
            sb.append(",\"x\":");
            String msg = error.getMessage();
            Json.str(sb, cut(error.getClass().getName() + (msg == null ? "" : ": " + msg), MAX_MSG));
        }
        if (Boolean.TRUE.equals(async)) {
            sb.append(",\"async\":1");
        }
        sb.append(",\"th\":");
        Json.str(sb, Thread.currentThread().getName());
        sb.append('}');
        RecordWriter.offer(sb.toString());
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max) + "...";
    }

    static final class Accessors {
        final Method getMethod;
        final Method getRequestURI;
        final Method getQueryString;
        final Method getAttribute;
        final Method getStatus;
        final Method isAsync;

        Accessors(Class<?> type) {
            getMethod = find(type, "getMethod");
            getRequestURI = find(type, "getRequestURI");
            getQueryString = find(type, "getQueryString");
            getAttribute = find(type, "getAttribute", String.class);
            getStatus = find(type, "getStatus");
            isAsync = find(type, "isAsync");
        }

        private static Method find(Class<?> type, String name, Class<?>... params) {
            try {
                Method m = type.getMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (Throwable t) {
                return null;
            }
        }

        static Object call(Method m, Object target, Object... args) {
            if (m == null) {
                return null;
            }
            try {
                return m.invoke(target, args);
            } catch (Throwable t) {
                return null;
            }
        }
    }
}
