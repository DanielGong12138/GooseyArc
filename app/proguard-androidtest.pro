# SPDX-License-Identifier: GPL-3.0-only
# R8 rules for the instrumentation test APK of the local "optimized" build only (X-GPQ-05).
# androidx.test references ErrorProne annotations that are compile-time only and not packaged.
-dontwarn com.google.errorprone.annotations.**
