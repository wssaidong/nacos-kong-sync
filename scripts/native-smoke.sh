#!/usr/bin/env bash
# issue 32 native 冒烟:CLI 动词 + MCP stdio 在目标二进制上过一遍。
# 用法: scripts/native-smoke.sh <启动命令...>
#   CI native: scripts/native-smoke.sh ./target/nacos-kong-sync-cli
#   本地 JVM:  scripts/native-smoke.sh java -cp <classpath> io.github.wssaidong.nacossync.cli.NksCliMain
set -euo pipefail

if [ "$#" -lt 1 ]; then
  echo "usage: $0 <launch-cmd...>" >&2
  exit 2
fi
LAUNCH=("$@")

TMP="$(mktemp -d)"
MOCK_PID=""
cleanup() {
  [ -n "$MOCK_PID" ] && kill "$MOCK_PID" 2>/dev/null || true
  rm -rf "$TMP"
}
trap cleanup EXIT

PORT="$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1]); s.close()')"

cat > "$TMP/mock.py" <<'PY'
import json
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

DATA = {
    "/api/v1/kong-clusters": {
        "success": True,
        "code": 0,
        "message": None,
        "data": [
            {"name": "smoke-kong", "base_url": "http://kong:8001", "enabled": True}
        ],
    },
    "/api/v1/subscriptions": {
        "success": True,
        "code": 0,
        "message": None,
        "data": [
            {
                "name": "smoke-sub",
                "kong_cluster": "smoke-kong",
                "registry": "smoke-registry",
                "services": ["demo.a", "demo.b"],
                "enabled": True,
            }
        ],
    },
}


class Handler(BaseHTTPRequestHandler):
    def _send(self, payload, status=200):
        body = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        path = self.path.split("?")[0]
        if path in DATA:
            self._send(DATA[path])
        elif path.startswith("/api/v1/registries/") and path.endswith("/notify"):
            self._send({"success": True, "code": 0, "message": None, "data": None})
        else:
            self._send(
                {"success": False, "code": 404, "message": "not found", "data": None},
                404,
            )

    do_POST = do_GET

    def log_message(self, *args):
        pass


HTTPServer(("127.0.0.1", int(sys.argv[1])), Handler).serve_forever()
PY

python3 "$TMP/mock.py" "$PORT" &
MOCK_PID=$!

for _ in $(seq 1 50); do
  if curl -sf "http://127.0.0.1:$PORT/api/v1/kong-clusters" > /dev/null 2>&1; then
    break
  fi
  sleep 0.2
done
curl -sf "http://127.0.0.1:$PORT/api/v1/kong-clusters" > /dev/null || {
  echo "smoke: mock server not up" >&2
  exit 1
}

echo "== --help"
HELP_OUT="$("${LAUNCH[@]}" --help)"
grep -q "subscription" <<< "$HELP_OUT"
grep -q "registry" <<< "$HELP_OUT"
grep -q "cluster" <<< "$HELP_OUT"

echo "== 未知动词应非零退出"
if "${LAUNCH[@]}" nope > /dev/null 2>&1; then
  echo "smoke: unknown verb should exit non-zero" >&2
  exit 1
fi

echo "== cluster list(Jackson Envelope 反序列化 + pretty 输出)"
CLUSTER_OUT="$("${LAUNCH[@]}" --server "http://127.0.0.1:$PORT" --api-key smoke cluster list)"
grep -q "smoke-kong" <<< "$CLUSTER_OUT"

echo "== subscription list"
SUB_OUT="$("${LAUNCH[@]}" --server "http://127.0.0.1:$PORT" --api-key smoke subscription list)"
grep -q "demo.a" <<< "$SUB_OUT"

echo "== registry notify(POST + data:null -> ok)"
NOTIFY_OUT="$("${LAUNCH[@]}" --server "http://127.0.0.1:$PORT" --api-key smoke registry notify smoke-registry --services demo.a,demo.b)"
grep -q "^ok$" <<< "$NOTIFY_OUT"

echo "== MCP stdio: initialize / tools/list / tools/call"
# 尾部 sleep:避免 EOF 与最后一个请求的处理竞态(EOF 即触发 server 关闭)。
# watchdog:挂死时强杀,保证冒烟可退出(macos 无 timeout 命令)。
dump_mcp_diag() {
  echo "--- stderr(head 60 + tail 80):" >&2
  head -60 "$TMP/mcp.err" >&2
  echo "...(略)..." >&2
  tail -80 "$TMP/mcp.err" >&2
  echo "--- stdout(逐行 repr):" >&2
  python3 - "$TMP/mcp.out" >&2 <<'PY'
import sys

for i, l in enumerate(open(sys.argv[1]).read().splitlines()):
    print(i, repr(l[:400]))
PY
}

( printf '%s\n' \
    '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"smoke","version":"0"}}}' \
    '{"jsonrpc":"2.0","method":"notifications/initialized"}' \
    '{"jsonrpc":"2.0","id":2,"method":"tools/list"}' \
    '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"registry_notify","arguments":{"name":"smoke-registry","services":["demo.a"]}}}'
  sleep 5
) | "${LAUNCH[@]}" --mcp --server "http://127.0.0.1:$PORT" --api-key smoke \
  > "$TMP/mcp.out" 2> "$TMP/mcp.err" &
MCP_PID=$!
( sleep 45 && kill -9 "$MCP_PID" 2> /dev/null ) &
WATCHDOG=$!
set +e
wait "$MCP_PID"
MCP_RC=$?
set -e
kill "$WATCHDOG" 2> /dev/null
wait "$WATCHDOG" 2> /dev/null || true
if [ "$MCP_RC" -ne 0 ]; then
  echo "smoke: mcp 进程退出码 $MCP_RC" >&2
  dump_mcp_diag
  exit 1
fi

MCP_OK=1
python3 - "$TMP/mcp.out" <<'PY' || MCP_OK=0
import json
import sys

lines = [l for l in open(sys.argv[1]) if l.strip()]
if not lines:
    sys.exit("smoke: mcp stdout is empty")
by_id = {}
for line in lines:
    msg = json.loads(line)
    if msg.get("id") is not None:
        by_id[msg["id"]] = msg

r1 = by_id[1]
assert r1["result"]["serverInfo"]["name"] == "nacos-kong-sync", r1

tools = {t["name"] for t in by_id[2]["result"]["tools"]}
assert {"subscription_list", "registry_notify", "kong_cluster_list"} <= tools, tools

r3 = by_id[3]
assert "error" not in r3, r3
assert not r3["result"].get("isError", False), r3
print("mcp ok")
PY
if [ "$MCP_OK" -eq 0 ]; then
  echo "--- mcp 断言失败:" >&2
  dump_mcp_diag
  exit 1
fi

echo "smoke ok"
