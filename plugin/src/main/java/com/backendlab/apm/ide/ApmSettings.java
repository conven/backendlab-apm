package com.backendlab.apm.ide;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.util.xmlb.XmlSerializerUtil;
import org.jetbrains.annotations.NotNull;

/** application 단위 설정. 에이전트 관련 값은 다음 WAS 실행부터 적용된다. */
@Service(Service.Level.APP)
@State(name = "BackendLabApmSettings", storages = @Storage("backendlab-apm.xml"))
public final class ApmSettings implements PersistentStateComponent<ApmSettings.State> {
    public static final int DEFAULT_PORT = 7070;
    public static final int DEFAULT_KEEP_DAYS = 7;

    public static final class State {
        public boolean enabled = true;
        public int port = DEFAULT_PORT;
        public int keepDays = DEFAULT_KEEP_DAYS;
        public boolean flow = true;
        /** 프로젝트 소스의 패키지를 찾아 어노테이션 없는 클래스도 흐름에 넣는다 */
        public boolean autoPackages = true;
        /** 직접 넣는 패키지. 쉼표, 세미콜론, 공백으로 구분 */
        public String packages = "";
        public boolean bind = true;
        /** 화면에서 바인드 값 숨기기 (발표, 화면 공유). 기록은 그대로 */
        public boolean hideValues = false;
    }

    private State state = new State();

    public static ApmSettings getInstance() {
        return ApplicationManager.getApplication().getService(ApmSettings.class);
    }

    public static State current() {
        return getInstance().getState();
    }

    @Override
    public @NotNull State getState() {
        return state;
    }

    @Override
    public void loadState(@NotNull State s) {
        XmlSerializerUtil.copyBean(s, state);
        if (state.port < 1024 || state.port > 65535) state.port = DEFAULT_PORT;
        if (state.keepDays < 1) state.keepDays = DEFAULT_KEEP_DAYS;
    }
}
