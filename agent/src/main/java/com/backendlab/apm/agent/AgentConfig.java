package com.backendlab.apm.agent;

import java.io.File;

/**
 * 에이전트 인자: name=WAS이름,dir=저장 루트 (둘 다 선택).
 * 기본 저장 위치는 ~/.backendlab-apm/&lt;WAS 이름&gt;/
 */
public final class AgentConfig {
    private final String name;
    private final File rootDir;

    private AgentConfig(String name, File rootDir) {
        this.name = name;
        this.rootDir = rootDir;
    }

    public static AgentConfig parse(String args) {
        String name = null;
        String dir = null;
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
                }
            }
        }
        if (name == null || name.isEmpty()) {
            name = defaultName();
        }
        File root = dir == null || dir.isEmpty()
                ? new File(System.getProperty("user.home"), ".backendlab-apm")
                : new File(dir);
        return new AgentConfig(sanitize(name), root);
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

    public File wasDir() {
        return new File(rootDir, name);
    }
}
