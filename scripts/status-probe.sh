#!/usr/bin/env bash
# probe.sh — 每 30 分钟探测一次站群四个入口，把结果写进 SQLite。
set -uo pipefail

DB_DIR=/opt/aiverse-status
DB="$DB_DIR/status.db"
UA="AiVerse-Status-Probe/1.0 (+https://www.aivapp.cn/status)"
REFERER="https://www.aivapp.cn/"

mkdir -p "$DB_DIR"

if [ ! -f "$DB" ]; then
  sqlite3 "$DB" "CREATE TABLE checks(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, monitor TEXT NOT NULL DEFAULT 'm-www', ok INTEGER NOT NULL, code INTEGER NOT NULL, ms INTEGER NOT NULL, err TEXT);"
  sqlite3 "$DB" "CREATE INDEX idx_checks_ts ON checks(ts);"
  sqlite3 "$DB" "CREATE INDEX idx_checks_mon ON checks(monitor, ts);"
fi

# 旧库补 monitor 列（默认归到官网）
HAS_MON=$(sqlite3 "$DB" "PRAGMA table_info(checks);" | awk -F'|' '$2=="monitor"{print 1}')
if [ -z "${HAS_MON:-}" ]; then
  sqlite3 "$DB" "ALTER TABLE checks ADD COLUMN monitor TEXT NOT NULL DEFAULT 'm-www';" 2>/dev/null || true
fi
sqlite3 "$DB" "CREATE INDEX IF NOT EXISTS idx_checks_mon ON checks(monitor, ts);" 2>/dev/null || true

NOW=$(date +%s)

# 探测：跟随跳转，最多 15 秒；ok 规则按入口区分（下载站/代理的 4xx 属正常防护响应）
probe() {
  local monitor="$1" url="$2" lo="$3" hi="$4"
  local OUT CODE SEC MS ERR
  OUT=$(curl -sS -o /dev/null -L --max-time 15 \
        -A "$UA" -H "Referer: $REFERER" -H "Cache-Control: no-cache" \
        -w '%{http_code} %{time_total}' "$url" 2>/tmp/probe.err || true)
  CODE=$(echo "$OUT" | awk '{print $1}')
  SEC=$(echo "$OUT" | awk '{print $2}')
  ERR=$(head -c 200 /tmp/probe.err 2>/dev/null | tr '\n' ' ' | sed "s/'/\"/g")
  CODE=${CODE:-0}
  MS=$(awk -v s="${SEC:-0}" 'BEGIN{printf "%d", s*1000}')
  [ "$MS" -le 0 ] && MS=15000

  local OK=0
  if [ "$CODE" -ge "$lo" ] && [ "$CODE" -lt "$hi" ]; then OK=1; fi
  sqlite3 "$DB" "INSERT INTO checks(ts,monitor,ok,code,ms,err) VALUES($NOW,'$monitor',$OK,$CODE,$MS,'$ERR');"
}

# 官网（www）: 2xx / 3xx
probe m-www "https://www.aivapp.cn/" 200 400
# 接口（api）: /releases 返回版本 JSON
probe m-api "https://api.aivapp.cn/releases" 200 400
# 下载站（dl）: 带本站 Referer 的目录请求，401/403 也说明服务在线
probe m-dl "https://dl.aivapp.cn/1.0/" 200 500
# GitHub 代理（gh）: 根路径按设计返回 404，4xx 即说明代理在线
probe m-gh "https://v6.gh-proxy.org/" 200 500

# 只保留 30 天，避免库无限增长
sqlite3 "$DB" "DELETE FROM checks WHERE ts < $NOW - 30*86400;" 2>/dev/null || true
