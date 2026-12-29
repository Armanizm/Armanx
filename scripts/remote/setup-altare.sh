#!/usr/bin/env bash
# Nova remote server setup for a free Altare sandbox (Ubuntu 24.04).
# Installs OpenCode, writes a lean opencode.json (armanx-main + armanx-fast, keys only as {env:…}),
# and runs `opencode serve` on 127.0.0.1:4096 behind a password, as a systemd service when systemd
# is available, otherwise as a restart loop. The server is NEVER opened without auth: the script
# refuses to start it with an empty password. Expose it with an Altare Tunnel (public HTTPS):
#   altr tunnel 4096        # prints https://….go.altare.global
# Then paste that https URL and the password printed at the end into Nova → Settings → «سرور راه دور».
set -euo pipefail

PORT="${NOVA_REMOTE_PORT:-4096}"
WORKDIR="${NOVA_REMOTE_HOME:-$HOME/nova-remote}"
CONFIG_DIR="$HOME/.config/opencode"
ENV_FILE="$WORKDIR/nova-remote.env"

mkdir -p "$WORKDIR" "$CONFIG_DIR" "$HOME/projects" "$WORKDIR/projects"

# --- password: reuse the saved one, or generate a strong one; stored only in a 600 file ---
if [ -f "$ENV_FILE" ]; then
  # shellcheck disable=SC1090
  . "$ENV_FILE"
fi
if [ -z "${OPENCODE_SERVER_PASSWORD:-}" ]; then
  OPENCODE_SERVER_PASSWORD="$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"
fi
if [ -z "$OPENCODE_SERVER_PASSWORD" ]; then
  echo "Refusing to start OpenCode without a password." >&2
  exit 1
fi
umask 077
{
  echo "OPENCODE_SERVER_PASSWORD=$OPENCODE_SERVER_PASSWORD"
  echo "OPENCODE_PASSWORD=$OPENCODE_SERVER_PASSWORD"
  # Optional provider keys: fill in by hand if you want them on the server.
  # They stay in this 600 file and reach opencode.json only as {env:…} references.
  for k in GEMINI_API_KEY GROQ_API_KEY ZAI_API_KEY NVIDIA_NIM_API_KEY COHERE_API_KEY \
           SAMBANOVA_API_KEY KILO_API_KEY REQUESTY_API_KEY FREEMODEL_API_KEY OPENROUTER_API_KEY; do
    echo "# $k="
  done
} > "$ENV_FILE"
chmod 600 "$ENV_FILE"

# --- install OpenCode (official installer) ---
if ! command -v opencode >/dev/null 2>&1; then
  curl -fsSL https://opencode.ai/install | bash
  export PATH="$HOME/.opencode/bin:$PATH"
fi
OPENCODE_BIN="$(command -v opencode || echo "$HOME/.opencode/bin/opencode")"
"$OPENCODE_BIN" --version

# --- lean config: same agents as the phone (armanx-main, armanx-fast), low-token caps, ask first ---
cat > "$CONFIG_DIR/opencode.json" <<'JSON'
{
  "$schema": "https://opencode.ai/config.json",
  "autoupdate": false,
  "permission": { "bash": "ask", "edit": "ask", "webfetch": "ask", "external_directory": "ask", "question": "deny" },
  "tool_output": { "max_bytes": 8192, "max_lines": 400 },
  "compaction": { "keep": { "tokens": 5000 }, "background": false },
  "small_model": "opencode/deepseek-v4.1-flash-free",
  "agent": {
    "armanx-fast": {
      "description": "Nova fast chat: short prompt, web only, for plain conversation",
      "mode": "primary",
      "temperature": 0.7,
      "prompt": "تو نوا هستی، جغد هوشمند، دستیار شخصی کاربر. فارسی و صمیمی جواب بده، مگر کاربر زبان دیگری بخواهد. این حالت «پاسخ سریع» است: برای گفت‌وگو، سؤال، نظر و مقایسه. کوتاه و مستقیم جواب بده. وب فقط برای اطلاعات روز یا چیزی که واقعاً نامطمئنی. ابزار فایل و ترمینال در این حالت خاموش است؛ اگر کار واقعی خواسته شد در یک جمله بگو با حالت کامل انجام می‌شود. اگر در پیام بلوک حافظه بود از آن استفاده کن ولی نقلش نکن.",
      "tools": { "bash": false, "edit": false, "write": false, "read": false, "grep": false, "glob": false, "list": false, "task": false, "todowrite": false, "todoread": false, "lsp": false, "codesearch": false, "skill": false }
    },
    "armanx-main": {
      "description": "Nova main chat: full work tools, lean schema set",
      "mode": "primary",
      "hidden": true,
      "tools": { "task": false, "todowrite": false, "todoread": false, "lsp": false, "codesearch": false, "skill": false }
    }
  },
  "provider": {
    "gemini-free": { "options": { "apiKey": "{env:GEMINI_API_KEY}" } },
    "groq-free": { "options": { "apiKey": "{env:GROQ_API_KEY}" } },
    "zai-free": { "options": { "apiKey": "{env:ZAI_API_KEY}" } },
    "nvidia-free": { "options": { "apiKey": "{env:NVIDIA_NIM_API_KEY}" } },
    "cohere-free": { "options": { "apiKey": "{env:COHERE_API_KEY}" } },
    "sambanova-free": { "options": { "apiKey": "{env:SAMBANOVA_API_KEY}" } },
    "kilo-free": { "options": { "apiKey": "{env:KILO_API_KEY}" } },
    "requesty-free": { "options": { "apiKey": "{env:REQUESTY_API_KEY}" } },
    "freemodel-free": { "options": { "apiKey": "{env:FREEMODEL_API_KEY}" } },
    "openrouter": { "options": { "apiKey": "{env:OPENROUTER_API_KEY}" } }
  }
}
JSON

# --- run it: systemd when available, else a restart loop in the background ---
RUNNER="$WORKDIR/run-opencode.sh"
cat > "$RUNNER" <<EOF
#!/usr/bin/env bash
set -a
. "$ENV_FILE"
set +a
cd "$WORKDIR/projects"
exec "$OPENCODE_BIN" serve --hostname 127.0.0.1 --port $PORT
EOF
chmod 700 "$RUNNER"

if command -v systemctl >/dev/null 2>&1 && systemctl --user show-environment >/dev/null 2>&1; then
  mkdir -p "$HOME/.config/systemd/user"
  cat > "$HOME/.config/systemd/user/nova-opencode.service" <<EOF
[Unit]
Description=Nova remote OpenCode server
After=network.target

[Service]
ExecStart=$RUNNER
Restart=always
RestartSec=3

[Install]
WantedBy=default.target
EOF
  systemctl --user daemon-reload
  systemctl --user enable --now nova-opencode.service
  echo "Started as systemd user service: nova-opencode"
else
  nohup bash -c "while true; do \"$RUNNER\"; sleep 3; done" > "$WORKDIR/opencode.log" 2>&1 &
  echo "Started with a restart loop (log: $WORKDIR/opencode.log)"
fi

sleep 2
if curl -fsS -u "opencode:$OPENCODE_SERVER_PASSWORD" "http://127.0.0.1:$PORT/global/health" >/dev/null 2>&1 \
   || curl -fsS -u "opencode:$OPENCODE_SERVER_PASSWORD" "http://127.0.0.1:$PORT/api/info" >/dev/null 2>&1; then
  echo "OpenCode answers on 127.0.0.1:$PORT with password auth."
else
  echo "OpenCode did not answer yet; check the log / service status." >&2
fi

cat <<EOF

Next steps:
1. Expose it with an Altare Tunnel (public HTTPS, no public IP needed):
     altr tunnel $PORT
   It prints an https://….go.altare.global address.
2. In Nova: Settings -> «مدل آنلاین و کلید API» -> «سرور راه دور»:
   paste that https address and this password, tap «آزمایش اتصال», then turn it on.
   Password: $OPENCODE_SERVER_PASSWORD
Keep the password private: anyone with the address and password can run commands on this box.
EOF
