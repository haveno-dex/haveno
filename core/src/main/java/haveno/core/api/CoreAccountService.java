/*
 * This file is part of Bisq.
 *
 * Bisq is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Bisq is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Bisq. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.core.api;

import static com.google.common.base.Preconditions.checkState;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import haveno.common.app.Log;
import haveno.common.config.Config;
import haveno.common.crypto.IncorrectPasswordException;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.KeyStorage;
import haveno.common.file.FileUtil;
import haveno.common.persistence.PersistenceManager;
import haveno.common.util.Utilities;
import haveno.common.util.ZipUtils;
import haveno.core.locale.Res;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.network.p2p.network.TorMode;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;

/**
 * Manages the account state. A created account must have a password which encrypts
 * all persistence in the PersistenceManager. As a result, opening the account requires
 * a correct password to be passed in to deserialize the account properties that are
 * persisted. It is possible to persist the objects without a password (legacy).
 *
 * Backup and restore flushes the persistence objects in the app folder and sends or
 * restores a zip stream.
 */
@Singleton
@Slf4j
public class CoreAccountService {

    private final Config config;
    private final KeyStorage keyStorage;
    private final KeyRing keyRing;

    @Getter
    private volatile String password;
    @Getter
    private volatile boolean passwordRecoveryRequired;
    public enum PasswordChangeTarget { WALLETS, CONNECTIONS }
    private final Map<PasswordChangeTarget, BiConsumer<String, String>> passwordChangeHandlers = new EnumMap<>(PasswordChangeTarget.class);
    private boolean persistedDataRead;
    private volatile boolean isShutDownStarted;
    private CompletableFuture<Void> accountOperationCompletion = CompletableFuture.completedFuture(null);
    private List<AccountServiceListener> listeners = new ArrayList<AccountServiceListener>();
    private List<String> passwordChangeRetainedBackups = List.of();

    private final ReentrantLock accountLock = new ReentrantLock(); // account operations must not interleave, e.g. an open or restore during a delete
    private volatile boolean restartPending; // set by delete and restore, after which this instance serves no further account operations

    @Inject
    public CoreAccountService(Config config,
                              KeyStorage keyStorage,
                              KeyRing keyRing) {
        this.config = config;
        this.keyStorage = keyStorage;
        this.keyRing = keyRing;
    }

    public void addListener(AccountServiceListener listener) {
        synchronized (listeners) {
            listeners.add(listener);
        }
    }

    public boolean removeListener(AccountServiceListener listener) {
        synchronized (listeners) {
            return listeners.remove(listener);
        }
    }

    public boolean accountExists() {
        return keyStorage.hasAccountFiles();
    }

    // older releases lowercased XMR_MAINNET with the system locale, giving a dotless i in Turkish and Azerbaijani
    public void checkForLegacyMainnetData() throws IOException {
        if (!config.baseCurrencyNetwork.isMainnet()) return;
        Path root = config.appDataDir.toPath();
        String legacyName = "xmr_ma\u0131nnet";
        List<Path> legacyDirs;
        try {
            legacyDirs = List.of(root.resolve(legacyName));
        } catch (InvalidPathException e) {
            // the native filename encoding cannot represent dotless i, so match the UTF-8 or ISO-8859-9 names of older releases as decoded here
            Charset jnu = Charset.forName(System.getProperty("sun.jnu.encoding"), Charset.defaultCharset());
            List<String> names = List.of(new String(legacyName.getBytes(StandardCharsets.UTF_8), jnu), new String(legacyName.getBytes(Charset.forName("ISO-8859-9")), jnu));
            try (var entries = Files.list(root)) {
                legacyDirs = entries.filter(path -> names.contains(path.getFileName().toString())).toList();
            }
        }

        // append "." to force a filesystem check even when Windows Path.equals folds i and dotless i
        Path current = config.storageDir.toPath().getParent();
        for (Path legacy : legacyDirs) {
            if (Files.notExists(legacy) || Files.isSameFile(legacy, current.resolve("."))) continue;
            for (String name : List.of("keys", "wallet", "db")) {
                Path dir = legacy.resolve(name);
                if (Files.notExists(dir)) continue;
                try (var files = Files.list(dir)) {
                    if (files.findAny().isPresent()) throw new IllegalStateException(Res.get("startup.legacyMainnetData", config.appDataDir));
                }
            }
        }
    }

    public boolean isAccountOpen() {
        return keyRing.isUnlocked() && keyStorage.allKeyFilesExist();
    }

    public void checkAccountOpen() {
        checkState(isAccountOpen(), "Account not open");
        checkPasswordRecovery();
    }

    private void checkNotRestarting() {
        if (restartPending) throw new IllegalStateException("Restarting after the account was deleted or restored");
    }

    private void lockAccount() {
        accountLock.lock();
        try {
            checkNotRestarting();
        } catch (IllegalStateException e) {
            accountLock.unlock();
            throw e;
        }
    }

    public void createAccount(String password) {
        createAccount(password, null);
    }

    /** Create the account, first creating its main wallet when given, so a failed wallet creation leaves no account. */
    public void createAccount(String password, @Nullable Runnable createWallet) {
        lockAccount();
        try {
            if (accountExists()) throw new IllegalStateException("Cannot create account if account already exists");
            if ("".equals(password)) password = null;
            if (password == null && config.passwordRequired) throw new IllegalArgumentException("A password is required to create an account");
            this.password = password; // wallets are encrypted with the account password
            try {
                synchronized (listeners) {
                    for (AccountServiceListener listener : new ArrayList<>(listeners)) listener.onAccountCreating();
                }
                if (createWallet != null) createWallet.run();
            } catch (Throwable e) {
                this.password = null;
                throw e;
            }
            keyRing.generateKeys(password);
            synchronized (listeners) {
                for (AccountServiceListener listener : new ArrayList<>(listeners)) listener.onAccountCreated();
            }
        } finally {
            accountLock.unlock();
        }
    }

    public void openAccount(String password) throws IncorrectPasswordException {
        lockAccount();
        try {
            if (!accountExists()) throw new IllegalStateException("Cannot open account if account does not exist");
            keyStorage.checkKeyFiles();
            checkPasswordRecovery();
            if ("".equals(password)) password = null;
            if (keyRing.isUnlocked()) keyStorage.verifyPassword(keyRing.getSymmetricKey(), password);
            if (keyRing.unlockKeys(password, false)) {
                this.password = password;
                synchronized (listeners) {
                    for (AccountServiceListener listener : new ArrayList<>(listeners)) listener.onAccountOpened();
                }
            } else {
                throw new IllegalStateException("keyRing.unlockKeys() returned false, that should never happen");
            }
        } finally {
            accountLock.unlock();
        }
    }

    public List<String> changePassword(String oldPassword, String newPassword) {
        lockAccount();
        CompletableFuture<Void> completion = null;
        try {
            if (!isAccountOpen()) throw new IllegalStateException("Cannot change password on unopened account");
            checkPasswordRecovery();
            List<BiConsumer<String, String>> handlers;
            synchronized (this) {
                if (isShutDownStarted || !persistedDataRead || passwordChangeHandlers.size() != PasswordChangeTarget.values().length) {
                    throw new IllegalStateException("Wait until account services finish initializing and are not shutting down");
                }
                handlers = new ArrayList<>(passwordChangeHandlers.values());
                completion = new CompletableFuture<>();
                accountOperationCompletion = completion;
            }
            if ("".equals(oldPassword)) oldPassword = null; // normalize to null
            if ("".equals(newPassword)) newPassword = null;
            if (!StringUtils.equals(this.password, oldPassword)) throw new IllegalStateException("Incorrect password");
            if (newPassword != null && newPassword.length() < 8) throw new IllegalStateException("Password must be at least 8 characters");
            if (StringUtils.equals(oldPassword, newPassword)) return List.of();
            passwordChangeRetainedBackups = List.of();
            log.info("Changing account password");
            long startTime = System.currentTimeMillis();

            // validate and serialize the replacement before changing any passwords
            byte[] keyStore = keyStorage.preparePasswordChange(oldPassword, newPassword);
            try {
                for (BiConsumer<String, String> handler : handlers) handler.accept(oldPassword, newPassword);
                keyStorage.commitPasswordChange(keyStore);
                this.password = newPassword;
            } catch (Throwable e) {
                requirePasswordRecovery();
                synchronized (listeners) {
                    for (AccountServiceListener listener : new ArrayList<>(listeners)) {
                        try {
                            listener.onPasswordChangeFailed();
                        } catch (Throwable notificationError) {
                            if (e != notificationError) e.addSuppressed(notificationError);
                        }
                    }
                }
                if (e instanceof Error) throw (Error) e;
                throw new IllegalStateException("Password change did not finish. Keep both passwords. Close Haveno and use password recovery before continuing; see docs/password-recovery.md. Cause: "
                        + ExceptionUtils.getRootCauseMessage(e), e);
            }
            try {
                Exception cleanupFailure = null;
                synchronized (listeners) {
                    for (AccountServiceListener listener : new ArrayList<>(listeners)) {
                        try {
                            listener.onPasswordChanged(oldPassword, newPassword);
                        } catch (Exception e) {
                            if (cleanupFailure == null) cleanupFailure = e;
                            else if (cleanupFailure != e) cleanupFailure.addSuppressed(e);
                        }
                    }
                }
                try {
                    keyStorage.finishPasswordChange(keyRing, newPassword, Arrays.asList(oldPassword, newPassword));
                } catch (Exception e) {
                    if (cleanupFailure == null) cleanupFailure = e;
                    else if (cleanupFailure != e) cleanupFailure.addSuppressed(e);
                }
                if (cleanupFailure != null) throw cleanupFailure;
            } catch (Exception e) {
                throw new IllegalStateException("Password changed successfully, but backup cleanup failed. "
                        + "Use the new password. Older backups may still be accessible with a previous or unset password. Cause: "
                        + ExceptionUtils.getRootCauseMessage(e), e);
            }
            log.info("Done changing account password in {} ms", System.currentTimeMillis() - startTime);
            return passwordChangeRetainedBackups;
        } finally {
            accountLock.unlock();
            // shutdown may proceed after success or failure, once all account work has finished
            if (completion != null) completion.complete(null);
        }
    }

    public void onWalletBackupsRetained(List<String> backups) {
        passwordChangeRetainedBackups = List.copyOf(backups);
    }

    public void requirePasswordRecovery() {
        passwordRecoveryRequired = true;
    }

    public void checkPasswordRecovery() {
        if (passwordRecoveryRequired) throw new IllegalStateException("Close Haveno and use password recovery with both passwords before continuing; see docs/password-recovery.md");
    }

    // startup callbacks run on the user thread and must not wait for account backups
    public synchronized void addPasswordChangeHandler(PasswordChangeTarget target, BiConsumer<String, String> handler) {
        passwordChangeHandlers.put(target, handler);
    }

    public synchronized void onPersistedDataRead() {
        persistedDataRead = true;
    }

    public synchronized CompletableFuture<Void> onShutDownStarted() {
        isShutDownStarted = true;
        return accountOperationCompletion;
    }

    public void verifyPassword(String password) throws IncorrectPasswordException {
        if (!StringUtils.equals(this.password, password)) {
            throw new IncorrectPasswordException("Incorrect password");
        }
    }

    public void closeAccount() {
        lockAccount();
        try {
            if (!isAccountOpen()) throw new IllegalStateException("Cannot close unopened account");
            keyRing.lockKeys(); // closed account means the keys are locked
            synchronized (listeners) {
                for (AccountServiceListener listener : new ArrayList<>(listeners)) listener.onAccountClosed();
            }
        } finally {
            accountLock.unlock();
        }
    }

    public void withAccountBackup(Runnable backup) {
        lockAccount();
        try {
            checkBackupAllowed();
            backup.run();
        } finally {
            accountLock.unlock();
        }
    }

    private void checkBackupAllowed() {
        if (!accountExists()) throw new IllegalStateException("Cannot backup non existing account");
        if (passwordRecoveryRequired) throw new IllegalStateException("Close Haveno and copy the complete data directory before using password recovery.");
    }

    // The api and pairing keys of every network in the data directory: whoever holds one can serve its address.
    public List<File> getApiAndPairingHiddenServiceDirs() {
        File[] networkDirs = config.appDataDir.listFiles();
        checkState(networkDirs != null, "Cannot list " + config.appDataDir);
        return Arrays.stream(networkDirs).map(dir -> new File(dir, config.torDir.getName()))
                .flatMap(torDir -> Stream.of(TorMode.getApiHiddenServiceDir(torDir), TorMode.getPairingHiddenServiceDir(torDir))).toList();
    }

    // TODO: share common code with BackupView to backup
    public void backupAccount(int bufferSize, Consumer<InputStream> consume, Consumer<Exception> error) {
        new Thread(() -> { // off the user thread, which must not block on flushing, closing wallets and the transfer
            accountLock.lock(); // one backup at a time, since flushing, closing and reopening the account must not interleave
            try {
                checkNotRestarting();
                checkBackupAllowed();
                List<File> apiAndPairingDirs = getApiAndPairingHiddenServiceDirs(); // read before the account closes, so a failure leaves it open

                // flush all known persistence objects to disk before locking the keys: encrypted stores
                // skip writes while the key ring is locked, which would silently back up stale files
                CountDownLatch flushed = new CountDownLatch(1);
                PersistenceManager.flushAllDataToDiskAtBackup(flushed::countDown);
                if (!flushed.await(2, TimeUnit.MINUTES)) throw new IllegalStateException("Timed out waiting for persistence to flush before backup");

                // Needed to unlock haveno_XMR.keys
                var accountWasOpen = isAccountOpen();
                if (accountWasOpen)
                    closeAccount();

                File dataDir = new File(config.appDataDir.getPath());
                PipedInputStream pipe = new PipedInputStream(bufferSize); // pipe the serialized account object to stream which will be read by the consumer
                PipedOutputStream out = new PipedOutputStream(pipe);
                log.info("Zipping directory " + dataDir);

                // exclude monero binaries so they're reinstalled with permissions and the api hidden service keys which identify this installation
                List<File> excludedFiles = new ArrayList<>(Arrays.asList(
                        new File(XmrWalletService.getMoneroWalletRpcPath()),
                        new File(XmrLocalNode.getMonerodPath()),
                        TorMode.getApiHiddenServiceDir(config.torDir)
                ));
                excludedFiles.addAll(apiAndPairingDirs);

                Thread zipThread = new Thread(() -> {
                    try {
                        ZipUtils.zipDirToStream(dataDir, out, bufferSize, excludedFiles);
                    } catch (Exception ex) {
                        error.accept(ex);
                    }
                });
                zipThread.start();

                // reopen the account when the consumer closes the stream, so completion is reported only once the account is usable
                AtomicBoolean reopened = new AtomicBoolean();
                InputStream in = new FilterInputStream(pipe) {
                    @Override
                    public void close() throws IOException {
                        super.close(); // unblocks the zip thread if the consumer stopped reading early
                        if (!reopened.compareAndSet(false, true)) return;
                        try {
                            zipThread.join(); // reopen only once the zip has read its last file, not concurrently with it
                            if (accountWasOpen) openAccount(password);
                        } catch (Exception e) {
                            throw new IOException("Failed to reopen account after backup", e);
                        }
                    }
                };
                try {
                    consume.accept(in);
                } finally {
                    in.close();
                }
            } catch (Exception err) {
                error.accept(err);
            } finally {
                accountLock.unlock();
            }
        }, "BackupAccount").start();
    }

    public void withWalletRestore(Runnable restore, Runnable onShutdown) {
        lockAccount();
        CompletableFuture<Void> completion = null;
        try {
            checkAccountOpen();
            synchronized (this) {
                if (isShutDownStarted || !persistedDataRead) {
                    throw new IllegalStateException("Wait until account services finish initializing and are not shutting down");
                }
                completion = new CompletableFuture<>();
                accountOperationCompletion = completion;
            }
            restore.run();
            restartPending = true;
            synchronized (listeners) {
                for (AccountServiceListener listener : new ArrayList<>(listeners)) listener.onWalletRestored(onShutdown);
            }
        } finally {
            accountLock.unlock();
            if (completion != null) completion.complete(null);
        }
    }

    public void restoreAccount(InputStream inputStream, int bufferSize, Runnable onShutdown) throws Exception {
        lockAccount();
        try {
            if (accountExists()) throw new IllegalStateException("Cannot restore account if there is an existing account");
            File dataDir = new File(config.appDataDir.getPath());
            ZipUtils.unzipToDir(dataDir, inputStream, bufferSize, entryName -> {
                boolean skip = isNonAccountEntry(entryName);
                if (skip) log.info("Skipping installation file during account restore: {}", entryName);
                return skip;
            });
            restartPending = true;
            synchronized (listeners) {
                for (AccountServiceListener listener : new ArrayList<>(listeners)) listener.onAccountRestored(onShutdown);
            }
        } finally {
            accountLock.unlock();
        }
    }

    // tor runtime files of any network, which a tor started before login may be using, and the api hidden service keys which identify this installation
    private static boolean isTorRuntimeEntry(String entryName) {
        return entryName.matches("(?i)[^/]+/tor/(?!hiddenservice/).*") || entryName.matches("(?i)[^/]+/tor/hiddenservice/" + TorMode.API_HIDDEN_SERVICE_NAME + "/.*"); // case-insensitive for case-insensitive filesystems
    }

    private boolean isNonAccountEntry(String entryName) {
        // filesystems fold or ignore characters outside printable ASCII in ways lowercasing cannot predict, so names
        // beside the installation files at the data dir root must be ASCII
        if (!entryName.split("/", 2)[0].chars().allMatch(c -> c >= ' ' && c < 0x7f)) return true;
        // Windows aliases path components with leading spaces or trailing dots and spaces
        if (Utilities.isWindows() && Arrays.stream(entryName.split("/"))
                .anyMatch(name -> name.startsWith(" ") || name.endsWith(" ") || name.endsWith("."))) return true;
        if (isTorRuntimeEntry(entryName)) return true;

        // preserve custom installation configuration as well as the default configuration
        File restoredFile = new File(config.appDataDir, entryName);
        String restoredPath = restoredFile.toPath().toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
        for (File file : Arrays.asList(config.configFile, config.torrcFile,
                new File(config.appDataDir, "haveno.properties"), new File(config.appDataDir, "monero-wallet-rpc"),
                new File(config.appDataDir, "monero-wallet-rpc.exe"), new File(config.appDataDir, "monerod"), new File(config.appDataDir, "monerod.exe"))) {
            if (file == null) continue;
            String runtimePath = file.toPath().toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
            if (restoredPath.equals(runtimePath) || restoredPath.startsWith(runtimePath + File.separator)) return true;
            try {
                // existing files can also be reached through short names or filesystem links
                if (restoredFile.exists() && file.exists() && Files.isSameFile(restoredFile.toPath(), file.toPath())) return true;
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot resolve account restore entry " + entryName, e);
            }
        }
        return false;
    }

    public void deleteAccount(Runnable onShutdown) {
        lockAccount();
        try {
            try {
                if (isAccountOpen()) closeAccount();

                // Log files are locked on Windows so we need to release them. Logging resumes on automatic restart
                Log.stopFileLogging();

                File dataDir = new File(config.appDataDir.getPath()); // TODO (woodser): deleting directory after gracefulShutdown() so services don't throw when they try to persist (e.g. XmrTxProofService), but gracefulShutdown() should honor read-only shutdown
                FileUtil.deleteDirectory(dataDir, TorMode.getApiHiddenServiceDir(config.torDir), false); // keep the api onion so remote clients can reconnect
            } catch (Exception err) {
                throw new RuntimeException(err);
            } finally {

                // restart after deleting so the reply to a remote client is not raced by the shutdown, even if deleting failed partway
                restartPending = true;
                synchronized (listeners) {
                    for (AccountServiceListener listener : new ArrayList<>(listeners)) listener.onAccountDeleted(onShutdown);
                }
            }
        } finally {
            accountLock.unlock();
        }
    }
}
