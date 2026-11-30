# VaniGuru build image: JDK 17 + Android SDK (platform 35, build-tools 35.0.0) + Python for tools/.
#
# What it is for: building the debug APK, running the unit tests and the host-side tools
# (NCERT pack build, retrieval eval, dataset export). An Android app cannot run inside this
# container; the APK it produces is installed on a phone. See SETUP.md.
#
# Everything is pinned:
#   JDK            eclipse-temurin 17.0.17+10         (image tag)
#   Python         3.14.7 on Debian 12 "bookworm"     (image tag; the version tools/ was written and tested with)
#   cmdline-tools  build 13114758                     (SHA-256 below)
#   platform-tools 37.0.0 (adb)                       (SHA-256 below)
#   SDK packages   platforms;android-35, build-tools;35.0.0
#                  (compileSdk = 35 in app/build.gradle.kts; 35.0.0 is the build-tools default of AGP 8.13.2)
#   Gradle         8.14.3, fetched by ./gradlew       (gradle/wrapper/gradle-wrapper.properties)
#   Libraries      gradle/libs.versions.toml          (exact versions)
#   Python deps    tools/ncert/requirements.txt       (pymupdf==1.26.7)
# Not pinned one by one: the three Debian utilities installed with apt (curl, unzip, perl). They
# come from the pinned base image's Debian release; Debian removes superseded package versions
# from its mirrors, so an exact apt pin would stop building after the next security update.
#
# linux/amd64 on purpose: Google ships the Linux Android build tools (aapt2) for x86_64 only.
# On Apple-silicon Macs Docker runs this image under emulation (enable Rosetta in Docker Desktop).
#
# Building this image accepts the Android SDK licence agreements (`sdkmanager --licenses`).
# Read them first: https://developer.android.com/studio/terms

FROM --platform=linux/amd64 eclipse-temurin:17.0.17_10-jdk-jammy AS jdk

FROM --platform=linux/amd64 python:3.14.7-slim-bookworm

ENV JAVA_HOME=/opt/java/openjdk \
    ANDROID_HOME=/opt/android-sdk \
    ANDROID_SDK_ROOT=/opt/android-sdk \
    GRADLE_USER_HOME=/gradle-cache \
    VANIGURU_MODELS=/models \
    VANIGURU_OUT=/out \
    LANG=C.UTF-8 \
    PYTHONDONTWRITEBYTECODE=1
ENV PATH="${JAVA_HOME}/bin:${ANDROID_HOME}/cmdline-tools/latest/bin:${ANDROID_HOME}/platform-tools:${PATH}"

# The JDK, copied from the official Temurin image (the pattern its documentation describes).
COPY --from=jdk /opt/java/openjdk ${JAVA_HOME}

# curl: SDK downloads here, and tools/ncert/ncert_fetch.py calls it. unzip: SDK archives.
# perl: provides `shasum`, which scripts/fetch_sherpa.sh uses to verify the Sherpa-ONNX AAR.
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl unzip perl \
 && rm -rf /var/lib/apt/lists/*

ARG CMDLINE_TOOLS_BUILD=13114758
ARG CMDLINE_TOOLS_SHA256=7ec965280a073311c339e571cd5de778b9975026cfcbe79f2b1cdcb1e15317ee
ARG PLATFORM_TOOLS_VERSION=37.0.0
ARG PLATFORM_TOOLS_SHA256=198ae156ab285fa555987219af237b31102fefe8b9d2bc274708a8d4f2865a07

RUN mkdir -p "${ANDROID_HOME}/cmdline-tools" \
 && curl -fsSL -o /tmp/cmdline-tools.zip \
      "https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE_TOOLS_BUILD}_latest.zip" \
 && echo "${CMDLINE_TOOLS_SHA256}  /tmp/cmdline-tools.zip" | sha256sum -c - \
 && unzip -q /tmp/cmdline-tools.zip -d "${ANDROID_HOME}/cmdline-tools" \
 && mv "${ANDROID_HOME}/cmdline-tools/cmdline-tools" "${ANDROID_HOME}/cmdline-tools/latest" \
 && rm /tmp/cmdline-tools.zip \
 && curl -fsSL -o /tmp/platform-tools.zip \
      "https://dl.google.com/android/repository/platform-tools_r${PLATFORM_TOOLS_VERSION}-linux.zip" \
 && echo "${PLATFORM_TOOLS_SHA256}  /tmp/platform-tools.zip" | sha256sum -c - \
 && unzip -q /tmp/platform-tools.zip -d "${ANDROID_HOME}" \
 && rm /tmp/platform-tools.zip

# Accepts the Android SDK licences (see the note at the top), then installs exactly what the
# Gradle build needs. No emulator, system image or NDK: nothing here runs or compiles native code.
RUN yes | sdkmanager --licenses > /dev/null \
 && sdkmanager "platforms;android-35" "build-tools;35.0.0" \
 && sdkmanager --list_installed

WORKDIR /workspace

# The Python environment scripts/build_pack.sh expects (tools/.venv with the pinned requirements).
COPY tools/ncert/requirements.txt tools/ncert/requirements.txt
RUN python3 -m venv tools/.venv \
 && tools/.venv/bin/python -m pip install --no-cache-dir --disable-pip-version-check \
      -r tools/ncert/requirements.txt

# The project itself (.dockerignore keeps build outputs, models and local files out).
COPY . .
RUN chmod +x gradlew setup.sh scripts/*.sh docker/entrypoint.sh \
 && mkdir -p /out /models /gradle-cache

VOLUME ["/gradle-cache"]

ENTRYPOINT ["/workspace/docker/entrypoint.sh"]
CMD ["build"]
