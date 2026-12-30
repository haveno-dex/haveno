package haveno.network.p2p.network;

import haveno.common.Timer;
import haveno.network.p2p.NodeAddress;

import haveno.common.UserThread;
import haveno.common.file.FileUtil;
import haveno.common.handlers.ErrorMessageHandler;
import haveno.common.proto.network.NetworkProtoResolver;
import haveno.common.util.SingleThreadExecutorUtils;

import haveno.network.utils.Utils;
import org.berndpruenster.netlayer.tor.HiddenServiceSocket;
import org.berndpruenster.netlayer.tor.HsContainer;
import org.berndpruenster.netlayer.tor.Tor;
import org.berndpruenster.netlayer.tor.TorCtlException;

import com.runjva.sourceforge.jsocks.protocol.Socks5Proxy;

import java.security.SecureRandom;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import lombok.extern.slf4j.Slf4j;

import org.jetbrains.annotations.Nullable;

import static com.google.common.base.Preconditions.checkArgument;

@Slf4j
public class TorNetworkNodeNetlayer extends TorNetworkNode {

    private static final long SHUT_DOWN_TIMEOUT_SEC = 2;
    private static final long TOR_START_ABORT_TIMEOUT_SEC = 5;
    private final static boolean POW_ENABLED_DEFAULT = true;
    private final static int POW_QUEUE_RATE_DEFAULT = 10;
    private final static int POW_QUEUE_BURST_DEFAULT = 100;

    private HiddenServiceSocket hiddenServiceSocket;
    private boolean streamIsolation;
    private Socks5Proxy socksProxy;
    protected TorMode torMode;
    private volatile Tor tor;
    private final Object torLock = new Object();
    private final String hiddenServiceFlags;
    private final String hiddenServiceParams;
    private final String torControlHost;
    private volatile Timer shutDownTimeoutTimer;
    private volatile boolean isShutDownStarted;
    private volatile boolean isShutDownComplete;
    private volatile boolean torShutDownFailed;
    private final ExecutorService shutDownExecutor = SingleThreadExecutorUtils.getSingleThreadExecutor("ShutdownTor");
    private final AtomicBoolean torShutDownStarted = new AtomicBoolean();
    private final AtomicBoolean shutDownFinishing = new AtomicBoolean();

    public TorNetworkNodeNetlayer(int servicePort,
                                  NetworkProtoResolver networkProtoResolver,
                                  TorMode torMode,
                                  @Nullable BanFilter banFilter,
                                  int maxConnections,
                                  boolean useStreamIsolation,
                                  String hiddenServiceFlags,
                                  String hiddenServiceParams,
                                  String torControlHost) {
        super(servicePort, networkProtoResolver, banFilter, maxConnections);
        this.hiddenServiceFlags = hiddenServiceFlags;
        this.hiddenServiceParams = hiddenServiceParams;
        this.torControlHost = torControlHost;
        this.streamIsolation = useStreamIsolation;
        this.torMode = torMode;
    }

    @Override
    public void start(@Nullable SetupListener setupListener) {
        torMode.doRollingBackup();
        super.start(setupListener);
    }

    @Override
    public synchronized void shutDown(@Nullable Runnable shutDownCompleteHandler, ErrorMessageHandler errorMessageHandler) {
        if (isShutDownStarted && !isShutDownComplete) {
            errorMessageHandler.handleErrorMessage("Tor shutdown is still in progress");
            return;
        }
        shutDown(() -> {
            if (!executor.isTerminated() || !shutDownExecutor.isTerminated()) {
                errorMessageHandler.handleErrorMessage("Tor shutdown is still in progress");
            } else if (torShutDownFailed) {
                errorMessageHandler.handleErrorMessage("Tor shutdown failed");
            } else if (shutDownCompleteHandler != null) {
                shutDownCompleteHandler.run();
            }
        });
    }

    @Override
    public synchronized void shutDown(@Nullable Runnable shutDownCompleteHandler) {
        log.info("TorNetworkNodeNetlayer shutdown started");
        if (isShutDownComplete) {
            log.info("TorNetworkNodeNetlayer shutdown already completed");
            if (shutDownCompleteHandler != null) shutDownCompleteHandler.run();
            return;
        }
        if (isShutDownStarted) {
            log.warn("Ignoring request to shut down because shut down already started");
            return;
        }
        isShutDownStarted = true;
        shutDownTimeoutTimer = UserThread.runAfter(() -> {
            log.error("A timeout occurred at shutDown");
            shutDownTor(shutDownCompleteHandler);
            finishShutDown(shutDownCompleteHandler);
        }, SHUT_DOWN_TIMEOUT_SEC);

        super.shutDown(() -> shutDownTor(shutDownCompleteHandler));
    }

    @Override
    void shutDownServer(Server server) {
        server.shutDown(shutDownExecutor);
    }

    private synchronized void shutDownTor(@Nullable Runnable shutDownCompleteHandler) {
        if (!torShutDownStarted.compareAndSet(false, true)) return;
        shutDownExecutor.execute(() -> {
            try {
                Tor currentTor;
                synchronized (torLock) {
                    currentTor = tor;
                    tor = null;
                }
                try {
                    // the socket may have been published without its ready callback starting a server
                    if (hiddenServiceSocket != null && !hiddenServiceSocket.isClosed()) hiddenServiceSocket.close();
                } finally {
                    if (currentTor != null) {
                        if (Tor.getDefault() == currentTor) Tor.setDefault(null);
                        stopTor(currentTor);
                        log.info("Tor shutdown completed");
                    }
                }
            } catch (Throwable e) {
                log.error("Shutdown TorNetworkNodeNetlayer failed with exception", e);
            } finally {
                finishShutDown(shutDownCompleteHandler);
            }
        });
    }

    private void stopTor(Tor tor) {
        try {
            tor.shutdown();
        } catch (Throwable t) {
            torShutDownFailed = true;
            throw t;
        }
    }

    private synchronized void finishShutDown(@Nullable Runnable shutDownCompleteHandler) {
        if (!shutDownFinishing.compareAndSet(false, true)) return;
        shutDownTimeoutTimer.stop();
        executor.shutdownNow();
        shutDownExecutor.shutdown();
        // bound best-effort shutdown off the user thread; cleanup callers also require both executors to terminate
        Thread completionThread = new Thread(() -> {
            try {
                if (!executor.awaitTermination(TOR_START_ABORT_TIMEOUT_SEC, TimeUnit.SECONDS))
                    log.warn("Tor start did not abort within {} seconds", TOR_START_ABORT_TIMEOUT_SEC);
                if (!shutDownExecutor.awaitTermination(TOR_START_ABORT_TIMEOUT_SEC, TimeUnit.SECONDS))
                    log.warn("Tor shutdown did not complete within {} seconds", TOR_START_ABORT_TIMEOUT_SEC);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                UserThread.execute(() -> {
                    isShutDownComplete = true;
                    if (shutDownCompleteHandler != null) shutDownCompleteHandler.run();
                });
            }
        }, "TorShutdownCompletion");
        completionThread.setDaemon(true);
        completionThread.start();
    }

    @Override
    protected Socket createSocket(NodeAddress peerNodeAddress) throws IOException {
        checkArgument(peerNodeAddress.getHostName().endsWith(".onion"), "PeerAddress is not an onion address");
        Socks5Proxy proxy = getSocksProxy();
        if (proxy == null) throw new IOException("Tor socks proxy is not ready");
        if (onionAuthentication == null) throw new IOException("Onion service is not ready"); // a node dials only once it can prove its address

        // connect with the JDK socks5 client so the socks handshake honors a timeout, as netlayer's
        // TorSocket can block indefinitely (e.g. on requests left in-flight across OS standby)
        Socket socket = new Socket(new Proxy(Proxy.Type.SOCKS, new InetSocketAddress(proxy.getInetAddress(), proxy.getPort())));
        try {
            socket.connect(InetSocketAddress.createUnresolved(peerNodeAddress.getHostName(), peerNodeAddress.getPort()), CREATE_SOCKET_TIMEOUT);
            socket.setTcpNoDelay(true);
            return socket;
        } catch (IOException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    @Override
    public Socks5Proxy getSocksProxy() {
        try {
            String stream = null;
            if (streamIsolation) {
                byte[] bytes = new byte[512]; // tor.getProxy creates a Sha256 hash
                new SecureRandom().nextBytes(bytes);
                stream = Base64.getEncoder().encodeToString(bytes);
            }

            if (socksProxy == null || streamIsolation) {
                Tor tor = this.tor;
                socksProxy = tor != null ? tor.getProxy(torControlHost, stream) : null;
            }
            return socksProxy;
        } catch (Throwable t) {
            log.error("Error at getSocksProxy", t);
            return null;
        }
    }

    /**
     * Publishes an additional hidden service forwarding the given port to the same local
     * port, starting tor if needed. Completes with the onion hostname once tor has accepted it.
     */
    public CompletableFuture<String> publishHiddenService(String name, int port) {
        return publishHiddenService(name, port, port, null);
    }

    // with a client key, an x25519 public key in base32, tor serves only the client which holds its private key
    public CompletableFuture<String> publishHiddenService(String name, int port, int localPort, @Nullable String clientKey) {
        CompletableFuture<String> result = new CompletableFuture<>();
        try {
            executor.submit(() -> {
                try {
                    Tor tor = getOrStartTor();
                    HsContainer hs;
                    synchronized (torLock) { // exclude shut down while the service is added
                        if (isShutDownStarted) throw new IllegalStateException("Shut down started while publishing hidden service");
                        List<String> flags = clientKey == null ? null : List.of("V3Auth");
                        List<String> params = clientKey == null ? null : List.of("ClientAuthV3=" + clientKey);
                        hs = tor.publishHiddenService(torMode.getHiddenServiceDirectory(name), port, localPort, flags, params);
                    }
                    hs.getHandler().attachHSReadyListener(hs.getHostname(), () -> {
                        log.info("Hidden service {} published on port {}", name, port); // not the hostname, which is half of a pairing code
                        return null;
                    });
                    result.complete(hs.getHostname());
                } catch (Throwable t) {
                    result.completeExceptionally(t);
                }
            });
        } catch (RejectedExecutionException e) {
            result.completeExceptionally(e);
        }
        return result;
    }

    /**
     * Removes an additional hidden service from tor. Its key stays, so publishing it again gives the same hostname.
     */
    public CompletableFuture<Void> unpublishHiddenService(String hostname) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        try {
            executor.submit(() -> {
                try {
                    synchronized (torLock) {
                        if (tor != null) tor.unpublishHiddenService(hostname);
                    }
                    result.complete(null);
                } catch (Throwable t) {
                    result.completeExceptionally(t);
                }
            });
        } catch (RejectedExecutionException e) {
            result.completeExceptionally(e);
        }
        return result;
    }

    /**
     * Deletes the key of an additional hidden service, so that publishing it again gives a new hostname.
     */
    public void deleteHiddenServiceKey(String name) {
        try {
            FileUtil.deleteDirectory(new File(new File(torMode.torDir, TorMode.HIDDEN_SERVICE_DIRECTORY), name), null, false);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // starts tor on first use so the p2p and any additional hidden services share one instance
    private Tor getOrStartTor() throws IOException, TorCtlException {
        if (tor == null) {
            Tor started = torMode.getTor();
            if (started == null) throw new IOException("Tor is not available");
            boolean accepted;
            synchronized (torLock) { // shut down either stops the started instance or we discard it here
                accepted = !isShutDownStarted;
                if (accepted) {
                    tor = started;
                    Tor.setDefault(started);
                }
            }
            if (!accepted) {
                stopTor(started);
                throw new IllegalStateException("Shut down started while starting tor");
            }
        }
        return tor;
    }

    @Override
    protected void createTorAndHiddenService() {
        int localPort = Utils.findFreeSystemPort();
        executor.submit(() -> {
            try {

                // use hidden service flags as given
                List<String> hiddenServiceFlagsList = hiddenServiceFlags == null || hiddenServiceFlags.isEmpty() ? null : Arrays.asList(hiddenServiceFlags.split(","));

                // set hidden service default parameter map
                Map<String, String> hiddenServiceParamsMap = new HashMap<String, String>();
                hiddenServiceParamsMap.put("PoWDefensesEnabled", POW_ENABLED_DEFAULT ? "1" : "0");
                hiddenServiceParamsMap.put("PoWQueueRate", String.valueOf(POW_QUEUE_RATE_DEFAULT));
                hiddenServiceParamsMap.put("PoWQueueBurst", String.valueOf(POW_QUEUE_BURST_DEFAULT));

                // override configured parameters
                if (hiddenServiceParams != null && !hiddenServiceParams.isEmpty()) {
                    List<String> paramsList = Arrays.asList(hiddenServiceParams.split(","));
                    for (String param : paramsList) {
                        String[] keyValue = param.split("=");
                        if (keyValue.length == 2) {
                            hiddenServiceParamsMap.put(keyValue[0], keyValue[1]);
                        } else {
                            hiddenServiceParamsMap.put(keyValue[0], null);
                        }
                    }
                }

                // convert map to List<String> with format "key=value" or "key" if value is null
                List<String> hiddenServiceParamsList = hiddenServiceParamsMap.isEmpty() ? null : hiddenServiceParamsMap.entrySet().stream()
                        .map(entry -> entry.getValue() != null ? entry.getKey() + "=" + entry.getValue() : entry.getKey())
                        .toList();

                Tor tor = getOrStartTor();
                Socks5Proxy proxy = getSocksProxy();
                if (proxy != null) log.info("Tor SOCKS proxy ready on {}:{} (auto-assigned, loopback only)", torControlHost, proxy.getPort());
                long ts = System.currentTimeMillis();
                log.info("Starting tor hidden service with flags={}, params={}", hiddenServiceFlagsList, hiddenServiceParamsList);
                synchronized (torLock) {
                    if (isShutDownStarted) throw new IllegalStateException("Shut down started while publishing hidden service");
                    hiddenServiceSocket = new HiddenServiceSocket(localPort, torMode.getHiddenServiceDirectory(), servicePort, tor, hiddenServiceFlagsList, hiddenServiceParamsList);
                }
                onionAuthentication = OnionAddressAuthentication.create(new NodeAddress(hiddenServiceSocket.getServiceName() + ":" + hiddenServiceSocket.getHiddenServicePort()), torMode.getHiddenServiceKeyFile());
                UserThread.execute(() -> {
                    if (isShutDownStarted) return;
                    nodeAddressProperty.set(new NodeAddress(hiddenServiceSocket.getServiceName() + ":" + hiddenServiceSocket.getHiddenServicePort()));
                    setupListeners.forEach(SetupListener::onTorNodeReady);
                });
                hiddenServiceSocket.addReadyListener(socket -> {
                    log.info("\n################################################################\n" +
                                    "Tor hidden service published after {} ms. Socket={}\n" +
                                    "################################################################",
                            System.currentTimeMillis() - ts, socket);
                    UserThread.execute(() -> {
                        if (isShutDownStarted) return;
                        nodeAddressProperty.set(new NodeAddress(hiddenServiceSocket.getServiceName() + ":"
                                + hiddenServiceSocket.getHiddenServicePort()));
                        startServer(socket);
                        setupListeners.forEach(SetupListener::onHiddenServicePublished);
                    });
                    return null;
                });
            } catch (TorCtlException e) {
                log.error("Starting tor node failed", e);
                if (e.getCause() instanceof IOException) {
                    UserThread.execute(() -> setupListeners.forEach(s -> s.onSetupFailed(new RuntimeException(e.getMessage()))));
                } else {
                    UserThread.execute(() -> setupListeners.forEach(SetupListener::onRequestCustomBridges));
                    log.warn("We shutdown as starting tor with the default bridges failed. We request user to add custom bridges.");
                    shutDown(null);
                }
            } catch (IOException e) {
                log.error("Could not connect to running Tor", e);
                UserThread.execute(() -> setupListeners.forEach(s -> s.onSetupFailed(new RuntimeException(e.getMessage()))));
            } catch (Throwable t) {

                // surface any other error, otherwise the bootstrapping thread dies silently
                boolean abortedByShutDown = isShutDownStarted || Thread.currentThread().isInterrupted() || t instanceof InterruptedException;
                if (t instanceof InterruptedException) Thread.currentThread().interrupt(); // preserve interrupt status
                if (abortedByShutDown) {
                    log.warn("Tor node startup was aborted because shut down has started");
                } else {
                    log.error("Starting tor node failed with unexpected error", t);
                    String errorMessage = t.getMessage() != null ? t.getMessage() : t.toString();
                    UserThread.execute(() -> setupListeners.forEach(s -> s.onSetupFailed(new RuntimeException(errorMessage))));
                }
            }
            return null;
        });
    }
}
