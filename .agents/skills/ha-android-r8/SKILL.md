---
name: ha-android-r8
description: Home Assistant Android R8 shrinking and optimization. Use when a crash or failure only happens in a release build, when adding or reviewing a keep rule, when code is reached by reflection, serialization, JNI, or a resource by name, or when checking logs of a release build for R8 problems.
---

# HA Android R8

Release builds are shrunk and optimized by R8 but not obfuscated (`.r8/apps.pro`): names stay real, while removed, inlined, and merged code makes stack frames show `r8-map-id-<hash>` instead of a source file and line. A missing keep rule only fails at runtime, often caught and logged rather than fatal.

## 1. Recognize it

```bash
grep -nE 'ClassNotFoundException|NoClassDefFoundError|NoSuchMethodError|NoSuchFieldError|NoSuchMethodException|AbstractMethodError|IncompatibleClassChangeError|UnsatisfiedLinkError|No implementation found|SerializationException|Serializer for class|Resources\$NotFoundException' <logcat>
```

Only hits from the app count: the line or its stack trace names `io.homeassistant.companion.android`. Devices log the same errors for their own system apps.

## 2. Prove it

R8 writes its outputs to `<module>/build/outputs/mapping/<variant>/`; the E2E workflow ships those of the tested APK in `e2e-artifacts/r8/`. Both files below are large: `grep` them, never read them whole.

`usage.txt` lists what R8 removed. A class removed as a whole is one line holding only its name. A line `<class>:` means the class is kept, and only the members indented under it are removed.

```bash
grep -n -x -F '<fully.qualified.Class>' usage.txt                # the whole class
grep -n -A500 -x -F '<fully.qualified.Class>:' usage.txt | grep -m1 -n -F '<member name>'
```

Check that the member found is still under that class (no unindented line before it) and has the signature the error names.

`resources.txt` lists every resource, kept or not. Only `is not reachable` means removed:

```bash
grep -n -E '^<type>:<resource_name>:[0-9]+ is not reachable' resources.txt
```

Removed, exactly as the error names it, means R8 caused it. Kept, or no exact match, means the cause is elsewhere or unproven.

`retrace mapping.txt <file>` (Android SDK `cmdline-tools`) restores source files, lines, and inlined frames in a stack trace or a whole logcat.

## 3. Fix it

Add the narrowest keep rule next to the code that needs it, with a comment saying what reaches it and how:

- `consumer-rules.pro` of the library module for code in that module.
- `proguard-rules.pro` of the app module for code in that module only.
- A `tools:keep` entry in a `res/raw/*_keep.xml` for a resource resolved by name.

## 4. Reproduce it

```bash
./gradlew :app:connectedFullReleaseAndroidTest -PtestBuildType=release
```

`-PtestBuildType=release` runs the instrumentation tests against the R8 output, as PR CI does next to debug. The keep rules for what the tests themselves reference in the app are generated (`InstrumentationKeepRules.kt`), so a new test needs none. That makes it best effort: the tested app keeps more than the shipped one, and only the E2E flows run the shipped R8 output. A release build is signed with the keystore given by the `KEYSTORE_*` environment variables.
