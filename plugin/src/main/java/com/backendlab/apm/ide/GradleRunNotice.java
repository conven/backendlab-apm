package com.backendlab.apm.ide;

import com.intellij.execution.ExecutionListener;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gradle 작업(bootRun 등)으로 서버를 띄우면 IntelliJ 가 JVM 을 직접 만들지 않아 에이전트를 붙일 수 없다. 그때 한 번 알린다.
 * Gradle 플러그인에 의존하지 않으려고 실행 구성의 작업 이름은 리플렉션으로 읽는다.
 */
public final class GradleRunNotice implements ExecutionListener {
    private static final String DONT_SHOW = "backendlab.apm.gradleNotice.off";
    private static final Set<String> SERVER_TASKS = Set.of("bootrun", "apprun", "apprundebug", "tomcatrun", "tomcatrunwar", "farmrun", "run");
    private static final Set<String> shown = ConcurrentHashMap.newKeySet();
    private final Project project;

    public GradleRunNotice(Project project) {
        this.project = project;
    }

    @Override
    public void processStartScheduled(@NotNull String executorId, @NotNull ExecutionEnvironment env) {
        try {
            if (!ApmSettings.current().enabled || PropertiesComponent.getInstance().getBoolean(DONT_SHOW)) return;
            String task = serverTask(env.getRunProfile());
            if (task == null || !shown.add(project.getLocationHash() + "/" + task)) return;
            NotificationGroupManager.getInstance().getNotificationGroup(ApmServerService.GROUP)
                    .createNotification(ApmServerService.GROUP, ApmBundle.message("notify.gradle", task), NotificationType.INFORMATION)
                    .addAction(NotificationAction.createSimpleExpiring(ApmBundle.message("notify.dontShow"),
                            () -> PropertiesComponent.getInstance().setValue(DONT_SHOW, true)))
                    .notify(project);
        } catch (Throwable ignore) {
            // 안내일 뿐이라 실행에 영향을 주지 않는다
        }
    }

    /** Gradle 실행 구성이고 서버를 띄우는 작업이면 그 작업 이름 */
    static String serverTask(RunProfile profile) {
        if (profile == null || !profile.getClass().getName().toLowerCase(Locale.ROOT).contains("gradle")) return null;
        return serverTask(taskNames(profile));
    }

    static String serverTask(Collection<String> tasks) {
        for (String t : tasks) {
            String name = t.substring(t.lastIndexOf(':') + 1).toLowerCase(Locale.ROOT);
            if (SERVER_TASKS.contains(name)) return t;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<String> taskNames(RunProfile profile) {
        try {
            Method gs = profile.getClass().getMethod("getSettings");
            Object settings = gs.invoke(profile);
            Object names = settings.getClass().getMethod("getTaskNames").invoke(settings);
            return names instanceof List<?> l ? (List<String>) l : Collections.emptyList();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return Collections.emptyList();
        }
    }
}
