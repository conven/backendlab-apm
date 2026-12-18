package com.backendlab.apm.ide;

import com.backendlab.apm.server.WasDirs;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.util.ArrayList;
import java.util.List;

/** Tools > BackendLab APM > Delete Records… : WAS 를 골라 기록을 지운다. 고정한 요청은 기본으로 남긴다. */
public final class DeleteRecordsAction extends AnAction {
    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        WasDirs dirs = new WasDirs(WasDirs.defaultRoot());
        Dialog d = new Dialog(project, dirs);
        if (!d.showAndGet()) return;
        String was = d.selectedWas();
        boolean pinned = d.pinned.isSelected();
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            WasDirs.Deleted r = dirs.delete(was, pinned);
            NotificationGroupManager.getInstance().getNotificationGroup(ApmServerService.GROUP)
                    .createNotification(ApmServerService.GROUP,
                            ApmBundle.message("notify.deleted", StringUtil.formatFileSize(r.bytes())),
                            NotificationType.INFORMATION)
                    .notify(project);
        });
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    private static final class Dialog extends DialogWrapper {
        private final WasDirs dirs;
        private final List<String> ids = new ArrayList<>();
        private final ComboBox<String> was = new ComboBox<>();
        private final JBCheckBox pinned = new JBCheckBox(ApmBundle.message("delete.pinned"));
        private final JBLabel size = new JBLabel();

        Dialog(@Nullable Project project, WasDirs dirs) {
            super(project);
            this.dirs = dirs;
            ids.add(null);
            was.addItem(ApmBundle.message("delete.all"));
            for (WasDirs.Was w : dirs.list()) {
                ids.add(w.id());
                was.addItem(w.running() ? ApmBundle.message("delete.running", w.name()) : w.name());
            }
            was.addActionListener(ev -> updateSize());
            pinned.addActionListener(ev -> updateSize());
            setTitle(ApmBundle.message("delete.title"));
            setOKButtonText(ApmBundle.message("delete.ok"));
            init();
            updateSize();
        }

        String selectedWas() {
            int i = was.getSelectedIndex();
            return i < 0 ? null : ids.get(i);
        }

        private void updateSize() {
            String w = selectedWas();
            boolean p = pinned.isSelected();
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                long bytes = dirs.size(w, p);
                ApplicationManager.getApplication().invokeLater(
                        () -> size.setText(ApmBundle.message("delete.size", StringUtil.formatFileSize(bytes))),
                        ModalityState.any());
            });
        }

        @Override
        protected @Nullable JComponent createCenterPanel() {
            JBLabel note = new JBLabel(ApmBundle.message("delete.note"));
            note.setForeground(UIUtil.getContextHelpForeground());
            return FormBuilder.createFormBuilder()
                    .addLabeledComponent(ApmBundle.message("delete.was"), was)
                    .addComponent(pinned)
                    .addComponent(size)
                    .addComponent(note)
                    .getPanel();
        }
    }
}
