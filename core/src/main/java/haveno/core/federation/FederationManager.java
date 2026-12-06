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

package haveno.core.federation;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import haveno.common.config.Config;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferPayload;
import haveno.network.p2p.NodeAddress;
import lombok.extern.slf4j.Slf4j;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Loads and owns the client's federation network registries.
 *
 * <p>When no {@code --federationManifests} paths are configured the manager is in legacy mode and
 * every predicate returns the previous single-network behaviour. When manifests are configured,
 * every offer must resolve to an enabled manifest through its signing arbitrator. Discovery of a
 * manifest never enables it: manifests are either explicitly configured or pinned by fingerprint.</p>
 */
@Slf4j
@Singleton
public class FederationManager {

    private final boolean federationEnabled;
    private final List<FederationManifest> networks;
    private final Map<String, FederationManifest> networksById;
    private final Map<String, FederationManifest> networksByArbitratorAddress;
    private final Map<String, FederationManifest> networksByRegistrationKey;
    private final Set<String> disabledNetworkIds;
    private volatile Map<String, FederationManifest> enabledNetworksById = Map.of();
    @Nullable
    private final String activeNetworkId;

    @Inject
    public FederationManager(Config config) {
        this(config, loadTrustStore(config));
    }

    FederationManager(Config config, FederationTrustStore trustStore) {
        Objects.requireNonNull(config, "config must not be null");
        Objects.requireNonNull(trustStore, "trustStore must not be null");

        List<FederationManifest> loadedNetworks = loadManifests(config, trustStore);
        this.federationEnabled = !config.federationManifests.isEmpty();
        this.networks = List.copyOf(loadedNetworks);

        Map<String, FederationManifest> byId = new HashMap<>();
        Map<String, FederationManifest> byArbitrator = new HashMap<>();
        Map<String, FederationManifest> byKey = new HashMap<>();
        for (FederationManifest network : networks) {
            FederationManifest previous = byId.putIfAbsent(network.getNetworkId(), network);
            if (previous != null) {
                throw new FederationException("duplicate federation network id '" + network.getNetworkId() +
                        "' in " + previous.getSource() + " and " + network.getSource());
            }
            for (FederationManifest.FederationArbitrator arbitrator : network.getArbitrators()) {
                FederationManifest previousAddress = byArbitrator.putIfAbsent(arbitrator.getNodeAddress(), network);
                if (previousAddress != null && previousAddress != network) {
                    throw new FederationException("arbitrator " + arbitrator.getNodeAddress() +
                            " is listed in both '" + previousAddress.getNetworkId() + "' and '" +
                            network.getNetworkId() + "'; arbitrator ownership must be unambiguous");
                }
                FederationManifest previousKey = byKey.putIfAbsent(arbitrator.getRegistrationPubKey(), network);
                if (previousKey != null && previousKey != network) {
                    throw new FederationException("arbitrator registration key " + arbitrator.getRegistrationPubKey() +
                            " is listed in both '" + previousKey.getNetworkId() + "' and '" +
                            network.getNetworkId() + "'");
                }
            }
        }
        this.networksById = Collections.unmodifiableMap(byId);
        this.networksByArbitratorAddress = Collections.unmodifiableMap(byArbitrator);
        this.networksByRegistrationKey = Collections.unmodifiableMap(byKey);

        Set<String> disabled = new HashSet<>();
        for (String networkId : config.federationDisabledNetworks) {
            String trimmed = networkId.trim();
            if (trimmed.isEmpty()) continue;
            if (!byId.containsKey(trimmed)) {
                log.warn("Ignoring disabled federation network '{}' because no manifest was loaded for it", trimmed);
            }
            disabled.add(trimmed);
        }
        this.disabledNetworkIds = Collections.synchronizedSet(disabled);

        Map<String, FederationManifest> enabled = new HashMap<>();
        for (FederationManifest network : networks) {
            if (!disabledNetworkIds.contains(network.getNetworkId())) enabled.put(network.getNetworkId(), network);
        }
        this.enabledNetworksById = Collections.unmodifiableMap(enabled);

        String configuredActiveNetwork = config.federationNetwork == null ? "" : config.federationNetwork.trim();
        if (!configuredActiveNetwork.isEmpty()) {
            FederationManifest active = byId.get(configuredActiveNetwork);
            if (active == null) {
                throw new FederationException("configured federationNetwork '" + configuredActiveNetwork +
                        "' has no loaded manifest");
            }
            if (disabledNetworkIds.contains(configuredActiveNetwork)) {
                throw new FederationException("configured federationNetwork '" + configuredActiveNetwork +
                        "' is disabled by federationDisabledNetworks");
            }
            this.activeNetworkId = configuredActiveNetwork;
        } else {
            this.activeNetworkId = null;
        }

        if (federationEnabled && getSeedNodes().isEmpty() && config.seedNodes.isEmpty()) {
            throw new FederationException("federation manifests have no enabled seed nodes and --seedNodes is empty");
        }
        if (federationEnabled) {
            log.info("Loaded {} federation network(s): {}", networks.size(),
                    networks.stream().map(e -> e.getNetworkId() + "=" + e.getFingerprint()).collect(Collectors.joining(", ")));
        }
    }

    private static FederationTrustStore loadTrustStore(Config config) {
        if (config.federationTrustStore == null || config.federationTrustStore.trim().isEmpty()) {
            return FederationTrustStore.empty();
        }
        Path path = resolvePath(config, config.federationTrustStore.trim());
        if (!Files.isRegularFile(path)) {
            throw new FederationException("federation trust store does not exist: " + path);
        }
        return FederationTrustStore.load(path);
    }

    private static List<FederationManifest> loadManifests(Config config, FederationTrustStore trustStore) {
        if (config.federationManifests.isEmpty()) {
            return List.of();
        }
        List<Path> paths = collectManifestPaths(config);
        if (paths.isEmpty()) {
            throw new FederationException("no federation manifest files found in " +
                    String.join(", ", config.federationManifests));
        }
        List<FederationManifest> result = new ArrayList<>();
        for (Path path : paths) {
            try {
                String json = Files.readString(path, StandardCharsets.UTF_8);
                FederationManifest manifest = FederationManifest.fromJson(json, path.toString(), config.baseCurrencyNetwork);
                trustStore.verify(manifest);
                result.add(manifest);
            } catch (IOException e) {
                throw new FederationException("cannot read federation manifest " + path + ": " + e.getMessage(), e);
            }
        }
        result.sort(Comparator.comparing(FederationManifest::getNetworkId));
        return result;
    }

    private static List<Path> collectManifestPaths(Config config) {
        Set<Path> paths = new LinkedHashSet<>();
        for (String configuredPath : config.federationManifests) {
            String trimmed = configuredPath.trim();
            if (trimmed.isEmpty()) continue;
            Path path = resolvePath(config, trimmed);
            if (Files.isDirectory(path)) {
                try (Stream<Path> entries = Files.list(path)) {
                    entries.filter(Files::isRegularFile)
                            .filter(entry -> entry.getFileName().toString().endsWith(FederationManifest.FILE_EXTENSION))
                            .sorted()
                            .forEach(entry -> paths.add(entry.toAbsolutePath().normalize()));
                } catch (IOException e) {
                    throw new FederationException("cannot list federation manifest directory " + path + ": " + e.getMessage(), e);
                }
            } else if (Files.isRegularFile(path)) {
                paths.add(path.toAbsolutePath().normalize());
            } else {
                throw new FederationException("federation manifest path does not exist: " + path);
            }
        }
        return new ArrayList<>(paths);
    }

    private static Path resolvePath(Config config, String configuredPath) {
        Path path = Path.of(configuredPath);
        if (!path.isAbsolute()) {
            path = config.appDataDir.toPath().resolve(path);
        }
        return path.toAbsolutePath().normalize();
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // API
    ///////////////////////////////////////////////////////////////////////////////////////////

    public boolean isFederationEnabled() {
        return federationEnabled;
    }

    /**
     * Returns the previous single-network behaviour when federation is not configured.
     */
    public boolean isLegacyMode() {
        return !federationEnabled;
    }

    public List<FederationManifest> getNetworks() {
        return networks;
    }

    public List<FederationManifest> getEnabledNetworks() {
        return networks.stream()
                .filter(e -> enabledNetworksById.containsKey(e.getNetworkId()))
                .toList();
    }

    public Optional<FederationManifest> getNetwork(String networkId) {
        return Optional.ofNullable(networksById.get(networkId));
    }

    public Optional<FederationManifest> getNetworkForArbitrator(NodeAddress nodeAddress) {
        if (nodeAddress == null) return Optional.empty();
        return Optional.ofNullable(networksByArbitratorAddress.get(nodeAddress.getFullAddress()));
    }

    public Optional<FederationManifest> getNetworkForRegistrationKey(String registrationPubKey) {
        if (registrationPubKey == null) return Optional.empty();
        return Optional.ofNullable(networksByRegistrationKey.get(registrationPubKey.toLowerCase()));
    }

    public boolean isNetworkEnabled(String networkId) {
        return enabledNetworksById.containsKey(networkId);
    }

    /**
     * An arbitrator may sign and settle offers for this client only when its manifest is enabled.
     */
    public boolean isArbitratorEligible(@Nullable NodeAddress nodeAddress) {
        if (!federationEnabled) return true;
        if (nodeAddress == null) return false;
        return enabledNetworksById.containsKey(networkIdForArbitrator(nodeAddress));
    }

    /**
     * Checks both halves of an arbitrator identity. The registration key anchors the node address;
     * either half alone is not enough to authorise an arbitrator.
     */
    public boolean isTrustedArbitrator(@Nullable NodeAddress nodeAddress, @Nullable String registrationPubKey) {
        if (!federationEnabled) return true;
        if (nodeAddress == null || registrationPubKey == null) return false;
        FederationManifest network = networksByArbitratorAddress.get(nodeAddress.getFullAddress());
        if (network == null || !isNetworkEnabled(network)) return false;
        return network.containsArbitrator(nodeAddress, registrationPubKey) && isNetworkEnabled(network.getNetworkId());
    }

    public boolean isTrustedRegistrationKey(@Nullable String registrationPubKey) {
        if (!federationEnabled) return false;
        if (registrationPubKey == null) return false;
        FederationManifest network = networksByRegistrationKey.get(registrationPubKey.toLowerCase());
        return network != null && isNetworkEnabled(network.getNetworkId());
    }

    public boolean isArbitratorAllowedForPublishing(@Nullable NodeAddress nodeAddress) {
        if (!isArbitratorEligible(nodeAddress)) return false;
        if (activeNetworkId == null) return true;
        return networkIdForArbitrator(nodeAddress).equals(activeNetworkId);
    }

    public Optional<String> getActiveNetworkId() {
        return Optional.ofNullable(activeNetworkId);
    }

    /**
     * Seed nodes of enabled networks. Explicit {@code --seedNodes} values are added by the seed node
     * repository, so a client can bootstrap a network which is still being set up.
     */
    public Set<String> getSeedNodes() {
        Set<String> seeds = new TreeSet<>();
        for (FederationManifest network : getEnabledNetworks()) {
            seeds.addAll(network.getSeedNodes());
        }
        return Collections.unmodifiableSet(seeds);
    }

    public Set<String> getDisabledNetworkIds() {
        synchronized (disabledNetworkIds) {
            return Collections.unmodifiableSet(new HashSet<>(disabledNetworkIds));
        }
    }

    /**
     * Enables or disables a loaded network at runtime. This affects offer filtering and arbitrator
     * selection immediately; changing seed nodes requires a restart because P2P connections are
     * already open.
     */
    public synchronized void setNetworkEnabled(String networkId, boolean enabled) {
        if (!networksById.containsKey(networkId)) {
            throw new FederationException("unknown federation network '" + networkId + "'");
        }
        if (!enabled && networkId.equals(activeNetworkId)) {
            throw new FederationException("cannot disable the active publishing network '" + networkId + "'");
        }
        if (enabled) {
            disabledNetworkIds.remove(networkId);
        } else {
            disabledNetworkIds.add(networkId);
        }
        Map<String, FederationManifest> enabledNetworks = new HashMap<>();
        for (FederationManifest network : networks) {
            if (!disabledNetworkIds.contains(network.getNetworkId())) {
                enabledNetworks.put(network.getNetworkId(), network);
            }
        }
        enabledNetworksById = Collections.unmodifiableMap(enabledNetworks);
    }

    public OfferOrigin resolveOrigin(Offer offer) {
        return resolveOrigin(offer.getOfferPayload());
    }

    public OfferOrigin resolveOrigin(OfferPayload offerPayload) {
        if (!federationEnabled) return new OfferOrigin(OfferOrigin.Status.LEGACY, null);
        NodeAddress signer = offerPayload.getArbitratorSigner();
        if (signer == null) return new OfferOrigin(OfferOrigin.Status.UNKNOWN, null);
        FederationManifest network = networksByArbitratorAddress.get(signer.getFullAddress());
        if (network == null) return new OfferOrigin(OfferOrigin.Status.UNKNOWN, null);
        if (!isNetworkEnabled(network.getNetworkId())) {
            return new OfferOrigin(OfferOrigin.Status.DISABLED, network);
        }
        return new OfferOrigin(OfferOrigin.Status.ENABLED, network);
    }

    private String networkIdForArbitrator(NodeAddress nodeAddress) {
        FederationManifest network = networksByArbitratorAddress.get(nodeAddress.getFullAddress());
        return network == null ? "" : network.getNetworkId();
    }

    private boolean isNetworkEnabled(FederationManifest network) {
        return enabledNetworksById.containsKey(network.getNetworkId());
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Nested types
    ///////////////////////////////////////////////////////////////////////////////////////////

    public static final class OfferOrigin {
        public enum Status {
            LEGACY,
            ENABLED,
            DISABLED,
            UNKNOWN
        }

        private final Status status;
        @Nullable
        private final FederationManifest network;

        private OfferOrigin(Status status, @Nullable FederationManifest network) {
            this.status = status;
            this.network = network;
        }

        public Status getStatus() {
            return status;
        }

        public Optional<FederationManifest> getNetwork() {
            return Optional.ofNullable(network);
        }

        public boolean isTakeable() {
            return status == Status.LEGACY || status == Status.ENABLED;
        }
    }
}
