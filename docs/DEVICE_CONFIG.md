# Device configuration

Device addresses are not stored in git. Scripts and Gradle read them from your
own machine.

Set either environment variables or entries in `local.properties` (gitignored):

| Purpose | Environment variable | `local.properties` key |
| --- | --- | --- |
| Host phone IP (no port) | `REMONI_HOST_IP` | `fleet.hostIp` |
| Viewer phone IP (no port) | `REMONI_VIEWER_IP` | `fleet.viewerIp` |
| Digest email recipient | `REMONI_EMAIL_TO` | (environment only) |

The environment wins over `local.properties`. ADB serials are built as
`<ip>:5555`.

Example `local.properties` lines:

```
fleet.hostIp=<HOST_TAILSCALE_IP>
fleet.viewerIp=<VIEWER_TAILSCALE_IP>
```

## Where it is used

- `tools/FleetConfig.ps1` loads the values for every PowerShell script
  (`Deploy-Apps.ps1`, `Deploy-And-VerifyVideo.ps1`, `Invoke-HermesAdbSupervisor.ps1`,
  `KonnectedMeshWatchdogAdmin.ps1`, the digest and recovery scripts in `tools/`).
  Any script parameter still overrides the configured value.
- `androidApp` and `viewerApp` Gradle install guards read `fleet.hostIp`. When it
  is blank, the guards fall back to the device model check only.

A script that needs a device and finds none configured stops with a message
that names the variable to set.

## Not yet configurable

The Android app code, `network_security_config.xml` files and a few JSON state
files still contain device addresses. They are tracked in
`scripts/hygiene_baseline.txt` and should move to config next.
