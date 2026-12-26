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

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Charsets;
import com.google.inject.Inject;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.common.crypto.CryptoException;
import haveno.common.crypto.Hash;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.Sig;
import haveno.common.util.DateUtil;
import haveno.common.util.Utilities;
import haveno.core.account.witness.AccountAgeWitness;
import haveno.core.account.witness.AccountAgeWitnessService;
import haveno.core.filter.FilterManager;
import haveno.core.support.dispute.arbitration.arbitrator.ArbitratorManager;
import haveno.core.user.User;
import haveno.core.xmr.wallet.Restrictions;
import haveno.network.p2p.BootstrapListener;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.storage.P2PDataStorage;
import haveno.network.p2p.storage.persistence.AppendOnlyDataStoreService;
import java.io.IOException;
import java.math.BigInteger;
import java.security.PublicKey;
import java.security.SignatureException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongPredicate;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Utils;
import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.ASN1Sequence;
import org.bouncycastle.util.encoders.Base64;

@Slf4j
public class SignedWitnessService {
    public static final long SIGNER_AGE_DAYS = 30;
    private static final long SIGNER_AGE = SIGNER_AGE_DAYS * ChronoUnit.DAYS.getDuration().toMillis();
    public static final BigInteger MINIMUM_TRADE_AMOUNT_FOR_SIGNING = Restrictions.getMinTradeAmount();
    // Tolerance for clock differences between peers when checking the date of a received SignedWitness.
    public static final long SIGN_DATE_TOLERANCE = ChronoUnit.DAYS.getDuration().toMillis();

    // Max SignedWitnesses accepted as a received signer chain. A valid chain holds one witness per level
    // and can only grow one level per SIGNER_AGE, so this is headroom against abuse, not a real limit.
    public static final int MAX_SIGNER_CHAIN_SIZE = 100;

    // How often we check for witnesses with a missing signer chain, and the max intervals between
    // re-requests while the same gaps persist, as the data may be permanently unavailable (#2182).
    private static final long GAP_HEALING_INTERVAL_MINUTES = 60;
    private static final int GAP_HEALING_MAX_BACKOFF_INTERVALS = 24;
    private Timer gapHealingTimer;
    private Set<P2PDataStorage.ByteArray> gapHealingLastGapKeys;
    private int gapHealingBackoffIntervals = 1;
    private int gapHealingIntervalsWaited = 0;

    private final KeyRing keyRing;
    private final P2PService p2PService;
    private final ArbitratorManager arbitratorManager;
    private final SignedWitnessStorageService signedWitnessStorageService;
    private final User user;
    private final FilterManager filterManager;
    private final Clock clock;

    // the maps and their sets are concurrent since trade and offer threads read them while witnesses are added
    private final Map<P2PDataStorage.ByteArray, SignedWitness> signedWitnessMap = new ConcurrentHashMap<>();

    // This map keeps all SignedWitnesses with the same AccountAgeWitnessHash in a Set.
    // This avoids iterations over the signedWitnessMap for getting the set of such SignedWitnesses.
    private final Map<P2PDataStorage.ByteArray, Set<SignedWitness>> signedWitnessSetByAccountAgeWitnessHash = new ConcurrentHashMap<>();

    // Iterating over all SignedWitnesses and do a byte array comparison is a bit expensive and
    // it is called at filtering the offer book many times, so we use a lookup map for fast
    // access to the set of SignedWitness which match the ownerPubKey.
    private final Map<P2PDataStorage.ByteArray, Set<SignedWitness>> signedWitnessSetByOwnerPubKey = new ConcurrentHashMap<>();

    // The signature verification calls are rather expensive and called at filtering the offer book many times,
    // so we cache the results using the hash as key. The hash is created from the accountAgeWitnessHash and the
    // signature.
    private final Map<P2PDataStorage.ByteArray, Boolean> verifySignatureWithDSAKeyResultCache = new ConcurrentHashMap<>();
    private final Map<P2PDataStorage.ByteArray, Boolean> verifySignatureWithECKeyResultCache = new ConcurrentHashMap<>();


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Constructor
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Inject
    public SignedWitnessService(KeyRing keyRing,
                                P2PService p2PService,
                                ArbitratorManager arbitratorManager,
                                SignedWitnessStorageService signedWitnessStorageService,
                                AppendOnlyDataStoreService appendOnlyDataStoreService,
                                User user,
                                FilterManager filterManager,
                                Clock clock) {
        this.keyRing = keyRing;
        this.p2PService = p2PService;
        this.arbitratorManager = arbitratorManager;
        this.signedWitnessStorageService = signedWitnessStorageService;
        this.user = user;
        this.filterManager = filterManager;
        this.clock = clock;

        // We need to add that early (before onAllServicesInitialized) as it will be used at startup.
        appendOnlyDataStoreService.addService(signedWitnessStorageService);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Lifecycle
    ///////////////////////////////////////////////////////////////////////////////////////////

    public void onAllServicesInitialized() {
        p2PService.getP2PDataStorage().addAppendOnlyDataStoreListener(payload -> {
            if (payload instanceof SignedWitness)
                addToMap((SignedWitness) payload);
        });

        // At startup the P2PDataStorage initializes earlier, otherwise we get the listener called.
        signedWitnessStorageService.getMap().values().forEach(e -> {
            if (e instanceof SignedWitness)
                addToMap((SignedWitness) e);
        });

        if (p2PService.isBootstrapped()) {
            onBootstrapComplete();
        } else {
            p2PService.addP2PServiceListener(new BootstrapListener() {
                @Override
                public void onDataReceived() {
                    onBootstrapComplete();
                }
            });
        }
        // TODO: Enable cleaning of signed witness list when necessary
        // cleanSignedWitnesses();
    }

    private void onBootstrapComplete() {
        if (user.getRegisteredArbitrator() != null) {
            UserThread.runAfter(this::doRepublishAllSignedWitnesses, 60);
        }
        startGapHealing();
    }

    // Periodically re-requests P2P data while our own account's signer chain is missing ancestors locally, so such
    // gaps heal without a restart and our account is not wrongly treated as unsigned (#2182). Scoped to our own
    // account, as peers deliver their signer chain in-band with the trade, so every client need not poll the seeds.
    private void startGapHealing() {
        if (gapHealingTimer != null) return;
        gapHealingTimer = UserThread.runPeriodically(() -> {
            Set<SignedWitness> gaps = getOwnSignerChainGaps();
            if (gaps.isEmpty()) return;
            Set<P2PDataStorage.ByteArray> gapKeys = gaps.stream()
                    .map(SignedWitness::getHashAsByteArray)
                    .collect(Collectors.toSet());
            if (gapKeys.equals(gapHealingLastGapKeys)) {
                // back off while the same gaps persist, as the data may be permanently unavailable
                if (++gapHealingIntervalsWaited < gapHealingBackoffIntervals) return;
                gapHealingBackoffIntervals = Math.min(gapHealingBackoffIntervals * 2, GAP_HEALING_MAX_BACKOFF_INTERVALS);
            } else {
                gapHealingBackoffIntervals = 1;
            }
            gapHealingIntervalsWaited = 0;
            gapHealingLastGapKeys = gapKeys;
            log.info("Our account's signer chain is missing ancestors, requesting P2P data to heal gaps");
            p2PService.requestData();
        }, GAP_HEALING_INTERVAL_MINUTES, TimeUnit.MINUTES);
    }

    // Collects the broken links in our own account's signer chain: witnesses we hold whose signer's witness is
    // missing locally, the gaps a re-request could heal. Empty if our chain reaches an arbitrator or is unsigned.
    private Set<SignedWitness> getOwnSignerChainGaps() {
        byte[] ownPubKey = keyRing.getPubKeyRing().getSignaturePubKeyBytes();
        Set<SignedWitness> ownWitnesses = getSignedWitnessSetByOwnerPubKey(ownPubKey);
        if (ownWitnesses.isEmpty()) return new HashSet<>(); // nobody signed us: nothing to heal

        // if any of our witnesses already chains to an arbitrator our account is signed, so nothing to heal
        long time = new Date().getTime() + SIGNER_AGE;
        if (ownWitnesses.stream().anyMatch(isValidSignerWitness(time, null))) {
            return new HashSet<>();
        }

        Set<SignedWitness> gaps = new HashSet<>();
        collectSignerChainGaps(ownPubKey, new HashSet<>(), gaps);
        return gaps;
    }

    // visits each owner once to bound work as in collectValidSignerPath, since peers can store branching witness graphs
    private void collectSignerChainGaps(byte[] ownerPubKey,
                                        Set<P2PDataStorage.ByteArray> visitedOwners,
                                        Set<SignedWitness> gaps) {
        if (visitedOwners.size() >= 2000 || !visitedOwners.add(new P2PDataStorage.ByteArray(ownerPubKey))) return;
        for (SignedWitness signedWitness : getSignedWitnessSetByOwnerPubKey(ownerPubKey)) {
            if (signedWitness.isSignedByArbitrator() || !verifySignature(signedWitness)) continue; // not a link in our chain
            if (getSignedWitnessSetByOwnerPubKey(signedWitness.getSignerPubKey()).isEmpty()) {
                gaps.add(signedWitness); // we hold this witness but not its signer's
            } else {
                collectSignerChainGaps(signedWitness.getSignerPubKey(), visitedOwners, gaps);
            }
        }
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // API
    ///////////////////////////////////////////////////////////////////////////////////////////

    public Collection<SignedWitness> getSignedWitnessMapValues() {
        return signedWitnessMap.values();
    }

    /**
     * List of dates as long when accountAgeWitness was signed
     *
     * Only witnesses that chain to an arbitrator are listed, so an unchained signer cannot set the sign age
     */
    public List<Long> getVerifiedWitnessDateList(AccountAgeWitness accountAgeWitness) {
        long time = new Date().getTime() + SIGNER_AGE;
        return getSignedWitnessSet(accountAgeWitness).stream()
                .filter(isValidSignerWitness(time, null))
                .map(SignedWitness::getDate)
                .sorted()
                .collect(Collectors.toList());
    }

    /**
     * List of dates as long when accountAgeWitness was signed
     * Not verifying that signatures are correct
     */
    public List<Long> getWitnessDateList(AccountAgeWitness accountAgeWitness) {
        // We do not validate as it would not make sense to cheat one self...
        return getSignedWitnessSet(accountAgeWitness).stream()
                .map(SignedWitness::getDate)
                .sorted()
                .collect(Collectors.toList());
    }

    public boolean isSignedByArbitrator(AccountAgeWitness accountAgeWitness) {
        // require a verified arbitrator signature, not just the self-declared verificationMethod flag
        return getSignedWitnessSet(accountAgeWitness).stream()
                .filter(SignedWitness::isSignedByArbitrator)
                .anyMatch(this::verifySignature);
    }

    public boolean isFilteredWitness(AccountAgeWitness accountAgeWitness) {
        return getSignedWitnessSet(accountAgeWitness).stream()
                .filter(this::verifySignature)
                .map(SignedWitness::getWitnessOwnerPubKey)
                .anyMatch(ownerPubKey -> filterManager.isWitnessSignerPubKeyBanned(Utils.HEX.encode(ownerPubKey)));
    }

    private byte[] ownerPubKey(AccountAgeWitness accountAgeWitness) {
        return getSignedWitnessSet(accountAgeWitness).stream()
                .map(SignedWitness::getWitnessOwnerPubKey)
                .findFirst()
                .orElse(null);
    }

    public String ownerPubKeyAsString(AccountAgeWitness accountAgeWitness) {
        return getSignedWitnessSet(accountAgeWitness).stream()
                .map(signedWitness -> Utils.HEX.encode(signedWitness.getWitnessOwnerPubKey()))
                .findFirst()
                .orElse("");
    }

    // We go one level up by using the signer Key to lookup for SignedWitness objects which contain the signerKey as
    // witnessOwnerPubKey
    public Set<SignedWitness> getSignedWitnessSetByOwnerPubKey(byte[] ownerPubKey) {
        return new HashSet<>(signedWitnessSetByOwnerPubKey.getOrDefault(new P2PDataStorage.ByteArray(ownerPubKey), Set.of()));
    }

    // Collects the witnesses along the first valid signer path from ownerPubKey up to an arbitrator root, to
    // deliver in-band to a peer we signed so it can validate even if its store lacks our ancestors (#2182).
    // The path holds one witness per level, so its size is bounded by the chain depth.
    public Set<SignedWitness> getSignerChain(byte[] ownerPubKey, long childSignedWitnessDateMillis) {
        List<SignedWitness> path = new ArrayList<>();
        Predicate<SignedWitness> isValidSignerWitness = isValidSignerWitness(childSignedWitnessDateMillis, path);
        for (SignedWitness signedWitness : getSignedWitnessSetByOwnerPubKey(ownerPubKey)) {
            if (isValidSignerWitness.test(signedWitness)) {
                Set<SignedWitness> chain = shortenSignerPath(path);
                return chain.size() <= MAX_SIGNER_CHAIN_SIZE ? chain : new HashSet<>();
            }
        }
        return new HashSet<>();
    }

    // The path is collected root first and may pass through a signer's newer witnesses, which the witness nearest the
    // root owned by that signer can replace, as dates only decrease towards the root.
    private static Set<SignedWitness> shortenSignerPath(List<SignedWitness> path) {
        Set<SignedWitness> chain = new HashSet<>();
        for (int i = path.size() - 1; i >= 0; ) {
            SignedWitness signedWitness = path.get(i);
            chain.add(signedWitness);
            if (signedWitness.isSignedByArbitrator()) break;
            int parent = i - 1;
            for (int j = 0; j < parent; j++) {
                if (Arrays.equals(path.get(j).getWitnessOwnerPubKey(), signedWitness.getSignerPubKey())) {
                    parent = j;
                    break;
                }
            }
            i = parent;
        }
        return chain;
    }

    // Stores a signer chain received in-band from a peer, keeping only witnesses on a valid signer path from the
    // signer's pub key up to an arbitrator root; each witness is self-verifiable, so this adds no trust, only heals gaps.
    public void addValidSignerChain(Collection<SignedWitness> signerChain, byte[] signerPubKey) {
        if (signerChain == null) return;
        if (signerChain.size() > MAX_SIGNER_CHAIN_SIZE) {
            log.warn("Ignoring oversized signer chain with {} witnesses", signerChain.size());
            return;
        }

        // index the received witnesses by owner pub key
        Map<P2PDataStorage.ByteArray, Set<SignedWitness>> byOwnerPubKey = new HashMap<>();
        for (SignedWitness signedWitness : signerChain) {
            byOwnerPubKey.computeIfAbsent(new P2PDataStorage.ByteArray(signedWitness.getWitnessOwnerPubKey()), k -> new HashSet<>()).add(signedWitness);
        }

        // collect the witnesses on a valid signer path from the signer's pub key up to an arbitrator root; a chain
        // which does not terminate at an arbitrator root proves nothing, so it is dropped rather than stored
        Set<SignedWitness> accepted = new HashSet<>();
        collectValidSignerPath(signerPubKey, byOwnerPubKey, new HashSet<>(), accepted);
        int numIgnored = new HashSet<>(signerChain).size() - accepted.size();
        if (numIgnored > 0) log.warn("Ignored {} received signer chain witnesses which are invalid or do not chain from the signer's pub key to an arbitrator root", numIgnored);

        // store the accepted witnesses; only broadcast in-tolerance witnesses, as peers reject older ones
        for (SignedWitness signedWitness : accepted) {
            if (signedWitnessMap.containsKey(signedWitness.getHashAsByteArray())) continue; // already have it
            // the date is not covered by the signature, so reject future dates a peer could have forged
            if (signedWitness.getDate() > clock.millis() + SIGN_DATE_TOLERANCE) {
                log.warn("Ignoring received signer chain witness with future date {}", signedWitness.getHashAsByteArray());
                continue;
            }
            log.info("Adding valid signer chain witness received in-band from trade peer {}", signedWitness.getHashAsByteArray());
            p2PService.addPersistableNetworkPayload(signedWitness, signedWitness.isDateInTolerance(clock), false);
            addToMap(signedWitness);
        }
    }

    // Collects received witnesses along the first valid signer path from ownerPubKey up to an arbitrator root,
    // visiting each owner once to bound work and prevent loops; returns true and fills accepted if a path exists.
    private boolean collectValidSignerPath(byte[] ownerPubKey,
                                           Map<P2PDataStorage.ByteArray, Set<SignedWitness>> byOwnerPubKey,
                                           Set<P2PDataStorage.ByteArray> visitedOwners,
                                           Set<SignedWitness> accepted) {
        P2PDataStorage.ByteArray ownerKey = new P2PDataStorage.ByteArray(ownerPubKey);
        if (visitedOwners.size() >= MAX_SIGNER_CHAIN_SIZE || !visitedOwners.add(ownerKey)) return false;
        for (SignedWitness signedWitness : byOwnerPubKey.getOrDefault(ownerKey, new HashSet<>())) {
            if (!verifySignature(signedWitness)) {
                log.warn("Ignoring received signer chain witness with invalid signature {}", signedWitness.getHashAsByteArray());
                continue;
            }
            if (signedWitness.isSignedByArbitrator() ||
                    collectValidSignerPath(signedWitness.getSignerPubKey(), byOwnerPubKey, visitedOwners, accepted)) {
                accepted.add(signedWitness);
                return true;
            }
        }
        return false;
    }

    // All fields of the peer-created signedWitness are peer controlled and bypass the P2P date tolerance check,
    // so accept it only if it matches the witness expected from validated trade data, verifies, and is dated within the trade duration.
    public boolean publishOwnSignedWitness(SignedWitness signedWitness,
                                           BigInteger tradeAmount,
                                           AccountAgeWitness myAccountAgeWitness,
                                           byte[] signerPubKey,
                                           byte[] witnessOwnerPubKey,
                                           long tradeStartDate) {
        SignedWitness expected = new SignedWitness(SignedWitness.VerificationMethod.TRADE,
                myAccountAgeWitness.getHash(),
                signedWitness.getSignature(),
                signerPubKey,
                witnessOwnerPubKey,
                signedWitness.getDate(),
                tradeAmount.longValueExact());
        if (!expected.equals(signedWitness)) {
            log.warn("Received signedWitness is not the one the peer was supposed to create for that trade. " +
                    "signedWitness={}", signedWitness);
            return false;
        }
        if (!isSufficientTradeAmountForSigning(tradeAmount)) {
            log.warn("Received signedWitness is from a trade with a too low trade amount. signedWitness={}",
                    signedWitness);
            return false;
        }
        if (!isSignDateInTradeRange(signedWitness.getDate(), tradeStartDate)) {
            log.warn("Received signedWitness has a date which is not inside the duration of the trade. " +
                    "signedWitness={}", signedWitness);
            return false;
        }
        if (!verifySignature(signedWitness)) {
            log.warn("Received signedWitness has an invalid signature. signedWitness={}", signedWitness);
            return false;
        }

        // Does the witness signer hold a witness that makes them a valid signer at the date of this signature?
        if (!verifySigner(signedWitness.getSignerPubKey(), signedWitness.getDate())) {
            log.warn("The signer of the received signedWitness is not a valid signer. signedWitness={}",
                    signedWitness);
            return false;
        }

        log.info("Publish own signedWitness {}", signedWitness);
        publishSignedWitness(signedWitness);
        return true;
    }

    // Compare bounds directly; a difference with a peer controlled extreme date could overflow.
    private boolean isSignDateInTradeRange(long date, long tradeStartDate) {
        return DateUtil.isWithinBounds(date, tradeStartDate - SIGN_DATE_TOLERANCE, clock.millis() + SIGN_DATE_TOLERANCE);
    }

    // Arbitrators sign with EC key
    public void signAndPublishAccountAgeWitness(BigInteger tradeAmount,
                                                AccountAgeWitness accountAgeWitness,
                                                ECKey key,
                                                PublicKey peersPubKey) {
        signAndPublishAccountAgeWitness(tradeAmount, accountAgeWitness, key, peersPubKey.getEncoded(), new Date().getTime());
    }

    // Arbitrators sign with EC key
    public String signAndPublishAccountAgeWitness(AccountAgeWitness accountAgeWitness,
                                                  ECKey key,
                                                  byte[] peersPubKey,
                                                  long time) {
        var witnessPubKey = peersPubKey == null ? ownerPubKey(accountAgeWitness) : peersPubKey;
        return signAndPublishAccountAgeWitness(MINIMUM_TRADE_AMOUNT_FOR_SIGNING, accountAgeWitness, key, witnessPubKey, time);
    }

    // Arbitrators sign with EC key
    public String signTraderPubKey(ECKey key,
                                   byte[] peersPubKey,
                                   long childSignTime) {
        var time = childSignTime - SIGNER_AGE - 1;
        var dummyAccountAgeWitness = new AccountAgeWitness(Hash.getRipemd160hash(peersPubKey), time);
        return signAndPublishAccountAgeWitness(MINIMUM_TRADE_AMOUNT_FOR_SIGNING, dummyAccountAgeWitness, key, peersPubKey, time);
    }

    // Arbitrators sign with EC key
    private String signAndPublishAccountAgeWitness(BigInteger tradeAmount,
                                                   AccountAgeWitness accountAgeWitness,
                                                   ECKey key,
                                                   byte[] peersPubKey,
                                                   long time) {
        if (isSignedAccountAgeWitness(accountAgeWitness)) {
            var err = "Arbitrator trying to sign already signed accountagewitness " + accountAgeWitness.toString();
            log.warn(err);
            return err;
        }
        if (peersPubKey == null) {
            var err = "Trying to sign accountAgeWitness " + accountAgeWitness.toString() + "\nwith owner pubkey=null";
            log.warn(err);
            return err;
        }

        String accountAgeWitnessHashAsHex = Utilities.encodeToHex(accountAgeWitness.getHash());
        String signatureBase64 = key.signMessage(accountAgeWitnessHashAsHex);
        SignedWitness signedWitness = new SignedWitness(SignedWitness.VerificationMethod.ARBITRATOR,
                accountAgeWitness.getHash(),
                signatureBase64.getBytes(Charsets.UTF_8),
                key.getPubKey(),
                peersPubKey,
                time,
                tradeAmount.longValueExact());
        publishSignedWitness(signedWitness);
        log.info("Arbitrator signed witness {}", signedWitness.toString());
        return "";
    }

    public void selfSignAndPublishAccountAgeWitness(AccountAgeWitness accountAgeWitness) throws CryptoException {
        log.info("Sign own accountAgeWitness {}", accountAgeWitness);
        signAndPublishAccountAgeWitness(MINIMUM_TRADE_AMOUNT_FOR_SIGNING, accountAgeWitness,
                keyRing.getSignatureKeyPair().getPublic());
    }

    // Any peer can sign with DSA key
    public Optional<SignedWitness> signAndPublishAccountAgeWitness(BigInteger tradeAmount,
                                                                   AccountAgeWitness accountAgeWitness,
                                                                   PublicKey peersPubKey) throws CryptoException {
        if (isSignedAccountAgeWitness(accountAgeWitness)) {
            log.warn("Trader trying to sign already signed accountagewitness {}", accountAgeWitness.toString());
            return Optional.empty();
        }

        if (!isSufficientTradeAmountForSigning(tradeAmount)) {
            log.warn("Trader tried to sign account with too little trade amount");
            return Optional.empty();
        }

        byte[] signature = Sig.sign(keyRing.getSignatureKeyPair().getPrivate(), accountAgeWitness.getHash());
        SignedWitness signedWitness = new SignedWitness(SignedWitness.VerificationMethod.TRADE,
                accountAgeWitness.getHash(),
                signature,
                keyRing.getSignatureKeyPair().getPublic().getEncoded(),
                peersPubKey.getEncoded(),
                new Date().getTime(),
                tradeAmount.longValueExact());
        publishSignedWitness(signedWitness);
        log.info("Trader signed witness {}", signedWitness.toString());
        return Optional.of(signedWitness);
    }

    public boolean verifySignature(SignedWitness signedWitness) {
        // the same keys sign other data, like an offer id or a 32 byte storage entry hash, which must not verify as a witness
        if (signedWitness.getAccountAgeWitnessHash().length != 20) return false;
        if (signedWitness.isSignedByArbitrator()) {
            return verifySignatureWithECKey(signedWitness);
        } else {
            return verifySignatureWithDSAKey(signedWitness);
        }
    }

    private boolean verifySignatureWithECKey(SignedWitness signedWitness) {
        P2PDataStorage.ByteArray hash = new P2PDataStorage.ByteArray(signedWitness.getHash());
        if (verifySignatureWithECKeyResultCache.containsKey(hash)) {
            return verifySignatureWithECKeyResultCache.get(hash);
        }
        try {
            String message = Utilities.encodeToHex(signedWitness.getAccountAgeWitnessHash());
            String signatureBase64 = new String(signedWitness.getSignature(), Charsets.UTF_8);
            ECKey key = ECKey.fromPublicOnly(signedWitness.getSignerPubKey());
            // canonical encoding limits replays, but legacy signatures still leave the owner and date unbound
            // full replay protection requires a coordinated signing-format migration
            // bouncycastle decodes in plain java, keeping peer input out of the JDK decoder intrinsic
            byte[] signature = Base64.decode(signedWitness.getSignature());
            if (signature.length != 65
                    || !Arrays.equals(Base64.encode(signature), signedWitness.getSignature())
                    || signature[0] < 27 || signature[0] > 34
                    || (((signature[0] - 27) & 4) != 0) != key.isCompressed()
                    || new BigInteger(1, Arrays.copyOfRange(signature, 33, 65)).compareTo(ECKey.HALF_CURVE_ORDER) > 0) {
                throw new SignatureException("Non-canonical arbitrator witness signature");
            }
            String pubKeyHex = Utilities.encodeToHex(key.getPubKey());
            if (arbitratorManager.isPublicKeyInList(pubKeyHex)) {
                key.verifyMessage(message, signatureBase64);
                verifySignatureWithECKeyResultCache.put(hash, true);
                return true;
            } else {
                log.warn("Provided EC key is not in list of valid arbitrators: " + pubKeyHex);
                verifySignatureWithECKeyResultCache.put(hash, false);
                return false;
            }
        } catch (SignatureException | RuntimeException e) {
            log.warn("verifySignature signedWitness failed. signedWitness={}", signedWitness);
            log.warn("Caused by ", e);
            verifySignatureWithECKeyResultCache.put(hash, false);
            return false;
        }
    }

    private boolean verifySignatureWithDSAKey(SignedWitness signedWitness) {
        P2PDataStorage.ByteArray hash = new P2PDataStorage.ByteArray(signedWitness.getHash());
        if (verifySignatureWithDSAKeyResultCache.containsKey(hash)) {
            return verifySignatureWithDSAKeyResultCache.get(hash);
        }
        try {
            PublicKey signaturePubKey = Sig.getPublicKeyFromBytes(signedWitness.getSignerPubKey());
            // a re-encoded signature changes the witness hash, so only the canonical DER encoding of positive r and s
            // may verify, since the lenient DSA decoder also accepts them without the sign byte or with padding
            byte[] signature = signedWitness.getSignature();
            ASN1Sequence sequence = ASN1Sequence.getInstance(ASN1Primitive.fromByteArray(signature));
            boolean isValid = sequence.size() == 2 && Arrays.equals(signature, sequence.getEncoded(ASN1Encoding.DER))
                    && ASN1Integer.getInstance(sequence.getObjectAt(0)).getValue().signum() > 0
                    && ASN1Integer.getInstance(sequence.getObjectAt(1)).getValue().signum() > 0
                    && Sig.verify(signaturePubKey, signedWitness.getAccountAgeWitnessHash(), signature);
            if (!isValid) log.warn("verifySignature signedWitness failed. signedWitness={}", signedWitness);
            verifySignatureWithDSAKeyResultCache.put(hash, isValid);
            return isValid;
        } catch (CryptoException | IOException | RuntimeException e) {
            log.warn("verifySignature signedWitness failed. signedWitness={}", signedWitness);
            log.warn("Caused by ", e);
            verifySignatureWithDSAKeyResultCache.put(hash, false);
            return false;
        }
    }

    public Set<SignedWitness> getSignedWitnessSet(AccountAgeWitness accountAgeWitness) {
        P2PDataStorage.ByteArray key = new P2PDataStorage.ByteArray(accountAgeWitness.getHash());
        return signedWitnessSetByAccountAgeWitnessHash.getOrDefault(key, new HashSet<>());
    }

    // SignedWitness objects signed by arbitrators
    public Set<SignedWitness> getArbitratorsSignedWitnessSet(AccountAgeWitness accountAgeWitness) {
        return getSignedWitnessSet(accountAgeWitness).stream()
                .filter(SignedWitness::isSignedByArbitrator)
                .collect(Collectors.toSet());
    }

    // SignedWitness objects signed by any other peer
    public Set<SignedWitness> getTrustedPeerSignedWitnessSet(AccountAgeWitness accountAgeWitness) {
        return getSignedWitnessSet(accountAgeWitness).stream()
                .filter(e -> !e.isSignedByArbitrator())
                .collect(Collectors.toSet());
    }

    public Set<SignedWitness> getRootSignedWitnessSet(boolean includeSignedByArbitrator) {
        return getSignedWitnessMapValues().stream()
                .filter(witness -> getSignedWitnessSetByOwnerPubKey(witness.getSignerPubKey()).isEmpty())
                .filter(witness -> includeSignedByArbitrator ||
                        witness.getVerificationMethod() != SignedWitness.VerificationMethod.ARBITRATOR)
                .collect(Collectors.toSet());
    }

    // Find first (in time) SignedWitness per missing signer
    public Set<SignedWitness> getUnsignedSignerPubKeys() {
        var oldestUnsignedSigners = new HashMap<P2PDataStorage.ByteArray, SignedWitness>();
        getRootSignedWitnessSet(false).forEach(signedWitness ->
                oldestUnsignedSigners.compute(new P2PDataStorage.ByteArray(signedWitness.getSignerPubKey()),
                        (key, oldValue) -> oldValue == null ? signedWitness :
                                oldValue.getDate() > signedWitness.getDate() ? signedWitness : oldValue));
        return new HashSet<>(oldestUnsignedSigners.values());
    }

    // Check the owner, age and signature on the same witness. signTraderPubKey creates a dummy
    // witness to repair a signer chain, which does not represent a payment account.
    public boolean hasValidAccountSignature(byte[] ownerPubKey, @Nullable byte[] witnessHash, LongPredicate acceptsSignAge) {
        long now = clock.millis();
        byte[] dummyHash = Hash.getRipemd160hash(ownerPubKey);
        return getSignedWitnessSetByOwnerPubKey(ownerPubKey).stream()
                .filter(witness -> witness.getAccountAgeWitnessHash().length == 20)
                .filter(witness -> witnessHash == null || Arrays.equals(witness.getAccountAgeWitnessHash(), witnessHash))
                .filter(witness -> !Arrays.equals(witness.getAccountAgeWitnessHash(), dummyHash))
                .filter(witness -> witness.isSignedByArbitrator() || acceptsSignAge.test(now - witness.getDate()))
                .anyMatch(isValidSignerWitness(now + SIGNER_AGE, null));
    }

    public boolean isSignedAccountAgeWitness(AccountAgeWitness accountAgeWitness) {
        return isSignerAccountAgeWitness(accountAgeWitness, new Date().getTime() + SIGNER_AGE);
    }

    // Like isSignedAccountAgeWitness, but only counts signatures naming ownerPubKey as the witness owner
    public boolean isSignedAccountAgeWitness(AccountAgeWitness accountAgeWitness, byte[] ownerPubKey) {
        return isSignerAccountAgeWitness(accountAgeWitness, ownerPubKey, new Date().getTime() + SIGNER_AGE);
    }

    public boolean isSignerAccountAgeWitness(AccountAgeWitness accountAgeWitness) {
        return isSignerAccountAgeWitness(accountAgeWitness, new Date().getTime());
    }

    // Like isSignerAccountAgeWitness, but only counts signatures naming ownerPubKey as the witness owner
    public boolean isSignerAccountAgeWitness(AccountAgeWitness accountAgeWitness, byte[] ownerPubKey) {
        return isSignerAccountAgeWitness(accountAgeWitness, ownerPubKey, new Date().getTime());
    }

    public boolean isSufficientTradeAmountForSigning(BigInteger tradeAmount) {
        return tradeAmount.compareTo(MINIMUM_TRADE_AMOUNT_FOR_SIGNING) >= 0;
    }

    // Check the signer was a valid signer at signing time by walking the witnesses owned by the signer;
    // looking up by witness owner would exclude the case that our first account gets signed.
    private boolean verifySigner(byte[] signerPubKey, long signedWitnessDate) {
        return getSignedWitnessSetByOwnerPubKey(signerPubKey).stream()
                .anyMatch(isValidSignerWitness(signedWitnessDate, null));
    }

    /**
     * Checks whether the accountAgeWitness has a valid signature from a peer/arbitrator and is allowed to sign
     * other accounts.
     *
     * @param accountAgeWitness accountAgeWitness
     * @param time              time of signing
     * @return true if accountAgeWitness is allowed to sign at time, false otherwise.
     */
    private boolean isSignerAccountAgeWitness(AccountAgeWitness accountAgeWitness, long time) {
        return getSignedWitnessSet(accountAgeWitness).stream().anyMatch(isValidSignerWitness(time, null));
    }

    private boolean isSignerAccountAgeWitness(AccountAgeWitness accountAgeWitness, byte[] ownerPubKey, long time) {
        return getSignedWitnessSet(accountAgeWitness).stream()
                .filter(signedWitness -> Arrays.equals(signedWitness.getWitnessOwnerPubKey(), ownerPubKey))
                .anyMatch(isValidSignerWitness(time, null));
    }

    /**
     * Helper to isValidAccountAgeWitness(accountAgeWitness), sharing failed walks between leaves declaring the same
     * owner. The declared owner is not signed, so leaves varying it still repeat walks until owners are bound.
     *
     * @param childSignedWitnessDateMillis the date the child SignedWitness was signed or current time if it is a leaf.
     * @param path                         if non-null, collects the witnesses along the first valid signer path
     * @return predicate which is true if a signedWitness is valid, false otherwise.
     */
    private Predicate<SignedWitness> isValidSignerWitness(long childSignedWitnessDateMillis, @Nullable List<SignedWitness> path) {
        Map<P2PDataStorage.ByteArray, Set<P2PDataStorage.ByteArray>> failedWitnessesByLeafOwner = new HashMap<>();
        return signedWitness -> {
            P2PDataStorage.ByteArray leafOwnerPubKey = new P2PDataStorage.ByteArray(signedWitness.getWitnessOwnerPubKey());
            return isValidSignerWitnessInternal(signedWitness, childSignedWitnessDateMillis, leafOwnerPubKey,
                    failedWitnessesByLeafOwner.computeIfAbsent(leafOwnerPubKey, key -> new HashSet<>()), path);
        };
    }

    // The leaf owner may not sign above the leaf, so a user cannot age a new account through a peer they signed.
    // Dates decrease by a signing period per level from after the release, so the walk is bounded and failures memoized.
    private boolean isValidSignerWitnessInternal(SignedWitness signedWitness,
                                                 long childSignedWitnessDateMillis,
                                                 P2PDataStorage.ByteArray leafOwnerPubKey,
                                                 Set<P2PDataStorage.ByteArray> failedWitnesses,
                                                 @Nullable List<SignedWitness> path) {
        // cheap rejections first, since a signer's witnesses are scanned for every child
        if (failedWitnesses.contains(signedWitness.getHashAsByteArray())) {
            return false;
        }
        if (!signedWitness.isSignedByArbitrator() && !verifyDate(signedWitness, childSignedWitnessDateMillis)) {
            return false;
        }
        if (filterManager.isWitnessSignerPubKeyBanned(Utils.HEX.encode(signedWitness.getWitnessOwnerPubKey()))) {
            return false;
        }
        if (!verifySignature(signedWitness)) {
            return false;
        }
        if (signedWitness.isSignedByArbitrator()) {
            // If signed by an arbitrator we don't have to check anything else.
            if (path != null) path.add(signedWitness);
            return true;
        }
        // Iterate over signedWitness signers
        for (SignedWitness signerSignedWitness : getSignedWitnessSetByOwnerPubKey(signedWitness.getSignerPubKey())) {
            if (leafOwnerPubKey.equals(new P2PDataStorage.ByteArray(signerSignedWitness.getSignerPubKey()))) continue;
            if (isValidSignerWitnessInternal(signerSignedWitness, signedWitness.getDate(), leafOwnerPubKey, failedWitnesses, path)) {
                if (path != null) path.add(signedWitness);
                return true;
            }
        }
        failedWitnesses.add(signedWitness.getHashAsByteArray());
        return false;
    }

    private boolean verifyDate(SignedWitness signedWitness, long childSignedWitnessDateMillis) {
        // only forged witnesses predate the release or postdate the clock tolerance, and rejecting them bounds the chain depth
        return DateUtil.isWithinBounds(signedWitness.getDate(), AccountAgeWitnessService.RELEASE.getTime(), clock.millis() + SIGN_DATE_TOLERANCE)
                && childSignedWitnessDateMillis >= Long.MIN_VALUE + SIGNER_AGE
                && signedWitness.getDate() <= childSignedWitnessDateMillis - SIGNER_AGE;
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Private
    ///////////////////////////////////////////////////////////////////////////////////////////

    @VisibleForTesting
    public void addToMap(SignedWitness signedWitness) {
        // peers can store witnesses with empty fields, which cannot be indexed and must not abort indexing the rest
        if (signedWitness.getAccountAgeWitnessHash().length == 0 || signedWitness.getSignerPubKey().length == 0
                || signedWitness.getWitnessOwnerPubKey().length == 0) {
            log.warn("Ignoring signed witness with empty fields. signedWitness={}", signedWitness);
            return;
        }
        if (signedWitnessMap.putIfAbsent(signedWitness.getHashAsByteArray(), signedWitness) != null) return;

        P2PDataStorage.ByteArray accountAgeWitnessHash = new P2PDataStorage.ByteArray(signedWitness.getAccountAgeWitnessHash());
        signedWitnessSetByAccountAgeWitnessHash.putIfAbsent(accountAgeWitnessHash, ConcurrentHashMap.newKeySet());
        signedWitnessSetByAccountAgeWitnessHash.get(accountAgeWitnessHash).add(signedWitness);

        P2PDataStorage.ByteArray ownerPubKey = new P2PDataStorage.ByteArray(signedWitness.getWitnessOwnerPubKey());
        signedWitnessSetByOwnerPubKey.putIfAbsent(ownerPubKey, ConcurrentHashMap.newKeySet());
        signedWitnessSetByOwnerPubKey.get(ownerPubKey).add(signedWitness);
    }

    private void publishSignedWitness(SignedWitness signedWitness) {
        if (!signedWitnessMap.containsKey(signedWitness.getHashAsByteArray())) {
            log.info("broadcast signed witness {}", signedWitness.toString());
            // We set reBroadcast to true to achieve better resilience.
            p2PService.addPersistableNetworkPayload(signedWitness, true);
            addToMap(signedWitness);
        }
    }

    private void doRepublishAllSignedWitnesses() {
        // only re-broadcast in-tolerance witnesses, as peers reject older ones (they sync via data request)
        Clock clock = Clock.systemDefaultZone();
        getSignedWitnessMapValues().stream()
                .filter(signedWitness -> signedWitness.isDateInTolerance(clock))
                .forEach(signedWitness -> p2PService.addPersistableNetworkPayload(signedWitness, true));
    }

    @VisibleForTesting
    public void removeSignedWitness(SignedWitness signedWitness) {
        signedWitnessMap.remove(signedWitness.getHashAsByteArray());

        P2PDataStorage.ByteArray accountAgeWitnessHash = new P2PDataStorage.ByteArray(signedWitness.getAccountAgeWitnessHash());
        if (signedWitnessSetByAccountAgeWitnessHash.containsKey(accountAgeWitnessHash)) {
            Set<SignedWitness> set = signedWitnessSetByAccountAgeWitnessHash.get(accountAgeWitnessHash);
            set.remove(signedWitness);
            if (set.isEmpty()) {
                signedWitnessSetByAccountAgeWitnessHash.remove(accountAgeWitnessHash);
            }
        }

        P2PDataStorage.ByteArray ownerPubKey = new P2PDataStorage.ByteArray(signedWitness.getWitnessOwnerPubKey());
        if (signedWitnessSetByOwnerPubKey.containsKey(ownerPubKey)) {
            Set<SignedWitness> set = signedWitnessSetByOwnerPubKey.get(ownerPubKey);
            set.remove(signedWitness);
            if (set.isEmpty()) {
                signedWitnessSetByOwnerPubKey.remove(ownerPubKey);
            }
        }
    }

    // Remove SignedWitnesses that are signed by TRADE that also have an ARBITRATOR signature
    // for the same ownerPubKey and AccountAgeWitnessHash
//    private void cleanSignedWitnesses() {
//        var orphans = getRootSignedWitnessSet(false);
//        var signedWitnessesCopy = new HashSet<>(signedWitnessMap.values());
//        signedWitnessesCopy.forEach(sw -> orphans.forEach(orphan -> {
//            if (sw.getVerificationMethod() == SignedWitness.VerificationMethod.ARBITRATOR &&
//                    Arrays.equals(sw.getWitnessOwnerPubKey(), orphan.getWitnessOwnerPubKey()) &&
//                    Arrays.equals(sw.getAccountAgeWitnessHash(), orphan.getAccountAgeWitnessHash())) {
//                signedWitnessMap.remove(orphan.getHashAsByteArray());
//                log.info("Remove duplicate SignedWitness: {}", orphan.toString());
//            }
//        }));
//    }
}
