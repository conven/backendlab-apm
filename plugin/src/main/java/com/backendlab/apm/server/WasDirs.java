package com.backendlab.apm.server;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ~/.backendlab-apm 아래 WAS 폴더 목록과 실행 여부. */
public final class WasDirs {
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}._-]{1,80}");
    private static final Pattern PID = Pattern.compile("\"pid\":(\\d+)");
    private static final Pattern STARTED = Pattern.compile("\"startedAt\":(\\d+)");
    private static final Pattern DISPLAY = Pattern.compile("\"name\":\"((?:[^\"\\\\]|\\\\.)*)\"");

    private final Path root;

    public WasDirs(Path root) {
        this.root = root;
    }

    public static Path defaultRoot() {
        return Path.of(System.getProperty("user.home"), ".backendlab-apm");
    }

    public Path root() {
        return root;
    }

    /** 경로 조작을 막기 위해 이름 형식과 실제 하위 폴더인지 확인한다. */
    public Optional<Path> resolve(String name) {
        if (name == null || !NAME.matcher(name).matches() || name.startsWith(".")) {
            return Optional.empty();
        }
        Path p = root.resolve(name);
        return Files.isDirectory(p) && p.getParent().equals(root) ? Optional.of(p) : Optional.empty();
    }

    public record Was(String id, String name, boolean running, long pid, long startedAt, long lastModified) {
    }

    public List<Was> list() {
        List<Was> out = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return out;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(root, Files::isDirectory)) {
            for (Path d : ds) {
                String id = d.getFileName().toString();
                if (!NAME.matcher(id).matches()) continue;
                long pid = 0, started = 0;
                String display = id;
                Path pf = d.resolve("process.json");
                if (Files.isRegularFile(pf)) {
                    String s = Files.readString(pf, StandardCharsets.UTF_8);
                    pid = longOf(PID, s);
                    started = longOf(STARTED, s);
                    Matcher m = DISPLAY.matcher(s);
                    if (m.find()) display = m.group(1);
                }
                out.add(new Was(id, display, isRunning(pid, started), pid, started, lastModified(d)));
            }
        } catch (IOException e) {
            // 목록을 못 읽으면 빈 목록
        }
        out.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return out;
    }

    /** PID 재사용을 피하려고 프로세스 시작 시각도 비교한다. */
    static boolean isRunning(long pid, long startedAt) {
        if (pid <= 0) return false;
        return ProcessHandle.of(pid).filter(ProcessHandle::isAlive).map(ph -> {
            Optional<Instant> st = ph.info().startInstant();
            return st.isEmpty() || startedAt <= 0 || Math.abs(st.get().toEpochMilli() - startedAt) < 60_000;
        }).orElse(false);
    }

    private static long lastModified(Path d) {
        try {
            Path today = d.resolve(LocalDate.now() + ".jsonl");
            return Files.getLastModifiedTime(Files.exists(today) ? today : d).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    private static long longOf(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? Long.parseLong(m.group(1)) : 0;
    }

    /** 보관 기간이 지난 jsonl 파일을 지운다. */
    public void cleanup(int keepDays) {
        LocalDate limit = LocalDate.now().minusDays(keepDays);
        if (!Files.isDirectory(root)) return;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(root, Files::isDirectory)) {
            for (Path d : ds) {
                try (DirectoryStream<Path> files = Files.newDirectoryStream(d, "*.jsonl")) {
                    for (Path f : files) {
                        String n = f.getFileName().toString();
                        try {
                            if (LocalDate.parse(n.substring(0, n.length() - 6)).isBefore(limit)) Files.deleteIfExists(f);
                        } catch (RuntimeException ignore) {
                            // 날짜 형식이 아닌 파일은 둔다
                        }
                    }
                }
            }
        } catch (IOException ignore) {
            // 다음 기동 때 다시 시도
        }
    }
}
