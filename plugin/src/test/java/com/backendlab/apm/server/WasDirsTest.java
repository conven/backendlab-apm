package com.backendlab.apm.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class WasDirsTest {
    @TempDir
    Path root;

    private static void write(Path f, String s) throws Exception {
        Files.createDirectories(f.getParent());
        Files.writeString(f, s, StandardCharsets.UTF_8);
    }

    @Test
    void deletesRecordsKeepsPinnedAndEmptiesTheFileARunningWasWrites() throws Exception {
        Path stopped = root.resolve("stopped"), running = root.resolve("running");
        write(stopped.resolve("2026-12-01.jsonl"), "a\n");
        write(stopped.resolve("2026-12-02.jsonl"), "b\n");
        write(stopped.resolve("pinned.jsonl"), "p\n");
        write(stopped.resolve("process.json"), "{\"pid\":0}");
        ProcessHandle me = ProcessHandle.current();
        write(running.resolve("process.json"), "{\"pid\":" + me.pid() + ",\"startedAt\":"
                + me.info().startInstant().orElseThrow().toEpochMilli() + "}");
        write(running.resolve("2026-12-01.jsonl"), "old\n");
        Path today = running.resolve("2026-12-02.jsonl");
        write(today, "x\ny\n");

        WasDirs dirs = new WasDirs(root);
        assertEquals(2 + 2 + 4 + 4, dirs.size(null, false));
        try (FileOutputStream agent = new FileOutputStream(today.toFile(), true)) { // 에이전트처럼 이어 쓰기로 열어 둔다
            WasDirs.Deleted r = dirs.delete(null, false);
            assertEquals(3, r.files());
            assertEquals(1, r.cleared());
            assertEquals(12, r.bytes());
            agent.write("z\n".getBytes(StandardCharsets.UTF_8));
        }
        // 멈춘 WAS: 날짜 파일만 지우고 고정한 요청은 남는다
        assertFalse(Files.exists(stopped.resolve("2026-12-01.jsonl")));
        assertTrue(Files.exists(stopped.resolve("pinned.jsonl")));
        // 실행 중인 WAS: 쓰는 파일은 비우고, 에이전트가 이어 쓴 줄이 처음부터 남는다
        assertFalse(Files.exists(running.resolve("2026-12-01.jsonl")));
        assertEquals("z\n", Files.readString(today));

        // 고정한 요청까지 지우면 멈춘 WAS 는 폴더째 사라진다
        dirs.delete("stopped", true);
        assertFalse(Files.exists(stopped));
        assertTrue(Files.exists(running));
        // 이름이 폴더 밖을 가리키면 아무것도 지우지 않는다
        assertEquals(0, dirs.delete("../x", true).files());
    }
}
