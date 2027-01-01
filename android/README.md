# Kanariv Compose Multiplatform GUI (Android + Desktop)

This directory contains Kanariv's unified **Compose Multiplatform** frontend targeting both **Android (`:app`)** and **Desktop JVM (`:desktop`)** from a single shared UI/controller/repository module (`:shared`).

- **`:shared`** (`android/shared`): Shared Compose UI, `KanarivController`, `KanarivRepository` (full C++23 JSON IPC protocol coverage), zero-recomposition `PlaybackTelemetry` (`StateFlow` bus for 60 fps Cava/scrub/live `AudioFeatures` ticks), 4 surface themes (`Frosted Glass`, `Liquid Glass`, `Liquid Metal`, `Material`), 5 backdrop modes, `MockKanarivTransport`, and `:shared:desktopTest` UI + repository tests.
- **`:app`** (`android/app`): Android entry point (`MainActivity`), foreground `KanarivService`, `MediaSession` + `MediaStyle` notifications, SAF file/folder/playlist/config pickers, `ACTION_VIEW` (`PlayFiles`) intent handling, and JNI bridge (`jni_bridge.cpp` / `media_session_android.cpp`) hosting the C++23 engine in-process.
- **`:desktop`** (`android/desktop`): Desktop JVM runner (`DesktopIpcTransport` over Windows Named Pipes and Linux/macOS Unix Domain Sockets, keyboard shortcuts, in-app volume/mute control, and offline mock preview fallback).

## Requirements

- **JDK 21** (`JAVA_HOME`).
- **Android SDK** with platform 36/37 and build-tools 36 (`ANDROID_HOME`).
- **Android NDK r30** (`ANDROID_NDK_ROOT`) for rebuilding native `.so` libraries.
- **Gradle Wrapper** (`./gradlew` / `.\gradlew.bat`, bundled with Gradle 9.x and AGP 9.x for Android 16 KB page-size alignment).
- `adb` for installing and inspecting on Android devices.

## Build & Test

### 1. Run Shared Compose UI & Repository Tests + Desktop Compile (no Android NDK required)

```sh
cd android
./gradlew :shared:desktopTest :desktop:compileKotlinJvm
```

On Windows PowerShell 5.1:

```powershell
$env:JAVA_HOME='D:\Java\jdk-21'; $env:ANDROID_HOME='D:\android-sdk'
Set-Location android
.\gradlew.bat :shared:desktopTest :desktop:compileKotlinJvm '-Dorg.gradle.jvmargs=-Xmx1280m' '-Pkotlin.compiler.execution.strategy=in-process'
```

### 2. Run Desktop GUI

Connects automatically to a running `kanarivd` daemon over the OS default pipe/socket (or `--pipe=<path>`), falling back to an interactive mock engine (`--mock`):

```sh
./gradlew :desktop:run
# Or against a custom pipe/socket:
./gradlew :desktop:run --args="--pipe=/run/user/1000/kanariv.sock"
```

### 3. Build & Stage Native Android Libraries (`.so` files are gitignored)

1. Build `libkanariv.so` for your target ABI (`arm64-v8a`, `armeabi-v7a`, `x86_64`) from the repo root:

   ```sh
   python3 scripts/configure.py android --ndk "$ANDROID_NDK_ROOT" \
     --android-abi arm64-v8a --android-api 24 \
     --ffmpeg-root <ffmpeg-android-prefix> \
     --build-dir build/android-arm64 --build
   ```

2. Build the JNI bridge `libkanariv_android.so`:

   ```sh
   cmake -S android -B android/build/cmake-arm64 -G Ninja \
     -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake" \
     -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 -DANDROID_STL=c++_shared
   cmake --build android/build/cmake-arm64 -j
   ```

3. Strip and copy `libkanariv.so`, `libkanariv_android.so`, trimmed FFmpeg `.so` libs, and `libc++_shared.so` into `android/app/src/main/jniLibs/<abi>/`:

   ```sh
   mkdir -p android/app/src/main/jniLibs/arm64-v8a
   cp build/android-arm64/libkanariv.so android/app/src/main/jniLibs/arm64-v8a/
   cp android/build/cmake-arm64/libkanariv_android.so android/app/src/main/jniLibs/arm64-v8a/
   "$ANDROID_NDK_ROOT"/toolchains/llvm/prebuilt/*/bin/llvm-strip --strip-unneeded \
     android/app/src/main/jniLibs/arm64-v8a/libkanariv.so \
     android/app/src/main/jniLibs/arm64-v8a/libkanariv_android.so
   ```

4. Build the Android APK (pass `-Pkanariv.abis=arm64-v8a,armeabi-v7a,x86_64` for multi-ABI builds; set `KANARIV_KEYSTORE_PATH` / `KANARIV_KEYSTORE_PASSWORD` / `KANARIV_KEY_ALIAS` / `KANARIV_KEY_PASSWORD` for signed `:app:assembleRelease` builds):

   ```sh
   cd android
   ./gradlew :app:assembleDebug
   ```

The debug APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`.

## Install & Verify on Device

```sh
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.kanariv.app/.MainActivity
adb logcat -s KanarivBridge KanarivService KanarivMain
```

Exercise media-session controls without touching the device:

```sh
adb shell cmd media_session dispatch play-pause
adb shell cmd media_session dispatch next
adb shell cmd media_session dispatch previous
```

## Architecture Notes

- `KanarivBridge` loads `libkanariv_android.so` (which links against the unified `libkanariv.so` SDK and trimmed FFmpeg `.so` libraries).
- `android/jni_bridge.cpp` stores the in-process `kanariv::service::Host` in a `std::shared_ptr` and releases `g_hostMutex` before calling `Service::dispatchCommand`, so unlocked commands (`StatusWait` and `WaveformGet`) never block `Play`/`Pause`/`Seek`/`SpectrumReq`.
- `JNI_OnLoad` registers `createAndroid` through `MediaSession::setAndroidFactory()`, keeping JNI code out of the core C++ SDK.
- R8/ProGuard keep rules live in `android/app/proguard-rules.pro`.
