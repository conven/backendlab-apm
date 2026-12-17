package com.backendlab.apm.agent;

import com.sun.jdi.Bootstrap;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import org.junit.jupiter.api.Test;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 디버그 핫스왑: 에이전트가 붙은 JVM 에서 IntelliJ 처럼 JDI redefineClasses 로 메서드 본문을 바꾼다.
 * 에이전트가 클래스에 필드나 메서드를 추가했다면 여기서 "schema change" 오류가 난다.
 */
class HotswapTest {

    @Test
    void debuggerHotswapWorksAndFlowIsStillRecorded() throws Exception {
        Path dir = Files.createTempDirectory("apm-hotswap");
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        ProcessBuilder pb = new ProcessBuilder(java,
                "-javaagent:" + System.getProperty("apm.agentJar") + "=name=hotswap,dir=" + dir,
                "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:0",
                "-cp", System.getProperty("java.class.path"), "demo.hotswap.Main");
        pb.redirectErrorStream(true);
        Process child = pb.start();
        List<String> out = new CopyOnWriteArrayList<>();
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    out.add(line);
                }
            } catch (Exception ignored) {
                // 자식 종료
            }
        });
        reader.setDaemon(true);
        reader.start();
        try {
            String port = awaitMatch(out, Pattern.compile("Listening for transport dt_socket at address: (\\d+)"));
            awaitLine(out, "greet=v1");

            AttachingConnector socket = Bootstrap.virtualMachineManager().attachingConnectors().stream()
                    .filter(c -> c.name().equals("com.sun.jdi.SocketAttach")).findFirst().orElseThrow();
            Map<String, Connector.Argument> args = socket.defaultArguments();
            args.get("hostname").setValue("127.0.0.1");
            args.get("port").setValue(port);
            VirtualMachine vm = socket.attach(args);
            long swappedAt;
            try {
                assertTrue(vm.canRedefineClasses());
                ReferenceType greeter = vm.classesByName("demo.hotswap.Greeter").get(0);
                byte[] v2 = compileGreeterV2(dir);
                swappedAt = System.currentTimeMillis();
                vm.redefineClasses(Collections.singletonMap(greeter, v2));
            } finally {
                vm.dispose();
            }
            awaitLine(out, "greet=v2");

            // 바뀐 클래스도 계측된다: 핫스왑 뒤 기록에 Greeter.greet 와 pick 노드가 있다
            String rec = awaitRecord(dir.resolve("hotswap"), swappedAt + 300);
            assertTrue(rec.contains("\"u\":\"@Scheduled demo.hotswap.Ticker.tick\""), rec);
            assertTrue(rec.contains("\"c\":\"demo.hotswap.Greeter\",\"m\":\"greet\""), rec);
            assertTrue(rec.contains("\"c\":\"demo.hotswap.Greeter\",\"m\":\"pick\""), rec);
            assertFalse(String.join("\n", out).contains("Exception"), String.join("\n", out));
        } finally {
            child.destroyForcibly();
        }
    }

    private static byte[] compileGreeterV2(Path dir) throws Exception {
        Path src = dir.resolve("src/demo/hotswap/Greeter.java");
        Files.createDirectories(src.getParent());
        Files.write(src, ("package demo.hotswap;\n"
                + "import org.springframework.stereotype.Service;\n"
                + "@Service\n"
                + "public class Greeter {\n"
                + "    public String greet() {\n"
                + "        return pick(\"v2\");\n"
                + "    }\n"
                + "    private String pick(String s) {\n"
                + "        return s;\n"
                + "    }\n"
                + "}\n").getBytes(StandardCharsets.UTF_8));
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        int rc = javac.run(null, null, null, "-cp", System.getProperty("java.class.path"),
                "-d", classes.toString(), src.toString());
        assertEquals(0, rc);
        return Files.readAllBytes(classes.resolve("demo/hotswap/Greeter.class"));
    }

    private static String awaitMatch(List<String> out, Pattern p) throws InterruptedException {
        long until = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < until) {
            for (String line : out) {
                Matcher m = p.matcher(line);
                if (m.find()) {
                    return m.group(1);
                }
            }
            Thread.sleep(50);
        }
        fail("no match " + p + " in " + out);
        return null;
    }

    private static void awaitLine(List<String> out, String text) throws InterruptedException {
        long until = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < until) {
            if (out.contains(text)) {
                return;
            }
            Thread.sleep(50);
        }
        fail("no line " + text + " in " + out);
    }

    /** ts 가 since 이후인 첫 기록 */
    private static String awaitRecord(Path wasDir, long since) throws Exception {
        Pattern ts = Pattern.compile("\"ts\":(\\d+)");
        long until = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < until) {
            if (Files.isDirectory(wasDir)) {
                List<Path> files = new ArrayList<>();
                try (Stream<Path> s = Files.list(wasDir)) {
                    s.filter(f -> f.toString().endsWith(".jsonl")).forEach(files::add);
                }
                for (Path f : files) {
                    for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                        Matcher m = ts.matcher(line);
                        if (line.endsWith("}") && m.find() && Long.parseLong(m.group(1)) >= since) {
                            return line;
                        }
                    }
                }
            }
            Thread.sleep(100);
        }
        fail("no record after hotswap in " + wasDir);
        return null;
    }
}
