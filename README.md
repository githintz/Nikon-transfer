# Shutterlink

A reliable, standalone Android app for copying full-resolution photos and videos from a
Nikon camera to your phone over Wi-Fi (PTP/IP), as an alternative to SnapBridge.

Target setup: **Nikon Z8** in *Connect to smart device → Wi-Fi* mode, **OnePlus 13s**
(Android 15).

> Status: **Milestone 1.** The protocol core, the CLI `probe` command, the fake camera
> and CI are in place. The Android app is a placeholder until Milestone 3.

## Modules

| Module | What it is |
|---|---|
| `:ptpip-core` | Pure Kotlin/JVM PTP/IP library: packets, handshake, transactions, events, protocol log. No Android dependencies. |
| `:ptpip-cli` | Command-line tool on top of `:ptpip-core`, for testing against a real camera from a laptop. |
| `:fake-camera` | A fake PTP/IP camera server, used by the integration tests and for local experiments. |
| `:app` | The Android app (`com.githin.nikontransfer`). |

## Building

Requirements: JDK 17 or newer. The Android app also needs the Android SDK
(`ANDROID_HOME` or `sdk.dir` in `local.properties`). Without an SDK the build simply skips
`:app`, so you can build and use the CLI on any machine with Java.

```bash
./gradlew test                 # unit + integration tests
./gradlew :ptpip-cli:fatJar    # -> ptpip-cli/build/libs/shutterlink-cli.jar
./gradlew :app:assembleDebug   # -> app/build/outputs/apk/debug/ (needs the Android SDK)
```

CI (GitHub Actions) runs the tests and builds the debug APK and the CLI jar on every push
and pull request to `main`. Download them from the run's **Artifacts** section. See
[docs/RELEASING.md](docs/RELEASING.md) for signed releases.

## How to test with the CLI tool

The CLI lets you check the camera protocol from a laptop before involving the phone.

### 1. Put the Z8 into Wi-Fi mode

On the camera: **Network menu → Connect to smart device → Wi-Fi connection → Establish
Wi-Fi connection**. The camera shows its SSID (something like `Z_8_xxxxxxx`) and a
password. Menu names can vary slightly by firmware version.

### 2. Join the camera's Wi-Fi from your laptop

Connect the laptop to that SSID. The laptop will warn that there is no internet: that is
expected. The camera's IP address is usually `192.168.1.1`. Check it in your Wi-Fi
connection details ("gateway"/"router").

On **WSL2**: connect Windows to the camera's Wi-Fi; WSL2 reaches it through Windows. If
`ping 192.168.1.1` fails inside WSL, run the jar from Windows instead
(`java -jar shutterlink-cli.jar ...` works the same in PowerShell).

Quick reachability check:

```bash
ping -c 3 192.168.1.1
nc -vz 192.168.1.1 15740     # PTP/IP port; "succeeded"/"open" is what we want
```

### 3. Probe

```bash
java -jar ptpip-cli/build/libs/shutterlink-cli.jar probe 192.168.1.1
# or: ./gradlew :ptpip-cli:run --args="probe 192.168.1.1"
```

The probe shows each connection step, then dumps the camera's DeviceInfo (model, firmware,
supported operations and events, Nikon extensions):

```
  [ OK ] TCP connect (command channel)
  [ .. ] PTP/IP Init Command handshake  (if the camera asks, confirm the connection on it)
  [ OK ] PTP/IP Init Command handshake
  ...
=== DeviceInfo ===
Model             : Z 8
...
```

If the camera shows a confirmation prompt during the handshake, accept it. The CLI waits up
to 60 seconds (`--init-timeout` changes this).

Every run writes a **protocol log** to `ptpip-logs/<command>-<time>.log` and prints its
path. **Send me that file**, whether the probe worked or failed: it shows every packet,
response code and timing. Useful options:

| Option | Effect |
|---|---|
| `-v` | Also print the protocol log live in the terminal |
| `--hex` | Include the first 64 bytes of each packet in the log |
| `--json` | Write the log as JSON lines |
| `--name "My laptop"` | The name the camera displays for this client |
| `--keepalive 10` | Send a PTP/IP probe packet every 10 s |

The CLI generates a client GUID once and saves it to `~/.config/shutterlink/cli-guid`, so the
camera sees the same client every time.

### 4. Watch events

```bash
java -jar ptpip-cli/build/libs/shutterlink-cli.jar events 192.168.1.1
```

Then take a picture: any events the camera sends on the PTP/IP event channel are printed.
(Nikon-specific event polling, `ls` and `get` arrive in Milestone 2.)

### Trying it without a camera

```bash
./gradlew :fake-camera:run --args="--port 15740 --verbose"     # terminal 1
java -jar ptpip-cli/build/libs/shutterlink-cli.jar probe 127.0.0.1   # terminal 2
```

## Protocol references

Nikon's PTP/IP details were checked against libgphoto2 (`camlibs/ptp2/ptp.h`, `ptp.c`,
`ptp-pack.c`, `ptpip.c`). libgphoto2 is LGPL; it was used only as a reference, and this
project's Kotlin code is original.
