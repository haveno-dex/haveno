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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Optional pinning of federation manifests by network id.
 *
 * <p>Manifest files passed with {@code --federationManifests} are already an explicit trust
 * decision by the operator. A trust store adds tamper detection for manifests which are copied or
 * downloaded: when a network id has a pin, the manifest's canonical fingerprint must match exactly.
 * A manifest with no pin is accepted as a local file, but it is never discovered and enabled
 * automatically.</p>
 */
public final class FederationTrustStore {

    private final Map<String, String> pins;
    private final String source;

    private FederationTrustStore(Map<String, String> pins, String source) {
        this.pins = Collections.unmodifiableMap(new LinkedHashMap<>(pins));
        this.source = source;
    }

    public static FederationTrustStore empty() {
        return new FederationTrustStore(Map.of(), "<none>");
    }

    public static FederationTrustStore load(Path path) {
        try {
            String json = Files.readString(path, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            JsonElement pinsElement = root.get("pins");
            if (pinsElement == null || !pinsElement.isJsonObject()) {
                throw new FederationException("trust store " + path + " must contain a 'pins' object");
            }
            Map<String, String> pins = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> entry : pinsElement.getAsJsonObject().entrySet()) {
                String networkId = entry.getKey();
                JsonElement value = entry.getValue();
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                    throw new FederationException("trust store pin for '" + networkId + "' must be a SHA-256 string");
                }
                String fingerprint = value.getAsString().toLowerCase();
                if (!FederationManifest.isSha256Hex(fingerprint)) {
                    throw new FederationException("trust store pin for '" + networkId + "' is not a 64 character SHA-256 hex string");
                }
                pins.put(networkId, fingerprint);
            }
            return new FederationTrustStore(pins, path.toString());
        } catch (IOException e) {
            throw new FederationException("cannot read federation trust store " + path + ": " + e.getMessage(), e);
        } catch (JsonParseException | IllegalStateException e) {
            throw new FederationException("cannot parse federation trust store " + path + ": " + e.getMessage(), e);
        }
    }

    @Nullable
    public String getPinnedFingerprint(String networkId) {
        return pins.get(networkId);
    }

    public boolean hasPin(String networkId) {
        return pins.containsKey(networkId);
    }

    public Map<String, String> getPins() {
        return pins;
    }

    public String getSource() {
        return source;
    }

    public void verify(FederationManifest manifest) {
        String pinned = pins.get(manifest.getNetworkId());
        if (pinned != null && !pinned.equals(manifest.getFingerprint())) {
            throw new FederationException("federation manifest for network '" + manifest.getNetworkId() +
                    "' does not match the pinned fingerprint in " + source +
                    " (expected " + pinned + ", got " + manifest.getFingerprint() + ")");
        }
    }
}
