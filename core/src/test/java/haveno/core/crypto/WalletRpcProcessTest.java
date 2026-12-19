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

import com.google.inject.Injector;
import haveno.common.UserThread;
import haveno.common.config.Config;
import haveno.common.handlers.ResultHandler;
import haveno.common.setup.CommonSetup;
import haveno.common.util.Utilities;
import haveno.core.api.CoreAccountService;
import haveno.core.app.HavenoExecutable;
import haveno.core.app.HavenoSetup;
import haveno.core.xmr.setup.MoneroWalletRpcManager;
import haveno.core.xmr.wallet.XmrWalletService;
import monero.common.MoneroError;
import monero.common.MoneroRpcError;
import monero.wallet.MoneroWalletRpc;
import monero.wallet.model.MoneroWalletConfig;
import org.junit.jupiter.api.Assumptions;
import monero.common.MoneroRpcConnection;
import org.junit.jupiter.api.Test;
import java.io.File;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.Map;
import java.lang.reflect.Method;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.withSettings;

public class WalletRpcProcessTest extends AbstractAccountTest {

    @Test
    public void testWalletRpcStartupUsesPrivateEphemeralCredentials() throws Exception {
        Path binary = Files.createFile(dir.toPath().resolve(XmrWalletService.MONERO_WALLET_RPC_NAME));
        Field binaries = XmrWalletService.class.getDeclaredField("moneroBinsDir");
        binaries.setAccessible(true);
        Object previous = binaries.get(null);
        binaries.set(null, dir.toString());
        XmrWalletService service = walletService(account(null));
        Method start = XmrWalletService.class.getDeclaredMethod("startWalletRpcInstance", Integer.class, MoneroRpcConnection.class);
        start.setAccessible(true);
        List<Path> configs = new ArrayList<>();
        List<String> passwords = new ArrayList<>();
        boolean[] failStartup = {false};
        Field managerField = XmrWalletService.class.getDeclaredField("MONERO_WALLET_RPC_MANAGER");
        managerField.setAccessible(true);
        MoneroWalletRpcManager manager = (MoneroWalletRpcManager) managerField.get(null);
        manager.onStartUp();
        try (var wallets = mockConstruction(MoneroWalletRpc.class, (rpc, context) -> {
            @SuppressWarnings("unchecked")
            List<String> command = (List<String>) context.arguments().get(0);
            assertEquals(binary.toString(), command.get(0));
            assertTrue((Long) context.arguments().get(1) > 0); // start timeout
            assertFalse(command.contains("--rpc-login"));
            assertEquals("127.0.0.1", command.get(command.indexOf("--rpc-bind-ip") + 1));
            assertTrue(command.contains("--no-initial-sync"));
            Path config = Path.of(command.get(command.indexOf("--config-file") + 1));
            configs.add(config);
            if (failStartup[0]) throw new MoneroError("startup failed");
            if (Files.getFileStore(config).supportsFileAttributeView("posix")) {
                assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(config));
            }
            String password = Files.readString(config).strip().split(":", 2)[1];
            passwords.add(password);
            assertEquals(64, password.length());
            assertFalse(command.stream().anyMatch(arg -> arg.contains(password)));
            doReturn(new MoneroRpcConnection("http://127.0.0.1:" + command.get(command.indexOf("--rpc-bind-port") + 1)))
                    .when(rpc).getRpcConnection();
        })) {
            for (int i = 0; i < 2; i++) {
                MoneroWalletRpc rpc = (MoneroWalletRpc) start.invoke(service, null, null);
                assertEquals(passwords.get(i), rpc.getRpcConnection().getPassword());
                assertFalse(Files.exists(configs.get(i)));
                manager.stopInstance(rpc, null, true);
            }
            assertFalse(passwords.get(0).equals(passwords.get(1)));
            failStartup[0] = true;
            assertThrows(InvocationTargetException.class, () -> start.invoke(service, 19191, null));
            assertEquals(3, configs.size());
            assertFalse(Files.exists(configs.get(2)));
        } finally {
            binaries.set(null, previous);
        }
    }

    @Test
    public void testBundledWalletRpcRejectsPublicPassword() throws Exception {
        Path binary = Path.of("src/main/resources/bin", XmrWalletService.MONERO_WALLET_RPC_NAME).toAbsolutePath();
        Assumptions.assumeTrue(Files.isExecutable(binary));
        Field binaries = XmrWalletService.class.getDeclaredField("moneroBinsDir");
        binaries.setAccessible(true);
        Object previous = binaries.get(null);
        binaries.set(null, binary.getParent().toString());
        MoneroWalletRpc rpc = null;
        Field managerField = XmrWalletService.class.getDeclaredField("MONERO_WALLET_RPC_MANAGER");
        managerField.setAccessible(true);
        MoneroWalletRpcManager manager = (MoneroWalletRpcManager) managerField.get(null);
        manager.onStartUp();
        try {
            XmrWalletService service = walletService(account(null));
            Method start = XmrWalletService.class.getDeclaredMethod("startWalletRpcInstance", Integer.class, MoneroRpcConnection.class);
            start.setAccessible(true);
            rpc = (MoneroWalletRpc) start.invoke(service, null, null);
            assertTrue(rpc.getVersion().getNumber() > 0);
            MoneroWalletRpc unauthorized = new MoneroWalletRpc(rpc.getRpcConnection().getUri(), "haveno_user", "password");
            assertThrows(MoneroError.class, unauthorized::getVersion);
        } finally {
            if (rpc != null) manager.stopInstance(rpc, null, true);
            binaries.set(null, previous);
        }
    }

    @Test
    public void testRpcStartupIgnoresOtherWalletDirectoriesAndExecutables() {
        File executable = new File(dir, XmrWalletService.MONERO_WALLET_RPC_NAME);
        ProcessHandle otherDir = walletRpcProcess(executable, new File(dir, "other-wallets"), null);
        ProcessHandle otherExecutable = walletRpcProcess(new File(dir, "other/" + executable.getName()), walletDir, null);
        ProcessHandle exited = walletRpcProcess(executable, walletDir, null);
        doReturn(false).when(exited).isAlive();
        ProcessHandle undescribed = mock(ProcessHandle.class);
        doThrow(new RuntimeException("sysctl failed")).when(undescribed).info();
        assertDoesNotThrow(() -> checkWalletRpcProcesses(executable, undescribed, otherDir, otherExecutable, exited));
    }

    @Test
    public void testRpcStartupRecognizesReplacedLinuxExecutables() {
        File executable = new File(dir, XmrWalletService.MONERO_WALLET_RPC_NAME);
        ProcessHandle process = walletRpcProcess(executable, walletDir, null);
        ProcessHandle.Info info = process.info();
        doReturn(Optional.of(executable.getAbsolutePath() + " (deleted)")).when(info).command();
        try (var utilities = mockStatic(Utilities.class)) {
            utilities.when(Utilities::isLinux).thenReturn(true);
            assertThrows(IllegalStateException.class, () -> checkWalletRpcProcesses(executable, process));
        }
    }

    @Test
    public void testApplicationChecksProcessesWithoutRepeatingOnWalletConstruction() throws Exception {
        HavenoExecutable executable = mock(HavenoExecutable.class, CALLS_REAL_METHODS);
        Config config = mock(Config.class);
        setField(Config.class, config, "walletDir", walletDir);
        setField(HavenoExecutable.class, executable, "config", config);
        Method check = HavenoExecutable.class.getDeclaredMethod("checkForRunningWalletProcesses");
        check.setAccessible(true);
        try (var manager = mockStatic(MoneroWalletRpcManager.class);
                var service = mockStatic(XmrWalletService.class, CALLS_REAL_METHODS)) {
            service.when(XmrWalletService::getMoneroWalletRpcPath).thenReturn(new File(dir, XmrWalletService.MONERO_WALLET_RPC_NAME).getPath());
            check.invoke(executable);
            walletService(account(null));
            manager.verify(() -> MoneroWalletRpcManager.checkForRunningProcesses(new File(dir, XmrWalletService.MONERO_WALLET_RPC_NAME), walletDir));
            manager.verifyNoMoreInteractions();
        }
    }

    @Test
    public void testStartupProcessCheckKeepsUserThreadResponsiveAndGatesStartup() throws Exception {
        Executor previousExecutor = UserThread.getExecutor();
        ExecutorService userExecutor = Executors.newSingleThreadExecutor();
        UserThread.setExecutor(userExecutor);
        Method launch = HavenoExecutable.class.getDeclaredMethod("onApplicationLaunched");
        launch.setAccessible(true);
        Method shutdown = HavenoExecutable.class.getDeclaredMethod("beginGracefulShutDown", ResultHandler.class);
        shutdown.setAccessible(true);
        Method restart = HavenoExecutable.class.getDeclaredMethod("shutDownNoPersist", Runnable.class, boolean.class);
        restart.setAccessible(true);
        try {
            for (String outcome : List.of("success", "check failure", "check error", "legacy data", "recheck failure", "service failure")) {
                for (String stop : List.of("none", "shutdown", "restart")) {
                    CountDownLatch checking = new CountDownLatch(1);
                    CountDownLatch resume = new CountDownLatch(1);
                    AtomicReference<Thread> checkThread = new AtomicReference<>();
                    AtomicInteger checks = new AtomicInteger();
                    AtomicInteger logins = new AtomicInteger();
                    AtomicInteger reads = new AtomicInteger();
                    AtomicReference<Throwable> reportedFailure = new AtomicReference<>();
                    CompletableFuture<Thread> completed = new CompletableFuture<>();
                    Throwable failure = outcome.equals("check error") ? new NoClassDefFoundError("injected " + outcome) : new IllegalStateException("injected " + outcome);
                    HavenoExecutable executable = mock(HavenoExecutable.class,
                            withSettings().useConstructor("", "", "", "").defaultAnswer(invocation -> {
                                switch (invocation.getMethod().getName()) {
                                    case "configUserThread", "setupGuice", "setupAvoidStandbyMode":
                                        return null;
                                    case "checkForRunningWalletProcesses":
                                        if (checks.incrementAndGet() > 1) { // repeated after login
                                            if (outcome.equals("recheck failure")) throw failure;
                                            return null;
                                        }
                                        checkThread.set(Thread.currentThread());
                                        checking.countDown();
                                        assertTrue(resume.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                                        if (outcome.startsWith("check")) throw failure;
                                        return null;
                                    case "loginAccount":
                                        logins.incrementAndGet();
                                        return CompletableFuture.completedFuture(true);
                                    case "readAllPersisted":
                                        reads.incrementAndGet();
                                        if (outcome.equals("service failure")) throw failure;
                                        ((Runnable) invocation.getArgument(0)).run();
                                        return null;
                                    case "startApplication":
                                        completed.complete(Thread.currentThread());
                                        return null;
                                    case "onStartupFailed":
                                        reportedFailure.set(invocation.getArgument(0));
                                        completed.complete(Thread.currentThread());
                                        return null;
                                    default:
                                        return CALLS_REAL_METHODS.answer(invocation);
                                }
                            }));
                    Injector injector = mock(Injector.class);
                    CoreAccountService account = mock(CoreAccountService.class);
                    if (outcome.equals("legacy data")) doThrow(failure).when(account).checkForLegacyMainnetData();
                    doReturn(account).when(injector).getInstance(CoreAccountService.class);
                    setField(HavenoExecutable.class, executable, "injector", injector);
                    try {
                        CompletableFuture.runAsync(() -> {
                            try (var setup = mockStatic(CommonSetup.class); var havenoSetup = mockStatic(HavenoSetup.class)) {
                                assertDoesNotThrow(() -> launch.invoke(executable));
                            }
                        }, userExecutor).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        assertTrue(checking.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                        Thread userThread = CompletableFuture.supplyAsync(Thread::currentThread, userExecutor).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        assertFalse(userThread == checkThread.get());
                        assertEquals(0, logins.get());
                        assertEquals(0, reads.get());
                        assertFalse(completed.isDone());

                        CompletableFuture.runAsync(() -> {
                            if (stop.equals("shutdown")) assertDoesNotThrow(() -> shutdown.invoke(executable, mock(ResultHandler.class)));
                            if (stop.equals("restart")) assertDoesNotThrow(() -> restart.invoke(executable, null, true));
                        }, userExecutor).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        resume.countDown();
                        checkThread.get().join(TIMEOUT_SECONDS * 1000);
                        assertFalse(checkThread.get().isAlive());
                        userExecutor.submit(() -> {}).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

                        if (stop.equals("none")) {
                            assertSame(userThread, completed.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                            assertSame(outcome.equals("success") ? null : failure, reportedFailure.get());
                        } else {
                            assertFalse(completed.isDone());
                            assertNull(reportedFailure.get());
                        }
                        int expectedLogins = stop.equals("none") && !outcome.startsWith("check") && !outcome.equals("legacy data") ? 1 : 0;
                        assertEquals(expectedLogins, logins.get());
                        assertEquals(expectedLogins == 1 ? 2 : 1, checks.get());
                        assertEquals(expectedLogins == 1 && !outcome.equals("recheck failure") ? 1 : 0, reads.get());
                    } finally {
                        resume.countDown();
                        if (checkThread.get() != null) checkThread.get().join(TIMEOUT_SECONDS * 1000);
                    }
                }
            }
        } finally {
            UserThread.setExecutor(previousExecutor);
            userExecutor.shutdownNow();
        }
    }

    @Test
    public void testStartupFailureExitsWithFailureStatus() throws Exception {
        Method startupFailed = HavenoExecutable.class.getDeclaredMethod("onStartupFailed", Throwable.class);
        startupFailed.setAccessible(true);
        Method shutDownNoPersist = HavenoExecutable.class.getDeclaredMethod("shutDownNoPersist", Runnable.class, boolean.class);
        shutDownNoPersist.setAccessible(true);
        for (boolean failed : List.of(false, true)) {
            HavenoExecutable executable = mock(HavenoExecutable.class, withSettings().useConstructor("", "", "", "").defaultAnswer(CALLS_REAL_METHODS));
            try (var setup = mockStatic(CommonSetup.class)) {
                if (failed) startupFailed.invoke(executable, new IllegalStateException("injected"));
                else shutDownNoPersist.invoke(executable, null, false);
                setup.verify(() -> CommonSetup.exitAfter(failed ? HavenoExecutable.EXIT_FAILURE : HavenoExecutable.EXIT_SUCCESS, 100, TimeUnit.MILLISECONDS));
            }
        }
    }

    @Test
    public void testShutdownStopsRemainingWalletRpcInstancesBeforeCompleting() throws Exception {
        for (boolean exit : List.of(false, true)) { // a restart shuts down without exiting
            HavenoExecutable executable = mock(HavenoExecutable.class, withSettings().useConstructor("", "", "", "").defaultAnswer(CALLS_REAL_METHODS));
            setField(HavenoExecutable.class, executable, "isReadOnly", true);
            List<String> calls = new ArrayList<>();
            try (var setup = mockStatic(CommonSetup.class); var service = mockStatic(XmrWalletService.class, CALLS_REAL_METHODS)) {
                service.when(XmrWalletService::stopRemainingWalletRpcInstances).then(invocation -> calls.add("stop"));
                executable.gracefulShutDown(() -> calls.add("complete"), exit);
                assertEquals(List.of("stop", "complete"), calls);
                setup.verify(() -> CommonSetup.exitAfter(HavenoExecutable.EXIT_SUCCESS, 100, TimeUnit.MILLISECONDS), exit ? times(1) : never());
                Method complete = HavenoExecutable.class.getDeclaredMethod("notifyGracefulShutDownComplete");
                complete.setAccessible(true);
                complete.invoke(executable);
                assertEquals(List.of("stop", "complete"), calls); // a late callback must not stop a restarted service's wallets
            }
        }
    }

    @Test
    public void testRpcStartupBlocksExistingProcessesRegardlessOfParent() {
        File executable = new File(dir, XmrWalletService.MONERO_WALLET_RPC_NAME);
        for (ProcessHandle parent : Arrays.asList(null, parentProcess(1, "/sbin/init"),
                parentProcess(4242, "/usr/lib/systemd/systemd"), parentProcess(Long.MAX_VALUE, "/usr/lib/jvm/bin/java"), ProcessHandle.current())) {
            ProcessHandle process = walletRpcProcess(executable, new File(walletDir, "../wallet"), parent);
            doReturn(4243L).when(process).pid();
            IllegalStateException error = assertThrows(IllegalStateException.class, () -> checkWalletRpcProcesses(executable, process));
            assertTrue(error.getMessage().contains("monero-wallet-rpc process 4243"));
        }
    }

    @Test
    public void testRpcStartupBlocksUnverifiableWalletDirectories() {
        File executable = new File(dir, XmrWalletService.MONERO_WALLET_RPC_NAME);
        for (String[] args : Arrays.asList(null, new String[0], new String[] {"--wallet-dir"},
                new String[] {"--wallet-dir", "relative/wallet"}, new String[] {"--wallet-dir=relative/wallet"}, new String[] {"--wallet-dir="})) {
            ProcessHandle process = walletRpcProcess(executable, walletDir, null);
            ProcessHandle.Info info = process.info();
            doReturn(Optional.ofNullable(args)).when(info).arguments();
            assertThrows(IllegalStateException.class, () -> checkWalletRpcProcesses(executable, process));
        }
    }

    @Test
    public void testRpcStartupRecognizesEqualsWalletDirectory() {
        File executable = new File(dir, XmrWalletService.MONERO_WALLET_RPC_NAME);
        for (File wallets : List.of(walletDir, new File(dir, "other wallets"))) {
            ProcessHandle process = walletRpcProcess(executable, wallets, null);
            ProcessHandle.Info info = process.info();
            doReturn(Optional.of(new String[] {"--wallet-dir=" + wallets.getAbsolutePath()})).when(info).arguments();
            if (wallets.equals(walletDir)) assertThrows(IllegalStateException.class, () -> checkWalletRpcProcesses(executable, process));
            else assertDoesNotThrow(() -> checkWalletRpcProcesses(executable, process));
        }
    }

    private ProcessHandle walletRpcProcess(File executable, File wallets, ProcessHandle parent) {
        ProcessHandle process = mock(ProcessHandle.class);
        ProcessHandle.Info info = mock(ProcessHandle.Info.class);
        doReturn(info).when(process).info();
        doReturn(Optional.of(executable.getAbsolutePath())).when(info).command();
        doReturn(Optional.of(new String[] {"--wallet-dir", wallets.getAbsolutePath()})).when(info).arguments();
        doReturn(Optional.ofNullable(parent)).when(process).parent();
        doReturn(true).when(process).isAlive();
        return process;
    }

    private ProcessHandle parentProcess(long pid, String command) {
        ProcessHandle parent = mock(ProcessHandle.class);
        ProcessHandle.Info info = mock(ProcessHandle.Info.class);
        doReturn(info).when(parent).info();
        doReturn(Optional.of(command)).when(info).command();
        doReturn(pid).when(parent).pid();
        doReturn(true).when(parent).isAlive();
        return parent;
    }

    private void checkWalletRpcProcesses(File executable, ProcessHandle... processes) {
        try (var handles = mockStatic(ProcessHandle.class)) {
            handles.when(ProcessHandle::allProcesses).thenReturn(Stream.of(processes));
            MoneroWalletRpcManager.checkForRunningProcesses(executable, walletDir);
        } finally {
            for (ProcessHandle process : processes) {
                verify(process, never()).destroy();
                verify(process, never()).destroyForcibly();
            }
        }
    }

    @Test
    public void testStopsRemainingWalletRpcInstances() throws Exception {
        MoneroWalletRpcManager manager = new MoneroWalletRpcManager();
        CountDownLatch release = new CountDownLatch(1);

        // one saves and stops, one refuses to stop with no wallet open, one is busy until terminated, and one hangs until destroyed
        Process saved = walletRpcChild();
        MoneroWalletRpc savedRpc = walletRpc(saved);
        doAnswer(invocation -> saved.onExit().complete(saved)).when(savedRpc).stop();
        Process refused = walletRpcChild();
        MoneroWalletRpc refusedRpc = walletRpc(refused);
        doThrow(new MoneroRpcError("No wallet file", -13, "stop_wallet", null)).when(refusedRpc).stop();
        doAnswer(invocation -> refused.onExit().complete(refused)).when(refused).destroy();
        Process busy = walletRpcChild();
        MoneroWalletRpc busyRpc = walletRpc(busy);
        doAnswer(invocation -> release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).when(busyRpc).stop();
        doReturn(true).when(busy).supportsNormalTermination();
        doAnswer(invocation -> busy.onExit().complete(busy)).when(busy).destroy();
        Process hung = walletRpcChild();
        MoneroWalletRpc hungRpc = walletRpc(hung);
        doAnswer(invocation -> release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).when(hungRpc).stop();

        Field field = MoneroWalletRpcManager.class.getDeclaredField("registeredPorts");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<Integer, MoneroWalletRpc> registeredPorts = (Map<Integer, MoneroWalletRpc>) field.get(manager);
        registeredPorts.put(1, savedRpc);
        registeredPorts.put(2, refusedRpc);
        manager.stopRemainingInstances(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        verify(saved, never()).destroy();
        verify(saved, never()).destroyForcibly();
        verify(refused, never()).destroyForcibly();
        assertTrue(registeredPorts.isEmpty()); // stopped instances free their ports
        assertDoesNotThrow(() -> manager.stopInstance(savedRpc, null, true)); // a late close can follow the sweep
        verify(savedRpc).stopProcess(true); // clears client listeners even if the process already exited

        // an instance which already exited needs no stop request
        Process exited = walletRpcChild();
        exited.onExit().complete(exited);
        MoneroWalletRpc exitedRpc = walletRpc(exited);
        registeredPorts.put(1, exitedRpc);
        manager.stopRemainingInstances(100);
        verify(exitedRpc, never()).stop();
        assertTrue(registeredPorts.isEmpty());
        assertThrows(RuntimeException.class, () -> manager.stopInstance(walletRpc(walletRpcChild()), null, true));

        // nor does it keep its port from a new instance, like after an interrupted stop
        registeredPorts.put(1, exitedRpc);
        assertThrows(MoneroError.class, () -> manager.startInstance(List.of(new File(dir, "missing").getPath(), "--rpc-bind-port", "1")));
        assertTrue(registeredPorts.isEmpty());

        registeredPorts.put(3, busyRpc);
        registeredPorts.put(4, hungRpc);
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(TIMEOUT_SECONDS / 2), () -> manager.stopRemainingInstances(100)); // without waiting for the stop requests
        } finally {
            release.countDown();
        }
        verify(busy).destroy();
        verify(busy, never()).destroyForcibly();
        verify(hung, never()).destroy();
        verify(hung).destroyForcibly();
        assertTrue(registeredPorts.isEmpty());

        // an instance still starting is stopped once it is registered
        Process starting = walletRpcChild();
        MoneroWalletRpc startingRpc = walletRpc(starting);
        doAnswer(invocation -> starting.onExit().complete(starting)).when(startingRpc).stop();
        registeredPorts.put(4, null);
        Thread stopper = new Thread(() -> manager.stopRemainingInstances(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS)));
        stopper.start();
        while (stopper.getState() != Thread.State.TIMED_WAITING) assertTrue(stopper.isAlive()); // until it waits for the start
        synchronized (registeredPorts) {
            registeredPorts.put(4, startingRpc);
        }
        stopper.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        assertFalse(stopper.isAlive());
        verify(startingRpc).stop();
        verify(starting, never()).destroyForcibly();
        assertTrue(registeredPorts.isEmpty());

        // an instance which survives being destroyed stays registered
        Process stuck = walletRpcChild();
        doReturn(stuck).when(stuck).destroyForcibly();
        registeredPorts.put(5, walletRpc(stuck));
        manager.stopRemainingInstances(100);
        verify(stuck).destroyForcibly();
        assertEquals(Set.of(5), registeredPorts.keySet());

        // nothing to stop without remaining instances
        new MoneroWalletRpcManager().stopRemainingInstances(500);
    }

    @Test
    public void testRemainingWalletRpcInstancesIncludeUnfinishedStops() throws Exception {
        for (boolean fail : List.of(false, true)) {
            MoneroWalletRpcManager manager = new MoneroWalletRpcManager();
            Process process = walletRpcChild();
            MoneroWalletRpc rpc = walletRpc(process);
            Field field = MoneroWalletRpcManager.class.getDeclaredField("registeredPorts");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<Integer, MoneroWalletRpc> registeredPorts = (Map<Integer, MoneroWalletRpc>) field.get(manager);
            registeredPorts.put(1, rpc);
            CountDownLatch stopping = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            doAnswer(invocation -> {
                stopping.countDown();
                if (fail) throw new MoneroError("stop failed");
                assertTrue(release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                return 0;
            }).when(rpc).stopProcess(false);
            CompletableFuture<Void> close = CompletableFuture.runAsync(() -> {
                if (fail) assertThrows(MoneroError.class, () -> manager.stopInstance(rpc, null, false));
                else manager.stopInstance(rpc, null, false);
            });
            try {
                assertTrue(stopping.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                if (fail) close.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                manager.stopRemainingInstances(100);
                assertFalse(process.isAlive());
                assertTrue(registeredPorts.isEmpty());
            } finally {
                release.countDown();
                close.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
            verify(process).destroyForcibly();
        }
    }

    @Test
    public void testRemainingWalletRpcInstancesPreserveGraceAfterSaveErrorAndInterrupt() throws Exception {
        for (boolean interrupted : List.of(false, true)) {
            MoneroWalletRpcManager manager = new MoneroWalletRpcManager();
            Process process = walletRpcChild(); // like Windows, destroy() is not a graceful signal
            MoneroWalletRpc rpc = walletRpc(process);
            doThrow(new MoneroRpcError("Failed to save wallet", -1, "stop_wallet", null)).when(rpc).stop();
            Field field = MoneroWalletRpcManager.class.getDeclaredField("registeredPorts");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<Integer, MoneroWalletRpc> registeredPorts = (Map<Integer, MoneroWalletRpc>) field.get(manager);
            registeredPorts.put(1, rpc);
            long timeoutMs = 200;
            long start = System.nanoTime();
            doAnswer(invocation -> {
                assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(timeoutMs));
                process.onExit().complete(process);
                return process;
            }).when(process).destroyForcibly();
            try {
                if (interrupted) Thread.currentThread().interrupt();
                manager.stopRemainingInstances(timeoutMs);
                assertEquals(interrupted, Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            verify(process, never()).destroy();
            verify(process).destroyForcibly();
            assertTrue(registeredPorts.isEmpty());
        }
    }

    // a wallet rpc child process which stays alive until its exit future completes
    private static Process walletRpcChild() {
        Process process = mock(Process.class);
        CompletableFuture<Process> exit = new CompletableFuture<>();
        doReturn(exit).when(process).onExit();
        doAnswer(invocation -> !exit.isDone()).when(process).isAlive();
        doAnswer(invocation -> {
            exit.complete(process);
            return process;
        }).when(process).destroyForcibly();
        return process;
    }

    private static MoneroWalletRpc walletRpc(Process process) {
        MoneroWalletRpc walletRpc = mock(MoneroWalletRpc.class);
        doReturn(process).when(walletRpc).getProcess();
        return walletRpc;
    }

    @Test
    public void testRemainingWalletRpcInstancesSaveAndReleaseWalletFiles() throws Exception {
        Path binary = Path.of("src/main/resources/bin", XmrWalletService.MONERO_WALLET_RPC_NAME).toAbsolutePath();
        Assumptions.assumeTrue(Files.isExecutable(binary));
        MoneroWalletRpcManager manager = new MoneroWalletRpcManager();
        List<String> command = List.of(binary.toString(), "--offline", "--rpc-bind-ip", "127.0.0.1",
                "--wallet-dir", walletDir.getAbsolutePath());
        List<MoneroWalletRpc> instances = new ArrayList<>();
        try {
            MoneroWalletRpc saved = manager.startInstance(command);
            instances.add(saved);
            MoneroWalletRpc empty = manager.startInstance(command);
            instances.add(empty);
            saved.createWallet(new MoneroWalletConfig().setPath("remaining").setPassword("password"));
            saved.setAttribute("shutdown-test", "saved");

            manager.onShutDownStarted();
            manager.stopRemainingInstances(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            assertFalse(saved.getProcess().isAlive());
            assertFalse(empty.getProcess().isAlive());

            manager.onStartUp();
            MoneroWalletRpc reopened = manager.startInstance(command);
            instances.add(reopened);
            reopened.openWallet("remaining", "password");
            assertEquals("saved", reopened.getAttribute("shutdown-test"));
            manager.onShutDownStarted();
            manager.stopRemainingInstances(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            assertFalse(reopened.getProcess().isAlive());
        } finally {
            for (MoneroWalletRpc rpc : instances) {
                if (rpc.getProcess().isAlive()) rpc.stopProcess(true);
            }
        }
    }

    @Test
    public void testBusyRemainingWalletRpcInstanceSavesWhenTerminated() throws Exception {
        Path binary = Path.of("src/main/resources/bin", XmrWalletService.MONERO_WALLET_RPC_NAME).toAbsolutePath();
        Assumptions.assumeTrue(Files.isExecutable(binary) && ProcessHandle.current().supportsNormalTermination());
        MoneroWalletRpcManager manager = new MoneroWalletRpcManager();
        List<String> command = List.of(binary.toString(), "--rpc-bind-ip", "127.0.0.1", "--wallet-dir", walletDir.getAbsolutePath());
        List<String> offline = Stream.concat(command.stream(), Stream.of("--offline")).toList();
        List<MoneroWalletRpc> instances = new ArrayList<>();
        try (ServerSocket daemon = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { // connects without answering
            MoneroWalletRpc created = manager.startInstance(offline);
            instances.add(created);
            created.createWallet(new MoneroWalletConfig().setPath("busy").setPassword("password"));
            manager.stopRemainingInstances(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));

            // a refresh waiting for the daemon keeps the wallet from serving the stop request
            MoneroWalletRpc busy = manager.startInstance(Stream.concat(command.stream(), Stream.of("--daemon-address", "127.0.0.1:" + daemon.getLocalPort())).toList());
            instances.add(busy);
            busy.stopSyncing();
            busy.openWallet("busy", "password");
            busy.setAttribute("shutdown-test", "saved");
            Thread refresh = new Thread(() -> {
                try {
                    busy.sync();
                } catch (MoneroError e) {
                    // fails when the instance stops
                }
            });
            refresh.setDaemon(true);
            refresh.start();
            daemon.setSoTimeout((int) TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            try (Socket request = daemon.accept()) {
                manager.stopRemainingInstances(20000); // terminated halfway through, leaving ample time to save
            }
            assertFalse(busy.getProcess().isAlive());

            MoneroWalletRpc reopened = manager.startInstance(offline);
            instances.add(reopened);
            reopened.openWallet("busy", "password");
            assertEquals("saved", reopened.getAttribute("shutdown-test"));
        } finally {
            for (MoneroWalletRpc rpc : instances) {
                if (rpc.getProcess().isAlive()) rpc.stopProcess(true);
            }
        }
    }
}
