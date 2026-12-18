package com.backendlab.apm.ide;

import com.intellij.ide.ui.LafManager;
import com.intellij.ide.ui.LafManagerListener;
import org.jetbrains.annotations.NotNull;

/** IDE 테마를 바꾸면 도구 창 대시보드도 라이트/다크를 바꾼다 */
public final class ApmThemeListener implements LafManagerListener {
    @Override
    public void lookAndFeelChanged(@NotNull LafManager source) {
        ApmToolWindowFactory.applyTheme();
    }
}
