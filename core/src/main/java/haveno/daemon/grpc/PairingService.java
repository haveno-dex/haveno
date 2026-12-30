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

package haveno.daemon.grpc;

import com.google.common.io.BaseEncoding;
import com.google.inject.Inject;
import com.google.inject.Provider;
import com.google.inject.Singleton;
import haveno.common.UserThread;
import haveno.common.crypto.CryptoUtils;
import haveno.common.util.Utilities;
import haveno.core.user.Preferences;
import haveno.network.p2p.network.NetworkNode;
import haveno.network.p2p.network.SetupListener;
import haveno.network.p2p.network.TorMode;
import haveno.network.p2p.network.TorNetworkNodeNetlayer;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;

/**
 * Pairs a mobile app with this application: serves the api as gRPC-Web at an onion address of its own,
 * under a password of its own. The address and the password are what the app scans, with a client key
 * if tor is to serve the address only to the phones which hold one.
 */
@Singleton
@Slf4j
public class PairingService {

    public static final int PORT = 2134; // the onion port the mobile apps connect to
    private static final String NAME = TorMode.PAIRING_HIDDEN_SERVICE_NAME;
    private static final BaseEncoding BASE32 = BaseEncoding.base32().omitPadding(); // as tor reads keys

    private final Preferences preferences;
    private final Provider<GrpcServer> grpcServer;
    private final NetworkNode networkNode;
    private final ReadOnlyStringWrapper address = new ReadOnlyStringWrapper();
    private final ReadOnlyStringWrapper errorMessage = new ReadOnlyStringWrapper();
    private Server server;
    private ManagedChannel channel;
    private GrpcWebProxy proxy;
    private CompletableFuture<String> publication;
    private CompletableFuture<Void> unpublished = CompletableFuture.completedFuture(null);

    @Inject
    public PairingService(Preferences preferences, Provider<GrpcServer> grpcServer, NetworkNode networkNode) {
        this.preferences = preferences;
        this.grpcServer = grpcServer;
        this.networkNode = networkNode;
    }

    // the onion address is published by Haveno's own tor
    public boolean isAvailable() {
        return networkNode instanceof TorNetworkNodeNetlayer;
    }

    public boolean isEnabled() {
        return !preferences.getPairingPassword().isEmpty();
    }

    public String getPassword() {
        return preferences.getPairingPassword();
    }

    // an x25519 private key, empty if tor asks none of a phone
    public String getClientKey() {
        return preferences.getPairingClientKey();
    }

    // the onion address, once it is published
    public ReadOnlyStringProperty addressProperty() {
        return address.getReadOnlyProperty();
    }

    public ReadOnlyStringProperty errorMessageProperty() {
        return errorMessage.getReadOnlyProperty();
    }

    public void enable(boolean clientKeyRequired) {
        if (isEnabled()) return; // the code which is served stays
        String clientKey = clientKeyRequired ? BASE32.encode(CryptoUtils.getRandomBytes(32)) : "";
        preferences.setPairingSecrets(Utilities.bytesAsHexString(CryptoUtils.getRandomBytes(16)), clientKey);
        start();
    }

    // the key of the address goes first, so the next code gets an address which no phone paired before can reach
    public synchronized void disable() {
        if (isAvailable()) ((TorNetworkNodeNetlayer) networkNode).deleteHiddenServiceKey(NAME);
        preferences.setPairingSecrets("", "");
        stop();
    }

    public synchronized void start() {
        if (!isEnabled() || !isAvailable() || proxy != null) return;
        try {
            server = grpcServer.get().buildInProcessServer(NAME, getPassword()).start();
            channel = InProcessChannelBuilder.forName(NAME).build();
            proxy = new GrpcWebProxy(channel);
            publish(proxy, proxy.start(), toPublicKey(getClientKey()));
        } catch (IOException | RuntimeException e) {
            log.error("Error starting pairing", e);
            stop();
            UserThread.execute(() -> errorMessage.set(describe(e)));
        }
    }

    public synchronized void stop() {
        if (publication != null) unpublished = publication.thenCompose(((TorNetworkNodeNetlayer) networkNode)::unpublishHiddenService).exceptionally(e -> {
            log.warn("Pairing address not unpublished: {}", e.toString());
            return null;
        });
        if (proxy != null) proxy.stop();
        if (channel != null) channel.shutdownNow();
        if (server != null) server.shutdownNow();
        publication = null;
        proxy = null;
        channel = null;
        server = null;
        UserThread.execute(() -> {
            address.set(null);
            errorMessage.set(null);
        });
    }

    // waits for tor, which starts with the p2p network and its persisted settings
    private synchronized void publish(GrpcWebProxy proxy, int localPort, String clientKey) {
        if (proxy != this.proxy) return; // stopped meanwhile
        if (networkNode.getNodeAddress() == null) {
            networkNode.addSetupListener(new SetupListener() {
                @Override
                public void onTorNodeReady() {
                    publish(proxy, localPort, clientKey);
                }

                @Override
                public void onHiddenServicePublished() {
                }
            });
            return;
        }
        // the same address cannot be published before its last removal is done
        publication = unpublished.thenCompose(v -> ((TorNetworkNodeNetlayer) networkNode).publishHiddenService(NAME, PORT, localPort, clientKey));
        publication.whenComplete((hostname, e) -> UserThread.execute(() -> {
            synchronized (this) {
                if (proxy != this.proxy) return;
                if (e == null) {
                    log.info("Pairing address published");
                    address.set(hostname);
                } else {
                    log.error("Error publishing the pairing address", e);
                    errorMessage.set(describe(e));
                }
            }
        }));
    }

    // the public half of a client key, which is what tor is given, or null without a key
    static String toPublicKey(String clientKey) {
        if (clientKey.isEmpty()) return null;
        return BASE32.encode(new X25519PrivateKeyParameters(BASE32.decode(clientKey)).generatePublicKey().getEncoded());
    }

    // the message of the cause, without the wrapper of a future or of the injector
    private static String describe(Throwable e) {
        Throwable cause = e.getCause() == null ? e : e.getCause();
        return Objects.toString(cause.getMessage(), cause.toString());
    }
}
