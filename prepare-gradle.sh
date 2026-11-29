#!/bin/sh
# Generate Gradle's official wrapper from a pinned, verified distribution.
set -eu

project_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
distribution=gradle-9.6.0-bin.zip
checksum=bbaeb2fef8710818cf0e261201dab964c572f92b942812df0c3620d62a529a01

if [ -f "$project_dir/gradle/wrapper/gradle-wrapper.jar" ] && [ -x "$project_dir/gradlew" ]; then
    exit 0
fi

if [ -z "${JAVA_HOME:-}" ] && [ -x '/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java' ]; then
    JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home'
    export JAVA_HOME
fi
java_bin=${JAVA_HOME:+$JAVA_HOME/bin/}java
if ! "$java_bin" -version >/dev/null 2>&1; then
    printf '%s\n' '请先安装 Android Studio，或将 JAVA_HOME 指向 JDK 17 或更新版本。' >&2
    exit 1
fi

temp_dir=$(mktemp -d "${TMPDIR:-/tmp}/noonlisten-gradle.XXXXXX")
trap 'rm -rf -- "$temp_dir"' EXIT
trap 'exit 1' HUP INT TERM

curl --fail --show-error --location --retry 2 --connect-timeout 15 --max-time 600 \
    --output "$temp_dir/$distribution" \
    "https://downloads.gradle.org/distributions/$distribution"
(
    cd "$temp_dir"
    printf '%s  %s\n' "$checksum" "$distribution" | shasum -a 256 -c -
    unzip -q "$distribution"
    # Create the wrapper in an isolated project so no Android SDK or plugins
    # are needed to prepare it.
    mkdir wrapper-build
    printf "rootProject.name = 'noonlisten-wrapper'\n" > wrapper-build/settings.gradle
    GRADLE_USER_HOME="$temp_dir/gradle-home" ./gradle-9.6.0/bin/gradle -p wrapper-build --no-daemon wrapper \
        --gradle-version 9.6.0 --gradle-distribution-sha256-sum "$checksum" \
        --no-validate-url
    cp wrapper-build/gradlew wrapper-build/gradlew.bat "$project_dir/"
    cp wrapper-build/gradle/wrapper/gradle-wrapper.jar "$project_dir/gradle/wrapper/"
)
