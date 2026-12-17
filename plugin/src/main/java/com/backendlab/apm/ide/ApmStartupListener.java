package com.backendlab.apm.ide;

import com.intellij.ide.AppLifecycleListener;
import com.intellij.openapi.application.ApplicationManager;

/** IDE가 뜨면 웹 서버를 띄운다. WAS를 끈 뒤에도 이력을 볼 수 있게 하기 위해서다. */
public final class ApmStartupListener implements AppLifecycleListener {
    @Override
    public void appFrameCreated(java.util.List<String> commandLineArgs) {
        ApplicationManager.getApplication().executeOnPooledThread(() -> ApmServerService.getInstance().ensureStarted());
    }
}
