package com.backendlab.apm.ide;

import com.intellij.execution.Executor;
import com.intellij.execution.configurations.JavaParameters;
import com.intellij.execution.configurations.ParametersList;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.runners.JavaProgramPatcher;
import com.intellij.ide.plugins.IdeaPluginDescriptor;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.PluginId;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Run/Debug 실행 직전에 -javaagent 를 추가한다 (com.intellij.java.programPatcher).
 * Smart Tomcat 과 Spring Boot 실행이 대상이다. Gradle 로 위임된 실행에는 적용되지 않는다.
 */
public final class ApmProgramPatcher extends JavaProgramPatcher {
    private static final Logger LOG = Logger.getInstance(ApmProgramPatcher.class);
    static final String PLUGIN_ID = "com.backendlab.apm";
    static final String AGENT_JAR = "backendlab-apm-agent.jar";

    @Override
    public void patchJavaParameters(Executor executor, RunProfile configuration, JavaParameters javaParameters) {
        try {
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
            String name = AgentTarget.sanitize(configuration.getName());
            vm.add("-javaagent:" + agent + "=name=" + name);
            ApmServerService.getInstance().ensureStarted();
            LOG.info("BackendLab APM agent attached to '" + configuration.getName() + "' (" + executor.getId() + ")");
        } catch (Throwable t) {
            LOG.warn("BackendLab APM: failed to attach agent", t); // 실행 자체는 막지 않는다
        }
    }

    static Path agentJar() {
        IdeaPluginDescriptor d = PluginManagerCore.getPlugin(PluginId.getId(PLUGIN_ID));
        if (d == null) return null;
        Path p = d.getPluginPath().resolve("agent").resolve(AGENT_JAR);
        return Files.isRegularFile(p) ? p : null;
    }
}
