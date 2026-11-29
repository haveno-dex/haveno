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

package haveno.core.crypto;

import com.google.protobuf.ByteString;
import com.google.inject.Injector;
import haveno.common.UserThread;
import haveno.common.config.Config;
import haveno.common.crypto.IncorrectPasswordException;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.KeyStorage;
import haveno.common.file.FileUtil;
import haveno.common.persistence.PersistenceManager;
import haveno.common.setup.CommonSetup;
import haveno.common.util.Utilities;
import haveno.core.api.AccountServiceListener;
import haveno.core.api.CoreAccountService;
import haveno.core.api.XmrConnectionService;
import haveno.core.app.HavenoExecutable;
import haveno.core.offer.OpenOfferManager;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.Trade;
import haveno.core.trade.TradeManager;
import haveno.core.user.Preferences;
import haveno.core.util.RecoverPassword;
import haveno.core.xmr.model.EncryptedConnectionList;
import haveno.core.xmr.setup.MoneroWalletRpcManager;
import haveno.core.xmr.wallet.XmrWalletBase;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.core.xmr.wallet.WalletPasswordChange;
import monero.common.MoneroError;
import monero.common.MoneroUtils;
import monero.daemon.model.MoneroNetworkType;
import monero.wallet.MoneroWalletFull;
import monero.wallet.MoneroWalletRpc;
import monero.wallet.model.MoneroWalletConfig;
import org.junit.jupiter.api.Assumptions;
import monero.common.MoneroRpcConnection;
import monero.common.TaskLooper;
import monero.wallet.MoneroWallet;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.bitcoinj.crypto.KeyCrypterScrypt;
import org.bouncycastle.crypto.params.KeyParameter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.Map;
import java.lang.reflect.Method;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.withSettings;

public class EncryptionTest extends AbstractAccountTest {

    @Test
    public void testRestorePreservesInstallationFilesAndRestoresAccountData() throws Exception {
        Path restoreDir = Files.createDirectory(dir.toPath().resolve("restore"));
        Path customConfig = Files.writeString(restoreDir.resolve("custom.conf"), "");
        Path torrc = Files.writeString(restoreDir.resolve("custom-torrc"), "# trusted");
        Config config = new Config("--appDataDir=" + restoreDir, "--configFile=" + customConfig, "--torrcFile=" + torrc);
        CoreAccountService account = new CoreAccountService(config, mock(KeyStorage.class), mock(KeyRing.class));
        Path binary = Files.writeString(restoreDir.resolve("monero-wallet-rpc"), "trusted binary");
        Files.createLink(restoreDir.resolve("binary-alias"), binary);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (String name : List.of("monero-wallet-rpc", "MONERO-WALLET-RPC.EXE", "monerod/child", "MONEROD.EXE",
                    "./haveno.properties", "xmr_mainnet/../haveno.properties/child", "custom.conf", "custom-torrc",
                    "binary-alias", "monero-wallet-rpc.exe.", "haveno.properties..", " haveno.properties", "custom.conf.", "custom.conf ", "xmr_mainnet/tor./torrc",
                    "haveno.propertie\u017f", "have\u200cno.properties", "cu\u017ftom.conf", "xmr_mainnet/keys/key", "xmr_mainnet/wallet/haveno_XMR.keys", "xmr_mainnet/wallet/xmr_trade_caf\u00e9_1.keys", "xmr_mainnet/db/UserPayload",
                    "xmr_mainnet/tor/torrc", "xmr_mainnet/tor/hiddenservice/private_key")) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write("restored".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        try (var utilities = mockStatic(Utilities.class, CALLS_REAL_METHODS)) {
            utilities.when(Utilities::isWindows).thenReturn(true);
            account.restoreAccount(new ByteArrayInputStream(bytes.toByteArray()), 1024, () -> {});
        }
        assertEquals("trusted binary", Files.readString(binary));
        assertEquals("", Files.readString(customConfig));
        assertEquals("# trusted", Files.readString(torrc));
        // listed rather than probed by name, since Windows rejects or aliases some of the excluded names
        assertEquals(Set.of("binary-alias", "custom-torrc", "custom.conf", "monero-wallet-rpc", "xmr_mainnet"), fileNames(restoreDir));
        assertEquals(Set.of("db", "keys", "tor", "wallet"), fileNames(restoreDir.resolve("xmr_mainnet")));
        assertEquals(Set.of("hiddenservice"), fileNames(restoreDir.resolve("xmr_mainnet/tor")));
        for (String name : List.of("xmr_mainnet/keys/key", "xmr_mainnet/wallet/haveno_XMR.keys", "xmr_mainnet/wallet/xmr_trade_caf\u00e9_1.keys", "xmr_mainnet/db/UserPayload", "xmr_mainnet/tor/hiddenservice/private_key")) {
            assertEquals("restored", Files.readString(restoreDir.resolve(name)));
        }
    }

    private static Set<String> fileNames(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(path -> path.getFileName().toString()).collect(Collectors.toSet());
        }
    }

    @Test
    public void testRestorePreservesInstallationFilesAtRenamedLogDestinations() throws Exception {
        Path restoreDir = Files.createDirectory(dir.toPath().resolve("restore"));
        Path networkDir = Files.createDirectory(restoreDir.resolve("xmr_mainnet"));
        Path customConfig = Files.writeString(restoreDir.resolve("haveno.backup.log"), "# trusted config");
        Path torrc = Files.writeString(networkDir.resolve("haveno.backup.log"), "# trusted torrc");
        Config config = new Config("--appDataDir=" + restoreDir, "--configFile=" + customConfig, "--torrcFile=" + torrc);
        CoreAccountService account = new CoreAccountService(config, mock(KeyStorage.class), mock(KeyRing.class));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (String name : List.of("haveno.log", "xmr_mainnet/haveno.log", "logs/haveno.log", "xmr_mainnet/keys/key")) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write("restored".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        account.restoreAccount(new ByteArrayInputStream(bytes.toByteArray()), 1024, () -> {});
        assertEquals("# trusted config", Files.readString(customConfig));
        assertEquals("# trusted torrc", Files.readString(torrc));
        assertEquals("restored", Files.readString(restoreDir.resolve("logs/haveno.backup.log")));
        assertEquals("restored", Files.readString(networkDir.resolve("keys/key")));
    }

    @Test
    public void testSetChangeAndRemovePassword() throws Exception {
        CoreAccountService account = account(null);
        List<String> seen = new ArrayList<>();
        account.addListener(new AccountServiceListener() {
            @Override
            public void onPasswordChanged(String oldPassword, String newPassword) {
                assertEquals(newPassword, account.getPassword());
                seen.add(newPassword);
            }
        });
        account.changePassword(null, "first-password");
        assertEquals("first-password", account("first-password").getPassword());
        account.changePassword("first-password", "second-password");
        assertEquals("second-password", account("second-password").getPassword());
        account.changePassword("second-password", "");
        assertNull(account(null).getPassword());
        assertEquals(Arrays.asList("first-password", "second-password", null), seen);
    }

    @Test
    public void testInvalidPasswordsAreRejectedBeforeParticipants() throws Exception {
        CoreAccountService account = account(null);
        AccountServiceListener listener = mock(AccountServiceListener.class);
        account.addListener(listener);
        assertThrows(IllegalStateException.class, () -> account.changePassword("wrong-password", "new-password"));
        assertThrows(IllegalStateException.class, () -> account.changePassword(null, "short"));
        assertThrows(IllegalArgumentException.class, () -> account.changePassword(null, "password-\u00e9"));
        verify(listener, never()).onPasswordChanged(any(), any());
        assertNull(account(null).getPassword());
    }

    @Test
    public void testReopeningAccountVerifiesPassword() throws Exception {
        CoreAccountService account = account("");
        assertThrows(IncorrectPasswordException.class, () -> account.openAccount("wrong-password"));
        assertNull(account.getPassword());
        account.closeAccount();
        account.openAccount("");
        assertNull(account.getPassword());
    }

    @Test
    public void testFailedChangeRequiresOfflineRecoveryWithoutRollback() throws Exception {
        CoreAccountService account = account(null);
        AtomicReference<String> actual = new AtomicReference<>();
        account.addPasswordChangeHandler(CoreAccountService.PasswordChangeTarget.WALLETS,
                (oldPassword, newPassword) -> actual.set(newPassword));
        account.addPasswordChangeHandler(CoreAccountService.PasswordChangeTarget.CONNECTIONS,
                (oldPassword, newPassword) -> { throw new IllegalStateException("injected failure"); });
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> account.changePassword(null, "new-password"));
        assertTrue(error.getMessage().contains("password recovery"));
        assertTrue(account.isPasswordRecoveryRequired());
        assertEquals("new-password", actual.get());
        assertNull(account.getPassword());
        assertNull(account(null).getPassword());
        assertThrows(IllegalStateException.class, account::checkPasswordRecovery);
        assertThrows(IllegalStateException.class, () -> account.changePassword(null, "another-password"));
        assertThrows(IllegalStateException.class, () -> account.withAccountBackup(() -> { throw new AssertionError("export ran"); }));
        assertEquals("new-password", actual.get());
    }

    @Test
    public void testLoginReportsRecoveryFailureThroughItsFuture() throws Exception {
        CoreAccountService account = mock(CoreAccountService.class);
        doReturn(true).when(account).accountExists();
        IllegalStateException failure = new IllegalStateException("Account key cannot be loaded");
        doThrow(failure).when(account).openAccount(null);
        HavenoExecutable executable = mock(HavenoExecutable.class, CALLS_REAL_METHODS);
        setField(HavenoExecutable.class, executable, "accountService", account);
        Method login = HavenoExecutable.class.getDeclaredMethod("loginAccount");
        login.setAccessible(true);
        CompletableFuture<?> result = (CompletableFuture<?>) login.invoke(executable);
        assertSame(failure, assertThrows(CompletionException.class, result::join).getCause());
    }

    @Test
    public void testKeystoreCommitFailureRequiresRecovery() throws Exception {
        KeyStorage failing = spy(keyStorage);
        doThrow(new IllegalStateException("injected disk failure")).when(failing).commitPasswordChange(any());
        CoreAccountService account = new CoreAccountService(null, failing, new KeyRing(keyStorage));
        account.openAccount(null);
        ready(account);
        AtomicReference<String> walletPassword = new AtomicReference<>();
        account.addPasswordChangeHandler(CoreAccountService.PasswordChangeTarget.WALLETS,
                (oldPassword, newPassword) -> walletPassword.set(newPassword));
        assertThrows(IllegalStateException.class, () -> account.changePassword(null, "new-password"));
        assertEquals("new-password", walletPassword.get());
        assertTrue(account.isPasswordRecoveryRequired());
        assertNull(account(null).getPassword());
    }

    @Test
    public void testBackupCleanupFailureLeavesNewPasswordUsable() throws Exception {
        KeyStorage failing = spy(keyStorage);
        doThrow(new IllegalStateException("backup is read-only")).when(failing).finishPasswordChange(any(), any(), any());
        CoreAccountService account = new CoreAccountService(null, failing, new KeyRing(keyStorage));
        account.openAccount(null);
        ready(account);
        AccountServiceListener listener = mock(AccountServiceListener.class);
        account.addListener(listener);
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> account.changePassword(null, "new-password"));
        assertTrue(error.getMessage().contains("Password changed successfully"));
        assertFalse(account.isPasswordRecoveryRequired());
        assertEquals("new-password", account.getPassword());
        assertEquals("new-password", account("new-password").getPassword());
        assertThrows(IncorrectPasswordException.class, () -> account(null));
        verify(listener).onPasswordChanged(null, "new-password");
        verify(listener, never()).onPasswordChangeFailed();
    }

    @Test
    public void testAbsentWalletBackupsSurviveFailedAndSuccessfulChanges() throws Exception {
        CoreAccountService account = account(null);
        walletService(account);
        Path backups = Files.createDirectories(walletDir.toPath().resolve("backup/backups_haveno_XMR_keys"));
        Path oldWallet = Files.writeString(backups.resolve("old_haveno_XMR.keys"), "old wallet keys");
        account.addPasswordChangeHandler(CoreAccountService.PasswordChangeTarget.CONNECTIONS,
                (oldPassword, newPassword) -> { throw new IllegalStateException("injected failure"); });
        assertThrows(IllegalStateException.class, () -> account.changePassword(null, "new-password"));
        assertTrue(Files.exists(oldWallet));

        CoreAccountService restarted = account(null);
        walletService(restarted);
        Path abandoned = dir.toPath().resolve(".haveno-write-abandoned.tmp");
        Files.copy(dir.toPath().resolve("sym.p12"), abandoned);
        AccountServiceListener listener = mock(AccountServiceListener.class);
        restarted.addListener(listener);
        List<String> retained = restarted.changePassword(null, "new-password");
        assertTrue(retained.contains("backups_haveno_XMR_keys"));
        assertFalse(restarted.isPasswordRecoveryRequired());
        assertTrue(Files.exists(oldWallet));
        assertFalse(Files.exists(abandoned));
        verify(listener).onPasswordChanged(null, "new-password");
        assertEquals("new-password", account("new-password").getPassword());
    }

    @Test
    public void testServicesMustBeReadyBeforePasswordWrites() throws Exception {
        CoreAccountService account = account(null);
        setField(CoreAccountService.class, account, "persistedDataRead", false);
        assertThrows(IllegalStateException.class, () -> account.changePassword(null, "new-password"));
        assertFalse(account.isPasswordRecoveryRequired());
        account.onPersistedDataRead();
        assertTrue(account.onShutDownStarted().isDone());
        assertThrows(IllegalStateException.class, () -> account.changePassword(null, "new-password"));
        assertFalse(account.isPasswordRecoveryRequired());
    }

    @Test
    public void testStartupCallbacksDoNotWaitForAccountBackup() throws Exception {
        CoreAccountService account = new CoreAccountService(null, keyStorage, new KeyRing(keyStorage));
        account.openAccount(null);
        accounts.add(account);
        List<String> changed = new ArrayList<>();
        account.addPasswordChangeHandler(CoreAccountService.PasswordChangeTarget.WALLETS,
                (oldPassword, newPassword) -> changed.add("wallets"));
        CountDownLatch backupStarted = new CountDownLatch(1);
        CompletableFuture<Void> startup = CompletableFuture.runAsync(() -> {
            try {
                assertTrue(backupStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            account.addPasswordChangeHandler(CoreAccountService.PasswordChangeTarget.CONNECTIONS,
                    (oldPassword, newPassword) -> changed.add("connections"));
            account.onPersistedDataRead();
        });
        try {
            account.withAccountBackup(() -> {
                backupStarted.countDown();
                assertDoesNotThrow(() -> startup.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                assertTrue(changed.isEmpty());
                assertNull(account.getPassword());
            });
        } finally {
            backupStarted.countDown();
            startup.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }

        account.changePassword(null, "new-password");
        assertEquals(List.of("wallets", "connections"), changed);
        assertEquals("new-password", account.getPassword());
    }

    @Test
    public void testShutdownWaitsForWalletPasswordsAndBackupCleanup() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        MoneroWallet mainWallet = mockWallet();
        MoneroWallet tradeWallet = mockWallet();
        Files.createFile(walletDir.toPath().resolve("haveno_XMR.keys"));
        Files.createFile(walletDir.toPath().resolve("trade.keys"));
        setField(XmrWalletBase.class, service, "wallet", mainWallet);
        Trade trade = mock(Trade.class);
        doReturn("trade").when(trade).getWalletName();
        doReturn(List.of(trade)).when(HavenoUtils.tradeManager).getAllTrades();
        doAnswer(invocation -> {
            service.changeWalletPassword("trade", tradeWallet, "new-password", true);
            return null;
        }).when(trade).changeWalletPassword(any());

        CountDownLatch mainChanged = new CountDownLatch(1);
        CountDownLatch resumeWallets = new CountDownLatch(1);
        CountDownLatch cleanupStarted = new CountDownLatch(1);
        CountDownLatch resumeCleanup = new CountDownLatch(1);
        doAnswer(invocation -> {
            mainChanged.countDown();
            assertTrue(resumeWallets.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            return null;
        }).when(mainWallet).changePassword(any(), any());
        AccountServiceListener listener = mock(AccountServiceListener.class);
        doAnswer(invocation -> {
            cleanupStarted.countDown();
            assertTrue(resumeCleanup.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            return null;
        }).when(listener).onPasswordChanged(any(), any());
        account.addListener(listener);

        Map<Class<?>, Object> services = new ConcurrentHashMap<>();
        services.put(CoreAccountService.class, account);
        services.put(XmrWalletService.class, service);
        services.put(TradeManager.class, HavenoUtils.tradeManager);
        Injector injector = mock(Injector.class);
        doAnswer(invocation -> services.computeIfAbsent(invocation.getArgument(0), type -> mock(type)))
                .when(injector).getInstance(any(Class.class));
        OpenOfferManager offers = injector.getInstance(OpenOfferManager.class);
        CountDownLatch shutdownStarted = new CountDownLatch(1);
        doAnswer(invocation -> {
            shutdownStarted.countDown();
            return null;
        }).when(offers).shutDown(any());
        HavenoExecutable executable = mock(HavenoExecutable.class,
                withSettings().useConstructor("", "", "", "").defaultAnswer(CALLS_REAL_METHODS));
        setField(HavenoExecutable.class, executable, "accountService", account);
        setField(HavenoExecutable.class, executable, "injector", injector);
        CountDownLatch callbacks = new CountDownLatch(2);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread changing = new Thread(() -> {
            try {
                account.changePassword(null, "new-password");
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        try {
            changing.start();
            awaitCountDown(mainChanged, changing, failure);
            executable.gracefulShutDown(callbacks::countDown, false);
            executable.gracefulShutDown(callbacks::countDown, false);
            assertTrue(executable.isShutDownStarted());
            CompletableFuture<Void> completion = account.onShutDownStarted();
            assertFalse(completion.isDone());
            assertFalse(service.isShutDownStarted());
            verify(offers, never()).shutDown(any());
            verify(tradeWallet, never()).changePassword(any(), any());

            resumeWallets.countDown();
            awaitCountDown(cleanupStarted, changing, failure);
            assertFalse(completion.isDone());
            assertFalse(service.isShutDownStarted());
            resumeCleanup.countDown();
            completion.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertTrue(shutdownStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(service.isShutDownStarted());
            assertEquals(2, callbacks.getCount());
            Method complete = HavenoExecutable.class.getDeclaredMethod("notifyGracefulShutDownComplete");
            complete.setAccessible(true);
            complete.invoke(executable);
            assertTrue(callbacks.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            AtomicInteger lateCallback = new AtomicInteger();
            executable.gracefulShutDown(lateCallback::incrementAndGet, false);
            assertEquals(1, lateCallback.get());
            verify(offers, times(1)).shutDown(any());
        } finally {
            resumeWallets.countDown();
            resumeCleanup.countDown();
            changing.join(TIMEOUT_SECONDS * 1000);
        }
        assertFalse(changing.isAlive());
        assertNull(failure.get());
        assertFalse(account.isPasswordRecoveryRequired());
        verify(mainWallet).changePassword("password", "new-password");
        verify(tradeWallet).changePassword("password", "new-password");
        assertEquals("new-password", account("new-password").getPassword());
        assertThrows(IllegalStateException.class, () -> account.changePassword("new-password", "another-password"));
    }

    @Test
    public void testShutdownWatchdogCoversPendingPasswordChange() throws Exception {
        for (boolean systemExit : List.of(false, true)) {
            CompletableFuture<Void> passwordChange = new CompletableFuture<>();
            CoreAccountService account = mock(CoreAccountService.class);
            doReturn(passwordChange).when(account).onShutDownStarted();
            HavenoExecutable executable = mock(HavenoExecutable.class,
                    withSettings().useConstructor("", "", "", "").defaultAnswer(CALLS_REAL_METHODS));
            setField(HavenoExecutable.class, executable, "accountService", account);
            AtomicInteger callbacks = new AtomicInteger();
            try (var setup = mockStatic(CommonSetup.class)) {
                executable.gracefulShutDown(callbacks::incrementAndGet, systemExit);
                setup.verify(CommonSetup::startShutdownWatchdog, times(systemExit ? 1 : 0));
                assertTrue(executable.isShutDownStarted());
                assertFalse(passwordChange.isDone());
                assertEquals(0, callbacks.get());

                executable.gracefulShutDown(callbacks::incrementAndGet, true);
                setup.verify(CommonSetup::startShutdownWatchdog, times(systemExit ? 2 : 1));
                setup.verifyNoMoreInteractions();
                assertFalse(passwordChange.isDone());
                assertEquals(0, callbacks.get());
            }
        }
    }

    @Test
    public void testFailedPasswordChangeReleasesShutdown() throws Exception {
        CoreAccountService account = account(null);
        CountDownLatch changingWallets = new CountDownLatch(1);
        CompletableFuture<Void> resume = new CompletableFuture<>();
        account.addPasswordChangeHandler(CoreAccountService.PasswordChangeTarget.WALLETS, (oldPassword, newPassword) -> {
            changingWallets.countDown();
            resume.join();
            throw new IllegalStateException("injected wallet failure");
        });
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread changing = new Thread(() -> {
            try {
                account.changePassword(null, "new-password");
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        try {
            changing.start();
            awaitCountDown(changingWallets, changing, failure);
            CompletableFuture<Void> completion = account.onShutDownStarted();
            assertSame(completion, account.onShutDownStarted());
            assertFalse(completion.isDone());
            resume.complete(null);
            completion.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } finally {
            resume.complete(null);
            changing.join(TIMEOUT_SECONDS * 1000);
        }
        assertFalse(changing.isAlive());
        assertTrue(failure.get() instanceof IllegalStateException);
        assertTrue(failure.get().getMessage().contains("injected wallet failure"));
        assertTrue(account.isPasswordRecoveryRequired());
        assertNull(account(null).getPassword());
    }

    @Test
    public void testCommitFailureAfterReplacementRequiresRecovery() throws Exception {
        KeyStorage failing = spy(keyStorage);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("injected failure after replacement");
        }).when(failing).commitPasswordChange(any());
        CoreAccountService account = new CoreAccountService(null, failing, new KeyRing(keyStorage));
        account.openAccount(null);
        ready(account);
        AtomicReference<String> participant = new AtomicReference<>();
        account.addPasswordChangeHandler(CoreAccountService.PasswordChangeTarget.WALLETS,
                (oldPassword, newPassword) -> participant.set(newPassword));
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> account.changePassword(null, "new-password"));
        assertTrue(error.getMessage().contains("Keep both passwords"));
        assertNull(account.getPassword());
        assertEquals("new-password", participant.get());
        assertTrue(account.isPasswordRecoveryRequired());
        assertThrows(IncorrectPasswordException.class, () -> account(null));
        assertThrows(IllegalStateException.class, () -> account.changePassword(null, "another-password"));
        assertEquals("new-password", account("new-password").getPassword());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testConnectionKeyDerivationDoesNotBlockUserThread() throws Exception {
        Executor previousExecutor = UserThread.getExecutor();
        ExecutorService userExecutor = Executors.newSingleThreadExecutor();
        UserThread.setExecutor(userExecutor);
        try {
            for (boolean fail : new boolean[] {false, true}) {
                CoreAccountService account = mock(CoreAccountService.class);
                doReturn("password").when(account).getPassword();
                PersistenceManager<EncryptedConnectionList> persistence = mock(PersistenceManager.class);
                EncryptedConnectionList persisted = EncryptedConnectionList.fromProto(protobuf.EncryptedConnectionList.newBuilder()
                        .setSalt(ByteString.copyFrom(new byte[8])).build());
                KeyCrypterScrypt crypter = mock(KeyCrypterScrypt.class);
                CountDownLatch deriving = new CountDownLatch(1);
                CountDownLatch resume = new CountDownLatch(1);
                AtomicReference<Thread> derivationThread = new AtomicReference<>();
                doAnswer(invocation -> {
                    derivationThread.set(Thread.currentThread());
                    deriving.countDown();
                    assertTrue(resume.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                    if (fail) throw new IllegalStateException("injected derivation failure");
                    return new KeyParameter(new byte[32]);
                }).when(crypter).deriveKey(any());
                setField(EncryptedConnectionList.class, persisted, "keyCrypterScrypt", crypter);
                doAnswer(invocation -> {
                    ((Consumer<EncryptedConnectionList>) invocation.getArgument(0)).accept(persisted);
                    return null;
                }).when(persistence).readPersisted(any(), any());
                EncryptedConnectionList list = new EncryptedConnectionList(persistence, account);
                CompletableFuture<Thread> initialized = new CompletableFuture<>();
                AtomicInteger callbacks = new AtomicInteger();
                try {
                    UserThread.execute(() -> list.readPersisted(() -> {
                        callbacks.incrementAndGet();
                        initialized.complete(Thread.currentThread());
                    }));
                    assertTrue(deriving.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                    CompletableFuture<Thread> heartbeat = CompletableFuture.supplyAsync(() -> {
                        assertTrue(list.getConnections().isEmpty());
                        return Thread.currentThread();
                    }, userExecutor);
                    Thread userThread = heartbeat.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    assertFalse(userThread == derivationThread.get());
                    assertFalse(initialized.isDone());
                    verify(account, never()).addPasswordChangeHandler(any(), any());
                    resume.countDown();
                    assertSame(userThread, initialized.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                    assertEquals(1, callbacks.get());
                    verify(account, times(fail ? 0 : 1)).addPasswordChangeHandler(eq(CoreAccountService.PasswordChangeTarget.CONNECTIONS), any());
                } finally {
                    resume.countDown();
                }
            }
        } finally {
            UserThread.setExecutor(previousExecutor);
            userExecutor.shutdownNow();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testConnectionCredentialsRecoverWithExplicitPasswordsAfterRestart() throws Exception {
        CoreAccountService account = account(null);
        EncryptedConnectionList list = connectionList(account, null, mock(PersistenceManager.class));
        list.addConnection(new MoneroRpcConnection("http://localhost:18081", "user", "daemon-secret"));
        list.addConnection(new MoneroRpcConnection("http://localhost:18082"));
        list.changePassword(null, "new-password");
        protobuf.EncryptedConnectionList stored = ((protobuf.PersistableEnvelope) list.toProtoMessage()).getEncryptedConnectionList();
        EncryptedConnectionList recovered = connectionList(account(null), stored, mock(PersistenceManager.class));
        assertTrue(assertThrows(IllegalStateException.class, recovered::getConnections).getMessage().contains("recovery tool"));
        recovered.reconcilePasswords(Arrays.asList(null, "new-password"), null);
        assertEquals("daemon-secret", recovered.getConnections().stream()
                .filter(connection -> connection.getUri().endsWith("18081")).findFirst().orElseThrow().getPassword());
        assertNull(recovered.getConnections().stream()
                .filter(connection -> connection.getUri().endsWith("18082")).findFirst().orElseThrow().getPassword());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testInvalidConnectionCredentialDoesNotPartiallyReplaceList() throws Exception {
        CoreAccountService account = account(null);
        PersistenceManager<EncryptedConnectionList> persistence = mock(PersistenceManager.class);
        EncryptedConnectionList list = connectionList(account, null, persistence);
        list.addConnection(new MoneroRpcConnection("http://localhost:18081", "user", "secret"));
        protobuf.EncryptedConnectionList stored = ((protobuf.PersistableEnvelope) list.toProtoMessage()).getEncryptedConnectionList();
        protobuf.EncryptedConnectionList corrupt = stored.toBuilder().addItems(stored.getItems(0).toBuilder()
                .setUrl("http://localhost:18082").setEncryptedPassword(ByteString.copyFrom(new byte[1]))).build();
        EncryptedConnectionList loaded = connectionList(account, corrupt, mock(PersistenceManager.class));
        byte[] before = loaded.toProtoMessage().toByteArray();
        assertThrows(IllegalStateException.class, () -> loaded.changePassword(null, "new-password"));
        assertArrayEquals(before, loaded.toProtoMessage().toByteArray());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testWrongRecoveryCandidateDoesNotOverwriteConnectionCredentials() throws Exception {
        CoreAccountService account = account(null);
        EncryptedConnectionList list = connectionList(account, null, mock(PersistenceManager.class));
        list.addConnection(new MoneroRpcConnection("http://localhost:18081", "user", "daemon-secret"));
        list.changePassword(null, "unknown-password");
        protobuf.EncryptedConnectionList stored = ((protobuf.PersistableEnvelope) list.toProtoMessage()).getEncryptedConnectionList();
        EncryptedConnectionList recovered = EncryptedConnectionList.fromProto(stored);
        assertThrows(IllegalStateException.class, () -> recovered.reconcilePasswords(Arrays.asList(null, "wrong-password"), null));
        assertEquals(stored, ((protobuf.PersistableEnvelope) recovered.toProtoMessage()).getEncryptedConnectionList());
    }

    private CompletableFuture<MoneroWallet> createWalletAsync(XmrWalletService service, String name, Answer<MoneroWalletFull> factory) {
        return CompletableFuture.supplyAsync(() -> {
            try (var utils = mockStatic(MoneroUtils.class, CALLS_REAL_METHODS);
                 var wallets = mockStatic(MoneroWalletFull.class)) {
                utils.when(MoneroUtils::isNativeLibraryLoaded).thenReturn(true);
                wallets.when(() -> MoneroWalletFull.createWallet(any(MoneroWalletConfig.class))).thenAnswer(factory);
                return service.createWallet(name, false, true);
            }
        }, task -> new Thread(task).start());
    }

    // waits for a background thread to count down, failing with its error if it finishes first
    private static void awaitCountDown(CountDownLatch latch, Thread thread, AtomicReference<Throwable> failure) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (!latch.await(10, TimeUnit.MILLISECONDS)) {
            if (!thread.isAlive() && latch.getCount() > 0) fail("Thread finished before counting down", failure.get());
            if (System.nanoTime() > deadline && latch.getCount() > 0) fail("Thread did not count down: " + Arrays.toString(thread.getStackTrace()));
        }
    }

    private void awaitWalletLifecycleLock(XmrWalletService service, Thread thread) throws Exception {
        Field field = XmrWalletService.class.getDeclaredField("walletLifecycleLock");
        field.setAccessible(true);
        ReentrantReadWriteLock lock = (ReentrantReadWriteLock) field.get(service);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (!lock.hasQueuedThread(thread) && thread.isAlive() && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(lock.hasQueuedThread(thread));
    }

    @Test
    public void testConcurrentWalletCreationsFinishBeforePasswordSnapshot() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = creatingWalletService(account);
        CountDownLatch creating = new CountDownLatch(2);
        CountDownLatch finishCreation = new CountDownLatch(1);
        List<Trade> trades = new ArrayList<>();
        List<MoneroWalletFull> wallets = new ArrayList<>();
        List<CompletableFuture<MoneroWallet>> creations = new ArrayList<>();
        for (String name : List.of("first", "second")) {
            MoneroWalletFull wallet = mockWallet();
            wallets.add(wallet);
            doReturn(new MoneroRpcConnection("http://127.0.0.1:18081")).when(wallet).getDaemonConnection();
            Trade trade = mock(Trade.class);
            trades.add(trade);
            doReturn(name).when(trade).getWalletName();
            doAnswer(invocation -> {
                service.changeWalletPassword(name, wallet, "new-password", true);
                return null;
            }).when(trade).changeWalletPassword("new-password");
            creations.add(createWalletAsync(service, name, invocation -> {
                MoneroWalletConfig config = invocation.getArgument(0);
                assertEquals("password", config.getPassword());
                creating.countDown();
                assertTrue(finishCreation.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                Files.write(Path.of(config.getPath() + ".keys"), new byte[] {1});
                Files.write(Path.of(config.getPath()), new byte[] {2});
                return wallet;
            }));
        }
        doReturn(trades).when(HavenoUtils.tradeManager).getAllTrades();
        FutureTask<List<String>> change = new FutureTask<>(() -> account.changePassword(null, "new-password"));
        Thread changing = new Thread(change);
        try {
            assertTrue(creating.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            // deleting another wallet can finish while both creations are still running
            for (String suffix : List.of("", ".keys", ".address.txt")) Files.write(walletDir.toPath().resolve("deleted" + suffix), new byte[] {3});
            CompletableFuture.runAsync(() -> service.deleteWalletAndRetainBackup("deleted")).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertFalse(service.walletExists("deleted"));
            assertArrayEquals(new byte[] {3}, Files.readAllBytes(FileUtil.getLatestBackupFile(walletDir, "deleted.keys").toPath()));
            changing.start();
            awaitWalletLifecycleLock(service, changing);
            assertEquals("password", service.getWalletPassword("first"));
        } finally {
            finishCreation.countDown();
            for (CompletableFuture<MoneroWallet> creation : creations) creation.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            changing.join(TIMEOUT_SECONDS * 1000);
        }
        change.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        for (MoneroWalletFull wallet : wallets) verify(wallet).changePassword("password", "new-password");
        assertFalse(account.isPasswordRecoveryRequired());
        assertEquals("new-password", account("new-password").getPassword());
    }

    @Test
    public void testWalletCreatedDuringPasswordChangeFinishesBackupBeforeCleanup() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = creatingWalletService(account);
        CountDownLatch changingWallets = new CountDownLatch(1);
        CountDownLatch finishChange = new CountDownLatch(1);
        Trade trade = mock(Trade.class);
        doReturn("existing").when(trade).getWalletName();
        doReturn(List.of(trade)).when(HavenoUtils.tradeManager).getAllTrades();
        doAnswer(invocation -> {
            changingWallets.countDown();
            assertTrue(finishChange.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            return null;
        }).when(trade).changeWalletPassword("new-password");
        CountDownLatch backingUp = new CountDownLatch(1);
        CountDownLatch finishBackup = new CountDownLatch(1);
        MoneroWalletFull wallet = mockWallet();
        doReturn(new MoneroRpcConnection("http://127.0.0.1:18081")).when(wallet).getDaemonConnection();
        doAnswer(invocation -> {
            backingUp.countDown();
            assertTrue(finishBackup.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            return new byte[][] {new byte[] {1}, new byte[] {2}};
        }).when(wallet).getData();
        FutureTask<List<String>> change = new FutureTask<>(() -> account.changePassword(null, "new-password"));
        Thread changing = new Thread(change);
        CompletableFuture<MoneroWallet> creation = null;
        try {
            changing.start();
            assertTrue(changingWallets.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            creation = createWalletAsync(service, "new-trade", invocation -> {
                MoneroWalletConfig config = invocation.getArgument(0);
                assertEquals("new-password", config.getPassword());
                Files.write(Path.of(config.getPath() + ".keys"), new byte[] {1});
                Files.write(Path.of(config.getPath()), new byte[] {2});
                return wallet;
            });
            assertTrue(backingUp.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            finishChange.countDown();
            awaitWalletLifecycleLock(service, changing);
        } finally {
            finishChange.countDown();
            finishBackup.countDown();
            if (creation != null) creation.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            changing.join(TIMEOUT_SECONDS * 1000);
        }
        change.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertFalse(account.isPasswordRecoveryRequired());
        assertEquals("new-password", service.getWalletPassword("new-trade"));
        try (var backups = Files.list(walletDir.toPath().resolve("backup"))) {
            Path backup = backups.filter(path -> path.getFileName().toString().startsWith("password-change-")).findFirst().orElseThrow();
            assertArrayEquals(new byte[] {1}, Files.readAllBytes(backup.resolve("new-trade.keys")));
            assertArrayEquals(new byte[] {2}, Files.readAllBytes(backup.resolve("new-trade")));
        }
    }

    @Test
    public void testFailedWalletCreationReleasesPasswordChangeLock() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = creatingWalletService(account);
        CompletableFuture<MoneroWallet> creation = createWalletAsync(service, "failed", invocation -> {
            throw new MoneroError("injected creation failure");
        });
        assertThrows(ExecutionException.class, () -> creation.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        CompletableFuture.supplyAsync(() -> account.changePassword(null, "new-password")).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertFalse(account.isPasswordRecoveryRequired());
        assertEquals("new-password", account("new-password").getPassword());
    }

    @Test
    public void testLiveWalletChangesWithoutReopening() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        MoneroWallet wallet = mockWallet();
        doAnswer(invocation -> {
            if (!"password".equals(invocation.getArgument(0))) throw new MoneroError("Invalid original password.");
            return null;
        }).when(wallet).changePassword(anyString(), anyString());
        service.changeWalletPassword("retained", wallet, "new-password", true);
        verify(wallet).changePassword("password", "new-password");
        verify(wallet, never()).close(anyBoolean());
    }

    @Test
    public void testPasswordChangePreservesAbandonedCacheWrites() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        MoneroWalletFull wallet = mockWallet();
        setField(XmrWalletBase.class, service, "wallet", wallet);
        Files.write(walletDir.toPath().resolve("haveno_XMR.keys"), new byte[] {1});
        Files.write(walletDir.toPath().resolve("haveno_XMR"), new byte[] {2});
        byte[] abandonedCache = {3, 4, 5};
        Path cache = Files.write(walletDir.toPath().resolve(".haveno_XMR.haveno-write-abandoned.tmp"), abandonedCache);
        Path unknown = Files.createDirectory(walletDir.toPath().resolve(".haveno_XMR.haveno-write-unknown.tmp"));
        Files.write(unknown.resolve("retained"), abandonedCache);

        List<String> retained = account.changePassword(null, "new-password");

        assertFalse(account.isPasswordRecoveryRequired());
        assertEquals("new-password", account("new-password").getPassword());
        assertArrayEquals(abandonedCache, Files.readAllBytes(cache));
        assertArrayEquals(abandonedCache, Files.readAllBytes(unknown.resolve("retained")));
        assertTrue(retained.contains("wallet/" + cache.getFileName()));
        assertTrue(retained.contains("wallet/" + unknown.getFileName()));
        verify(wallet).changePassword("password", "new-password");
        verify(wallet, never()).close(anyBoolean());
    }

    @Test
    public void testNativePasswordChangePreservesMissingMultisigCacheBackup() throws Exception {
        MoneroUtils.tryLoadNativeLibrary();
        Assumptions.assumeTrue(MoneroUtils.isNativeLibraryLoaded());
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        Preferences preferences = mock(Preferences.class);
        doReturn(true).when(preferences).isUseNativeXmrWallet();
        setField(XmrWalletService.class, service, "preferences", preferences);
        Path path = walletDir.toPath().resolve("orphan_trade");
        MoneroWalletFull wallet = MoneroWalletFull.createWallet(new MoneroWalletConfig()
                .setPath(path.toString()).setPassword("password").setNetworkType(XmrWalletService.getMoneroNetworkType()));
        MoneroWalletFull peer = MoneroWalletFull.createWallet(new MoneroWalletConfig()
                .setPassword("password").setNetworkType(XmrWalletService.getMoneroNetworkType()));
        try {
            String prepared = wallet.prepareMultisig();
            String peerPrepared = peer.prepareMultisig();
            String made = wallet.makeMultisig(List.of(peerPrepared), 2, "password");
            String peerMade = peer.makeMultisig(List.of(prepared), 2, "password");
            wallet.exchangeMultisigKeys(List.of(peerMade), "password");
            peer.exchangeMultisigKeys(List.of(made), "password");
            assertTrue(wallet.getMultisigInfo().isReady());
            wallet.setAttribute("recovery-marker", "preserve original cache");
            wallet.save();
        } finally {
            wallet.close(false);
            peer.close(false);
        }
        assertTrue(service.backupWallet("orphan_trade"));
        File backup = FileUtil.getLatestBackupFile(walletDir, "orphan_trade");
        byte[] cache = Files.readAllBytes(backup.toPath());
        byte[] keys = Files.readAllBytes(path.resolveSibling("orphan_trade.keys"));
        Files.delete(path);

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> account.changePassword(null, "new-password"));
        assertTrue(failure.getMessage().contains("cache"));
        assertFalse(Files.exists(path));
        assertArrayEquals(cache, Files.readAllBytes(backup.toPath()));
        assertArrayEquals(keys, Files.readAllBytes(path.resolveSibling("orphan_trade.keys")));
        assertNull(account(null).getPassword());
    }

    @Test
    public void testNativePasswordChangeSkipsOrphanOnOlderPassword() throws Exception {
        MoneroUtils.tryLoadNativeLibrary();
        Assumptions.assumeTrue(MoneroUtils.isNativeLibraryLoaded());
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        Preferences preferences = mock(Preferences.class);
        doReturn(true).when(preferences).isUseNativeXmrWallet();
        setField(XmrWalletService.class, service, "preferences", preferences);
        MoneroWallet mainWallet = mockWallet();
        Files.createFile(walletDir.toPath().resolve("haveno_XMR.keys"));
        setField(XmrWalletBase.class, service, "wallet", mainWallet);
        Path path = walletDir.toPath().resolve("orphan_trade");
        MoneroWalletFull.createWallet(new MoneroWalletConfig()
                .setPath(path.toString()).setPassword("older-password").setNetworkType(XmrWalletService.getMoneroNetworkType())).close(true);
        byte[] keys = Files.readAllBytes(path.resolveSibling("orphan_trade.keys"));
        byte[] cache = Files.readAllBytes(path);
        Path rollingBackup = Files.createDirectories(walletDir.toPath().resolve("backup/backups_orphan_trade"));

        List<String> retained = account.changePassword(null, "new-password");

        assertTrue(retained.contains("wallet/orphan_trade.keys"));
        assertTrue(Files.isDirectory(rollingBackup));
        assertFalse(account.isPasswordRecoveryRequired());
        assertEquals("new-password", account("new-password").getPassword());
        verify(mainWallet).changePassword("password", "new-password");
        assertArrayEquals(keys, Files.readAllBytes(path.resolveSibling("orphan_trade.keys")));
        assertArrayEquals(cache, Files.readAllBytes(path));
    }

    @Test
    public void testRpcPasswordChangesPreserveTradeAndMainWalletTrust() throws Exception {
        CoreAccountService account = account(null);
        XmrConnectionService connections = mock(XmrConnectionService.class, CALLS_REAL_METHODS);
        XmrWalletService service = walletService(account, connections, walletDir);
        MoneroWalletRpc mainWallet = mock(MoneroWalletRpc.class);
        MoneroWalletRpc tradeWallet = mock(MoneroWalletRpc.class);
        Trade trade = mock(Trade.class, CALLS_REAL_METHODS);
        setField(XmrWalletBase.class, service, "wallet", mainWallet);
        setField(XmrWalletBase.class, trade, "walletLock", new Object());
        setField(XmrWalletBase.class, trade, "wallet", tradeWallet);
        setField(Trade.class, trade, "xmrWalletService", service);
        doReturn("trade_wallet").when(trade).getWalletName();
        doReturn(List.of(trade)).when(HavenoUtils.tradeManager).getAllTrades();
        for (String name : List.of("haveno_XMR", "trade_wallet")) {
            Files.write(walletDir.toPath().resolve(name), new byte[] {1});
            Files.write(walletDir.toPath().resolve(name + ".keys"), new byte[] {2});
        }

        for (boolean local : List.of(false, true)) {
            MoneroRpcConnection connection = new MoneroRpcConnection(local ? "http://127.0.0.1:18081" : "http://192.0.2.1:18081");
            doReturn(connection).when(mainWallet).getDaemonConnection();
            doReturn(connection).when(tradeWallet).getDaemonConnection();
            clearInvocations(mainWallet, tradeWallet);
            String oldPassword = account.getPassword();
            String newPassword = oldPassword == null ? "new-password" : null;

            account.changePassword(oldPassword, newPassword);

            verify(mainWallet, times(2)).setDaemonConnection(eq(connection), eq(local), eq(null));
            verify(tradeWallet, times(2)).setDaemonConnection(eq(connection), eq(true), eq(null));
            for (MoneroWalletRpc wallet : List.of(mainWallet, tradeWallet)) {
                verify(wallet, times(2)).close(false);
                verify(wallet, times(2)).openWallet(any(MoneroWalletConfig.class));
                verify(wallet).changePassword(WalletPasswordChange.normalizePassword(oldPassword), WalletPasswordChange.normalizePassword(newPassword));
            }
            assertFalse(account.isPasswordRecoveryRequired());
        }
    }

    @Test
    public void testRpcPasswordChangeKeepsPreparedMultisig() throws Exception {
        Path binary = Path.of("src/main/resources/bin", XmrWalletService.MONERO_WALLET_RPC_NAME).toAbsolutePath();
        Assumptions.assumeTrue(Files.isExecutable(binary));
        MoneroUtils.tryLoadNativeLibrary();
        Assumptions.assumeTrue(MoneroUtils.isNativeLibraryLoaded());
        XmrWalletService service = walletService(account(null));
        MoneroWalletRpcManager manager = new MoneroWalletRpcManager();
        MoneroWalletRpc rpc = manager.startInstance(List.of(binary.toString(), "--offline", "--rpc-bind-ip", "127.0.0.1",
                "--wallet-dir", walletDir.getAbsolutePath()));
        List<MoneroWalletFull> peers = new ArrayList<>();
        try {
            rpc.createWallet(new MoneroWalletConfig().setPath("trade").setPassword("password"));
            String prepared = rpc.prepareMultisig();
            for (int i = 0; i < 2; i++) peers.add(MoneroWalletFull.createWallet(new MoneroWalletConfig().setPassword("peer").setNetworkType(MoneroNetworkType.MAINNET)));
            List<String> preparedPeers = peers.stream().map(MoneroWalletFull::prepareMultisig).toList();

            service.changeWalletPassword("trade", rpc, "new-password", false);

            rpc.makeMultisig(preparedPeers, 2, "new-password");
            List<String> madePeers = new ArrayList<>();
            for (int i = 0; i < 2; i++) madePeers.add(peers.get(i).makeMultisig(List.of(prepared, preparedPeers.get(1 - i)), 2, "peer"));
            rpc.exchangeMultisigKeys(madePeers, "new-password");
            assertTrue(rpc.getMultisigInfo().isMultisig());
        } finally {
            peers.forEach(peer -> peer.close(false));
            manager.stopInstance(rpc, null, true);
        }
    }

    @Test
    public void testUnknownWalletPasswordAndSaveFailureAreNotIgnored() throws Exception {
        XmrWalletService service = walletService(account(null));
        MoneroWallet wallet = mockWallet();
        doThrow(new MoneroError("Invalid original password.")).when(wallet).changePassword(anyString(), anyString());
        assertThrows(MoneroError.class, () -> service.changeWalletPassword("retained", wallet, "new-password", true));
        XmrWalletService failingService = walletService(account(null));
        MoneroWallet failingSave = mockWallet();
        MoneroError error = new MoneroError("disk full");
        doThrow(error).when(failingSave).changePassword(anyString(), anyString());
        assertSame(error, assertThrows(MoneroError.class, () -> failingService.changeWalletPassword("retained", failingSave, "new-password", true)));
    }

    @Test
    public void testWalletPasswordsFollowEachWalletDuringChange() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        MoneroWallet first = mockWallet();
        MoneroWallet second = mockWallet();
        doReturn("first").when(first).getPath();
        doReturn("second").when(second).getPath();
        Files.createFile(walletDir.toPath().resolve("first.keys"));
        Files.createFile(walletDir.toPath().resolve("second.keys"));
        Trade firstTrade = mock(Trade.class);
        Trade secondTrade = mock(Trade.class);
        doReturn("first").when(firstTrade).getWalletName();
        doReturn("second").when(secondTrade).getWalletName();
        doReturn(List.of(firstTrade, secondTrade)).when(HavenoUtils.tradeManager).getAllTrades();
        doAnswer(invocation -> {
            assertEquals("password", service.getWalletPassword("first"));
            service.changeWalletPassword("first", first, "new-password", true);
            return null;
        }).when(firstTrade).changeWalletPassword(any());
        doAnswer(invocation -> {
            assertEquals("new-password", service.getWalletPassword("first"));
            assertEquals("password", service.getWalletPassword("second"));
            verify(second, never()).changePassword(any(), any());
            service.changeWalletPassword("second", second, "new-password", true);
            return null;
        }).when(secondTrade).changeWalletPassword(any());
        account.changePassword(null, "new-password");
        assertEquals("new-password", service.getWalletPassword("first"));
        assertEquals("new-password", service.getWalletPassword("second"));
        verify(first).changePassword("password", "new-password");
        verify(second).changePassword("password", "new-password");
        verify(first, never()).close(anyBoolean());
        verify(second, never()).close(anyBoolean());
    }

    @Test
    public void testPasswordChangeSkipsWalletDeletedAfterSnapshot() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        MoneroWallet mainWallet = mockWallet();
        Files.createFile(walletDir.toPath().resolve("haveno_XMR.keys"));
        setField(XmrWalletBase.class, service, "wallet", mainWallet);
        byte[] original = {1, 2, 3};
        for (String suffix : List.of("", ".keys", ".address.txt")) Files.write(walletDir.toPath().resolve("trade" + suffix), original);
        Trade trade = mock(Trade.class);
        doReturn("trade").when(trade).getWalletName();
        doReturn(List.of(trade)).when(HavenoUtils.tradeManager).getAllTrades();
        doAnswer(invocation -> {
            // protocol error cleanup deletes and unregisters the trade after the disk snapshot
            CompletableFuture.runAsync(() -> service.deleteWalletAndRetainBackup("trade")).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            doReturn(List.of()).when(HavenoUtils.tradeManager).getAllTrades();
            return null;
        }).when(mainWallet).changePassword("password", "new-password");

        List<String> retained = account.changePassword(null, "new-password");

        assertFalse(service.walletExists("trade"));
        assertFalse(account.isPasswordRecoveryRequired());
        assertEquals("new-password", account("new-password").getPassword());
        assertTrue(retained.contains("backups_trade_keys"));
        File backup = FileUtil.getLatestBackupFile(walletDir, "trade.keys");
        assertTrue(backup != null);
        assertArrayEquals(original, Files.readAllBytes(backup.toPath()));
        verify(mainWallet).changePassword("password", "new-password");
    }

    @Test
    public void testPasswordChangeRejectsWalletWithMissingCacheAfterSnapshot() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        MoneroWallet mainWallet = mockWallet();
        Files.createFile(walletDir.toPath().resolve("haveno_XMR.keys"));
        setField(XmrWalletBase.class, service, "wallet", mainWallet);
        Path keys = Files.write(walletDir.toPath().resolve("orphan.keys"), new byte[] {1, 2, 3});
        Path cache = Files.write(walletDir.toPath().resolve("orphan"), new byte[] {4, 5, 6});
        doAnswer(invocation -> {
            Files.delete(cache);
            return null;
        }).when(mainWallet).changePassword("password", "new-password");

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> account.changePassword(null, "new-password"));

        assertTrue(failure.getMessage().contains("Wallet cache is missing for orphan"));
        assertTrue(account.isPasswordRecoveryRequired());
        assertNull(account(null).getPassword());
        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(keys));
    }

    @Test
    public void testPasswordChangeAllowsBackgroundRefresh() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        MoneroWallet wallet = mockWallet();
        Files.createFile(walletDir.toPath().resolve("haveno_XMR.keys"));
        setField(XmrWalletBase.class, service, "wallet", wallet);
        setField(XmrWalletBase.class, service, "backgroundRefreshWallet", wallet);
        setField(XmrWalletBase.class, service, "backgroundRefreshLatch", new CountDownLatch(1));
        account.changePassword(null, "new-password");
        assertEquals("new-password", account("new-password").getPassword());
        assertFalse(account.isPasswordRecoveryRequired());
        verify(wallet).changePassword("password", "new-password");
        verify(wallet, never()).close(anyBoolean());
    }

    @Test
    public void testPasswordChangeWaitsForMainWalletReplacementBeforeSnapshot() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        MoneroWallet restored = mockWallet();
        doReturn(walletDir.toPath().resolve("haveno_XMR").toString()).when(restored).getPath();
        doAnswer(invocation -> {
            if (!"password".equals(invocation.getArgument(0))) throw new MoneroError("Invalid original password.");
            return null;
        }).when(restored).changePassword(anyString(), anyString());
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread changing = new Thread(() -> {
            try {
                account.changePassword(null, "new-password");
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        try {
            synchronized (service.getWalletLock()) {
                // restore has removed the old main wallet and is about to move the replacement into place
                Path restoreKeys = Files.createFile(walletDir.toPath().resolve("haveno_XMR_restore.keys"));
                changing.start();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
                while (changing.getState() != Thread.State.BLOCKED && changing.isAlive() && System.nanoTime() < deadline) {
                    Thread.sleep(10);
                }
                assertEquals(Thread.State.BLOCKED, changing.getState());
                Files.move(restoreKeys, walletDir.toPath().resolve("haveno_XMR.keys"));
                setField(XmrWalletBase.class, service, "wallet", restored);
            }
        } finally {
            changing.join(TIMEOUT_SECONDS * 1000);
        }
        assertFalse(changing.isAlive());
        assertNull(failure.get());
        verify(restored).changePassword("password", "new-password");
        assertEquals("new-password", account("new-password").getPassword());
    }

    @Test
    public void testStoppedTradeChangesRetainedWalletWithoutOpeningTrade() throws Exception {
        Trade trade = mock(Trade.class, CALLS_REAL_METHODS);
        setField(XmrWalletBase.class, trade, "walletLock", new Object());
        setField(XmrWalletBase.class, trade, "isShutDownStarted", true);
        XmrWalletService service = mock(XmrWalletService.class);
        setField(Trade.class, trade, "xmrWalletService", service);
        doReturn(true).when(trade).walletExists();
        doReturn("trade").when(trade).getShortId();
        doReturn("uid").when(trade).getShortUid();
        trade.changeWalletPassword("new-password");
        verify(service).changeWalletPassword(anyString(), eq(null), eq("new-password"), eq(true));
        verify(trade, never()).getWallet();
        assertTrue(trade.isShutDownStarted());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testPendingNativeCloseMustFinishSuccessfullyBeforeReopen() throws Exception {
        XmrWalletService service = walletService(account(null));
        Field field = XmrWalletService.class.getDeclaredField("PENDING_WALLET_CLOSES");
        field.setAccessible(true);
        Map<MoneroWallet, ?> pending = (Map<MoneroWallet, ?>) field.get(null);
        Method wait = XmrWalletService.class.getDeclaredMethod("awaitPendingWalletClose", String.class);
        wait.setAccessible(true);
        MoneroWallet wallet = mockWallet();
        doReturn("wallet").when(wallet).getPath();
        MoneroError failure = new MoneroError("native release failed");
        doThrow(failure).when(wallet).close(anyBoolean());
        try {
            assertSame(failure, assertThrows(MoneroError.class, () -> service.closeWallet(wallet, true)));
            Object close = pending.get(wallet);
            Field task = close.getClass().getDeclaredField("task");
            task.setAccessible(true);
            Object failed = task.get(close);
            FutureTask<Void> closing = mock(FutureTask.class);
            TimeoutException timeout = new TimeoutException("still closing");
            doThrow(timeout).when(closing).get(anyLong(), any());
            task.set(close, closing);
            InvocationTargetException blocked = assertThrows(InvocationTargetException.class, () -> wait.invoke(service, "wallet"));
            assertTrue(blocked.getCause() instanceof IllegalStateException);
            assertSame(timeout, blocked.getCause().getCause());
            assertSame(close, pending.get(wallet));
            verify(wallet, never()).close(false);

            task.set(close, failed);
            blocked = assertThrows(InvocationTargetException.class, () -> wait.invoke(service, "wallet"));
            assertTrue(blocked.getCause() instanceof IllegalStateException);
            assertSame(failure, blocked.getCause().getCause().getCause());
            assertTrue(pending.containsKey(wallet));
            verify(wallet).close(false);

            doAnswer(invocation -> null).when(wallet).close(false);
            wait.invoke(service, "wallet");
            assertFalse(pending.containsKey(wallet));
            verify(wallet).close(true);
            verify(wallet, times(2)).close(false);
        } finally {
            pending.remove(wallet);
        }
    }

    @Test
    public void testFailedMainWalletCloseRetainsHandleForForceClose() throws Exception {
        XmrWalletService service = walletService(account(null));
        MoneroWallet wallet = mockWallet();
        setField(XmrWalletBase.class, service, "wallet", wallet);
        doThrow(new MoneroError("close failed")).when(wallet).close(true);
        Method close = XmrWalletService.class.getDeclaredMethod("closeMainWallet", boolean.class);
        close.setAccessible(true);
        assertEquals(false, close.invoke(service, false));
        Field handle = XmrWalletBase.class.getDeclaredField("wallet");
        handle.setAccessible(true);
        assertSame(wallet, handle.get(service));
        Method forceClose = XmrWalletService.class.getDeclaredMethod("forceCloseMainWallet");
        forceClose.setAccessible(true);
        forceClose.invoke(service);
        verify(wallet).close(false);
        assertNull(handle.get(service));
    }

    @Test
    public void testDisconnectDuringWalletSyncIgnoresStaleNotifications() throws Exception {
        XmrConnectionService connections = mock(XmrConnectionService.class);
        XmrWalletService service = spy(walletService(account(null), connections, walletDir));
        MoneroRpcConnection connection = new MoneroRpcConnection("http://127.0.0.1:18081");
        MoneroWallet wallet = mockWallet();
        doReturn(connection).when(wallet).getDaemonConnection();
        setField(XmrWalletBase.class, service, "wallet", wallet);
        setField(XmrWalletBase.class, service, "isSyncingWithProgress", true);
        doNothing().when(service).forceRestartMainWallet();
        Method changed = XmrWalletService.class.getDeclaredMethod("onConnectionChanged", MoneroRpcConnection.class, MoneroWallet.class);
        changed.setAccessible(true);

        for (boolean wasSynced : List.of(false, true)) {
            setField(XmrWalletBase.class, service, "wasWalletSynced", wasSynced);
            clearInvocations(service);

            doReturn(connection).when(connections).getConnection();
            changed.invoke(service, null, wallet);
            verify(service, never()).forceRestartMainWallet();

            doReturn(null).when(connections).getConnection();
            changed.invoke(service, null, mockWallet());
            verify(service, never()).forceRestartMainWallet();

            changed.invoke(service, null, wallet);
            verify(service).forceRestartMainWallet();
        }
        verify(connections, never()).applyWalletProxyUri(any(), anyString(), anyBoolean());
    }

    @Test
    public void testFailedMainWalletPasswordChangeStopsPolling() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        MoneroWallet wallet = mockWallet();
        TaskLooper poller = mock(TaskLooper.class);
        setField(XmrWalletBase.class, service, "wallet", wallet);
        setField(XmrWalletService.class, service, "pollLooper", poller);
        Files.createFile(walletDir.toPath().resolve("haveno_XMR.keys"));
        doThrow(new MoneroError("disk full")).when(wallet).changePassword(anyString(), anyString());
        assertThrows(IllegalStateException.class, () -> account.changePassword(null, "new-password"));
        assertTrue(account.isPasswordRecoveryRequired());
        verify(poller).stop();
    }

    @Test
    public void testRestorePasswordFailureRetainsMainWalletForShutdown() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = spy(walletService(account));
        MoneroWallet wallet = mockWallet();
        setField(XmrWalletBase.class, service, "wallet", wallet);
        Files.createFile(walletDir.toPath().resolve("haveno_XMR.keys"));
        Files.createFile(walletDir.toPath().resolve("haveno_XMR_restore.keys"));
        doAnswer(invocation -> {
            account.requirePasswordRecovery();
            throw new MoneroError("restore password change failed");
        }).when(service).changeWalletPassword(eq("haveno_XMR_restore"), eq(null), any(), eq(false));
        Method change = XmrWalletService.class.getDeclaredMethod("changeWalletPasswords", String.class, String.class);
        change.setAccessible(true);
        assertThrows(InvocationTargetException.class, () -> change.invoke(service, null, "new-password"));
        verify(wallet).changePassword("password", "new-password");
        verify(wallet, never()).close(anyBoolean());
        assertTrue(account.isPasswordRecoveryRequired());
        Method close = XmrWalletService.class.getDeclaredMethod("closeMainWallet", boolean.class);
        close.setAccessible(true);
        assertEquals(true, close.invoke(service, false));
        verify(wallet).close(true);
    }

    @Test
    public void testFailedDurabilityCheckPreservesOldKeyCopies() throws Exception {
        Path keyDir = dir.toPath();
        KeyStorage storage = keyStorage;
        KeyRing ring = keyRing;
        Path old = keyDir.resolve(".haveno-write-old.tmp");
        Files.copy(keyDir.resolve("sym.p12"), old);
        storage.commitPasswordChange(storage.preparePasswordChange(null, "new-password"));
        try (var fileUtil = mockStatic(FileUtil.class, CALLS_REAL_METHODS)) {
            fileUtil.when(() -> FileUtil.syncFileAndDirectory(keyDir.resolve("sym.p12")))
                    .thenThrow(new IOException("injected flush failure"));
            assertThrows(IllegalStateException.class, () -> storage.finishPasswordChange(ring, "new-password", Arrays.asList(null, "new-password")));
        }
        assertTrue(Files.exists(old));
        assertFalse(FileUtil.getBackupFiles(keyDir.toFile(), "sym.p12").isEmpty());
    }

    @Test
    public void testRetainedAccountKeyCopyMustBeWrittenAndVerifiedBeforeRemoval() throws Exception {
        Path original = Files.write(dir.toPath().resolve(".sym.p12.haveno-write-truncated.tmp"), new byte[] {1, 2, 3});
        for (boolean corrupt : List.of(false, true)) {
            try (var files = mockStatic(FileUtil.class, CALLS_REAL_METHODS)) {
                files.when(() -> FileUtil.writeAtomically(any(), any())).thenAnswer(invocation -> {
                    Path target = invocation.getArgument(0);
                    if (!target.getParent().getFileName().toString().equals("retained_sym_p12")) return invocation.callRealMethod();
                    if (!corrupt) throw new IOException("injected retained-copy write failure");
                    invocation.callRealMethod();
                    Files.write(target, new byte[] {4, 5, 6});
                    return null;
                });
                assertTrue(new KeyRing(keyStorage, null, false).isUnlocked());
                assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(original));
            }
        }
        keyStorage.finishPasswordChange(keyRing, null, Arrays.asList((String) null));
        assertFalse(Files.exists(original));
        Path exported = dir.toPath().resolve("exported-keys");
        keyStorage.exportRetainedAccountKeys(null, exported);
        try (var files = Files.list(exported)) {
            Path copy = files.findFirst().orElseThrow();
            assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(copy));
        }
    }

    @Test
    public void testFatalPasswordChangeFailureBlocksOperationsAndNotifiesEveryListener() throws Exception {
        CoreAccountService account = account(null);
        OutOfMemoryError failure = new OutOfMemoryError("injected after wallet mutation");
        AccountServiceListener broken = mock(AccountServiceListener.class);
        AccountServiceListener listener = mock(AccountServiceListener.class);
        doThrow(new IllegalStateException("injected listener failure")).when(broken).onPasswordChangeFailed();
        account.addListener(broken);
        account.addListener(listener);
        account.addPasswordChangeHandler(CoreAccountService.PasswordChangeTarget.CONNECTIONS,
                (oldPassword, newPassword) -> { throw failure; });
        assertSame(failure, assertThrows(OutOfMemoryError.class, () -> account.changePassword(null, "new-password")));
        assertTrue(account.isPasswordRecoveryRequired());
        assertThrows(IllegalStateException.class, account::checkPasswordRecovery);
        assertThrows(IllegalStateException.class, () -> account.withAccountBackup(() -> {}));
        verify(listener).onPasswordChangeFailed();
        assertEquals(1, failure.getSuppressed().length);
        assertNull(account(null).getPassword());
    }

    @Test
    public void testShutdownRejectionRetainsTradeWalletHandle() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        setField(XmrWalletBase.class, service, "isShutDownStarted", true);
        Trade trade = mock(Trade.class, CALLS_REAL_METHODS);
        MoneroWallet wallet = mockWallet();
        setField(XmrWalletBase.class, trade, "walletLock", new Object());
        setField(XmrWalletBase.class, trade, "wallet", wallet);
        setField(Trade.class, trade, "xmrWalletService", service);
        doReturn(true).when(trade).walletExists();
        doReturn("trade").when(trade).getShortId();
        doReturn("uid").when(trade).getShortUid();
        assertThrows(IllegalStateException.class, () -> trade.changeWalletPassword("new-password"));
        Field walletField = XmrWalletBase.class.getDeclaredField("wallet");
        walletField.setAccessible(true);
        assertSame(wallet, walletField.get(trade));
        verify(wallet, never()).close(anyBoolean());
        verify(wallet, never()).changePassword(anyString(), anyString());
        assertFalse(account.isPasswordRecoveryRequired());
    }

    @Test
    public void testWalletOpenFailurePreservesOriginalCache() throws Exception {
        XmrConnectionService connections = mock(XmrConnectionService.class);
        doReturn(new MoneroRpcConnection("http://127.0.0.1:18081")).when(connections).getConnection();
        XmrWalletService service = walletService(account(null), connections, dir);
        Path cache = dir.toPath().resolve("retained");
        byte[] original = {1, 2, 3, 4};
        Files.write(cache, original);
        MoneroWalletFull emptyWallet = mockWallet();
        Method open = XmrWalletService.class.getDeclaredMethod("openWalletFull", MoneroWalletConfig.class, boolean.class);
        open.setAccessible(true);
        try (var nativeWallets = mockStatic(MoneroWalletFull.class)) {
            nativeWallets.when(() -> MoneroWalletFull.openWallet(any(MoneroWalletConfig.class))).thenAnswer(invocation -> {
                if (Files.exists(cache)) throw new MoneroError("Failed to deserialize wallet cache");
                return emptyWallet;
            });
            InvocationTargetException failure = assertThrows(InvocationTargetException.class, () -> open.invoke(service,
                    new MoneroWalletConfig().setPath(cache.toString()).setPassword("password"), false));
            assertTrue(failure.getCause().getMessage().contains("Failed to deserialize wallet cache"));
            nativeWallets.verify(() -> MoneroWalletFull.openWallet(any(MoneroWalletConfig.class)));
        }
        assertArrayEquals(original, Files.readAllBytes(cache));
        assertFalse(Files.exists(cache.resolveSibling("retained.backup")));
    }

    @Test
    public void testBackupCleanupPreservesIncompleteAndUnknownSnapshotFiles() throws Exception {
        byte[] original = {1, 2, 3};
        for (String name : List.of("haveno_XMR", "active_trade", "superseded_trade")) {
            Files.write(walletDir.toPath().resolve(name), original);
            Files.write(walletDir.toPath().resolve(name + ".keys"), original);
        }
        Map<String, String> copies = Map.of(
                "main-cache-only", "haveno_XMR",
                "main-keys-only", "haveno_XMR.keys",
                "trade-cache-only", "active_trade",
                "trade-keys-only", "active_trade.keys",
                "absent-trade-cache", "absent_trade",
                "unknown", "unrecognized-file",
                "temporary", ".haveno_XMR.keys.haveno-write-interrupted.tmp");
        Path backups = Files.createDirectory(walletDir.toPath().resolve("backup"));
        for (Map.Entry<String, String> copy : copies.entrySet()) {
            Path snapshot = Files.createDirectory(backups.resolve("password-change-" + copy.getKey()));
            Files.write(snapshot.resolve(copy.getValue()), original);
            Files.writeString(snapshot.resolve(WalletPasswordChange.MAIN_WALLET_ID_FILE), WalletPasswordChange.getMainWalletId("current-address"));
            // a superseded wallet in the same snapshot must not cause its other files to be discarded
            Files.write(snapshot.resolve("superseded_trade"), original);
            Files.write(snapshot.resolve("superseded_trade.keys"), original);
        }

        List<String> retained = WalletPasswordChange.cleanupBackups(walletDir, null, "current-address");
        assertEquals(copies.size(), retained.size());
        for (Map.Entry<String, String> copy : copies.entrySet()) {
            String name = "password-change-" + copy.getKey();
            assertTrue(retained.contains(name));
            assertArrayEquals(original, Files.readAllBytes(backups.resolve(name).resolve(copy.getValue())));
        }
    }

    @Test
    public void testBackupCleanupPreservesPreviousMainWallets() throws Exception {
        Files.createFile(walletDir.toPath().resolve("haveno_XMR.keys"));
        Files.createFile(walletDir.toPath().resolve("active_trade.keys"));
        Files.createFile(walletDir.toPath().resolve("active_trade"));
        Files.createFile(walletDir.toPath().resolve("haveno_XMR"));
        Path backups = Files.createDirectory(walletDir.toPath().resolve("backup"));
        Path main = Files.createDirectory(backups.resolve("backups_haveno_XMR_keys")).resolve("old_haveno_XMR.keys");
        Path snapshot = Files.createDirectory(backups.resolve("password-change-old")).resolve("haveno_XMR.keys");
        Path trade = Files.createDirectory(backups.resolve("backups_active_trade_keys")).resolve("old_active_trade.keys");
        for (Path path : List.of(main, snapshot, trade)) Files.write(path, new byte[] {1, 2, 3});
        Files.write(snapshot.resolveSibling("haveno_XMR"), new byte[] {1, 2, 3});
        Path sameWallet = Files.createDirectory(backups.resolve("password-change-same"));
        Files.write(sameWallet.resolve("haveno_XMR.keys"), new byte[] {4, 5, 6});
        Files.write(sameWallet.resolve("haveno_XMR"), new byte[] {4, 5, 6});
        Files.writeString(sameWallet.resolve(".main-wallet-address"), "current-main-address");
        Path unknown = Files.createDirectory(backups.resolve("password-change-unreadable"));
        Files.write(unknown.resolve("haveno_XMR.keys"), new byte[] {7, 8, 9});
        Files.write(unknown.resolve("haveno_XMR"), new byte[] {7, 8, 9});
        Files.write(unknown.resolve(".main-wallet-address"), new byte[] {(byte) 0xc3, 0x28});
        Path sameHashedWallet = Files.createDirectory(backups.resolve("password-change-same-hashed"));
        Files.write(sameHashedWallet.resolve("haveno_XMR.keys"), new byte[] {4, 5, 6});
        Files.write(sameHashedWallet.resolve("haveno_XMR"), new byte[] {4, 5, 6});
        String mainId = WalletPasswordChange.getMainWalletId("current-main-address");
        assertEquals(64, mainId.length());
        Files.writeString(sameHashedWallet.resolve(WalletPasswordChange.MAIN_WALLET_ID_FILE), mainId);
        Path other = Files.createDirectory(backups.resolve("password-change-other-hashed"));
        Files.write(other.resolve("haveno_XMR.keys"), new byte[] {7, 8, 9});
        Files.write(other.resolve("haveno_XMR"), new byte[] {7, 8, 9});
        Files.writeString(other.resolve(WalletPasswordChange.MAIN_WALLET_ID_FILE), WalletPasswordChange.getMainWalletId("other-address"));
        Path malformed = Files.createDirectory(backups.resolve("password-change-malformed"));
        Files.write(malformed.resolve("haveno_XMR.keys"), new byte[] {7, 8, 9});
        Files.write(malformed.resolve("haveno_XMR"), new byte[] {7, 8, 9});
        Files.writeString(malformed.resolve(WalletPasswordChange.MAIN_WALLET_ID_FILE), "invalid");
        Files.writeString(malformed.resolve(".main-wallet-address"), "current-main-address");
        assertNull(WalletPasswordChange.readMainWalletId(malformed));
        Files.writeString(malformed.resolve(WalletPasswordChange.MAIN_WALLET_ID_FILE), WalletPasswordChange.getMainWalletId("different-address"));
        assertNull(WalletPasswordChange.readMainWalletId(malformed));
        assertEquals(5, WalletPasswordChange.cleanupBackups(walletDir, null, "current-main-address").size());
        assertFalse(Files.exists(sameHashedWallet));
        assertTrue(Files.exists(other));
        assertTrue(Files.exists(malformed));
        assertArrayEquals(new byte[] {7, 8, 9}, Files.readAllBytes(unknown.resolve("haveno_XMR.keys")));
        assertFalse(Files.exists(sameWallet));
        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(main));
        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(snapshot));
        assertFalse(Files.exists(trade));
        Path current = Files.createDirectory(backups.resolve("password-change-current"));
        Files.writeString(current.resolve(WalletPasswordChange.MAIN_WALLET_ID_FILE), mainId);
        Files.createDirectory(sameWallet);
        Files.write(sameWallet.resolve("haveno_XMR.keys"), new byte[] {4, 5, 6});
        Files.write(sameWallet.resolve("haveno_XMR"), new byte[] {4, 5, 6});
        Files.writeString(sameWallet.resolve(".main-wallet-address"), "current-main-address");
        WalletPasswordChange.cleanupBackups(walletDir, current.toFile(), null);
        assertFalse(Files.exists(sameWallet));
        assertTrue(Files.exists(current));
    }

    @Test
    public void testCleanupCannotInterleaveWithRetainingADeletedTradeWallet() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService service = spy(walletService(account));
        for (String suffix : List.of("", ".keys", ".address.txt")) Files.write(new File(walletDir, "trade" + suffix).toPath(), new byte[] {1, 2, 3});
        CountDownLatch copied = new CountDownLatch(1);
        CountDownLatch allowDelete = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        doAnswer(invocation -> {
            boolean success = (boolean) invocation.callRealMethod();
            copied.countDown();
            assertTrue(allowDelete.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            return success;
        }).when(service).backupWallet("trade");
        Field listeners = CoreAccountService.class.getDeclaredField("listeners");
        listeners.setAccessible(true);
        AccountServiceListener cleanup = (AccountServiceListener) ((List<?>) listeners.get(account)).get(0);
        Thread deleting = new Thread(() -> {
            try {
                service.deleteWalletAndRetainBackup("trade");
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        Thread cleaning = new Thread(() -> {
            try {
                cleanup.onPasswordChanged(null, "new-password");
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        try {
            deleting.start();
            awaitCountDown(copied, deleting, failure);
            cleaning.start();
            awaitWalletLifecycleLock(service, cleaning);
        } finally {
            allowDelete.countDown();
            deleting.join(TIMEOUT_SECONDS * 1000);
            cleaning.join(TIMEOUT_SECONDS * 1000);
        }
        assertFalse(deleting.isAlive());
        assertFalse(cleaning.isAlive());
        assertNull(failure.get());
        assertFalse(new File(walletDir, "trade.keys").exists());
        File backup = FileUtil.getLatestBackupFile(walletDir, "trade.keys");
        assertTrue(backup != null);
        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(backup.toPath()));
    }

    @Test
    public void testPasswordChangeProtectsMainWalletBackupsAndPreservesTheirState() throws Exception {
        MoneroUtils.tryLoadNativeLibrary();
        Assumptions.assumeTrue(MoneroUtils.isNativeLibraryLoaded());
        CoreAccountService account = account(null);
        XmrWalletService service = walletService(account);
        MoneroNetworkType network = XmrWalletService.getMoneroNetworkType();
        Path path = walletDir.toPath().resolve("haveno_XMR");
        MoneroWalletFull wallet = MoneroWalletFull.createWallet(new MoneroWalletConfig()
                .setPath(path.toString()).setPassword("password").setNetworkType(network));
        try {
            wallet.setAttribute("backup-marker", "historical cache state");
            wallet.save();
            // release the native keys-file lock before creating the backup
            wallet.close(false);
            assertTrue(service.backupWallet("haveno_XMR"));
            wallet = MoneroWalletFull.openWallet(path.toString(), "password", network);
            Path keys = FileUtil.getLatestBackupFile(walletDir, "haveno_XMR.keys").toPath();
            Path cache = FileUtil.getLatestBackupFile(walletDir, "haveno_XMR").toPath();
            // rolling keys and cache timestamps are independent
            Path renamedCache = cache.resolveSibling("different-timestamp_haveno_XMR");
            Files.move(cache, renamedCache);
            wallet.setAttribute("backup-marker", "current cache state");
            wallet.save();
            setField(XmrWalletBase.class, service, "wallet", wallet);

            byte[][] foreignData;
            MoneroWalletFull foreign = MoneroWalletFull.createWallet(new MoneroWalletConfig()
                    .setPassword("password").setNetworkType(network));
            try {
                foreignData = foreign.getData();
            } finally {
                foreign.close(false);
            }
            Path foreignKeys = Files.write(keys.resolveSibling("foreign_haveno_XMR.keys"), foreignData[0]);
            Path foreignCache = Files.write(cache.resolveSibling("foreign_haveno_XMR"), foreignData[1]);

            List<String> retained = account.changePassword(null, "new-password");

            assertFalse(wallet.isClosed());
            assertEquals("current cache state", wallet.getAttribute("backup-marker"));
            assertArrayEquals(foreignData[0], Files.readAllBytes(foreignKeys));
            assertArrayEquals(foreignData[1], Files.readAllBytes(foreignCache));
            assertTrue(retained.contains("backups_haveno_XMR_keys"));
            assertTrue(retained.contains("backups_haveno_XMR"));
            byte[] protectedKeys = Files.readAllBytes(keys);
            assertThrows(Exception.class, () -> MoneroWalletFull.openWalletData("password", network, protectedKeys, null, null));
            MoneroWalletFull copy = MoneroWalletFull.openWalletData("new-password", network,
                    protectedKeys, Files.readAllBytes(renamedCache), null);
            try {
                assertEquals(wallet.getPrimaryAddress(), copy.getPrimaryAddress());
                assertEquals(wallet.getPrivateSpendKey(), copy.getPrivateSpendKey());
                assertEquals("historical cache state", copy.getAttribute("backup-marker"));
            } finally {
                copy.close(false);
            }

            Files.delete(foreignKeys);
            Files.delete(foreignCache);
            assertTrue(account.changePassword("new-password", "next-password").isEmpty());
        } finally {
            if (!wallet.isClosed()) wallet.close(false);
        }
    }

    @Test
    public void testNativePasswordChangePreservesRecoveryCopiesOnSuccessAndFailure() throws Exception {
        MoneroUtils.tryLoadNativeLibrary();
        Assumptions.assumeTrue(MoneroUtils.isNativeLibraryLoaded());
        for (boolean fail : List.of(false, true)) {
            Path network = Files.createDirectories(dir.toPath().resolve(Boolean.toString(fail)).resolve("xmr_mainnet"));
            Path wallets = Files.createDirectory(network.resolve("wallet"));
            KeyStorage storage = new KeyStorage(Files.createDirectory(network.resolve("keys")).toFile());
            KeyRing ring = new KeyRing(storage, null, true);
            CoreAccountService account = new CoreAccountService(null, storage, ring);
            account.openAccount(null);
            ready(account);
            XmrWalletService service = walletService(account, mock(XmrConnectionService.class), wallets.toFile());
            Path path = wallets.resolve("haveno_XMR");
            MoneroWalletFull wallet = MoneroWalletFull.createWallet(new MoneroWalletConfig()
                    .setPath(path.toString()).setPassword("password").setNetworkType(MoneroNetworkType.MAINNET));
            String address = wallet.getPrimaryAddress();
            try {
                wallet.setAttribute("recovery-marker", "durable local state");
                wallet.save();
                MoneroWalletFull changing = wallet;
                if (fail) {
                    changing = mock(MoneroWalletFull.class, delegatesTo(wallet));
                    doAnswer(invocation -> {
                        wallet.changePassword(invocation.getArgument(0), invocation.getArgument(1));
                        throw new MoneroError("injected failure after wallet rewrite");
                    }).when(changing).changePassword(anyString(), anyString());
                }
                setField(XmrWalletBase.class, service, "wallet", changing);
                Path superseded = Files.createDirectories(wallets.resolve("backup/superseded")).resolve("old-cache");
                Files.write(superseded, new byte[] {1});
                if (fail) {
                    assertThrows(IllegalStateException.class, () -> account.changePassword(null, "new-password"));
                    assertTrue(account.isPasswordRecoveryRequired());
                    assertTrue(wallet.isClosed());
                    assertTrue(Files.exists(superseded));
                } else {
                    account.changePassword(null, "new-password");
                    assertFalse(wallet.isClosed());
                    assertTrue(Files.exists(superseded));
                }
            } finally {
                wallet.close(false);
            }
            Path snapshot;
            try (var files = Files.list(wallets.resolve("backup"))) {
                snapshot = files.filter(file -> file.getFileName().toString().startsWith("password-change-")).findFirst().orElseThrow();
            }
            assertEquals(WalletPasswordChange.getMainWalletId(address), Files.readString(snapshot.resolve(WalletPasswordChange.MAIN_WALLET_ID_FILE)));
            assertFalse(Files.exists(snapshot.resolve(".main-wallet-address")));
            String target = fail ? null : "new-password";
            MoneroWalletFull copy = MoneroWalletFull.openWalletData(target == null ? "password" : target, MoneroNetworkType.MAINNET,
                    Files.readAllBytes(snapshot.resolve("haveno_XMR.keys")), Files.readAllBytes(snapshot.resolve("haveno_XMR")), null);
            try {
                assertEquals(address, copy.getPrimaryAddress());
                assertEquals("durable local state", copy.getAttribute("recovery-marker"));
            } finally {
                copy.close(false);
            }
            Files.delete(wallets.resolve("haveno_XMR.keys"));
            assertThrows(IOException.class, () -> RecoverPassword.recover(network, target, target, List.of("new-password"), null));
            assertTrue(Files.exists(snapshot.resolve("haveno_XMR.keys")));
            Files.copy(snapshot.resolve("haveno_XMR.keys"), wallets.resolve("haveno_XMR.keys"));
            Files.copy(snapshot.resolve("haveno_XMR"), path, StandardCopyOption.REPLACE_EXISTING);
            RecoverPassword.recover(network, target, target, List.of("new-password"), null);
            MoneroWalletFull recovered = MoneroWalletFull.openWallet(path.toString(), target == null ? "password" : target, MoneroNetworkType.MAINNET);
            try {
                assertEquals(address, recovered.getPrimaryAddress());
                assertEquals("durable local state", recovered.getAttribute("recovery-marker"));
            } finally {
                recovered.close(false);
            }
        }
    }
}
