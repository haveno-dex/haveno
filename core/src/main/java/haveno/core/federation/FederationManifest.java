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

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import haveno.common.config.BaseCurrencyNetwork;
import haveno.common.crypto.Hash;
import haveno.common.util.Hex;
import haveno.network.p2p.NodeAddress;
import org.bitcoinj.core.ECKey;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * An immutable, self-describing description of one Haveno federation network.
 *
 * <p>A manifest is the unit of network trust. It pins the network's seed nodes and the arbitrator
 * registration public keys which may sign offers for that network. The manifest fingerprint is the
 * SHA-256 of a canonical JSON form, so whitespace and property ordering do not change it.</p>
 */
public final class FederationManifest {

    public static final int SCHEMA_VERSION = 1;
    public static final String FILE_EXTENSION = ".json";

    private static final Pattern NETWORK_ID_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_-]{0,47}");
    private static final Pattern HOST_PATTERN = Pattern.compile("[a-z0-9][a-z0-9.-]{0,252}");
    private static final Pattern SHA256_HEX_PATTERN = Pattern.compile("[0-9a-f]{64}");

    private final int schemaVersion;
    private final String networkId;
    private final String displayName;
    private final BaseCurrencyNetwork baseCurrencyNetwork;
    private final List<String> seedNodes;
    private final List<FederationArbitrator> arbitrators;
    @Nullable
    private final String operatorName;
    private final String fingerprint;
    private final String source;

    private FederationManifest(int schemaVersion,
                               String networkId,
                               String displayName,
                               BaseCurrencyNetwork baseCurrencyNetwork,
                               List<String> seedNodes,
                               List<FederationArbitrator> arbitrators,
                               @Nullable String operatorName,
                               String fingerprint,
                               String source) {
        this.schemaVersion = schemaVersion;
        this.networkId = networkId;
        this.displayName = displayName;
        this.baseCurrencyNetwork = baseCurrencyNetwork;
        this.seedNodes = List.copyOf(seedNodes);
        this.arbitrators = List.copyOf(arbitrators);
        this.operatorName = operatorName;
        this.fingerprint = fingerprint;
        this.source = source;
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Parsing and validation
    ///////////////////////////////////////////////////////////////////////////////////////////

    public static FederationManifest fromJson(String json,
                                              String source,
                                              BaseCurrencyNetwork expectedBaseCurrencyNetwork) {
        Objects.requireNonNull(json, "json must not be null");
        Objects.requireNonNull(expectedBaseCurrencyNetwork, "expectedBaseCurrencyNetwork must not be null");
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            int schemaVersion = getRequiredInt(root, "schemaVersion");
            if (schemaVersion != SCHEMA_VERSION) {
                throw new FederationException("unsupported manifest schemaVersion " + schemaVersion + " in " + source);
            }

            String networkId = getRequiredString(root, "networkId").trim();
            if (!NETWORK_ID_PATTERN.matcher(networkId).matches()) {
                throw new FederationException("invalid networkId '" + networkId + "' in " + source +
                        " (expected [a-z0-9][a-z0-9_-]{0,47})");
            }

            String displayName = getRequiredString(root, "displayName").trim();
            if (displayName.isEmpty() || displayName.length() > 64) {
                throw new FederationException("displayName must contain 1-64 characters in " + source);
            }

            BaseCurrencyNetwork baseCurrencyNetwork = expectedBaseCurrencyNetwork;
            if (root.has("baseCurrencyNetwork") && !root.get("baseCurrencyNetwork").isJsonNull()) {
                String value = getRequiredString(root, "baseCurrencyNetwork").trim();
                try {
                    baseCurrencyNetwork = BaseCurrencyNetwork.valueOf(value);
                } catch (IllegalArgumentException e) {
                    throw new FederationException("invalid baseCurrencyNetwork '" + value + "' in " + source, e);
                }
                if (baseCurrencyNetwork != expectedBaseCurrencyNetwork) {
                    throw new FederationException("manifest " + networkId + " uses baseCurrencyNetwork " +
                            baseCurrencyNetwork + " but this client is running " + expectedBaseCurrencyNetwork);
                }
            }

            List<String> seedNodes = parseSeedNodes(root, source);
            List<FederationArbitrator> arbitrators = parseArbitrators(root, source);
            String operatorName = root.has("operator") && !root.get("operator").isJsonNull()
                    ? getRequiredString(root, "operator").trim()
                    : null;
            if (operatorName != null && (operatorName.isEmpty() || operatorName.length() > 128)) {
                throw new FederationException("operator must contain 1-128 characters in " + source);
            }

            FederationManifest manifest = new FederationManifest(schemaVersion,
                    networkId,
                    displayName,
                    baseCurrencyNetwork,
                    seedNodes,
                    arbitrators,
                    operatorName,
                    "",
                    source);
            String fingerprint = calculateFingerprint(manifest);
            return new FederationManifest(schemaVersion,
                    networkId,
                    displayName,
                    baseCurrencyNetwork,
                    seedNodes,
                    arbitrators,
                    operatorName,
                    fingerprint,
                    source);
        } catch (JsonParseException | IllegalStateException e) {
            throw new FederationException("cannot parse federation manifest " + source + ": " + e.getMessage(), e);
        }
    }

    private static List<String> parseSeedNodes(JsonObject root, String source) {
        JsonArray array = getRequiredArray(root, "seedNodes", source);
        Set<String> seeds = new LinkedHashSet<>();
        for (JsonElement element : array) {
            if (!element.isJsonPrimitive()) {
                throw new FederationException("seedNodes entries must be strings in " + source);
            }
            String seed = element.getAsString().trim();
            validateNodeAddress(seed, "seed node", source);
            seeds.add(seed);
        }
        List<String> result = new ArrayList<>(seeds);
        result.sort(Comparator.naturalOrder());
        return result;
    }

    private static List<FederationArbitrator> parseArbitrators(JsonObject root, String source) {
        JsonArray array = getRequiredArray(root, "arbitrators", source);
        if (array.isEmpty()) {
            throw new FederationException("arbitrators must not be empty in " + source);
        }
        List<FederationArbitrator> result = new ArrayList<>();
        Set<String> addresses = new LinkedHashSet<>();
        Set<String> keys = new LinkedHashSet<>();
        for (JsonElement element : array) {
            if (!element.isJsonObject()) {
                throw new FederationException("arbitrators entries must be objects in " + source);
            }
            JsonObject object = element.getAsJsonObject();
            String nodeAddress = getRequiredString(object, "nodeAddress").trim();
            String registrationPubKey = getRequiredString(object, "registrationPubKey").trim().toLowerCase();
            validateNodeAddress(nodeAddress, "arbitrator node address", source);
            if (!keys.add(registrationPubKey)) {
                throw new FederationException("duplicate arbitrator registrationPubKey " + registrationPubKey + " in " + source);
            }
            if (!addresses.add(nodeAddress)) {
                throw new FederationException("duplicate arbitrator nodeAddress " + nodeAddress + " in " + source);
            }
            result.add(new FederationArbitrator(nodeAddress, registrationPubKey, source));
        }
        result.sort(Comparator.comparing(FederationArbitrator::getNodeAddress));
        return result;
    }

    private static void validateNodeAddress(String value, String field, String source) {
        int separator = value.lastIndexOf(':');
        if (separator <= 0 || separator == value.length() - 1) {
            throw new FederationException(field + " '" + value + "' must be host:port in " + source);
        }
        String host = value.substring(0, separator);
        String portString = value.substring(separator + 1);
        if (!HOST_PATTERN.matcher(host).matches()) {
            throw new FederationException(field + " host '" + host + "' is invalid in " + source);
        }
        int port;
        try {
            port = Integer.parseInt(portString);
        } catch (NumberFormatException e) {
            throw new FederationException(field + " port '" + portString + "' is invalid in " + source, e);
        }
        if (port < 1 || port > 65535) {
            throw new FederationException(field + " port '" + port + "' must be 1-65535 in " + source);
        }
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Canonical form
    ///////////////////////////////////////////////////////////////////////////////////////////

    public String toCanonicalJson() {
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", schemaVersion);
        root.addProperty("networkId", networkId);
        root.addProperty("displayName", displayName);
        root.addProperty("baseCurrencyNetwork", baseCurrencyNetwork.name());
        JsonArray seeds = new JsonArray();
        seedNodes.forEach(seeds::add);
        root.add("seedNodes", seeds);
        JsonArray arbitratorsArray = new JsonArray();
        for (FederationArbitrator arbitrator : arbitrators) {
            JsonObject entry = new JsonObject();
            entry.addProperty("nodeAddress", arbitrator.getNodeAddress());
            entry.addProperty("registrationPubKey", arbitrator.getRegistrationPubKey());
            arbitratorsArray.add(entry);
        }
        root.add("arbitrators", arbitratorsArray);
        if (operatorName != null) {
            root.addProperty("operator", operatorName);
        }
        return new Gson().toJson(root);
    }

    private static String calculateFingerprint(FederationManifest manifest) {
        return Hex.encode(Hash.getSha256Hash(manifest.toCanonicalJson()));
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // API
    ///////////////////////////////////////////////////////////////////////////////////////////

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public String getNetworkId() {
        return networkId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public BaseCurrencyNetwork getBaseCurrencyNetwork() {
        return baseCurrencyNetwork;
    }

    public List<String> getSeedNodes() {
        return seedNodes;
    }

    public List<FederationArbitrator> getArbitrators() {
        return arbitrators;
    }

    public List<String> getArbitratorAddresses() {
        return arbitrators.stream().map(FederationArbitrator::getNodeAddress).toList();
    }

    public List<String> getArbitratorRegistrationKeys() {
        return arbitrators.stream().map(FederationArbitrator::getRegistrationPubKey).toList();
    }

    @Nullable
    public String getOperatorName() {
        return operatorName;
    }

    public String getFingerprint() {
        return fingerprint;
    }

    public String getSource() {
        return source;
    }

    public boolean containsArbitrator(NodeAddress nodeAddress) {
        return containsArbitrator(nodeAddress.getFullAddress());
    }

    public boolean containsArbitrator(String nodeAddress) {
        return arbitrators.stream().anyMatch(e -> e.getNodeAddress().equals(nodeAddress));
    }

    public boolean containsArbitrator(NodeAddress nodeAddress, String registrationPubKey) {
        String normalizedKey = registrationPubKey.toLowerCase();
        return arbitrators.stream().anyMatch(e -> e.getNodeAddress().equals(nodeAddress.getFullAddress()) &&
                e.getRegistrationPubKey().equals(normalizedKey));
    }

    public boolean containsRegistrationKey(String registrationPubKey) {
        return arbitrators.stream().anyMatch(e -> e.getRegistrationPubKey().equals(registrationPubKey.toLowerCase()));
    }

    public static boolean isSha256Hex(String value) {
        return value != null && SHA256_HEX_PATTERN.matcher(value).matches();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof FederationManifest that)) return false;
        return networkId.equals(that.networkId) && fingerprint.equals(that.fingerprint);
    }

    @Override
    public int hashCode() {
        return Objects.hash(networkId, fingerprint);
    }

    @Override
    public String toString() {
        return "FederationManifest{" +
                "networkId='" + networkId + '\'' +
                ", displayName='" + displayName + '\'' +
                ", baseCurrencyNetwork=" + baseCurrencyNetwork +
                ", seedNodes=" + seedNodes.size() +
                ", arbitrators=" + arbitrators.size() +
                ", fingerprint='" + fingerprint + '\'' +
                '}';
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Nested types
    ///////////////////////////////////////////////////////////////////////////////////////////

    public static final class FederationArbitrator {
        private final String nodeAddress;
        private final String registrationPubKey;

        private FederationArbitrator(String nodeAddress, String registrationPubKey, String source) {
            this.nodeAddress = nodeAddress;
            this.registrationPubKey = registrationPubKey;
            validateRegistrationKey(registrationPubKey, source);
        }

        public String getNodeAddress() {
            return nodeAddress;
        }

        public String getRegistrationPubKey() {
            return registrationPubKey;
        }

        private static void validateRegistrationKey(String registrationPubKey, String source) {
            if (registrationPubKey.length() != 66) {
                throw new FederationException("arbitrator registrationPubKey must be a compressed 33-byte key in " + source);
            }
            byte[] decoded;
            try {
                decoded = Hex.decode(registrationPubKey);
            } catch (IllegalArgumentException e) {
                throw new FederationException("arbitrator registrationPubKey is not valid hex in " + source, e);
            }
            try {
                ECKey.fromPublicOnly(decoded);
            } catch (RuntimeException e) {
                throw new FederationException("arbitrator registrationPubKey is not a valid secp256k1 key in " + source, e);
            }
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof FederationArbitrator that)) return false;
            return nodeAddress.equals(that.nodeAddress) && registrationPubKey.equals(that.registrationPubKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(nodeAddress, registrationPubKey);
        }

        @Override
        public String toString() {
            return nodeAddress + "=" + registrationPubKey;
        }
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // JSON helpers
    ///////////////////////////////////////////////////////////////////////////////////////////

    private static String getRequiredString(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new FederationException("manifest field '" + name + "' must be a string");
        }
        return element.getAsString();
    }

    private static int getRequiredInt(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new FederationException("manifest field '" + name + "' must be a number");
        }
        return element.getAsInt();
    }

    private static JsonArray getRequiredArray(JsonObject object, String name, String source) {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonArray()) {
            throw new FederationException("manifest field '" + name + "' must be an array in " + source);
        }
        return element.getAsJsonArray();
    }
}
