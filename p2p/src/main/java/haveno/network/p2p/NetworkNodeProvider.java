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

package haveno.network.p2p;

import com.google.inject.Inject;
import com.google.inject.Provider;
import com.google.inject.name.Named;
import haveno.common.config.Config;
import haveno.common.proto.network.NetworkProtoResolver;
import haveno.network.p2p.network.BanFilter;
import haveno.network.p2p.network.BridgeAddressProvider;
import haveno.network.p2p.network.LocalhostNetworkNode;
import haveno.network.p2p.network.NetworkNode;
import haveno.network.p2p.network.NewTor;
import haveno.network.p2p.network.RunningTor;
import haveno.network.p2p.network.DirectBindTor;
import haveno.network.p2p.network.TorMode;
import haveno.network.p2p.network.TorNetworkNodeDirectBind;
import haveno.network.p2p.network.TorNetworkNodeNetlayer;
import java.io.File;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class NetworkNodeProvider implements Provider<NetworkNode> {

    private final NetworkNode networkNode;

    @Inject
    public NetworkNodeProvider(NetworkProtoResolver networkProtoResolver,
            BridgeAddressProvider bridgeAddressProvider,
            @Nullable BanFilter banFilter,
            @Named(Config.MAX_CONNECTIONS) int maxConnections,
            @Named(Config.USE_LOCALHOST_FOR_P2P) boolean useLocalhostForP2P,
            @Named(Config.NODE_PORT) int port,
            @Named(Config.HIDDEN_SERVICE_ADDRESS) String hiddenServiceAddress,
            @Nullable @Named(Config.HIDDEN_SERVICE_KEY_FILE) File hiddenServiceKeyFile,
            @Named(Config.TOR_DIR) File torDir,
            @Nullable @Named(Config.TORRC_FILE) File torrcFile,
            @Named(Config.TORRC_OPTIONS) String torrcOptions,
            @Named(Config.HIDDEN_SERVICE_FLAGS) String hiddenServiceFlags,
            @Named(Config.HIDDEN_SERVICE_PARAMS) String hiddenServiceParams,
            @Named(Config.TOR_CONTROL_HOST) String controlHost,
            @Named(Config.TOR_CONTROL_PORT) int controlPort,
            @Named(Config.TOR_CONTROL_PASSWORD) String password,
            @Nullable @Named(Config.TOR_CONTROL_COOKIE_FILE) File cookieFile,
            @Named(Config.TOR_STREAM_ISOLATION) boolean streamIsolation,
            @Named(Config.TOR_CONTROL_USE_SAFE_COOKIE_AUTH) boolean useSafeCookieAuthentication) {
        if (useLocalhostForP2P) {
            log.info("Tor mode: disabled, using localhost for P2P (--useLocalhostForP2P set)");
            networkNode = new LocalhostNetworkNode(port, networkProtoResolver, banFilter, maxConnections);
        } else {
            TorMode torMode = getTorMode(bridgeAddressProvider,
                    torDir,
                    torrcFile,
                    torrcOptions,
                    controlHost,
                    controlPort,
                    hiddenServiceAddress,
                    password,
                    cookieFile,
                    useSafeCookieAuthentication);
            if (torMode instanceof NewTor || torMode instanceof RunningTor) {
                networkNode = new TorNetworkNodeNetlayer(port, networkProtoResolver, torMode, banFilter, maxConnections, streamIsolation, hiddenServiceFlags, hiddenServiceParams, controlHost);
            } else {
                RunningTor runningTor = controlPort == Config.UNSPECIFIED_PORT ? null : new RunningTor(torDir, controlHost, controlPort, password, cookieFile, useSafeCookieAuthentication);
                networkNode = new TorNetworkNodeDirectBind(port, networkProtoResolver, banFilter, maxConnections, hiddenServiceAddress, hiddenServiceKeyFile, controlHost, runningTor);
            }
        }
    }

    private TorMode getTorMode(BridgeAddressProvider bridgeAddressProvider,
            File torDir,
            @Nullable File torrcFile,
            String torrcOptions,
            String controlHost,
            int controlPort,
            String hiddenServiceAddress,
            String password,
            @Nullable File cookieFile,
            boolean useSafeCookieAuthentication) {
        if (!hiddenServiceAddress.equals("")) {
            log.info("Tor mode: binding to an external static onion service {} (--hiddenServiceAddress set)", hiddenServiceAddress);
            return new DirectBindTor();
        } else if (controlPort != Config.UNSPECIFIED_PORT) {
            log.info("Tor mode: connecting to an already-running Tor via control port {}:{} (--torControlPort set)", controlHost, controlPort);
            return new RunningTor(torDir, controlHost, controlPort, password, cookieFile, useSafeCookieAuthentication);
        } else {
            log.info("Tor mode: starting Haveno's own bundled Tor in {}", torDir);
            return new NewTor(torDir, torrcFile, torrcOptions, bridgeAddressProvider);
        }
    }

    @Override
    public NetworkNode get() {
        return networkNode;
    }
}
