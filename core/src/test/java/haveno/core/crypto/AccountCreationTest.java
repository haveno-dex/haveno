/*
 * This file is part of Haveno.
 *
 * Haveno is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Haveno is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Haveno. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.core.crypto;

import haveno.common.config.Config;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.KeyStorage;
import haveno.common.file.FileUtil;
import haveno.core.api.AccountServiceListener;
import haveno.core.api.CoreAccountService;
import haveno.core.api.CoreApi;
import haveno.core.api.XmrConnectionService;
import haveno.core.locale.Res;
import haveno.core.offer.OpenOfferManager;
import haveno.core.user.User;
import haveno.core.xmr.wallet.XmrWalletService;
import monero.common.MoneroError;
import monero.common.MoneroUtils;
import monero.daemon.model.MoneroNetworkType;
import monero.wallet.MoneroWalletFull;
import monero.wallet.MoneroWalletRpc;
import monero.wallet.model.MoneroWalletConfig;
import org.junit.jupiter.api.Assumptions;
import monero.common.MoneroRpcConnection;
import monero.wallet.MoneroWallet;
import org.junit.jupiter.api.Test;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

public class AccountCreationTest extends AbstractAccountTest {

    @Test
    public void testLegacyMainnetDataBlocksStartupWithoutChangingEitherAccount() throws Exception {
        Config stagenet = new Config("--appDataDir=" + dir, "--baseCurrencyNetwork=XMR_STAGENET");
        Config config = new Config("--appDataDir=" + dir);
        Res.setup();
        KeyStorage storage = new KeyStorage(config.keyStorageDir);
        CoreAccountService account = new CoreAccountService(config, storage, new KeyRing(storage));
        account.checkForLegacyMainnetData();
        Path legacy;
        try {
            legacy = dir.toPath().resolve("xmr_ma\u0131nnet");
        } catch (InvalidPathException e) {
            return; // startup passed on a filesystem that cannot represent the legacy name
        }
        Assumptions.assumeTrue(Files.notExists(legacy)); // some filesystems treat the two names as the same directory
        Files.createDirectories(legacy.resolve("tor"));
        Files.writeString(legacy.resolve("tor/torrc"), "tor");
        for (String name : List.of("keys", "wallet", "db")) {
            Path folder = Files.createDirectory(legacy.resolve(name));
            account.checkForLegacyMainnetData();
            Path file = Files.writeString(folder.resolve("data"), "legacy");
            assertThrows(IllegalStateException.class, account::checkForLegacyMainnetData);
            assertEquals("legacy", Files.readString(file));
            Files.delete(file);
        }

        Path current = Files.writeString(config.keyStorageDir.toPath().resolve("sig.key"), "current");
        Path old = Files.writeString(legacy.resolve("keys/sig.key"), "old");
        assertThrows(IllegalStateException.class, account::checkForLegacyMainnetData);
        assertEquals("current", Files.readString(current));
        assertEquals("old", Files.readString(old));
        new CoreAccountService(stagenet, keyStorage, keyRing).checkForLegacyMainnetData();
    }

    @Test
    public void testCreateAccountFromSeedValidatesAndCreatesWalletBeforeKeys() throws Exception {
        KeyStorage storage = new KeyStorage(Files.createDirectory(new File(dir, "seed-import").toPath()).toFile());
        CoreAccountService account = new CoreAccountService(null, storage, new KeyRing(storage));
        XmrWalletService wallet = mock(XmrWalletService.class);
        CoreApi api = seedRestoreApi(account, wallet, mock(OpenOfferManager.class));
        for (String seed : Arrays.asList(null, "", " \n ")) {
            assertEquals("Wallet seed is required", assertThrows(IllegalArgumentException.class,
                    () -> api.createAccountFromSeed("password", seed, null, null)).getMessage());
        }
        assertEquals("Invalid wallet seed", assertThrows(IllegalArgumentException.class,
                () -> api.createAccountFromSeed("password", "invalid seed", null, null)).getMessage());
        assertEquals("Wallet seed is required", assertThrows(IllegalArgumentException.class,
                () -> api.createAccountFromSeed("password", " ", 100L, null)).getMessage());
        assertEquals("Specify either a restore height or a restore date", assertThrows(IllegalArgumentException.class,
                () -> api.createAccountFromSeed("password", "seed", 100L, "2020-01-01")).getMessage());
        verify(wallet, never()).createMainWalletFromSeed(any(), any(), any());
        assertFalse(account.accountExists());

        // the wallet is created with the account password before the keys exist
        doReturn(true).when(wallet).isSeedValid("seed words");
        doAnswer(invocation -> {
            assertFalse(account.accountExists());
            assertEquals("password", account.getPassword());
            return null;
        }).when(wallet).createMainWalletFromSeed("seed words", null, LocalDate.of(2020, 2, 29));
        api.createAccountFromSeed("password", " seed\n words ", null, " 2020-02-29 ");
        verify(wallet).createMainWalletFromSeed("seed words", null, LocalDate.of(2020, 2, 29));
        assertTrue(account.isAccountOpen());

        // an existing account is rejected before the seed is validated
        clearInvocations(wallet);
        assertEquals("Cannot create account if account already exists", assertThrows(IllegalStateException.class,
                () -> api.createAccountFromSeed("password", "other seed words", null, null)).getMessage());
        verify(wallet, never()).isSeedValid(any());
        assertEquals("password", account.getPassword());
    }

    @Test
    public void testFailedWalletCreationLeavesNoAccount() throws Exception {
        KeyStorage storage = new KeyStorage(Files.createDirectory(new File(dir, "failed-import").toPath()).toFile());
        CoreAccountService account = new CoreAccountService(null, storage, new KeyRing(storage));
        XmrWalletService wallet = mock(XmrWalletService.class);
        doReturn(true).when(wallet).isSeedValid("seed");
        doThrow(new IllegalStateException("wallet creation failed")).when(wallet).createMainWalletFromSeed("seed", 0L, null);
        CoreApi api = seedRestoreApi(account, wallet, mock(OpenOfferManager.class));
        assertEquals("wallet creation failed", assertThrows(IllegalStateException.class,
                () -> api.createAccountFromSeed("password", "seed", 0L, null)).getMessage());
        assertFalse(account.accountExists());
        assertNull(account.getPassword());
        api.createAccount("password");
        assertTrue(account.isAccountOpen());
    }

    @Test
    public void testAccountCreatedListenerFailurePreservesPassword() throws Exception {
        KeyStorage storage = new KeyStorage(Files.createDirectory(new File(dir, "created-listener-failure").toPath()).toFile());
        CoreAccountService account = new CoreAccountService(null, storage, new KeyRing(storage));
        AccountServiceListener listener = mock(AccountServiceListener.class);
        doThrow(new IllegalStateException("listener failed")).when(listener).onAccountCreated();
        account.addListener(listener);
        assertEquals("listener failed", assertThrows(IllegalStateException.class, () -> account.createAccount("password")).getMessage());
        assertTrue(account.isAccountOpen());
        assertEquals("password", account.getPassword());
    }

    @Test
    public void testCreateAccountRetainsWalletOrphanedByInterruptedImport() throws Exception {
        KeyStorage storage = new KeyStorage(Files.createDirectory(new File(dir, "orphan-import").toPath()).toFile());
        CoreAccountService account = new CoreAccountService(new Config("--appDataDir=" + dir), storage, new KeyRing(storage));
        XmrWalletService service = walletService(account);
        Files.write(walletDir.toPath().resolve("haveno_XMR.keys"), new byte[] {1}); // created from a seed with another password
        account.createAccount(null);
        assertTrue(account.isAccountOpen());
        assertFalse(service.walletExists("haveno_XMR"));
        File[] replaced = new File(walletDir, "backup").listFiles(file -> file.getName().startsWith("replaced-"));
        assertArrayEquals(new byte[] {1}, Files.readAllBytes(new File(replaced[0], "haveno_XMR.keys").toPath()));
    }

    @Test
    public void testFailedWalletBackupFlushPreservesOrphanAndLeavesNoAccount() throws Exception {
        KeyStorage storage = new KeyStorage(Files.createDirectory(new File(dir, "failed-retention").toPath()).toFile());
        CoreAccountService account = new CoreAccountService(null, storage, new KeyRing(storage));
        XmrWalletService service = walletService(account);
        Path keys = Files.write(walletDir.toPath().resolve("haveno_XMR.keys"), new byte[] {1});
        Path cache = Files.write(walletDir.toPath().resolve("haveno_XMR"), new byte[] {2});
        try (var files = mockStatic(FileUtil.class, CALLS_REAL_METHODS)) {
            files.when(() -> FileUtil.syncDirectory(walletDir.toPath().resolve("backup")))
                    .thenThrow(new IOException("injected backup flush failure"));
            assertTrue(assertThrows(IllegalStateException.class, () -> account.createAccount("password"))
                    .getMessage().startsWith("Could not flush wallet backup directory"));
        }
        assertFalse(account.accountExists());
        assertNull(account.getPassword());
        assertTrue(service.walletExists("haveno_XMR"));
        assertArrayEquals(new byte[] {1}, Files.readAllBytes(keys));
        assertArrayEquals(new byte[] {2}, Files.readAllBytes(cache));
    }

    @Test
    public void testFailedOrphanRemovalFlushLeavesNoAccount() throws Exception {
        KeyStorage storage = new KeyStorage(Files.createDirectory(new File(dir, "failed-orphan-removal").toPath()).toFile());
        CoreAccountService account = new CoreAccountService(null, storage, new KeyRing(storage));
        XmrWalletService service = walletService(account);
        Path keys = Files.write(walletDir.toPath().resolve("haveno_XMR.keys"), new byte[] {1});
        Files.write(walletDir.toPath().resolve("haveno_XMR"), new byte[] {2});
        try (var files = mockStatic(FileUtil.class, CALLS_REAL_METHODS)) {
            files.when(() -> FileUtil.syncDirectory(walletDir.toPath())).thenAnswer(invocation -> {
                if (!Files.exists(keys)) throw new IOException("injected removal flush failure");
                return invocation.callRealMethod();
            });
            assertThrows(IllegalStateException.class, () -> account.createAccount("password"));
        }
        assertFalse(account.accountExists());
        assertNull(account.getPassword());
        assertFalse(service.walletExists("haveno_XMR"));
        File[] replaced = new File(walletDir, "backup").listFiles(file -> file.getName().startsWith("replaced-"));
        assertEquals(1, replaced.length);
        assertArrayEquals(new byte[] {1}, Files.readAllBytes(new File(replaced[0], "haveno_XMR.keys").toPath()));
        assertArrayEquals(new byte[] {2}, Files.readAllBytes(new File(replaced[0], "haveno_XMR").toPath()));
    }

    @Test
    public void testCreateAccountFromSeedCreatesNativeWalletOffline() throws Exception {
        MoneroUtils.tryLoadNativeLibrary();
        Assumptions.assumeTrue(MoneroUtils.isNativeLibraryLoaded());
        KeyStorage storage = new KeyStorage(Files.createDirectory(new File(dir, "native-import").toPath()).toFile());
        CoreAccountService account = new CoreAccountService(null, storage, new KeyRing(storage));
        XmrWalletService service = creatingWalletService(account);
        MoneroNetworkType network = XmrWalletService.getMoneroNetworkType();
        MoneroWalletFull source = MoneroWalletFull.createWallet(new MoneroWalletConfig().setNetworkType(network));
        String seed = source.getSeed();
        String address = source.getPrimaryAddress();
        source.close(false);
        Path path = walletDir.toPath().resolve("haveno_XMR");
        Files.write(path.resolveSibling("haveno_XMR.keys"), new byte[] {1}); // left by a creation interrupted before the keys were written
        seedRestoreApi(account, service, mock(OpenOfferManager.class)).createAccountFromSeed("password", seed, 12345L, null);
        assertTrue(account.isAccountOpen());
        MoneroWalletFull created = MoneroWalletFull.openWallet(path.toString(), "password", network);
        try {
            assertEquals(seed, created.getSeed());
            assertEquals(address, created.getPrimaryAddress());
            assertEquals(12345L, created.getRestoreHeight());
            assertEquals("12345", created.getAttribute("haveno.restoreHeight"));
        } finally {
            created.close(false);
        }
        File[] replaced = new File(walletDir, "backup").listFiles(file -> file.getName().startsWith("replaced-"));
        assertEquals(1, replaced.length);
        assertArrayEquals(new byte[] {1}, Files.readAllBytes(new File(replaced[0], "haveno_XMR.keys").toPath()));
    }

    @Test
    public void testRpcSeedImportRecoversCreationDateAfterRestart() throws Exception {
        Path binary = Path.of("src/main/resources/bin", XmrWalletService.MONERO_WALLET_RPC_NAME).toAbsolutePath();
        Assumptions.assumeTrue(Files.isExecutable(binary));
        MoneroUtils.tryLoadNativeLibrary();
        Assumptions.assumeTrue(MoneroUtils.isNativeLibraryLoaded());
        KeyStorage storage = new KeyStorage(Files.createDirectory(new File(dir, "rpc-import").toPath()).toFile());
        CoreAccountService account = new CoreAccountService(null, storage, new KeyRing(storage));
        XmrWalletService service = walletService(account);
        MoneroWalletFull source = MoneroWalletFull.createWallet(new MoneroWalletConfig().setNetworkType(XmrWalletService.getMoneroNetworkType()));
        String seed = source.getSeed();
        String address = source.getPrimaryAddress();
        source.close(false);
        LocalDate date = LocalDate.of(2020, 2, 29);
        long height = XmrWalletService.estimateHeightForDate(date);
        Method estimate = XmrWalletService.class.getDeclaredMethod("estimateHeightTimestamp", long.class);
        estimate.setAccessible(true);

        try (var paths = mockStatic(XmrWalletService.class, CALLS_REAL_METHODS)) {
            paths.when(XmrWalletService::getMoneroWalletRpcPath).thenReturn(binary.toString());
            seedRestoreApi(account, service, mock(OpenOfferManager.class)).createAccountFromSeed("password", seed, null, date.toString());

            // no wallet initialization or user-data persistence before recreating the account and services
            CoreAccountService reopened = new CoreAccountService(null, storage, new KeyRing(storage));
            reopened.openAccount("password");
            String[] fallbackAttributes = {"", "invalid", "-1"};
            for (int reopen = 0; reopen <= fallbackAttributes.length + 2; reopen++) {
                XmrConnectionService connections = mock(XmrConnectionService.class);
                doReturn(new MoneroRpcConnection("http://127.0.0.1:1")).when(connections).getConnection();
                doReturn(true).when(connections).isConnectionLocalHost();
                XmrWalletService restarted = spy(walletService(reopened, connections, walletDir));
                User user = mock(User.class);
                setField(XmrWalletService.class, restarted, "user", user);
                boolean dateSaved = reopen == fallbackAttributes.length + 2;
                if (dateSaved) doReturn((long) estimate.invoke(null, height)).when(user).getWalletCreationDate();

                // a failed metadata RPC must not prevent opening, and a saved date needs no metadata RPC
                // the first handle reads the metadata, since Windows reopens the wallet after backing it up
                List<MoneroRpcConnection> metadataConnections = new ArrayList<>();
                if (reopen > fallbackAttributes.length) {
                    doAnswer(invocation -> {
                        MoneroWalletRpc rpc = (MoneroWalletRpc) invocation.callRealMethod();
                        MoneroRpcConnection connection = spy(rpc.getRpcConnection());
                        doThrow(new MoneroError("metadata unavailable")).when(connection).sendJsonRequest(eq("get_attribute"), any());
                        setField(MoneroWalletRpc.class, rpc, "rpc", connection);
                        metadataConnections.add(connection);
                        return rpc;
                    }).when(restarted).openWallet(anyString(), any(), anyBoolean(), anyBoolean());
                }
                try {
                    MoneroWallet wallet = openMainWallet(restarted);
                    assertTrue(wallet instanceof MoneroWalletRpc);
                    assertEquals(address, wallet.getPrimaryAddress());
                    if (reopen == 0) verify(user).setWalletCreationDate((long) estimate.invoke(null, height));
                    else verify(user, never()).setWalletCreationDate(anyLong()); // absent or malformed attributes preserve the legacy fallback
                    if (dateSaved) for (MoneroRpcConnection connection : metadataConnections) verify(connection, never()).sendJsonRequest(eq("get_attribute"), any());
                    else if (reopen > fallbackAttributes.length) verify(metadataConnections.get(0)).sendJsonRequest(eq("get_attribute"), any());
                    if (reopen < fallbackAttributes.length) wallet.setAttribute("haveno.restoreHeight", fallbackAttributes[reopen]);
                } finally {
                    closeMainWallet(restarted);
                }
            }
        }
    }

    @Test
    public void testFailedImportMetadataClosesWalletAndLeavesNoAccount() throws Exception {
        KeyStorage storage = new KeyStorage(Files.createDirectory(new File(dir, "failed-import-metadata").toPath()).toFile());
        CoreAccountService account = new CoreAccountService(null, storage, new KeyRing(storage));
        XmrWalletService service = creatingWalletService(account);
        MoneroWalletFull wallet = mockWallet();
        doThrow(new IllegalStateException("metadata failed")).when(wallet).setAttribute("haveno.restoreHeight", "12345");
        try (var utils = mockStatic(MoneroUtils.class, CALLS_REAL_METHODS);
             var wallets = mockStatic(MoneroWalletFull.class)) {
            utils.when(MoneroUtils::isNativeLibraryLoaded).thenReturn(true);
            wallets.when(() -> MoneroWalletFull.createWallet(any(MoneroWalletConfig.class))).thenReturn(wallet);
            assertEquals("metadata failed", assertThrows(IllegalStateException.class,
                    () -> account.createAccount("password", () -> service.createMainWalletFromSeed("seed", 12345L, null))).getMessage());
            verify(wallet).close(false);
            assertFalse(account.accountExists());
            assertNull(account.getPassword());
        }
    }

    @Test
    public void testPasswordRequiredRejectsAccountCreationBeforeCreatingWalletOrKeys() throws Exception {
        KeyStorage storage = new KeyStorage(Files.createDirectory(new File(dir, "required-password").toPath()).toFile());
        CoreAccountService account = new CoreAccountService(new Config("--appDataDir=" + dir, "--passwordRequired=true"), storage, new KeyRing(storage));
        Runnable createWallet = () -> { throw new AssertionError("wallet creation ran without a password"); };
        assertThrows(IllegalArgumentException.class, () -> account.createAccount(null, createWallet));
        assertThrows(IllegalArgumentException.class, () -> account.createAccount("", createWallet));
        assertFalse(account.accountExists());
        assertNull(account.getPassword());
        account.createAccount("test-password");
        assertTrue(account.accountExists());
        account.verifyPassword("test-password");
    }

    @Test
    public void testCreatingAccountWithEmptyPasswordUsesUnsetPassword() throws Exception {
        KeyStorage storage = new KeyStorage(Files.createDirectory(new File(dir, "empty-password").toPath()).toFile());
        CoreAccountService account = new CoreAccountService(new Config("--appDataDir=" + dir), storage, new KeyRing(storage));
        account.createAccount("");
        ready(account);
        assertNull(account.getPassword());
        account.changePassword("", "new-password");
        CoreAccountService restarted = new CoreAccountService(null, storage, new KeyRing(storage));
        restarted.openAccount("new-password");
        assertEquals("new-password", restarted.getPassword());
    }
}
