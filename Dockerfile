FROM ubuntu:24.04

ARG DEBIAN_FRONTEND=noninteractive

RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates curl git unzip usbutils nodejs openjdk-21-jdk-headless \
    && rm -rf /var/lib/apt/lists/*

ENV ANDROID_HOME=/opt/android-sdk
ENV PATH="/opt/gradle/bin:${ANDROID_HOME}/cmdline-tools/latest/bin:${ANDROID_HOME}/platform-tools:${PATH}"

# Checksums: Google's repository2-3.xml (SHA-1) and services.gradle.org (SHA-256).
RUN curl -fsSL -o /tmp/tools.zip https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip \
    && echo "004febf4fc1c08a429c3a8bb9811ce5b48c69652  /tmp/tools.zip" | sha1sum -c - \
    && mkdir -p ${ANDROID_HOME}/cmdline-tools \
    && unzip -q /tmp/tools.zip -d ${ANDROID_HOME}/cmdline-tools \
    && mv ${ANDROID_HOME}/cmdline-tools/cmdline-tools ${ANDROID_HOME}/cmdline-tools/latest \
    && rm /tmp/tools.zip

RUN curl -fsSL -o /tmp/gradle.zip https://services.gradle.org/distributions/gradle-9.9.4-bin.zip \
    && echo "b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b  /tmp/gradle.zip" | sha256sum -c - \
    && unzip -q /tmp/gradle.zip -d /opt && mv /opt/gradle-9.9.4 /opt/gradle \
    && rm /tmp/gradle.zip

# Accepts the Android SDK License Agreement (developer.android.com/studio/terms).
RUN yes | sdkmanager --licenses > /dev/null \
    && sdkmanager "platform-tools" "platforms;android-37.0" "build-tools;37.0.0" > /dev/null

# Virtual phone for ./dev emulator. Its data lives in the volume on /avd.
RUN apt-get update && apt-get install -y --no-install-recommends \
    libasound2t64 libdbus-1-3 libdrm2 libegl1 libfontconfig1 libgbm1 libgl1 libnss3 libpulse0 libsm6 \
    libx11-xcb1 libxcb-cursor0 libxcb-icccm4 libxcb-image0 libxcb-keysyms1 libxcb-randr0 libxcb-render-util0 \
    libxcb-shape0 libxcb-xinerama0 libxcb-xkb1 libxcomposite1 libxcursor1 libxdamage1 libxi6 \
    libxkbcommon-x11-0 libxkbfile1 libxrandr2 libxshmfence1 libxss1 libxtst6 \
    && rm -rf /var/lib/apt/lists/* \
    && sdkmanager "emulator" "system-images;android-34;google_apis;x86_64" > /dev/null \
    && chmod -R a+X ${ANDROID_HOME}/emulator \
    && mkdir /avd && chown 1000:1000 /avd
