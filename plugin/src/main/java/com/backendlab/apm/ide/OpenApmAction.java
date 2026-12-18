package com.backendlab.apm.ide;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAware;
import org.jetbrains.annotations.NotNull;

/** Tools > BackendLab APM > 대시보드 열기: IDE 도구 창으로 연다. 못 쓰면 브라우저로 */
public final class OpenApmAction extends AnAction implements DumbAware {
    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        if (!ApmToolWindowFactory.show(e.getProject())) OpenInBrowserAction.open();
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}
