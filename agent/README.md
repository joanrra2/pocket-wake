# Pocket Wake agent

An optional companion for a PC that Pocket Wake wakes. It's a small service that connects
to the same MQTT broker as the board and the app, so from the PC's card you can also:

- **Sleep** or **Shut down** the PC (each asks first).
- See whether the PC's **remote-desktop service** is running, and, with **on demand**
  turned on, keep that service **off until you open it** from the app. Fewer hours with
  the service listening means fewer chances for someone else to reach it.

RustDesk is the default. Any other remote-desktop app that runs as a Windows service or a
systemd unit works by giving the service name (see [Providers](#providers)).

It runs on **Windows 10/11** (as a Windows service) and **Linux** with systemd (x64 and
arm64, e.g. a Raspberry Pi). macOS isn't supported.

<p align="center">
  <img src="../docs/screenshots/agent-cards.png" width="260" alt="Three PC cards: GAMING-PC asleep (agent), MEDIA-PC with AnyDesk running, OFFICE-PC with RustDesk off until you open it">
  <img src="../docs/screenshots/agent-menu.png" width="260" alt="The PC's menu with Remote desktop…, Sleep…, Shut down… and Forget…">
</p>

## How it talks

The agent uses the PC's name **exactly as on the board** (case-sensitive), next to the
board's own topics:

| Topic | Direction | Payload |
|---|---|---|
| `<prefix>/pc/<name>/set` | app → agent | `sleep`, `shutdown`, `remote on`, `remote off` (QoS 1, not retained) |
| `<prefix>/pc/<name>/agent` | agent → app | `online` / `sleeping` / `shutting down` / `offline` (retained; `offline` is the last will) |
| `<prefix>/pc/<name>/remote` | agent → app | `running` / `stopped` / `missing` (retained): the remote-desktop service |

Wake-on-LAN still goes through the board: the agent can't wake its own PC.

With `onDemand`, tapping **Open in RustDesk** goes through the agent first:

<p align="center"><img src="../docs/media/agent-on-demand.svg" width="800" alt="Sequence: Open sends remote on through the broker to the agent; the agent starts RustDesk, waits readySeconds (15 s), reports running; the app opens the session; after idleMinutes with no session the agent stops RustDesk and reports stopped"></p>

## Security

- **Four fixed commands, nothing else.** The agent never runs a command, script or path it
  receives. Anything else on the topic is logged and ignored.
- **Retained commands are ignored**, so a command left on the broker can't sleep the PC
  every time the agent connects. It uses a clean session, so nothing queued while it was
  offline runs later either.
- **TLS only**, with the broker's certificate checked against the system's trusted
  certificate authorities.
- **Its own broker login**, limited by access rules to its three topics (see
  [Broker rules](#broker-rules)).
- **Its password is encrypted at rest**: on Windows with DPAPI for the service's account
  (LocalSystem), on Linux with `systemd-creds` (tied to the TPM, or the host's key). A copy
  of the config file, a backup or the disk read from another PC is useless. The config is
  also readable only by SYSTEM and Administrators (Windows) or root (Linux, mode 600). See
  [The broker password](#the-broker-password).
- **`allowSleep` / `allowShutdown`** turn either command off for PCs that must stay up.
- It needs to run as LocalSystem / root: that's what sleeping, shutting down and starting
  or stopping another service require.

## Install

### 1. Create a broker login for the agent

In EMQX: **Access Control → Authentication → + Add** a login just for this PC, e.g.
`office-pc-agent`, with a long random password. Then add its [rules](#broker-rules).

### 2. Get the agent

Build it with the [.NET 10 SDK](https://dotnet.microsoft.com/download) (it publishes a
single self-contained file, about 40 MB; the PC doesn't need .NET installed):

```sh
cd agent
dotnet publish src/PocketWake.Agent -c Release -r win-x64     -o publish/win-x64
dotnet publish src/PocketWake.Agent -c Release -r linux-x64   -o publish/linux-x64
dotnet publish src/PocketWake.Agent -c Release -r linux-arm64 -o publish/linux-arm64
```

### 3a. Windows

In an **administrator** PowerShell:

```powershell
.\install\install-windows.ps1 -Exe .\publish\win-x64\pocketwake-agent.exe
```

The first run writes an example `C:\ProgramData\PocketWake\agent.json` and stops. Fill it
in (see [Config](#config)), then run the same command again: it checks the config,
installs the **PocketWakeAgent** service (automatic start, restarted if it fails) and
starts it. When the service starts, it encrypts the password in the file (see
[The broker password](#the-broker-password)). Run the script again after building a new
version to update.

Remove it with `.\install\install-windows.ps1 -Uninstall` (add `-RemoveConfig` to delete
the config too).

### 3b. Linux (systemd)

```sh
sudo sh install/install-linux.sh publish/linux-x64/pocketwake-agent
```

Same flow: the first run writes `/etc/pocket-wake/agent.json` (mode 600) and stops; fill
it in and run it again to install and start `pocketwake-agent.service`. The installer then
moves the password into an encrypted systemd credential (systemd 250 or later; on older
systems it stays in the config, mode 600).
`journalctl -u pocketwake-agent -f` shows its log. Remove it with
`sudo sh install/install-linux.sh --uninstall`.

Sleep on Linux uses `systemctl suspend`; check that suspending works on that PC first.

### 4. Check it in the app

Within a few seconds the PC's card shows **Agent online**, and its menu gets **Sleep…**
and **Shut down…**. Give the card a remote desktop (*⋮ → Add remote desktop…*) to see the
service's state there too. What each card line means is in
[the setup guide](../docs/SETUP.md#72-what-the-card-shows).

## Config

`pocketwake-agent --example` prints this:

```json
{
  "name": "OFFICE-PC",
  "prefix": "sinkhole",
  "broker": {
    "host": "xxxxxxxx.ala.eu-central-1.emqxsl.com",
    "port": 8883,
    "username": "office-pc-agent",
    "password": "change me"
  },
  "remote": {
    "provider": "rustdesk",
    "service": "",
    "sessionMatch": "",
    "onDemand": false,
    "idleMinutes": 30
  },
  "allowSleep": true,
  "allowShutdown": true
}
```

| Field | Meaning |
|---|---|
| `name` | The PC's name on the board, same case. |
| `prefix` | The board's topic prefix. |
| `broker.host` | The broker's host name only (no `mqtts://`, no port). |
| `broker.port` | MQTT over TLS; 8883 on EMQX. |
| `broker.username`, `broker.password` | The agent's own login. |
| `remote.provider` | `rustdesk` (default), or any name for another app (shown in the log). |
| `remote.service` | The Windows service or systemd unit to report and start/stop. Empty with `rustdesk`: `RustDesk` on Windows, `rustdesk` on Linux. |
| `remote.sessionMatch` | How to tell a session is open: words that must all appear as whole arguments of one running process. Empty with `rustdesk`: `rustdesk --cm` (RustDesk's connection window). `none`: can't tell. |
| `remote.onDemand` | `true`: stop the service when the agent starts (unless a session is open), start it on `remote on` from the app, stop it again after `idleMinutes` without a session. |
| `remote.idleMinutes` | 1–1440. Only used with `onDemand`. |
| `remote.readySeconds` | 0–120, optional: after starting the service, how long to wait before telling the app it runs (the app opens the session then). Default 15 for RustDesk, which needs that long to come online; 0 for others. The app waits up to 40 s, so keep it under about 30. |
| `allowSleep`, `allowShutdown` | `false` refuses that command. |

The file accepts `//` comments (the Windows service rewrites the file once to encrypt the
password, which drops them). `pocketwake-agent --check --config <file>` validates it
without connecting and says where the password is.

With `onDemand` and `sessionMatch` set to `none`, the agent never stops the service on a
timer (it can't know whether someone is connected): it stops only on `remote off` or when
the agent restarts with no session open.

### The broker password

You always type it in plain text in `broker.password`; the agent takes it from there:

- **Windows**: when the service starts, it encrypts the password with DPAPI for its own
  account (LocalSystem) and rewrites the file with `"password": ""` and
  `"passwordProtected": "dpapi:…"`. Only that account on that PC can decrypt it.
  To change the password, put the new one back in `broker.password`, delete the
  `passwordProtected` line and restart the service (`Restart-Service PocketWakeAgent`).
  Copied to another PC, the value can't be decrypted: the agent says so in the Event Log.
- **Linux**: the installer runs `pocketwake-agent --protect`, which encrypts the password
  with `systemd-creds` into `/etc/pocket-wake/broker-password.cred`, removes it from the
  config, and adds `LoadCredentialEncrypted=` to the service. systemd decrypts it for the
  service only. To change it, put the new one in `broker.password` and run the installer
  again.

Anyone who is Administrator / root on that PC can still get the password (the service
has to log in with it); that's why the agent's login may only touch its own three topics.

### Providers

**RustDesk** (default) needs nothing else. For on demand, keep RustDesk installed as a
service (the installer's default) so the agent can start and stop it. In the app, the PC's
card uses `rustdesk://<ID>` to open the session.

**Another app**: set `provider` to its name, `service` to its service or unit name, and,
for on demand with an idle timeout, `sessionMatch` to something that's running only while
a session is open (or `none`). For example AnyDesk on Windows:

```json
"remote": { "provider": "anydesk", "service": "AnyDesk", "sessionMatch": "none", "onDemand": true }
```

In the app, *⋮ → Add remote desktop… → Other app* takes the app's name and its link with
`{id}` where the ID goes (`anydesk:{id}` for AnyDesk):

<p align="center"><img src="../docs/screenshots/remote-dialog.png" width="300" alt="The Remote desktop dialog with Other app picked: app name AnyDesk, link anydesk:{id}"></p>

Find a service's name with `Get-Service *desk*` (Windows) or
`systemctl list-units --type=service | grep -i desk` (Linux). To find a `sessionMatch`,
compare the process list with and without a session open
(`Get-CimInstance Win32_Process | select CommandLine`, or `ps -eo args`).

## Broker rules

Under **Access Control → Client Authorization → Username**, with permission **Allow**
(`sinkhole` is the default prefix; `OFFICE-PC` is the PC's name):

| Username | Action | Topic |
|---|---|---|
| `office-pc-agent` | Subscribe | `sinkhole/pc/OFFICE-PC/set` |
| `office-pc-agent` | Publish | `sinkhole/pc/OFFICE-PC/agent` |
| `office-pc-agent` | Publish | `sinkhole/pc/OFFICE-PC/remote` |
| `pocket-phone` | Publish | `sinkhole/pc/+/set` |
| `pocket-phone` | Subscribe | `sinkhole/pc/+/agent` |
| `pocket-phone` | Subscribe | `sinkhole/pc/+/remote` |

With the catch-all **Deny** on `#` from the [setup guide](../docs/SETUP.md#2-create-the-mqtt-broker),
the agent's login can't touch anything else, and a stolen agent password can't wake, sleep
or watch other PCs.

## Develop

```sh
dotnet build src/PocketWake.Agent
dotnet test test/PocketWake.Agent.Tests
dotnet run --project src/PocketWake.Agent -- --config ./agent.json   # in a console; Ctrl+C stops it
```

`agent.json` in this folder is ignored by git.
