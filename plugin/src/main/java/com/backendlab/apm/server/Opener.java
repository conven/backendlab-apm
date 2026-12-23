package com.backendlab.apm.server;

/** 화면에서 누른 mapper ID, 메서드를 IDE 에디터로 연다. 웹 서버는 IntelliJ API 를 모르므로 플러그인이 구현해 넘긴다. */
public interface Opener {
    /** @param id       MyBatis statement ID (namespace.id)
     *  @param resource MappedStatement.getResource() 값. 없으면 null
     *  @return 찾아서 열었으면 true */
    boolean openMapper(String id, String resource);

    /** @param type   클래스 이름 (중첩 클래스는 $ 포함)
     *  @param method 메서드 이름 */
    boolean openMethod(String type, String method);

    /** 스택트레이스 한 줄을 연다. 소스 줄을 못 찾으면 메서드라도 연다.
     *  @param line 1부터 시작하는 줄 번호 */
    default boolean openLine(String type, String method, int line) {
        return openMethod(type, method);
    }

    /** 화면 기본 언어 (en, ko). IDE 언어를 따른다. */
    default String language() {
        return "en";
    }

    /** 화면에 SQL 바인드 값을 보내지 않는다 (발표, 화면 공유). 바로 적용되고 이미 기록된 요청에도 적용된다 */
    default boolean hideValues() {
        return false;
    }

    Opener NONE = new Opener() {
        @Override
        public boolean openMapper(String id, String resource) {
            return false;
        }

        @Override
        public boolean openMethod(String type, String method) {
            return false;
        }
    };
}
