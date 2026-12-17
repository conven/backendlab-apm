package com.backendlab.apm.agent;

/** 에이전트 자체 로그. 앱 로깅 프레임워크를 쓰지 않는다. */
public final class AgentLog {
    private static final String PREFIX = "[BackendLab APM] ";

    private AgentLog() {
    }

    public static void info(String msg) {
        System.out.println(PREFIX + msg);
    }

    public static void error(String msg, Throwable t) {
        System.err.println(PREFIX + msg + (t == null ? "" : ": " + t));
    }
}
