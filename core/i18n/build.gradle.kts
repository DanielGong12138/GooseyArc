// SPDX-License-Identifier: GPL-3.0-only
// Localization: all user-visible strings live here (UI_SPEC §12). Default `values/` = English (US),
// used when the system language is not supported (F-LANG-01). `values-zh/` = Simplified Chinese.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "xyz.goosegba.arc.core.i18n"
    compileSdk = rootProject.extra["gaCompileSdk"] as Int
    defaultConfig { minSdk = rootProject.extra["gaMinSdk"] as Int }
    lint {
        // A missing translation is a build error; untranslated languages are simply not offered yet.
        error += "MissingTranslation"
    }
}
