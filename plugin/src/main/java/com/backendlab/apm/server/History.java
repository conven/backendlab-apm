package com.backendlab.apm.server;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 날짜별 jsonl 파일과 고정(pinned.jsonl) 파일을 읽는다. 줄 전체를 파싱하지 않고 요약 필드만 문자열로 꺼낸다.
 * 요약 필드(id, ts, ms, m, u ...)는 자유 문자열(x, th)과 상세(d)보다 앞에 온다.
 */
final class History {
    static final String PINNED = "pinned.jsonl";
    /** 앱 기동 기록(k:startup). 요청 파일과 따로 둔다 */
    static final String STARTUP = "startup.jsonl";
    static final String REQ = "{\"t\":\"req\"";
    static final String START = "{\"t\":\"start\"";
    /** 이전 요청을 찾을 때 거슬러 올라가는 최대 일수 (보관 기간보다 조금 길게) */
    static final int LOOKBACK_DAYS = 31;

    private History() {
    }

    static LocalDate day(long ts) {
        return Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalDate();
    }

    static long ts(String line) {
        int i = line.indexOf("\"ts\":");
        if (i < 0) return -1;
        long v = 0;
        int j = i + 5;
        for (; j < line.length(); j++) {
            char c = line.charAt(j);
            if (c < '0' || c > '9') break;
            v = v * 10 + (c - '0');
        }
        return j == i + 5 ? -1 : v;
    }

    /** 처음 나오는 "key":"..." 의 원문(이스케이프된 그대로). 요약 필드에만 쓴다. */
    static String str(String line, String key) {
        String k = "\"" + key + "\":\"";
        int i = line.indexOf(k);
        if (i < 0) return null;
        int s = i + k.length();
        for (int j = s; j < line.length(); j++) {
            char c = line.charAt(j);
            if (c == '\\') j++;
            else if (c == '"') return line.substring(s, j);
        }
        return null;
    }

    /** 상세("d") 안의 SQL 문("q")이나 mapper ID("mid")에 needle 이 들어 있는지. needle 은 {@link #norm} 한 값.
     *  JSON 문자열 안의 따옴표는 이스케이프되므로 "q":" 는 구조에서만 나온다. */
    static boolean sqlMatches(String line, String needle) {
        int d = line.indexOf(",\"d\":{");
        if (d < 0) return false;
        for (String key : new String[]{"\"q\":\"", "\"mid\":\""}) {
            for (int i = line.indexOf(key, d); i >= 0; i = line.indexOf(key, i + 1)) {
                StringBuilder sb = new StringBuilder();
                int j = i + key.length();
                for (; j < line.length(); j++) {
                    char c = line.charAt(j);
                    if (c == '"') break;
                    if (c != '\\' || j + 1 >= line.length()) {
                        sb.append(c);
                        continue;
                    }
                    char e = line.charAt(++j);
                    if (e == 'u' && j + 4 < line.length()) {
                        try {
                            sb.append((char) Integer.parseInt(line.substring(j + 1, j + 5), 16));
                        } catch (NumberFormatException ex) {
                            sb.append(' ');
                        }
                        j += 4;
                    } else {
                        sb.append(e == 'n' || e == 'r' || e == 't' ? ' ' : e);
                    }
                }
                if (norm(sb.toString()).contains(needle)) return true;
            }
        }
        return false;
    }

    /** 검색 비교용: 소문자, 연속 공백은 하나로. */
    static String norm(String s) {
        return s.toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    static String id(String line) {
        return str(line, "id");
    }

    /** 요청 ID 는 "pid-순번" 이다. 같은 pid 면 같은 WAS 실행(재시작 전/후 구분). */
    static String pid(String id) {
        int i = id.indexOf('-');
        return i > 0 ? id.substring(0, i) : id;
    }

    static void eachLine(Path f, Consumer<String> c) throws IOException {
        if (!Files.isRegularFile(f)) return;
        try (BufferedReader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            String line;
            while ((line = r.readLine()) != null) {
                c.accept(line);
            }
        }
    }

    /** from~to 사이 파일의 요청과 시작 기록. 쓰는 중인 마지막 줄은 개행 전이라 그대로 두면 깨진 줄이 될 수 있어 거른다. */
    static void range(Path dir, long from, long to, Consumer<String> req, Consumer<String> start) throws IOException {
        for (LocalDate d = day(from); !d.isAfter(day(to)); d = d.plusDays(1)) {
            eachLine(dir.resolve(d + ".jsonl"), line -> {
                if (!line.endsWith("}")) return;
                boolean isReq = line.startsWith(REQ);
                if (!isReq && !line.startsWith(START)) return;
                long ts = ts(line);
                if (ts < from || ts > to) return;
                (isReq ? req : start).accept(line);
            });
        }
    }

    /** 요청 하나. 기록 시각의 날짜 파일과 다음 날, 그다음 고정 파일에서 찾는다. */
    static String find(Path dir, String id, long ts) throws IOException {
        String prefix = REQ + ",\"id\":\"" + id + "\"";
        LocalDate day = day(ts);
        for (LocalDate d : new LocalDate[]{day, day.plusDays(1)}) {
            String hit = first(dir.resolve(d + ".jsonl"), prefix);
            if (hit != null) return hit;
        }
        // 기동 기록은 여러 날이 한 파일이라 pid 가 다시 쓰였을 수 있다. 시각까지 맞춘다
        String startup = first(dir.resolve(STARTUP), prefix + ",\"ts\":" + ts + ",");
        return startup != null ? startup : first(dir.resolve(PINNED), prefix);
    }

    private static String first(Path f, String prefix) throws IOException {
        if (!Files.isRegularFile(f)) return null;
        try (BufferedReader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith(prefix)) return line;
            }
        }
        return null;
    }

    /**
     * 같은 요청(메서드 + URL, 배치는 이름)의 바로 앞 기록. otherRun 이면 다른 WAS 실행(재시작 전)의 것만 찾는다.
     * 고정한 요청도 후보에 넣어, 보관 기간이 지나도 고정한 "수정 전" 요청과 비교할 수 있게 한다.
     */
    static String previous(Path dir, String target, boolean otherRun) throws IOException {
        String m = str(target, "m"), u = str(target, "u"), id = id(target);
        long ts = ts(target);
        if (m == null || u == null || id == null || ts < 0) return null;
        String pid = pid(id);
        String[] best = {null};
        long[] bestTs = {-1};
        Consumer<String> check = line -> {
            if (!line.startsWith(REQ) || !line.endsWith("}")) return;
            long t = ts(line);
            if (t < 0 || t > ts || t <= bestTs[0]) return;
            String lid = id(line);
            if (lid == null || lid.equals(id)) return;
            if (otherRun && pid(lid).equals(pid)) return;
            if (!m.equals(str(line, "m")) || !u.equals(str(line, "u"))) return;
            best[0] = line;
            bestTs[0] = t;
        };
        if ("startup".equals(str(target, "k"))) {
            eachLine(dir.resolve(STARTUP), check);
            return best[0];
        }
        eachLine(dir.resolve(PINNED), check);
        LocalDate today = day(ts);
        for (int i = 0; i <= LOOKBACK_DAYS; i++) {
            LocalDate d = today.minusDays(i);
            // 이 날짜보다 고정 파일 쪽 후보가 더 최근이면 더 볼 필요가 없다
            if (bestTs[0] >= 0 && day(bestTs[0]).isAfter(d)) break;
            eachLine(dir.resolve(d + ".jsonl"), check);
        }
        return best[0];
    }

    /**
     * 같은 요청(메서드 + URL)의 기록 중 주어진 실행(pid)들 것만 모은다. 실행별 평균 비교용. 최근 것부터 max 건.
     */
    static List<String> sameRequests(Path dir, String target, java.util.Set<String> pids, int max) throws IOException {
        List<String> out = new ArrayList<>();
        String m = str(target, "m"), u = str(target, "u");
        long ts = ts(target);
        if (m == null || u == null || ts < 0) return out;
        LocalDate today = LocalDate.now();
        for (int i = 0; i <= LOOKBACK_DAYS && out.size() < max; i++) {
            List<String> day = new ArrayList<>();
            eachLine(dir.resolve(today.minusDays(i) + ".jsonl"), line -> {
                if (!line.startsWith(REQ) || !line.endsWith("}")) return;
                String id = id(line);
                if (id == null || !pids.contains(pid(id))) return;
                if (m.equals(str(line, "m")) && u.equals(str(line, "u"))) day.add(line);
            });
            for (int j = day.size() - 1; j >= 0 && out.size() < max; j--) out.add(day.get(j));
        }
        return out;
    }

    /** 고정: 원본 줄을 pinned.jsonl 에 복사한다. 보관 기간 정리 대상이 아니다. */
    static synchronized boolean pin(Path dir, String id, long ts) throws IOException {
        String line = find(dir, id, ts);
        if (line == null) return false;
        if (pinned(dir, id)) return true;
        Files.writeString(dir.resolve(PINNED), line + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        return true;
    }

    static synchronized void unpin(Path dir, String id) throws IOException {
        Path f = dir.resolve(PINNED);
        if (!Files.isRegularFile(f)) return;
        String prefix = REQ + ",\"id\":\"" + id + "\"";
        StringBuilder keep = new StringBuilder();
        eachLine(f, line -> {
            if (!line.startsWith(prefix) && !line.isEmpty()) keep.append(line).append('\n');
        });
        Path tmp = dir.resolve(PINNED + ".tmp");
        Files.writeString(tmp, keep, StandardCharsets.UTF_8);
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static boolean pinned(Path dir, String id) throws IOException {
        return first(dir.resolve(PINNED), REQ + ",\"id\":\"" + id + "\"") != null;
    }

    /** 앱 기동 기록, 오래된 것부터 */
    static List<String> startupLines(Path dir) throws IOException {
        List<String> out = new ArrayList<>();
        eachLine(dir.resolve(STARTUP), line -> {
            if (line.startsWith(REQ) && line.endsWith("}")) out.add(line);
        });
        return out;
    }

    static List<String> pinnedLines(Path dir) throws IOException {
        List<String> out = new ArrayList<>();
        eachLine(dir.resolve(PINNED), line -> {
            if (line.startsWith(REQ) && line.endsWith("}")) out.add(line);
        });
        return out;
    }
}
