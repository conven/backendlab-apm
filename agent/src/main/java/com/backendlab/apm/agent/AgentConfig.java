package com.backendlab.apm.agent;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 에이전트 인자: name=WAS이름,dir=저장 루트,bind=false,flow=false,packages=com.a;com.b,extra=com.c (모두 선택).
 * packages 는 프로젝트 패키지(자동)로 jar 안의 클래스는 넣지 않고, extra 는 사용자가 직접 넣은 패키지로 jar 안이어도 넣는다.
 * 바인드 값과 메서드 흐름은 기본 켜짐. 인자 또는 VM 옵션 -Dbackendlab.apm.bind=false, -Dbackendlab.apm.flow=false 로 끈다.
 * 추가 패키지는 어노테이션 없는 클래스(XML 로 등록한 빈 등)도 흐름에 넣는다: -Dbackendlab.apm.packages=com.a,com.b
 * 기본 저장 위치는 ~/.backendlab-apm/&lt;WAS 이름&gt;/
 */
public final class AgentConfig {
    private final String name;
    private final File rootDir;
    private final boolean bind;
    private final boolean flow;
    private final List<String> packages;
    private final List<String> extra;

    private AgentConfig(String name, File rootDir, boolean bind, boolean flow, List<String> packages, List<String> extra) {
        this.name = name;
        this.rootDir = rootDir;
        this.bind = bind;
        this.flow = flow;
        this.packages = packages;
        this.extra = extra;
    }

    public static AgentConfig parse(String args) {
        String name = null;
        String dir = null;
        boolean bind = !"false".equalsIgnoreCase(System.getProperty("backendlab.apm.bind"));
        boolean flow = !"false".equalsIgnoreCase(System.getProperty("backendlab.apm.flow"));
        List<String> packages = new ArrayList<String>();
        List<String> extra = new ArrayList<String>();
        addPackages(extra, System.getProperty("backendlab.apm.packages"));
        if (args != null) {
            for (String part : args.split(",")) {
                int eq = part.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = part.substring(0, eq).trim();
                String value = part.substring(eq + 1).trim();
                if ("name".equals(key)) {
                    name = value;
                } else if ("dir".equals(key)) {
                    dir = value;
                } else if ("bind".equals(key)) {
                    bind = !"false".equalsIgnoreCase(value);
                } else if ("flow".equals(key)) {
                    flow = !"false".equalsIgnoreCase(value);
                } else if ("packages".equals(key)) {
                    addPackages(packages, value);
                } else if ("extra".equals(key)) {
                    addPackages(extra, value);
                }
            }
        }
        if (name == null || name.isEmpty()) {
            name = defaultName();
        }
        File root = dir == null || dir.isEmpty()
                ? new File(System.getProperty("user.home"), ".backendlab-apm")
                : new File(dir);
        return new AgentConfig(sanitize(name), root, bind, flow, Collections.unmodifiableList(packages),
                Collections.unmodifiableList(extra));
    }

    private static String defaultName() {
        String base = System.getProperty("catalina.base");
        if (base != null && !base.isEmpty()) {
            return new File(base).getName();
        }
        String cmd = System.getProperty("sun.java.command", "app");
        int sp = cmd.indexOf(' ');
        String main = sp > 0 ? cmd.substring(0, sp) : cmd;
        int dot = main.lastIndexOf('.');
        return dot >= 0 ? main.substring(dot + 1) : main;
    }

    /** 폴더 이름으로 안전한 문자만 남긴다. */
    public static String sanitize(String name) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 80; i++) {
            char c = name.charAt(i);
            sb.append(Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.' ? c : '_');
        }
        String s = sb.toString();
        while (s.startsWith(".")) {
            s = s.substring(1);
        }
        return s.isEmpty() ? "app" : s;
    }

    public String name() {
        return name;
    }

    /** 패키지 목록: 쉼표, 세미콜론, 공백으로 구분 */
    static void addPackages(List<String> out, String value) {
        if (value == null) {
            return;
        }
        for (String p : value.split("[,;\\s]+")) {
            String s = p.trim();
            while (s.endsWith(".") || s.endsWith("*")) {
                s = s.substring(0, s.length() - 1);
            }
            if (!s.isEmpty() && !out.contains(s)) {
                out.add(s);
            }
        }
    }

    /** 메서드 흐름 기록 여부 (기본 켜짐) */
    public boolean flow() {
        return flow;
    }

    /** 어노테이션 없이도 흐름에 넣을 프로젝트 패키지. jar 안의 클래스는 제외 */
    public List<String> packages() {
        return packages;
    }

    /** 사용자가 직접 넣은 패키지. jar 안의 클래스도 흐름에 넣는다 */
    public List<String> extra() {
        return extra;
    }

    /** packages + extra */
    public List<String> allPackages() {
        List<String> all = new ArrayList<String>(packages);
        for (String p : extra) {
            if (!all.contains(p)) {
                all.add(p);
            }
        }
        return all;
    }

    /** PreparedStatement 바인드 값 저장 여부 (기본 켜짐) */
    public boolean bind() {
        return bind;
    }

    public File wasDir() {
        return new File(rootDir, name);
    }
}
