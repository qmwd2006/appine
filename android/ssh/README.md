# Appine SSH demo

A standalone Android app that reuses Appine's terminal view (`VtView`, `VtRenderer`,
`VtScreen`, `VtFrame`, `vt.c` and libghostty-vt) but takes the byte stream from an **SSH shell**
instead of Appine's guest kernel. It is a demo, not a product.

- applicationId: `io.github.mthli.appine.ssh` (installs beside Appine)
- Backend: [sshj](https://github.com/hierynomus/sshj) 0.38.0, password or private-key auth
- Host profiles, Keystore-encrypted credentials, TOFU host keys
- Multiple SSH tabs in one activity; Appine-style 32 dp numbered tab bar with tab list, close,
  new-tab, host (@) and overflow actions; selected tab uses the app's short underline indicator,
  with close/fade and slide animations, rolling numbers and auto-reveal; output in a non-current
  tab shows Appine's indeterminate progress sweep in that tab's indicator place, at 0.8× the
  selected underline's height (at least one pixel); the current tab keeps only its underline.
  Output is held for 1 s after it stops, and selecting a tab clears its background mark
- A Termux-style extra keys row (Esc/Tab/Ctrl/Alt/Shift, arrows, Home/End, symbols and function pages)
- Multi-hop: a host's `Jump hosts` are saved host names, in order; each hop uses its own credentials
- Port forwards: per host, one rule per line
  - `L listenPort host port` — local forward: Android listens on `127.0.0.1:listenPort`
  - `R listenPort host port` — remote forward: the SSH server listens on `127.0.0.1:listenPort`
    and replies are relayed to `host:port` from the phone
- The terminal follows the system light/dark mode; the Settings theme choice lives in Appine.

## Build

Prerequisites are Appine's Android build prerequisites: JDK 17+, Android SDK 37, NDK
29.0.14206865, SDK CMake 3.22.1, Zig 0.17.0, Rust with the `aarch64-linux-android` target and
cargo-ndk. Fetch the native inputs from the repository root:

```sh
scripts/fetch-ghostty
scripts/fetch-virglrenderer
# scripts/fetch-rootfs is not needed by this module, but the shared CI fetch runs it
cd android
./gradlew :ssh:assembleDebug
```

The `:ssh:buildRust<Variant>` task builds `hosts/android-ssh`'s `libappine_ssh.so` with cargo-ndk.
That crate includes `hosts/android/src/vt.rs` under its `terminal-only` cfg and compiles `vt.c` +
libghostty-vt, without the guest kernel, SQLite or Venus decoder.

## Limits (demo)

- The connection lives in `SshTerminalActivity`: finishing/destroying it or a process kill closes
  the shell; backgrounding alone keeps it until the system destroys the activity. A product needs a
  foreground service, reconnect/backoff and keepalive.
- Host key trust is TOFU and records the fingerprint without a confirmation UI.
- Backups are disabled; `res/xml/data_extraction_rules.xml` also excludes all data from Android 12+
  cloud backup/device transfer.
- Remote forwarding listens on `127.0.0.1` only; a server may reject `tcpip-forward`.
- No SFTP/SCP, no dynamic SOCKS (-D), no agent forwarding.
- `sshj` references optional GSS classes absent on Android; the demo disables lint's
  `InvalidPackage`, `MissingClass` and `TrustAllX509TrustManager` checks for them and never calls
  GSS auth. The BouncyCastle provider is used for modern keys.
- Android's built-in `BC` provider lacks X25519; the demo replaces it with bcprov 1.75 in-process
  before connecting so sshj's curve25519-sha256 works. This affects all JCA users in the demo
  process.
- The terminal view, extra keys and tab number are shared with Appine through
  `android/terminal-ui/src/main/java/io/github/mthli/appine/`; both modules compile the same source
  via relative symlinks. The tab bar itself is SSH-specific, but keeps the app's 32 dp metrics and
  underline indicator; its `@` opens the host manager instead of file import.

## License

Appine is AGPL-3.0-or-later; this module reuses its terminal code under the same license. sshj,
BouncyCastle, AndroidX and libghostty-vt keep their own licenses.