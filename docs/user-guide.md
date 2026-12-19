# User Guide

This document is a guide for Haveno users.

## Upgrading a Turkish or Azerbaijani Mainnet Account

Older versions could save an account in `xmr_maınnet` (dotless `ı`). Haveno now uses `xmr_mainnet` (dotted `i`) in every language. If Haveno reports older account data, recover the whole account promptly. Trade deadlines still apply.

1. Close every instance of Haveno and wait for its wallet processes to exit. Back up the entire application data directory shown in the warning.
2. Identify the account you need. If you are unsure which folder to use, keep both intact and ask your network's support team for help.
3. Move the other folder to a safe location outside the application data directory, even if it looks empty. Name the chosen folder `xmr_mainnet`. Never merge the folders, nest one inside the other, or rename individual wallet files.
4. Restart Haveno and check your existing trades. On Linux, run Haveno under a UTF-8 locale so trade wallet files named with `İ` or `ı` are found.

For an older API backup, check the top-level folder names before restoring. The API skips non-ASCII top-level names. If you see `xmr_maınnet`, work on a copy of the backup. Keep only the chosen mainnet folder in that copy and name it `xmr_mainnet`. Keep the original backup intact. On Linux, restore under a UTF-8 locale so trade wallet files named with `İ` or `ı` are not skipped.

**Funded trades** keep their original IDs and wallets. If the seller confirmed payment before upgrading and the payout is still pending, the buyer may need to reconnect to complete it. If the payout remains stuck, use the trade's dispute process.

**Open offers** with `İ` or `ı` in their ID prefix cannot be taken on versions that require ASCII offer IDs. Cancel and recreate only those unfilled offers to make them available again.

## Clearing Old Trade Details

The "Clear sensitive data after (days)" preference removes payment details from eligible completed trades in active history. Haveno automatically migrates older history files to `db/ClosedTradesStore` and removes obsolete copies after successful migration, retaining copies that may be needed for recovery.

Rolling backups remain enabled and can contain details cleared from active history, as can corruption backups and backups you create yourself. Avoid using older Haveno releases with the same data directory after migration, as they cannot read `ClosedTradesStore`.

## Diagnosing Out-of-Memory Shutdowns

If Haveno repeatedly shuts down due to a Java out-of-memory error, you can enable a heap dump to help investigate the cause. Add this line to `haveno.properties` in your [application data directory](installing.md#run-haveno), then restart Haveno:

```properties
dumpHeapOnOutOfMemoryError=true
```

Alternatively, launch Haveno with `--dumpHeapOnOutOfMemoryError=true`. Command-line settings take precedence over `haveno.properties`.

This option is disabled by default. When enabled, the JVM attempts to write `haveno-<pid>-<timestamp>.hprof` in the application data directory before exiting on a Java heap out-of-memory error. The destination is also logged at startup. It does not create a dump on normal exit or when the operating system kills the process, and does not capture the memory of separate Monero processes or native wallet allocations.

Heap dumps can contain wallet keys, passwords, trade details and other private data. Do not upload them to public issues or share them without understanding the sensitive information they contain. They can require disk space comparable to the Java heap and delay shutdown while being written. Keep enough free disk space and delete dumps after diagnosis; Haveno does not remove them automatically.

Account backups include heap dumps left in the application data directory, including their unencrypted sensitive contents. Delete the dumps or move them to a secure location outside that directory before creating a backup.

Remove the setting or set it to `false`, then restart Haveno to stop enabling dumps. This option leaves any manually configured JVM heap-dump flags unchanged when disabled.

## Startup Blocked by a Running Wallet Process

Haveno refuses to start while a `monero-wallet-rpc` process from its own installation may still be using its wallet files, for example one left behind by a crash or a forced shutdown. The startup error names the process ID. Close other Haveno instances and wait for them to exit, then start Haveno again. If none is running, stop that process in your task manager first.

## Running a Local Monero Node

For the best experience using Haveno, it is highly recommended to run your own local Monero node to improve security and responsiveness.

By default, Haveno will automatically connect to a local node if it is detected. Additionally, Haveno will automatically start and connect to your local Monero node if it was last used and is currently offline.

Otherwise, Haveno will connect to a pre-configured remote node, unless manually configured otherwise.

## UI Scaling For High DPI Displays

If the UI is too small on your display, you can force UI scaling to a value of your choice using one of the following approaches. The examples below scale the UI to 200%, you can replace the '2' with a value of your choice, e.g. '1.5' for 150%.

### Edit The Application Shortcut (KDE Plasma)

1) Open the properties of your shortcut to haveno
2) Click on Program
3) Add `JAVA_TOOL_OPTIONS=-Dglass.gtk.uiScale=2` to the environment variables

### Launching From The Command Line

Prepend `JAVA_TOOL_OPTIONS=-Dglass.gtk.uiScale=2` to the command you use to launch haveno (e.g. `JAVA_TOOL_OPTIONS=-Dglass.gtk.uiScale=2 haveno-desktop`).
