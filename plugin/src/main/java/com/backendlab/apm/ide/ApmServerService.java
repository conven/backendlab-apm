package com.backendlab.apm.ide;

import com.backendlab.apm.server.ApmWebServer;
import com.backendlab.apm.server.WasDirs;
import com.intellij.ide.BrowserUtil;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.options.ShowSettingsUtil;

import java.io.IOException;
import java.net.BindException;

/** 애플리케이션 단위로 웹 서버를 하나만 띄운다. 프로젝트 창이 여러 개여도 공유한다. */
@Service(Service.Level.APP)
public final class ApmServerService implements Disposable {
    static final String GROUP = "BackendLab APM";
    private static final Logger LOG = Logger.getInstance(ApmServerService.class);

    private ApmWebServer server;
    private int warnedPort;

    public static ApmServerService getInstance() {
        return ApplicationManager.getApplication().getService(ApmServerService.class);
    }

    public synchronized boolean ensureStarted() {
        if (server != null) return true;
        WasDirs dirs = new WasDirs(WasDirs.defaultRoot());
        dirs.cleanup(ApmSettings.current().keepDays);
        int port = ApmSettings.current().port;
        try {
            server = ApmWebServer.start(port, dirs.root(), new IdeOpener());
            LOG.info("BackendLab APM web server: http://localhost:" + server.port());
            return true;
        } catch (BindException e) {
            // 다른 포트로 바꾸지 않고 알린다 (한 포트당 한 번)
            if (warnedPort != port) {
                warnedPort = port;
                NotificationGroupManager.getInstance().getNotificationGroup(GROUP)
                        .createNotification(GROUP, ApmBundle.message("notify.portInUse", port), NotificationType.WARNING)
                        .addAction(NotificationAction.createSimpleExpiring(ApmBundle.message("notify.openSettings"),
                                () -> ShowSettingsUtil.getInstance().showSettingsDialog(null, ApmConfigurable.class)))
                        .notify(null);
            }
            return false;
        } catch (IOException e) {
            LOG.warn("BackendLab APM web server failed", e);
            return false;
        }
    }

    /** 설정에서 포트를 바꾸면 IDE 재시작 없이 다시 띄운다. 에이전트는 포트를 모르므로 WAS 재시작도 필요 없다. */
    public void portChanged() {
        boolean started;
        synchronized (this) {
            if (server != null && server.port() == ApmSettings.current().port) return;
            if (server != null) {
                server.stop();
                server = null;
            }
            started = ensureStarted();
        }
        if (started) {
            String url = url();
            ApmToolWindowFactory.reloadAll(url);
            NotificationGroupManager.getInstance().getNotificationGroup(GROUP)
                    .createNotification(GROUP, ApmBundle.message("notify.portChanged", url), NotificationType.INFORMATION)
                    .addAction(NotificationAction.createSimpleExpiring(ApmBundle.message("notify.openDashboard"),
                            () -> BrowserUtil.browse(url)))
                    .notify(null);
        }
    }

    public synchronized String url() {
        return "http://localhost:" + (server != null ? server.port() : ApmSettings.current().port) + "/";
    }

    @Override
    public synchronized void dispose() {
        if (server != null) {
            server.stop();
            server = null;
        }
    }
}
