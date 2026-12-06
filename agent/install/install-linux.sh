#!/bin/sh
# Installs (or removes) the Pocket Wake agent as a systemd service.
#   sudo ./install-linux.sh ./pocketwake-agent     install or update
#   sudo ./install-linux.sh --uninstall            remove (keeps /etc/pocket-wake)
# The first run writes an example /etc/pocket-wake/agent.json (mode 600: it holds the
# agent's broker password) and stops so you can fill it in; run it again afterwards.
set -eu

BIN=/usr/local/bin/pocketwake-agent
CONF_DIR=/etc/pocket-wake
CONF=$CONF_DIR/agent.json
UNIT=/etc/systemd/system/pocketwake-agent.service
DROPIN=/etc/systemd/system/pocketwake-agent.service.d
CRED=$CONF_DIR/broker-password.cred
HERE=$(dirname "$0")

[ "$(id -u)" -eq 0 ] || { echo "Run as root (sudo)." >&2; exit 1; }

if [ "${1:-}" = "--uninstall" ]; then
    systemctl disable --now pocketwake-agent 2>/dev/null || true
    rm -rf "$UNIT" "$DROPIN" "$BIN"
    systemctl daemon-reload
    echo "Removed the agent; kept $CONF_DIR."
    exit 0
fi

EXE=${1:-$HERE/pocketwake-agent}
[ -f "$EXE" ] || { echo "Can't find $EXE. Build it with: dotnet publish src/PocketWake.Agent -c Release -r linux-x64 (or linux-arm64)" >&2; exit 1; }

install -d -m 700 "$CONF_DIR"
if [ ! -f "$CONF" ]; then
    (umask 077 && "$EXE" --example > "$CONF")
    echo "Wrote an example config to $CONF."
    echo "Fill in the PC's name (as on the board), the broker address and this agent's own login, then run this script again."
    exit 0
fi
chmod 600 "$CONF"

"$EXE" --check --config "$CONF"
install -m 755 "$EXE" "$BIN"
install -m 644 "$HERE/pocketwake-agent.service" "$UNIT"

# Encrypt the broker password with systemd-creds (systemd 250+; TPM or host key) so the config
# file no longer holds it. Older systems keep it in the config (mode 600).
"$BIN" --protect --config "$CONF" || echo "Warning: the broker password stays in plain text in $CONF (needs systemd 250 or later)." >&2
if [ -f "$CRED" ]; then
    install -d -m 755 "$DROPIN"
    printf '[Service]\nLoadCredentialEncrypted=broker-password:%s\n' "$CRED" > "$DROPIN/credential.conf"
fi
systemctl daemon-reload
systemctl enable pocketwake-agent
systemctl restart pocketwake-agent
echo "Installed and started pocketwake-agent. Logs: journalctl -u pocketwake-agent -f"
