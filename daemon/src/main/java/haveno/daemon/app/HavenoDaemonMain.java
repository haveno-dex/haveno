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

package haveno.daemon.app;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import haveno.common.UserThread;
import haveno.common.app.AppModule;
import haveno.common.crypto.IncorrectPasswordException;
import haveno.common.handlers.ResultHandler;
import haveno.common.persistence.PersistenceManager;
import haveno.core.api.AccountServiceListener;
import haveno.core.api.CoreContext;
import haveno.core.app.ConsoleInput;
import haveno.core.app.CoreModule;
import haveno.core.app.HavenoHeadlessAppMain;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.daemon.grpc.GrpcServer;
import lombok.extern.slf4j.Slf4j;

import java.io.Console;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
public class HavenoDaemonMain extends HavenoHeadlessAppMain {

    private GrpcServer grpcServer;
    private volatile ConsoleInput loginReader;

    public static void main(String[] args) {
        var keepRunning = true;
        while (keepRunning) {
            keepRunning = false;
            var daemon = new HavenoDaemonMain();
            var ret = daemon.execute(args);
            if (ret == EXIT_SUCCESS) {
                UserThread.execute(() -> daemon.gracefulShutDown(() -> {}));
            } else if (ret == EXIT_RESTART) {
                AtomicBoolean shuttingDown = new AtomicBoolean(true);
                UserThread.execute(() -> daemon.gracefulShutDown(() -> shuttingDown.set(false), false));
                keepRunning = true;
                // wait for graceful shutdown
                try {
                    while (shuttingDown.get()) {
                        Thread.sleep(1000);
                    }
                    PersistenceManager.reset();
                } catch (InterruptedException e) {
                    System.out.println("interrupted!");
                }
            }
        }
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // First synchronous execution tasks
    /////////////////////////////////////////////////////////////////////////////////////

    @Override
    protected int doExecute() {
        if (config.apiPassword == null || config.apiPassword.isBlank()) {
            System.err.println("error: Cannot start the gRPC API with an empty apiPassword; set --apiPassword to a strong secret");
            System.exit(EXIT_FAILURE);
        }
        return super.doExecute();
    }

    @Override
    protected void configUserThread() {
        final ThreadFactory threadFactory = new ThreadFactoryBuilder()
                .setNameFormat(this.getClass().getSimpleName())
                .setDaemon(true)
                .build();
        UserThread.setExecutor(Executors.newSingleThreadExecutor(threadFactory));
    }

    @Override
    protected void launchApplication() {
        headlessApp = new HavenoDaemon();
        UserThread.execute(this::onApplicationLaunched);
    }

    @Override
    protected void onApplicationLaunched() {
        super.onApplicationLaunched();
        headlessApp.setGracefulShutDownHandler(this);
    }


    /////////////////////////////////////////////////////////////////////////////////////
    // We continue with a series of synchronous execution tasks
    /////////////////////////////////////////////////////////////////////////////////////

    @Override
    protected AppModule getModule() {
        return new CoreModule(config);
    }

    @Override
    protected void applyInjector() {
        super.applyInjector();

        headlessApp.setInjector(injector);
    }

    @Override
    protected void startApplication() {
        // We need to be in user thread! We mapped at launchApplication already...
        headlessApp.startApplication();

        // In headless mode we don't have an async behaviour so we trigger the setup by
        // calling onApplicationStarted.
        onApplicationStarted();
    }

    @Override
    protected void onApplicationStarted() {
        super.onApplicationStarted();
    }

    @Override
    public void gracefulShutDown(ResultHandler resultHandler, boolean exit) {
        if (loginReader != null) loginReader.cancel(); // a pending login must not read input meant for a restarted daemon
        if (grpcServer != null) { // null if shutting down early
            grpcServer.shutdown(); // stop accepting api calls first so clients polling during a restart cannot reach the old server
            if (!exit) grpcServer.awaitTermination(); // let a delete or restore reply out before tor goes down; on exit the stop call replies after the shutdown
        }
        super.gracefulShutDown(resultHandler, exit);
    }

    /**
     * Start the grpcServer to allow logging in remotely.
     */
    @Override
    protected CompletableFuture<Boolean> loginAccount() {
        injector.getInstance(XmrWalletService.class); // listens for automatic account creation to retain an orphaned wallet
        CompletableFuture<Boolean> opened = super.loginAccount();

        // Start rpc server in case login is coming in from rpc
        injector.getInstance(CoreContext.class).setApiUser(true); // the api is the daemon's only user
        grpcServer = injector.getInstance(GrpcServer.class);

        CompletableFuture<Boolean> inputResult = new CompletableFuture<Boolean>();
        try {
            if (opened.get()) {
                grpcServer.start();
                return opened;
            } else {

                // Nonblocking, we need to stop if the login occurred through rpc.
                ConsoleInput reader = new ConsoleInput(Integer.MAX_VALUE, Integer.MAX_VALUE, TimeUnit.MILLISECONDS);
                loginReader = reader;

                // Handle asynchronous account opens.
                // Will need to also close and reopen account.
                AccountServiceListener accountListener = new AccountServiceListener() {
                    @Override public void onAccountCreated() { onLogin(); }
                    @Override public void onAccountOpened() { onLogin(); }
                    @Override public void onAccountDeleted(Runnable onShutdown) { reader.cancel(); } // end the interactive login, the restart is pending
                    @Override public void onAccountRestored(Runnable onShutdown) { reader.cancel(); }
                    private void onLogin() {
                        log.info("Logged in successfully");
                        reader.cancel(); // closing the reader will stop all read attempts and end the interactive login thread
                    }
                };
                accountService.addListener(accountListener);

                // start server after the listener is registered
                grpcServer.start();

                // Wait off the user thread until interactive login or rpc. Check one more time if account is open to close race condition.
                if (accountService.isAccountOpen()) {
                    accountService.removeListener(accountListener);
                    inputResult.complete(true);
                } else {
                    log.info("Interactive login required");
                    new Thread(() -> {
                        try {
                            interactiveLogin(reader);
                        } finally {
                            accountService.removeListener(accountListener);
                            UserThread.execute(() -> inputResult.complete(accountService.isAccountOpen()));
                        }
                    }, "Interactive-login").start();
                }
            }
        } catch (InterruptedException | ExecutionException e) {
            inputResult.completeExceptionally(e);
        }

        return inputResult;
    }

    /**
     * Asks user for login. TODO: Implement in the desktop app.
     * @return True if user logged in interactively.
     */
    protected boolean interactiveLogin(ConsoleInput reader) {
        Console console = System.console();
        if (console == null) {
            // The ConsoleInput class reads from system.in, can wait for input without a console.
            log.info("No console available, account must be opened through rpc");
            try {
                // If user logs in through rpc, the reader will be interrupted through the event.
                reader.readLine();
            } catch (InterruptedException | CancellationException ex) {
                log.info("Reader interrupted, continuing startup");
            }
            return false;
        }

        String openedOrCreated = "Account unlocked\n";
        boolean accountExists = accountService.accountExists();
        while (!accountService.isAccountOpen()) {
            try {
                if (accountExists) {
                    try {
                        // Console.readPassword() is not used because it cannot be interrupted by a login over rpc.
                        String password = reader.readPassword("Password:");
                        accountService.openAccount(password);
                    } catch (IncorrectPasswordException ipe) {
                        System.out.printf("Incorrect password\n");
                    }
                } else {
                    System.out.printf("Creating a new account\n");
                    String password = reader.readPassword("Password:");
                    String passwordConfirm = reader.readPassword("Confirm:");
                    if (password.equals(passwordConfirm)) {
                        accountService.createAccount(password);
                        openedOrCreated = "Account created\n";
                    } else {
                        System.out.printf("Passwords did not match\n");
                    }
                }
            } catch (InterruptedException | CancellationException ex) {
                log.debug(ex.getMessage());
                return false;
            } catch (Exception ex) {
                log.error("Account login failed: {}", ex.getMessage(), ex);
                System.out.printf("Account login failed: %s%n", ex.getMessage());
                return false;
            }
        }
        System.out.printf(openedOrCreated);
        return true;
    }
}
