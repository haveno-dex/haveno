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

package haveno.core.network.p2p.seed;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import haveno.common.util.Hex;
import haveno.core.federation.FederationManifest;
import org.bitcoinj.core.ECKey;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import haveno.common.config.Config;
import haveno.network.p2p.NodeAddress;
import haveno.core.federation.FederationManager;
import haveno.core.filter.FilterManager;
import haveno.core.network.p2p.inventory.GetInventoryRequestHandler;
import haveno.core.network.p2p.inventory.messages.GetInventoryRequest;
import haveno.network.p2p.network.Connection;
import haveno.network.p2p.network.NetworkNode;
import haveno.network.p2p.peers.PeerManager;
import haveno.network.p2p.storage.P2PDataStorage;
import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import org.junit.jupiter.api.Test;

import static java.lang.String.format;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class DefaultSeedNodeRepositoryTest {

    @TempDir
    Path tempDir;

    @Test
    public void inventoryRequestsShareBoundedStorageSnapshot() throws Exception {
        P2PDataStorage storage = mock(P2PDataStorage.class);
        GetInventoryRequestHandler handler = new GetInventoryRequestHandler(mock(NetworkNode.class),
                mock(PeerManager.class), storage, mock(FilterManager.class), 12);
        Connection connection = mock(Connection.class);
        for (int i = 0; i < 100; i++) handler.onMessage(new GetInventoryRequest("1.0." + i), connection);
        verify(storage).getMapForDataResponse(null);
        verify(storage).getMap();
        Field updatedAt = GetInventoryRequestHandler.class.getDeclaredField("dataInventoryUpdatedAt");
        updatedAt.setAccessible(true);
        updatedAt.setLong(handler, System.nanoTime() - TimeUnit.SECONDS.toNanos(31));
        handler.onMessage(new GetInventoryRequest("1.0.0"), connection);
        verify(storage, times(2)).getMapForDataResponse(null);
        verify(storage, times(2)).getMap();
    }

    @Test
    public void getSeedNodes() {
        DefaultSeedNodeRepository DUT = new DefaultSeedNodeRepository(new Config(), new FederationManager(new Config()));
        assertFalse(DUT.getSeedNodeAddresses().isEmpty());
    }

    @Test
    public void manualSeedNodes() {
        String seed1 = "asdf:8001";
        String seed2 = "fdsa:6001";
        String seedNodesOption = format("--%s=%s,%s", Config.SEED_NODES, seed1, seed2);
        DefaultSeedNodeRepository DUT = new DefaultSeedNodeRepository(new Config(seedNodesOption), new FederationManager(new Config(seedNodesOption)));
        assertFalse(DUT.getSeedNodeAddresses().isEmpty());
        assertEquals(2, DUT.getSeedNodeAddresses().size());
        assertTrue(DUT.getSeedNodeAddresses().contains(new NodeAddress(seed1)));
        assertTrue(DUT.getSeedNodeAddresses().contains(new NodeAddress(seed2)));
    }

    @Test
    public void seedRepositoryUnionsExplicitAndManifestSeedsAndAppliesBans() throws IOException {
        Path directory = tempDir.resolve("seed-networks");
        Files.createDirectories(directory);
        ECKey alphaKey = new ECKey();
        ECKey betaKey = new ECKey();
        write(directory.resolve("alpha.json"), manifest("alpha", List.of("alpha1.onion:9999", "alpha2.onion:9999"),
                "alpha-arb.onion:9999", alphaKey));
        write(directory.resolve("beta.json"), manifest("beta", List.of("beta1.onion:9999"),
                "beta-arb.onion:9999", betaKey));
        Config config = config("--federationManifests=" + directory,
                "--federationDisabledNetworks=beta",
                "--seedNodes=explicit.onion:7777",
                "--bannedSeedNodes=alpha2.onion:9999");
        FederationManager federationManager = new FederationManager(config);
        DefaultSeedNodeRepository repository = new DefaultSeedNodeRepository(config, federationManager);

        assertEquals(Set.of(new NodeAddress("explicit.onion:7777"), new NodeAddress("alpha1.onion:9999")),
                Set.copyOf(repository.getSeedNodeAddresses()));
        assertTrue(repository.getSeedNodeAddresses().contains(new NodeAddress("explicit.onion:7777")));
        assertFalse(repository.getSeedNodeAddresses().contains(new NodeAddress("alpha2.onion:9999")));
        assertFalse(repository.getSeedNodeAddresses().contains(new NodeAddress("beta1.onion:9999")));
    }

    private Config config(String... options) {
        List<String> args = new ArrayList<>();
        args.add("--appDataDir=" + tempDir);
        for (String option : options) args.add(option);
        return new Config(args.toArray(String[]::new));
    }

    private void write(Path path, String content) throws IOException {
        Files.writeString(path, content);
    }

    private static String manifest(String networkId, List<String> seeds,
                                   String arbitratorAddress, ECKey registrationKey) {
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", FederationManifest.SCHEMA_VERSION);
        root.addProperty("networkId", networkId);
        root.addProperty("displayName", networkId);
        JsonArray seedArray = new JsonArray();
        seeds.forEach(seedArray::add);
        root.add("seedNodes", seedArray);
        JsonArray arbitratorArray = new JsonArray();
        JsonObject arbitrator = new JsonObject();
        arbitrator.addProperty("nodeAddress", arbitratorAddress);
        arbitrator.addProperty("registrationPubKey", Hex.encode(registrationKey.getPubKey()));
        arbitratorArray.add(arbitrator);
        root.add("arbitrators", arbitratorArray);
        return new Gson().toJson(root);
    }
}
