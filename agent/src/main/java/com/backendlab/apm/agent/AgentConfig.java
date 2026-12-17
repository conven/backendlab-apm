package com.backendlab.apm.agent;

import java.io.File;

/**
 * 에이전트 인자: name=WAS이름,dir=저장 루트,bind=false (모두 선택).
 * 바인드 값 저장은 기본 켜짐. 인자 bind=false 또는 VM 옵션 -Dbackendlab.apm.bind=false 로 끈다.
 * 기본 저장 위치는 ~/.backendlab-apm/&lt;WAS 이름&gt;/
 */
public final class AgentConfig {
    private final String name;
    private final File rootDir;
    private final boolean bind;

    private AgentConfig(String name, File rootDir, boolean bind) {
        this.name = name;
        this.rootDir = rootDir;
        this.bind = bind;
    }

    public static AgentConfig parse(String args) {
        String name = null;
        String dir = null;
        boolean bind = !"false".equalsIgnoreCase(System.getProperty("backendlab.apm.bind"));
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
                }
            }
        }
        if (name == null || name.isEmpty()) {
            name = defaultName();
        }
        File root = dir == null || dir.isEmpty()
                ? new File(System.getProperty("user.home"), ".backendlab-apm")
                : new File(dir);
        return new AgentConfig(sanitize(name), root, bind);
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

    /** PreparedStatement 바인드 값 저장 여부 (기본 켜짐) */
    public boolean bind() {
        return bind;
    }

    public File wasDir() {
        return new File(rootDir, name);
    }
}
