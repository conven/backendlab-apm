package com.backendlab.apm.server;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * 날짜별 jsonl 파일을 이어 읽는다. 쓰는 중인 마지막 줄(개행 없는 줄)은 읽지 않는다.
 */
public final class JsonlTailer {
    private static final int MAX_READ = 4 * 1024 * 1024;

    private final Path dir;
    private LocalDate day;
    private long offset;

    /** @param sinceMillis 이 시각이 속한 날짜 파일부터 읽는다 (0 이면 오늘) */
    public JsonlTailer(Path dir, long sinceMillis) {
        this.dir = dir;
        LocalDate sinceDay = Instant.ofEpochMilli(Math.max(0, sinceMillis)).atZone(ZoneId.systemDefault()).toLocalDate();
        LocalDate today = LocalDate.now();
        this.day = sinceDay.isAfter(today) || sinceDay.isBefore(today.minusDays(31)) ? today : sinceDay;
    }

    /** 새로 완성된 요청 줄과 WAS 시작 줄(ts >= since)을 돌려준다. */
    public List<String> poll(long since) throws IOException {
        List<String> out = new ArrayList<>();
        while (true) {
            readFrom(dir.resolve(day + ".jsonl"), since, out);
            LocalDate today = LocalDate.now();
            if (!day.isBefore(today) || out.size() > 50_000) break;
            day = day.plusDays(1); // 지난 날짜 파일을 다 읽었으면 다음 날짜로
            offset = 0;
        }
        return out;
    }

    private void readFrom(Path file, long since, List<String> out) throws IOException {
        if (!Files.isRegularFile(file)) return;
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long len = raf.length();
            if (len < offset) offset = 0; // 파일이 새로 만들어진 경우
            while (offset < len) {
                int n = (int) Math.min(MAX_READ, len - offset);
                byte[] buf = new byte[n];
                raf.seek(offset);
                raf.readFully(buf);
                int last = -1;
                for (int i = n - 1; i >= 0; i--) {
                    if (buf[i] == '\n') { last = i; break; }
                }
                if (last < 0) return; // 완성된 줄이 없다
                int start = 0;
                for (int i = 0; i <= last; i++) {
                    if (buf[i] == '\n') {
                        if (i > start) accept(new String(buf, start, i - start, StandardCharsets.UTF_8), since, out);
                        start = i + 1;
                    }
                }
                offset += last + 1;
            }
        }
    }

    private static void accept(String line, long since, List<String> out) {
        if (!line.startsWith(History.REQ) && !line.startsWith(History.START)) return;
        int i = line.indexOf("\"ts\":");
        if (i < 0) return;
        long ts = 0;
        for (int j = i + 5; j < line.length(); j++) {
            char c = line.charAt(j);
            if (c < '0' || c > '9') break;
            ts = ts * 10 + (c - '0');
        }
        if (ts >= since) out.add(line);
    }
}
