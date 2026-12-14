# SPDX-License-Identifier: GPL-3.0-only
# GooseyArc release keep rules (X-GPQ-04/05, D-120). Keep only what is reached by name; everything else is left to
# R8 (optimisation, shrinking, obfuscation). The defaults come from proguard-android-optimize.txt, which already keeps:
#   - native method names and their classes (-keepclasseswithmembernames class * { native <methods>; }): this covers
#     engine/runtime NativeBridge, whose external funs are bound by JNI default naming (no RegisterNatives). The native
#     side calls back only java/lang/String, never an app class.
#   - enum values()/valueOf(): settings, layouts and gamepad maps store enum names and read them back with valueOf.
#   - Parcelable CREATOR fields, View constructors, onClick methods, @Keep.
# AndroidX (Room, DataStore, Compose, lifecycle, navigation) ship their own consumer rules.

# Readable crash stack traces with the kept mapping file (mapping.txt stays on this machine, never committed).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
