package com.backendlab.apm.agent;

import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

/** 앱 클래스(Tomcat, MyBatis, 로깅 등)를 컴파일 의존 없이 읽는다. 실패하면 null. */
final class Reflect {
    private static final Object NONE = new Object();
    private static final ConcurrentHashMap<String, Object> CACHE = new ConcurrentHashMap<String, Object>();

    private Reflect() {
    }

    static Object call(Object target, String name) {
        return call(target, name, null, null);
    }

    static Object call(Object target, String name, Class<?> argType, Object arg) {
        if (target == null) {
            return null;
        }
        Class<?> type = target.getClass();
        String key = type.getName() + '@' + System.identityHashCode(type.getClassLoader()) + '#' + name
                + (argType == null ? "" : "(" + argType.getName() + ")");
        Object m = CACHE.get(key);
        if (m == null) {
            m = find(type, name, argType);
            CACHE.put(key, m);
        }
        if (m == NONE) {
            return null;
        }
        try {
            return argType == null ? ((Method) m).invoke(target) : ((Method) m).invoke(target, arg);
        } catch (Throwable t) {
            return null;
        }
    }

    /** private 필드. 기동 때 몇 번만 읽으므로 캐시하지 않는다 */
    static Object field(Object target, String name) {
        for (Class<?> c = target == null ? null : target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException e) {
                // 상위 클래스에서 찾는다
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    static String str(Object target, String name) {
        Object v = call(target, name);
        return v == null ? null : String.valueOf(v);
    }

    private static Object find(Class<?> type, String name, Class<?> argType) {
        try {
            Method m = argType == null ? type.getMethod(name) : type.getMethod(name, argType);
            m.setAccessible(true);
            return m;
        } catch (Throwable t) {
            return NONE;
        }
    }
}
