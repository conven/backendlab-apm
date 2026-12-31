package com.backendlab.apm.server;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 요청·배치·기동 기록에 들어 있는 로그를 찾는다. 새 줄부터 {@link #MAX}줄까지만 남기고, 레벨별 줄 수는 요청마다 전부 센다.
 * 찾는 말: 띄어 쓰면 모두 포함, "따옴표"는 그대로, -는 제외. 로거 이름, 메시지, 예외에서 찾고 대소문자와 연속 공백은 무시한다.
 */
final class LogSearch {
    static final int MAX = 5000;
    /** 응답의 레벨별 줄 수 순서 */
    static final List<String> LEVELS = List.of("ERROR", "WARN", "INFO", "DEBUG");
    private static final String LOG = ",\"log\":[";
    private static final Pattern TERM = Pattern.compile("(-?)\"([^\"]*)\"?|(-?)(\\S+)");

    private record Term(String text, boolean not) {
    }

    private record Row(double time, String key, int index, Map<?, ?> log) {
    }

    private final List<Term> terms = new ArrayList<>();
    private final List<Integer> levels;
    private final PriorityQueue<Row> rows = new PriorityQueue<>((a, b) -> Double.compare(a.time, b.time));
    private final Map<String, int[]> counts = new LinkedHashMap<>();
    private boolean truncated;

    /** levels: 보일 레벨 번호. 비어 있으면 전부 */
    LogSearch(String query, List<Integer> levels) {
        this.levels = levels;
        Matcher m = TERM.matcher(query == null ? "" : query);
        while (m.find()) {
            boolean quoted = m.group(2) != null;
            String text = History.norm(quoted ? m.group(2) : m.group(4));
            if (!text.isEmpty() && !text.equals("-")) terms.add(new Term(text, "-".equals(quoted ? m.group(1) : m.group(3))));
        }
    }

    void scan(Path dir, long from, long to) throws IOException {
        String was = dir.getFileName().toString();
        History.range(dir, from, to, line -> add(was, line), line -> { });
        for (String line : History.startupLines(dir)) {
            long ts = History.ts(line);
            if (ts >= from && ts <= to) add(was, line);
        }
    }

    private void add(String was, String line) {
        // 문자열 안의 따옴표는 이스케이프되므로 이 모양은 구조에서만 나온다
        int d = line.indexOf(",\"d\":{");
        int i = d < 0 ? -1 : line.indexOf(LOG, d);
        if (i < 0) {
            i = d < 0 || !line.startsWith(LOG.substring(1), d + 6) ? -1 : d + 5;
        }
        String id = History.id(line);
        if (i < 0 || id == null) return;
        int start = i + LOG.length() - 1;
        if (line.startsWith("[]", start)) return;
        List<?> logs;
        try {
            if (!(MiniJson.parse(line.substring(start, arrayEnd(line, start))) instanceof List<?> l)) return;
            logs = l;
        } catch (RuntimeException e) {
            return; // 깨진 줄은 건너뛴다
        }
        long ts = History.ts(line);
        String key = was + "/" + id;
        for (int n = 0; n < logs.size(); n++) {
            if (!(logs.get(n) instanceof Map<?, ?> log) || !matches(log)) continue;
            int level = level(log.get("lv"));
            counts.computeIfAbsent(key, k -> new int[LEVELS.size()])[level]++;
            if (!levels.isEmpty() && !levels.contains(level)) continue;
            rows.add(new Row(ts + (log.get("o") instanceof Double o ? o : 0), key, n, log));
            if (rows.size() > MAX) {
                rows.poll();
                truncated = true;
            }
        }
    }

    private boolean matches(Map<?, ?> log) {
        if (terms.isEmpty()) return true;
        String text = History.norm(text(log, "lg") + "\n" + text(log, "msg") + "\n" + text(log, "x"));
        for (Term t : terms) {
            if (text.contains(t.text) == t.not) return false;
        }
        return true;
    }

    private static String text(Map<?, ?> log, String key) {
        return log.get(key) instanceof String s ? s : "";
    }

    static int level(Object level) {
        return switch (String.valueOf(level)) {
            case "ERROR", "FATAL", "SEVERE", "OFF" -> 0;
            case "WARN", "WARNING" -> 1;
            case "DEBUG", "TRACE", "FINE", "FINER", "FINEST", "ALL" -> 3;
            default -> 2;
        };
    }

    /** start 의 '[' 와 짝이 맞는 ']' 다음 위치 */
    private static int arrayEnd(String s, int start) {
        int depth = 0;
        boolean quoted = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quoted) {
                if (c == '\\') i++;
                else if (c == '"') quoted = false;
            } else if (c == '"') {
                quoted = true;
            } else if (c == '[' || c == '{') {
                depth++;
            } else if ((c == ']' || c == '}') && --depth == 0) {
                return i + 1;
            }
        }
        throw new IllegalArgumentException("unclosed array");
    }

    /** {"truncated":bool,"counts":{"WAS id/요청 id":[에러,경고,정보,디버그]},"rows":[{"k":..,"i":몇 번째 로그,"t":시각,"lv":..,"lg":..,"msg":..,"x":..}]} 새 줄부터 */
    String json() {
        StringBuilder sb = new StringBuilder("{\"truncated\":").append(truncated).append(",\"counts\":{");
        String sep = "";
        for (Map.Entry<String, int[]> e : counts.entrySet()) {
            sb.append(sep);
            ApmWebServer.str(sb, e.getKey());
            int[] c = e.getValue();
            sb.append(":[").append(c[0]).append(',').append(c[1]).append(',').append(c[2]).append(',').append(c[3]).append(']');
            sep = ",";
        }
        sb.append("},\"rows\":[");
        List<Row> list = new ArrayList<>(rows);
        list.sort((a, b) -> a.time != b.time ? Double.compare(b.time, a.time) : Integer.compare(b.index, a.index));
        sep = "";
        for (Row r : list) {
            sb.append(sep).append("{\"k\":");
            ApmWebServer.str(sb, r.key);
            sb.append(",\"i\":").append(r.index).append(",\"t\":").append((long) r.time);
            for (String f : new String[]{"lv", "lg", "msg", "x"}) {
                if (!(r.log.get(f) instanceof String v)) continue;
                sb.append(",\"").append(f).append("\":");
                ApmWebServer.str(sb, v);
            }
            sb.append('}');
            sep = ",";
        }
        return sb.append("]}").toString();
    }
}
