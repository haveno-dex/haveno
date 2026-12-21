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

package haveno.network.p2p.network;

import haveno.network.p2p.NodeAddress;

import com.google.common.io.BaseEncoding;

import net.i2p.crypto.eddsa.EdDSAEngine;
import net.i2p.crypto.eddsa.EdDSAPrivateKey;
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable;
import net.i2p.crypto.eddsa.spec.EdDSAPrivateKeySpec;

import org.bouncycastle.math.ec.rfc8032.Ed25519;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import java.util.Arrays;
import java.util.Base64;

import static com.google.common.base.Preconditions.checkArgument;

/**
 * Signs with the key of the node's onion service and verifies against the public key in an onion address.
 * Tor keeps the expanded Ed25519 key, which only the I2P signer takes. Verification uses Bouncy Castle.
 */
final class OnionSignature {
    private static final BaseEncoding ONION_BASE32 = BaseEncoding.base32().lowerCase().omitPadding();
    private static final String KEY_BEGIN = "-----BEGIN OPENSSH PRIVATE KEY-----";
    private static final String KEY_END = "-----END OPENSSH PRIVATE KEY-----";
    private static final byte[] TOR_KEY_HEADER = Arrays.copyOf("== ed25519v1-secret: type0 ==".getBytes(StandardCharsets.US_ASCII), 32);
    private static final byte ONION_ADDRESS_VERSION = 3;

    private final EdDSAPrivateKey privateKey;

    // takes the key file of Tor (a header before the expanded key) or of the Tor library (the Base64 of the expanded key between two marker lines)
    OnionSignature(byte[] keyFile, String onionAddress) {
        byte[] expandedKey;
        if (keyFile.length == TOR_KEY_HEADER.length + 64 && Arrays.equals(Arrays.copyOf(keyFile, TOR_KEY_HEADER.length), TOR_KEY_HEADER)) {
            expandedKey = Arrays.copyOfRange(keyFile, TOR_KEY_HEADER.length, keyFile.length);
        } else {
            String key = new String(keyFile, StandardCharsets.UTF_8).trim();
            checkArgument(key.startsWith(KEY_BEGIN) && key.endsWith(KEY_END), "Unknown format of the onion service key");
            expandedKey = Base64.getDecoder().decode(
                    key.substring(KEY_BEGIN.length(), key.length() - KEY_END.length()).replaceAll("\\s", ""));
        }
        checkArgument(expandedKey.length == 64, "Unknown length of the onion service key");
        privateKey = new EdDSAPrivateKey(new EdDSAPrivateKeySpec(EdDSANamedCurveTable.ED_25519_CURVE_SPEC, expandedKey));
        checkArgument(toOnionAddress(privateKey.getAbyte()).equals(onionAddress), "Onion service key does not match the onion address");
    }

    byte[] sign(byte[] payload) {
        try {
            EdDSAEngine signer = new EdDSAEngine();
            signer.initSign(privateKey);
            return signer.signOneShot(payload);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not sign with the onion service key", e);
        }
    }

    // accepts only the canonical form of a version 3 onion address whose public key has no small order part
    static boolean verify(NodeAddress sender, byte[] payload, byte[] signature) {
        String host = sender.getHostName();
        if (signature.length != Ed25519.SIGNATURE_SIZE || sender.getPort() < 1 || sender.getPort() > 65535 ||
                host.length() != 62 || !host.endsWith(".onion")) {
            return false;
        }
        String encoded = host.substring(0, 56);
        if (!ONION_BASE32.canDecode(encoded)) return false;
        byte[] publicKey = Arrays.copyOf(ONION_BASE32.decode(encoded), Ed25519.PUBLIC_KEY_SIZE);
        if (!toOnionAddress(publicKey).equals(host)) return false;
        Ed25519.PublicPoint point = Ed25519.validatePublicKeyFullExport(publicKey, 0);
        return point != null && Ed25519.verify(signature, 0, point, payload, 0, payload.length);
    }

    // Tor's rend-spec-v3: the public key, two bytes of a SHA3-256 checksum and the version, in base32
    static String toOnionAddress(byte[] publicKey) {
        try {
            MessageDigest sha3 = MessageDigest.getInstance("SHA3-256");
            sha3.update(".onion checksum".getBytes(StandardCharsets.US_ASCII));
            sha3.update(publicKey);
            sha3.update(ONION_ADDRESS_VERSION);
            byte[] address = ByteBuffer.allocate(publicKey.length + 3)
                    .put(publicKey)
                    .put(sha3.digest(), 0, 2)
                    .put(ONION_ADDRESS_VERSION)
                    .array();
            return ONION_BASE32.encode(address) + ".onion";
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
