package com.backendlab.apm.agent;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

/** 테스트용: 에이전트가 쓴 jsonl 에서 요청 줄을 찾는다. */
final class Records {
    private Records() {
    }

    static Path dir() {
        return Path.of(System.getProperty("apm.dir"), System.getProperty("apm.name"));
    }

    static List<String> all() throws Exception {
        Path f = dir().resolve(LocalDate.now() + ".jsonl");
        if (!Files.exists(f)) return List.of();
        return Files.readAllLines(f, StandardCharsets.UTF_8).stream()
                .filter(l -> l.startsWith("{\"t\":\"req\"")).collect(Collectors.toList());
    }

    /** 1초 안에 uri 기록이 나타나야 한다. */
    static String await(String uri) throws Exception {
        long deadline = System.currentTimeMillis() + 1000;
        while (System.currentTimeMillis() < deadline) {
            for (String l : all()) {
                if (l.contains("\"u\":\"" + uri + "\"")) return l;
            }
            Thread.sleep(50);
        }
        throw new AssertionError(uri + " not recorded in 1s: " + all());
    }
}
