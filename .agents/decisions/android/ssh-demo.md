# android/ssh-demo Decisions

## D1: a separate application module

- Context: the demo must be a standalone APK with its own icon/applicationId and must not replace
  Appine's kernel-backed app.
- Decision: add `android/ssh` as a `com.android.application`, `applicationId`
  `io.github.mthli.appine.ssh`, `namespace` `.ssh`, with its own launcher and terminal activities.
- Alternatives: a debug-only activity in `android/app`; a shared library plus a tiny app module;
  a separate repository.
- Tradeoffs: an application module cannot depend on the app module, so terminal UI code is copied;
  the build gains another APK and native task.
- Risks: code drift between the copies; both apps ship the same `libappine.so`.

## D2: reuse the terminal view by copying it

- Context: `VtView` was typed to `VtSession`, which owns a kernel console and a service pump.
- Decision: introduce `TerminalSession` in `android/app` (`tab`, `view`, `isRunning`, `resize`,
  `write`), make `VtSession` implement it, and copy the view/renderer/native bindings into `:ssh`
  with its own `TerminalSession` and `SshSession`.
- Alternatives: make `VtView` public from a library; duplicate the view around a new class; pass
  raw callbacks instead of an interface.
- Tradeoffs: the SSH copy omits `Privacy` and the service while keeping direct clipboard
  copy/paste; the UI source is duplicated until a `terminal` library exists.
- Risks: a fix to one `VtView` can miss the other; copied resources can diverge.

## D3: standalone native terminal entry points

- Context: existing JNI requires a machine handle and console, and the pump reads the console.
- Decision: add `VtNative.createStandalone(cols, rows, cw, ch)` and `VtNative.feed(tab, bytes)` to
  the existing library. A standalone tab has machine/console 0, a render, normal terminal
  behavior and no effect pump; `feed` returns the terminal's replies.
- Alternatives: a fake machine/console; a second terminal-only native crate; an in-process
  terminal without libghostty-vt.
- Tradeoffs: the SSH app links the existing library (including unused kernel/Venus code) instead
  of building a smaller one; effects such as clipboard/notifications are not available.
- Risks: a standalone tab must never call machine-only paths; the next library split must keep the
  two entry points or move them.

## D4: sshj for the transport and proxy jumps

- Context: the demo needs password/public-key auth, host-key checks, PTYs, resizing, jumps and
  local/remote forwarding.
- Decision: use sshj 0.38.0. A jump chain connects each hop with `connectVia` over a
  `newDirectConnection` (direct-tcpip), one `SSHClient` per hop; the last hop starts the shell and
  both forwarder kinds.
- Alternatives: JSch; Apache MINA SSHD; an external `ssh` binary; one client with multiple
  `connectVia` channels.
- Tradeoffs: sshj's optional GSS classes are absent on Android (lint disabled; GSS never used);
  BouncyCastle adds size.
- Risks: server policy can refuse direct-tcpip or remote forwarding; jump-host credentials and
  host keys need per-hop records.

## D5: local credential and host-key storage

- Context: the demo must persist hosts and credentials without a server-side account.
- Decision: hosts and forwards in `SharedPreferences` JSON; passwords/private keys/passphrases
  AES/GCM-encrypted with an AndroidKeyStore key; host keys TOFU per host id with a fingerprint and
  a "forget key" action on mismatch.
- Alternatives: plain preferences; a password prompt every connection; a full known_hosts file.
- Tradeoffs: reinstalling the app or losing the Keystore key loses secrets; TOFU has no
  confirmation UI.
- Risks: compromised app data plus Keystore access exposes credentials; host-key mismatch UX must
  not silently trust.

## D6: activity-owned connection

- Context: Appine's service owns kernel sessions; the demo has no service and must stay small.
- Decision: `SshTerminalActivity` owns the `SshChain`/`SshSession`; `onDestroy` closes them.
- Alternatives: a foreground service; a bound service; a process-wide singleton.
- Tradeoffs: finishing/destroying the activity or a process kill closes the shell; backgrounding
  may keep it until the system reclaims the activity; no reconnect.
- Risks: long-running commands die with the activity; a product needs a service and keepalive.