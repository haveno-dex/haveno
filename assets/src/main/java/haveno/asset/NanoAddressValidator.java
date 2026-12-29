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

package haveno.asset;

/**
 * Validates a Nano (XNO) account address.
 *
 * An address is "nano_" (or the legacy "xrb_") followed by 60 characters in Nano's base32
 * alphabet: 4 zero padding bits, the 32-byte public key, then a 5-byte BLAKE2b checksum of the
 * public key, stored in reverse byte order.
 */
public class NanoAddressValidator implements AddressValidator {

    private static final String ALPHABET = "13456789abcdefghijkmnopqrstuwxyz";
    private static final int ENCODED_LENGTH = 60;

    @Override
    public AddressValidationResult validate(String address) {
        if (!isValidNanoAddress(address)) {
            return AddressValidationResult.invalidStructure();
        }
        return AddressValidationResult.validAddress();
    }

    static boolean isValidNanoAddress(String address) {
        if (address == null) return false;
        String encoded;
        if (address.startsWith("nano_")) encoded = address.substring(5);
        else if (address.startsWith("xrb_")) encoded = address.substring(4);
        else return false;
        if (encoded.length() != ENCODED_LENGTH) return false;

        // 60 characters of 5 bits = 300 bits: 4 padding bits, 256 key bits, 40 checksum bits
        byte[] bits = new byte[ENCODED_LENGTH * 5];
        for (int i = 0; i < ENCODED_LENGTH; i++) {
            int value = ALPHABET.indexOf(encoded.charAt(i));
            if (value < 0) return false;
            for (int b = 0; b < 5; b++) {
                bits[i * 5 + b] = (byte) ((value >> (4 - b)) & 1);
            }
        }
        for (int i = 0; i < 4; i++) {
            if (bits[i] != 0) return false;
        }
        byte[] publicKey = toBytes(bits, 4, 32);
        byte[] checksum = toBytes(bits, 4 + 256, 5);
        byte[] expected = Blake2b.hash(publicKey, 5);
        for (int i = 0; i < 5; i++) {
            if (checksum[i] != expected[4 - i]) return false;
        }
        return true;
    }

    private static byte[] toBytes(byte[] bits, int offset, int length) {
        byte[] out = new byte[length];
        for (int i = 0; i < length * 8; i++) {
            out[i / 8] |= (byte) (bits[offset + i] << (7 - i % 8));
        }
        return out;
    }

    /**
     * BLAKE2b (RFC 7693) without a key, for messages of at most one 128-byte block.
     */
    static final class Blake2b {

        private static final long[] IV = {
                0x6a09e667f3bcc908L, 0xbb67ae8584caa73bL, 0x3c6ef372fe94f82bL, 0xa54ff53a5f1d36f1L,
                0x510e527fade682d1L, 0x9b05688c2b3e6c1fL, 0x1f83d9abfb41bd6bL, 0x5be0cd19137e2179L
        };

        private static final int[][] SIGMA = {
                {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15},
                {14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3},
                {11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4},
                {7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8},
                {9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13},
                {2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9},
                {12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11},
                {13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10},
                {6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5},
                {10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0}
        };

        private Blake2b() {
        }

        static byte[] hash(byte[] message, int digestLength) {
            if (message.length > 128 || digestLength < 1 || digestLength > 64) {
                throw new IllegalArgumentException("unsupported BLAKE2b input");
            }
            long[] h = IV.clone();
            h[0] ^= 0x01010000L ^ digestLength;
            long[] m = new long[16];
            for (int i = 0; i < message.length; i++) {
                m[i / 8] |= (message[i] & 0xffL) << (8 * (i % 8));
            }
            long[] v = new long[16];
            System.arraycopy(h, 0, v, 0, 8);
            System.arraycopy(IV, 0, v, 8, 8);
            v[12] ^= message.length;
            v[14] = ~v[14];
            for (int r = 0; r < 12; r++) {
                int[] s = SIGMA[r % 10];
                mix(v, 0, 4, 8, 12, m[s[0]], m[s[1]]);
                mix(v, 1, 5, 9, 13, m[s[2]], m[s[3]]);
                mix(v, 2, 6, 10, 14, m[s[4]], m[s[5]]);
                mix(v, 3, 7, 11, 15, m[s[6]], m[s[7]]);
                mix(v, 0, 5, 10, 15, m[s[8]], m[s[9]]);
                mix(v, 1, 6, 11, 12, m[s[10]], m[s[11]]);
                mix(v, 2, 7, 8, 13, m[s[12]], m[s[13]]);
                mix(v, 3, 4, 9, 14, m[s[14]], m[s[15]]);
            }
            byte[] out = new byte[digestLength];
            for (int i = 0; i < digestLength; i++) {
                long word = h[i / 8] ^ v[i / 8] ^ v[i / 8 + 8];
                out[i] = (byte) (word >>> (8 * (i % 8)));
            }
            return out;
        }

        private static void mix(long[] v, int a, int b, int c, int d, long x, long y) {
            v[a] = v[a] + v[b] + x;
            v[d] = Long.rotateRight(v[d] ^ v[a], 32);
            v[c] = v[c] + v[d];
            v[b] = Long.rotateRight(v[b] ^ v[c], 24);
            v[a] = v[a] + v[b] + y;
            v[d] = Long.rotateRight(v[d] ^ v[a], 16);
            v[c] = v[c] + v[d];
            v[b] = Long.rotateRight(v[b] ^ v[c], 63);
        }
    }
}
