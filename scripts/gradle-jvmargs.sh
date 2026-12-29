#!/usr/bin/env bash
# 按 GitHub runner 实际内存自动给 Gradle daemon 分配堆与 Metaspace。
# 16GB 公共 runner：堆约 7.2GB、Metaspace 约 0.96GB，沿用原先调优后的量级；
# 更大 runner 会自动放大，避免写死 3GB 之类的固定上限拖慢构建。
set -euo pipefail

TOTAL_MB=$(awk '/^MemTotal:/ { printf "%d", $2 / 1024 }' /proc/meminfo)
if [[ -z "${TOTAL_MB:-}" || "${TOTAL_MB}" -lt 4096 ]]; then
  TOTAL_MB=16384
fi

HEAP_MB=$(( TOTAL_MB * 45 / 100 ))
META_MB=$(( TOTAL_MB * 6 / 100 ))
if (( HEAP_MB < 2048 )); then HEAP_MB=2048; fi
if (( META_MB < 512 )); then META_MB=512; fi

JVMARGS="-Xmx${HEAP_MB}m -XX:MaxMetaspaceSize=${META_MB}m -XX:+UseParallelGC"
echo "Runner 内存 ${TOTAL_MB} MB -> Gradle JVM: ${JVMARGS}"

if [[ -n "${GITHUB_ENV:-}" ]]; then
  echo "GRADLE_JVMARGS=${JVMARGS}" >> "${GITHUB_ENV}"
fi
