#!/bin/sh
# 中継サーバーをワンクリックで立てる（Linux サーバー用）
#   curl などでこのリポジトリを置いたあと:  sh tools/relay/setup.sh [ポート]
# Docker があれば Docker で、なければ systemd のサービスとして動かす。
set -e
PORT="${1:-7777}"
DIR="$(cd "$(dirname "$0")/.." && pwd)"
if command -v docker >/dev/null 2>&1; then
  docker build -t mgba-relay -f "$DIR/relay/Dockerfile" "$DIR"
  docker rm -f mgba-relay >/dev/null 2>&1 || true
  docker run -d --name mgba-relay --restart unless-stopped -p "$PORT:$PORT/tcp" -p "$PORT:$PORT/udp" mgba-relay "$PORT"
  echo "Docker で中継サーバーを起動しました（ポート $PORT）"
elif command -v systemctl >/dev/null 2>&1 && command -v python3 >/dev/null 2>&1; then
  install -m 755 "$DIR/relay_server.py" /usr/local/bin/mgba-relay.py
  cat > /etc/systemd/system/mgba-relay.service <<UNIT
[Unit]
Description=mGBA for Android relay server
After=network-online.target

[Service]
ExecStart=/usr/bin/env python3 /usr/local/bin/mgba-relay.py $PORT
Restart=always
DynamicUser=yes

[Install]
WantedBy=multi-user.target
UNIT
  systemctl daemon-reload
  systemctl enable --now mgba-relay
  echo "systemd で中継サーバーを起動しました（ポート $PORT）"
else
  echo "Docker か、python3 と systemd が必要です" >&2
  exit 1
fi
echo "ファイアウォール・ルーターで TCP と UDP の $PORT 番を開けてください"
