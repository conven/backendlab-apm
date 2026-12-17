package com.backendlab.apm.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.IllegalClassFormatException;
import java.security.ProtectionDomain;
import java.util.List;

/**
 * ByteBuddy 앞단의 빠른 거르기. 클래스 파일 바이트를 훑어서 계측될 수 없는 클래스는 바로 통과시킨다.
 * 계측 대상이 될 수 있는 클래스는 반드시 아래 중 하나를 가진다.
 * - 이름이 계측 지점이거나 추가 패키지 안
 * - JDBC 타입 참조(java/sql/): 드라이버의 Connection, Statement 구현
 * - 런타임 어노테이션(RuntimeVisibleAnnotations): @Service 등, @Scheduled
 * - Quartz 참조(org/quartz/): Job 구현
 * DTO, 유틸 같은 대부분의 클래스는 여기서 끝나서 WAS 기동이 거의 느려지지 않는다.
 */
final class QuickFilter implements ClassFileTransformer {
    private static final byte[] JAVA_SQL = ascii("java/sql/");
    private static final byte[] ANNOTATIONS = ascii("RuntimeVisibleAnnotations");
    private static final byte[] QUARTZ = ascii("org/quartz/");

    private final ClassFileTransformer delegate;
    private final String[] packages;

    QuickFilter(ClassFileTransformer delegate, List<String> packages) {
        this.delegate = delegate;
        this.packages = new String[packages.size()];
        for (int i = 0; i < packages.size(); i++) {
            this.packages[i] = packages.get(i).replace('.', '/') + "/";
        }
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain domain, byte[] bytes) throws IllegalClassFormatException {
        try {
            if (className != null && bytes != null && !worthLooking(className, bytes)) {
                return null;
            }
        } catch (Throwable ignore) {
            // 판단이 안 되면 ByteBuddy 에 맡긴다
        }
        return delegate.transform(loader, className, classBeingRedefined, domain, bytes);
    }

    boolean worthLooking(String internalName, byte[] bytes) {
        String name = internalName.replace('/', '.');
        if (Skip.skipName(name)) {
            return false;
        }
        if (Skip.isKept(name)) {
            return true;
        }
        for (String p : packages) {
            if (internalName.startsWith(p)) {
                return true;
            }
        }
        return contains(bytes, JAVA_SQL) || contains(bytes, ANNOTATIONS) || contains(bytes, QUARTZ);
    }

    static boolean contains(byte[] hay, byte[] needle) {
        byte first = needle[0];
        int last = hay.length - needle.length;
        outer:
        for (int i = 0; i <= last; i++) {
            if (hay[i] != first) {
                continue;
            }
            for (int j = 1; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static byte[] ascii(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) s.charAt(i);
        }
        return b;
    }
}
