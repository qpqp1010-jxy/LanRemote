#!/bin/sh
# ---------------------------------------------------------------------------
# 自举 gradlew —— 本仓库没有官方 gradle-wrapper.jar，这里用等价的最小启动器：
#   1. 固定 Gradle 7.6.4；
#   2. 首次运行下载官方发行包，做 SHA-256 校验（可选），解压到
#      $GRADLE_USER_HOME/wrapper/lanremote/（默认 ~/.gradle），
#      该目录在 GitHub Actions 的 setup-java `cache: gradle` 缓存范围内；
#   3. 之后复用，参数原样转发给 gradle。
#
# GitHub 默认 Android CI 模板执行 `chmod +x gradlew && ./gradlew build`，
# 有了本文件即可直接跑通；想换成官方 wrapper，请本机装好 Gradle 7.6.4 后执行：
#     gradle wrapper --gradle-version 7.6.4
# 官方生成的 gradlew / gradlew.bat / gradle-wrapper.jar 会覆盖本文件。
#
# 国内加速：
#     export GRADLE_DIST_URL=https://mirrors.cloud.tencent.com/gradle/gradle-7.6.4-bin.zip
# ---------------------------------------------------------------------------
set -e

GRADLE_VERSION="7.6.4"
DIST_ZIP="gradle-${GRADLE_VERSION}-bin.zip"
DIST_URL="${GRADLE_DIST_URL:-https://services.gradle.org/distributions/${DIST_ZIP}}"
GRADLE_USER_DIR="${GRADLE_USER_HOME:-${HOME}/.gradle}"
CACHE_DIR="${GRADLE_USER_DIR}/wrapper/lanremote"
GRADLE_HOME="${CACHE_DIR}/gradle-${GRADLE_VERSION}"

if [ -x "${GRADLE_HOME}/bin/gradle" ]; then
    exec "${GRADLE_HOME}/bin/gradle" "$@"
fi

mkdir -p "${CACHE_DIR}"

if [ ! -f "${CACHE_DIR}/${DIST_ZIP}" ]; then
    echo "gradlew: 下载 Gradle ${GRADLE_VERSION} ..." >&2
    TMP_ZIP="${CACHE_DIR}/${DIST_ZIP}.part"
    if command -v curl >/dev/null 2>&1; then
        curl -fsSL --retry 2 --connect-timeout 30 -o "${TMP_ZIP}" "${DIST_URL}"
    elif command -v wget >/dev/null 2>&1; then
        wget -q -O "${TMP_ZIP}" "${DIST_URL}"
    else
        echo "gradlew: 需要 curl 或 wget 才能首次下载 Gradle" >&2
        exit 1
    fi
    mv "${TMP_ZIP}" "${CACHE_DIR}/${DIST_ZIP}"
fi

# 尽力校验官方 .sha256（镜像不支持时跳过，不阻断构建）
if command -v sha256sum >/dev/null 2>&1; then
    if curl -fsSL --connect-timeout 20 -o "${CACHE_DIR}/${DIST_ZIP}.sha256" "${DIST_URL}.sha256" 2>/dev/null; then
        EXPECTED="$(tr -d ' \r\n' < "${CACHE_DIR}/${DIST_ZIP}.sha256")"
        ACTUAL="$(sha256sum "${CACHE_DIR}/${DIST_ZIP}" | cut -d' ' -f1)"
        if [ -n "${EXPECTED}" ] && [ "${EXPECTED}" != "${ACTUAL}" ]; then
            echo "gradlew: SHA-256 校验失败，删除损坏的下载文件" >&2
            rm -f "${CACHE_DIR}/${DIST_ZIP}"
            exit 1
        fi
    fi
fi

echo "gradlew: 解压 Gradle ${GRADLE_VERSION} ..." >&2
TMP_DIR="${CACHE_DIR}/extract-$$"
rm -rf "${TMP_DIR}"
mkdir -p "${TMP_DIR}"
if command -v unzip >/dev/null 2>&1; then
    if ! unzip -q -o "${CACHE_DIR}/${DIST_ZIP}" -d "${TMP_DIR}"; then
        rm -rf "${TMP_DIR}"
        rm -f "${CACHE_DIR}/${DIST_ZIP}"
        echo "gradlew: 解压失败，已删除损坏的发行包，请重试" >&2
        exit 1
    fi
else
    if ! (cd "${TMP_DIR}" && jar xf "${CACHE_DIR}/${DIST_ZIP}"); then
        rm -rf "${TMP_DIR}"
        rm -f "${CACHE_DIR}/${DIST_ZIP}"
        echo "gradlew: 解压失败，已删除损坏的发行包，请重试" >&2
        exit 1
    fi
fi
rm -rf "${GRADLE_HOME}"
mv "${TMP_DIR}/gradle-${GRADLE_VERSION}" "${GRADLE_HOME}"
rm -rf "${TMP_DIR}"

exec "${GRADLE_HOME}/bin/gradle" "$@"
