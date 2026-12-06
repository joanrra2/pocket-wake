#!/bin/sh
# Installs (or removes) the Pocket Wake agent as a launchd daemon on macOS (experimental).
#   sudo sh ./install-macos.sh ./pocketwake-agent     install or update
#   sudo sh ./install-macos.sh --uninstall            remove (keeps /etc/pocket-wake and the keychain item)
# The first run writes an example /etc/pocket-wake/agent.json (mode 600: it holds the
# agent's broker password until this script moves it into the System keychain) and stops
# so you can fill it in; run it again afterwards.
set -eu

BIN=/usr/local/bin/pocketwake-agent
CONF_DIR=/etc/pocket-wake
CONF=$CONF_DIR/agent.json
LABEL=io.github.joanrra2.pocketwake-agent
PLIST=/Library/LaunchDaemons/$LABEL.plist
LOG_DIR=/Library/Logs/PocketWake
HERE=$(dirname "$0")

[ "$(id -u)" -eq 0 ] || { echo "Run as root (sudo)." >&2; exit 1; }

if [ "${1:-}" = "--uninstall" ]; then
    launchctl bootout "system/$LABEL" 2>/dev/null || true
    rm -f "$PLIST" "$BIN"
    echo "Removed the agent; kept $CONF_DIR and its keychain item."
    echo "To delete the password too: sudo security delete-generic-password -s PocketWake.Agent -a broker-password /Library/Keychains/System.keychain"
    exit 0
fi

EXE=${1:-$HERE/pocketwake-agent}
[ -f "$EXE" ] || { echo "Can't find $EXE. Build it with: dotnet publish src/PocketWake.Agent -c Release -r osx-arm64 (or osx-x64)" >&2; exit 1; }
# A downloaded file is quarantined, and the agent isn't notarized: Gatekeeper would block it.
xattr -d com.apple.quarantine "$EXE" 2>/dev/null || true
chmod 755 "$EXE"

install -d -m 700 "$CONF_DIR"
if [ ! -f "$CONF" ]; then
    (umask 077 && "$EXE" --example > "$CONF")
    echo "Wrote an example config to $CONF."
    echo "Fill in the Mac's name (as on the board), the broker address and this agent's own login, then run this script again."
    exit 0
fi
chmod 600 "$CONF"

"$EXE" --check --config "$CONF"
install -d -m 755 /usr/local/bin "$LOG_DIR"
install -m 755 "$EXE" "$BIN"
install -m 644 -o root -g wheel "$HERE/$LABEL.plist" "$PLIST"

# Move the broker password into the System keychain, so the config file no longer holds it.
"$BIN" --protect --config "$CONF" || echo "Warning: the broker password stays in plain text in $CONF (mode 600)." >&2

launchctl bootout "system/$LABEL" 2>/dev/null || true
launchctl bootstrap system "$PLIST"
echo "Installed and started pocketwake-agent. Logs: tail -f $LOG_DIR/agent.log"
