package com.backendlab.apm.ide;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.icons.AllIcons;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import com.intellij.ui.jcef.JBCefApp;
import com.intellij.ui.jcef.JBCefBrowser;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * IDE 안에서 대시보드를 보는 도구 창. IntelliJ 내장 브라우저(JCEF)로 같은 화면(localhost)을 띄운다.
 * JCEF 를 못 쓰는 환경이면 외부 브라우저로 여는 안내만 보인다.
 */
public final class ApmToolWindowFactory implements ToolWindowFactory, DumbAware {
    static final String ID = "BackendLab APM";
    /** 포트가 바뀌면 열려 있는 도구 창을 새 주소로 다시 연다 */
    private static final List<JBCefBrowser> OPEN = new CopyOnWriteArrayList<>();

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        ApmServerService server = ApmServerService.getInstance();
        JPanel panel = new JPanel(new BorderLayout());
        DefaultActionGroup group = new DefaultActionGroup();
        JComponent body;
        if (JBCefApp.isSupported()) {
            server.ensureStarted();
            JBCefBrowser browser = new JBCefBrowser(pageUrl(server.url()));
            OPEN.add(browser);
            Disposable d = toolWindow.getDisposable();
            Disposer.register(d, browser);
            Disposer.register(d, () -> OPEN.remove(browser));
            group.add(new SimpleAction(ApmBundle.message("toolwindow.reload"), AllIcons.Actions.Refresh,
                    () -> browser.loadURL(pageUrl(server.url()))));
            body = browser.getComponent();
        } else {
            JBLabel label = new JBLabel(ApmBundle.message("toolwindow.noJcef"));
            label.setBorder(JBUI.Borders.empty(12));
            body = label;
        }
        group.add(new SimpleAction(ApmBundle.message("action.BackendLabApm.OpenBrowser.text"), AllIcons.General.Web,
                OpenInBrowserAction::open));
        ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar("BackendLabApm.ToolWindow", group, true);
        toolbar.setTargetComponent(panel);
        panel.add(toolbar.getComponent(), BorderLayout.NORTH);
        panel.add(body, BorderLayout.CENTER);
        Content content = ContentFactory.getInstance().createContent(panel, "", false);
        toolWindow.getContentManager().addContent(content);
    }

    /** 도구 창을 연다. JCEF 를 못 쓰거나 프로젝트가 없으면 false */
    static boolean show(Project project) {
        if (project == null || project.isDisposed() || !JBCefApp.isSupported()) return false;
        ToolWindow tw = ToolWindowManager.getInstance(project).getToolWindow(ID);
        if (tw == null) return false;
        tw.activate(null);
        return true;
    }

    /** 포트 변경 후 열린 도구 창을 새 주소로 */
    static void reloadAll(String url) {
        ApplicationManager.getApplication().invokeLater(() -> {
            for (JBCefBrowser b : OPEN) b.loadURL(pageUrl(url));
        });
    }

    /** 도구 창 화면은 IDE 테마(라이트/다크)를 따른다 */
    static String theme() {
        return JBColor.isBright() ? "light" : "dark";
    }

    static String pageUrl(String serverUrl) {
        return serverUrl + "?theme=" + theme();
    }

    /** IDE 테마가 바뀌면 열린 도구 창의 테마만 바꾼다(다시 읽지 않아 선택한 요청이 그대로 남는다) */
    static void applyTheme() {
        String js = "window.apmSetTheme && window.apmSetTheme('" + theme() + "')";
        for (JBCefBrowser b : OPEN) {
            b.getCefBrowser().executeJavaScript(js, b.getCefBrowser().getURL(), 0);
        }
    }

    private static final class SimpleAction extends AnAction implements DumbAware {
        private final Runnable run;

        SimpleAction(String text, javax.swing.Icon icon, Runnable run) {
            super(text, text, icon);
            this.run = run;
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            run.run();
        }
    }
}
