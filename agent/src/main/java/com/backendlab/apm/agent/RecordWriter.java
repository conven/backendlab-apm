package com.backendlab.apm.agent;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 요청 기록을 별도 스레드에서 ~/.backendlab-apm/&lt;WAS&gt;/&lt;날짜&gt;.jsonl 에 한 줄씩 쓴다.
 * 큐가 차면 WAS를 막지 않고 버린 뒤 건수만 센다.
 */
public final class RecordWriter implements Runnable {
    static final int QUEUE_SIZE = 10000;
    static final String STARTUP_FILE = "startup.jsonl";
    /** 기동 기록은 최근 것만 남긴다. 이 두 배가 넘으면 정리한다 */
    static final int STARTUP_KEEP = 20;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static volatile RecordWriter instance;

    private final File dir;
    private final ArrayBlockingQueue<String> queue = new ArrayBlockingQueue<String>(QUEUE_SIZE);
    /** 앱 기동 기록. 요청과 섞이지 않게 startup.jsonl 에 따로 쓴다 */
    private final ArrayBlockingQueue<String> startups = new ArrayBlockingQueue<String>(100);
    private final AtomicLong dropped = new AtomicLong();
    private final String pid;
    private final long jvmStart;
    private OutputStream out;
    private String currentDay;

    private RecordWriter(File dir, String pid, long jvmStart) {
        this.dir = dir;
        this.pid = pid;
        this.jvmStart = jvmStart;
    }

    public static void start(AgentConfig config) throws IOException {
        File dir = config.wasDir();
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("cannot create " + dir);
        }
        String pid = currentPid();
        long jvmStart = ManagementFactory.getRuntimeMXBean().getStartTime();
        RecordWriter w = new RecordWriter(dir, pid, jvmStart);
        w.writeProcessFile(config.name(), jvmStart);

        StringBuilder sb = new StringBuilder(128);
        sb.append("{\"t\":\"start\",\"ts\":").append(System.currentTimeMillis())
                .append(",\"pid\":").append(pid).append(",\"jvmStart\":").append(jvmStart).append('}');
        w.queue.offer(sb.toString());

        instance = w;
        Thread t = new Thread(w, "backendlab-apm-writer");
        t.setDaemon(true);
        t.start();
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            public void run() {
                RecordWriter cur = instance;
                if (cur != null) {
                    cur.drainAndWrite();
                }
            }
        }, "backendlab-apm-flush"));
    }

    /** 요청 스레드에서 호출. 절대 블록하지 않는다. */
    public static void offer(String line) {
        RecordWriter w = instance;
        if (w != null && !w.queue.offer(line)) {
            w.dropped.incrementAndGet();
        }
    }

    static void offerStartup(String line) {
        RecordWriter w = instance;
        if (w != null) {
            w.startups.offer(line);
        }
    }

    static long jvmStart() {
        RecordWriter w = instance;
        return w == null ? Long.MAX_VALUE : w.jvmStart;
    }

    static String pid() {
        RecordWriter w = instance;
        return w == null ? "0" : w.pid;
    }

    public void run() {
        while (true) {
            try {
                String first = queue.poll(200, TimeUnit.MILLISECONDS);
                writeStartups();
                if (first == null) {
                    continue;
                }
                List<String> batch = new ArrayList<String>(64);
                batch.add(first);
                queue.drainTo(batch, 4096);
                write(batch);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable t) {
                AgentLog.error("write failed", t);
                closeQuietly();
                sleepQuietly();
            }
        }
    }

    synchronized void drainAndWrite() {
        List<String> batch = new ArrayList<String>();
        queue.drainTo(batch);
        try {
            writeStartups();
            write(batch);
        } catch (Throwable ignore) {
            // 종료 중
        }
    }

    private synchronized void write(List<String> batch) throws IOException {
        long d = dropped.getAndSet(0);
        if (d > 0) {
            batch.add("{\"t\":\"drop\",\"ts\":" + System.currentTimeMillis() + ",\"n\":" + d + "}");
        }
        if (batch.isEmpty()) {
            return;
        }
        String day = new SimpleDateFormat("yyyy-MM-dd").format(new Date());
        if (out == null || !day.equals(currentDay)) {
            closeQuietly();
            out = new FileOutputStream(new File(dir, day + ".jsonl"), true);
            currentDay = day;
        }
        StringBuilder sb = new StringBuilder(batch.size() * 200);
        for (String line : batch) {
            sb.append(line).append('\n');
        }
        // 한 번에 써서 줄이 중간에 끊긴 채 보이는 시간을 줄인다 (읽는 쪽은 마지막 미완성 줄을 무시)
        out.write(sb.toString().getBytes(UTF8));
        out.flush();
    }

    private synchronized void writeStartups() throws IOException {
        if (startups.isEmpty()) {
            return;
        }
        List<String> lines = new ArrayList<String>();
        startups.drainTo(lines);
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            sb.append(line).append('\n');
        }
        Path f = new File(dir, STARTUP_FILE).toPath();
        Files.write(f, sb.toString().getBytes(UTF8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        List<String> all = Files.readAllLines(f, UTF8);
        if (all.size() > STARTUP_KEEP * 2) {
            Path tmp = new File(dir, STARTUP_FILE + ".tmp").toPath();
            Files.write(tmp, all.subList(all.size() - STARTUP_KEEP, all.size()), UTF8);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void writeProcessFile(String name, long jvmStart) throws IOException {
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\"name\":");
        Json.str(sb, name);
        sb.append(",\"pid\":").append(pid)
                .append(",\"startedAt\":").append(jvmStart)
                .append(",\"agentVersion\":");
        Json.str(sb, ApmAgent.class.getPackage() == null ? null : ApmAgent.class.getPackage().getImplementationVersion());
        sb.append("}\n");
        File tmp = new File(dir, "process.json.tmp");
        OutputStream o = new FileOutputStream(tmp);
        try {
            o.write(sb.toString().getBytes(UTF8));
        } finally {
            o.close();
        }
        File target = new File(dir, "process.json");
        if (!tmp.renameTo(target)) {
            target.delete();
            tmp.renameTo(target);
        }
    }

    private void closeQuietly() {
        if (out != null) {
            try {
                out.close();
            } catch (IOException ignore) {
                // ignore
            }
            out = null;
        }
    }

    private static void sleepQuietly() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String currentPid() {
        String n = ManagementFactory.getRuntimeMXBean().getName();
        int at = n.indexOf('@');
        String p = at > 0 ? n.substring(0, at) : n;
        for (int i = 0; i < p.length(); i++) {
            if (!Character.isDigit(p.charAt(i))) {
                return "0";
            }
        }
        return p.isEmpty() ? "0" : p;
    }
}
