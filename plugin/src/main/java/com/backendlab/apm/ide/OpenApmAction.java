package com.backendlab.apm.ide;

import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import org.jetbrains.annotations.NotNull;

/** Tools > Open BackendLab APM */
public final class OpenApmAction extends AnAction {
    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        ApmServerService s = ApmServerService.getInstance();
        s.ensureStarted();
        BrowserUtil.browse(s.url());
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}
