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

import haveno.network.p2p.NodeAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class OnionSignatureTest {

    // the stored Tor key, onion address and signature of the empty message for RFC 8032 section 7.1, test 1
    static final String HOST = "25njqamcweflpvkl73j4szahhihoc4xt3ktcgjnpaingr5yhkenl5sid.onion";
    static final String STORED_KEY = "-----BEGIN OPENSSH PRIVATE KEY-----\n" +
            "MHyDhk8oM8tCei7xwAoBPP3/J2jZgMCjpSDwBpBN6U+bTwr+KAt0aneGhOdUQlAgV7dHOgPwj5b1o46Sh+Afjw==\n" +
            "-----END OPENSSH PRIVATE KEY-----\n";
    // the same key as Tor itself stores it beside the hostname of an onion service: a 32 byte header before the expanded key
    static final byte[] TOR_KEY_FILE = ByteBuffer.allocate(96)
            .put("== ed25519v1-secret: type0 ==".getBytes(StandardCharsets.US_ASCII)).position(32)
            .put(Base64.getDecoder().decode(STORED_KEY.split("\n")[1])).array();
    private static final byte[] MESSAGE = new byte[0];
    private static final byte[] SIGNATURE = HexFormat.of().parseHex(
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
            "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b");

    @Test
    public void testSignsWithStoredTorKeyAsRfc8032() {
        assertArrayEquals(SIGNATURE, new OnionSignature(STORED_KEY.getBytes(StandardCharsets.UTF_8), HOST).sign(MESSAGE));
        assertArrayEquals(SIGNATURE, new OnionSignature(TOR_KEY_FILE, HOST).sign(MESSAGE));
        assertTrue(OnionSignature.verify(new NodeAddress(HOST, 9999), MESSAGE, SIGNATURE));
        assertFalse(OnionSignature.verify(new NodeAddress(HOST, 9999), new byte[] {1}, SIGNATURE));
        assertFalse(OnionSignature.verify(new NodeAddress(HOST, 9999), MESSAGE, new byte[63]));
    }

    @Test
    public void testRejectsAddressWhichIsNotCanonical() {
        for (String invalid : new String[] {"localhost", HOST.substring(1), HOST.toUpperCase(Locale.ROOT),
                HOST.replace("nl5sid", "nl4sid"), HOST.replace("nl5sid", "nl5sie"), HOST.replace("n", "#")}) {
            assertFalse(OnionSignature.verify(new NodeAddress(invalid, 9999), MESSAGE, SIGNATURE), invalid);
        }
        assertFalse(OnionSignature.verify(new NodeAddress(HOST, 0), MESSAGE, SIGNATURE));
        assertFalse(OnionSignature.verify(new NodeAddress(HOST, 65536), MESSAGE, SIGNATURE));
    }

    @Test
    public void testRejectsSmallOrderKeyAndKeyOfAnotherAddress() {
        byte[] identity = new byte[32];
        identity[0] = 1;
        String host = OnionSignature.toOnionAddress(identity);
        assertFalse(OnionSignature.verify(new NodeAddress(host, 9999), MESSAGE, SIGNATURE));
        assertThrows(IllegalArgumentException.class, () -> new OnionSignature(STORED_KEY.getBytes(StandardCharsets.UTF_8), host));
        assertThrows(IllegalArgumentException.class, () -> new OnionSignature(TOR_KEY_FILE, host));
        assertThrows(IllegalArgumentException.class, () -> new OnionSignature(STORED_KEY.replace("OPENSSH", "RSA").getBytes(StandardCharsets.UTF_8), HOST));
        byte[] otherHeader = TOR_KEY_FILE.clone();
        otherHeader[28] = '1';
        assertThrows(IllegalArgumentException.class, () -> new OnionSignature(otherHeader, HOST));
        assertThrows(IllegalArgumentException.class, () -> new OnionSignature(Arrays.copyOf(TOR_KEY_FILE, 95), HOST));
    }
}
