package com.backendlab.apm.ide;

import com.intellij.DynamicBundle;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.PropertyKey;

/** 플러그인 문구. IDE 언어가 한국어면 ApmBundle_ko 를 쓴다. */
public final class ApmBundle extends DynamicBundle {
    static final String PATH = "messages.ApmBundle";
    private static final ApmBundle INSTANCE = new ApmBundle();

    private ApmBundle() {
        super(ApmBundle.class, PATH);
    }

    public static @Nls String message(@NotNull @PropertyKey(resourceBundle = PATH) String key, Object @NotNull ... params) {
        return INSTANCE.getMessage(key, params);
    }

    /** 웹 화면 언어 (en, ko) */
    public static String language() {
        String lang = DynamicBundle.getLocale().getLanguage();
        return "ko".equals(lang) ? "ko" : "en";
    }
}
