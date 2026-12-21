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

package haveno.network.p2p.network;

import haveno.common.app.Version;
import haveno.network.p2p.NodeAddress;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class OnionAddressAuthenticationTest {

    private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");
    static final NodeAddress SENDER = new NodeAddress(OnionSignatureTest.HOST, 9999);
    // the address of the public key of RFC 8032 section 7.1, test 2
    static final NodeAddress RECEIVER = new NodeAddress(OnionSignature.toOnionAddress(
            HexFormat.of().parseHex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c")), 9998);

    @BeforeEach
    public void setUp() {
        Version.setBaseCryptoNetworkId(1);
    }

    static OnionAddressAuthentication dialer(Instant instant) {
        OnionSignature signer = new OnionSignature(OnionSignatureTest.TOR_KEY_FILE, SENDER.getHostName());
        return new OnionAddressAuthentication(SENDER, () -> signer, Clock.fixed(instant, ZoneOffset.UTC));
    }

    static OnionAddressAuthentication listener(Instant instant) {
        return new OnionAddressAuthentication(RECEIVER, () -> null, Clock.fixed(instant, ZoneOffset.UTC));
    }

    @Test
    public void testProofBindsBothAddressesNetworkTimeAndNonce() {
        protobuf.OnionAddressProof proof = dialer(NOW).sign(RECEIVER);
        String text = "haveno-onion-address-proof-v1|" + Version.getP2PMessageVersion() + "|" +
                SENDER.getFullAddress() + "|" + RECEIVER.getFullAddress() + "|" + NOW.toEpochMilli() + "|" +
                Base64.getEncoder().encodeToString(proof.getNonce().toByteArray());
        assertTrue(OnionSignature.verify(SENDER, text.getBytes(StandardCharsets.UTF_8), proof.getSignature().toByteArray()));

        OnionAddressAuthentication listener = listener(NOW);
        assertFalse(listener.verify(RECEIVER, proof)); // another sender
        assertFalse(listener.verify(new NodeAddress(SENDER.getHostName(), 9998), proof)); // another port
        assertFalse(new OnionAddressAuthentication(SENDER, () -> null, Clock.fixed(NOW, ZoneOffset.UTC)).verify(SENDER, proof)); // another receiver
        assertFalse(listener.verify(SENDER, proof.toBuilder().setTimestamp(proof.getTimestamp() + 1).build()));
        assertFalse(listener.verify(SENDER, proof.toBuilder().clearNonce().build()));
        assertFalse(listener.verify(SENDER, proof.toBuilder().clearSignature().build()));
        Version.setBaseCryptoNetworkId(2);
        assertFalse(listener.verify(SENDER, proof)); // another network
        Version.setBaseCryptoNetworkId(1);
        assertTrue(listener.verify(SENDER, proof)); // a refused proof does not use up its nonce
    }

    @Test
    public void testProofIsAcceptedOnceUntilRestart() {
        protobuf.OnionAddressProof proof = dialer(NOW).sign(RECEIVER);
        OnionAddressAuthentication listener = listener(NOW);
        assertEquals(1, IntStream.range(0, 16).parallel().filter(i -> listener.verify(SENDER, proof)).count());
        assertFalse(listener.verify(SENDER, proof));
        assertTrue(listener.verify(SENDER, dialer(NOW).sign(RECEIVER)));
        assertTrue(listener(NOW).verify(SENDER, proof));
    }

    @Test
    public void testProofOutsideTimeToleranceIsRefused() {
        long tolerance = OnionAddressAuthentication.TOLERANCE_MS;
        for (long delta : new long[] {-tolerance - 1, -tolerance, tolerance, tolerance + 1}) {
            assertEquals(Math.abs(delta) <= tolerance, listener(NOW.plusMillis(delta)).verify(SENDER, dialer(NOW).sign(RECEIVER)));
        }
        for (long extreme : new long[] {Long.MIN_VALUE, Long.MAX_VALUE}) {
            assertFalse(listener(NOW).verify(SENDER, dialer(Instant.ofEpochMilli(extreme)).sign(RECEIVER)));
        }
    }

    @Test
    public void testNodeSignsOnlyWithTheKeyOfItsAddress(@TempDir File dir) throws Exception {
        File keyFile = new File(dir, "private_key");
        OnionAddressAuthentication node = OnionAddressAuthentication.create(SENDER, keyFile); // reads the key at the first proof
        assertThrows(IllegalStateException.class, () -> node.sign(RECEIVER)); // no key file
        Files.writeString(keyFile.toPath(), OnionSignatureTest.STORED_KEY);
        protobuf.OnionAddressProof proof = node.sign(RECEIVER); // a read which failed is tried again
        assertTrue(new OnionAddressAuthentication(RECEIVER, () -> null, Clock.systemUTC()).verify(SENDER, proof));
        assertThrows(IllegalStateException.class, () -> OnionAddressAuthentication.create(RECEIVER, keyFile).sign(SENDER)); // the key of another address
    }
}
