package com.backendlab.apm.ide;

import com.intellij.execution.Executor;
import com.intellij.execution.configurations.JavaParameters;
import com.intellij.execution.configurations.ParametersList;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.runners.JavaProgramPatcher;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.ide.plugins.cl.PluginAwareClassLoader;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.jps.model.java.JavaSourceRootType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Run/Debug 실행 직전에 -javaagent 를 추가한다 (com.intellij.java.programPatcher).
 * Smart Tomcat 과 Spring Boot 실행이 대상이다. 설정은 에이전트 인자로 넘긴다.
 */
public final class ApmProgramPatcher extends JavaProgramPatcher {
    private static final Logger LOG = Logger.getInstance(ApmProgramPatcher.class);
    static final String PLUGIN_ID = "com.backendlab.apm";
    static final String AGENT_JAR = "backendlab-apm-agent.jar";

    @Override
    public void patchJavaParameters(Executor executor, RunProfile configuration, JavaParameters javaParameters) {
        try {
            ApmSettings.State s = ApmSettings.current();
            if (!s.enabled) return;
            String typeId = configuration instanceof RunConfiguration rc ? rc.getType().getId() : "";
            if (!AgentTarget.isTarget(typeId, javaParameters.getMainClass(), javaParameters.getClassPath().getPathList())) {
                return;
            }
            ParametersList vm = javaParameters.getVMParametersList();
            for (String p : vm.getParameters()) {
                if (p.contains(AGENT_JAR)) return; // 이미 붙어 있다
            }
            Path agent = agentJar();
            if (agent == null) {
                LOG.warn("BackendLab APM agent jar not found");
                return;
            }
            Project project = configuration instanceof RunConfiguration rc ? rc.getProject() : null;
            String args = agentArgs(AgentTarget.sanitize(configuration.getName()), s,
                    s.flow && s.autoPackages && project != null ? sourceRoots(project) : Collections.emptyList());
            vm.add("-javaagent:" + agent + "=" + args);
            ApmServerService.getInstance().ensureStarted();
            LOG.info("BackendLab APM agent attached to '" + configuration.getName() + "' (" + executor.getId() + "): " + args);
        } catch (Throwable t) {
            LOG.warn("BackendLab APM: failed to attach agent", t); // 실행 자체는 막지 않는다
        }
    }

    /**
     * name=..,bind=false,flow=false,packages=a;b,extra=c. 쉼표는 인자 구분자라 값에 넣지 않는다.
     * packages 는 자동(프로젝트 소스, jar 안 클래스 제외), extra 는 사용자가 넣은 패키지(jar 안도 포함).
     */
    static String agentArgs(String name, ApmSettings.State s, List<Path> roots) {
        StringBuilder sb = new StringBuilder("name=").append(name);
        if (!s.bind) sb.append(",bind=false");
        if (!s.flow) return sb.append(",flow=false").toString();
        String pkgs = ProjectPackages.agentValue(ProjectPackages.fromSourceRoots(roots), List.of());
        String extra = ProjectPackages.agentValue(List.of(), ProjectPackages.parse(s.packages));
        if (!pkgs.isEmpty()) sb.append(",packages=").append(pkgs);
        if (!extra.isEmpty()) sb.append(",extra=").append(extra);
        return sb.toString();
    }

    /** 프로젝트의 운영 소스 루트 (테스트 제외) */
    private static List<Path> sourceRoots(Project project) {
        return ApplicationManager.getApplication().runReadAction((Computable<List<Path>>) () -> {
            List<Path> out = new ArrayList<>();
            if (project.isDisposed()) return out;
            for (Module m : ModuleManager.getInstance(project).getModules()) {
                for (VirtualFile f : ModuleRootManager.getInstance(m).getSourceRoots(JavaSourceRootType.SOURCE)) {
                    if (f.isInLocalFileSystem()) out.add(f.toNioPath());
                }
            }
            return out;
        });
    }

    static Path agentJar() {
        // 이 클래스를 읽은 플러그인 클래스로더가 플러그인 정보를 안다 (PluginManager 의 조회 메서드는 내부 API)
        if (!(ApmProgramPatcher.class.getClassLoader() instanceof PluginAwareClassLoader cl)) return null;
        PluginDescriptor d = cl.getPluginDescriptor();
        Path p = d.getPluginPath().resolve("agent").resolve(AGENT_JAR);
        return Files.isRegularFile(p) ? p : null;
    }
}
