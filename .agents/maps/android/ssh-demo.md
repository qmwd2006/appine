# android/ssh-demo Map

> Static understanding snapshot, not a decision history.
> See `.agents/decisions/android/ssh-demo.md` for the paired decision history.
>
> Verified: 2026-11-28 (new module map written with the demo; static review of `android/ssh`, no CI or device result at map time)
>
> Maintained: 2026-11-28 (created with the standalone SSH terminal demo)

## Responsibilities

`android/ssh` is an independent `com.android.application` module (`applicationId`
`io.github.mthli.appine.ssh`) that reuses Appine's terminal view and libghostty-vt but takes the
terminal byte stream from an sshj shell. It owns:

- host profiles, jump-host names, per-host forward rules and TOFU host-key records
  (`SshHost.kt`);
- AndroidKeyStore-encrypted passwords, private keys and passphrases (`SshSecretStore`);
- the SSH chain: connecting each jump with `connectVia`/`direct-tcpip`, authenticating, opening a
  PTY shell on the last hop, and starting -L/-R forwarders (`SshChain.kt`);
- the terminal pump: feed host bytes into the standalone native terminal, return the terminal's
  replies to the shell, and forward input/resizes (`SshSession.kt`);
- the host manager screen and the SSH terminal activity (`SshDemoActivity.kt`,
  `SshTerminalActivity.kt`); the terminal activity owns multiple `Tab`s, each with its own chain,
  native tab and `SshSession`;
- a simplified tab bar (`SshTabBar.kt`) and a copy of the app's extra-keys row
  (`ExtraKeysView.kt`), wired to the active terminal session;
- a copy of the terminal UI and native bindings (`VtView`, `VtRenderer`, `VtScreen`, `VtFrame`,
  `VtImages`, `VtGlyphs`, `VtKeys`, `VtNative`, `TerminalUi`, `TerminalSession`), resources,
  fonts and the demo `README.md`.

Shared terminal internals remain with `android/terminal`, `android/vtview`, `android/vtgestures`,
`android/vtrender` and `android/vtcore`; build orchestration and dependencies remain
`android/build`; CI remains `harness`.

## Key types

| Type | Role |
| --- | --- |
| `SshHost` | Immutable profile: `id`, `name`, `host`, `port`, `user`, jump names and forward text. `new`/`edit` copy. `rules()` parses forwards; `jumpNames()` splits commas. |
| `SshForward` | One `L` or `R` rule: kind, listen port, target host and port. `parse` accepts `L 8080 host 80` / `R 9000 host 22`. |
| `SshHostStore` | `SharedPreferences("ssh_demo_hosts")` JSON list; upsert/delete/find/findByName; host-key fingerprints per host. |
| `SshSecretStore` | Preferences `ssh_demo_secrets`; values are AES/GCM ciphertext from an AndroidKeyStore key `appine.ssh.demo.secrets`, Base64 IV + body. Keys `password`, `key`, `passphrase`. |
| `TofuVerifier` | `HostKeyVerifier`: first use records the fingerprint; later use must match. Records the actual/expected fingerprints for the activity's error dialog. |
| `SshChain` | Owns one `SSHClient` per hop plus the direct-tcpip tunnels between them, the last `Session.Shell`, local forwarders (server `127.0.0.1:port`), remote forwarders and relay sockets. `close()` shuts them down in reverse. |
| `SshSession` | Implements `TerminalSession`; drains `Session.Shell` input on a pump thread, feeds `VtNative`, writes replies, and coalesces input/resize writes on a single writer thread. |
| `SshDemoActivity` | List + add/edit form; validates required fields, ports, forward syntax, jump existence, duplicate names and jump cycles; stores/clears secrets; can forget a host key. |
| `SshTerminalActivity` | Builds the tab bar, `VtView`, status and `ExtraKeysView`; owns a list of `Tab`s, connects each `SshChain` off the main thread, creates each standalone native tab, starts each `SshSession`/forwards, switches the attached session, and tears all tabs down in `onDestroy`. |
| `Tab` (inner) | One host in the activity: its chain, `SshSession`, tab title and connection status. |
| `SshTabBar` | Tab row matching the app's 32 dp metrics and underline indicator: `⧉` list, tab selection, `×` close, `+` new host, `@` hosts, `⋮` reconnect/hosts/close. Closed tabs shrink/fade, remaining tabs slide, numbers roll, new tabs fade in, and the current tab is revealed. Non-current tabs with recent output show Appine's indeterminate progress sweep at the indicator position, drawn at 0.6× the selected underline's height (at least 1 px); output is held for 10 s and selecting the tab clears it. The current tab shows only its underline. |
| `TabNumber` | Copied rolling-number `TextView`; a changed index rolls digits in/out with blur and directional motion. |
| `SshSession` | Implements `TerminalSession`; drains `Session.Shell` input on a pump thread, feeds `VtNative`, writes replies, coalesces input/resize writes on a single writer thread, and notices output at most every 80 ms for background-tab sweeps. |
| `ExtraKeysView` | Copied Termux-style key grid; its `Target` sends key/text to the active `VtView` and notices through a toast. |

## Public entry points

- `SshDemoActivity` is the `MAIN`/`LAUNCHER` target; `SshTerminalActivity` receives
  `SshTerminalActivity.EXTRA_HOST` (host id).
- Native: `VtNative.createStandalone(cols, rows, cw, ch)` registers a tab with machine/console 0;
  `VtNative.feed(tab, bytes)` writes host output and returns the terminal's reply bytes. Both are
  in Appine's existing `libappine.so` under the `io.github.mthli.appine.VtNative` JNI names.

## Data flow / lifecycle

1. `SshDemoActivity` loads `SshHostStore` + decrypted secrets into the editor. Saving validates and
   writes preferences; password/key/passphrase are separately encrypted.
2. The terminal activity resolves the host and its jump names from the store. `SshChain` connects
   the first hop directly, then each later hop with `SSHClient.connectVia(previousTunnel, ...)`;
   every hop uses its own `TofuVerifier` and password/public-key auth.
3. The last client opens a PTY (`xterm-256color`, 80×24), starts a shell, then starts forward
   rules. -L binds a loopback `ServerSocket`; -R binds a `RemotePortForwarder.Forward` and relays
   accepted channels to `SshForward.host:port`.
4. `VtNative.createStandalone` makes the native tab. `SshSession.startPump` reads shell bytes,
   calls `VtNative.feed`, writes replies back, and posts a redraw. Input goes through the single
   writer; grid changes call `VtNative.resize` and `Shell.changeWindowDimensions`.
5. Each `+` adds a `Tab`, connects it independently and shows its number in `SshTabBar`; selecting
   a tab attaches its `SshSession` to the one `VtView`. Extra keys call `VtView.press`/`type` with
   `ExtraKeysView`'s one-shot modifiers; `×` closes the current tab and switches to a neighbor.
6. `onDestroy` closes every session (writer/pump, native tab, chain) and forwards/clients/sockets
   in reverse order.

## Invariants and gotchas

- The Kotlin package stays `io.github.mthli.appine` (not the namespace/applicationId `.ssh`) so the
  copied `VtNative` declaration names match the existing `Java_io_github_mthli_appine_VtNative_*`
  exports. Only `R` moves to `io.github.mthli.appine.ssh.R`.
- The module builds the existing `appine-android` crate and links `libappine.so`; the shared library
  still contains the guest kernel and Venus code.
- `createStandalone` uses machine/console 0. Shell integration, `print`, `restore`, `pump` and
  clipboard effects do not run for it; `feed` returns terminal replies but discards effects.
- The copied `VtView` has no `Privacy` gate; `TerminalUi.showPrivate()` is a no-op, while the
  clipboard menu still uses the system `ClipboardManager` directly. Appine's file-import/provider
  paths were not copied.
- Jump hosts are resolved by display name at connect time, so renaming a jump host changes what a
  downstream profile means. Cycles are rejected by the editor, not by the chain.
- Host keys are TOFU per host id; forgetting a key removes the record but leaves profiles/secrets.
- The connection is activity-owned; finishing/destroying the activity or a process kill closes the
  shell (backgrounding alone keeps it until the system destroys the activity). -R listens on
  `127.0.0.1` only, and a server may reject `tcpip-forward`.
- `sshj` references optional GSS classes absent on Android; the module disables lint
  `InvalidPackage`, `MissingClass` and `TrustAllX509TrustManager` (a BouncyCastle false positive),
  plus `UnusedResources`, and never selects GSS auth. There is no `BouncyCastle` lint id.
- Android's built-in `BC` provider lacks X25519. `SshChain.installBouncyCastle` replaces it with
  bcprov 1.75 in-process and sets `SecurityUtils`' provider to `BC`; this affects all JCA users in
  the demo process but avoids `no such algorithm: X25519 for provider BC`.
- The demo disables backup and copies `res/xml/data_extraction_rules.xml` so Android 12+ cloud
  backup/device transfer excludes all data; `UnusedAttribute` is suppressed because the rule
  attribute is newer than minSdk 30.

## Confirmed bugs / technical debt

- [ ] CI's `assembleDebug` should build `:ssh`, but the workflow's artifact upload still names only
  Appine's APK; the SSH demo has no separate artifact and no CI result has confirmed its build yet.
- [ ] No device-level verification of password/key auth, TOFU, jumps, -L/-R, resize, DA/OSC replies,
  vim/tmux or CJK.
- [ ] The terminal UI is copied from `android/app`; every shared UI change needs a manual mirror
  until a `terminal` library is extracted.
- [ ] The APK carries the unused guest kernel and Venus decoder; a terminal-only native library
  would shrink it.
- [ ] Demo has no foreground service/reconnect/keepalive, SFTP/SCP, SOCKS (-D) or agent forwarding.
- [ ] The map is static; no independent full mapping has been run for the new module.

## Open questions

- Which auth methods beyond password/public key should the demo accept (agent? keyboard-interactive
  for OTP/2FA)?
- Should jumps share one `SSHClient` with multiple `connectVia` channels, or one client per hop?
  The current chain keeps one client per hop so each can have its own host key/credentials.
- Should remote forwards offer `0.0.0.0` or another bind address, and should the UI show the actual
  server-assigned port when `listenPort` is 0?
- Is a foreground SSH service needed before this can be used for long sessions?