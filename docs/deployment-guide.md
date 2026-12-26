# Deployment Guide

This guide describes how to deploy a Haveno network:

- Manage services on a VPS
- Fork and build Haveno
- Start a Monero node
- Add seed nodes
- Add arbitrators
- Configure trade fees and other configuration
- Build and start price nodes
- Set a network filter
- Build Haveno installers for distribution
- Send alerts to update the application and other maintenance

## Manage services on a VPS

Haveno's services should be run on a VPS for reliable uptime.

The seed node, price node, and Monero node can be run as system services. Scripts are available for reference in [scripts/deployment](scripts/deployment) to customize and run system services.

Arbitrators can be started in a Screen session and then detached to run in the background.

Some good hints about how to secure a VPS are in [Monero's meta repository](https://github.com/monero-project/meta/blob/master/SERVER_SETUP_HARDENING.md).

## Install dependencies

On Linux and macOS, install Java JDK 21:

```
curl -s "https://get.sdkman.io" | bash
sdk install java 21.0.13.1+5-librca
```

Alternatively, on Ubuntu 22.04:

`sudo apt-get install openjdk-21-jdk`

On Windows, install MSYS2 and Java JDK 21:

1. Install [MSYS2](https://www.msys2.org/).
2. Start MSYS2 MINGW64 or MSYS MINGW32 depending on your system. Use MSYS2 for all commands throughout this document.
4. Update pacman: `pacman -Syy`
5. Install dependencies. During installation, use default=all by leaving the input blank and pressing enter.

    64-bit: `pacman -S mingw-w64-x86_64-toolchain make mingw-w64-x86_64-cmake git`

    32-bit: `pacman -S mingw-w64-i686-toolchain make mingw-w64-i686-cmake git`
6. `curl -s "https://get.sdkman.io" | bash`
7. `sdk install java 21.0.13.1+5-librca`

## Fork and build Haveno

Fork Haveno to a public repository. Then build Haveno:

```
git clone <your fork url>
cd haveno
git checkout <latest tag>
make clean && make
```

## Start a Monero node

Arbitrators must use a local, unrestricted Monero node for performance and functionality.

To run a private Monero node as a system service, customize and deploy private-stagenet.service and private-stagenet.conf.

Optionally customize and deploy monero-stagenet.service and monero-stagenet.conf to run a public Monero node as a system service for Haveno clients to use.

You can also start the Monero node in your current terminal session by running `make monerod` for mainnet or `make monerod-stagenet` for stagenet.

## Add seed nodes

### Seed nodes with inbuilt Tor and Proof of Work (PoW)

For each seed node:

1. [Build the Haveno repository](#fork-and-build-haveno).
2. Modify `./scripts/deployment/haveno-seednode.service` and `./scripts/deployment/haveno-seednode2.service` as needed.
3. Copy `./scripts/deployment/haveno-seednode.service` to `/etc/systemd/system` (if you are the very first seed in a new network also copy `./scripts/deployment/haveno-seednode2.service` to `/etc/systemd/system`).
4. Run `sudo systemctl start haveno-seednode.service` to start the seednode and also run `sudo systemctl start haveno-seednode2.service` if you are the very first seed in a new network and copied haveno-seednode2.service to your systemd folder.
5. Run `journalctl -u haveno-seednode.service -b -f` which will print the log and show the `.onion` address of the seed node. Press `Ctrl+C` to stop printing the log and record the `.onion` address given.
6. Add the `.onion` address to `core/src/main/resources/xmr_<network>.seednodes` along with the port specified in the haveno-seednode.service file(s) `(ex: example.onion:1002)`. Be careful to record full addresses correctly.
7. Update all seed nodes, arbitrators, and user applications for the change to take effect.

### Seed nodes with external Tor and Proof of Work (PoW)

> [!note]
> These instructions were written for Ubuntu with an Intel/AMD 64-bit CPU so changes may be needed for your distribution.

### Install Tor

Source: [Tor Project Support](https://support.torproject.org/apt/)

1. Verify architecture `sudo dpkg --print-architecture`.
2. Create sources.list file `sudo nano /etc/apt/sources.list.d/tor.list`.
3. Paste `deb [signed-by=/usr/share/keyrings/deb.torproject.org-keyring.gpg] https://deb.torproject.org/torproject.org <DISTRIBUTION> main`.
4. Paste `deb-src [signed-by=/usr/share/keyrings/deb.torproject.org-keyring.gpg] https://deb.torproject.org/torproject.org <DISTRIBUTION> main`.
> [!note]
> Replace `<DISTRIBUTION>` with your system codename such as "jammy" for Ubuntu 22.04.
5. Press Ctrl+X, then "y", then the enter key.
6. Add the gpg key used to sign the packages `sudo wget -qO- https://deb.torproject.org/torproject.org/A3C4F0F979CAA22CDBA8F512EE8CBC9E886DDD89.asc | gpg --dearmor | tee /usr/share/keyrings/deb.torproject.org-keyring.gpg >/dev/null`.
7. Update repositories `sudo apt update`.
8. Install tor and tor debian keyring `sudo apt install tor deb.torproject.org-keyring`.
9. Replace torrc `sudo mv /etc/tor/torrc /etc/tor/torrc.default` then `sudo cp seednode/torrc /etc/tor/torrc`.
10. Stop tor `sudo systemctl stop tor`.

For each seed node:

1. [Build the Haveno repository](#fork-and-build-haveno).
2. Run `sudo cat /var/lib/tor/haveno_seednode/hostname` and note down the .onion for the next step & step 9.
3. Modify `./scripts/deployment/haveno-seednode.service` and `./scripts/deployment/haveno-seednode2.service` as needed.
4. Copy `./scripts/deployment/haveno-seednode.service` to `/etc/systemd/system` (if you are the very first seed in a new network also copy `./scripts/deployment/haveno-seednode2.service` to `/etc/systemd/system`).
5. Add user to tor group `sudo usermod -aG debian-tor <user>`.
> [!note]
> Replace `<user>` above with the user that will be running the seed node (step 5 above & step 3)
6. Disconnect and reconnect SSH session or logout and back in.
7. Run `sudo systemctl start tor`. A seed node on external tor proves its onion address with the key of its onion service: copy the key to the file which the service file gives with `--hiddenServiceKeyFile`, readable only by the user running the seed node, for example `sudo install -o <user> -m 600 /var/lib/tor/haveno_seednode/hs_ed25519_secret_key /home/<user>/haveno_seednode_key`.
8. Run `sudo systemctl start haveno-seednode` to start the seednode and also run `sudo systemctl start haveno-seednode2` if you are the very first seed in a new network and copied haveno-seednode2.service to your systemd folder.
9. Add the `.onion` address from step 2 to `core/src/main/resources/xmr_<network>.seednodes` along with the port specified in the haveno-seednode.service file(s) `(ex: example.onion:2002)`. Be careful to record full addresses correctly.
10. Update all seed nodes, arbitrators, and user applications for the change to take effect.

Customize and deploy haveno-seednode.service to run a seed node as a system service.

Seed nodes do not connect to a Monero node.

Rebuild all seed nodes any time the list of registered seed nodes changes.

> [!note]
> * At least 2 seed nodes should be run because the seed nodes restart once per day.
> * Avoid all seed nodes going offline at the same time. If all seed nodes go offline at the same time, network information like registered arbitrators and the network filter object will be reset. In that case, re-apply the network filter object (ctrl+f) and restart the arbitrators in order to re-register them with the seed nodes.

## Register keypairs with privileges

### Register keypair(s) with developer privileges

1. [Build the Haveno repository](#fork-and-build-haveno).
2. Generate public/private keypairs for developers: `./gradlew generateKeypairs`
3. Add the public key to `getPubKeyList()` in [FilterManager.java](https://github.com/haveno-dex/haveno/blob/2ff149b1ebcfd1a4c40d77d05d4ee9981353a8a6/core/src/main/java/haveno/core/filter/FilterManager.java#L135).
4. Update all seed nodes, arbitrators, and user applications for the change to take effect.

### Register keypair(s) with alert privileges

1. [Build the Haveno repository](#fork-and-build-haveno).
2. Generate public/private keypairs for alerts: `./gradlew generateKeypairs`
3. Add the public key to `getPubKeyList()` in [AlertManager.java](https://github.com/haveno-dex/haveno/blob/2ff149b1ebcfd1a4c40d77d05d4ee9981353a8a6/core/src/main/java/haveno/core/alert/AlertManager.java#L112).
4. Update all seed nodes, arbitrators, and user applications for the change to take effect.

### Register keypair(s) with private notification privileges

1. [Build the Haveno repository](#fork-and-build-haveno).
2. Generate public/private keypairs for private notifications: `./gradlew generateKeypairs`
3. Add the public key to `getPubKeyList()` in [PrivateNotificationManager.java](https://github.com/haveno-dex/haveno/blob/2ff149b1ebcfd1a4c40d77d05d4ee9981353a8a6/core/src/main/java/haveno/core/alert/PrivateNotificationManager.java#L111).
4. Update all seed nodes, arbitrators, and user applications for the change to take effect.

## Add arbitrators

For each arbitrator:

1. [Build the Haveno repository](#fork-and-build-haveno).
2. Generate a public/private keypair for the arbitrator: `./gradlew generateKeypairs`
3. Add the public key to `getPubKeyList()` in [ArbitratorManager.java](https://github.com/haveno-dex/haveno/blob/2ff149b1ebcfd1a4c40d77d05d4ee9981353a8a6/core/src/main/java/haveno/core/support/dispute/arbitration/arbitrator/ArbitratorManager.java#L81).
4. Update all seed nodes, arbitrators, and user applications for the change to take effect.
5. [Start a local Monero node](#start-a-local-monero-node).
6. Start the Haveno desktop application using the application launcher or e.g. `make arbitrator-desktop-mainnet`
7. Go to the `Account` tab and then press `ctrl + r`. A prompt will open asking to enter the key to register the arbitrator. Enter your private key.

The arbitrator is now registered and ready to accept requests for dispute resolution.

If a trade's multisig wallet has extra funds, use a custom dispute award to
allocate its full balance. Cooperative payouts and preset awards reject a
surplus above the dust limit. The API custom award now uses the current wallet
balance, as the desktop does; review the counterparty's remainder when a deposit
is missing or extra funds arrived, and wait for new deposits to unlock.

Daemon instances require a non-empty API password. Set `HAVENO_API_PASSWORD` to a
strong secret before running [run-arbitrator-daemon.sh](../scripts/deployment/run-arbitrator-daemon.sh).

The gRPC API binds to `127.0.0.1` by default. Use the Tor hidden service or an
SSH tunnel for remote access. Set `--apiBindAddress` only to an interface that
untrusted networks cannot reach, such as a container network behind a proxy.
The API grants full wallet access, including seed export and withdrawals. Its
password is separate from the account password.

Five failed API authentication attempts in one minute temporarily block all
authentication, including correct passwords, until an attempt expires from the
window. The limit is shared across callers because Tor connections arrive through
loopback. Successful calls do not consume it, and `--disableRateLimits` does not
disable it.

To publish the API over Tor, use `--apiHiddenService=true`. Bundled Tor waits until
login so persisted bridge settings are loaded; the local API remains available to
unlock the account. For remote unlock after a restart, also set
`--apiHiddenServiceBeforeLogin=true`. This explicitly allows startup Tor settings
or defaults before encrypted bridge preferences are available. The resulting Tor
instance is shared with P2P: unlocking does not restart it to apply bridge preferences.
The API onion address is unchanged by this option.

If bridges are needed before login, supply a complete configuration through
`--torrcFile` with owner-only file permissions. Use space-separated directives,
including `UseBridges 1` and `Bridge <bridge line>`. The bundled parser retains only
the last occurrence of repeated directives, so supply one `Bridge` line. Missing,
unreadable, or unsupported configuration fails Tor startup instead of using defaults.
Alternatively, [configure an external Tor](external-tor-usage.md) with
`--torControlPort`; its API hidden service can start before login without the extra
flag because its network settings are independent of encrypted preferences.

> [!note]
> * Arbitrators must use a local Monero node with unrestricted RPC in order to submit and flush transactions from the pool. Do not mine on this node or let traders connect to it.
> * Arbitrators should remain online as much as possible in order to balance trades and avoid clients spending time trying to contact offline arbitrators. A VPS or dedicated machine running 24/7 is highly recommended.
> * Remember that for the network to run correctly and people to be able to open and accept trades, at least one arbitrator must be registered on the network.
> * IMPORTANT: Do not reuse keypairs on multiple arbitrator instances.

## Remove an arbitrator

> [!warning]
> * Ensure the arbitrator's trades are completed before retiring the instance.
> * To preserve signed accounts, the arbitrator public key must remain in the repository, even after revoking.

1. Start the arbitrator's desktop application using the application launcher or e.g. `make arbitrator-desktop-mainnet` from the root of the repository.
2. Go to the `Account` tab and click the button to unregister the arbitrator.

## Change the default folder name for Haveno application data

To avoid user data corruption when using multiple Haveno networks, change the default folder name for Haveno's application data on your network:

- Change `DEFAULT_APP_NAME` in [HavenoExecutable.java](https://.com/haveno-dex/haveno/blob/1aa62863f49a15e8322a8d96e58dc0ed37dec4eb/core/src/main/java/haveno/core/app/HavenoExecutable.java#L85).
- Change `appName` throughout the [Makefile](https://github.com/haveno-dex/haveno/blob/64acf86fbea069b0ae9f9bce086f8ecce1e91b87/Makefile#L479) accordingly.

For example, change "Haveno" to "HavenoX", which will use this application folder:

- Linux: ~/.local/share/HavenoX/
- macOS: ~/Library/Application Support/HavenoX/
- Windows: ~\AppData\Roaming\HavenoX\

## Change the P2P network version

To avoid interference with other networks, change `P2P_NETWORK_VERSION` in [Version.java](https://github.com/haveno-dex/haveno/blob/4eb98ffdd0a40cbe75ad2e8a376cacc815959bbc/common/src/main/java/haveno/common/app/Version.java#L121).

For example, change it to `"B"`.

## Set your fork's version

Haveno uses a three-digit versioning scheme to distinguish between upstream changes and network-specific builds:

- 1st digit: Mandatory protocol or consensus changes from upstream.
- 2nd digit: Non-mandatory updates, patches, or minor improvements from upstream.
- 3rd digit: Network-specific builds. This is reserved for forks and is never set by upstream.

For example, if upstream Haveno is at 1.3.0, a fork may increment the third digit for its own mandatory or optional updates as needed.

Update your fork's version number in the following locations:

- [Version.java](https://github.com/haveno-dex/haveno/blob/4eb98ffdd0a40cbe75ad2e8a376cacc815959bbc/common/src/main/java/haveno/common/app/Version.java#L35): The `VERSION` constant.
- [gradle/libs.versions.toml](../gradle/libs.versions.toml): The `haveno-desktop` version.
- [SeedNodeMain.java](../seednode/src/main/java/haveno/seednode/SeedNodeMain.java): The `VERSION` constant.
- [exchange.haveno.Haveno.metainfo.xml](https://github.com/haveno-dex/haveno/blob/4eb98ffdd0a40cbe75ad2e8a376cacc815959bbc/desktop/package/linux/exchange.haveno.Haveno.metainfo.xml#L63): The `release` attribute.
- [Info.plist](https://github.com/haveno-dex/haveno/blob/4eb98ffdd0a40cbe75ad2e8a376cacc815959bbc/desktop/package/macosx/Info.plist#L7): The `CFBundleVersion` and `CFBundleShortVersionString` attributes.

## Set the network's release date

Optionally set the network's approximate release date by setting `RELEASE_DATE` in HavenoUtils.java.

This will prevent posting sell offers which no buyers can take before any buyer accounts are signed and aged, while the network bootstraps.

After a period (default 60 days), the limit is lifted and sellers can post offers exceeding unsigned buy limits, but they will receive an informational warning for an additional period (default 6 months after release).

The defaults can be adjusted with the related constants in HavenoUtils.java.

## Configure trade fees

Trade fees can be configured in HavenoUtils.java. The maker and taker fee percents can be adjusted.

Set `ARBITRATOR_ASSIGNS_TRADE_FEE_ADDRESS` to `true` for the arbitrator to assign the trade fee address, which defaults to their own wallet.

Otherwise set `ARBITRATOR_ASSIGNS_TRADE_FEE_ADDRESS` to `false` and set the XMR address in `getGlobalTradeFeeAddress()` to collect all trade fees to a single address (e.g. a multisig wallet shared among network administrators).

## Build and start price nodes

The price node is separated from Haveno and is run as a standalone service. To deploy a pricenode on both TOR and clearnet, see the instructions on the repository: https://github.com/haveno-dex/haveno-pricenode.

After the price node is built and deployed, add the price node to `DEFAULT_NODES` in [ProvidersRepository.java](https://github.com/haveno-dex/haveno/blob/3cdd88b56915c7f8afd4f1a39e6c1197c2665d63/core/src/main/java/haveno/core/provider/ProvidersRepository.java#L50).

Customize and deploy haveno-pricenode.env and haveno-pricenode.service to run as a system service.

## Update the download URL

Change every instance of `https://haveno.exchange/downloads` to your download URL. For example, `https://havenoexample.com/downloads`.

## Set a network filter on mainnet

On mainnet, the p2p network is expected to have a filter object for offers, onions, currencies, payment methods, etc.

To set the network's filter object:

1. Enter `ctrl + f` in the arbitrator or other Haveno instance to open the Filter window.
2. Enter a developer private key from the previous steps and click "Add Filter" to register.

> [!note]
> If all seed nodes are restarted at the same time, arbitrators and the filter object will become unregistered and will need to be re-registered.

## Start users for testing

Start user1 on Monero's mainnet using `make user1-desktop-mainnet` or Monero's stagenet using `make user1-desktop-stagenet`.

Similarly, start user2 on Monero's mainnet using `make user2-desktop-mainnet` or Monero's stagenet using `make user2-desktop-stagenet`.

Test trades among the users and arbitrator.

## Build Haveno installers for distribution

For mainnet, first modify [package.gradle](https://github.com/haveno-dex/haveno/blob/aeb0822f9fc72bd5a0e23d0c42c2a8f5f87625bb/desktop/package/package.gradle#L252) to `--arguments --baseCurrencyNetwork=XMR_MAINNET`.

Then follow these instructions: https://github.com/haveno-dex/haveno/blob/master/desktop/package/README.md.

## Send alerts to update the application

Publish alerts from an upgraded client so they include the metadata signature.
Upgraded clients ignore legacy alerts until they are republished; older clients
can still read alerts published by upgraded clients. The signature binds the
message, update flags, version, publisher key, and extra data.

<b>Enable in-app update verification (one-time, forks only)</b>

The base Haveno repo pins no release signers, so the in-app updater performs no verification and directs users to download and verify manually. A fork enables verification by pinning its own signing key. `<FINGERPRINT>` below is the signer's full 40 hex character primary-key fingerprint, uppercase and without spaces (see `gpg --fingerprint`, e.g. `1DC3C8C4316A698AC494039CF5B84436F379A1C6`).

1. Bundle the public key with the app:
   `gpg --armor --export <FINGERPRINT> > desktop/src/main/resources/keys/<FINGERPRINT>.asc`
2. Pin the fingerprint: add `<FINGERPRINT>` to `PINNED_SIGNING_KEY_FINGERPRINTS` in [HavenoInstaller.java](https://github.com/haveno-dex/haveno/blob/master/desktop/src/main/java/haveno/desktop/main/overlays/windows/downloadupdate/HavenoInstaller.java) (see [keys/README.md](https://github.com/haveno-dex/haveno/blob/master/desktop/src/main/resources/keys/README.md)).

The bundled key is the trust anchor: the app only accepts an installer whose signature was made by a pinned key, so a compromised download host cannot substitute its own key, signature, and installer.

<b>Upload updated installers for download (per release)</b>

Sign each installer with the pinned key and upload the following to `https://<domain>/downloads/<version>/`:
* the installers: `Haveno-<version>.dmg` (macOS), plus the `.deb`/`.rpm` (Linux) and `.exe` (Windows) files.
* a detached signature for each installer, e.g. `gpg --detach-sign --armor Haveno-<version>.dmg` produces `Haveno-<version>.dmg.asc`.
* `signingkey.asc` containing the signer's full fingerprint, matching a pinned key: `echo <FINGERPRINT> > signingkey.asc`.
* `Haveno-<version>.jar.txt`, the hash of the bundled jar.

<b>Set the mandatory minimum version for trading (optional)</b>

If applicable, update the mandatory minimum version for trading, by entering `ctrl + f` to open the Filter window, enter a private key with developer privileges, and enter the minimum version (e.g. 1.0.19) in the field labeled "Min. version required for trading".

<b>Send update alert</b>

Enter `ctrl + m` to open the window to send an update alert.

Enter a private key which is registered to send alerts.

Enter the alert message and new version number, then click the button to send the notification.

## Manually sign payment accounts as the arbitrator

Arbitrators can manually sign payment accounts. First open the desktop UI.

### Sign payment account after trade is completed

1. Go to Portfolio > History > open trade details > click 'DETAIL DATA' button.
2. Copy the `<witness hash>,<pub key hash>` string for the buyer or seller.
3. Go to Account > `ctrl + i` > `ctrl + p`.
5. Paste the buyer or seller's `<witness hash>,<pub key hash>` string.
6. Click the "Import unsigned account age witness" button to confirm.

### Sign payment account from dispute

1. Go to Account > `ctrl + i` > `ctrl + s`.
2. Select payment accounts to sign from disputes.

### Sign unsigned witness pub keys

1. Go to Account > `ctrl + i` > `ctrl + o`.

## Other tips

* If a dispute does not open properly, try manually reopening the dispute with a keyboard shortcut: `ctrl + o`.
* To send a private notification to a peer: click the user icon and enter `alt + r`. Enter a private key which is registered to send private notifications.
