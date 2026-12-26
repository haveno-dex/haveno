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

package haveno.core.account.sign;


import com.google.common.base.Charsets;
import haveno.common.crypto.CryptoException;
import haveno.common.crypto.Encryption;
import haveno.common.crypto.Hash;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.PubKeyRing;
import haveno.common.crypto.Sig;
import haveno.common.util.Utilities;
import haveno.core.account.witness.AccountAgeWitness;
import haveno.core.filter.FilterManager;
import haveno.core.offer.OfferUtil;
import haveno.core.support.dispute.arbitration.arbitrator.ArbitratorManager;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.storage.payload.PersistableNetworkPayload;
import haveno.network.p2p.storage.persistence.AppendOnlyDataStoreService;
import org.bitcoinj.core.ECKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.security.KeyPair;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.Base64;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static haveno.core.account.sign.SignedWitness.VerificationMethod.ARBITRATOR;
import static haveno.core.account.sign.SignedWitness.VerificationMethod.TRADE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

public class SignedWitnessServiceTest {
    private SignedWitnessService signedWitnessService;
    private byte[] account1DataHash;
    private byte[] account2DataHash;
    private byte[] account3DataHash;
    private AccountAgeWitness aew1;
    private AccountAgeWitness aew2;
    private AccountAgeWitness aew3;
    private byte[] signature1;
    private byte[] signature2;
    private byte[] signature3;
    private byte[] signer1PubKey;
    private byte[] signer2PubKey;
    private byte[] signer3PubKey;
    private byte[] witnessOwner1PubKey;
    private byte[] witnessOwner2PubKey;
    private byte[] witnessOwner3PubKey;
    private long date1;
    private long date2;
    private long date3;
    private long tradeAmount1;
    private long tradeAmount2;
    private long tradeAmount3;
    private long SIGN_AGE_1 = SignedWitnessService.SIGNER_AGE_DAYS * 3 + 5;
    private long SIGN_AGE_2 = SignedWitnessService.SIGNER_AGE_DAYS * 2 + 4;
    private long SIGN_AGE_3 = SignedWitnessService.SIGNER_AGE_DAYS + 3;
    private KeyRing keyRing;
    private P2PService p2pService;
    private FilterManager filterManager;
    private ECKey arbitrator1Key;
    KeyPair peer1KeyPair;
    KeyPair peer2KeyPair;
    KeyPair peer3KeyPair;

    @BeforeEach
    public void setup() throws Exception {
        AppendOnlyDataStoreService appendOnlyDataStoreService = mock(AppendOnlyDataStoreService.class);
        ArbitratorManager arbitratorManager = mock(ArbitratorManager.class);
        when(arbitratorManager.isPublicKeyInList(any())).thenReturn(true);
        keyRing = mock(KeyRing.class);
        p2pService = mock(P2PService.class);
        filterManager = mock(FilterManager.class);
        signedWitnessService = new SignedWitnessService(keyRing, p2pService, arbitratorManager, null, appendOnlyDataStoreService, null, filterManager, Clock.systemDefaultZone());
        account1DataHash = org.bitcoinj.core.Utils.sha256hash160(new byte[]{1});
        account2DataHash = org.bitcoinj.core.Utils.sha256hash160(new byte[]{2});
        account3DataHash = org.bitcoinj.core.Utils.sha256hash160(new byte[]{3});
        long account1CreationTime = getTodayMinusNDays(SIGN_AGE_1 + 1);
        long account2CreationTime = getTodayMinusNDays(SIGN_AGE_2 + 1);
        long account3CreationTime = getTodayMinusNDays(SIGN_AGE_3 + 1);
        aew1 = new AccountAgeWitness(account1DataHash, account1CreationTime);
        aew2 = new AccountAgeWitness(account2DataHash, account2CreationTime);
        aew3 = new AccountAgeWitness(account3DataHash, account3CreationTime);
        arbitrator1Key = new ECKey();
        peer1KeyPair = Sig.generateKeyPair();
        peer2KeyPair = Sig.generateKeyPair();
        peer3KeyPair = Sig.generateKeyPair();
        signature1 = arbitrator1Key.signMessage(Utilities.encodeToHex(account1DataHash)).getBytes(Charsets.UTF_8);
        signature2 = Sig.sign(peer1KeyPair.getPrivate(), account2DataHash);
        signature3 = Sig.sign(peer2KeyPair.getPrivate(), account3DataHash);
        date1 = getTodayMinusNDays(SIGN_AGE_1);
        date2 = getTodayMinusNDays(SIGN_AGE_2);
        date3 = getTodayMinusNDays(SIGN_AGE_3);
        signer1PubKey = arbitrator1Key.getPubKey();
        signer2PubKey = Sig.getPublicKeyBytes(peer1KeyPair.getPublic());
        signer3PubKey = Sig.getPublicKeyBytes(peer2KeyPair.getPublic());
        witnessOwner1PubKey = Sig.getPublicKeyBytes(peer1KeyPair.getPublic());
        witnessOwner2PubKey = Sig.getPublicKeyBytes(peer2KeyPair.getPublic());
        witnessOwner3PubKey = Sig.getPublicKeyBytes(peer3KeyPair.getPublic());
        tradeAmount1 = 1000;
        tradeAmount2 = 1001;
        tradeAmount3 = 1001;
    }

    @Test
    public void testReencodedArbitratorSignaturesCannotCreateSignerRoots() {
        SignedWitness original = new SignedWitness(ARBITRATOR, account1DataHash, signature1,
                signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        signedWitnessService.addToMap(original);
        assertTrue(signedWitnessService.verifySignature(original));
        byte[] headerChanged = Base64.getDecoder().decode(signature1);
        headerChanged[0] -= 4;
        byte[] highS = Base64.getDecoder().decode(signature1);
        BigInteger s = new BigInteger(1, Arrays.copyOfRange(highS, 33, 65));
        byte[] alternateS = org.bitcoinj.core.Utils.bigIntegerToBytes(ECKey.CURVE.getN().subtract(s), 32);
        System.arraycopy(alternateS, 0, highS, 33, 32);
        highS[0] = (byte) (27 + ((highS[0] - 27) ^ 1));
        for (byte[] signature : List.of(Base64.getEncoder().encode(headerChanged), Base64.getEncoder().encode(highS),
                new String(signature1, Charsets.UTF_8).replace("=", "").getBytes(Charsets.UTF_8))) {
            SignedWitness forged = new SignedWitness(ARBITRATOR, account1DataHash, signature,
                    signer1PubKey, witnessOwner2PubKey, date1, tradeAmount1);
            assertFalse(signedWitnessService.verifySignature(forged));
            signedWitnessService.addToMap(forged);
        }
        SignedWitness sameHash = new SignedWitness(ARBITRATOR, account1DataHash, signature1,
                signer1PubKey, witnessOwner2PubKey, date1, tradeAmount1);
        signedWitnessService.addToMap(sameHash);
        SignedWitness child = new SignedWitness(TRADE, account3DataHash, signature3,
                signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);
        signedWitnessService.addToMap(child);
        assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew3));
        assertTrue(signedWitnessService.isSignedAccountAgeWitness(aew1));
    }

    @Test
    public void testReencodedPeerSignaturesCannotCreateSigners() throws Exception {
        signedWitnessService.addToMap(new SignedWitness(ARBITRATOR, account1DataHash, signature1,
                signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1));
        // DER requires a leading zero byte when the high bit of r is set, which a lenient decoder also accepts dropped
        byte[] canonical;
        do {
            canonical = Sig.sign(peer1KeyPair.getPrivate(), account2DataHash);
        } while (canonical[4] != 0);
        byte[] reencoded = new byte[canonical.length - 1];
        System.arraycopy(canonical, 0, reencoded, 0, 4);
        System.arraycopy(canonical, 5, reencoded, 4, canonical.length - 5);
        reencoded[1]--;
        reencoded[3]--;
        KeyPair attacker = Sig.generateKeyPair();
        byte[] attackerPubKey = Sig.getPublicKeyBytes(attacker.getPublic());
        SignedWitness original = new SignedWitness(TRADE, account2DataHash, canonical, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness replay = new SignedWitness(TRADE, account2DataHash, reencoded, signer2PubKey, attackerPubKey, date2, tradeAmount2);
        assertFalse(Arrays.equals(original.getHash(), replay.getHash()));
        assertTrue(signedWitnessService.verifySignature(original));
        assertFalse(signedWitnessService.verifySignature(replay));
        signedWitnessService.addToMap(original);
        signedWitnessService.addToMap(replay);
        signedWitnessService.addToMap(new SignedWitness(TRADE, account3DataHash, Sig.sign(attacker.getPrivate(), account3DataHash),
                attackerPubKey, witnessOwner3PubKey, date3, tradeAmount3));
        assertTrue(signedWitnessService.isSignedAccountAgeWitness(aew2));
        assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew3));
    }

    @Test
    public void testSignaturesOfOtherDataCannotCreateSigners() throws Exception {
        signedWitnessService.addToMap(new SignedWitness(ARBITRATOR, account1DataHash, signature1,
                signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1));
        // a signer signs the hash of each storage entry and the id of an offer it takes, and an arbitrator its storage key at registration
        byte[] entryHash = Hash.getSha256Hash(new byte[]{1});
        byte[] offerId = OfferUtil.getRandomOfferId().getBytes(Charsets.UTF_8);
        KeyPair attacker = Sig.generateKeyPair();
        byte[] attackerPubKey = Sig.getPublicKeyBytes(attacker.getPublic());
        for (SignedWitness replay : List.of(
                new SignedWitness(TRADE, entryHash, Sig.sign(peer1KeyPair.getPrivate(), entryHash),
                        signer2PubKey, attackerPubKey, date2, tradeAmount2),
                new SignedWitness(TRADE, offerId, Sig.sign(peer1KeyPair.getPrivate(), offerId),
                        signer2PubKey, attackerPubKey, date2, tradeAmount2),
                new SignedWitness(ARBITRATOR, witnessOwner1PubKey,
                        arbitrator1Key.signMessage(Utilities.encodeToHex(witnessOwner1PubKey)).getBytes(Charsets.UTF_8),
                        signer1PubKey, attackerPubKey, date2, tradeAmount2))) {
            assertFalse(signedWitnessService.verifySignature(replay));
            signedWitnessService.addToMap(replay);
        }
        signedWitnessService.addToMap(new SignedWitness(TRADE, account3DataHash, Sig.sign(attacker.getPrivate(), account3DataHash),
                attackerPubKey, witnessOwner3PubKey, date3, tradeAmount3));
        assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew3));
        assertTrue(signedWitnessService.isSignedAccountAgeWitness(aew1));
    }

    @Test
    public void testMalformedArbitratorWitnessesDoNotBreakAccountEvaluation() {
        byte[] malformedSignature = new byte[65];
        malformedSignature[0] = 31;
        for (SignedWitness witness : List.of(
                new SignedWitness(ARBITRATOR, account1DataHash, signature1, new byte[0], witnessOwner1PubKey, date1, tradeAmount1),
                new SignedWitness(ARBITRATOR, account1DataHash, Base64.getEncoder().encode(malformedSignature),
                        signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1),
                new SignedWitness(ARBITRATOR, account1DataHash, ("A".repeat(64) + "=").getBytes(Charsets.UTF_8),
                        signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1),
                new SignedWitness(TRADE, account1DataHash, signature1, new byte[0], witnessOwner1PubKey, date1, tradeAmount1),
                new SignedWitness(ARBITRATOR, new byte[0], signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1),
                new SignedWitness(TRADE, account1DataHash, signature1, signer1PubKey, new byte[0], date1, tradeAmount1))) {
            signedWitnessService.addToMap(witness);
            assertFalse(signedWitnessService.isSignedByArbitrator(aew1));
            assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew1));
            assertFalse(signedWitnessService.verifySignature(witness));
        }
        SignedWitness valid = new SignedWitness(ARBITRATOR, account2DataHash,
                arbitrator1Key.signMessage(Utilities.encodeToHex(account2DataHash)).getBytes(Charsets.UTF_8),
                signer1PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        signedWitnessService.addToMap(valid);
        assertTrue(signedWitnessService.isSignedByArbitrator(aew2));
    }

    @Test
    public void testEmptySignerKeyDoesNotBreakChainEvaluation() {
        signedWitnessService.addToMap(new SignedWitness(TRADE, account1DataHash, signature1, new byte[0], signer2PubKey, date1, tradeAmount1));
        signedWitnessService.addToMap(new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1));
        signedWitnessService.addToMap(new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew2));
    }

    @Test
    public void testExtremeWitnessDatesDoNotBreakChainEvaluation() {
        signedWitnessService.addToMap(new SignedWitness(TRADE, account2DataHash, signature2,
                signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2));
        long signerAge = TimeUnit.DAYS.toMillis(SignedWitnessService.SIGNER_AGE_DAYS);
        for (long date : new long[]{Long.MIN_VALUE, Long.MIN_VALUE + signerAge - 1,
                Long.MIN_VALUE + signerAge, Long.MAX_VALUE}) {
            SignedWitness witness = new SignedWitness(TRADE, account3DataHash, signature3,
                    signer3PubKey, witnessOwner3PubKey, date, tradeAmount3);
            signedWitnessService.addToMap(witness);
            assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew3));
            signedWitnessService.removeSignedWitness(witness);
        }
        signedWitnessService.addToMap(new SignedWitness(ARBITRATOR, account1DataHash, signature1,
                signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew2));
    }

    @Test
    public void testWitnessDatesComeFromChainedWitnessesOnly() throws Exception {
        signedWitnessService.addToMap(new SignedWitness(ARBITRATOR, account1DataHash, signature1,
                signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1));
        KeyPair unchainedSigner = Sig.generateKeyPair();
        signedWitnessService.addToMap(new SignedWitness(TRADE, account1DataHash, Sig.sign(unchainedSigner.getPrivate(), account1DataHash),
                Sig.getPublicKeyBytes(unchainedSigner.getPublic()), witnessOwner1PubKey, getTodayMinusNDays(SIGN_AGE_1 + 100), tradeAmount1));
        assertEquals(List.of(date1), signedWitnessService.getVerifiedWitnessDateList(aew1));
    }

    @Test
    public void testBranchingWitnessGraphsDoNotStallChainEvaluation() throws Exception {
        KeyPair[] keys = new KeyPair[33];
        for (int i = 0; i < keys.length; i++) keys[i] = Sig.generateKeyPair();
        when(keyRing.getPubKeyRing()).thenReturn(new PubKeyRing(keys[0].getPublic(), Encryption.generateKeyPair().getPublic()));
        // two valid trader signed witnesses per level, each level a signing period older, with no arbitrator root
        for (int level = 0; level < keys.length - 1; level++) {
            for (int branch = 0; branch < 2; branch++) {
                byte[] hash = level == 0 ? account3DataHash : org.bitcoinj.core.Utils.sha256hash160(new byte[]{(byte) level, (byte) branch});
                signedWitnessService.addToMap(new SignedWitness(TRADE, hash, Sig.sign(keys[level + 1].getPrivate(), hash),
                        Sig.getPublicKeyBytes(keys[level + 1].getPublic()), Sig.getPublicKeyBytes(keys[level].getPublic()),
                        getTodayMinusNDays((level + 1) * (SignedWitnessService.SIGNER_AGE_DAYS + 1)), tradeAmount1));
            }
        }
        Method gaps = SignedWitnessService.class.getDeclaredMethod("getOwnSignerChainGaps");
        gaps.setAccessible(true);
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew3));
            assertTrue(signedWitnessService.getVerifiedWitnessDateList(aew3).isEmpty());
            assertEquals(2, ((Set<?>) gaps.invoke(signedWitnessService)).size());
        });
    }

    @Test
    public void testForgedLeavesShareFailedSignerWalks() throws Exception {
        // many forged leaves over one account, each signed by a key owning as many unchained witnesses
        KeyPair attacker = Sig.generateKeyPair();
        byte[] attackerPubKey = Sig.getPublicKeyBytes(attacker.getPublic());
        for (int i = 0; i < 600; i++) {
            signedWitnessService.addToMap(new SignedWitness(TRADE, account3DataHash, Sig.sign(attacker.getPrivate(), account3DataHash),
                    attackerPubKey, witnessOwner3PubKey, getTodayMinusNDays(1), tradeAmount3));
            byte[] hash = org.bitcoinj.core.Utils.sha256hash160(new byte[]{(byte) i, (byte) (i >> 8)});
            signedWitnessService.addToMap(new SignedWitness(TRADE, hash, Sig.sign(attacker.getPrivate(), hash),
                    attackerPubKey, attackerPubKey, getTodayMinusNDays(SignedWitnessService.SIGNER_AGE_DAYS + 2), tradeAmount3));
        }
        // signature results are cached, so the timed block measures the signer walks alone
        signedWitnessService.getSignedWitnessMapValues().forEach(signedWitnessService::verifySignature);
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew3));
            assertTrue(signedWitnessService.getVerifiedWitnessDateList(aew3).isEmpty());
        });
    }

    @Test
    public void testGetSignerChainSkipsSignersNewerWitnesses() throws Exception {
        // peer1 is signed by an arbitrator and then signs 60 own accounts, each a signing period newer than the last
        SignedWitness root = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey,
                getTodayMinusNDays(61 * (SignedWitnessService.SIGNER_AGE_DAYS + 1)), tradeAmount1);
        signedWitnessService.addToMap(root);
        for (int i = 1; i <= 60; i++) {
            byte[] hash = org.bitcoinj.core.Utils.sha256hash160(new byte[]{(byte) i});
            signedWitnessService.addToMap(new SignedWitness(TRADE, hash, Sig.sign(peer1KeyPair.getPrivate(), hash), witnessOwner1PubKey,
                    witnessOwner1PubKey, getTodayMinusNDays(i * (SignedWitnessService.SIGNER_AGE_DAYS + 1)), tradeAmount1));
        }
        SignedWitness leaf = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, getTodayMinusNDays(2), tradeAmount2);
        signedWitnessService.addToMap(leaf);
        long time = new Date().getTime() + TimeUnit.DAYS.toMillis(SignedWitnessService.SIGNER_AGE_DAYS);
        assertEquals(Set.of(leaf, root), signedWitnessService.getSignerChain(witnessOwner2PubKey, time));
    }

    @Test
    public void testIsSignedAccountAgeWitnessByOwner() {
        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        signedWitnessService.addToMap(sw1);

        assertTrue(signedWitnessService.isSignedAccountAgeWitness(aew1, witnessOwner1PubKey));
        assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew1, witnessOwner2PubKey));
        assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew2, witnessOwner2PubKey));

        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey,
                witnessOwner2PubKey, getTodayMinusNDays(1), tradeAmount2);
        signedWitnessService.addToMap(sw2);
        assertTrue(signedWitnessService.isSignedAccountAgeWitness(aew2, witnessOwner2PubKey));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew2, witnessOwner1PubKey));

        signedWitnessService.removeSignedWitness(sw1);
        assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew2, witnessOwner2PubKey));
        signedWitnessService.addToMap(sw1);
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner2PubKey))).thenReturn(true);
        assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew2, witnessOwner2PubKey));
    }

    @Test
    public void testIsSignerAccountAgeWitnessByOwner() {
        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        signedWitnessService.addToMap(sw1);

        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew1, witnessOwner1PubKey));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew1, witnessOwner2PubKey));

        // a peer signature only counts once it is a signing period old
        SignedWitness newSw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey,
                witnessOwner2PubKey, getTodayMinusNDays(SignedWitnessService.SIGNER_AGE_DAYS - 1), tradeAmount2);
        signedWitnessService.addToMap(newSw2);
        assertTrue(signedWitnessService.isSignedAccountAgeWitness(aew2, witnessOwner2PubKey));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew2, witnessOwner2PubKey));
        signedWitnessService.removeSignedWitness(newSw2);

        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey,
                witnessOwner2PubKey, getTodayMinusNDays(SignedWitnessService.SIGNER_AGE_DAYS + 1), tradeAmount2);
        signedWitnessService.addToMap(sw2);
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew2, witnessOwner2PubKey));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew2, witnessOwner1PubKey));

        signedWitnessService.removeSignedWitness(sw1);
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew2, witnessOwner2PubKey));
    }

    @Test
    public void testIsValidAccountAgeWitnessOk() {
        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);

        signedWitnessService.addToMap(sw1);
        signedWitnessService.addToMap(sw2);
        signedWitnessService.addToMap(sw3);

        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }

    // Chain arbitrator -> peer1(sw1) -> peer2(sw2) -> peer3(sw3): getSignerChain for account3's signer
    // (peer2) returns the minimal path {sw2, sw1} up to the arbitrator root, excluding sw3 itself and
    // witnesses on dead-end branches.
    @Test
    public void testGetSignerChainCollectsMinimalPathUpToArbitrator() throws Exception {
        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);

        // dead-end branch: peer1's account also signed by peer3, whose own witness fails the date check
        byte[] signatureX = Sig.sign(peer3KeyPair.getPrivate(), account1DataHash);
        SignedWitness swX = new SignedWitness(TRADE, account1DataHash, signatureX, witnessOwner3PubKey, witnessOwner1PubKey, date1, tradeAmount1);

        signedWitnessService.addToMap(sw1);
        signedWitnessService.addToMap(sw2);
        signedWitnessService.addToMap(sw3);
        signedWitnessService.addToMap(swX);

        Set<SignedWitness> chain = signedWitnessService.getSignerChain(signer3PubKey, date3);
        assertTrue(chain.contains(sw1));
        assertTrue(chain.contains(sw2));
        assertEquals(2, chain.size());
    }

    // Reproduces #2182: account3's witness (sw3) is present but its signer chain (sw1, sw2) is missing, so it
    // appears unsigned; supplying the chain in-band heals validation.
    @Test
    public void testAddValidSignerChainHealsMissingChain() {
        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);

        // Only account3's own witness is present; the signer chain is missing -> appears unsigned.
        signedWitnessService.addToMap(sw3);
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));

        // Delivering the valid signer chain in-band heals validation.
        signedWitnessService.addValidSignerChain(List.of(sw1, sw2), signer3PubKey);
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }

    @Test
    public void testAddValidSignerChainRejectsOversizedInputBeforeReadingWitnesses() {
        SignedWitness witness = mock(SignedWitness.class);
        signedWitnessService.addValidSignerChain(Collections.nCopies(SignedWitnessService.MAX_SIGNER_CHAIN_SIZE + 1, witness), signer3PubKey);
        verifyNoInteractions(witness);
        assertTrue(signedWitnessService.getSignedWitnessMapValues().isEmpty());
    }

    @Test
    public void testAddValidSignerChainAcceptsInputAtSizeLimit() {
        SignedWitness witness = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        signedWitnessService.addValidSignerChain(Collections.nCopies(SignedWitnessService.MAX_SIGNER_CHAIN_SIZE, witness), witnessOwner1PubKey);
        assertTrue(signedWitnessService.getSignedWitnessMapValues().contains(witness));
    }

    // A forged/invalid witness supplied as a "signer chain" must be rejected, so no trust is gained.
    @Test
    public void testAddValidSignerChainRejectsInvalidWitness() {
        SignedWitness sw2Bad = new SignedWitness(TRADE, account2DataHash, new byte[]{1, 2, 3}, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);

        signedWitnessService.addToMap(sw3);
        signedWitnessService.addValidSignerChain(List.of(sw2Bad), signer3PubKey);

        // The invalid witness was not added, so account3 still does not validate.
        assertFalse(signedWitnessService.getSignedWitnessMapValues().contains(sw2Bad));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }

    // A witness whose signature is well-formed but signed by a key other than the claimed signer must be
    // rejected, so chain links up to an arbitrator root cannot be forged.
    @Test
    public void testAddValidSignerChainRejectsForgedSignature() throws Exception {
        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        byte[] forgedSignature = Sig.sign(peer3KeyPair.getPrivate(), account2DataHash);
        SignedWitness sw2Forged = new SignedWitness(TRADE, account2DataHash, forgedSignature, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);

        signedWitnessService.addToMap(sw3);
        signedWitnessService.addValidSignerChain(List.of(sw1, sw2Forged), signer3PubKey);

        assertFalse(signedWitnessService.getSignedWitnessMapValues().contains(sw2Forged));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }

    // A valid witness which does not chain from the given signer's pub key must be rejected, so trade
    // peers cannot inject unrelated witnesses.
    @Test
    public void testAddValidSignerChainRejectsUnconnectedWitness() {
        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);

        // sw1 is valid but only reachable from signer3PubKey through the missing sw2.
        signedWitnessService.addValidSignerChain(List.of(sw1), signer3PubKey);
        assertFalse(signedWitnessService.getSignedWitnessMapValues().contains(sw1));
    }

    // A self-generated chain that chains from the signer's pub key but never reaches an arbitrator root proves
    // nothing and must not be stored, so a malicious peer cannot use it to spam the network storage (#2424).
    @Test
    public void testAddValidSignerChainRejectsChainWithoutArbitratorRoot() throws Exception {
        KeyPair keyA = Sig.generateKeyPair();
        KeyPair keyB = Sig.generateKeyPair();
        byte[] pubA = Sig.getPublicKeyBytes(keyA.getPublic());
        byte[] pubB = Sig.getPublicKeyBytes(keyB.getPublic());
        byte[] sigA = Sig.sign(keyA.getPrivate(), account1DataHash);
        byte[] sigB = Sig.sign(keyB.getPrivate(), account2DataHash);

        // seller <- keyA <- keyB, all offline keys, no arbitrator anywhere on the chain
        SignedWitness wA = new SignedWitness(TRADE, account1DataHash, sigA, pubA, signer3PubKey, date1, tradeAmount1);
        SignedWitness wB = new SignedWitness(TRADE, account2DataHash, sigB, pubB, pubA, date2, tradeAmount2);

        signedWitnessService.addValidSignerChain(List.of(wA, wB), signer3PubKey);
        assertFalse(signedWitnessService.getSignedWitnessMapValues().contains(wA));
        assertFalse(signedWitnessService.getSignedWitnessMapValues().contains(wB));
    }

    @Test
    public void testIsValidAccountAgeWitnessArbitratorSignatureProblem() {
        signature1 = new byte[]{1, 2, 3};

        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);

        signedWitnessService.addToMap(sw1);
        signedWitnessService.addToMap(sw2);
        signedWitnessService.addToMap(sw3);

        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }

    @Test
    public void testIsValidAccountAgeWitnessPeerSignatureProblem() {
        signature2 = new byte[]{1, 2, 3};

        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);

        signedWitnessService.addToMap(sw1);
        signedWitnessService.addToMap(sw2);
        signedWitnessService.addToMap(sw3);

        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }

    @Test
    public void testIsValidSelfSignatureOk() throws Exception {
        KeyPair peer1KeyPair = Sig.generateKeyPair();
        signer2PubKey = Sig.getPublicKeyBytes(peer1KeyPair.getPublic());

        signature2 = Sig.sign(peer1KeyPair.getPrivate(), account2DataHash);
        signature3 = Sig.sign(peer1KeyPair.getPrivate(), account3DataHash);

        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, signer2PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, signer2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer2PubKey, signer2PubKey, date3, tradeAmount3);

        signedWitnessService.addToMap(sw1);
        signedWitnessService.addToMap(sw2);
        signedWitnessService.addToMap(sw3);

        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }

    @Test
    public void testIsValidSimpleLoopSignatureProblem() throws Exception {
        // A reasonable case where user1 is signed by user2 and later switches account and the new
        // account gets signed by user2. This is not allowed.
        KeyPair peer1KeyPair = Sig.generateKeyPair();
        KeyPair peer2KeyPair = Sig.generateKeyPair();
        byte[] user1PubKey = Sig.getPublicKeyBytes(peer1KeyPair.getPublic());
        byte[] user2PubKey = Sig.getPublicKeyBytes(peer2KeyPair.getPublic());

        signature2 = Sig.sign(peer1KeyPair.getPrivate(), account2DataHash);
        signature3 = Sig.sign(peer2KeyPair.getPrivate(), account3DataHash);

        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, user1PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, user1PubKey, user2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, user2PubKey, user1PubKey, date3, tradeAmount3);

        signedWitnessService.addToMap(sw1);
        signedWitnessService.addToMap(sw2);
        signedWitnessService.addToMap(sw3);

        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }

    @Test
    public void testIsValidAccountAgeWitnessDateTooSoonProblem() {
        date3 = getTodayMinusNDays(SIGN_AGE_2 - 1);

        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);

        signedWitnessService.addToMap(sw1);
        signedWitnessService.addToMap(sw2);
        signedWitnessService.addToMap(sw3);

        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }

    @Test
    public void testIsValidAccountAgeWitnessDateTooLateProblem() {
        date3 = getTodayMinusNDays(3);

        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);

        signedWitnessService.addToMap(sw1);
        signedWitnessService.addToMap(sw2);
        signedWitnessService.addToMap(sw3);

        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }


    @Test
    public void testIsValidAccountAgeWitnessEndlessLoop() throws Exception {
        byte[] account1DataHash = org.bitcoinj.core.Utils.sha256hash160(new byte[]{1});
        byte[] account2DataHash = org.bitcoinj.core.Utils.sha256hash160(new byte[]{2});
        byte[] account3DataHash = org.bitcoinj.core.Utils.sha256hash160(new byte[]{3});
        long account1CreationTime = getTodayMinusNDays(SIGN_AGE_1 + 1);
        long account2CreationTime = getTodayMinusNDays(SIGN_AGE_2 + 1);
        long account3CreationTime = getTodayMinusNDays(SIGN_AGE_3 + 1);
        AccountAgeWitness aew1 = new AccountAgeWitness(account1DataHash, account1CreationTime);
        AccountAgeWitness aew2 = new AccountAgeWitness(account2DataHash, account2CreationTime);
        AccountAgeWitness aew3 = new AccountAgeWitness(account3DataHash, account3CreationTime);

        KeyPair peer1KeyPair = Sig.generateKeyPair();
        KeyPair peer2KeyPair = Sig.generateKeyPair();
        KeyPair peer3KeyPair = Sig.generateKeyPair();

        byte[] signature1 = Sig.sign(peer3KeyPair.getPrivate(), account1DataHash);
        byte[] signature2 = Sig.sign(peer1KeyPair.getPrivate(), account2DataHash);
        byte[] signature3 = Sig.sign(peer2KeyPair.getPrivate(), account3DataHash);

        byte[] signer1PubKey = Sig.getPublicKeyBytes(peer3KeyPair.getPublic());
        byte[] signer2PubKey = Sig.getPublicKeyBytes(peer1KeyPair.getPublic());
        byte[] signer3PubKey = Sig.getPublicKeyBytes(peer2KeyPair.getPublic());
        byte[] witnessOwner1PubKey = Sig.getPublicKeyBytes(peer1KeyPair.getPublic());
        byte[] witnessOwner2PubKey = Sig.getPublicKeyBytes(peer2KeyPair.getPublic());
        byte[] witnessOwner3PubKey = Sig.getPublicKeyBytes(peer3KeyPair.getPublic());
        long date1 = getTodayMinusNDays(SIGN_AGE_1);
        long date2 = getTodayMinusNDays(SIGN_AGE_2);
        long date3 = getTodayMinusNDays(SIGN_AGE_3);

        long tradeAmount1 = 1000;
        long tradeAmount2 = 1001;
        long tradeAmount3 = 1001;

        SignedWitness sw1 = new SignedWitness(TRADE, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);

        signedWitnessService.addToMap(sw1);
        signedWitnessService.addToMap(sw2);
        signedWitnessService.addToMap(sw3);

        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }


    @Test
    public void testIsValidAccountAgeWitnessLongLoop() throws Exception {
        AccountAgeWitness aew = null;
        KeyPair signerKeyPair;
        KeyPair signedKeyPair = Sig.generateKeyPair();
        int iterations = 1002;
        for (int i = 0; i < iterations; i++) {
            byte[] accountDataHash = org.bitcoinj.core.Utils.sha256hash160(String.valueOf(i).getBytes(Charsets.UTF_8));
            long accountCreationTime = getTodayMinusNDays((iterations - i) * (SignedWitnessService.SIGNER_AGE_DAYS + 1));
            aew = new AccountAgeWitness(accountDataHash, accountCreationTime);
            String accountDataHashAsHexString = Utilities.encodeToHex(accountDataHash);
            byte[] signature;
            byte[] signerPubKey;
            if (i == 0) {
                // use arbitrator key
                ECKey arbitratorKey = new ECKey();
                signedKeyPair = Sig.generateKeyPair();
                String signature1String = arbitratorKey.signMessage(accountDataHashAsHexString);
                signature = signature1String.getBytes(Charsets.UTF_8);
                signerPubKey = arbitratorKey.getPubKey();
            } else {
                signerKeyPair = signedKeyPair;
                signedKeyPair = Sig.generateKeyPair();
                signature = Sig.sign(signerKeyPair.getPrivate(), accountDataHash);
                signerPubKey = Sig.getPublicKeyBytes(signerKeyPair.getPublic());
            }
            byte[] witnessOwnerPubKey = Sig.getPublicKeyBytes(signedKeyPair.getPublic());
            long date = getTodayMinusNDays((iterations - i) * (SignedWitnessService.SIGNER_AGE_DAYS + 1));
            SignedWitness sw = new SignedWitness(i == 0 ? ARBITRATOR : TRADE, accountDataHash, signature, signerPubKey, witnessOwnerPubKey, date, tradeAmount1);
            signedWitnessService.addToMap(sw);
        }
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew));
    }


    private long getTodayMinusNDays(long days) {
        return Instant.ofEpochMilli(new Date().getTime()).minus(days, ChronoUnit.DAYS).toEpochMilli();
    }

    @Test
    public void testSignAccountAgeWitness_withTooLowTradeAmount() throws CryptoException {
        long accountCreationTime = getTodayMinusNDays(SIGN_AGE_1 + 1);

        KeyPair peerKeyPair = Sig.generateKeyPair();
        KeyPair signerKeyPair = Sig.generateKeyPair();

        when(keyRing.getSignatureKeyPair()).thenReturn(signerKeyPair);

        AccountAgeWitness accountAgeWitness = new AccountAgeWitness(account1DataHash, accountCreationTime);
        signedWitnessService.signAndPublishAccountAgeWitness(BigInteger.ZERO, accountAgeWitness, peerKeyPair.getPublic());

        verify(p2pService, never()).addPersistableNetworkPayload(any(PersistableNetworkPayload.class), anyBoolean());
    }

    @Test
    public void testSignAccountAgeWitness_withSufficientTradeAmount() throws CryptoException {
        long accountCreationTime = getTodayMinusNDays(SIGN_AGE_1 + 1);

        KeyPair peerKeyPair = Sig.generateKeyPair();
        KeyPair signerKeyPair = Sig.generateKeyPair();

        when(keyRing.getSignatureKeyPair()).thenReturn(signerKeyPair);


        AccountAgeWitness accountAgeWitness = new AccountAgeWitness(account1DataHash, accountCreationTime);
        signedWitnessService.signAndPublishAccountAgeWitness(SignedWitnessService.MINIMUM_TRADE_AMOUNT_FOR_SIGNING, accountAgeWitness, peerKeyPair.getPublic());

        verify(p2pService, times(1)).addPersistableNetworkPayload(any(PersistableNetworkPayload.class), anyBoolean());
    }

    /* Signed witness tree
     Each edge in the graph represents one signature

     Arbitrator
      |
     sw1
      |
     sw2
      |
     sw3
    */
    @Test
    public void testBanFilterSingleTree() {
        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);

        signedWitnessService.addToMap(sw1);
        signedWitnessService.addToMap(sw2);
        signedWitnessService.addToMap(sw3);

        // Second account is banned, first account is still a signer but the other two are no longer signers
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner2PubKey))).thenReturn(true);
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));

        // First account is banned, no accounts in the tree below it are signers
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner1PubKey))).thenReturn(true);
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner2PubKey))).thenReturn(false);
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }

    @Test
    public void testBanFilterIgnoresWitnessWhichDoesNotVerify() {
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner2PubKey))).thenReturn(true);

        // a record which does not verify and names a banned owner does not ban the account
        signedWitnessService.addToMap(new SignedWitness(TRADE, account2DataHash, new byte[]{1, 2, 3}, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2));
        assertFalse(signedWitnessService.isFilteredWitness(aew2));

        // a record which verifies does
        signedWitnessService.addToMap(new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2));
        assertTrue(signedWitnessService.isFilteredWitness(aew2));
    }

    /* Signed witness trees
     Each edge in the graph represents one signature

     Arbitrator
      |    |
     sw1  sw2
           |
          sw3
    */
    @Test
    public void testBanFilterTwoTrees() {
        // Signer 2 is signed by arbitrator
        signer2PubKey = arbitrator1Key.getPubKey();
        signature2 = arbitrator1Key.signMessage(Utilities.encodeToHex(account2DataHash)).getBytes(Charsets.UTF_8);

        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(ARBITRATOR, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);

        signedWitnessService.addToMap(sw1);
        signedWitnessService.addToMap(sw2);
        signedWitnessService.addToMap(sw3);

        // Only second account is banned, first account is still a signer but the other two are no longer signers
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner2PubKey))).thenReturn(true);
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));

        // Only first account is banned, account2 and account3 are still signers
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner1PubKey))).thenReturn(true);
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner2PubKey))).thenReturn(false);
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }

    /* Signed witness tree
     Each edge in the graph represents one signature

     Arbitrator
      |    |
     sw1  sw2
      \   /
       sw3
    */
    @Test
    public void testBanFilterJoinedTrees() throws Exception {
        // Signer 2 is signed by arbitrator
        signer2PubKey = arbitrator1Key.getPubKey();
        signature2 = arbitrator1Key.signMessage(Utilities.encodeToHex(account2DataHash)).getBytes(Charsets.UTF_8);

        // Peer1 owns both account1 and account2
//        witnessOwner2PubKey = witnessOwner1PubKey;
//        peer2KeyPair = peer1KeyPair;
//        signature3 = Sig.sign(peer2KeyPair.getPrivate(), account3DataHash);

        // sw1 also signs sw3 (not supported yet but a possible addition for a more robust system)
        var signature3p = Sig.sign(peer1KeyPair.getPrivate(), account3DataHash);
        var signer3pPubKey = witnessOwner1PubKey;
        var date3p = date3;
        var tradeAmount3p = tradeAmount3;

        SignedWitness sw1 = new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey, witnessOwner1PubKey, date1, tradeAmount1);
        SignedWitness sw2 = new SignedWitness(ARBITRATOR, account2DataHash, signature2, signer2PubKey, witnessOwner2PubKey, date2, tradeAmount2);
        SignedWitness sw3 = new SignedWitness(TRADE, account3DataHash, signature3, signer3PubKey, witnessOwner3PubKey, date3, tradeAmount3);
        SignedWitness sw3p = new SignedWitness(TRADE, account3DataHash, signature3p, signer3pPubKey, witnessOwner3PubKey, date3p, tradeAmount3p);

        signedWitnessService.addToMap(sw1);
        signedWitnessService.addToMap(sw2);
        signedWitnessService.addToMap(sw3);
        signedWitnessService.addToMap(sw3p);

        // First account is banned, the other two are still signers
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner1PubKey))).thenReturn(true);
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew3));

        // Second account is banned, the other two are still signers
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner1PubKey))).thenReturn(false);
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner2PubKey))).thenReturn(true);
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertTrue(signedWitnessService.isSignerAccountAgeWitness(aew3));

        // First and second account is banned, the third is no longer a signer
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner1PubKey))).thenReturn(true);
        when(filterManager.isWitnessSignerPubKeyBanned(Utilities.bytesAsHexString(witnessOwner2PubKey))).thenReturn(true);
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew1));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew2));
        assertFalse(signedWitnessService.isSignerAccountAgeWitness(aew3));
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // publishOwnSignedWitness: the SignedWitness we received from the trading peer
    ///////////////////////////////////////////////////////////////////////////////////////////

    // We are the buyer (peer3) and the seller (peer1) signed our account2. The seller is signed by an
    // arbitrator, so the seller is a valid signer.
    private final long now = new Date().getTime();
    private final long tradeStartDate = now - TimeUnit.DAYS.toMillis(2);
    private final BigInteger tradeAmount = SignedWitnessService.MINIMUM_TRADE_AMOUNT_FOR_SIGNING;

    private void setupTrade() {
        signedWitnessService.addToMap(new SignedWitness(ARBITRATOR, account1DataHash, signature1, signer1PubKey,
                witnessOwner1PubKey, date1, tradeAmount1));
    }

    // The witness as the seller creates it in signAndPublishAccountAgeWitness, with a chosen date.
    private SignedWitness peersSignedWitness(long date) {
        return new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey, witnessOwner3PubKey,
                date, tradeAmount.longValueExact());
    }

    private boolean publish(SignedWitness signedWitness) {
        return signedWitnessService.publishOwnSignedWitness(signedWitness, tradeAmount, aew2,
                signer2PubKey, witnessOwner3PubKey, tradeStartDate);
    }

    @Test
    public void publishAcceptsTheWitnessThePeerWasSupposedToCreate() {
        setupTrade();
        SignedWitness signedWitness = peersSignedWitness(now - 1000);

        assertTrue(publish(signedWitness));
        assertTrue(signedWitnessService.getSignedWitnessMapValues().contains(signedWitness));
        verify(p2pService, times(1)).addPersistableNetworkPayload(any(PersistableNetworkPayload.class), anyBoolean());
    }

    @Test
    public void publishAcceptsAWitnessFromAMessageDeliveredLate() {
        setupTrade();
        // A message delivered over the mailbox can arrive much later than the seller signed. The date is then
        // far outside the one day tolerance of the P2P layer, but it is inside the duration of the trade.
        SignedWitness signedWitness = peersSignedWitness(tradeStartDate + TimeUnit.HOURS.toMillis(1));

        assertTrue(publish(signedWitness));
        assertTrue(signedWitnessService.getSignedWitnessMapValues().contains(signedWitness));
    }

    @Test
    public void publishRejectsAWitnessDatedBeforeTheTrade() {
        setupTrade();

        assertFalse(publish(peersSignedWitness(tradeStartDate - TimeUnit.DAYS.toMillis(2))));
        assertFalse(publish(peersSignedWitness(Long.MIN_VALUE)));
        assertNothingWasPublished();
    }

    @Test
    public void publishRejectsAForwardDatedWitness() {
        setupTrade();

        assertFalse(publish(peersSignedWitness(now + TimeUnit.DAYS.toMillis(2))));
        assertFalse(publish(peersSignedWitness(Long.MAX_VALUE)));
        assertNothingWasPublished();
    }

    @Test
    public void publishRejectsAWitnessWhichDoesNotMatchTheTrade() {
        setupTrade();
        long date = now - 1000;
        long amount = tradeAmount.longValueExact();

        // Not created in a trade
        assertFalse(publish(new SignedWitness(ARBITRATOR, account2DataHash, signature2, signer2PubKey,
                witnessOwner3PubKey, date, amount)));
        // For another account than the one we used in that trade
        assertFalse(publish(new SignedWitness(TRADE, account3DataHash, signature3, signer2PubKey,
                witnessOwner3PubKey, date, amount)));
        // Signed by another key than the key of our trading peer
        assertFalse(publish(new SignedWitness(TRADE, account2DataHash, signature2, signer3PubKey,
                witnessOwner3PubKey, date, amount)));
        // Owned by another key than our own key
        assertFalse(publish(new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey,
                witnessOwner2PubKey, date, amount)));
        // With another trade amount than the one of that trade
        assertFalse(publish(new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey,
                witnessOwner3PubKey, date, amount + 1)));
        assertNothingWasPublished();
    }

    @Test
    public void publishRejectsAWitnessWithAnInvalidSignature() throws Exception {
        setupTrade();
        byte[] invalidSignature = Sig.sign(peer1KeyPair.getPrivate(), "wrong-message".getBytes(Charsets.UTF_8));

        assertFalse(publish(new SignedWitness(TRADE, account2DataHash, invalidSignature, signer2PubKey,
                witnessOwner3PubKey, now - 1000, tradeAmount.longValueExact())));
        assertNothingWasPublished();
    }

    @Test
    public void publishRejectsAWitnessWhosePeerIsNotAValidSigner() {
        // We do not call setupTrade, so the seller has no arbitrator signed witness and is not a valid signer.
        assertFalse(publish(peersSignedWitness(now - 1000)));
        assertNothingWasPublished();
    }

    @Test
    public void publishRejectsAWitnessFromATradeWithATooLowAmount() {
        setupTrade();
        BigInteger tooLowAmount = SignedWitnessService.MINIMUM_TRADE_AMOUNT_FOR_SIGNING.subtract(BigInteger.ONE);
        SignedWitness signedWitness = new SignedWitness(TRADE, account2DataHash, signature2, signer2PubKey,
                witnessOwner3PubKey, now - 1000, tooLowAmount.longValueExact());

        assertFalse(signedWitnessService.publishOwnSignedWitness(signedWitness, tooLowAmount, aew2,
                signer2PubKey, witnessOwner3PubKey, tradeStartDate));
        assertNothingWasPublished();
    }

    @Test
    public void accountSignatureIsFoundWhileWitnessesAreAdded() throws Exception {
        setupTrade();
        AtomicBoolean done = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try {
                while (!done.get()) assertTrue(signedWitnessService.hasValidAccountSignature(witnessOwner1PubKey, null, age -> true));
            } catch (Throwable t) {
                failure.set(t);
            }
        });
        reader.start();

        // witnesses without a 20 byte hash are indexed and skipped, for the same owner and for owners that grow the index
        try {
            for (int i = 1; i <= 100_000; i++) {
                byte[] owner = i % 100 == 0 ? witnessOwner1PubKey : ByteBuffer.allocate(4).putInt(i).array();
                signedWitnessService.addToMap(new SignedWitness(TRADE, ByteBuffer.allocate(21).putInt(i).array(), signature2,
                        signer2PubKey, owner, date2, tradeAmount2));
            }
        } finally {
            done.set(true);
        }
        reader.join();
        assertNull(failure.get());
    }

    private void assertNothingWasPublished() {
        verify(p2pService, never()).addPersistableNetworkPayload(any(PersistableNetworkPayload.class), anyBoolean());
    }
}

