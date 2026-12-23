package com.backendlab.apm.ide;

import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.ui.TitledSeparator;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import java.util.Objects;

/** Settings > Tools > BackendLab APM */
public final class ApmConfigurable implements Configurable {
    private JBCheckBox enabled;
    private JSpinner port;
    private JBLabel portHint;
    private JSpinner keepDays;
    private JBCheckBox flow;
    private JBCheckBox autoPackages;
    private JBTextField packages;
    private JBCheckBox bind;
    private JBCheckBox hideValues;

    @Override
    public @NlsContexts.ConfigurableName String getDisplayName() {
        return ApmBundle.message("settings.title");
    }

    @Override
    public @Nullable JComponent createComponent() {
        enabled = new JBCheckBox(ApmBundle.message("settings.enabled"));
        port = new JSpinner(new SpinnerNumberModel(ApmSettings.DEFAULT_PORT, 1024, 65535, 1));
        port.setEditor(new JSpinner.NumberEditor(port, "#"));
        portHint = hint("");
        port.addChangeListener(e -> portHint.setText(ApmBundle.message("settings.port.hint", port.getValue())));
        keepDays = new JSpinner(new SpinnerNumberModel(ApmSettings.DEFAULT_KEEP_DAYS, 1, 365, 1));
        flow = new JBCheckBox(ApmBundle.message("settings.flow"));
        autoPackages = new JBCheckBox(ApmBundle.message("settings.autoPackages"));
        packages = new JBTextField();
        bind = new JBCheckBox(ApmBundle.message("settings.bind"));
        hideValues = new JBCheckBox(ApmBundle.message("settings.hideValues"));
        flow.addChangeListener(e -> {
            autoPackages.setEnabled(flow.isSelected());
            packages.setEnabled(flow.isSelected());
        });
        JPanel panel = FormBuilder.createFormBuilder()
                .addComponent(enabled)
                .addLabeledComponent(ApmBundle.message("settings.port"), port)
                .addComponentToRightColumn(portHint)
                .addLabeledComponent(ApmBundle.message("settings.keepDays"), keepDays)
                .addComponentToRightColumn(hint(ApmBundle.message("settings.keepDays.hint")))
                .addComponent(hideValues)
                .addComponent(indent(hint(ApmBundle.message("settings.hideValues.hint"))))
                .addComponent(new TitledSeparator(ApmBundle.message("settings.agent")))
                .addComponent(flow)
                .addComponent(indent(autoPackages))
                .addLabeledComponent(ApmBundle.message("settings.packages"), packages)
                .addComponentToRightColumn(hint(ApmBundle.message("settings.packages.hint")))
                .addComponent(bind)
                .addComponent(hint(ApmBundle.message("settings.nextRun")))
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
        reset();
        return panel;
    }

    private static JBLabel hint(String text) {
        JBLabel l = new JBLabel(text);
        l.setComponentStyle(UIUtil.ComponentStyle.SMALL);
        l.setFontColor(UIUtil.FontColor.BRIGHTER);
        return l;
    }

    private static JComponent indent(JComponent c) {
        c.setBorder(javax.swing.BorderFactory.createEmptyBorder(0, 20, 0, 0));
        return c;
    }

    @Override
    public boolean isModified() {
        ApmSettings.State s = ApmSettings.current();
        return enabled.isSelected() != s.enabled
                || (int) port.getValue() != s.port
                || (int) keepDays.getValue() != s.keepDays
                || flow.isSelected() != s.flow
                || autoPackages.isSelected() != s.autoPackages
                || !Objects.equals(packages.getText().trim(), s.packages)
                || bind.isSelected() != s.bind
                || hideValues.isSelected() != s.hideValues;
    }

    @Override
    public void apply() throws ConfigurationException {
        int p = (int) port.getValue(), days = (int) keepDays.getValue();
        if (p < 1024 || p > 65535) throw new ConfigurationException(ApmBundle.message("settings.port.invalid"));
        if (days < 1 || days > 365) throw new ConfigurationException(ApmBundle.message("settings.keepDays.invalid"));
        ApmSettings.State s = ApmSettings.current();
        boolean portChanged = s.port != p;
        s.enabled = enabled.isSelected();
        s.port = p;
        s.keepDays = days;
        s.flow = flow.isSelected();
        s.autoPackages = autoPackages.isSelected();
        s.packages = packages.getText().trim();
        s.bind = bind.isSelected();
        s.hideValues = hideValues.isSelected();
        if (portChanged) {
            com.intellij.openapi.application.ApplicationManager.getApplication()
                    .executeOnPooledThread(() -> ApmServerService.getInstance().portChanged());
        }
    }

    @Override
    public void reset() {
        ApmSettings.State s = ApmSettings.current();
        enabled.setSelected(s.enabled);
        port.setValue(s.port);
        portHint.setText(ApmBundle.message("settings.port.hint", s.port));
        keepDays.setValue(s.keepDays);
        flow.setSelected(s.flow);
        autoPackages.setSelected(s.autoPackages);
        autoPackages.setEnabled(s.flow);
        packages.setText(s.packages);
        packages.setEnabled(s.flow);
        bind.setSelected(s.bind);
        hideValues.setSelected(s.hideValues);
    }
}
