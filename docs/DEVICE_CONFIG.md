# Device configuration

Device addresses are not stored in git. Scripts, Gradle and the apps read them
from your own machine.

Set either environment variables or entries in `local.properties` (gitignored):

| Purpose | Environment variable | `local.properties` key |
| --- | --- | --- |
| Host phone IP (no port) | `REMONI_HOST_IP` | `fleet.hostIp` |
| Viewer phone IP (no port) | `REMONI_VIEWER_IP` | `fleet.viewerIp` |
| Emulator Tailscale IP (optional) | `REMONI_EMULATOR_IP` | `fleet.emulatorIp` |
| Workstation (LLM/ASR router) IP (optional) | `REMONI_WORKSTATION_IP` | `fleet.workstationIp` |
| Extra cleartext peers, comma separated (optional) | `REMONI_CLEARTEXT_HOSTS` | `fleet.cleartextHosts` |
| Digest email recipient | `REMONI_EMAIL_TO` | (environment only) |

The environment wins over `local.properties`. Gradle also accepts each key as a
`-P` property. ADB serials are built as `<ip>:5555`.

Example `local.properties` lines:

```
fleet.hostIp=<HOST_TAILSCALE_IP>
fleet.viewerIp=<VIEWER_TAILSCALE_IP>
fleet.workstationIp=<WORKSTATION_TAILSCALE_IP>
```

Every value is optional. Anything left blank is treated as "not known", and the
feature that needs it falls back as described below.

## Where it is used

- `tools/FleetConfig.ps1` loads the values for every PowerShell script
  (`Deploy-Apps.ps1`, `Deploy-And-VerifyVideo.ps1`, `Invoke-HermesAdbSupervisor.ps1`,
  `KonnectedMeshWatchdogAdmin.ps1`, the digest and recovery scripts in `tools/`).
  Any script parameter still overrides the configured value.
- `androidApp` and `viewerApp` Gradle install guards read `fleet.hostIp`. When it
  is blank, the guards fall back to the device model check only.
- `viewerApp` compiles `fleet.hostIp`, `fleet.viewerIp` and `fleet.emulatorIp`
  into `BuildConfig.FLEET_*_IP`, read through `FleetConfig.current`. They drive
  the `android-device` alias expansion, the seeded saved host, the Devices
  screen and the quick-connect list. With no host IP the app uses the MagicDNS
  name `android-device` only and seeds no saved host.
- `res/xml/network_security_config.xml` is generated at build time in both
  apps (task `generate<Variant>FleetNetworkSecurityConfig`). The viewer always
  allows cleartext to loopback and `10.0.2.2`, plus `fleet.workstationIp` and
  `fleet.cleartextHosts`. The host allows `fleet.hostIp`, `fleet.viewerIp`,
  `fleet.workstationIp` and `fleet.cleartextHosts`. Android cannot express IP
  ranges here, so add any other Tailscale peer that needs `http://` to
  `fleet.cleartextHosts`.
- `LiveDeviceEndToEndTest` takes the host from `-PhostIp` or `REMONI_HOST_IP`.

A script that needs a device and finds none configured stops with a message
that names the variable to set.

## Tests and previews

Tests and Compose previews use documentation addresses (`192.0.2.x`,
`198.51.100.x`, RFC 5737). Where a test needs a Tailscale-range value, it uses
the range edges `100.64.0.1`, `100.127.255.254` or `100.127.255.255`, never a
real device.

## Not yet configurable

A few docs and JSON state files still contain device addresses. They are
tracked in `scripts/hygiene_baseline.txt` and should move to config next.
