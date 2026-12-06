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

package haveno.core.arbitration;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import haveno.common.util.Hex;
import haveno.core.api.model.OfferInfo;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferFilterService;
import haveno.core.offer.OfferPayload;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import haveno.common.Timer;
import haveno.common.config.Config;
import haveno.common.UserThread;
import haveno.common.crypto.Encryption;
import haveno.common.crypto.PubKeyRing;
import haveno.common.crypto.Sig;
import haveno.core.federation.FederationException;
import haveno.core.federation.FederationManager;
import haveno.core.federation.FederationManifest;
import haveno.core.federation.FederationTrustStore;
import haveno.core.filter.Filter;
import haveno.core.filter.FilterManager;
import haveno.core.support.dispute.arbitration.arbitrator.Arbitrator;
import haveno.core.support.dispute.arbitration.arbitrator.ArbitratorManager;
import haveno.core.support.dispute.arbitration.arbitrator.ArbitratorService;
import haveno.core.user.User;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.P2PServiceListener;
import haveno.network.p2p.storage.P2PDataStorage;
import haveno.network.p2p.storage.payload.ProtectedStorageEntry;
import javafx.beans.property.SimpleObjectProperty;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Utils;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.collection.IsIterableContainingInAnyOrder.containsInAnyOrder;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class ArbitratorManagerTest {

    @Test
    public void testVerifiesAgentsBeforeResolvingAddressCollisions() {
        P2PService p2PService = mock(P2PService.class);
        FilterManager filterManager = mock(FilterManager.class);
        ArbitratorService service = new ArbitratorService(p2PService, filterManager);
        ECKey registrationKey = new ECKey();
        PubKeyRing ring = new PubKeyRing(Sig.generateKeyPair().getPublic(), Encryption.generateKeyPair().getPublic());
        NodeAddress address = new NodeAddress("arbitrator:9999");
        String signature = registrationKey.signMessage(Utils.HEX.encode(ring.getSignaturePubKey().getEncoded()));
        Arbitrator valid = new Arbitrator(address, ring, List.of("en"), 1,
                registrationKey.getPubKey(), signature, null, null, null);
        Arbitrator unlisted = new Arbitrator(address, ring, List.of("en"), 2,
                new byte[0], signature, null, null, null);
        byte[] invalidSignature = new byte[65];
        invalidSignature[0] = 31;
        Arbitrator malformed = new Arbitrator(address, ring, List.of("en"), 3,
                registrationKey.getPubKey(), Base64.getEncoder().encodeToString(invalidSignature), null, null, null);
        ProtectedStorageEntry validEntry = mock(ProtectedStorageEntry.class);
        ProtectedStorageEntry unlistedEntry = mock(ProtectedStorageEntry.class);
        ProtectedStorageEntry malformedEntry = mock(ProtectedStorageEntry.class);
        when(validEntry.getProtectedStoragePayload()).thenReturn(valid);
        when(unlistedEntry.getProtectedStoragePayload()).thenReturn(unlisted);
        when(malformedEntry.getProtectedStoragePayload()).thenReturn(malformed);
        when(p2PService.getDataMap()).thenReturn(Map.of(
                new P2PDataStorage.ByteArray(new byte[]{1}), validEntry,
                new P2PDataStorage.ByteArray(new byte[]{2}), unlistedEntry,
                new P2PDataStorage.ByteArray(new byte[]{3}), malformedEntry));
        AtomicBoolean listed = new AtomicBoolean(true);
        AtomicInteger signatureChecks = new AtomicInteger();
        ArbitratorManager manager = new ArbitratorManager(null, service, mock(User.class), filterManager, new FederationManager(new Config())) {
            @Override
            public boolean isPublicKeyInList(String pubKey) {
                return listed.get() && pubKey.equals(Utils.HEX.encode(registrationKey.getPubKey()));
            }

            @Override
            protected boolean verifySignature(PublicKey storageSignaturePubKey, byte[] registrationPubKey, String signature) {
                signatureChecks.incrementAndGet();
                return super.verifySignature(storageSignaturePubKey, registrationPubKey, signature);
            }
        };

        assertEquals(Set.of(valid, unlisted, malformed), service.getDisputeAgentSet());
        assertEquals(Map.of(address, valid), manager.getVerifiedDisputeAgents());
        manager.updateMap();
        assertEquals(Map.of(address, valid), manager.getObservableMap());
        assertEquals(2, signatureChecks.get());
        listed.set(false);
        assertTrue(manager.getVerifiedDisputeAgents().isEmpty());
        listed.set(true);
        assertEquals(Map.of(address, valid), manager.getVerifiedDisputeAgents());
        assertEquals(2, signatureChecks.get());
        Filter filter = mock(Filter.class);
        when(filter.getArbitrators()).thenReturn(List.of(address.getFullAddress()));
        when(filterManager.getFilter()).thenReturn(filter);
        assertTrue(manager.getVerifiedDisputeAgents().isEmpty());
    }

    @Test
    public void testRepublishesAfterSlowHiddenServiceStartup() {
        User user = mock(User.class);
        ArbitratorService arbitratorService = mock(ArbitratorService.class);
        P2PService p2PService = mock(P2PService.class);
        FilterManager filterManager = mock(FilterManager.class);
        Arbitrator arbitrator = new Arbitrator(new NodeAddress("arbitrator:9999"), null,
                List.of("en"), 0L, null, "", null, null, null);
        when(user.getRegisteredArbitrator()).thenReturn(arbitrator);
        when(arbitratorService.getP2PService()).thenReturn(p2PService);
        when(p2PService.isBootstrapped()).thenReturn(true);
        when(filterManager.filterProperty()).thenReturn(new SimpleObjectProperty<>());
        AtomicReference<Runnable> startupRepublish = new AtomicReference<>();
        Timer periodicTimer = mock(Timer.class);

        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
            userThread.when(() -> UserThread.execute(any(Runnable.class)))
                    .thenAnswer(invocation -> {
                        ((Runnable) invocation.getArgument(0)).run();
                        return null;
                    });
            userThread.when(() -> UserThread.await(any(Runnable.class)))
                    .thenAnswer(invocation -> {
                        ((Runnable) invocation.getArgument(0)).run();
                        return null;
                    });
            userThread.when(() -> UserThread.runPeriodically(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS)))
                    .thenReturn(periodicTimer);
            userThread.when(() -> UserThread.runAfter(any(Runnable.class), eq(60L)))
                    .thenAnswer(invocation -> {
                        startupRepublish.set(invocation.getArgument(0));
                        return mock(Timer.class);
                    });
            ArbitratorManager manager = new ArbitratorManager(null, arbitratorService, user, filterManager, new FederationManager(new Config()));
            manager.onAllServicesInitialized();

            // Both startup broadcasts can arrive before the seed knows our onion address.
            startupRepublish.get().run();
            verify(arbitratorService, times(2)).addDisputeAgent(eq(arbitrator), any(), any());

            ArgumentCaptor<P2PServiceListener> listener = ArgumentCaptor.forClass(P2PServiceListener.class);
            verify(p2PService).addP2PServiceListener(listener.capture());
            listener.getValue().onUpdatedDataReceived();
            verify(arbitratorService, times(3)).addDisputeAgent(eq(arbitrator), any(), any());

            when(user.getRegisteredArbitrator()).thenReturn(null);
            listener.getValue().onUpdatedDataReceived();
            verify(arbitratorService, times(3)).addDisputeAgent(eq(arbitrator), any(), any());

            manager.shutDown();
            verify(p2PService).removeP2PServiceListener(listener.getValue());
            verify(periodicTimer).stop();
        }
    }

    @Test
    public void testWaitsForBootstrapBeforeRepublishing() {
        User user = mock(User.class);
        ArbitratorService arbitratorService = mock(ArbitratorService.class);
        P2PService p2PService = mock(P2PService.class);
        FilterManager filterManager = mock(FilterManager.class);
        Arbitrator arbitrator = new Arbitrator(new NodeAddress("arbitrator:9999"), null,
                List.of("en"), 0L, null, "", null, null, null);
        when(user.getRegisteredArbitrator()).thenReturn(arbitrator);
        when(arbitratorService.getP2PService()).thenReturn(p2PService);
        when(filterManager.filterProperty()).thenReturn(new SimpleObjectProperty<>());

        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
            userThread.when(() -> UserThread.execute(any(Runnable.class)))
                    .thenAnswer(invocation -> {
                        ((Runnable) invocation.getArgument(0)).run();
                        return null;
                    });
            userThread.when(() -> UserThread.await(any(Runnable.class)))
                    .thenAnswer(invocation -> {
                        ((Runnable) invocation.getArgument(0)).run();
                        return null;
                    });
            userThread.when(() -> UserThread.runPeriodically(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS)))
                    .thenReturn(mock(Timer.class));
            ArbitratorManager manager = new ArbitratorManager(null, arbitratorService, user, filterManager, new FederationManager(new Config()));
            manager.onAllServicesInitialized();
            ArgumentCaptor<P2PServiceListener> listener = ArgumentCaptor.forClass(P2PServiceListener.class);
            verify(p2PService).addP2PServiceListener(listener.capture());
            listener.getValue().onUpdatedDataReceived();
            verify(arbitratorService, never()).addDisputeAgent(any(), any(), any());

            when(p2PService.isBootstrapped()).thenReturn(true);
            listener.getValue().onDataReceived();
            verify(arbitratorService).addDisputeAgent(eq(arbitrator), any(), any());
            manager.shutDown();
        }
    }

    @Test
    public void testIsArbitratorAvailableForLanguage() {
        User user = mock(User.class);
        ArbitratorService arbitratorService = mock(ArbitratorService.class);

        ArbitratorManager manager = new ArbitratorManager(null, arbitratorService, user, null, new FederationManager(new Config()));

        ArrayList<String> languagesOne = new ArrayList<String>() {{
            add("en");
            add("de");
        }};

        ArrayList<String> languagesTwo = new ArrayList<String>() {{
            add("en");
            add("es");
        }};

        Arbitrator one = new Arbitrator(new NodeAddress("arbitrator:1"), null,
                languagesOne, 0L, null, "", null,
                null, null);

        Arbitrator two = new Arbitrator(new NodeAddress("arbitrator:2"), null,
                languagesTwo, 0L, null, "", null,
                null, null);

        manager.addDisputeAgent(one, () -> {
        }, errorMessage -> {
        });
        manager.addDisputeAgent(two, () -> {
        }, errorMessage -> {
        });

        assertTrue(manager.isAgentAvailableForLanguage("en"));
        assertFalse(manager.isAgentAvailableForLanguage("th"));
    }

    @Test
    public void testGetArbitratorLanguages() {
        User user = mock(User.class);
        ArbitratorService arbitratorService = mock(ArbitratorService.class);

        ArbitratorManager manager = new ArbitratorManager(null, arbitratorService, user, null, new FederationManager(new Config()));

        ArrayList<String> languagesOne = new ArrayList<String>() {{
            add("en");
            add("de");
        }};

        ArrayList<String> languagesTwo = new ArrayList<String>() {{
            add("en");
            add("es");
        }};

        Arbitrator one = new Arbitrator(new NodeAddress("arbitrator:1"), null,
                languagesOne, 0L, null, "", null,
                null, null);

        Arbitrator two = new Arbitrator(new NodeAddress("arbitrator:2"), null,
                languagesTwo, 0L, null, "", null,
                null, null);

        ArrayList<NodeAddress> nodeAddresses = new ArrayList<NodeAddress>() {{
            add(two.getNodeAddress());
        }};

        manager.addDisputeAgent(one, () -> {
        }, errorMessage -> {
        });
        manager.addDisputeAgent(two, () -> {
        }, errorMessage -> {
        });

        assertThat(manager.getDisputeAgentLanguages(nodeAddresses), containsInAnyOrder("en", "es"));
        assertThat(manager.getDisputeAgentLanguages(nodeAddresses), not(containsInAnyOrder("de")));
    }



    private static final String SEED_A1 = "alpha1.onion:9999";
    private static final String SEED_A2 = "alpha2.onion:9999";
    private static final String SEED_B1 = "beta1.onion:9999";

    @TempDir
    Path tempDir;

    @Test
    public void canonicalFingerprintIgnoresWhitespaceAndListOrder() {
        ECKey first = new ECKey();
        ECKey second = new ECKey();
        FederationManifest one = FederationManifest.fromJson(manifestJson("alpha", "Alpha",
                List.of(SEED_A1, SEED_A2),
                List.of(new ArbitratorSpec("arb1.onion:9999", Hex.encode(first.getPubKey())),
                        new ArbitratorSpec("arb2.onion:9999", Hex.encode(second.getPubKey())))), "one", Config.baseCurrencyNetwork());
        FederationManifest two = FederationManifest.fromJson(manifestJson("alpha", "Alpha",
                List.of(SEED_A2, SEED_A1),
                List.of(new ArbitratorSpec("arb2.onion:9999", Hex.encode(second.getPubKey())),
                        new ArbitratorSpec("arb1.onion:9999", Hex.encode(first.getPubKey())))), "two", Config.baseCurrencyNetwork());
        assertEquals(one.getFingerprint(), two.getFingerprint());
        assertEquals(one.toCanonicalJson(), two.toCanonicalJson());
        assertEquals(SEED_A1, one.getSeedNodes().get(0));
        assertEquals("arb1.onion:9999", one.getArbitratorAddresses().get(0));
    }

    @Test
    public void manifestRejectsDuplicateArbitratorsAndInvalidKeys() {
        ECKey key = new ECKey();
        String duplicate = manifestJson("alpha", "Alpha", List.of(SEED_A1), List.of(
                new ArbitratorSpec("arb.onion:9999", Hex.encode(key.getPubKey())),
                new ArbitratorSpec("arb.onion:9999", Hex.encode(key.getPubKey()))));
        assertThrows(FederationException.class, () -> FederationManifest.fromJson(duplicate, "dup", Config.baseCurrencyNetwork()));

        String badKey = manifestJson("alpha", "Alpha", List.of(SEED_A1), List.of(
                new ArbitratorSpec("arb.onion:9999", "not-a-key")));
        assertThrows(FederationException.class, () -> FederationManifest.fromJson(badKey, "bad-key", Config.baseCurrencyNetwork()));

        String badNetwork = manifestJson("Alpha Network!", "Alpha", List.of(SEED_A1), List.of(
                new ArbitratorSpec("arb.onion:9999", Hex.encode(key.getPubKey()))));
        assertThrows(FederationException.class, () -> FederationManifest.fromJson(badNetwork, "bad-id", Config.baseCurrencyNetwork()));
    }

    @Test
    public void manifestRejectsDifferentBaseCurrencyNetwork() {
        ECKey key = new ECKey();
        JsonObject object = manifestObject("alpha", "Alpha", List.of(SEED_A1), List.of(
                new ArbitratorSpec("arb.onion:9999", Hex.encode(key.getPubKey()))));
        object.addProperty("baseCurrencyNetwork", "XMR_STAGENET");
        Config config = config("--baseCurrencyNetwork=XMR_MAINNET");
        assertThrows(FederationException.class, () -> FederationManifest.fromJson(object.toString(), "wrong-net", config.baseCurrencyNetwork));
    }

    @Test
    public void managerLoadsDirectoryAndResolvesOfferOrigins() throws IOException {
        ECKey alphaKey = new ECKey();
        ECKey betaKey = new ECKey();
        Path directory = tempDir.resolve("networks");
        Files.createDirectories(directory);
        write(directory.resolve("alpha.json"), manifestJson("alpha", "Alpha", List.of(SEED_A1, SEED_A2),
                List.of(new ArbitratorSpec("alpha-arb.onion:9999", Hex.encode(alphaKey.getPubKey())))));
        write(directory.resolve("beta.json"), manifestJson("beta", "Beta", List.of(SEED_B1),
                List.of(new ArbitratorSpec("beta-arb.onion:9999", Hex.encode(betaKey.getPubKey())))));
        Config config = config("--federationManifests=" + directory, "--federationDisabledNetworks=beta");
        FederationManager manager = new FederationManager(config);

        assertTrue(manager.isFederationEnabled());
        assertFalse(manager.isLegacyMode());
        assertEquals(2, manager.getNetworks().size());
        assertEquals(1, manager.getEnabledNetworks().size());
        assertEquals(List.of(SEED_A1, SEED_A2), new ArrayList<>(manager.getSeedNodes()));
        assertEquals("alpha", manager.getNetworkForArbitrator(new NodeAddress("alpha-arb.onion:9999")).orElseThrow().getNetworkId());
        assertEquals("alpha", manager.getNetworkForRegistrationKey(Hex.encode(alphaKey.getPubKey())).orElseThrow().getNetworkId());
        assertTrue(manager.isArbitratorEligible(new NodeAddress("alpha-arb.onion:9999")));
        assertFalse(manager.isArbitratorEligible(new NodeAddress("beta-arb.onion:9999")));
        assertTrue(manager.isTrustedArbitrator(new NodeAddress("alpha-arb.onion:9999"), Hex.encode(alphaKey.getPubKey())));
        assertFalse(manager.isTrustedArbitrator(new NodeAddress("alpha-arb.onion:9999"), Hex.encode(betaKey.getPubKey())));
        assertFalse(manager.isTrustedArbitrator(new NodeAddress("beta-arb.onion:9999"), Hex.encode(betaKey.getPubKey())));

        OffsetOffer alphaOffer = offer("alpha-arb.onion:9999");
        assertEquals(FederationManager.OfferOrigin.Status.ENABLED, manager.resolveOrigin(alphaOffer.offer).getStatus());
        assertEquals(FederationManager.OfferOrigin.Status.DISABLED,
                manager.resolveOrigin(offer("beta-arb.onion:9999").offer).getStatus());
        assertEquals(FederationManager.OfferOrigin.Status.UNKNOWN,
                manager.resolveOrigin(offer("unknown.onion:9999").offer).getStatus());
        assertEquals(FederationManager.OfferOrigin.Status.UNKNOWN, manager.resolveOrigin(mock(OfferPayload.class)).getStatus());
    }

    @Test
    public void managerRejectsCrossNetworkArbitratorOwnership() throws IOException {
        ECKey shared = new ECKey();
        Path directory = tempDir.resolve("duplicate-arbitrator");
        Files.createDirectories(directory);
        String arbitrator = Hex.encode(shared.getPubKey());
        write(directory.resolve("alpha.json"), manifestJson("alpha", "Alpha", List.of(SEED_A1),
                List.of(new ArbitratorSpec("shared.onion:9999", arbitrator))));
        write(directory.resolve("beta.json"), manifestJson("beta", "Beta", List.of(SEED_B1),
                List.of(new ArbitratorSpec("shared.onion:9999", arbitrator))));
        Config config = config("--federationManifests=" + directory);
        FederationException error = assertThrows(FederationException.class, () -> new FederationManager(config));
        assertTrue(error.getMessage().contains("arbitrator shared.onion:9999 is listed in both"));
    }

    @Test
    public void managerRejectsDuplicateNetworkIds() throws IOException {
        Path directory = tempDir.resolve("duplicate-network");
        Files.createDirectories(directory);
        ECKey first = new ECKey();
        ECKey second = new ECKey();
        write(directory.resolve("first.json"), manifestJson("alpha", "Alpha", List.of(SEED_A1),
                List.of(new ArbitratorSpec("first.onion:9999", Hex.encode(first.getPubKey())))));
        write(directory.resolve("second.json"), manifestJson("alpha", "Alpha Two", List.of(SEED_A2),
                List.of(new ArbitratorSpec("second.onion:9999", Hex.encode(second.getPubKey())))));
        Config config = config("--federationManifests=" + directory);
        assertThrows(FederationException.class, () -> new FederationManager(config));
    }

    @Test
    public void pinningAcceptsMatchingFingerprintAndRejectsMismatch() throws IOException {
        Path directory = tempDir.resolve("pinned");
        Files.createDirectories(directory);
        ECKey key = new ECKey();
        Path manifestPath = directory.resolve("alpha.json");
        write(manifestPath, manifestJson("alpha", "Alpha", List.of(SEED_A1),
                List.of(new ArbitratorSpec("alpha-arb.onion:9999", Hex.encode(key.getPubKey())))));
        FederationManifest manifest = FederationManifest.fromJson(Files.readString(manifestPath), manifestPath.toString(),
                Config.baseCurrencyNetwork());

        Path goodPin = tempDir.resolve("good-pins.json");
        write(goodPin, "{\"pins\":{\"alpha\":\"" + manifest.getFingerprint() + "\"}}");
        Config goodConfig = config("--federationManifests=" + directory, "--federationTrustStore=" + goodPin);
        assertEquals(1, new FederationManager(goodConfig).getNetworks().size());

        Path badPin = tempDir.resolve("bad-pins.json");
        write(badPin, "{\"pins\":{\"alpha\":\"" + "0".repeat(64) + "\"}}");
        Config badConfig = config("--federationManifests=" + directory, "--federationTrustStore=" + badPin);
        FederationException error = assertThrows(FederationException.class, () -> new FederationManager(badConfig));
        assertTrue(error.getMessage().contains("does not match the pinned fingerprint"));
    }

    @Test
    public void managerHonorsActivePublishingNetworkAndRuntimeToggle() throws IOException {
        ECKey alphaKey = new ECKey();
        ECKey betaKey = new ECKey();
        Path directory = tempDir.resolve("active");
        Files.createDirectories(directory);
        write(directory.resolve("alpha.json"), manifestJson("alpha", "Alpha", List.of(SEED_A1),
                List.of(new ArbitratorSpec("alpha-arb.onion:9999", Hex.encode(alphaKey.getPubKey())))));
        write(directory.resolve("beta.json"), manifestJson("beta", "Beta", List.of(SEED_B1),
                List.of(new ArbitratorSpec("beta-arb.onion:9999", Hex.encode(betaKey.getPubKey())))));
        Config config = config("--federationManifests=" + directory, "--federationNetwork=alpha");
        FederationManager manager = new FederationManager(config);

        assertTrue(manager.isArbitratorAllowedForPublishing(new NodeAddress("alpha-arb.onion:9999")));
        assertFalse(manager.isArbitratorAllowedForPublishing(new NodeAddress("beta-arb.onion:9999")));
        assertThrows(FederationException.class, () -> manager.setNetworkEnabled("alpha", false));

        manager.setNetworkEnabled("beta", false);
        assertFalse(manager.isNetworkEnabled("beta"));
        assertEquals(FederationManager.OfferOrigin.Status.DISABLED,
                manager.resolveOrigin(offer("beta-arb.onion:9999").offer).getStatus());
        manager.setNetworkEnabled("beta", true);
        assertTrue(manager.isNetworkEnabled("beta"));
    }

    @Test
    public void managerRejectsFederationWithoutSeeds() throws IOException {
        Path directory = tempDir.resolve("no-seeds");
        Files.createDirectories(directory);
        ECKey key = new ECKey();
        write(directory.resolve("alpha.json"), manifestJson("alpha", "Alpha", List.of(),
                List.of(new ArbitratorSpec("alpha-arb.onion:9999", Hex.encode(key.getPubKey())))));
        Config config = config("--federationManifests=" + directory);
        assertThrows(FederationException.class, () -> new FederationManager(config));
    }

    @Test
    public void managerRejectsMissingManifestPathAndMalformedPins() throws IOException {
        Config missing = config("--federationManifests=" + tempDir.resolve("does-not-exist"));
        assertThrows(FederationException.class, () -> new FederationManager(missing));

        Path badPins = tempDir.resolve("bad-pins.json");
        write(badPins, "{\"pins\":{\"alpha\":\"not-a-sha256\"}}");
        assertThrows(FederationException.class, () -> FederationTrustStore.load(badPins));

        ECKey key = new ECKey();
        Path directory = tempDir.resolve("schema");
        Files.createDirectories(directory);
        JsonObject wrongSchema = manifestObject("alpha", "Alpha", List.of(SEED_A1),
                List.of(new ArbitratorSpec("alpha-arb.onion:9999", Hex.encode(key.getPubKey()))));
        wrongSchema.addProperty("schemaVersion", 99);
        write(directory.resolve("alpha.json"), wrongSchema.toString());
        assertThrows(FederationException.class, () -> new FederationManager(config("--federationManifests=" + directory)));
    }

    @Test
    public void legacyModePreservesExistingArbitratorEligibility() {
        Config config = config();
        FederationManager manager = new FederationManager(config);
        assertTrue(manager.isLegacyMode());
        assertTrue(manager.isArbitratorEligible(new NodeAddress("anything.onion:9999")));
        assertTrue(manager.isArbitratorEligible(null));
        assertEquals(FederationManager.OfferOrigin.Status.LEGACY,
                manager.resolveOrigin(offer("anything.onion:9999").offer).getStatus());
        assertTrue(manager.getSeedNodes().isEmpty());
    }

    @Test
    public void offerFilterGatesUnknownAndDisabledNetworks() throws IOException {
        ECKey alphaKey = new ECKey();
        Path directory = tempDir.resolve("filter");
        Files.createDirectories(directory);
        write(directory.resolve("alpha.json"), manifestJson("alpha", "Alpha", List.of(SEED_A1),
                List.of(new ArbitratorSpec("alpha-arb.onion:9999", Hex.encode(alphaKey.getPubKey())))));
        Config config = config("--federationManifests=" + directory);
        FederationManager manager = new FederationManager(config);
        OfferFilterService filterService = new OfferFilterService(null, null, null, null, null, manager);

        assertEquals(OfferFilterService.Result.VALID,
                filterService.canTakeOfferFromNetwork(offer("alpha-arb.onion:9999").offer));
        assertEquals(OfferFilterService.Result.NETWORK_NOT_SUPPORTED,
                filterService.canTakeOfferFromNetwork(offer("unknown.onion:9999").offer));

        manager.setNetworkEnabled("alpha", false);
        assertEquals(OfferFilterService.Result.NETWORK_DISABLED,
                filterService.canTakeOfferFromNetwork(offer("alpha-arb.onion:9999").offer));

        OfferFilterService legacyFilter = new OfferFilterService(null, null, null, null, null,
                new FederationManager(config()));
        assertEquals(OfferFilterService.Result.VALID,
                legacyFilter.canTakeOfferFromNetwork(offer("unknown.onion:9999").offer));
    }

    @Test
    public void offerInfoRoundTripsNetworkProvenance() {
        haveno.proto.grpc.OfferInfo proto = haveno.proto.grpc.OfferInfo.newBuilder()
                .setNetworkId("alpha")
                .setNetworkName("Alpha")
                .build();
        OfferInfo info = OfferInfo.fromProto(proto);
        assertEquals("alpha", info.getNetworkId());
        assertEquals("Alpha", info.getNetworkName());
        assertEquals("alpha", info.toProtoMessage().getNetworkId());
        assertEquals("Alpha", info.toProtoMessage().getNetworkName());
    }

    @Test
    public void fingerprintChangesWhenTrustContentChanges() {
        ECKey key = new ECKey();
        FederationManifest first = FederationManifest.fromJson(manifestJson("alpha", "Alpha", List.of(SEED_A1),
                List.of(new ArbitratorSpec("arb.onion:9999", Hex.encode(key.getPubKey())))), "a", Config.baseCurrencyNetwork());
        FederationManifest second = FederationManifest.fromJson(manifestJson("alpha", "Alpha Two", List.of(SEED_A1),
                List.of(new ArbitratorSpec("arb.onion:9999", Hex.encode(key.getPubKey())))), "b", Config.baseCurrencyNetwork());
        assertNotEquals(first.getFingerprint(), second.getFingerprint());
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Helpers
    ///////////////////////////////////////////////////////////////////////////////////////////

    private Config config(String... options) {
        List<String> args = new ArrayList<>();
        args.add("--appDataDir=" + tempDir);
        for (String option : options) args.add(option);
        return new Config(args.toArray(String[]::new));
    }

    private void write(Path path, String content) throws IOException {
        Files.writeString(path, content);
    }

    private static String manifestJson(String networkId,
                                       String displayName,
                                       List<String> seeds,
                                       List<ArbitratorSpec> arbitrators) {
        return manifestObject(networkId, displayName, seeds, arbitrators).toString();
    }

    private static JsonObject manifestObject(String networkId,
                                             String displayName,
                                             List<String> seeds,
                                             List<ArbitratorSpec> arbitrators) {
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", FederationManifest.SCHEMA_VERSION);
        root.addProperty("networkId", networkId);
        root.addProperty("displayName", displayName);
        JsonArray seedArray = new JsonArray();
        seeds.forEach(seedArray::add);
        root.add("seedNodes", seedArray);
        JsonArray arbitratorArray = new JsonArray();
        for (ArbitratorSpec arbitrator : arbitrators) {
            JsonObject entry = new JsonObject();
            entry.addProperty("nodeAddress", arbitrator.nodeAddress);
            entry.addProperty("registrationPubKey", arbitrator.registrationPubKey);
            arbitratorArray.add(entry);
        }
        root.add("arbitrators", arbitratorArray);
        return root;
    }

    private static OffsetOffer offer(String signer) {
        OfferPayload payload = mock(OfferPayload.class);
        when(payload.getArbitratorSigner()).thenReturn(new NodeAddress(signer));
        Offer offer = mock(Offer.class);
        when(offer.getOfferPayload()).thenReturn(payload);
        return new OffsetOffer(offer);
    }

    private record ArbitratorSpec(String nodeAddress, String registrationPubKey) {
    }

    private record OffsetOffer(Offer offer) {
    }

    @Test
    public void arbitratorManagerAcceptsEnabledManifestArbitratorAndRejectsOthers() throws IOException {
        ECKey registrationKey = new ECKey();
        ECKey otherKey = new ECKey();
        Arbitrator arbitrator = arbitrator("alpha-arb.onion:9999", registrationKey);
        Path directory = tempDir.resolve("arbitrator-networks");
        Files.createDirectories(directory);
        write(directory.resolve("alpha.json"), manifest("alpha", List.of("alpha1.onion:9999"),
                "alpha-arb.onion:9999", registrationKey));
        write(directory.resolve("beta.json"), manifest("beta", List.of("beta1.onion:9999"),
                "beta-arb.onion:9999", otherKey));

        Config config = config("--federationManifests=" + directory);
        FederationManager federationManager = new FederationManager(config);
        ArbitratorManager manager = arbitratorManager(federationManager, arbitrator);
        assertTrue(manager.isPublicKeyInList(Hex.encode(registrationKey.getPubKey())));
        assertEquals(Set.of(new NodeAddress("alpha-arb.onion:9999")), manager.getVerifiedDisputeAgents().keySet());

        Config disabledConfig = config("--federationManifests=" + directory,
                "--federationDisabledNetworks=alpha");
        ArbitratorManager disabledManager = arbitratorManager(new FederationManager(disabledConfig), arbitrator);
        assertFalse(disabledManager.isPublicKeyInList(Hex.encode(registrationKey.getPubKey())));
        assertTrue(disabledManager.getVerifiedDisputeAgents().isEmpty());
    }

    @Test
    public void arbitratorManagerRejectsAddressNotPinnedByManifest() throws IOException {
        ECKey registrationKey = new ECKey();
        Arbitrator wrongAddress = arbitrator("wrong.onion:9999", registrationKey);
        Path directory = tempDir.resolve("address-mismatch");
        Files.createDirectories(directory);
        write(directory.resolve("alpha.json"), manifest("alpha", List.of("alpha1.onion:9999"),
                "alpha-arb.onion:9999", registrationKey));

        Config config = config("--federationManifests=" + directory);
        ArbitratorManager manager = arbitratorManager(new FederationManager(config), wrongAddress);
        assertTrue(manager.getVerifiedDisputeAgents().isEmpty());
    }

    @Test
    public void publishableArbitratorsAreRestrictedToConfiguredNetwork() throws IOException {
        ECKey alphaKey = new ECKey();
        ECKey betaKey = new ECKey();
        Arbitrator alpha = arbitrator("alpha-arb.onion:9999", alphaKey);
        Arbitrator beta = arbitrator("beta-arb.onion:9999", betaKey);
        Path directory = tempDir.resolve("publish-networks");
        Files.createDirectories(directory);
        write(directory.resolve("alpha.json"), manifest("alpha", List.of("alpha1.onion:9999"),
                "alpha-arb.onion:9999", alphaKey));
        write(directory.resolve("beta.json"), manifest("beta", List.of("beta1.onion:9999"),
                "beta-arb.onion:9999", betaKey));
        Config config = config("--federationManifests=" + directory, "--federationNetwork=beta");
        FederationManager federationManager = new FederationManager(config);
        ArbitratorService service = mock(ArbitratorService.class);
        when(service.getDisputeAgentSet()).thenReturn(Set.of(alpha, beta));
        User user = mock(User.class);
        ArbitratorManager manager = new ArbitratorManager(null, service, user, mock(FilterManager.class), federationManager);
        manager.updateMap();

        assertEquals(Set.of(new NodeAddress("beta-arb.onion:9999")),
                manager.getPublishableArbitrators().keySet());
        assertEquals(Set.of(new NodeAddress("alpha-arb.onion:9999"), new NodeAddress("beta-arb.onion:9999")),
                manager.getObservableMap().keySet());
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

    private static Arbitrator arbitrator(String address, ECKey registrationKey) {
        PubKeyRing ring = new PubKeyRing(Sig.generateKeyPair().getPublic(), Encryption.generateKeyPair().getPublic());
        String signature = registrationKey.signMessage(Utils.HEX.encode(ring.getSignaturePubKey().getEncoded()));
        return new Arbitrator(new NodeAddress(address), ring, List.of("en"), 1L,
                registrationKey.getPubKey(), signature, null, null, null);
    }

    private static ArbitratorManager arbitratorManager(FederationManager federationManager,
                                                       Arbitrator... arbitrators) {
        ArbitratorService service = mock(ArbitratorService.class);
        when(service.getDisputeAgentSet()).thenReturn(Set.of(arbitrators));
        return new ArbitratorManager(null, service, mock(User.class), mock(FilterManager.class), federationManager);
    }
}
