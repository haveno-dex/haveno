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

import haveno.common.file.FileUtil;
import haveno.common.handlers.ErrorMessageHandler;
import haveno.core.api.AccountServiceListener;
import haveno.core.api.CoreAccountService;
import haveno.core.api.CoreApi;
import haveno.core.api.XmrConnectionService;
import haveno.core.offer.OpenOfferManager;
import haveno.core.xmr.wallet.XmrWalletBase;
import haveno.core.xmr.wallet.XmrWalletService;
import monero.common.MoneroUtils;
import monero.daemon.model.MoneroNetworkType;
import monero.wallet.MoneroWalletFull;
import monero.wallet.model.MoneroWalletConfig;
import org.junit.jupiter.api.Assumptions;
import monero.common.TaskLooper;
import monero.wallet.MoneroWallet;
import org.junit.jupiter.api.Test;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

public class SeedRestoreTest extends AbstractAccountTest {

    @Test
    public void testSeedRestoreValidatesBeforeRemovingOffers() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService wallet = mock(XmrWalletService.class);
        OpenOfferManager offers = mock(OpenOfferManager.class);
        CoreApi api = seedRestoreApi(account, wallet, offers);
        for (String seed : Arrays.asList(null, "", " \n ", "invalid seed")) {
            assertThrows(IllegalArgumentException.class, () -> api.restoreXmrWalletFromSeed(seed, 0L, null, null));
        }
        for (long height : new long[] {-1, 1L << 53, Long.MAX_VALUE}) {
            assertTrue(assertThrows(IllegalArgumentException.class,
                    () -> api.restoreXmrWalletFromSeed("seed", height, null, null)).getMessage().startsWith("Restore height"));
        }
        for (String date : Arrays.asList("2023-02-29", "2020-02-30", "2020-13-01", "2020-1-01", "2020-01-01T00:00:00Z",
                "+2020-01-01", "10000-01-01", LocalDate.now(ZoneOffset.UTC).plusDays(1).toString())) {
            assertTrue(assertThrows(IllegalArgumentException.class,
                    () -> api.restoreXmrWalletFromSeed("seed", null, date, null)).getMessage().startsWith("Restore date"));
        }
        for (long height : new long[] {0, 12345}) {
            assertEquals("Specify either a restore height or a restore date", assertThrows(IllegalArgumentException.class,
                    () -> api.restoreXmrWalletFromSeed("seed", height, "2020-01-01", null)).getMessage());
        }
        verify(offers, never()).removeAllOpenOffers(any(), any());
        verify(wallet, never()).restoreWalletFromSeed(any(), any(), any());
        assertTrue(account.isAccountOpen());
    }

    @Test
    public void testSeedRestoreForwardsOptionalDate() throws Exception {
        for (String restoreDate : Arrays.asList(null, "", "  ", "0000-01-01", " 2020-02-29 ", LocalDate.now(ZoneOffset.UTC).toString())) {
            CoreAccountService account = account(null);
            XmrWalletService wallet = mock(XmrWalletService.class);
            doReturn(true).when(wallet).isSeedValid("seed");
            OpenOfferManager offers = mock(OpenOfferManager.class);
            doAnswer(invocation -> {
                invocation.<Runnable>getArgument(0).run();
                return null;
            }).when(offers).removeAllOpenOffers(any(), any());
            seedRestoreApi(account, wallet, offers).restoreXmrWalletFromSeed("seed", null, restoreDate, null);
            LocalDate expectedDate = restoreDate == null || restoreDate.trim().isEmpty() ? null : LocalDate.parse(restoreDate.trim());
            verify(wallet).restoreWalletFromSeed("seed", null, expectedDate);
        }
    }

    @Test
    public void testSeedRestoreAcceptsMaximumClientHeight() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService wallet = mock(XmrWalletService.class);
        doReturn(true).when(wallet).isSeedValid("seed");
        OpenOfferManager offers = mock(OpenOfferManager.class);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(offers).removeAllOpenOffers(any(), any());
        long height = (1L << 53) - 1;
        seedRestoreApi(account, wallet, offers).restoreXmrWalletFromSeed("seed", height, null, null);
        verify(wallet).restoreWalletFromSeed("seed", height, null);
        Method estimate = XmrWalletService.class.getDeclaredMethod("estimateHeightTimestamp", long.class);
        estimate.setAccessible(true);
        assertTrue((long) estimate.invoke(null, height) > 0);
    }

    @Test
    public void testSeedRestoreRequiresUsableAccount() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService wallet = mock(XmrWalletService.class);
        CoreApi api = seedRestoreApi(account, wallet, mock(OpenOfferManager.class));
        account.closeAccount();
        assertThrows(IllegalStateException.class, () -> api.restoreXmrWalletFromSeed("seed", 0L, null, null));
        account.openAccount(null);
        account.requirePasswordRecovery();
        assertThrows(IllegalStateException.class, () -> api.restoreXmrWalletFromSeed("seed", 0L, null, null));
        verify(wallet, never()).isSeedValid(any());
    }

    @Test
    public void testSeedRestoreStopsOnOfferRemovalFailure() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService wallet = mock(XmrWalletService.class);
        doReturn(true).when(wallet).isSeedValid("seed");
        OpenOfferManager offers = mock(OpenOfferManager.class);
        doAnswer(invocation -> {
            invocation.<ErrorMessageHandler>getArgument(1).handleErrorMessage("removal failed");
            return null;
        }).when(offers).removeAllOpenOffers(any(), any());
        AccountServiceListener listener = mock(AccountServiceListener.class);
        account.addListener(listener);
        CoreApi api = seedRestoreApi(account, wallet, offers);
        assertEquals("removal failed", assertThrows(IllegalStateException.class,
                () -> api.restoreXmrWalletFromSeed("seed", 0L, null, null)).getMessage());
        verify(wallet, never()).restoreWalletFromSeed(any(), any(), any());
        verify(listener, never()).onWalletRestored(any());
        account.closeAccount();
    }

    @Test
    public void testSeedRestoreRequiresDaemonConnectionBeforeRemovingOffers() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService wallet = mock(XmrWalletService.class);
        doReturn(true).when(wallet).isSeedValid("seed");
        OpenOfferManager offers = mock(OpenOfferManager.class);
        CoreApi api = seedRestoreApi(account, wallet, offers);
        XmrConnectionService connections = wallet.getXmrConnectionService();
        for (Boolean connected : Arrays.asList(null, false)) {
            doReturn(connected).when(connections).isConnected();
            assertTrue(assertThrows(IllegalStateException.class,
                    () -> api.restoreXmrWalletFromSeed("seed", 0L, null, null)).getMessage().contains("no connection"));
        }
        verify(offers, never()).removeAllOpenOffers(any(), any());
        verify(wallet, never()).restoreWalletFromSeed(any(), any(), any());
        assertTrue(account.isAccountOpen());
    }

    @Test
    public void testSeedRestoreWaitsForOfferRemovalAndRestartsOnlyAfterSuccess() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService wallet = mock(XmrWalletService.class);
        doReturn(true).when(wallet).isSeedValid("seed words");
        OpenOfferManager offers = mock(OpenOfferManager.class);
        CompletableFuture<Runnable> removal = new CompletableFuture<>();
        doAnswer(invocation -> {
            removal.complete(invocation.getArgument(0));
            return null;
        }).when(offers).removeAllOpenOffers(any(), any());
        AccountServiceListener listener = mock(AccountServiceListener.class);
        account.addListener(listener);
        CoreApi api = seedRestoreApi(account, wallet, offers);
        CompletableFuture<Void> restore = CompletableFuture.runAsync(() -> api.restoreXmrWalletFromSeed("  seed\n words  ", 12345L, null, null));
        try {
            Runnable removed = removal.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            verify(wallet, never()).restoreWalletFromSeed(any(), any(), any());
            verify(listener, never()).onWalletRestored(any());
            removed.run();
            restore.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            verify(wallet).restoreWalletFromSeed("seed words", 12345L, null);
            verify(listener).onWalletRestored(null);
            verify(listener, never()).onAccountRestored(any());
            assertThrows(IllegalStateException.class, account::closeAccount);
            assertThrows(IllegalStateException.class, () -> account.changePassword(null, "new-password"));
        } finally {
            removal.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).run();
            restore.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    public void testFailedSeedRestoreDoesNotRestartOrLockAccount() throws Exception {
        CoreAccountService account = account(null);
        XmrWalletService wallet = mock(XmrWalletService.class);
        doReturn(true).when(wallet).isSeedValid("seed");
        doThrow(new IllegalStateException("wallet creation failed")).when(wallet).restoreWalletFromSeed("seed", 0L, null);
        OpenOfferManager offers = mock(OpenOfferManager.class);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(offers).removeAllOpenOffers(any(), any());
        AccountServiceListener listener = mock(AccountServiceListener.class);
        account.addListener(listener);
        CoreApi api = seedRestoreApi(account, wallet, offers);
        assertEquals("wallet creation failed", assertThrows(IllegalStateException.class,
                () -> api.restoreXmrWalletFromSeed("seed", 0L, null, null)).getMessage());
        verify(listener, never()).onWalletRestored(any());
        assertTrue(account.isAccountOpen());
        account.closeAccount();
    }

    @Test
    public void testShutdownWaitsForSeedRestoreAndPreventsFurtherRestores() throws Exception {
        CoreAccountService account = account(null);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        CompletableFuture<Void> restore = CompletableFuture.runAsync(() -> account.withWalletRestore(() -> {
            started.countDown();
            assertDoesNotThrow(() -> assertTrue(proceed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)));
            throw new IllegalStateException("restore failed");
        }, null));
        try {
            assertTrue(started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            CompletableFuture<Void> shutdown = account.onShutDownStarted();
            assertFalse(shutdown.isDone());
            proceed.countDown();
            assertThrows(ExecutionException.class, () -> restore.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            shutdown.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertThrows(IllegalStateException.class, () -> account.withWalletRestore(() -> {}, null));
        } finally {
            proceed.countDown();
        }
    }

    @Test
    public void testSeedRestoreReplacesNativeWalletAndPreservesOldWalletBackup() throws Exception {
        restoreNativeWalletAndCheckBackup("");
    }

    @Test
    public void testSeedRestoreFromDateReplacesNativeWalletAndPreservesOldWalletBackup() throws Exception {
        restoreNativeWalletAndCheckBackup("2020-02-29");
    }

    @Test
    public void testSeedRestoreFromPreGenesisDateScansFromGenesis() throws Exception {
        restoreNativeWalletAndCheckBackup("2010-01-01");
    }

    @Test
    public void testSeedRestoreRecoversAfterInterruptedWalletMoves() throws Exception {
        for (int move = 1; move <= 6; move++) restoreWithInterruptedMove(move, true);
    }

    @Test
    public void testSeedRestoreRecoversAfterWalletMoveIoFailures() throws Exception {
        for (int move = 1; move <= 6; move++) restoreWithInterruptedMove(move, false);
    }

    private void restoreWithInterruptedMove(int interruptedMove, boolean abrupt) throws Exception {
        MoneroUtils.tryLoadNativeLibrary();
        Assumptions.assumeTrue(MoneroUtils.isNativeLibraryLoaded());
        File wallets = Files.createDirectory(walletDir.toPath().resolve((abrupt ? "crash-" : "io-") + interruptedMove)).toFile();
        CoreAccountService account = account(null);
        XmrWalletService service = creatingWalletService(account, wallets);
        MoneroNetworkType network = XmrWalletService.getMoneroNetworkType();
        MoneroWalletFull source = MoneroWalletFull.createWallet(new MoneroWalletConfig().setNetworkType(network));
        String seed = source.getSeed();
        String restoredAddress = source.getPrimaryAddress();
        source.close(false);
        Path main = wallets.toPath().resolve("haveno_XMR");
        Path staged = wallets.toPath().resolve("haveno_XMR_restore");
        MoneroWalletFull original = MoneroWalletFull.createWallet(new MoneroWalletConfig()
                .setPath(main.toString()).setPassword("password").setNetworkType(network));
        String originalAddress = original.getPrimaryAddress();
        original.setAttribute("backup-marker", "original cache state");
        setField(XmrWalletBase.class, service, "wallet", original);
        Files.writeString(main.resolveSibling("haveno_XMR.address.txt"), originalAddress);
        AtomicInteger moves = new AtomicInteger();
        AtomicReference<Path> movedFile = new AtomicReference<>();
        Error interruption = new Error("injected interruption");
        try (var files = mockStatic(FileUtil.class, CALLS_REAL_METHODS);
             var pollers = mockConstruction(TaskLooper.class)) {
            files.when(() -> FileUtil.atomicReplace(any(File.class), any(File.class))).thenAnswer(invocation -> {
                if (moves.get() == 0) {
                    // exercise the address-file move even on mainnet, where it is normally absent
                    Path address = staged.resolveSibling("haveno_XMR_restore.address.txt");
                    Files.writeString(address, restoredAddress);
                    FileUtil.syncFileAndDirectory(address);
                }
                invocation.callRealMethod();
                movedFile.set(invocation.<File>getArgument(1).toPath());
                moves.incrementAndGet();
                return null;
            });
            files.when(() -> FileUtil.syncFileAndDirectory(any(Path.class))).thenAnswer(invocation -> {
                invocation.callRealMethod();
                if (invocation.getArgument(0).equals(movedFile.get()) && moves.get() == interruptedMove) {
                    if (abrupt) throw interruption;
                    throw new IOException("injected move flush failure");
                }
                return null;
            });
            if (abrupt) assertSame(interruption, assertThrows(Error.class, () -> service.restoreWalletFromSeed(seed, 12345L, null)));
            else assertThrows(RuntimeException.class, () -> service.restoreWalletFromSeed(seed, 12345L, null));
            assertEquals(interruptedMove, moves.get());
        } finally {
            closeMainWallet(service);
        }

        File[] backups = new File(wallets, "backup").listFiles(file -> file.getName().startsWith("replaced-"));
        assertEquals(1, backups.length);
        Path backup = backups[0].toPath();
        Path oldKeys = interruptedMove < 3 ? main.resolveSibling("haveno_XMR.keys") : backup.resolve("haveno_XMR.keys");
        // an interruption during retention can split the keys and cache, but both must remain recoverable
        MoneroWalletFull retained = MoneroWalletFull.openWalletData("password", network,
                Files.readAllBytes(oldKeys), Files.readAllBytes(backup.resolve("haveno_XMR")), null);
        try {
            assertEquals(originalAddress, retained.getPrimaryAddress());
            assertEquals("original cache state", retained.getAttribute("backup-marker"));
        } finally {
            retained.close(false);
        }

        XmrWalletService restarted = creatingWalletService(account, wallets);
        doReturn(true).when(restarted.getXmrConnectionService()).isConnectionLocalHost();
        try {
            MoneroWallet wallet = openMainWallet(restarted);
            assertEquals(interruptedMove < 3 ? originalAddress : restoredAddress, wallet.getPrimaryAddress());
            if (interruptedMove >= 3) assertEquals(12345L, ((MoneroWalletFull) wallet).getRestoreHeight());
        } finally {
            closeMainWallet(restarted);
        }
        assertTrue(Files.exists(main));
        assertTrue(Files.exists(main.resolveSibling("haveno_XMR.keys")));
        assertEquals(interruptedMove < 3, Files.exists(staged.resolveSibling("haveno_XMR_restore.keys")));
    }

    private void restoreNativeWalletAndCheckBackup(String restoreDate) throws Exception {
        MoneroUtils.tryLoadNativeLibrary();
        Assumptions.assumeTrue(MoneroUtils.isNativeLibraryLoaded());
        CoreAccountService account = account(null);
        XmrWalletService service = creatingWalletService(account);
        MoneroNetworkType network = XmrWalletService.getMoneroNetworkType();
        MoneroWalletFull source = MoneroWalletFull.createWallet(new MoneroWalletConfig().setNetworkType(network));
        String seed = source.getSeed();
        String restoredAddress = source.getPrimaryAddress();
        source.close(false);
        Path path = walletDir.toPath().resolve("haveno_XMR");
        MoneroWalletFull original = MoneroWalletFull.createWallet(new MoneroWalletConfig()
                .setPath(path.toString()).setPassword("password").setNetworkType(network));
        String originalAddress = original.getPrimaryAddress();
        original.save();

        // read keys with the wallet closed because Windows locks the file
        original.close(false);
        byte[] keys = Files.readAllBytes(path.resolveSibling("haveno_XMR.keys"));
        original = MoneroWalletFull.openWallet(path.toString(), "password", network);
        setField(XmrWalletBase.class, service, "wallet", original);
        OpenOfferManager offers = mock(OpenOfferManager.class);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(offers).removeAllOpenOffers(any(), any());
        CoreApi api = seedRestoreApi(account, service, offers);
        try {
            assertThrows(IllegalArgumentException.class, () -> api.restoreXmrWalletFromSeed("invalid seed", 0L, null, null));
            assertFalse(original.isClosed());
            verify(offers, never()).removeAllOpenOffers(any(), any());
            original.close(false);
            assertArrayEquals(keys, Files.readAllBytes(path.resolveSibling("haveno_XMR.keys")));
            original = MoneroWalletFull.openWallet(path.toString(), "password", network);
            setField(XmrWalletBase.class, service, "wallet", original);

            Long restoreHeight = restoreDate.isEmpty() ? 12345L : null;
            long expectedHeight = restoreDate.isEmpty() ? 12345L : XmrWalletService.estimateHeightForDate(LocalDate.parse(restoreDate));
            api.restoreXmrWalletFromSeed(seed, restoreHeight, restoreDate, null);
            assertTrue(original.isClosed());
            MoneroWalletFull restored = MoneroWalletFull.openWallet(path.toString(), "password", network);
            try {
                assertEquals(seed, restored.getSeed());
                assertEquals(restoredAddress, restored.getPrimaryAddress());
                assertEquals(expectedHeight, restored.getRestoreHeight());
            } finally {
                restored.close(false);
            }
            File[] replaced = new File(walletDir, "backup").listFiles(file -> file.getName().startsWith("replaced-"));
            assertEquals(1, replaced.length);
            MoneroWalletFull backup = MoneroWalletFull.openWalletData("password", network,
                    Files.readAllBytes(new File(replaced[0], "haveno_XMR.keys").toPath()),
                    Files.readAllBytes(new File(replaced[0], "haveno_XMR").toPath()), null);
            try {
                assertEquals(originalAddress, backup.getPrimaryAddress());
            } finally {
                backup.close(false);
            }
        } finally {
            original.close(false);
        }
    }
}
