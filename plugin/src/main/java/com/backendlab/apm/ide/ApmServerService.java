package com.backendlab.apm.ide;

import com.backendlab.apm.server.ApmWebServer;
import com.backendlab.apm.server.WasDirs;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;

import java.io.IOException;
import java.net.BindException;

/** 애플리케이션 단위로 웹 서버를 하나만 띄운다. 프로젝트 창이 여러 개여도 공유한다. */
@Service(Service.Level.APP)
public final class ApmServerService implements Disposable {
    public static final int DEFAULT_PORT = 7070;
    public static final int KEEP_DAYS = 7;
    private static final Logger LOG = Logger.getInstance(ApmServerService.class);

    private ApmWebServer server;
    private boolean portWarned;

    public static ApmServerService getInstance() {
        return ApplicationManager.getApplication().getService(ApmServerService.class);
    }

    public synchronized boolean ensureStarted() {
        if (server != null) return true;
        WasDirs dirs = new WasDirs(WasDirs.defaultRoot());
        dirs.cleanup(KEEP_DAYS);
        try {
            server = ApmWebServer.start(DEFAULT_PORT, dirs.root(), new IdeOpener());
            LOG.info("BackendLab APM web server: http://localhost:" + server.port());
            return true;
        } catch (BindException e) {
            // 다른 포트로 바꾸지 않고 알린다
            if (!portWarned) {
                portWarned = true;
                NotificationGroupManager.getInstance().getNotificationGroup("BackendLab APM")
                        .createNotification("BackendLab APM",
                                "Port " + DEFAULT_PORT + " is already in use. Free the port and restart the IDE.",
                                NotificationType.WARNING)
                        .notify(null);
            }
            return false;
        } catch (IOException e) {
            LOG.warn("BackendLab APM web server failed", e);
            return false;
        }
    }

    public synchronized String url() {
        return "http://localhost:" + (server != null ? server.port() : DEFAULT_PORT) + "/";
    }

    @Override
    public synchronized void dispose() {
        if (server != null) {
            server.stop();
            server = null;
        }
    }
}
