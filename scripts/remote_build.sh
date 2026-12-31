set -euo pipefail

export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
export PATH="$JAVA_HOME/bin:$HOME/.cargo/bin:$PATH"

target="${1:?target is required}"
run_id="${2:?run id is required}"
export VERSION_NAME="${3:?version is required}"
artifact_root="build/remote-artifacts/$run_id"
mkdir -p "$artifact_root"

build_core() {
    (cd core && cargo fmt --check && cargo clippy --all-targets -- -D warnings && cargo test)
}

build_daemon() {
    (cd daemon && cargo fmt --check && cargo clippy --all-targets --locked -- -D warnings && cargo test --locked && cargo build --release --locked)
    mkdir -p "$artifact_root/daemon"
    cp daemon/target/release/omakeepickd "$artifact_root/daemon/omakeepickd-x86_64-linux-v$VERSION_NAME"
}

build_android_debug() {
    (cd android && ./gradlew assembleDebug)
    mkdir -p "$artifact_root/android-debug"
    cp android/app/build/outputs/apk/debug/app-debug.apk "$artifact_root/android-debug/Keepick-android-debug-v$VERSION_NAME.apk"
}

build_android_release() {
    (cd android && ./gradlew assembleRelease bundleRelease)
    mkdir -p "$artifact_root/android-release"
    cp android/app/build/outputs/apk/release/app-release.apk "$artifact_root/android-release/Keepick-android-release-v$VERSION_NAME.apk"
    cp android/app/build/outputs/bundle/release/app-release.aab "$artifact_root/android-release/Keepick-android-release-v$VERSION_NAME.aab"
}

case "$target" in
    android-debug)
        build_android_debug
        ;;
    android-release)
        build_android_release
        ;;
    android-all)
        build_android_debug
        build_android_release
        ;;
    core)
        build_core
        ;;
    daemon)
        build_daemon
        ;;
    all)
        build_core
        build_daemon
        build_android_debug
        build_android_release
        ;;
    *)
        printf 'Unknown remote build target: %s\n' "$target" >&2
        exit 2
        ;;
esac
