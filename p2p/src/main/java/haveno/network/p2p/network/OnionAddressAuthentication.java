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

import haveno.common.app.Version;
import haveno.common.util.DateUtil;

import com.google.protobuf.ByteString;

import com.google.common.base.Suppliers;
import com.google.common.util.concurrent.RateLimiter;

import java.security.SecureRandom;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import java.io.File;

import java.time.Clock;
import java.time.Instant;

import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import lombok.extern.slf4j.Slf4j;

/**
 * Proves the node's onion address to the peers it dials and verifies the proofs of the peers which dial it.
 * A proof signs both addresses, the time and a nonce with the onion service key, so it holds for one peer and once.
 */
@Slf4j
final class OnionAddressAuthentication {
    static final long TOLERANCE_MS = TimeUnit.DAYS.toMillis(1);
    static final int NONCE_BYTES = 16;
    private static final int MAX_NONCES = 65_536;
    private static final RateLimiter CLOCK_SKEW_WARNINGS = RateLimiter.create(1.0 / 60);

    private final NodeAddress local;
    private final Supplier<OnionSignature> signer;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final LinkedHashSet<ByteString> nonces = new LinkedHashSet<>(); // of the proofs accepted, oldest first

    OnionAddressAuthentication(NodeAddress local, OnionSignature signer) {
        this(local, () -> signer, Clock.systemUTC());
    }

    OnionAddressAuthentication(NodeAddress local, Supplier<OnionSignature> signer, Clock clock) {
        this.local = local;
        this.signer = signer;
        this.clock = clock;
    }

    // Reads the key which the Tor library keeps for the onion service when the first proof is signed, so that
    // publishing the service does not wait for it. A read which fails fails that proof and is tried again at the next.
    static OnionAddressAuthentication create(NodeAddress local, File keyFile) {
        return new OnionAddressAuthentication(local, Suppliers.memoize(() -> {
            try {
                return new OnionSignature(Files.readAllBytes(keyFile.toPath()), local.getHostName());
            } catch (Exception e) {
                throw new IllegalStateException("Could not load the onion service key: " + e, e);
            }
        }), Clock.systemUTC());
    }

    protobuf.OnionAddressProof sign(NodeAddress recipient) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        long timestamp = clock.millis();
        return protobuf.OnionAddressProof.newBuilder()
                .setTimestamp(timestamp)
                .setNonce(ByteString.copyFrom(nonce))
                .setSignature(ByteString.copyFrom(signer.get().sign(payload(local, recipient, timestamp, nonce))))
                .build();
    }

    // accepts a proof which the sender signed for this node within a day of our time, once
    boolean verify(NodeAddress sender, protobuf.OnionAddressProof proof) {
        long timestamp = proof.getTimestamp();
        if (proof.getNonce().size() != NONCE_BYTES ||
                !OnionSignature.verify(sender, payload(sender, local, timestamp, proof.getNonce().toByteArray()), proof.getSignature().toByteArray())) {
            return false;
        }
        long now = clock.millis();
        if (!DateUtil.isWithinTolerance(timestamp, now, TOLERANCE_MS)) {
            if (CLOCK_SKEW_WARNINGS.tryAcquire()) {
                log.warn("The address proof of {} was signed at {}, which is more than a day from our time {}. Check the system clock.",
                        sender, Instant.ofEpochMilli(timestamp), Instant.ofEpochMilli(now));
            }
            return false;
        }
        return consume(proof.getNonce());
    }

    // a nonce is accepted once, among the most recent ones
    private synchronized boolean consume(ByteString nonce) {
        if (!nonces.add(nonce)) return false;
        if (nonces.size() > MAX_NONCES) nonces.removeFirst();
        return true;
    }

    private static byte[] payload(NodeAddress sender, NodeAddress recipient, long timestamp, byte[] nonce) {
        String text = "haveno-onion-address-proof-v1|" + Version.getP2PMessageVersion() + "|" +
                sender.getFullAddress() + "|" + recipient.getFullAddress() + "|" + timestamp + "|" +
                Base64.getEncoder().encodeToString(nonce);
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
