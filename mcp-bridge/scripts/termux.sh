#!/data/data/com.termux/files/usr/bin/sh
# pokepoke bridge on the phone (Termux): install, build, start on 127.0.0.1:8787.
# Run from mcp-bridge/:  sh scripts/termux.sh   (extra arguments go to the bridge, e.g. --port 8790)
set -e
cd "$(dirname "$0")/.."
command -v node >/dev/null 2>&1 || pkg install -y nodejs
# Keep running with the screen off (Termux:API not needed; termux-wake-lock ships with Termux).
command -v termux-wake-lock >/dev/null 2>&1 && termux-wake-lock || true
if [ ! -d node_modules/@modelcontextprotocol ] || [ package.json -nt node_modules ]; then
  # Runtime deps only: the Cloudflare tooling (wrangler) is a dev dependency and isn't needed here.
  npm install --omit=dev --no-audit --no-fund
fi
npm run build --silent
exec node dist/src/cli.js --host 127.0.0.1 "$@"
