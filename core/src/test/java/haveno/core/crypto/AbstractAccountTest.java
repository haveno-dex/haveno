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

import com.google.common.collect.ImmutableList;
import haveno.common.config.Config;
import haveno.common.crypto.CryptoException;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.KeyStorage;
import haveno.common.file.FileUtil;
import haveno.common.persistence.PersistenceManager;
import haveno.core.api.CoreAccountService;
import haveno.core.api.CoreApi;
import haveno.core.app.AppStartupState;
import haveno.core.api.XmrConnectionService;
import haveno.core.offer.OpenOfferManager;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.TradeManager;
import haveno.core.user.Preferences;
import haveno.core.user.User;
import haveno.core.xmr.model.EncryptedConnectionList;
import haveno.core.xmr.model.XmrAddressEntryList;
import haveno.core.xmr.setup.WalletsSetup;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.core.xmr.wallet.WalletsManager;
import monero.wallet.MoneroWalletFull;
import monero.common.MoneroRpcConnection;
import monero.wallet.MoneroWallet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.lang.reflect.Method;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

public abstract class AbstractAccountTest {
    protected KeyRing keyRing;
    protected File dir;
    protected File walletDir;
    protected KeyStorage keyStorage;
    private XmrWalletService previousWalletService;
    private TradeManager previousTradeManager;
    protected final List<CoreAccountService> accounts = new ArrayList<>();
    protected static final long TIMEOUT_SECONDS = 60; // background file work runs far slower on CI runners

    @BeforeEach
    public void setup() throws CertificateException, NoSuchAlgorithmException, KeyStoreException, IOException, CryptoException {

        dir = File.createTempFile("temp_tests", "");
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
        //noinspection ResultOfMethodCallIgnored
        dir.mkdir();
        previousWalletService = HavenoUtils.xmrWalletService;
        previousTradeManager = HavenoUtils.tradeManager;
        walletDir = Files.createDirectory(new File(dir, "wallet").toPath()).toFile();
        keyStorage = new KeyStorage(dir);
        keyRing = new KeyRing(keyStorage, null, true);
    }

    @AfterEach
    public void tearDown() throws IOException {
        accounts.forEach(CoreAccountService::onShutDownStarted);
        HavenoUtils.xmrWalletService = previousWalletService;
        HavenoUtils.tradeManager = previousTradeManager;
        FileUtil.deleteDirectory(dir);
    }

    protected CoreAccountService account(String password) throws Exception {
        CoreAccountService account = new CoreAccountService(new Config("--appDataDir=" + dir), keyStorage, new KeyRing(keyStorage));
        account.openAccount(password);
        ready(account);
        return account;
    }

    protected void ready(CoreAccountService account) throws Exception {
        accounts.add(account);
        account.addPasswordChangeHandler(CoreAccountService.PasswordChangeTarget.CONNECTIONS, (oldPassword, newPassword) -> {});
        account.addPasswordChangeHandler(CoreAccountService.PasswordChangeTarget.WALLETS, (oldPassword, newPassword) -> {});
        account.onPersistedDataRead();
    }

    protected MoneroWallet openMainWallet(XmrWalletService service) throws Exception {
        Method open = XmrWalletService.class.getDeclaredMethod("openOrCreateMainWallet");
        open.setAccessible(true);
        return (MoneroWallet) open.invoke(service);
    }

    protected void closeMainWallet(XmrWalletService service) throws Exception {
        Method close = XmrWalletService.class.getDeclaredMethod("closeMainWallet", boolean.class);
        close.setAccessible(true);
        assertEquals(true, close.invoke(service, true));
    }

    protected CoreApi seedRestoreApi(CoreAccountService account, XmrWalletService wallet, OpenOfferManager offers) throws Exception {
        Class<?> type = Class.forName("haveno.core.api.CoreWalletsService");
        Object service = mock(type, CALLS_REAL_METHODS);
        AppStartupState startup = mock(AppStartupState.class);
        doReturn(true).when(startup).isWalletAndNetworkReady();
        WalletsManager wallets = mock(WalletsManager.class);
        doReturn(true).when(wallets).areWalletsAvailable();
        setField(type, service, "accountService", account);
        setField(type, service, "appStartupState", startup);
        setField(type, service, "walletsManager", wallets);
        setField(type, service, "xmrWalletService", wallet);
        setField(type, service, "openOfferManager", offers);
        if (wallet.getXmrConnectionService() == null) { // a mocked wallet service reports a connected daemon
            XmrConnectionService connections = mock(XmrConnectionService.class);
            doReturn(true).when(connections).isConnected();
            doReturn(connections).when(wallet).getXmrConnectionService();
        }
        CoreApi api = mock(CoreApi.class, CALLS_REAL_METHODS);
        setField(CoreApi.class, api, "coreAccountService", account);
        setField(CoreApi.class, api, "walletsService", service);
        return api;
    }

    @SuppressWarnings("unchecked")
    protected EncryptedConnectionList connectionList(CoreAccountService account, protobuf.EncryptedConnectionList persisted,
                                                  PersistenceManager<EncryptedConnectionList> persistence) throws InterruptedException {
        doAnswer(invocation -> {
            if (persisted == null) ((Runnable) invocation.getArgument(1)).run();
            else ((Consumer<EncryptedConnectionList>) invocation.getArgument(0)).accept(EncryptedConnectionList.fromProto(persisted));
            return null;
        }).when(persistence).readPersisted(any(), any());
        EncryptedConnectionList list = new EncryptedConnectionList(persistence, account);
        CountDownLatch initialized = new CountDownLatch(1);
        list.readPersisted(initialized::countDown);
        assertTrue(initialized.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        return list;
    }

    protected MoneroWalletFull mockWallet() {
        MoneroWalletFull wallet = mock(MoneroWalletFull.class);
        doReturn(new byte[][] { new byte[] {1}, new byte[] {2} }).when(wallet).getData();
        return wallet;
    }

    protected XmrWalletService walletService(CoreAccountService account) throws Exception {
        return walletService(account, mock(XmrConnectionService.class), walletDir);
    }

    protected XmrWalletService walletService(CoreAccountService account, XmrConnectionService connections, File walletDir) throws Exception {
        Constructor<XmrWalletService> constructor = XmrWalletService.class.getDeclaredConstructor(User.class, Preferences.class,
                CoreAccountService.class, XmrConnectionService.class, WalletsSetup.class, XmrAddressEntryList.class, File.class, int.class);
        constructor.setAccessible(true);
        HavenoUtils.tradeManager = mock(TradeManager.class);
        XmrAddressEntryList addresses = mock(XmrAddressEntryList.class);
        doReturn(ImmutableList.of()).when(addresses).getAddressEntriesAsListImmutable();
        return constructor.newInstance(mock(User.class), mock(Preferences.class), account, connections,
                mock(WalletsSetup.class), addresses, walletDir, 0);
    }

    protected XmrWalletService creatingWalletService(CoreAccountService account) throws Exception {
        return creatingWalletService(account, walletDir);
    }

    protected XmrWalletService creatingWalletService(CoreAccountService account, File walletDir) throws Exception {
        XmrConnectionService connections = mock(XmrConnectionService.class);
        doReturn(true).when(connections).isConnected();
        doReturn(new MoneroRpcConnection("http://127.0.0.1:18081")).when(connections).getConnection();
        XmrWalletService service = walletService(account, connections, walletDir);
        Preferences preferences = mock(Preferences.class);
        doReturn(true).when(preferences).isUseNativeXmrWallet();
        setField(XmrWalletService.class, service, "preferences", preferences);
        return service;
    }

    protected static void setField(Class<?> type, Object target, String name, Object value) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
