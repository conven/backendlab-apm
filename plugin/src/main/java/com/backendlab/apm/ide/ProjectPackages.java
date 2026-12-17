package com.backendlab.apm.ide;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 메서드 흐름에 넣을 프로젝트 패키지를 정한다. IntelliJ API 없이 테스트할 수 있게 분리했다.
 * 소스 루트에서 하위 폴더가 하나뿐인 동안 내려가(com/example/app), 갈라지거나 소스 파일이 나오는 곳을 패키지로 본다.
 * com, org 같은 한 단계 이름은 너무 넓어서 쓰지 않는다.
 */
public final class ProjectPackages {
    static final int MAX_PACKAGES = 30;
    private static final int MAX_DEPTH = 8;
    private static final Pattern PKG = Pattern.compile("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)*");
    /** 프레임워크 이름으로 시작하는 패키지는 에이전트가 건너뛰므로 넘기지 않는다 */
    private static final String[] FRAMEWORK = {"java.", "javax.", "jakarta.", "org.springframework.", "org.apache.", "com.sun.", "sun."};

    private ProjectPackages() {
    }

    public static List<String> fromSourceRoots(Collection<Path> roots) {
        Set<String> out = new LinkedHashSet<>();
        for (Path r : roots) {
            if (Files.isDirectory(r)) walk(r, "", 0, out);
        }
        return finish(out);
    }

    private static void walk(Path dir, String pkg, int depth, Set<String> out) {
        if (out.size() >= MAX_PACKAGES * 4 || depth > MAX_DEPTH) return;
        List<Path> subs = new ArrayList<>();
        boolean sources = false;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                String n = p.getFileName().toString();
                if (n.startsWith(".")) continue;
                if (Files.isDirectory(p)) {
                    if (PKG.matcher(n).matches()) subs.add(p);
                } else if (n.endsWith(".java") || n.endsWith(".kt") || n.endsWith(".groovy")) {
                    sources = true;
                }
            }
        } catch (IOException e) {
            return;
        }
        int segments = pkg.isEmpty() ? 0 : pkg.split("\\.").length;
        boolean branches = sources || subs.size() != 1;
        if (branches && segments >= 2) {
            out.add(pkg);
            return;
        }
        if (sources && segments == 1) out.add(pkg); // package sample; 처럼 한 단계에 소스가 있는 경우
        for (Path s : subs) {
            String name = s.getFileName().toString();
            walk(s, pkg.isEmpty() ? name : pkg + "." + name, depth + 1, out);
        }
    }

    /** 설정에 직접 넣은 패키지. 쉼표, 세미콜론, 공백으로 구분하고 이름 형식이 아니면 버린다. */
    public static List<String> parse(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text != null) {
            for (String s : text.split("[,;\\s]+")) {
                s = s.trim();
                if (s.endsWith(".*")) s = s.substring(0, s.length() - 2);
                if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
                if (!s.isEmpty() && PKG.matcher(s).matches()) out.add(s);
            }
        }
        return new ArrayList<>(out);
    }

    /** 다른 패키지에 포함되는 것과 프레임워크 패키지를 빼고 상한을 둔다. */
    static List<String> finish(Collection<String> pkgs) {
        List<String> sorted = new ArrayList<>(pkgs);
        sorted.sort(null);
        List<String> out = new ArrayList<>();
        outer:
        for (String p : sorted) {
            for (String f : FRAMEWORK) {
                if ((p + ".").startsWith(f)) continue outer;
            }
            for (String kept : out) {
                if (p.equals(kept) || p.startsWith(kept + ".")) continue outer;
            }
            out.add(p);
            if (out.size() >= MAX_PACKAGES) break;
        }
        return out;
    }

    /** 자동 + 직접 넣은 패키지를 에이전트 인자 값(a;b)으로 */
    public static String agentValue(List<String> auto, List<String> manual) {
        Set<String> all = new LinkedHashSet<>(auto);
        all.addAll(manual);
        return String.join(";", finish(all));
    }
}
