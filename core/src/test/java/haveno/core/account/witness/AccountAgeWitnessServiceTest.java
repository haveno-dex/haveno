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

package haveno.core.account.witness;

import haveno.common.crypto.CryptoException;
import haveno.common.crypto.Encryption;
import haveno.common.crypto.Hash;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.KeyStorage;
import haveno.common.crypto.PubKeyRing;
import haveno.common.crypto.Sig;
import haveno.common.handlers.ErrorMessageHandler;
import haveno.common.handlers.ResultHandler;
import haveno.common.taskrunner.TaskRunner;
import haveno.common.util.Utilities;
import haveno.core.account.sign.SignedWitness;
import haveno.core.account.sign.SignedWitnessService;
import haveno.core.filter.FilterManager;
import haveno.core.locale.CountryUtil;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferDirection;
import haveno.core.offer.OfferRestrictions;
import haveno.core.offer.OfferPayload;
import haveno.core.payment.PaymentAccount;
import haveno.core.payment.ChargeBackRisk;
import haveno.core.payment.payload.PaymentAccountPayload;
import haveno.core.payment.payload.PaymentMethod;
import haveno.core.payment.payload.SepaAccountPayload;
import haveno.core.support.SupportType;
import haveno.core.support.dispute.Dispute;
import haveno.core.support.dispute.DisputeResult;
import haveno.core.support.dispute.arbitration.TraderDataItem;
import haveno.core.support.dispute.arbitration.arbitrator.ArbitratorManager;
import haveno.core.trade.Contract;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.SellerAsMakerTrade;
import haveno.core.trade.Trade;
import haveno.core.trade.TradeManager;
import haveno.core.trade.protocol.ProcessModel;
import haveno.core.trade.protocol.TradePeer;
import haveno.core.trade.protocol.tasks.VerifyPeersAccountAgeWitness;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.storage.payload.PersistableNetworkPayload;
import haveno.network.p2p.storage.persistence.AppendOnlyDataStoreService;
import org.bitcoinj.core.ECKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigInteger;
import java.io.File;
import java.io.IOException;
import java.security.KeyPair;
import java.time.Clock;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static haveno.core.payment.payload.PaymentMethod.getPaymentMethod;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;


// Restricted default Java security policy on Travis does not allow long keys, so test fails.
// Using Utilities.removeCryptographyRestrictions(); did not work.
//@Ignore
public class AccountAgeWitnessServiceTest {
    private PublicKey publicKey;
    private KeyPair keypair;
    private SignedWitnessService signedWitnessService;
    private AccountAgeWitnessService service;
    private ChargeBackRisk chargeBackRisk;
    private FilterManager filterManager;
    private File dir1;
    private File dir2;
    private File dir3;

    @Test
    public void testSignedOfferChecksRevealedAccountInsteadOfClaimedWitness() {
        AccountAgeWitnessService witnesses = mock(AccountAgeWitnessService.class);
        Trade trade = mock(SellerAsMakerTrade.class);
        ProcessModel model = mock(ProcessModel.class);
        TradePeer peer = new TradePeer();
        PubKeyRing keys = new PubKeyRing(publicKey, Encryption.generateKeyPair().getPublic());
        PaymentAccountPayload payload = mock(PaymentAccountPayload.class);
        peer.setPubKeyRing(keys);
        peer.setPaymentAccountPayload(payload);
        peer.setAccountAgeWitnessNonce(new byte[]{1});
        peer.setAccountAgeWitnessSignature(new byte[]{2});
        AccountAgeWitness claimed = new AccountAgeWitness(new byte[20], 1);
        AccountAgeWitness actual = new AccountAgeWitness(new byte[]{3}, 1);
        peer.setAccountAgeWitness(claimed);
        when(witnesses.isPeersSignedWitness(eq(claimed), eq(publicKey), anyBoolean())).thenReturn(true);
        when(witnesses.findWitness(payload, keys)).thenReturn(Optional.of(actual));
        when(witnesses.verifyAccountAgeWitness(any(), any(), any(), any(), any(), any())).thenReturn(true);
        when(trade.getTradePeer()).thenReturn(peer);
        when(trade.getProcessModel()).thenReturn(model);
        when(model.getAccountAgeWitnessService()).thenReturn(witnesses);
        when(model.getTradeManager()).thenReturn(mock(TradeManager.class));
        Offer offer = mock(Offer.class);
        when(offer.getCounterCurrencyCode()).thenReturn("USD");
        when(offer.requiresSignedTaker()).thenReturn(true);
        when(trade.getOffer()).thenReturn(offer);
        for (boolean aged : List.of(false, true)) {
            when(trade.isTakerSignAgeVerified()).thenReturn(aged);
            for (boolean signed : List.of(false, true)) {
                when(witnesses.isPeersSignedWitness(actual, publicKey, aged)).thenReturn(signed);
                when(witnesses.isPeersSignedWitness(actual, publicKey, !aged)).thenReturn(!signed);
                ResultHandler result = mock(ResultHandler.class);
                ErrorMessageHandler error = mock(ErrorMessageHandler.class);
                TaskRunner<Trade> runner = new TaskRunner<>(trade, Trade.class, result, error);
                runner.addTasks(VerifyPeersAccountAgeWitness.class);
                runner.run();
                if (signed) {
                    verify(result).handleResult();
                    verify(error, never()).handleErrorMessage(anyString());
                } else {
                    verify(error).handleErrorMessage(contains("payment account is not signed"));
                    verify(result, never()).handleResult();
                }
            }
        }
    }

    @BeforeEach
    public void setup() throws IOException {
        KeyRing keyRing = mock(KeyRing.class);
        setupService(keyRing);
        keypair = Sig.generateKeyPair();
        publicKey = keypair.getPublic();
        // Setup temp storage dir
        dir1 = makeDir("temp_tests1");
        dir2 = makeDir("temp_tests1");
        dir3 = makeDir("temp_tests1");
    }

    private void setupService(KeyRing keyRing) {
        chargeBackRisk = mock(ChargeBackRisk.class);
        AppendOnlyDataStoreService dataStoreService = mock(AppendOnlyDataStoreService.class);
        P2PService p2pService = mock(P2PService.class);
        ArbitratorManager arbitratorManager = mock(ArbitratorManager.class);
        when(arbitratorManager.isPublicKeyInList(any())).thenReturn(true);
        AppendOnlyDataStoreService appendOnlyDataStoreService = mock(AppendOnlyDataStoreService.class);
        filterManager = mock(FilterManager.class);
        signedWitnessService = new SignedWitnessService(keyRing, p2pService, arbitratorManager, null, appendOnlyDataStoreService, null, filterManager, Clock.systemDefaultZone());
        service = new AccountAgeWitnessService(null, null, null, signedWitnessService, chargeBackRisk, null, dataStoreService, null, filterManager);
    }

    private File makeDir(String name) throws IOException {
        var dir = File.createTempFile(name, "");
        dir.delete();
        dir.mkdir();
        return dir;
    }

    @Test
    public void backdatedUnsignedWitnessDoesNotBypassTradeLimits() {
        KeyRing keyRing = mock(KeyRing.class);
        when(keyRing.getPubKeyRing()).thenReturn(new PubKeyRing(Sig.generateKeyPair().getPublic(),
                haveno.common.crypto.Encryption.generateKeyPair().getPublic()));
        SignedWitnessService signatures = mock(SignedWitnessService.class);
        AccountAgeWitnessService witnessService = new AccountAgeWitnessService(keyRing, null, null, signatures,
                mock(ChargeBackRisk.class), null, mock(AppendOnlyDataStoreService.class), Clock.systemUTC(), mock(FilterManager.class));
        PaymentAccountPayload payload = mock(PaymentAccountPayload.class);
        when(payload.getAgeWitnessInputData()).thenReturn(new byte[]{1});
        when(payload.getSalt()).thenReturn(new byte[]{2});
        AccountAgeWitness witness = new AccountAgeWitness(witnessService.getMyWitness(payload).getHash(),
                Utilities.getUTCDate(2018, Calendar.JANUARY, 1).getTime());
        witnessService.addToMap(witness);
        PaymentAccount account = mock(PaymentAccount.class);
        when(account.getPaymentAccountPayload()).thenReturn(payload);
        when(account.getPaymentMethod()).thenReturn(PaymentMethod.SEPA);
        assertFalse(witnessService.myHasTradeLimitException(account));
        assertEquals(OfferRestrictions.TOLERATED_SMALL_TRADE_AMOUNT.longValueExact(),
                witnessService.getMyTradeLimit(account, "EUR", OfferDirection.BUY, false));

        Offer offer = mock(Offer.class);
        when(offer.getAccountAgeWitnessHashAsHex()).thenReturn(Optional.of(Utilities.encodeToHex(witness.getHash())));
        when(offer.getCounterCurrencyCode()).thenReturn("EUR");
        when(offer.getPaymentMethod()).thenReturn(PaymentMethod.SEPA);
        when(offer.getDirection()).thenReturn(OfferDirection.BUY);
        BigInteger amount = OfferRestrictions.TOLERATED_SMALL_TRADE_AMOUNT.add(BigInteger.ONE);
        assertFalse(witnessService.verifyPeersTradeAmount(offer, amount, error -> {}));
        when(signatures.isSignedByArbitrator(witness)).thenReturn(true);
        assertTrue(witnessService.verifyPeersTradeAmount(offer, amount, error -> {}));
        assertTrue(witnessService.myHasTradeLimitException(account));
    }

    @Test
    public void traderPublishesMissingPeerWitnessBeforeSigning() {
        KeyRing keyRing = mock(KeyRing.class);
        KeyPair signatureKeyPair = Sig.generateKeyPair();
        when(keyRing.getSignatureKeyPair()).thenReturn(signatureKeyPair);
        when(keyRing.getPubKeyRing()).thenReturn(new PubKeyRing(signatureKeyPair.getPublic(), Encryption.generateKeyPair().getPublic()));
        P2PService p2pService = mock(P2PService.class);
        SignedWitnessService signatures = new SignedWitnessService(keyRing, p2pService, mock(ArbitratorManager.class), null,
                mock(AppendOnlyDataStoreService.class), null, mock(FilterManager.class), Clock.systemUTC());
        AccountAgeWitnessService witnessService = new AccountAgeWitnessService(keyRing, p2pService, null, signatures,
                mock(ChargeBackRisk.class), null, mock(AppendOnlyDataStoreService.class), Clock.systemUTC(), mock(FilterManager.class));
        PaymentAccountPayload payload = mock(PaymentAccountPayload.class);
        when(payload.getAgeWitnessInputData()).thenReturn(new byte[]{1});
        when(payload.getSalt()).thenReturn(new byte[]{2});
        PubKeyRing peersKeys = new PubKeyRing(publicKey, Encryption.generateKeyPair().getPublic());
        TradePeer peer = new TradePeer();
        peer.setPubKeyRing(peersKeys);
        peer.setPaymentAccountPayload(payload);
        Trade trade = mock(SellerAsMakerTrade.class);
        when(trade.getTradePeer()).thenReturn(peer);
        when(trade.getAmount()).thenReturn(SignedWitnessService.MINIMUM_TRADE_AMOUNT_FOR_SIGNING);
        when(trade.getId()).thenReturn("trade");

        Optional<SignedWitness> signedWitness = witnessService.traderSignAndPublishPeersAccountAgeWitness(trade);
        byte[] peersWitnessHash = witnessService.getNewWitness(payload, peersKeys).getHash();
        assertArrayEquals(peersWitnessHash, signedWitness.orElseThrow().getAccountAgeWitnessHash());
        ArgumentCaptor<PersistableNetworkPayload> published = ArgumentCaptor.forClass(PersistableNetworkPayload.class);
        verify(p2pService).addPersistableNetworkPayload(published.capture(), eq(false));
        assertArrayEquals(peersWitnessHash, published.getValue().getHash());
        assertSame(published.getValue(), peer.getAccountAgeWitness());
    }

    @Test
    public void signerChainDatedBeforeItsAccountIsIgnored() throws CryptoException {
        long now = System.currentTimeMillis();
        long day = TimeUnit.DAYS.toMillis(1);
        ECKey arbitratorKey = new ECKey();
        KeyPair signer = Sig.generateKeyPair();
        byte[] signerPubKey = Sig.getPublicKeyBytes(signer.getPublic());
        byte[] ownerPubKey = Sig.getPublicKeyBytes(publicKey);
        AccountAgeWitness signerAccount = new AccountAgeWitness(Hash.getRipemd160hash(new byte[]{1}), now - 200 * day);
        AccountAgeWitness account = new AccountAgeWitness(Hash.getRipemd160hash(new byte[]{2}), now - 10 * day);
        SignedWitness root = new SignedWitness(SignedWitness.VerificationMethod.ARBITRATOR, signerAccount.getHash(),
                arbitratorKey.signMessage(Utilities.encodeToHex(signerAccount.getHash())).getBytes(),
                arbitratorKey.getPubKey(), signerPubKey, now - 100 * day, 1);
        byte[] signature = Sig.sign(signer.getPrivate(), account.getHash());
        SignedWitness backdated = new SignedWitness(SignedWitness.VerificationMethod.TRADE, account.getHash(), signature,
                signerPubKey, ownerPubKey, now - 61 * day, 1);
        SignedWitness dated = new SignedWitness(SignedWitness.VerificationMethod.TRADE, account.getHash(), signature,
                signerPubKey, ownerPubKey, account.getDate() - TimeUnit.HOURS.toMillis(1), 1);

        // the account is unknown
        service.addValidSignerChain(List.of(root, dated), ownerPubKey);
        assertTrue(signedWitnessService.getSignedWitnessMapValues().isEmpty());

        // the signature is dated before the account existed
        service.addToMap(account);
        service.addValidSignerChain(List.of(root, backdated), ownerPubKey);
        assertTrue(signedWitnessService.getSignedWitnessMapValues().isEmpty());

        // a clock difference between the peers is tolerated
        service.addValidSignerChain(List.of(root, dated), ownerPubKey);
        assertEquals(2, signedWitnessService.getSignedWitnessMapValues().size());
    }

    // an offer's witness hash is text which its maker sets, and every listing of the offer book looks it up
    @Test
    public void offerWithMalformedWitnessHashHasNoWitness() {
        Offer offer = mock(Offer.class);
        when(offer.getAccountAgeWitnessHashAsHex()).thenReturn(Optional.of("not hex"));
        assertEquals(Optional.empty(), service.findWitness(offer));
    }

    @Disabled
    @Test
    public void testIsTradeDateAfterReleaseDate() {
        Date ageWitnessReleaseDate = new GregorianCalendar(2017, Calendar.OCTOBER, 23).getTime();
        Date tradeDate = new GregorianCalendar(2017, Calendar.NOVEMBER, 1).getTime();
        assertTrue(service.isDateAfterReleaseDate(tradeDate.getTime(), ageWitnessReleaseDate, errorMessage -> {
        }));
        tradeDate = new GregorianCalendar(2017, Calendar.OCTOBER, 23).getTime();
        assertTrue(service.isDateAfterReleaseDate(tradeDate.getTime(), ageWitnessReleaseDate, errorMessage -> {
        }));
        tradeDate = new GregorianCalendar(2017, Calendar.OCTOBER, 22, 0, 0, 1).getTime();
        assertTrue(service.isDateAfterReleaseDate(tradeDate.getTime(), ageWitnessReleaseDate, errorMessage -> {
        }));
        tradeDate = new GregorianCalendar(2017, Calendar.OCTOBER, 22).getTime();
        assertFalse(service.isDateAfterReleaseDate(tradeDate.getTime(), ageWitnessReleaseDate, errorMessage -> {
        }));
        tradeDate = new GregorianCalendar(2017, Calendar.OCTOBER, 21).getTime();
        assertFalse(service.isDateAfterReleaseDate(tradeDate.getTime(), ageWitnessReleaseDate, errorMessage -> {
        }));
    }

    @Disabled
    @Test
    public void testVerifySignatureOfNonce() throws CryptoException {
        byte[] nonce = new byte[]{0x01};
        byte[] signature = Sig.sign(keypair.getPrivate(), nonce);
        assertTrue(service.verifySignature(publicKey, nonce, signature, errorMessage -> {
        }));
        assertFalse(service.verifySignature(publicKey, nonce, new byte[]{0x02}, errorMessage -> {
        }));
        assertFalse(service.verifySignature(publicKey, new byte[]{0x03}, signature, errorMessage -> {
        }));
        assertFalse(service.verifySignature(publicKey, new byte[]{0x02}, new byte[]{0x04}, errorMessage -> {
        }));
    }

    @Test
    public void testArbitratorSignWitness() {
        KeyRing buyerKeyRing = new KeyRing(new KeyStorage(dir1), null, true);
        KeyRing sellerKeyRing = new KeyRing(new KeyStorage(dir2), null, true);

        // Setup dispute for arbitrator to sign both sides
        List<Dispute> disputes = new ArrayList<>();
        PubKeyRing buyerPubKeyRing = buyerKeyRing.getPubKeyRing();
        PubKeyRing sellerPubKeyRing = sellerKeyRing.getPubKeyRing();
        PaymentAccountPayload buyerPaymentAccountPayload = new SepaAccountPayload(PaymentMethod.SEPA_ID, "1", CountryUtil.getAllSepaCountries());
        PaymentAccountPayload sellerPaymentAccountPayload = new SepaAccountPayload(PaymentMethod.SEPA_ID, "2", CountryUtil.getAllSepaCountries());
        AccountAgeWitness buyerAccountAgeWitness = service.getNewWitness(buyerPaymentAccountPayload, buyerPubKeyRing);
        service.addToMap(buyerAccountAgeWitness);
        AccountAgeWitness sellerAccountAgeWitness = service.getNewWitness(sellerPaymentAccountPayload, sellerPubKeyRing);
        service.addToMap(sellerAccountAgeWitness);
        long now = new Date().getTime() + 1000;
        Contract contract = mock(Contract.class);
        disputes.add(new Dispute(new Date().getTime(),
                "trade1",
                0,
                true,
                true,
                true,
                buyerPubKeyRing,
                now - 1,
                now - 1,
                contract,
                null,
                null,
                null,
                "contractAsJson",
                null,
                null,
                sellerPaymentAccountPayload,
                buyerPaymentAccountPayload,
                null,
                true,
                SupportType.ARBITRATION));
        disputes.get(0).setIsClosed();
        disputes.get(0).getDisputeResultProperty().set(new DisputeResult(
                "trade1",
                1,
                DisputeResult.Winner.BUYER,
                DisputeResult.Reason.OTHER.ordinal(),
                DisputeResult.SubtractFeeFrom.BUYER_ONLY,
                true,
                true,
                true,
                "summary",
                null,
                null,
                100000,
                0,
                null,
                now - 1));

        // Filtermanager says nothing is filtered
        when(filterManager.isNodeAddressBanned(any())).thenReturn(false);
        when(filterManager.isCurrencyBanned(any())).thenReturn(false);
        when(filterManager.isPaymentMethodBanned(any())).thenReturn(false);
        when(filterManager.arePeersPaymentAccountDataBanned(any())).thenReturn(false);
        when(filterManager.isWitnessSignerPubKeyBanned(any())).thenReturn(false);

        when(chargeBackRisk.hasChargebackRisk(any(), any())).thenReturn(true);

        when(contract.getPaymentMethodId()).thenReturn(PaymentMethod.SEPA_ID);
        when(contract.getTradeAmount()).thenReturn(HavenoUtils.xmrToAtomicUnits(0.01));
        when(contract.getBuyerPubKeyRing()).thenReturn(buyerPubKeyRing);
        when(contract.getSellerPubKeyRing()).thenReturn(sellerPubKeyRing);
        when(contract.getOfferPayload()).thenReturn(mock(OfferPayload.class));
        when(contract.isBuyerMakerAndSellerTaker()).thenReturn(false);
        assertEquals(disputes.get(0).getBuyerPaymentAccountPayload(), buyerPaymentAccountPayload);
        assertEquals(disputes.get(0).getSellerPaymentAccountPayload(), sellerPaymentAccountPayload);
        List<TraderDataItem> items = service.getTraderPaymentAccounts(now, getPaymentMethod(PaymentMethod.SEPA_ID), disputes);
        assertEquals(2, items.size());

        // Setup a mocked arbitrator key
        ECKey arbitratorKey = mock(ECKey.class);
        when(arbitratorKey.signMessage(any())).thenReturn("1");
        when(arbitratorKey.signMessage(any())).thenReturn("2");
        when(arbitratorKey.getPubKey()).thenReturn("1".getBytes());

        // Arbitrator signs both trader accounts
        items.forEach(item -> service.arbitratorSignAccountAgeWitness(
                item.getTradeAmount(),
                item.getAccountAgeWitness(),
                arbitratorKey,
                item.getPeersPubKey()));

        // Check that both accountAgeWitnesses are signed
        SignedWitness foundBuyerSignedWitness = signedWitnessService.getSignedWitnessSetByOwnerPubKey(
                buyerPubKeyRing.getSignaturePubKeyBytes()).stream()
                .findFirst()
                .orElse(null);
        assert foundBuyerSignedWitness != null;
        assertEquals(Utilities.bytesAsHexString(foundBuyerSignedWitness.getAccountAgeWitnessHash()),
                Utilities.bytesAsHexString(buyerAccountAgeWitness.getHash()));
        SignedWitness foundSellerSignedWitness = signedWitnessService.getSignedWitnessSetByOwnerPubKey(
                sellerPubKeyRing.getSignaturePubKeyBytes()).stream()
                .findFirst()
                .orElse(null);
        assert foundSellerSignedWitness != null;
        assertEquals(Utilities.bytesAsHexString(foundSellerSignedWitness.getAccountAgeWitnessHash()),
                Utilities.bytesAsHexString(sellerAccountAgeWitness.getHash()));
    }

    // Create a tree of signed witnesses Arb -(SWA)-> aew1 -(SW1)-> aew2 -(SW2)-> aew3
    // Delete SWA signature, none of the account age witnesses are considered signed
    // Sign a dummy AccountAgeWitness using the signerPubkey from SW1; aew2 and aew3 are not considered signed. The
    // lost SignedWitness isn't possible to recover so aew1 is still not signed, but it's pubkey is a signer.
    @Test
    public void testArbitratorSignDummyWitness() throws CryptoException {
        ECKey arbitratorKey = new ECKey();
        // Init 2 user accounts
        var user1KeyRing = new KeyRing(new KeyStorage(dir1), null, true);
        var user2KeyRing = new KeyRing(new KeyStorage(dir2), null, true);
        var user3KeyRing = new KeyRing(new KeyStorage(dir3), null, true);
        var pubKeyRing1 = user1KeyRing.getPubKeyRing();
        var pubKeyRing2 = user2KeyRing.getPubKeyRing();
        var pubKeyRing3 = user3KeyRing.getPubKeyRing();
        var account1 = new SepaAccountPayload(PaymentMethod.SEPA_ID, "1", CountryUtil.getAllSepaCountries());
        var account2 = new SepaAccountPayload(PaymentMethod.SEPA_ID, "2", CountryUtil.getAllSepaCountries());
        var account3 = new SepaAccountPayload(PaymentMethod.SEPA_ID, "3", CountryUtil.getAllSepaCountries());
        var aew1 = service.getNewWitness(account1, pubKeyRing1);
        var aew2 = service.getNewWitness(account2, pubKeyRing2);
        var aew3 = service.getNewWitness(account3, pubKeyRing3);
        // Backdate witness1 70 days
        aew1 = new AccountAgeWitness(aew1.getHash(), new Date().getTime() - TimeUnit.DAYS.toMillis(70));
        aew2 = new AccountAgeWitness(aew2.getHash(), new Date().getTime() - TimeUnit.DAYS.toMillis(35));
        aew3 = new AccountAgeWitness(aew3.getHash(), new Date().getTime() - TimeUnit.DAYS.toMillis(1));
        service.addToMap(aew1);
        service.addToMap(aew2);
        service.addToMap(aew3);

        // Test as user1. It's still possible to sign as arbitrator since the ECKey is passed as an argument.
        setupService(user1KeyRing);

        // Arbitrator signs user1
        service.arbitratorSignAccountAgeWitness(aew1, arbitratorKey, pubKeyRing1.getSignaturePubKeyBytes(),
                aew1.getDate());
        // user1 signs user2
        signAccountAgeWitness(aew2, pubKeyRing2.getSignaturePubKey(), aew2.getDate(), user1KeyRing);
        // user2 signs user3
        signAccountAgeWitness(aew3, pubKeyRing3.getSignaturePubKey(), aew3.getDate(), user2KeyRing);
        signedWitnessService.signAndPublishAccountAgeWitness(SignedWitnessService.MINIMUM_TRADE_AMOUNT_FOR_SIGNING, aew2,
                pubKeyRing2.getSignaturePubKey());
        assertTrue(service.accountIsSigner(aew1));
        assertTrue(service.accountIsSigner(aew2));
        assertFalse(service.accountIsSigner(aew3));
        assertTrue(signedWitnessService.isSignedAccountAgeWitness(aew3));

        // a signature younger than the signer age only counts where the sign age is not required
        PublicKey key3 = pubKeyRing3.getSignaturePubKey();
        assertTrue(service.isPeersSignedWitness(aew2, pubKeyRing2.getSignaturePubKey()));
        assertFalse(service.isPeersSignedWitness(aew3, key3));
        assertTrue(service.isPeersSignedWitness(aew3, key3, false));
        assertFalse(service.isPeersSignedWitness(aew3, key3, true));

        // Remove SignedWitness signed by arbitrator
        @SuppressWarnings("OptionalGetWithoutIsPresent")
        var signedWitnessArb = signedWitnessService.getSignedWitnessMapValues().stream()
                .filter(sw -> sw.getVerificationMethod() == SignedWitness.VerificationMethod.ARBITRATOR)
                .findAny()
                .get();
        signedWitnessService.removeSignedWitness(signedWitnessArb);
        assertEquals(signedWitnessService.getSignedWitnessMapValues().size(), 2);

        // Check that no account age witness is a signer
        assertFalse(service.accountIsSigner(aew1));
        assertFalse(service.accountIsSigner(aew2));
        assertFalse(service.accountIsSigner(aew3));
        assertFalse(signedWitnessService.isSignedAccountAgeWitness(aew2));

        // Sign dummy AccountAgeWitness using signer key from SW_1
        assertEquals(signedWitnessService.getRootSignedWitnessSet(false).size(), 1);

        // TODO: move this to accountagewitnessservice
        @SuppressWarnings("OptionalGetWithoutIsPresent")
        var orphanedSignedWitness = signedWitnessService.getRootSignedWitnessSet(false).stream().findAny().get();
        var dummyAccountAgeWitnessHash = Hash.getRipemd160hash(orphanedSignedWitness.getSignerPubKey());
        var dummyAEW = new AccountAgeWitness(dummyAccountAgeWitnessHash,
                orphanedSignedWitness.getDate() -
                        (TimeUnit.DAYS.toMillis(SignedWitnessService.SIGNER_AGE_DAYS + 1)));
        service.arbitratorSignAccountAgeWitness(
                dummyAEW, arbitratorKey, orphanedSignedWitness.getSignerPubKey(), dummyAEW.getDate());

        assertFalse(service.accountIsSigner(aew1));
        assertTrue(service.accountIsSigner(aew2));
        assertFalse(service.accountIsSigner(aew3));
        assertTrue(signedWitnessService.isSignedAccountAgeWitness(aew2));
    }

    @Test
    public void takersTradeAmountIsVerifiedByTheAccountsSignedForItsKey() throws CryptoException, IOException {
        ECKey arbitratorKey = new ECKey();
        var user1KeyRing = new KeyRing(new KeyStorage(dir1), null, true);
        var user2KeyRing = new KeyRing(new KeyStorage(dir2), null, true);
        var user3KeyRing = new KeyRing(new KeyStorage(dir3), null, true);
        PublicKey key1 = user1KeyRing.getPubKeyRing().getSignaturePubKey();
        PublicKey key2 = user2KeyRing.getPubKeyRing().getSignaturePubKey();
        PublicKey key3 = user3KeyRing.getPubKeyRing().getSignaturePubKey();
        long now = new Date().getTime();
        var aew1 = new AccountAgeWitness(Hash.getSha256Ripemd160hash(new byte[]{1}), now - TimeUnit.DAYS.toMillis(70));
        var aew2 = new AccountAgeWitness(Hash.getSha256Ripemd160hash(new byte[]{2}), now - TimeUnit.DAYS.toMillis(35));
        var aew3 = new AccountAgeWitness(Hash.getSha256Ripemd160hash(new byte[]{3}), now - TimeUnit.DAYS.toMillis(1));

        // the arbitrator signs user1, who signs user2 35 days ago, who signs user3 a day ago
        service.arbitratorSignAccountAgeWitness(aew1, arbitratorKey, Sig.getPublicKeyBytes(key1), aew1.getDate());
        signAccountAgeWitness(aew2, key2, aew2.getDate(), user1KeyRing);
        signAccountAgeWitness(aew3, key3, aew3.getDate(), user2KeyRing);

        Offer offer = mock(Offer.class);
        when(offer.getCounterCurrencyCode()).thenReturn("EUR");
        when(offer.getPaymentMethod()).thenReturn(PaymentMethod.SEPA);
        when(offer.getMirroredDirection()).thenReturn(OfferDirection.BUY);
        BigInteger maxLimit = PaymentMethod.SEPA.getMaxTradeLimit("EUR");
        BigInteger halfLimit = maxLimit.divide(BigInteger.TWO);
        BigInteger unsignedLimit = OfferRestrictions.TOLERATED_SMALL_TRADE_AMOUNT;
        assertTrue(service.verifyTakersTradeAmount(offer, maxLimit, key1, null));
        assertTrue(service.verifyTakersTradeAmount(offer, halfLimit, key2, null));
        assertFalse(service.verifyTakersTradeAmount(offer, halfLimit.add(BigInteger.ONE), key2, null));
        assertTrue(service.verifyTakersTradeAmount(offer, unsignedLimit, key3, null));
        assertFalse(service.verifyTakersTradeAmount(offer, unsignedLimit.add(BigInteger.ONE), key3, null));

        // a key without a validly signed account has the limit of an unsigned account
        assertTrue(service.verifyTakersTradeAmount(offer, unsignedLimit, publicKey, null));
        assertFalse(service.verifyTakersTradeAmount(offer, unsignedLimit.add(BigInteger.ONE), publicKey, null));
        signAccountAgeWitness(aew1, publicKey, aew1.getDate(), user3KeyRing);
        assertFalse(service.verifyTakersTradeAmount(offer, unsignedLimit.add(BigInteger.ONE), publicKey, null));

        // a recent signature for this key cannot borrow another owner's arbitrator signature
        signAccountAgeWitness(aew1, publicKey, aew3.getDate(), user2KeyRing);
        assertTrue(signedWitnessService.isSignedAccountAgeWitness(aew1, Sig.getPublicKeyBytes(publicKey)));
        assertFalse(service.verifyTakersTradeAmount(offer, maxLimit, publicKey, null));

        // two accounts for the same key, with different limits
        var mature = new AccountAgeWitness(Hash.getSha256Ripemd160hash(new byte[]{4}), now - TimeUnit.DAYS.toMillis(65));
        signAccountAgeWitness(mature, key2, mature.getDate(), user1KeyRing);
        assertTrue(service.verifyTakersTradeAmount(offer, maxLimit, key2, null));
        assertTrue(service.isPeersSignedWitness(aew2, key2));
        assertTrue(service.verifyTakersTradeAmount(offer, halfLimit, key2, aew2.getHash()));
        assertFalse(service.verifyTakersTradeAmount(offer, maxLimit, key2, aew2.getHash()));
        assertTrue(service.verifyTakersTradeAmount(offer, maxLimit, key2, mature.getHash()));
        assertFalse(service.verifyTakersTradeAmount(offer, maxLimit.add(BigInteger.ONE), key1, aew1.getHash()));

        // only a buyer with chargeback risk is limited
        when(offer.getPaymentMethod()).thenReturn(PaymentMethod.F2F);
        assertTrue(service.verifyTakersTradeAmount(offer, maxLimit, publicKey, null));
        when(offer.getPaymentMethod()).thenReturn(PaymentMethod.SEPA);
        when(offer.getMirroredDirection()).thenReturn(OfferDirection.SELL);
        assertTrue(service.verifyTakersTradeAmount(offer, maxLimit, publicKey, null));

        // repairing a signer chain does not sign a payment account
        when(offer.getMirroredDirection()).thenReturn(OfferDirection.BUY);
        assertEquals("", service.arbitratorSignOrphanPubKey(arbitratorKey, Sig.getPublicKeyBytes(key3), now));
        assertFalse(service.verifyTakersTradeAmount(offer, maxLimit, key3, null));

        // a valid signature on data of the wrong length cannot represent a payment account
        var malformed = new AccountAgeWitness(new byte[32], aew1.getDate());
        signAccountAgeWitness(malformed, key3, malformed.getDate(), user1KeyRing);
        assertFalse(service.verifyTakersTradeAmount(offer, maxLimit, key3, null));
        assertFalse(service.verifyTakersTradeAmount(offer, maxLimit, key3, malformed.getHash()));
    }

    private void signAccountAgeWitness(AccountAgeWitness accountAgeWitness,
                                       PublicKey witnessOwnerPubKey,
                                       long time,
                                       KeyRing signerKeyRing) throws CryptoException {
        byte[] signature = Sig.sign(signerKeyRing.getSignatureKeyPair().getPrivate(), accountAgeWitness.getHash());
        SignedWitness signedWitness = new SignedWitness(SignedWitness.VerificationMethod.TRADE,
                accountAgeWitness.getHash(),
                signature,
                signerKeyRing.getSignatureKeyPair().getPublic().getEncoded(),
                witnessOwnerPubKey.getEncoded(),
                time,
                SignedWitnessService.MINIMUM_TRADE_AMOUNT_FOR_SIGNING.longValueExact());
        signedWitnessService.addToMap(signedWitness);
    }

}
