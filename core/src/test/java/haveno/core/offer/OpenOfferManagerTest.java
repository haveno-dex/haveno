package haveno.core.offer;

import haveno.common.ThreadUtils;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.common.app.Capability;
import haveno.common.app.Version;
import haveno.common.crypto.Encryption;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.KeyStorage;
import haveno.common.crypto.PubKeyRing;
import haveno.common.crypto.Sig;
import haveno.common.file.CorruptedStorageFileHandler;
import haveno.common.handlers.ErrorMessageHandler;
import haveno.common.handlers.ResultHandler;
import haveno.common.persistence.PersistenceManager;
import haveno.core.account.witness.AccountAgeWitnessService;
import haveno.core.api.CoreContext;
import haveno.core.api.CoreNotificationService;
import haveno.core.api.CoreOffersService;
import haveno.core.api.XmrConnectionService;
import haveno.core.api.XmrKeyImagePoller;
import haveno.core.filter.Filter;
import haveno.core.filter.FilterManager;
import haveno.core.offer.messages.SignOfferRequest;
import haveno.core.offer.messages.SignOfferResponse;
import haveno.core.offer.messages.OfferAvailabilityRequest;
import haveno.core.offer.messages.OfferAvailabilityResponse;
import haveno.core.offer.placeoffer.PlaceOfferProtocol;
import haveno.core.payment.payload.PaymentMethod;
import haveno.core.provider.price.MarketPrice;
import haveno.core.provider.price.PriceFeedService;
import haveno.core.support.dispute.arbitration.arbitrator.ArbitratorManager;
import haveno.core.support.dispute.arbitration.arbitrator.Arbitrator;
import haveno.core.trade.ArbitratorTrade;
import haveno.core.trade.BuyerAsMakerTrade;
import haveno.core.trade.BuyerAsTakerTrade;
import haveno.core.trade.ClosedTradableManager;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.TradableList;
import haveno.core.trade.Trade;
import haveno.core.trade.TradeManager;
import haveno.core.trade.failed.FailedTradesManager;
import haveno.core.trade.handlers.TransactionResultHandler;
import haveno.core.monetary.Volume;
import haveno.core.payment.PaymentAccount;
import haveno.core.trade.protocol.ProcessModel;
import haveno.core.trade.protocol.ProcessModelServiceProvider;
import haveno.core.trade.protocol.TradePeer;
import haveno.core.trade.messages.InitTradeRequest;
import haveno.core.trade.messages.TradeProtocolVersion;
import haveno.core.user.User;
import haveno.core.xmr.model.XmrAddressEntry;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.core.xmr.wallet.Restrictions;
import haveno.network.p2p.NetworkNotReadyException;
import haveno.network.p2p.AckMessage;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.DecryptedMessageWithPubKey;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.network.NetworkNode;
import haveno.network.p2p.mailbox.MailboxMessageService;
import haveno.network.p2p.peers.PeerManager;
import haveno.network.p2p.peers.Broadcaster;
import haveno.network.p2p.storage.HashMapChangedListener;
import haveno.network.p2p.storage.P2PDataStorage;
import haveno.network.p2p.storage.payload.ProtectedStorageEntry;
import monero.daemon.model.MoneroKeyImage;
import monero.daemon.model.MoneroTx;
import monero.wallet.model.MoneroOutgoingTransfer;
import monero.wallet.model.MoneroOutputWallet;
import monero.wallet.model.MoneroTxConfig;
import monero.wallet.model.MoneroTxQuery;
import monero.wallet.model.MoneroTxWallet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.lang.reflect.InvocationTargetException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static com.natpryce.makeiteasy.MakeItEasy.make;
import static com.natpryce.makeiteasy.MakeItEasy.with;
import static haveno.core.offer.OfferMaker.btcUsdOffer;
import static haveno.core.offer.OfferMaker.pubKeyRing;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.atLeastOnce;

public class OpenOfferManagerTest {
    private PersistenceManager<TradableList<OpenOffer>> persistenceManager;
    private PersistenceManager<SignedOfferList> signedOfferPersistenceManager;
    private CoreContext coreContext;
    private KeyRing keyRing;
    private FilterManager filterManager;

    // extra data follows the edited payment account, so a restriction the edit no longer sets must not survive the merge
    @Test
    public void testEditedOfferTakesExtraDataFromEditedPayload() {
        PubKeyRing keys = new PubKeyRing(Sig.generateKeyPair().getPublic(), Encryption.generateKeyPair().getPublic());
        protobuf.OfferPayload proto = make(btcUsdOffer.but(with(pubKeyRing, keys))).getOfferPayload().toProtoMessage().getOfferPayload().toBuilder()
                .setMakerFeePct(HavenoUtils.getMakerFeePct("USD", false)).build();
        OfferPayload unrestricted = OfferPayload.fromProto(proto);
        OfferPayload restricted = OfferPayload.fromProto(proto.toBuilder()
                .putExtraData(OfferPayload.REQUIRE_SIGNED_TAKER, OfferPayload.REQUIRE_SIGNED_TAKER_ENABLED_VALUE).build());
        CoreOffersService service = new CoreOffersService(null, null, null, null, null, null, null, null, null, null, null);

        assertFalse(service.getEditedOffer(new OpenOffer(new Offer(restricted)), unrestricted).requiresSignedTaker());
        assertTrue(service.getEditedOffer(new OpenOffer(new Offer(unrestricted)), restricted).requiresSignedTaker());
    }

    @Test
    public void testSignedTakerDenialUsesAuthenticatedKeyAndFailsClosed() throws Exception {
        try (SigningRequestContext context = new SigningRequestContext()) {
            Offer offer = mock(Offer.class);
            when(offer.requiresSignedTaker()).thenReturn(true);
            OfferAvailabilityRequest request = mock(OfferAvailabilityRequest.class);
            InitTradeRequest tradeRequest = mock(InitTradeRequest.class);
            PublicKey takerKey = Sig.generateKeyPair().getPublic();
            when(context.witnesses.verifyTakersTradeAmount(any(), any(), any(), any())).thenReturn(true);
            var denial = OpenOfferManager.class.getDeclaredMethod("getTakerDenial", OfferAvailabilityRequest.class, Offer.class, PublicKey.class);
            denial.setAccessible(true);
            assertEquals(AvailabilityResult.MAKER_DENIED_TAKER, denial.invoke(context.manager, request, offer, takerKey));
            when(request.getTradeRequest()).thenReturn(tradeRequest);
            assertEquals(AvailabilityResult.UNSIGNED_TAKER_ACCOUNT, denial.invoke(context.manager, request, offer, takerKey));
            byte[] hash = new byte[20];
            when(tradeRequest.getAccountAgeWitnessHash()).thenReturn(hash);
            assertEquals(AvailabilityResult.UNSIGNED_TAKER_ACCOUNT, denial.invoke(context.manager, request, offer, takerKey));
            when(context.witnesses.isPeersSignedWitness(hash, takerKey)).thenReturn(true);
            assertNull(denial.invoke(context.manager, request, offer, takerKey));
            assertEquals(AvailabilityResult.UNSIGNED_TAKER_ACCOUNT,
                    denial.invoke(context.manager, request, offer, Sig.generateKeyPair().getPublic()));
            when(tradeRequest.getTradeAmount()).thenReturn(2L);
            when(context.witnesses.verifyTakersTradeAmount(offer, BigInteger.TWO, takerKey, hash)).thenReturn(false);
            assertEquals(AvailabilityResult.MAKER_DENIED_TAKER, denial.invoke(context.manager, request, offer, takerKey));
            when(offer.requiresSignedTaker()).thenReturn(false);
            when(tradeRequest.getAccountAgeWitnessHash()).thenReturn(null);
            assertNull(denial.invoke(context.manager, request, offer, takerKey));

            // a trade amount above the limit of the authenticated key is denied
            when(context.witnesses.verifyTakersTradeAmount(offer, BigInteger.TWO, takerKey, null)).thenReturn(false);
            assertEquals(AvailabilityResult.MAKER_DENIED_TAKER, denial.invoke(context.manager, request, offer, takerKey));
            assertNull(denial.invoke(context.manager, request, offer, Sig.generateKeyPair().getPublic()));
        }
    }

    @Test
    public void testInitTradeRequestPreservesWitnessHashAndAcceptsLegacyMessage() {
        NodeAddress maker = new NodeAddress("maker.onion", 9999);
        NodeAddress taker = new NodeAddress("taker.onion", 9999);
        byte[] hash = new byte[20];
        PubKeyRing keys = new PubKeyRing(Sig.generateKeyPair().getPublic(), Encryption.generateKeyPair().getPublic());
        InitTradeRequest request = new InitTradeRequest(TradeProtocolVersion.MULTISIG_2_3, "offer", 1, 1, "SEPA", null,
                "taker", "maker-payment", "taker-payment", keys, "uid", "1", null, hash, 1,
                maker, taker, null, null, null, null, null, null);
        protobuf.InitTradeRequest proto = request.toProtoNetworkEnvelope().getInitTradeRequest();
        assertArrayEquals(hash, InitTradeRequest.fromProto(proto, null, "1").getAccountAgeWitnessHash());
        assertNull(InitTradeRequest.fromProto(proto.toBuilder().clearAccountAgeWitnessHash().build(), null, "1").getAccountAgeWitnessHash());
    }

    @BeforeEach
    public void setUp() throws Exception {
        var corruptedStorageFileHandler = mock(CorruptedStorageFileHandler.class);
        var storageDir = Files.createTempDirectory("storage").toFile();
        keyRing = new KeyRing(new KeyStorage(storageDir));
        persistenceManager = new PersistenceManager<>(storageDir, null, corruptedStorageFileHandler, keyRing);
        signedOfferPersistenceManager = new PersistenceManager<>(storageDir, null, corruptedStorageFileHandler, keyRing);
        coreContext = new CoreContext();
        filterManager = mock(FilterManager.class);
        when(filterManager.filterProperty()).thenReturn(new SimpleObjectProperty<>());
    }

    @AfterEach
    public void tearDown() {
        persistenceManager.shutdown();
        signedOfferPersistenceManager.shutdown();
    }

    @Test
    public void testOfferBookRejectsUnsignedConflictsAndRecoversAfterArbitratorArrival(@TempDir Path storageDir) throws Exception {
        Version.setBaseCryptoNetworkId(1);
        P2PService p2p = mock(P2PService.class);
        XmrConnectionService connections = mock(XmrConnectionService.class);
        when(connections.getKeyImagePoller()).thenReturn(mock(XmrKeyImagePoller.class));
        ArbitratorManager arbitrators = mock(ArbitratorManager.class);
        Map<P2PDataStorage.ByteArray, ProtectedStorageEntry> data = new LinkedHashMap<>();
        when(p2p.getDataMap()).thenReturn(data);
        KeyPair signing = Sig.generateKeyPair();
        PubKeyRing arbKeys = new PubKeyRing(signing.getPublic(), Encryption.generateKeyPair().getPublic());
        PubKeyRing makerKeys = new PubKeyRing(Sig.generateKeyPair().getPublic(), arbKeys.getEncryptionPubKey());
        PubKeyRing attackerKeys = new PubKeyRing(Sig.generateKeyPair().getPublic(), arbKeys.getEncryptionPubKey());
        Arbitrator arbitrator = new Arbitrator(new NodeAddress("arbitrator:9999"), arbKeys, List.of("en"), 0,
                new byte[0], "", null, null, null);
        OfferPayload victim = bookOffer(randomOfferId(), makerKeys, arbitrator, signing.getPrivate(), 1);
        OfferPayload forgedId = bookOffer(victim.getId(), attackerKeys, arbitrator, null, 2);
        OfferPayload forgedImages = bookOffer(randomOfferId(), attackerKeys, arbitrator, null, 2);
        ArrayDeque<Runnable> queuedTasks = new ArrayDeque<>();
        boolean[] deferTasks = {false};
        try (MockedStatic<ThreadUtils> threads = mockStatic(ThreadUtils.class);
             MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
            threads.when(() -> ThreadUtils.execute(any(Runnable.class), anyString())).thenAnswer(invocation -> {
                Runnable task = invocation.getArgument(0);
                if (deferTasks[0]) queuedTasks.add(task);
                else task.run();
                return null;
            });
            OfferBookService book = new OfferBookService(p2p, null, filterManager, connections,
                    arbitrators, mock(User.class), storageDir.toFile(), false);
            ArgumentCaptor<HashMapChangedListener> listener = ArgumentCaptor.forClass(HashMapChangedListener.class);
            verify(p2p).addHashSetChangedListener(listener.capture());
            for (OfferPayload payload : List.of(forgedId, forgedImages, victim)) {
                ProtectedStorageEntry entry = bookEntry(payload);
                data.put(new P2PDataStorage.ByteArray(payload.getHash()), entry);
                listener.getValue().onAdded(List.of(entry));
            }
            assertTrue(book.getOffers().isEmpty());
            deferTasks[0] = true;
            listener.getValue().onRemoved(List.of(bookEntry(forgedId)));
            when(arbitrators.getVerifiedDisputeAgents()).thenReturn(Map.of(arbitrator.getNodeAddress(), arbitrator));
            ProtectedStorageEntry arbEntry = mock(ProtectedStorageEntry.class);
            when(arbEntry.getProtectedStoragePayload()).thenReturn(arbitrator);
            listener.getValue().onAdded(List.of(arbEntry));
            deferTasks[0] = false;
            while (!queuedTasks.isEmpty()) queuedTasks.removeFirst().run();
            assertEquals(List.of(victim), book.getOffers().stream().map(Offer::getOfferPayload).toList());
            listener.getValue().onRemoved(List.of(bookEntry(forgedId)));
            assertTrue(book.hasOffer(victim.getId()));
            data.remove(new P2PDataStorage.ByteArray(victim.getHash()));
            listener.getValue().onRemoved(List.of(bookEntry(victim)));
            assertTrue(book.getOffers().isEmpty());
            listener.getValue().onAdded(List.of(bookEntry(victim)));
            assertTrue(book.hasOffer(victim.getId()));
            assertFalse(book.hasOffer(forgedImages.getId()));

            OfferPayload invalidId = bookOffer("invalid id", makerKeys, arbitrator, signing.getPrivate(), 3);
            listener.getValue().onAdded(List.of(bookEntry(invalidId)));
            assertEquals(List.of(victim), book.getOffers().stream().map(Offer::getOfferPayload).toList());

            OfferPayload signedIdCollision = bookOffer(victim.getId(), attackerKeys, arbitrator, signing.getPrivate(), 3);
            listener.getValue().onAdded(List.of(bookEntry(signedIdCollision)));
            assertEquals(makerKeys, book.getOffers().get(0).getPubKeyRing());
            listener.getValue().onRemoved(List.of(bookEntry(victim)));
            assertEquals(List.of(signedIdCollision), book.getOffers().stream().map(Offer::getOfferPayload).toList());
            listener.getValue().onRemoved(List.of(bookEntry(signedIdCollision)));
            listener.getValue().onAdded(List.of(bookEntry(victim)));
            OfferPayload replacement = bookOffer(victim.getId(), makerKeys, arbitrator, signing.getPrivate(), 4);
            listener.getValue().onAdded(List.of(bookEntry(replacement)));
            listener.getValue().onRemoved(List.of(bookEntry(victim)));
            assertEquals(List.of(replacement), book.getOffers().stream().map(Offer::getOfferPayload).toList());

            clearInvocations(arbitrators);
            listener.getValue().onRemoved(Collections.nCopies(32, bookEntry(forgedId)));
            verify(arbitrators).getVerifiedDisputeAgents();
            assertEquals(List.of(replacement), book.getOffers().stream().map(Offer::getOfferPayload).toList());

            OfferPayload superseding = bookOffer(randomOfferId(), makerKeys, arbitrator, signing.getPrivate(), 5);
            listener.getValue().onAdded(List.of(bookEntry(superseding)));
            assertEquals(List.of(superseding), book.getOffers().stream().map(Offer::getOfferPayload).toList());
            forgedId.setArbitratorSigner(new NodeAddress("unknown-arbitrator:9999"));
            forgedId.setArbitratorSignature(new byte[]{1});
            listener.getValue().onAdded(List.of(bookEntry(forgedId)));
            listener.getValue().onRemoved(List.of(bookEntry(superseding)));
            assertEquals(List.of(replacement), book.getOffers().stream().map(Offer::getOfferPayload).toList());

            listener.getValue().onAdded(List.of(bookEntry(superseding)));
            when(arbitrators.getVerifiedDisputeAgents()).thenReturn(Map.of());
            listener.getValue().onRemoved(List.of(arbEntry));
            listener.getValue().onRemoved(List.of(bookEntry(superseding)));
            assertTrue(book.getOffers().isEmpty());
            data.clear();
            data.put(new P2PDataStorage.ByteArray(replacement.getHash()), bookEntry(replacement));
            when(arbitrators.getVerifiedDisputeAgents()).thenReturn(Map.of(arbitrator.getNodeAddress(), arbitrator));
            listener.getValue().onAdded(List.of(arbEntry));
            assertEquals(List.of(replacement), book.getOffers().stream().map(Offer::getOfferPayload).toList());

            // the arbitrator signature does not cover extra info, so the book checks its length
            protobuf.OfferPayload.Builder signed = replacement.toProtoMessage().getOfferPayload().toBuilder();
            OfferPayload longInfo = OfferPayload.fromProto(signed.setExtraInfo("x".repeat(Restrictions.getMaxExtraInfoLength() + 1)).build());
            assertTrue(HavenoUtils.isArbitratorSignatureValid(longInfo, arbitrator));
            listener.getValue().onAdded(List.of(bookEntry(longInfo)));
            assertEquals(List.of(replacement), book.getOffers().stream().map(Offer::getOfferPayload).toList());
            OfferPayload maxInfo = OfferPayload.fromProto(signed.setExtraInfo("x".repeat(Restrictions.getMaxExtraInfoLength())).build());
            listener.getValue().onAdded(List.of(bookEntry(maxInfo)));
            assertEquals(List.of(maxInfo), book.getOffers().stream().map(Offer::getOfferPayload).toList());

            // an id which names its maker is refused from another maker, also while its offer is off the book
            OfferPayload named = bookOffer(OfferUtil.getRandomOfferId(makerKeys), makerKeys, arbitrator, signing.getPrivate(), 6);
            OfferPayload claim = bookOffer(named.getId(), attackerKeys, arbitrator, null, 6);
            claim.setReserveTxKeyImages(List.of("other-key-image"));
            claim.setArbitratorSignature(HavenoUtils.sign(signing.getPrivate(), claim.getSignatureHash()));
            listener.getValue().onAdded(List.of(bookEntry(claim)));
            assertFalse(book.hasOffer(named.getId()));
            listener.getValue().onAdded(List.of(bookEntry(named)));
            assertEquals(List.of(named), book.getOffers().stream().map(Offer::getOfferPayload).toList());
        }
    }

    @Test
    public void testArbitratorArrivalAdmitsWaitingOffersWithoutReplacingAdmittedRevisions(@TempDir Path storageDir) throws Exception {
        checkArbitratorAvailabilityAdmitsWaitingOffers(false, storageDir);
    }

    @Test
    public void testArbitratorUnbanAdmitsWaitingOffersWithoutReplacingAdmittedRevisions(@TempDir Path storageDir) throws Exception {
        checkArbitratorAvailabilityAdmitsWaitingOffers(true, storageDir);
    }

    private void checkArbitratorAvailabilityAdmitsWaitingOffers(boolean filterChanged, Path storageDir) throws Exception {
        Version.setBaseCryptoNetworkId(1);
        P2PService p2p = mock(P2PService.class);
        XmrConnectionService connections = mock(XmrConnectionService.class);
        when(connections.getKeyImagePoller()).thenReturn(mock(XmrKeyImagePoller.class));
        ArbitratorManager arbitrators = mock(ArbitratorManager.class);
        Map<P2PDataStorage.ByteArray, ProtectedStorageEntry> data = new LinkedHashMap<>();
        when(p2p.getDataMap()).thenReturn(data);
        KeyPair signing = Sig.generateKeyPair();
        KeyPair lateSigning = Sig.generateKeyPair();
        PubKeyRing makerKeys = new PubKeyRing(Sig.generateKeyPair().getPublic(), Encryption.generateKeyPair().getPublic());
        Arbitrator arbitrator = new Arbitrator(new NodeAddress("arbitrator:9999"), new PubKeyRing(signing.getPublic(), makerKeys.getEncryptionPubKey()),
                List.of("en"), 0, new byte[0], "", null, null, null);
        Arbitrator lateArbitrator = new Arbitrator(new NodeAddress("late-arbitrator:9999"), new PubKeyRing(lateSigning.getPublic(), makerKeys.getEncryptionPubKey()),
                List.of("en"), 0, new byte[0], "", null, null, null);
        when(arbitrators.getVerifiedDisputeAgents()).thenReturn(Map.of(arbitrator.getNodeAddress(), arbitrator));
        OfferPayload original = bookOffer(randomOfferId(), makerKeys, arbitrator, signing.getPrivate(), 1);
        // edits keep the offer date, so revisions are told apart by content only
        OfferPayload edited = OfferPayload.fromProto(original.toProtoMessage().getOfferPayload().toBuilder().setPrice(original.getPrice() + 1).build());
        edited.setArbitratorSignature(HavenoUtils.sign(signing.getPrivate(), edited.getSignatureHash()));
        OfferPayload waiting = bookOffer(randomOfferId(), makerKeys, lateArbitrator, null, 2);
        waiting.setReserveTxKeyImages(List.of("other-key-image"));
        waiting.setArbitratorSignature(HavenoUtils.sign(lateSigning.getPrivate(), waiting.getSignatureHash()));
        try (MockedStatic<ThreadUtils> threads = mockStatic(ThreadUtils.class);
             MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
            threads.when(() -> ThreadUtils.execute(any(Runnable.class), anyString())).thenAnswer(invocation -> {
                ((Runnable) invocation.getArgument(0)).run();
                return null;
            });
            OfferBookService book = new OfferBookService(p2p, null, filterManager, connections,
                    arbitrators, mock(User.class), storageDir.toFile(), false);
            ArgumentCaptor<HashMapChangedListener> listener = ArgumentCaptor.forClass(HashMapChangedListener.class);
            verify(p2p).addHashSetChangedListener(listener.capture());

            // a peer which missed the removal of the original revision stores both revisions, the edited one first
            for (OfferPayload payload : List.of(edited, original, waiting)) data.put(new P2PDataStorage.ByteArray(payload.getHash()), bookEntry(payload));
            listener.getValue().onAdded(List.of(bookEntry(original)));
            listener.getValue().onAdded(List.of(bookEntry(edited)));
            listener.getValue().onAdded(List.of(bookEntry(waiting)));
            assertEquals(List.of(edited), book.getOffers().stream().map(Offer::getOfferPayload).toList());

            when(arbitrators.getVerifiedDisputeAgents()).thenReturn(Map.of(arbitrator.getNodeAddress(), arbitrator, lateArbitrator.getNodeAddress(), lateArbitrator));
            ProtectedStorageEntry lateEntry = mock(ProtectedStorageEntry.class);
            when(lateEntry.getProtectedStoragePayload()).thenReturn(lateArbitrator);
            if (filterChanged) filterManager.filterProperty().set(mock(Filter.class));
            else listener.getValue().onAdded(List.of(lateEntry));
            assertEquals(List.of(edited, waiting), book.getOffers().stream().map(Offer::getOfferPayload).toList());
            listener.getValue().onRemoved(List.of(bookEntry(original)));
            assertEquals(List.of(edited, waiting), book.getOffers().stream().map(Offer::getOfferPayload).toList());

            // both revisions wait for their arbitrator and the rescan admits the stale one, which hides the edit until removed
            when(arbitrators.getVerifiedDisputeAgents()).thenReturn(Map.of());
            listener.getValue().onRemoved(List.of(bookEntry(edited), bookEntry(waiting)));
            data.clear();
            for (OfferPayload payload : List.of(original, edited)) data.put(new P2PDataStorage.ByteArray(payload.getHash()), bookEntry(payload));
            listener.getValue().onAdded(List.of(bookEntry(original)));
            listener.getValue().onAdded(List.of(bookEntry(edited)));
            assertTrue(book.getOffers().isEmpty());
            when(arbitrators.getVerifiedDisputeAgents()).thenReturn(Map.of(arbitrator.getNodeAddress(), arbitrator));
            ProtectedStorageEntry arbEntry = mock(ProtectedStorageEntry.class);
            when(arbEntry.getProtectedStoragePayload()).thenReturn(arbitrator);
            listener.getValue().onAdded(List.of(arbEntry));
            assertEquals(List.of(original), book.getOffers().stream().map(Offer::getOfferPayload).toList());
            data.remove(new P2PDataStorage.ByteArray(original.getHash()));
            listener.getValue().onRemoved(List.of(bookEntry(original)));
            assertEquals(List.of(edited), book.getOffers().stream().map(Offer::getOfferPayload).toList());
        }
    }

    private OfferPayload bookOffer(String id, PubKeyRing owner, Arbitrator arbitrator, PrivateKey signer, long date) {
        OfferPayload template = make(btcUsdOffer.but(with(OfferMaker.id, id), with(OfferMaker.pubKeyRing, owner),
                with(OfferMaker.amount, 100000000000L), with(OfferMaker.minAmount, 100000000000L))).getOfferPayload();
        OfferPayload payload = OfferPayload.fromProto(template.toProtoMessage().getOfferPayload().toBuilder()
                .setOwnerNodeAddress(new NodeAddress("a".repeat(56) + ".onion:9999").toProtoMessage()).setDate(date).build());
        payload.setArbitratorSigner(arbitrator.getNodeAddress());
        payload.setReserveTxKeyImages(List.of("reserved-key-image"));
        if (signer != null) payload.setArbitratorSignature(HavenoUtils.sign(signer, payload.getSignatureHash()));
        return payload;
    }

    // an offer id with a random uuid, as made before ids named their maker
    private static String randomOfferId() {
        return "offer-" + UUID.randomUUID() + "-1150";
    }

    private ProtectedStorageEntry bookEntry(OfferPayload payload) {
        ProtectedStorageEntry entry = mock(ProtectedStorageEntry.class);
        when(entry.getProtectedStoragePayload()).thenReturn(payload);
        return entry;
    }

    @Test
    public void testBulkRemovalReportsFailureAndRetriesCanceledOffer() {
        P2PService p2PService = mock(P2PService.class);
        when(p2PService.isBootstrapped()).thenReturn(true);
        OfferBookService offerBookService = mock(OfferBookService.class);
        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
            OpenOfferManager manager = createOfferManager(p2PService, offerBookService, mock(XmrConnectionService.class));
            OpenOffer offer = new OpenOffer(make(btcUsdOffer));
            offer.setState(OpenOffer.State.AVAILABLE);
            manager.getObservableList().add(offer);
            Runnable success = mock(Runnable.class);
            ErrorMessageHandler failure = mock(ErrorMessageHandler.class);
            ArgumentCaptor<ErrorMessageHandler> removalFailure = ArgumentCaptor.forClass(ErrorMessageHandler.class);
            ArgumentCaptor<Runnable> drain = ArgumentCaptor.forClass(Runnable.class);
            userThread.when(() -> UserThread.runAfter(drain.capture(), anyLong(), eq(TimeUnit.MILLISECONDS)))
                    .thenReturn(mock(Timer.class));

            manager.removeAllOpenOffers(success, failure);
            verify(offerBookService).removeOffer(eq(offer.getOffer().getOfferPayload()), any(), removalFailure.capture());
            assertTrue(drain.getAllValues().isEmpty());
            removalFailure.getValue().handleErrorMessage("Network unavailable");
            drain.getValue().run();
            verify(success, never()).run();
            verify(failure).handleErrorMessage("Offers that could not be removed: " + offer.getId());
            assertEquals(OpenOffer.State.CANCELED, offer.getState());
            assertTrue(manager.getObservableList().contains(offer));

            manager.removeAllOpenOffers(success, failure);
            verify(offerBookService, times(2)).removeOffer(eq(offer.getOffer().getOfferPayload()), any(), any());
            verify(success, never()).run();
        } finally {
            HavenoUtils.openOfferManager = originalManager;
        }
    }

    @Test
    public void testBulkRemovalWaitsForLocalCancellation() {
        P2PService p2PService = mock(P2PService.class);
        when(p2PService.isBootstrapped()).thenReturn(true);
        OfferBookService offerBookService = mock(OfferBookService.class);
        XmrWalletService walletService = mock(XmrWalletService.class);
        when(walletService.getWalletLock()).thenReturn(new Object());
        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        ArrayDeque<Runnable> cancellations = new ArrayDeque<>();
        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class);
             MockedStatic<ThreadUtils> threadUtils = mockStatic(ThreadUtils.class)) {
            OpenOfferManager manager = createOfferManager(p2PService, offerBookService,
                    mock(XmrConnectionService.class), walletService);
            OpenOffer offer = new OpenOffer(make(btcUsdOffer));
            offer.setState(OpenOffer.State.AVAILABLE);
            manager.getObservableList().add(offer);
            Runnable success = mock(Runnable.class);
            ErrorMessageHandler failure = mock(ErrorMessageHandler.class);
            ArgumentCaptor<ResultHandler> removed = ArgumentCaptor.forClass(ResultHandler.class);
            ArgumentCaptor<Runnable> drain = ArgumentCaptor.forClass(Runnable.class);
            userThread.when(() -> UserThread.runAfter(drain.capture(), anyLong(), eq(TimeUnit.MILLISECONDS)))
                    .thenReturn(mock(Timer.class));
            threadUtils.when(() -> ThreadUtils.submitToPool(any(Runnable.class))).thenAnswer(invocation -> {
                cancellations.add(invocation.getArgument(0));
                return CompletableFuture.completedFuture(null);
            });

            manager.removeAllOpenOffers(success, failure);
            verify(offerBookService).removeOffer(any(), removed.capture(), any());
            removed.getValue().handleResult();
            assertTrue(drain.getAllValues().isEmpty());
            verify(success, never()).run();
            cancellations.remove().run();
            assertTrue(manager.getObservableList().isEmpty());
            drain.getValue().run();
            verify(success).run();
            verify(failure, never()).handleErrorMessage(anyString());
        } finally {
            HavenoUtils.openOfferManager = originalManager;
        }
    }

    @Test
    public void testBulkRemovalRequiresNetworkOnlyBeforeWalletReplacement() {
        OfferBookService offerBookService = mock(OfferBookService.class);
        XmrWalletService walletService = mock(XmrWalletService.class);
        when(walletService.getWalletLock()).thenReturn(new Object());
        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        ArrayDeque<Runnable> cancellations = new ArrayDeque<>();
        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class);
             MockedStatic<ThreadUtils> threadUtils = mockStatic(ThreadUtils.class)) {
            OpenOfferManager manager = createOfferManager(mock(P2PService.class), offerBookService,
                    mock(XmrConnectionService.class), walletService);
            OpenOffer offer = new OpenOffer(make(btcUsdOffer));
            offer.setState(OpenOffer.State.AVAILABLE);
            manager.getObservableList().add(offer);
            Runnable success = mock(Runnable.class);
            ErrorMessageHandler failure = mock(ErrorMessageHandler.class);
            ArgumentCaptor<Runnable> drain = ArgumentCaptor.forClass(Runnable.class);
            userThread.when(() -> UserThread.runAfter(drain.capture(), anyLong(), eq(TimeUnit.MILLISECONDS)))
                    .thenReturn(mock(Timer.class));
            threadUtils.when(() -> ThreadUtils.submitToPool(any(Runnable.class))).thenAnswer(invocation -> {
                cancellations.add(invocation.getArgument(0));
                return CompletableFuture.completedFuture(null);
            });

            manager.removeAllOpenOffers(success, failure);
            verify(failure).handleErrorMessage("Cannot remove published offers before the P2P network is ready");
            verify(success, never()).run();
            assertEquals(OpenOffer.State.AVAILABLE, offer.getState());
            assertTrue(cancellations.isEmpty());

            manager.removeAllOpenOffers(success);
            cancellations.remove().run();
            drain.getValue().run();
            verify(success).run();
            assertTrue(manager.getObservableList().isEmpty());
            verify(offerBookService, never()).removeOffer(any(), any(), any());
        } finally {
            HavenoUtils.openOfferManager = originalManager;
        }
    }

    @Test
    public void testOfferBookReportsNetworkNotReadyThroughHandlers(@TempDir Path storageDir) {
        P2PService p2PService = mock(P2PService.class);
        XmrConnectionService connectionService = mock(XmrConnectionService.class);
        when(connectionService.getKeyImagePoller()).thenReturn(mock(XmrKeyImagePoller.class));
        OfferBookService service = new OfferBookService(p2PService, null, filterManager, connectionService,
                mock(ArbitratorManager.class), mock(User.class), storageDir.toFile(), false);
        Offer offer = make(btcUsdOffer);
        ResultHandler success = mock(ResultHandler.class);
        ErrorMessageHandler failure = mock(ErrorMessageHandler.class);
        when(p2PService.addProtectedStorageEntry(any())).thenThrow(new NetworkNotReadyException());
        when(p2PService.refreshTTL(any())).thenThrow(new NetworkNotReadyException());
        when(p2PService.removeData(any())).thenThrow(new NetworkNotReadyException());

        service.addOffer(offer, success, failure);
        service.refreshTTL(offer.getOfferPayload(), success, failure);
        service.removeOffer(offer.getOfferPayload(), success, failure);
        service.removeOfferAtShutDown(offer.getOfferPayload());
        verify(success, never()).handleResult();
        verify(failure, times(3)).handleErrorMessage(anyString());
    }

    @Test
    public void testStartEditOfferForActiveOffer() {
        P2PService p2PService = mock(P2PService.class);
        OfferBookService offerBookService = mock(OfferBookService.class);
        XmrConnectionService xmrConnectionService = mock(XmrConnectionService.class);

        when(p2PService.getPeerManager()).thenReturn(mock(PeerManager.class));

        final OpenOfferManager manager = new OpenOfferManager(coreContext,
                null,
                null,
                p2PService,
                xmrConnectionService,
                null,
                null,
                null,
                offerBookService,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                persistenceManager,
                signedOfferPersistenceManager,
                null);

        AtomicBoolean startEditOfferSuccessful = new AtomicBoolean(false);


        doAnswer(invocation -> {
            ((ResultHandler) invocation.getArgument(1)).handleResult();
            return null;
        }).when(offerBookService).deactivateOffer(any(OfferPayload.class), any(ResultHandler.class), any(ErrorMessageHandler.class));

        final OpenOffer openOffer = new OpenOffer(make(btcUsdOffer));
        openOffer.setState(OpenOffer.State.AVAILABLE);

        ResultHandler resultHandler = () -> startEditOfferSuccessful.set(true);

        manager.editOpenOfferStart(openOffer, resultHandler, null);

        verify(offerBookService, times(1)).deactivateOffer(any(OfferPayload.class), any(ResultHandler.class), any(ErrorMessageHandler.class));

        assertTrue(startEditOfferSuccessful.get());
    }

    @Test
    public void testStartEditOfferForDeactivatedOffer() {
        P2PService p2PService = mock(P2PService.class);
        OfferBookService offerBookService = mock(OfferBookService.class);
        XmrConnectionService xmrConnectionService = mock(XmrConnectionService.class);
        when(p2PService.getPeerManager()).thenReturn(mock(PeerManager.class));

        final OpenOfferManager manager = new OpenOfferManager(coreContext,
                null,
                null,
                p2PService,
                xmrConnectionService,
                null,
                null,
                null,
                offerBookService,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                persistenceManager,
                signedOfferPersistenceManager,
                null);

        AtomicBoolean startEditOfferSuccessful = new AtomicBoolean(false);

        ResultHandler resultHandler = () -> startEditOfferSuccessful.set(true);

        final OpenOffer openOffer = new OpenOffer(make(btcUsdOffer));
        openOffer.setState(OpenOffer.State.DEACTIVATED);

        manager.editOpenOfferStart(openOffer, resultHandler, null);
        assertTrue(startEditOfferSuccessful.get());

    }

    @Test
    public void testStartEditOfferForOfferThatIsCurrentlyEdited() {
        P2PService p2PService = mock(P2PService.class);
        OfferBookService offerBookService = mock(OfferBookService.class);
        XmrConnectionService xmrConnectionService = mock(XmrConnectionService.class);

        when(p2PService.getPeerManager()).thenReturn(mock(PeerManager.class));


        final OpenOfferManager manager = new OpenOfferManager(coreContext,
                null,
                null,
                p2PService,
                xmrConnectionService,
                null,
                null,
                null,
                offerBookService,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                persistenceManager,
                signedOfferPersistenceManager,
                null);

        AtomicBoolean startEditOfferSuccessful = new AtomicBoolean(false);

        ResultHandler resultHandler = () -> startEditOfferSuccessful.set(true);

        final OpenOffer openOffer = new OpenOffer(make(btcUsdOffer));
        openOffer.setState(OpenOffer.State.DEACTIVATED);

        manager.editOpenOfferStart(openOffer, resultHandler, null);
        assertTrue(startEditOfferSuccessful.get());

        startEditOfferSuccessful.set(false);

        manager.editOpenOfferStart(openOffer, resultHandler, null);
        assertTrue(startEditOfferSuccessful.get());
    }

    @Test
    public void testStartEditOfferClearsEditStateOnSynchronousDeactivateException() {
        P2PService p2PService = mock(P2PService.class);
        OfferBookService offerBookService = mock(OfferBookService.class);
        XmrConnectionService xmrConnectionService = mock(XmrConnectionService.class);

        when(p2PService.getPeerManager()).thenReturn(mock(PeerManager.class));

        final OpenOfferManager manager = new OpenOfferManager(coreContext,
                null,
                null,
                p2PService,
                xmrConnectionService,
                null,
                null,
                null,
                offerBookService,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                persistenceManager,
                signedOfferPersistenceManager,
                null);

        final OpenOffer openOffer = new OpenOffer(make(btcUsdOffer));
        openOffer.setState(OpenOffer.State.AVAILABLE);

        doThrow(new NetworkNotReadyException())
                .when(offerBookService).deactivateOffer(any(OfferPayload.class), any(ResultHandler.class), any(ErrorMessageHandler.class));

        AtomicBoolean firstEditErrorHandled = new AtomicBoolean(false);
        manager.editOpenOfferStart(openOffer, () -> {
        }, errorMessage -> firstEditErrorHandled.set(true));
        assertTrue(firstEditErrorHandled.get());

        doAnswer(invocation -> {
            ((ResultHandler) invocation.getArgument(1)).handleResult();
            return null;
        }).when(offerBookService).deactivateOffer(any(OfferPayload.class), any(ResultHandler.class), any(ErrorMessageHandler.class));

        AtomicBoolean secondEditSuccessful = new AtomicBoolean(false);
        manager.editOpenOfferStart(openOffer, () -> secondEditSuccessful.set(true), null);
        assertTrue(secondEditSuccessful.get());
        verify(offerBookService, times(2)).deactivateOffer(any(OfferPayload.class), any(ResultHandler.class), any(ErrorMessageHandler.class));
    }

    @Test
    public void testMarketBasedOfferPlacementRequiresCurrentPriceAndValidMargin() throws Exception {
        XmrWalletService walletService = mock(XmrWalletService.class);
        PriceFeedService priceFeedService = mock(PriceFeedService.class);
        long staleTimestamp = System.currentTimeMillis() - MarketPrice.MARKET_PRICE_MAX_AGE_MS;
        when(priceFeedService.getMarketPrice("USD")).thenReturn(new MarketPrice("USD", 100, staleTimestamp, true));
        var marketOffer = btcUsdOffer.but(with(OfferMaker.id, "market"), with(OfferMaker.price, 0L), with(OfferMaker.useMarketBasedPrice, true));
        Offer offer = make(marketOffer);
        offer.setPriceFeedService(priceFeedService);

        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        try {
            OpenOfferManager manager = createOfferManager(mock(P2PService.class), mock(OfferBookService.class), mock(XmrConnectionService.class), walletService);
            OpenOffer source = new OpenOffer(make(btcUsdOffer));
            manager.getObservableList().add(source);

            assertEquals(Offer.PRICE_NOT_AVAILABLE_MSG, placeOfferAndGetError(manager, offer, null));
            assertEquals(Offer.PRICE_NOT_AVAILABLE_MSG, placeOfferAndGetError(manager, offer, source.getId()));

            Offer invalidOffer = make(marketOffer.but(with(OfferMaker.marketPriceMargin, 1d)));
            invalidOffer.setPriceFeedService(priceFeedService);
            assertEquals("Market price margin must be within 100% and keep the price positive but was 100.0%",
                    placeOfferAndGetError(manager, invalidOffer, source.getId()));
            assertEquals(List.of(source), manager.getOpenOffers());
            verify(walletService, never()).cloneAddressEntries(anyString(), anyString());

            when(priceFeedService.getMarketPrice("USD")).thenReturn(new MarketPrice("USD", 100, System.currentTimeMillis(), true));
            assertEquals("Source offer not found to clone, offerId=missing.", placeOfferAndGetError(manager, offer, "missing"));
        } finally {
            HavenoUtils.openOfferManager = originalManager;
        }
    }

    @Test
    public void testClonedOfferIsValidatedBeforeItIsAdded() throws Exception {
        persistenceManager = spy(persistenceManager);
        User user = mock(User.class);
        AccountAgeWitnessService witnessService = mock(AccountAgeWitnessService.class);
        XmrWalletService walletService = mock(XmrWalletService.class);
        PriceFeedService priceFeedService = mock(PriceFeedService.class);
        when(priceFeedService.getMarketPrice("BTC")).thenReturn(new MarketPrice("BTC", 0.00000001, System.currentTimeMillis(), true));
        Offer offer = spy(make(btcUsdOffer.but(with(OfferMaker.id, "clone"), with(OfferMaker.amount, 100000000000L), with(OfferMaker.minAmount, 100000000000L),
                with(OfferMaker.counterCurrencyCode, "BTC"), with(OfferMaker.useMarketBasedPrice, true), with(OfferMaker.price, 0L))));
        offer.setPriceFeedService(priceFeedService);
        doReturn(0.15).when(offer).getBuyerSecurityDepositPct();
        doReturn(0.15).when(offer).getSellerSecurityDepositPct();
        doReturn(new Date()).when(offer).getDate();
        doReturn(mock(PubKeyRing.class)).when(offer).getPubKeyRing();
        doReturn("1").when(offer).getVersionNr();
        doReturn(1L).when(offer).getMaxTradePeriod();
        when(user.getPaymentAccount(any())).thenReturn(mock(PaymentAccount.class));
        when(witnessService.getMyTradeLimit(any(), any(), any(), anyBoolean())).thenReturn(Long.MAX_VALUE);

        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        try {
            HavenoUtils.tradeManager = mock(TradeManager.class);
            OpenOfferManager manager = new OpenOfferManager(coreContext, null, user, mock(P2PService.class), mock(XmrConnectionService.class), null, walletService, null, mock(OfferBookService.class),
                    mock(ClosedTradableManager.class), null, null, null, null, null, null, null, persistenceManager, signedOfferPersistenceManager, witnessService);
            OpenOffer source = new OpenOffer(make(btcUsdOffer));
            manager.getObservableList().add(source);

            // clone of a pending offer is refused without a max trade limit
            assertEquals("Failed to validate offer: MaxTradeLimit must be positive. MaxTradeLimit=0", placeOfferAndGetError(manager, offer, source.getId()));

            // the minimum payment must be at least one satoshi at the current price
            doReturn(offer.getAmount()).when(offer).getMaxTradeLimit();
            assertEquals("Failed to validate offer: Minimum payment amount must be positive at the current price", placeOfferAndGetError(manager, offer, source.getId()));

            // extra info is limited, which the arbitrator signature does not cover
            when(priceFeedService.getMarketPrice("BTC")).thenReturn(new MarketPrice("BTC", 0.00000010, System.currentTimeMillis(), true));
            doReturn("x".repeat(Restrictions.getMaxExtraInfoLength() + 1)).when(offer).getOfferExtraInfo();
            assertEquals("Failed to validate offer: Extra info is too long. Max length is " + Restrictions.getMaxExtraInfoLength(), placeOfferAndGetError(manager, offer, source.getId()));
            assertEquals(List.of(source), manager.getOpenOffers());
            verify(walletService, never()).cloneAddressEntries(anyString(), anyString());

            // valid clone is added
            doReturn("x".repeat(Restrictions.getMaxExtraInfoLength())).when(offer).getOfferExtraInfo();
            assertNull(placeOfferAndGetError(manager, offer, source.getId()));
            assertSame(offer, manager.getOpenOffer(offer.getId()).orElseThrow().getOffer());
            verify(persistenceManager).requestPersistence();
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.openOfferManager = originalManager;
        }
    }

    private String placeOfferAndGetError(OpenOfferManager manager, Offer offer, String sourceOfferId) throws Exception {
        CompletableFuture<String> errorMessage = new CompletableFuture<>();
        manager.placeOffer(offer, false, 0, false, false, sourceOfferId, transaction -> errorMessage.complete(null), errorMessage::complete);
        return errorMessage.get(10, TimeUnit.SECONDS);
    }

    @Test
    public void testRemoveAllOpenOffersCancelsReservedOffer() {
        assertRemoveAllOpenOffersCancelsTradeOwnedOffer(OpenOffer.State.RESERVED);
    }

    @Test
    public void testRemoveAllOpenOffersCancelsRestoredTradeOwnedOffer() {
        assertRemoveAllOpenOffersCancelsTradeOwnedOffer(OpenOffer.State.AVAILABLE);
    }

    private void assertRemoveAllOpenOffersCancelsTradeOwnedOffer(OpenOffer.State initialState) {
        P2PService p2PService = mock(P2PService.class);
        OfferBookService offerBookService = mock(OfferBookService.class);
        XmrConnectionService xmrConnectionService = mock(XmrConnectionService.class);
        TradeManager tradeManager = mock(TradeManager.class);
        Trade trade = mock(Trade.class);
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        OpenOfferManager originalOpenOfferManager = HavenoUtils.openOfferManager;

        when(p2PService.isBootstrapped()).thenReturn(true);
        when(trade.isMaker()).thenReturn(true);
        doAnswer(invocation -> {
            ((ErrorMessageHandler) invocation.getArgument(2)).handleErrorMessage("Network unavailable");
            return null;
        }).when(offerBookService).removeOffer(any(OfferPayload.class), any(ResultHandler.class), any(ErrorMessageHandler.class));

        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
            HavenoUtils.tradeManager = tradeManager;
            OpenOfferManager manager = new OpenOfferManager(coreContext,
                    null,
                    null,
                    p2PService,
                    xmrConnectionService,
                    null,
                    null,
                    null,
                    offerBookService,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    persistenceManager,
                    signedOfferPersistenceManager,
                    null);
            OpenOffer openOffer = new OpenOffer(make(btcUsdOffer));
            openOffer.setState(initialState);
            manager.getObservableList().add(openOffer);
            when(tradeManager.getOpenTrade(openOffer.getId())).thenReturn(Optional.of(trade));

            AtomicBoolean cancelRejected = new AtomicBoolean(false);
            manager.removeOpenOffer(openOffer, null, errorMessage -> cancelRejected.set(true));
            assertTrue(cancelRejected.get());
            assertEquals(initialState, openOffer.getState());

            ErrorMessageHandler failure = mock(ErrorMessageHandler.class);
            ArgumentCaptor<Runnable> drain = ArgumentCaptor.forClass(Runnable.class);
            userThread.when(() -> UserThread.runAfter(drain.capture(), anyLong(), eq(TimeUnit.MILLISECONDS)))
                    .thenReturn(mock(Timer.class));

            manager.removeAllOpenOffers(null, failure);
            drain.getValue().run();
            verify(failure).handleErrorMessage("Offers that could not be removed: " + openOffer.getId());
            assertEquals(OpenOffer.State.CANCELED, openOffer.getState());
            verify(offerBookService).removeOffer(any(OfferPayload.class), any(ResultHandler.class), any(ErrorMessageHandler.class));

            manager.unreserveOpenOffer(openOffer);
            assertEquals(OpenOffer.State.CANCELED, openOffer.getState());
            assertFalse(manager.reserveOpenOffer(openOffer));
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.openOfferManager = originalOpenOfferManager;
        }
    }

    @Test
    public void testUnreserveCancelsOfferWithSpentInputs() {
        assertUnreserveOpenOfferState(OpenOffer.State.RESERVED, true, OpenOffer.State.CANCELED);
    }

    @Test
    public void testUnreserveCancelsRestoredOfferWithSpentInputs() {
        assertUnreserveOpenOfferState(OpenOffer.State.AVAILABLE, true, OpenOffer.State.CANCELED);
    }

    @Test
    public void testUnreserveMakesUnspentOfferAvailable() {
        assertUnreserveOpenOfferState(OpenOffer.State.RESERVED, false, OpenOffer.State.AVAILABLE);
    }

    @Test
    public void testUnreserveMakesOfferWithUnknownSpentStatusAvailable() {
        assertUnreserveOpenOfferState(OpenOffer.State.RESERVED, null, OpenOffer.State.AVAILABLE);
    }

    private void assertUnreserveOpenOfferState(OpenOffer.State initialState, Boolean spent, OpenOffer.State expectedState) {
        P2PService p2PService = mock(P2PService.class);
        OfferBookService offerBookService = mock(OfferBookService.class);
        XmrConnectionService xmrConnectionService = mock(XmrConnectionService.class);
        XmrKeyImagePoller keyImagePoller = mock(XmrKeyImagePoller.class);
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        OpenOfferManager originalOpenOfferManager = HavenoUtils.openOfferManager;

        when(p2PService.isBootstrapped()).thenReturn(true);
        when(xmrConnectionService.getKeyImagePoller()).thenReturn(keyImagePoller);
        when(keyImagePoller.isSpent("unspent")).thenReturn(false);
        when(keyImagePoller.isSpent("reserve")).thenReturn(spent);
        doAnswer(invocation -> {
            ErrorMessageHandler errorMessageHandler = invocation.getArgument(2);
            if (errorMessageHandler != null) errorMessageHandler.handleErrorMessage("Network unavailable");
            return null;
        }).when(offerBookService).removeOffer(any(OfferPayload.class), any(), any());

        try {
            HavenoUtils.tradeManager = null;
            OpenOfferManager manager = createOfferManager(p2PService, offerBookService, xmrConnectionService);
            OpenOffer openOffer = new OpenOffer(make(btcUsdOffer));
            openOffer.getOffer().getOfferPayload().setReserveTxKeyImages(List.of("unspent", "reserve"));
            openOffer.setState(initialState);
            manager.getObservableList().add(openOffer);

            manager.unreserveOpenOffer(openOffer);

            assertEquals(expectedState, openOffer.getState());
            if (expectedState == OpenOffer.State.CANCELED) {
                verify(offerBookService).removeOffer(any(OfferPayload.class), any(), any());
                assertFalse(manager.reserveOpenOffer(openOffer));
                manager.unreserveOpenOffer(openOffer);
                assertEquals(OpenOffer.State.CANCELED, openOffer.getState());
            }
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.openOfferManager = originalOpenOfferManager;
        }
    }

    @Test
    public void testSpentRecheckCancelsOfferAfterTradeUnregistered() {
        assertSpentRecheckAfterOwnershipRelease(false);
    }

    @Test
    public void testSpentRecheckPreservesNewTradeReservation() {
        assertSpentRecheckAfterOwnershipRelease(true);
    }

    private void assertSpentRecheckAfterOwnershipRelease(boolean reserveAgain) {
        P2PService p2PService = mock(P2PService.class);
        OfferBookService offerBookService = mock(OfferBookService.class);
        XmrConnectionService xmrConnectionService = mock(XmrConnectionService.class);
        XmrKeyImagePoller keyImagePoller = mock(XmrKeyImagePoller.class);
        TradeManager tradeManager = mock(TradeManager.class);
        Trade trade = mock(Trade.class);
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        OpenOfferManager originalOpenOfferManager = HavenoUtils.openOfferManager;

        when(p2PService.isBootstrapped()).thenReturn(true);
        when(xmrConnectionService.getKeyImagePoller()).thenReturn(keyImagePoller);
        when(keyImagePoller.isSpent("reserve")).thenReturn(false);
        when(trade.isMaker()).thenReturn(true);

        try {
            HavenoUtils.tradeManager = tradeManager;
            OpenOfferManager manager = createOfferManager(p2PService, offerBookService, xmrConnectionService);
            OpenOffer openOffer = new OpenOffer(make(btcUsdOffer));
            openOffer.getOffer().getOfferPayload().setReserveTxKeyImages(List.of("reserve"));
            openOffer.setState(OpenOffer.State.RESERVED);
            manager.getObservableList().add(openOffer);
            when(tradeManager.getOpenTrade(openOffer.getId())).thenReturn(Optional.of(trade));

            manager.unreserveOpenOffer(openOffer);
            assertEquals(OpenOffer.State.AVAILABLE, openOffer.getState());

            when(keyImagePoller.isSpent("reserve")).thenReturn(true);
            manager.removeOpenOfferIfSpent(openOffer);
            assertEquals(OpenOffer.State.AVAILABLE, openOffer.getState());
            verify(offerBookService, never()).removeOffer(any(), any(), any());

            when(tradeManager.getOpenTrade(openOffer.getId())).thenReturn(Optional.empty());
            if (reserveAgain) assertTrue(manager.reserveOpenOffer(openOffer));
            manager.removeOpenOfferIfSpent(openOffer);
            if (reserveAgain) {
                assertEquals(OpenOffer.State.RESERVED, openOffer.getState());
                verify(offerBookService, never()).removeOffer(any(), any(), any());
            } else {
                assertEquals(OpenOffer.State.CANCELED, openOffer.getState());
                verify(offerBookService).removeOffer(any(), any(), any());
            }
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.openOfferManager = originalOpenOfferManager;
        }
    }

    @Test
    public void testInitializePublishedMakerTradeClosesRestoredOffersWithoutWallet() {
        assertInitializeRestoredMakerOffer(Trade.State.DEPOSIT_TXS_SEEN_IN_NETWORK, false, true, OpenOffer.State.CLOSED);
    }

    @Test
    public void testInitializePublishedMakerTradeClosesRestoredOffersWhenNetworkNotReady() {
        assertInitializeRestoredMakerOffer(Trade.State.DEPOSIT_TXS_SEEN_IN_NETWORK, false, false, OpenOffer.State.CLOSED);
    }

    @Test
    public void testInitializeCompletedMakerTradeClosesRestoredOffers() {
        assertInitializeRestoredMakerOffer(Trade.State.DEPOSIT_TXS_SEEN_IN_NETWORK, true, true, OpenOffer.State.CLOSED);
    }

    @Test
    public void testInitializeUnfundedMakerTradePreservesRestoredOffers() {
        assertInitializeRestoredMakerOffer(Trade.State.MULTISIG_COMPLETED, false, true, OpenOffer.State.AVAILABLE);
    }

    @Test
    public void testInitializeFailedDepositMakerTradePreservesRestoredOffers() {
        assertInitializeRestoredMakerOffer(Trade.State.PUBLISH_DEPOSIT_TX_REQUEST_FAILED, false, true, OpenOffer.State.AVAILABLE);
    }

    private void assertInitializeRestoredMakerOffer(Trade.State tradeState, boolean completed, boolean networkReady, OpenOffer.State expectedState) {
        P2PService p2PService = mock(P2PService.class);
        OfferBookService offerBookService = mock(OfferBookService.class);
        XmrConnectionService xmrConnectionService = mock(XmrConnectionService.class);
        XmrWalletService xmrWalletService = mock(XmrWalletService.class);
        TradeManager tradeManager = mock(TradeManager.class);
        ProcessModelServiceProvider serviceProvider = mock(ProcessModelServiceProvider.class);
        ArbitratorManager arbitratorManager = mock(ArbitratorManager.class);
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        OpenOfferManager originalOpenOfferManager = HavenoUtils.openOfferManager;

        when(p2PService.isBootstrapped()).thenReturn(networkReady);
        when(xmrWalletService.getXmrConnectionService()).thenReturn(xmrConnectionService);
        when(xmrConnectionService.getKeyImagePoller()).thenReturn(mock(XmrKeyImagePoller.class));
        when(serviceProvider.getArbitratorManager()).thenReturn(arbitratorManager);
        if (!networkReady) {
            doThrow(new NetworkNotReadyException()).when(offerBookService).removeOffer(any(), any(), any());
        }

        try {
            HavenoUtils.tradeManager = tradeManager;
            OpenOfferManager manager = createOfferManager(p2PService, offerBookService, xmrConnectionService, xmrWalletService);
            when(serviceProvider.getOpenOfferManager()).thenReturn(manager);

            OpenOffer openOffer = new OpenOffer(make(btcUsdOffer));
            openOffer.getOffer().getOfferPayload().setReserveTxKeyImages(List.of("reserve"));
            openOffer.setState(OpenOffer.State.AVAILABLE);
            OpenOffer clonedOffer = new OpenOffer(make(btcUsdOffer.but(with(OfferMaker.id, "clone"))), 0, openOffer);
            clonedOffer.getOffer().getOfferPayload().setReserveTxKeyImages(List.of("reserve"));
            OpenOffer unrelatedOffer = new OpenOffer(make(btcUsdOffer.but(with(OfferMaker.id, "unrelated"))));
            unrelatedOffer.setState(OpenOffer.State.AVAILABLE);
            manager.getObservableList().addAll(openOffer, clonedOffer, unrelatedOffer);

            Offer offer = openOffer.getOffer();
            ProcessModel processModel = new ProcessModel(offer.getId(), "account", null);
            processModel.applyTransient(serviceProvider, tradeManager, offer);
            Trade trade = new BuyerAsMakerTrade(offer, offer.getAmount(), offer.getPrice().getValue(),
                    xmrWalletService, processModel, "restored-maker", null, null, null, null);
            trade.getMaker().setDepositTxHash("maker-deposit");
            trade.getTaker().setDepositTxHash("taker-deposit");
            trade.setState(tradeState);
            if (completed) {
                trade.setPayoutState(Trade.PayoutState.PAYOUT_FINALIZED);
                trade.setCompleted(true);
            }
            when(tradeManager.getOpenTrade(offer.getId())).thenReturn(completed ? Optional.empty() : Optional.of(trade));

            if (trade.isDepositRequested() && !completed) {
                RuntimeException error = assertThrows(RuntimeException.class, () -> trade.initialize(serviceProvider));
                assertTrue(error.getMessage().startsWith("Missing trade wallet"));
            } else {
                trade.initialize(serviceProvider);
            }

            assertEquals(expectedState, openOffer.getState());
            assertEquals(expectedState, clonedOffer.getState());
            assertEquals(OpenOffer.State.AVAILABLE, unrelatedOffer.getState());
            assertTrue(manager.getOpenOffer(unrelatedOffer.getId()).isPresent());
            if (expectedState == OpenOffer.State.CLOSED) {
                assertTrue(manager.getOpenOffer(offer.getId()).isEmpty());
                assertTrue(manager.getOpenOffer(clonedOffer.getId()).isEmpty());
                assertFalse(manager.reserveOpenOffer(openOffer));
                verify(offerBookService, times(2)).removeOffer(any(), any(), any());
                verify(xmrWalletService).resetAddressEntriesForOpenOffer(offer.getId());
                verify(xmrWalletService).resetAddressEntriesForOpenOffer(clonedOffer.getId());
            } else {
                assertTrue(manager.getOpenOffer(offer.getId()).isPresent());
                assertTrue(manager.getOpenOffer(clonedOffer.getId()).isPresent());
                verify(offerBookService, never()).removeOffer(any(), any(), any());
            }
            verify(xmrWalletService, never()).thawOutputs(any());
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.openOfferManager = originalOpenOfferManager;
        }
    }

    @Test
    public void testOfferIsCanceledWhenExactFundsCannotBeReserved() throws Exception {
        XmrWalletService walletService = mock(XmrWalletService.class);
        assertEquals(OpenOffer.State.CANCELED, processPendingOffer(walletService, BigInteger.ZERO, "tx not possible"));
        verify(walletService, never()).createTx(any(MoneroTxConfig.class));
    }

    @Test
    public void testOfferIsCanceledWhenFundsCanBeNeitherSplitNorReserved() throws Exception {
        assertEquals(OpenOffer.State.CANCELED, processPendingOffer(mock(XmrWalletService.class), BigInteger.ONE, "tx not possible"));
    }

    @Test
    public void testOfferStaysPendingWhenReservingFailsForAnotherReason() throws Exception {
        XmrWalletService walletService = mock(XmrWalletService.class);
        assertEquals(OpenOffer.State.PENDING, processPendingOffer(walletService, BigInteger.ZERO, "Failed to get height"));
        verify(walletService, never()).createTx(any(MoneroTxConfig.class));
    }

    @Test
    public void testOfferWithoutExactReserveIsCanceledWhenFundsCannotBeReserved() throws Exception {
        assertEquals(OpenOffer.State.CANCELED, processPendingOffer(mock(XmrWalletService.class), BigInteger.ZERO, "tx not possible", false, null));
    }

    @Test
    public void testFailedReservationReleasesFrozenSplitOutput() throws Exception {
        MoneroTxWallet splitOutputTx = new MoneroTxWallet().setHash("split").setIsLocked(false);
        assertEquals(OpenOffer.State.CANCELED, processPendingOffer(mock(XmrWalletService.class), BigInteger.ZERO, "tx not possible", true, splitOutputTx));
        assertFalse(splitOutputTx.getOutputsWallet().get(0).isFrozen());
    }

    @Test
    public void testRecoverableReservationFailureKeepsSplitOutputReserved() throws Exception {
        MoneroTxWallet splitOutputTx = new MoneroTxWallet().setHash("split").setIsLocked(false);
        assertEquals(OpenOffer.State.PENDING, processPendingOffer(mock(XmrWalletService.class), BigInteger.ZERO, "Failed to get height", true, splitOutputTx));
        assertTrue(splitOutputTx.getOutputsWallet().get(0).isFrozen());
    }

    @Test
    public void testLockedSplitOutputWaitsEvenWhenOtherFundsExactlyCoverOffer() throws Exception {
        MoneroTxWallet splitOutputTx = new MoneroTxWallet().setHash("split").setIsLocked(true);
        BigInteger amountNeeded = make(btcUsdOffer.but(with(OfferMaker.amount, 100000000000L), with(OfferMaker.minAmount, 100000000000L), with(OfferMaker.price, 20000000000L))).getAmountNeeded();
        assertEquals(OpenOffer.State.PENDING, processPendingOffer(mock(XmrWalletService.class), amountNeeded, "tx not possible", true, splitOutputTx));
        assertTrue(splitOutputTx.getOutputsWallet().get(0).isFrozen());
    }

    @Test
    public void testFailedSplitOutputTxIsReplaced() throws Exception {
        XmrWalletService walletService = mock(XmrWalletService.class);
        MoneroTxWallet splitOutputTx = new MoneroTxWallet().setHash("split").setIsLocked(true).setIsFailed(true); // a failed tx stays locked
        assertEquals(OpenOffer.State.PENDING, processPendingOffer(walletService, BigInteger.ONE, "Failed to get height", true, splitOutputTx));
        verify(walletService).createTx(any(MoneroTxConfig.class));
    }

    @Test
    public void testFailedTxIsNotScheduledToFundOffer() throws Exception {
        XmrWalletService walletService = mock(XmrWalletService.class);
        OpenOffer openOffer = new OpenOffer(make(btcUsdOffer.but(with(OfferMaker.amount, 100000000000L), with(OfferMaker.minAmount, 100000000000L), with(OfferMaker.price, 20000000000L))), 0, false);
        MoneroTxWallet failedTx = new MoneroTxWallet().setHash("failed").setIsConfirmed(false).setIsFailed(true);
        when(walletService.getTxs()).thenReturn(List.of(failedTx));
        when(walletService.getTxs(false)).thenCallRealMethod();
        when(walletService.getAmountSentToSelf(failedTx)).thenReturn(openOffer.getOffer().getAmountNeeded()); // a failed tx keeps its destinations
        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        try {
            OpenOfferManager manager = createOfferManager(mock(P2PService.class), mock(OfferBookService.class), mock(XmrConnectionService.class), walletService);
            var schedule = OpenOfferManager.class.getDeclaredMethod("scheduleWithEarliestTxs", List.class, OpenOffer.class);
            schedule.setAccessible(true);
            InvocationTargetException e = assertThrows(InvocationTargetException.class, () -> schedule.invoke(manager, List.of(openOffer), openOffer));
            assertTrue(e.getCause().getMessage().contains("Not enough funds"));
            assertNull(openOffer.getScheduledTxHashes());
        } finally {
            HavenoUtils.openOfferManager = originalManager;
        }
    }

    @Test
    public void testScheduledSelfTransferCanFundItsCloneGroupWhenConfirmed() throws Exception {
        XmrWalletService walletService = mock(XmrWalletService.class);
        OpenOffer openOffer = new OpenOffer(make(btcUsdOffer), 0, true);
        OpenOffer clone = new OpenOffer(make(btcUsdOffer.but(with(OfferMaker.id, "clone"))), 0, true, openOffer.getGroupId());
        List<OpenOffer> offers = List.of(openOffer, clone);
        BigInteger amountNeeded = openOffer.getOffer().getAmountNeeded();
        MoneroTxWallet tx = new MoneroTxWallet().setHash("self").setIsConfirmed(false).setIsLocked(true).setIsFailed(false).setNumConfirmations(0L);
        tx.setOutgoingTransfer(new MoneroOutgoingTransfer().setTx(tx).setAccountIndex(0).setAmount(amountNeeded));
        when(walletService.getTxs(false)).thenReturn(List.of(tx));
        when(walletService.getTxs(any(MoneroTxQuery.class))).thenAnswer(invocation -> new ArrayList<>(List.of(tx)));
        when(walletService.getAmountSentToSelf(tx)).thenReturn(amountNeeded);

        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        try {
            OpenOfferManager manager = createOfferManager(mock(P2PService.class), mock(OfferBookService.class), mock(XmrConnectionService.class), walletService);
            var findFunding = OpenOfferManager.class.getDeclaredMethod("getSplitOutputFundingTx", List.class, OpenOffer.class, BigInteger.class, Integer.class);
            findFunding.setAccessible(true);
            assertNull(findFunding.invoke(manager, offers, openOffer, amountNeeded, null)); // self transfers have no incoming transfer or outputs before confirmation

            var schedule = OpenOfferManager.class.getDeclaredMethod("scheduleWithEarliestTxs", List.class, OpenOffer.class);
            schedule.setAccessible(true);
            schedule.invoke(manager, offers, openOffer);
            assertEquals(List.of(tx.getHash()), clone.getScheduledTxHashes());

            tx.setIsConfirmed(true).setNumConfirmations(1L);
            tx.setOutputs(List.of(new MoneroOutputWallet().setTx(tx).setAmount(amountNeeded).setAccountIndex(0).setIsSpent(false).setIsFrozen(false)));
            assertSame(tx, findFunding.invoke(manager, offers, openOffer, amountNeeded, null));

            clone.setGroupId("unrelated");
            assertNull(findFunding.invoke(manager, offers, openOffer, amountNeeded, null)); // another group's scheduled funds remain unavailable
        } finally {
            HavenoUtils.openOfferManager = originalManager;
        }
    }

    @Test
    public void testPostedOfferClearsScheduledTxsOfItsCloneGroup() throws Exception {
        OpenOffer openOffer = new OpenOffer(make(btcUsdOffer), 0, false);
        OpenOffer clone = new OpenOffer(make(btcUsdOffer.but(with(OfferMaker.id, "clone"))), 0, false, openOffer.getGroupId());
        for (OpenOffer offer : List.of(openOffer, clone)) {
            offer.setScheduledTxHashes(List.of("scheduled"));
            offer.setScheduledAmount("1");
        }
        List<TransactionResultHandler> postHandlers = new ArrayList<>();
        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class);
             MockedConstruction<PlaceOfferProtocol> protocols = mockConstruction(PlaceOfferProtocol.class, (protocol, context) -> postHandlers.add((TransactionResultHandler) context.arguments().get(1)))) {
            OpenOfferManager manager = createOfferManager(mock(P2PService.class), mock(OfferBookService.class), mock(XmrConnectionService.class));
            manager.getObservableList().addAll(openOffer, clone);
            var signAndPostOffer = OpenOfferManager.class.getDeclaredMethod("signAndPostOffer", OpenOffer.class, boolean.class, TransactionResultHandler.class, ErrorMessageHandler.class);
            signAndPostOffer.setAccessible(true);
            signAndPostOffer.invoke(manager, openOffer, false, (TransactionResultHandler) transaction -> {}, (ErrorMessageHandler) errorMessage -> {});
            postHandlers.get(0).handleResult(null);
            for (OpenOffer offer : List.of(openOffer, clone)) { // clones share the reserve tx
                assertNull(offer.getScheduledTxHashes());
                assertNull(offer.getScheduledAmount());
            }
        } finally {
            HavenoUtils.openOfferManager = originalManager;
        }
    }

    @Test
    public void testScheduledFundsRemainAllocatedAfterRestart() {
        XmrWalletService walletService = mock(XmrWalletService.class);
        when(walletService.getBalance()).thenReturn(BigInteger.TEN);
        PubKeyRing keys = new PubKeyRing(Sig.generateKeyPair().getPublic(), Encryption.generateKeyPair().getPublic());
        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        try {
            OpenOfferManager manager = createOfferManager(mock(P2PService.class), mock(OfferBookService.class), mock(XmrConnectionService.class), walletService);
            for (boolean scheduled : List.of(true, false)) {
                OpenOffer openOffer = new OpenOffer(make(btcUsdOffer.but(with(pubKeyRing, keys))));
                if (scheduled) {
                    openOffer.setScheduledAmount("6");
                    openOffer.setScheduledTxHashes(List.of("scheduled"));
                }
                manager.getObservableList().setAll(openOffer);
                BigInteger unallocatedBalance = manager.getUnallocatedBalance();
                assertEquals(scheduled ? BigInteger.valueOf(4) : BigInteger.TEN, unallocatedBalance);

                OpenOffer restored = (OpenOffer) OpenOffer.fromProto(openOffer.toProtoMessage().getOpenOffer());
                assertEquals(openOffer.getScheduledTxHashes(), restored.getScheduledTxHashes());
                manager.getObservableList().setAll(restored);
                assertEquals(unallocatedBalance, manager.getUnallocatedBalance());
            }
        } finally {
            HavenoUtils.openOfferManager = originalManager;
        }
    }

    @Test
    public void testUnscheduledBalanceExcludesScheduledTxs() {
        XmrWalletService walletService = mock(XmrWalletService.class);
        MoneroTxWallet scheduledTx = new MoneroTxWallet().setHash("scheduled").setIsConfirmed(true).setIsFailed(false);
        MoneroTxWallet unscheduledTx = new MoneroTxWallet().setHash("unscheduled").setIsConfirmed(true).setIsFailed(false);
        scheduledTx.setOutputs(List.of(new MoneroOutputWallet().setAmount(BigInteger.TEN).setAccountIndex(0).setIsSpent(false).setIsFrozen(false).setTx(scheduledTx)));
        unscheduledTx.setOutputs(List.of(new MoneroOutputWallet().setAmount(BigInteger.valueOf(4)).setAccountIndex(0).setIsSpent(false).setIsFrozen(false).setTx(unscheduledTx)));
        when(walletService.getTxs()).thenReturn(List.of(scheduledTx, unscheduledTx));
        when(walletService.getTxs(false)).thenCallRealMethod();
        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        try {
            OpenOfferManager manager = createOfferManager(mock(P2PService.class), mock(OfferBookService.class), mock(XmrConnectionService.class), walletService);
            OpenOffer openOffer = new OpenOffer(make(btcUsdOffer), 0, true);
            manager.getObservableList().setAll(openOffer);
            assertEquals(BigInteger.valueOf(14), manager.getUnscheduledBalance());

            // a tx which an offer is scheduled on is held in whole
            openOffer.setScheduledTxHashes(List.of(scheduledTx.getHash()));
            assertEquals(BigInteger.valueOf(4), manager.getUnscheduledBalance());
        } finally {
            HavenoUtils.openOfferManager = originalManager;
        }
    }

    @Test
    public void testScheduledTxIsDroppedIfItFails() throws Exception {
        XmrWalletService walletService = mock(XmrWalletService.class);
        User user = mock(User.class);
        AccountAgeWitnessService witnessService = mock(AccountAgeWitnessService.class);
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        OpenOfferManager originalOpenOfferManager = HavenoUtils.openOfferManager;
        Offer offer = spy(make(btcUsdOffer.but(with(OfferMaker.amount, 100000000000L), with(OfferMaker.minAmount, 100000000000L), with(OfferMaker.price, 20000000000L))));
        OpenOffer openOffer = new OpenOffer(offer, 0, false);
        OpenOffer clone = new OpenOffer(offer, 0, false, openOffer.getGroupId());
        BigInteger amountNeeded = offer.getAmountNeeded();
        BigInteger scheduledAmount = amountNeeded.multiply(BigInteger.TWO);
        MoneroTxWallet scheduledTx = new MoneroTxWallet().setHash("scheduled").setIsConfirmed(false).setIsLocked(true).setIsFailed(false);
        MoneroTxWallet remainingTx = new MoneroTxWallet().setHash("remaining").setIsConfirmed(false).setIsLocked(true).setIsFailed(false);
        openOffer.setScheduledTxHashes(List.of(scheduledTx.getHash(), remainingTx.getHash()));
        openOffer.setScheduledAmount(scheduledAmount.toString());
        clone.setScheduledTxHashes(openOffer.getScheduledTxHashes()); // clones share scheduled txs
        doReturn(amountNeeded).when(offer).getMaxTradeLimit();
        doReturn(0.15).when(offer).getBuyerSecurityDepositPct();
        doReturn(0.15).when(offer).getSellerSecurityDepositPct();
        doReturn(new Date()).when(offer).getDate();
        doReturn(mock(PubKeyRing.class)).when(offer).getPubKeyRing();
        doReturn("1").when(offer).getVersionNr();
        doReturn(1L).when(offer).getMaxTradePeriod();
        when(user.getPaymentAccount(any())).thenReturn(mock(PaymentAccount.class));
        when(witnessService.getMyTradeLimit(any(), any(), any(), anyBoolean())).thenReturn(Long.MAX_VALUE);
        when(walletService.getAvailableBalance()).thenReturn(BigInteger.ZERO); // returned inputs have been spent elsewhere
        when(walletService.getBalance()).thenReturn(scheduledAmount);
        when(walletService.getTxs(openOffer.getScheduledTxHashes())).thenReturn(List.of(scheduledTx, remainingTx));
        when(walletService.getTxs()).thenReturn(List.of(scheduledTx, remainingTx));
        when(walletService.getTxs(false)).thenCallRealMethod();
        when(walletService.getAmountSentToSelf(any())).thenReturn(amountNeeded);

        try {
            HavenoUtils.tradeManager = mock(TradeManager.class);
            OpenOfferManager manager = new OpenOfferManager(coreContext, null, user, mock(P2PService.class), mock(XmrConnectionService.class), null, walletService, null, mock(OfferBookService.class),
                    mock(ClosedTradableManager.class), null, null, null, null, null, null, null, persistenceManager, signedOfferPersistenceManager, witnessService);
            manager.getObservableList().add(openOffer);
            var processOffer = OpenOfferManager.class.getDeclaredMethod("processOffer", List.class, OpenOffer.class, Consumer.class, TransactionResultHandler.class, ErrorMessageHandler.class);
            processOffer.setAccessible(true);
            for (boolean failed : List.of(false, true)) {
                scheduledTx.setIsFailed(failed);
                CompletableFuture<String> error = new CompletableFuture<>();
                processOffer.invoke(manager, List.of(openOffer, clone), openOffer, null, (TransactionResultHandler) transaction -> error.complete(null), (ErrorMessageHandler) error::complete);
                assertNull(error.get(10, TimeUnit.SECONDS));
                assertEquals(failed ? List.of(remainingTx.getHash()) : List.of(scheduledTx.getHash(), remainingTx.getHash()), openOffer.getScheduledTxHashes());
                assertEquals(openOffer.getScheduledTxHashes(), clone.getScheduledTxHashes());
                assertEquals((failed ? amountNeeded : scheduledAmount).toString(), openOffer.getScheduledAmount());
                assertEquals(failed ? amountNeeded : BigInteger.ZERO, manager.getUnallocatedBalance());
                assertEquals(OpenOffer.State.PENDING, openOffer.getState());
            }
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.openOfferManager = originalOpenOfferManager;
        }
    }

    // process a pending offer funded with the given excess over the amount needed, which cannot pay to split and fails to reserve on the given error
    private OpenOffer.State processPendingOffer(XmrWalletService walletService, BigInteger excessBalance, String reserveError) throws Exception {
        return processPendingOffer(walletService, excessBalance, reserveError, true, null);
    }

    private OpenOffer.State processPendingOffer(XmrWalletService walletService, BigInteger excessBalance, String reserveError, boolean reserveExactAmount, MoneroTxWallet splitOutputTx) throws Exception {
        User user = mock(User.class);
        AccountAgeWitnessService witnessService = mock(AccountAgeWitnessService.class);
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        OpenOfferManager originalOpenOfferManager = HavenoUtils.openOfferManager;
        XmrWalletService originalWalletService = HavenoUtils.xmrWalletService;
        Offer offer = spy(make(btcUsdOffer.but(with(OfferMaker.amount, 100000000000L), with(OfferMaker.minAmount, 100000000000L), with(OfferMaker.price, 20000000000L))));
        OpenOffer openOffer = new OpenOffer(offer, 0, reserveExactAmount);
        BigInteger amountNeeded = offer.getAmountNeeded();
        MoneroOutputWallet splitOutput = new MoneroOutputWallet().setAmount(amountNeeded).setAccountIndex(0).setIsSpent(false).setIsFrozen(true).setKeyImage(new MoneroKeyImage("split-output"));
        boolean hasSplitOutput = splitOutputTx != null && !Boolean.TRUE.equals(splitOutputTx.isFailed()); // a failed tx has no outputs
        List<String> splitKeyImages = hasSplitOutput ? List.of("split-output") : List.of();
        CompletableFuture<Void> canceled = new CompletableFuture<>();
        if (splitOutputTx != null) {
            openOffer.setSplitOutputTxHash(splitOutputTx.getHash());
            splitOutputTx.setFee(BigInteger.ZERO);
            if (hasSplitOutput) splitOutputTx.setOutputs(List.of(splitOutput.setTx(splitOutputTx)));
            when(walletService.getTx(splitOutputTx.getHash())).thenReturn(splitOutputTx);
        }
        doReturn(amountNeeded).when(offer).getMaxTradeLimit();
        doReturn(0.15).when(offer).getBuyerSecurityDepositPct();
        doReturn(0.15).when(offer).getSellerSecurityDepositPct();
        doReturn(new Date()).when(offer).getDate();
        doReturn(mock(PubKeyRing.class)).when(offer).getPubKeyRing();
        doReturn("1").when(offer).getVersionNr();
        doReturn(1L).when(offer).getMaxTradePeriod();
        when(user.getPaymentAccount(any())).thenReturn(mock(PaymentAccount.class));
        when(witnessService.getMyTradeLimit(any(), any(), any(), anyBoolean())).thenReturn(Long.MAX_VALUE);
        when(walletService.getBalance()).thenAnswer(invocation -> amountNeeded.add(excessBalance).subtract(hasSplitOutput && splitOutput.isFrozen() ? amountNeeded : BigInteger.ZERO));
        when(walletService.getAvailableBalance()).thenAnswer(invocation -> walletService.getBalance());
        when(walletService.getWalletLock()).thenReturn(new Object());
        when(walletService.getOrCreateAddressEntry(any(), any())).thenReturn(mock(XmrAddressEntry.class));
        when(walletService.createTx(any(MoneroTxConfig.class))).thenThrow(new RuntimeException("not enough money"));
        when(walletService.getXmrConnectionService()).thenReturn(mock(XmrConnectionService.class));
        when(walletService.createReserveTx(eq(openOffer), any(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenThrow(new IllegalStateException(reserveError)); // exercise reserve cleanup without retry delays
        doAnswer(invocation -> {
            splitOutput.setIsFrozen(true);
            return null;
        }).when(walletService).freezeOutputs(splitKeyImages);
        doAnswer(invocation -> {
            if (splitKeyImages.equals(invocation.getArgument(0))) {
                splitOutput.setIsFrozen(false);
                if (openOffer.isCanceled()) canceled.complete(null);
            }
            return null;
        }).when(walletService).thawOutputs(any());

        try {
            HavenoUtils.tradeManager = mock(TradeManager.class);
            HavenoUtils.xmrWalletService = walletService;
            OpenOfferManager manager = new OpenOfferManager(coreContext, null, user, mock(P2PService.class), mock(XmrConnectionService.class), null, walletService, null, mock(OfferBookService.class),
                    mock(ClosedTradableManager.class), null, null, null, null, null, null, null, persistenceManager, signedOfferPersistenceManager, witnessService);
            manager.getObservableList().add(openOffer);
            List<OpenOffer> reserveFailures = new ArrayList<>();
            manager.setReserveFailureHandler(reserveFailures::add);
            var processOffers = OpenOfferManager.class.getDeclaredMethod("processOffers", boolean.class, TransactionResultHandler.class, ErrorMessageHandler.class);
            processOffers.setAccessible(true);
            CompletableFuture<String> error = new CompletableFuture<>();
            processOffers.invoke(manager, true, (TransactionResultHandler) transaction -> error.complete(null), (ErrorMessageHandler) error::complete);
            String errorMessage = error.get(10, TimeUnit.SECONDS);
            if (hasSplitOutput && splitOutputTx.isLocked()) {
                assertNull(errorMessage);
                verify(walletService, never()).createReserveTx(any(), any(), any(), any(), any(), any(), anyBoolean(), any());
            } else {
                assertTrue(errorMessage.contains(reserveError + " (task MakerReserveOfferFunds)"));
                verify(walletService).createReserveTx(eq(openOffer), any(), any(), any(), any(), any(), eq(reserveExactAmount), any());
            }
            OpenOffer.State state = openOffer.getState();
            if (state == OpenOffer.State.CANCELED) {
                assertEquals(List.of(openOffer), reserveFailures);
                canceled.get(5, TimeUnit.SECONDS); // wait for cancellation to release funds before restoring globals
                assertTrue(manager.getOpenOffer(openOffer.getId()).isEmpty());
                assertEquals(amountNeeded.add(excessBalance), manager.getUnallocatedBalance());
                verify(walletService, times(2)).thawOutputs(splitKeyImages);
            } else {
                assertTrue(reserveFailures.isEmpty());
                assertTrue(manager.getOpenOffer(openOffer.getId()).isPresent());
                assertEquals(excessBalance, manager.getUnallocatedBalance());
            }
            return state;
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.openOfferManager = originalOpenOfferManager;
            HavenoUtils.xmrWalletService = originalWalletService;
        }
    }

    @Test
    public void testSpentNotificationDuringUnreserveIsNotLost() throws Exception {
        P2PService p2PService = mock(P2PService.class);
        OfferBookService offerBookService = mock(OfferBookService.class);
        XmrConnectionService xmrConnectionService = mock(XmrConnectionService.class);
        XmrKeyImagePoller keyImagePoller = mock(XmrKeyImagePoller.class);
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        OpenOfferManager originalOpenOfferManager = HavenoUtils.openOfferManager;
        CountDownLatch statusRead = new CountDownLatch(1);
        CountDownLatch finishStatusRead = new CountDownLatch(1);
        CountDownLatch notificationStarted = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        when(p2PService.isBootstrapped()).thenReturn(true);
        when(xmrConnectionService.getKeyImagePoller()).thenReturn(keyImagePoller);
        when(keyImagePoller.isSpent("reserve")).thenAnswer(invocation -> {
            statusRead.countDown();
            assertTrue(finishStatusRead.await(5, TimeUnit.SECONDS));
            return false;
        });

        try {
            HavenoUtils.tradeManager = null;
            OpenOfferManager manager = createOfferManager(p2PService, offerBookService, xmrConnectionService);
            OpenOffer openOffer = new OpenOffer(make(btcUsdOffer));
            openOffer.getOffer().getOfferPayload().setReserveTxKeyImages(List.of("reserve"));
            openOffer.setState(OpenOffer.State.RESERVED);
            manager.getObservableList().add(openOffer);
            var removeOnSpent = OpenOfferManager.class.getDeclaredMethod("removeOpenOffersOnSpent", String.class);
            removeOnSpent.setAccessible(true);

            var unreserve = executor.submit(() -> manager.unreserveOpenOffer(openOffer));
            assertTrue(statusRead.await(5, TimeUnit.SECONDS));
            var notification = executor.submit(() -> {
                notificationStarted.countDown();
                removeOnSpent.invoke(manager, "reserve");
                return null;
            });
            assertTrue(notificationStarted.await(5, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> notification.get(100, TimeUnit.MILLISECONDS));
            finishStatusRead.countDown();

            unreserve.get(5, TimeUnit.SECONDS);
            notification.get(5, TimeUnit.SECONDS);
            assertEquals(OpenOffer.State.CANCELED, openOffer.getState());
            verify(offerBookService).removeOffer(any(), any(), any());
        } finally {
            finishStatusRead.countDown();
            executor.shutdownNow();
            try {
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
            } finally {
                HavenoUtils.tradeManager = originalTradeManager;
                HavenoUtils.openOfferManager = originalOpenOfferManager;
            }
        }
    }

    @Test
    public void testPaymentWarningMatchesTradeAdmissionAndIgnoresRepricingSelf() {
        ClosedTradableManager closedTrades = mock(ClosedTradableManager.class);
        FailedTradesManager failedTrades = mock(FailedTradesManager.class);
        when(failedTrades.getObservableList()).thenReturn(FXCollections.observableArrayList());
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        var originalNotificationService = HavenoUtils.notificationService;
        try {
            TradeManager manager = new TradeManager(null, null, null, null, null, null, null,
                    closedTrades, failedTrades, mock(P2PService.class), null, null, null, null, null, null, null, null,
                    mock(PersistenceManager.class), null);
            Offer offer = mock(Offer.class);
            when(offer.getDirection()).thenReturn(OfferDirection.BUY);
            when(offer.getCounterCurrencyCode()).thenReturn("USD");
            when(offer.getMakerPaymentAccountId()).thenReturn("account");
            Volume volume = Volume.parse("30", "USD");
            Trade other = mock(Trade.class);
            when(other.getOffer()).thenReturn(offer);
            when(other.isMaker()).thenReturn(true);
            when(other.getVolume()).thenReturn(volume);
            manager.getObservableList().add(other);
            Trade candidate = mock(Trade.class);
            when(candidate.isMaker()).thenReturn(true);
            when(candidate.getOffer()).thenReturn(offer);
            when(candidate.getVolume(1L)).thenReturn(volume);

            assertTrue(manager.hasAmbiguousPayment(offer, volume));
            assertThrows(IllegalArgumentException.class, () -> manager.setTradePrice(candidate, 1L));
            verify(candidate, never()).setPrice(anyLong());
            assertFalse(manager.hasAmbiguousPayment(offer, Volume.parse("31", "USD")));

            when(other.isPayoutPublished()).thenReturn(true);
            assertFalse(manager.hasAmbiguousPayment(offer, volume));
            assertDoesNotThrow(() -> manager.setTradePrice(candidate, 1L));
            when(other.isPayoutPublished()).thenReturn(false);
            when(other.isMaker()).thenReturn(false);
            assertFalse(manager.hasAmbiguousPayment(offer, volume));
            when(other.isMaker()).thenReturn(true);
            when(other.getVolume()).thenReturn(null);
            assertTrue(manager.hasAmbiguousPayment(offer, volume));

            manager.getObservableList().clear();
            manager.getObservableList().add(candidate);
            assertDoesNotThrow(() -> manager.setTradePrice(candidate, 1L));
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.notificationService = originalNotificationService;
        }
    }

    @Test
    public void testPaymentWarningRetainsUnresolvedClosedAndFailedTrades() {
        ClosedTradableManager closedTrades = mock(ClosedTradableManager.class);
        FailedTradesManager failedTrades = mock(FailedTradesManager.class);
        when(failedTrades.getObservableList()).thenReturn(FXCollections.observableArrayList());
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        var originalNotificationService = HavenoUtils.notificationService;
        try {
            TradeManager manager = new TradeManager(null, null, null, null, null, null, null,
                    closedTrades, failedTrades, mock(P2PService.class), null, null, null, null, null, null, null, null,
                    mock(PersistenceManager.class), null);
            Offer offer = mock(Offer.class);
            when(offer.getDirection()).thenReturn(OfferDirection.BUY);
            when(offer.getCounterCurrencyCode()).thenReturn("USD");
            when(offer.getMakerPaymentAccountId()).thenReturn("account");
            Volume volume = Volume.parse("30", "USD");
            Trade other = mock(Trade.class);
            when(other.getOffer()).thenReturn(offer);
            when(other.isMaker()).thenReturn(true);
            when(other.getVolume()).thenReturn(volume);
            when(closedTrades.getClosedTrades()).thenReturn(List.of(other));
            assertTrue(manager.hasAmbiguousPayment(offer, volume));

            when(closedTrades.getClosedTrades()).thenReturn(List.of());
            failedTrades.getObservableList().add(other);
            assertFalse(manager.hasAmbiguousPayment(offer, volume));
            when(other.isDepositRequested()).thenReturn(true);
            assertFalse(manager.hasAmbiguousPayment(offer, volume));
            when(other.isProtocolErrorHandlingScheduled()).thenReturn(true);
            assertTrue(manager.hasAmbiguousPayment(offer, volume));
            when(other.isProtocolErrorHandlingScheduled()).thenReturn(false);
            when(other.isDepositsPublished()).thenReturn(true);
            assertTrue(manager.hasAmbiguousPayment(offer, volume));
            when(other.isPayoutPublished()).thenReturn(true);
            assertFalse(manager.hasAmbiguousPayment(offer, volume));
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.notificationService = originalNotificationService;
        }
    }

    @Test
    public void testUnknownInitTradeRequestsDoNotAllocateTradeThreads() throws Exception {
        List<String> ids = new ArrayList<>();
        try (TradeRequestContext context = new TradeRequestContext()) {
            for (int i = 0; i < 256; i++) {
                String id = "unknown-init-request-" + i;
                ids.add(id);
                context.manager.onDirectMessage(context.message(context.request(id), context.takerKey), context.taker);
            }
            context.executor.shutdown();
            assertTrue(context.executor.awaitTermination(10, TimeUnit.SECONDS));
            verify(context.openOffers, atLeastOnce()).getOpenOffer(anyString());
            assertFalse(Thread.getAllStackTraces().keySet().stream().anyMatch(thread -> ids.contains(thread.getName())));
        } finally {
            ids.forEach(ThreadUtils::shutDown);
        }
    }

    @Test
    public void testInitTradeAdmissionIsBoundedAndStopsAtShutdown() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (TradeRequestContext context = new TradeRequestContext()) {
            CountDownLatch started = new CountDownLatch(1);
            context.executor.execute(() -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            InitTradeRequest request = context.request("unknown");
            DecryptedMessageWithPubKey message = context.message(request, context.takerKey);
            for (int i = 0; i < 256; i++) context.manager.onDirectMessage(message, context.taker);
            assertEquals(64, context.executor.getQueue().size());
            assertEquals(1, context.executor.getLargestPoolSize());
            context.manager.onShutDownStarted();
            assertTrue(context.executor.awaitTermination(5, TimeUnit.SECONDS));
            assertTrue(context.executor.getQueue().isEmpty());
            assertDoesNotThrow(() -> context.manager.onDirectMessage(message, context.taker));
            verify(context.openOffers, never()).getOpenOffer(anyString());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void testMakerDeniesOverLimitInitTradeRequestBeforeReservingOffer() throws Exception {
        try (TradeRequestContext context = new TradeRequestContext()) {
            InitTradeRequest request = context.request("offer", null);
            Offer offer = mock(Offer.class);
            when(offer.getPubKeyRing()).thenReturn(mock(PubKeyRing.class));
            when(offer.getMinAmount()).thenReturn(BigInteger.ONE);
            when(offer.getAmount()).thenReturn(BigInteger.ONE);
            OpenOffer openOffer = new OpenOffer(offer);
            openOffer.setState(OpenOffer.State.AVAILABLE);
            when(context.openOffers.getOpenOffer("offer")).thenReturn(Optional.of(openOffer));
            when(context.witnesses.verifyTakersTradeAmount(offer, BigInteger.ONE, context.takerKey, null)).thenReturn(false);

            var handle = TradeManager.class.getDeclaredMethod("handleInitTradeRequest", DecryptedMessageWithPubKey.class, InitTradeRequest.class, NodeAddress.class);
            handle.setAccessible(true);
            handle.invoke(context.manager, context.message(request, context.takerKey), request, context.taker);

            verify(context.witnesses).verifyTakersTradeAmount(offer, BigInteger.ONE, context.takerKey, null);
            verify(context.openOffers, never()).reserveOpenOffer(any());
            ArgumentCaptor<AckMessage> denial = ArgumentCaptor.forClass(AckMessage.class);
            verify(context.mailbox).sendEncryptedMailboxMessage(eq(context.taker), eq(context.takerKeys), denial.capture(), any());
            assertFalse(denial.getValue().isSuccess());
            assertEquals("Trade amount exceeds the taker's trade limit", denial.getValue().getErrorMessage());
        }
    }

    @Test
    public void testInitTradeAdmissionAuthenticatesMakerTakerAndArbitrator() throws Exception {
        try (TradeRequestContext context = new TradeRequestContext()) {
            InitTradeRequest request = context.request("offer", null);
            Offer offer = mock(Offer.class);
            when(offer.getId()).thenReturn("offer");
            when(offer.getOwnerNodeAddress()).thenReturn(context.maker);
            PubKeyRing makerKeys = mock(PubKeyRing.class);
            when(makerKeys.getSignaturePubKey()).thenReturn(context.makerKey);
            when(offer.getPubKeyRing()).thenReturn(makerKeys);
            OpenOffer openOffer = new OpenOffer(offer);
            openOffer.setState(OpenOffer.State.AVAILABLE);
            when(context.openOffers.getOpenOffer("offer")).thenReturn(Optional.of(openOffer));

            assertTrue(context.expects(request, context.takerKey, context.taker));
            assertFalse(context.expects(request, context.makerKey, context.taker));
            assertFalse(context.expects(request, context.takerKey, context.arbitrator));
            openOffer.setState(OpenOffer.State.RESERVED);
            assertFalse(context.expects(request, context.takerKey, context.taker));
            ArgumentCaptor<AckMessage> unavailable = ArgumentCaptor.forClass(AckMessage.class);
            verify(context.mailbox).sendEncryptedMailboxMessage(eq(context.taker), eq(context.takerKeys), unavailable.capture(), any());
            assertFalse(unavailable.getValue().isSuccess());
            assertEquals("offer", unavailable.getValue().getSourceId());

            when(offer.getChallenge()).thenReturn("secret");
            OpenOffer privateOffer = new OpenOffer(offer);
            privateOffer.setState(OpenOffer.State.AVAILABLE);
            when(context.openOffers.getOpenOffer("offer")).thenReturn(Optional.of(privateOffer));
            assertFalse(context.expects(request, context.takerKey, context.taker));

            when(context.networkNode.getNodeAddress()).thenReturn(context.arbitrator);
            when(context.offerBook.getOffers()).thenReturn(List.of(offer));
            request = context.request("offer");
            OfferPayload payload = mock(OfferPayload.class);
            when(offer.getOfferPayload()).thenReturn(payload);
            NodeAddress signerAddress = new NodeAddress("signer.onion", 9999);
            when(payload.getArbitratorSigner()).thenReturn(signerAddress);
            when(payload.getSignatureHash()).thenReturn(new byte[]{1, 2, 3});
            KeyRing signerKeys = new KeyRing(new KeyStorage(Files.createTempDirectory("admission-signing").toFile()), null, true);
            Arbitrator signer = mock(Arbitrator.class);
            when(signer.getPubKeyRing()).thenReturn(signerKeys.getPubKeyRing());
            when(context.user.getAcceptedArbitratorByAddress(signerAddress)).thenReturn(signer);
            assertFalse(context.expects(request, context.makerKey, context.maker));
            when(payload.getArbitratorSignature()).thenReturn(new byte[]{1, 2, 3});
            assertFalse(context.expects(request, context.makerKey, context.maker));
            byte[] signature = HavenoUtils.signOffer(payload, signerKeys);
            when(payload.getArbitratorSignature()).thenReturn(signature);
            when(context.user.getAcceptedArbitratorByAddress(signerAddress)).thenReturn(null);
            assertFalse(context.expects(request, context.makerKey, context.maker));
            when(context.user.getAcceptedArbitratorByAddress(signerAddress)).thenReturn(signer);
            assertTrue(context.expects(request, context.makerKey, context.maker));
            assertFalse(context.expects(request, context.takerKey, context.maker));
            assertFalse(context.expects(request, context.takerKey, context.taker));
            assertFalse(context.expects(context.request("unknown"), context.makerKey, context.maker));

            ArbitratorTrade arbitratorTrade = mock(ArbitratorTrade.class);
            TradePeer taker = mock(TradePeer.class);
            when(arbitratorTrade.getId()).thenReturn("offer");
            when(arbitratorTrade.getTaker()).thenReturn(taker);
            when(taker.getNodeAddress()).thenReturn(context.taker);
            when(taker.getPubKeyRing()).thenReturn(context.takerKeys);
            context.manager.getObservableList().add(arbitratorTrade);
            assertTrue(context.expects(request, context.takerKey, context.taker));
            assertFalse(context.expects(request, context.makerKey, context.taker));

            context.manager.getObservableList().clear();
            when(context.networkNode.getNodeAddress()).thenReturn(context.taker);
            assertFalse(context.expects(request, context.arbitratorKey, context.arbitrator));
            BuyerAsTakerTrade takerTrade = mock(BuyerAsTakerTrade.class);
            when(takerTrade.getId()).thenReturn("offer");
            context.manager.getObservableList().add(takerTrade);
            assertTrue(context.expects(request, context.arbitratorKey, context.arbitrator));
            assertFalse(context.expects(request, context.takerKey, context.arbitrator));

            context.manager.getObservableList().clear();
            when(context.networkNode.getNodeAddress()).thenReturn(context.arbitrator);
            when(context.user.getRegisteredArbitrator()).thenReturn(signer);
            when(signer.getNodeAddress()).thenReturn(context.arbitrator);
            when(payload.getArbitratorSigner()).thenReturn(context.arbitrator);
            assertTrue(context.expects(request, context.makerKey, context.maker));
        }
    }

    @Test
    public void testSigningDoesNotBlockDispatchAndCoalescesRedeliveredRequests() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (SigningRequestContext context = new SigningRequestContext()) {
            CountDownLatch verifying = new CountDownLatch(1);
            doAnswer(invocation -> {
                verifying.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
                throw new IllegalStateException("verification failed");
            }).when(context.walletService).verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), any());
            SignOfferRequest request = context.request(randomOfferId(), context.makerKeys);
            ExecutorService dispatcher = Executors.newSingleThreadExecutor();
            try {
                var arrival = dispatcher.submit(() -> context.receive(request));
                assertTrue(verifying.await(5, TimeUnit.SECONDS));
                arrival.get(5, TimeUnit.SECONDS);
                for (int i = 0; i < 100; i++) context.receive(request);
                PubKeyRing changedEncryptionKey = mock(PubKeyRing.class);
                PublicKey signatureKey = context.makerKeys.getSignaturePubKey();
                when(changedEncryptionKey.getSignaturePubKey()).thenReturn(signatureKey);
                context.receive(context.request(request.getOfferId(), changedEncryptionKey));
                assertTrue(context.executor.getQueue().isEmpty());
                context.receive(context.request(randomOfferId(), context.makerKeys));
                assertEquals(1, context.executor.getQueue().size());
                verify(context.p2p, never()).sendEncryptedDirectMessage(any(), any(), any(AckMessage.class), any());

                OfferAvailabilityRequest availability = mock(OfferAvailabilityRequest.class);
                when(availability.getOfferId()).thenReturn("unrelated");
                when(availability.getPubKeyRing()).thenReturn(context.makerKeys);
                DecryptedMessageWithPubKey message = mock(DecryptedMessageWithPubKey.class);
                when(message.getNetworkEnvelope()).thenReturn(availability);
                dispatcher.submit(() -> context.manager.onDirectMessage(message, context.maker)).get(5, TimeUnit.SECONDS);
                verify(context.p2p).sendEncryptedDirectMessage(eq(context.maker), eq(context.makerKeys),
                        argThat(envelope -> envelope instanceof AckMessage && "unrelated".equals(((AckMessage) envelope).getSourceId())), any());
                verify(context.walletService).verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), any());
            } finally {
                release.countDown();
                dispatcher.shutdownNow();
                assertTrue(dispatcher.awaitTermination(5, TimeUnit.SECONDS));
            }
            context.executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            context.receive(request);
            context.executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            verify(context.walletService, times(3)).verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), any());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void testAvailabilityResponseNamesItsRequest() throws Exception {
        try (SigningRequestContext context = new SigningRequestContext()) {
            when(context.p2p.isBootstrapped()).thenReturn(true);
            when(context.connectionService.isSyncedWithinTolerance()).thenReturn(true);
            when(context.connectionService.isConnected()).thenReturn(true);
            OfferAvailabilityRequest request = new OfferAvailabilityRequest("unknown", context.makerKeys, 0, false, null);
            DecryptedMessageWithPubKey message = mock(DecryptedMessageWithPubKey.class);
            when(message.getNetworkEnvelope()).thenReturn(request);
            context.manager.onDirectMessage(message, context.maker);
            verify(context.p2p).sendEncryptedDirectMessage(eq(context.maker), eq(context.makerKeys),
                    argThat(envelope -> envelope instanceof OfferAvailabilityResponse && request.getUid().equals(((OfferAvailabilityResponse) envelope).getRequestUid())), any());
        }
    }

    @Test
    public void testSigningQueueIsBoundedAndShutdownSkipsQueuedRequests() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (SigningRequestContext context = new SigningRequestContext()) {
            CountDownLatch verifying = new CountDownLatch(1);
            AtomicBoolean interrupted = new AtomicBoolean();
            doAnswer(invocation -> {
                verifying.countDown();
                try {
                    assertTrue(release.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    interrupted.set(true);
                    throw e;
                }
                return new MoneroTx().setFee(BigInteger.ONE);
            }).when(context.walletService).verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), any());
            try {
                context.receive(context.request(randomOfferId(), context.makerKeys));
                assertTrue(verifying.await(5, TimeUnit.SECONDS));
                for (int i = 0; i < 32; i++) context.receive(context.request(randomOfferId(), context.keys()));
                assertEquals(16, context.executor.getQueue().size());
                assertEquals(1, context.executor.getLargestPoolSize());
                verify(context.p2p, never()).sendEncryptedDirectMessage(any(), any(), any(AckMessage.class), any());
                CountDownLatch shutdown = new CountDownLatch(1);
                context.manager.shutDown(shutdown::countDown);
                assertTrue(context.executor.isShutdown());
                context.receive(context.request(randomOfferId(), context.keys()));
                release.countDown();
                assertTrue(shutdown.await(5, TimeUnit.SECONDS));
                assertFalse(interrupted.get());
                verify(context.walletService).verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), any());
                verify(context.p2p, never()).sendEncryptedDirectMessage(any(), any(), any(), any());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    public void testSigningAuthenticatesRequestsAndPreservesSuccessfulVerification() throws Exception {
        keyRing.generateKeys(null);
        try (SigningRequestContext context = new SigningRequestContext()) {
            SignOfferRequest request = context.request(randomOfferId(), context.makerKeys);
            DecryptedMessageWithPubKey impostor = mock(DecryptedMessageWithPubKey.class);
            when(impostor.getNetworkEnvelope()).thenReturn(request);
            when(impostor.getSignaturePubKey()).thenReturn(mock(PublicKey.class));
            context.manager.onDirectMessage(impostor, context.maker);
            when(request.getOfferPayload().getOwnerNodeAddress()).thenReturn(context.arbitrator);
            context.receive(request);
            verify(context.p2p).sendEncryptedDirectMessage(eq(context.maker), eq(context.makerKeys),
                    argThat(envelope -> envelope instanceof AckMessage && !((AckMessage) envelope).isSuccess()), any());
            when(request.getOfferPayload().getOwnerNodeAddress()).thenReturn(context.maker);
            verify(context.walletService, never()).verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), any());

            when(context.walletService.verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), any()))
                    .thenReturn(new MoneroTx().setFee(BigInteger.ONE));
            try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
                context.manager.onAllConnectionsLost();
            }
            context.receive(request);
            context.executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            ArgumentCaptor<byte[]> signature = ArgumentCaptor.forClass(byte[].class);
            verify(request.getOfferPayload()).setArbitratorSignature(signature.capture());
            assertTrue(HavenoUtils.isSignatureValid(keyRing.getPubKeyRing(), request.getOfferPayload().getSignatureHash(), signature.getValue()));
            verify(context.p2p).sendEncryptedDirectMessage(eq(context.maker), eq(context.makerKeys), any(SignOfferResponse.class), any());
            verify(context.p2p).sendEncryptedDirectMessage(eq(context.maker), eq(context.makerKeys),
                    argThat(envelope -> envelope instanceof AckMessage && ((AckMessage) envelope).isSuccess()), any());
        }
    }

    @Test
    public void testOfferIdSigning() throws Exception {
        keyRing.generateKeys(null);
        PubKeyRing maker = keyRing.getPubKeyRing();
        PubKeyRing otherMaker = new PubKeyRing(Sig.generateKeyPair().getPublic(), maker.getEncryptionPubKey());
        String id = OfferUtil.getRandomOfferId(maker);
        assertTrue(HavenoUtils.isSignatureValid(keyRing.getPubKeyRing(), id, HavenoUtils.signOfferId(keyRing, id)));
        try (SigningRequestContext context = new SigningRequestContext()) {
            for (String invalid : List.of("", "a".repeat(1000), "a".repeat(64), "{}", id + "\n")) {
                assertThrows(IllegalArgumentException.class, () -> HavenoUtils.signOfferId(keyRing, invalid));
                context.receive(context.request(invalid, context.makerKeys));
            }

            // an id which names its maker is valid for that maker alone, an id with a random uuid (version 4) for any maker
            assertTrue(OfferRestrictions.isValidOfferId(id, maker));
            assertFalse(OfferRestrictions.isValidOfferId(id, otherMaker));
            assertTrue(OfferRestrictions.isValidOfferId("offer-01234567-89ab-4cde-8f01-23456789abcd-1150", otherMaker));
            assertFalse(OfferRestrictions.isValidOfferId("offer-01234567-89ab-5cde-8f01-23456789abcd-1150", otherMaker));
            context.receive(context.request(id, otherMaker));
            context.executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            verify(context.walletService, never()).verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), any());
            context.receive(context.request(id, maker));
            context.executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            verify(context.walletService).verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), any());
        }
    }

    @Test
    public void testSigningBindsPayloadKeyImagesToVerifiedReserveClaim() throws Exception {
        keyRing.generateKeys(null);
        try (SigningRequestContext context = new SigningRequestContext()) {
            SignOfferRequest request = context.request(randomOfferId(), context.makerKeys);
            for (List<String> images : Arrays.asList(List.of("victim-key-image"), List.<String>of(), null)) {
                when(request.getOfferPayload().getReserveTxKeyImages()).thenReturn(images);
                context.receive(request);
                context.executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            }
            verify(context.walletService, never()).verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), any());
            verify(request.getOfferPayload(), never()).setArbitratorSignature(any());
            verify(context.p2p, times(3)).sendEncryptedDirectMessage(eq(context.maker), eq(context.makerKeys),
                    argThat(envelope -> envelope instanceof AckMessage && !((AckMessage) envelope).isSuccess()), any());

            List<String> reordered = new ArrayList<>(request.getReserveTxKeyImages());
            Collections.reverse(reordered);
            when(request.getOfferPayload().getReserveTxKeyImages()).thenReturn(reordered);
            Offer existing = mock(Offer.class);
            when(existing.getId()).thenReturn(request.getOfferId());
            PubKeyRing otherMaker = context.keys();
            when(existing.getPubKeyRing()).thenReturn(otherMaker);
            when(context.offerBook.getOffers()).thenReturn(List.of(existing));
            context.receive(request);
            context.executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            verify(context.walletService, never()).verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), any());
            verify(request.getOfferPayload(), never()).setArbitratorSignature(any());

            when(existing.getPubKeyRing()).thenReturn(context.makerKeys);
            when(context.walletService.verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), eq(request.getReserveTxKeyImages())))
                    .thenReturn(new MoneroTx().setFee(BigInteger.ONE));
            context.receive(request);
            context.executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            ArgumentCaptor<byte[]> signature = ArgumentCaptor.forClass(byte[].class);
            verify(request.getOfferPayload()).setArbitratorSignature(signature.capture());
            assertTrue(HavenoUtils.isSignatureValid(keyRing.getPubKeyRing(), request.getOfferPayload().getSignatureHash(), signature.getValue()));
        }
    }

    @Test
    public void testSigningRequiresNameAndTradeLimitOfCustomPaymentMethod() throws Exception {
        keyRing.generateKeys(null);
        try (SigningRequestContext context = new SigningRequestContext()) {
            SignOfferRequest request = context.request(randomOfferId(), context.makerKeys);
            OfferPayload payload = request.getOfferPayload();
            when(payload.getPaymentMethodId()).thenReturn(PaymentMethod.CUSTOM_ID);
            when(payload.getBaseCurrencyCode()).thenReturn("XMR");
            when(context.walletService.verifyReserveTx(anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), any()))
                    .thenReturn(new MoneroTx().setFee(BigInteger.ONE));

            // refuse a missing name, a name which is not valid and an amount above the trade limit
            long tradeLimit = PaymentMethod.getPaymentMethod(PaymentMethod.CUSTOM_ID).getMaxTradeLimit("USD").longValueExact();
            context.receive(request);
            context.executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            when(payload.getExtraDataMap()).thenReturn(Map.of(OfferPayload.CUSTOM_PAYMENT_METHOD_NAME, "Orange\nMoney"));
            context.receive(request);
            context.executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            when(payload.getExtraDataMap()).thenReturn(Map.of(OfferPayload.CUSTOM_PAYMENT_METHOD_NAME, "Orange Money"));
            when(payload.getAmount()).thenReturn(tradeLimit + 1);
            context.receive(request);
            context.executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            verify(payload, never()).setArbitratorSignature(any());
            verify(context.p2p, times(3)).sendEncryptedDirectMessage(eq(context.maker), eq(context.makerKeys),
                    argThat(envelope -> envelope instanceof AckMessage && !((AckMessage) envelope).isSuccess()), any());

            // sign a named offer at the trade limit
            when(payload.getAmount()).thenReturn(tradeLimit);
            context.receive(request);
            context.executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            verify(payload).setArbitratorSignature(any());
        }
    }

    @Test
    public void testClonesConflictByNameOfCustomPaymentMethod() throws Exception {
        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        try {
            OpenOfferManager manager = createOfferManager(mock(P2PService.class), mock(OfferBookService.class), mock(XmrConnectionService.class));
            OpenOffer openOffer = new OpenOffer(customOffer("source", "Orange Money"));
            openOffer.setState(OpenOffer.State.AVAILABLE);
            manager.getObservableList().add(openOffer);
            Offer sameName = customOffer("clone", "orange-money");
            Offer otherName = customOffer("clone", "Airtel Money");
            Offer noValidName = customOffer("clone", "--");
            assertTrue(manager.hasConflictingClone(sameName, openOffer));
            assertFalse(manager.hasConflictingClone(otherName, openOffer));
            assertTrue(manager.hasConflictingClone(noValidName, openOffer));

            // peers apply the same rule to the offers they receive
            var isDuplicateClone = OfferBookService.class.getDeclaredMethod("isDuplicateClone", OfferPayload.class, OfferPayload.class);
            isDuplicateClone.setAccessible(true);
            assertTrue((boolean) isDuplicateClone.invoke(null, sameName.getOfferPayload(), openOffer.getOffer().getOfferPayload()));
            assertFalse((boolean) isDuplicateClone.invoke(null, otherName.getOfferPayload(), openOffer.getOffer().getOfferPayload()));
            assertTrue((boolean) isDuplicateClone.invoke(null, noValidName.getOfferPayload(), openOffer.getOffer().getOfferPayload()));
        } finally {
            HavenoUtils.openOfferManager = originalManager;
        }
    }

    private static Offer customOffer(String id, String name) {
        OfferPayload payload = mock(OfferPayload.class);
        when(payload.getId()).thenReturn(id);
        when(payload.getPaymentMethodId()).thenReturn(PaymentMethod.CUSTOM_ID);
        when(payload.getBaseCurrencyCode()).thenReturn("XMR");
        when(payload.getCounterCurrencyCode()).thenReturn("KES");
        when(payload.getReserveTxKeyImages()).thenReturn(List.of("reserve"));
        when(payload.getExtraDataMap()).thenReturn(Map.of(OfferPayload.CUSTOM_PAYMENT_METHOD_NAME, name));
        return new Offer(payload);
    }

    private class SigningRequestContext implements AutoCloseable {
        private final AccountAgeWitnessService witnesses = mock(AccountAgeWitnessService.class);
        private final NodeAddress maker = new NodeAddress("maker.onion", 9999);
        private final NodeAddress arbitrator = new NodeAddress("arbitrator.onion", 9999);
        private final PubKeyRing makerKeys = keys();
        private final P2PService p2p = mock(P2PService.class);
        private final XmrConnectionService connectionService = mock(XmrConnectionService.class);
        private final XmrWalletService walletService = mock(XmrWalletService.class);
        private final OfferBookService offerBook = mock(OfferBookService.class);
        private final OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        private final OpenOfferManager manager;
        private final ThreadPoolExecutor executor;

        private SigningRequestContext() throws Exception {
            User user = mock(User.class);
            Arbitrator registeredArbitrator = mock(Arbitrator.class);
            when(registeredArbitrator.getNodeAddress()).thenReturn(arbitrator);
            when(user.getRegisteredArbitrator()).thenReturn(registeredArbitrator);
            NetworkNode networkNode = mock(NetworkNode.class);
            when(networkNode.getNodeAddress()).thenReturn(arbitrator);
            when(p2p.getNetworkNode()).thenReturn(networkNode);
            when(p2p.getPeerManager()).thenReturn(mock(PeerManager.class));
            when(connectionService.getKeyImagePoller()).thenReturn(mock(XmrKeyImagePoller.class));
            manager = new OpenOfferManager(coreContext, keyRing, user, p2p, connectionService, null, walletService,
                    null, offerBook, mock(ClosedTradableManager.class), null, null, null,
                    null, null, mock(FilterManager.class), mock(Broadcaster.class), persistenceManager,
                    signedOfferPersistenceManager, witnesses);
            var field = OpenOfferManager.class.getDeclaredField("signOfferRequestExecutor");
            field.setAccessible(true);
            executor = (ThreadPoolExecutor) field.get(manager);
        }

        private PubKeyRing keys() {
            PubKeyRing keys = mock(PubKeyRing.class);
            when(keys.getSignaturePubKey()).thenReturn(mock(PublicKey.class));
            return keys;
        }

        private SignOfferRequest request(String id, PubKeyRing keys) {
            OfferPayload payload = mock(OfferPayload.class);
            when(payload.getId()).thenReturn(id);
            when(payload.getOwnerNodeAddress()).thenReturn(maker);
            when(payload.getPubKeyRing()).thenReturn(keys);
            when(payload.getArbitratorSigner()).thenReturn(arbitrator);
            when(payload.getProtocolVersion()).thenReturn(Version.TRADE_PROTOCOL_VERSION);
            when(payload.getDirection()).thenReturn(OfferDirection.BUY);
            when(payload.getPrice()).thenReturn(100000L);
            when(payload.getAmount()).thenReturn(1000000000000L);
            when(payload.getMinAmount()).thenReturn(1000000000000L);
            when(payload.getBaseCurrencyCode()).thenReturn("XMR");
            when(payload.getCounterCurrencyCode()).thenReturn("USD");
            when(payload.getPaymentMethodId()).thenReturn(PaymentMethod.SEPA_ID);
            when(payload.getMakerFeePct()).thenReturn(HavenoUtils.getMakerFeePct("USD", false));
            when(payload.getTakerFeePct()).thenReturn(HavenoUtils.getTakerFeePct("USD", false));
            when(payload.getPenaltyFeePct()).thenReturn(HavenoUtils.PENALTY_FEE_PCT);
            when(payload.getBuyerSecurityDepositPct()).thenReturn(Restrictions.getMinSecurityDepositPct());
            when(payload.getSellerSecurityDepositPct()).thenReturn(Restrictions.getMinSecurityDepositPct());
            when(payload.getMaxBuyerSecurityDeposit()).thenReturn(BigInteger.valueOf(150000000000L));
            when(payload.getSignatureHash()).thenReturn(new byte[]{1, 2, 3});
            List<String> keyImages = List.of("3".repeat(64), "4".repeat(64));
            when(payload.getReserveTxKeyImages()).thenReturn(keyImages);
            return new SignOfferRequest(id, maker, keys, "account", payload, id, "1", 1,
                    "1".repeat(64), "0102", "2".repeat(64), keyImages, "payout");
        }

        private void receive(SignOfferRequest request) {
            DecryptedMessageWithPubKey message = mock(DecryptedMessageWithPubKey.class);
            when(message.getNetworkEnvelope()).thenReturn(request);
            PublicKey signatureKey = request.getPubKeyRing().getSignaturePubKey();
            when(message.getSignaturePubKey()).thenReturn(signatureKey);
            manager.onDirectMessage(message, maker);
        }

        @Override
        public void close() throws Exception {
            CountDownLatch shutdown = new CountDownLatch(1);
            manager.shutDown(shutdown::countDown);
            try {
                assertTrue(shutdown.await(5, TimeUnit.SECONDS));
            } finally {
                HavenoUtils.openOfferManager = originalManager;
            }
        }
    }

    private static class TradeRequestContext implements AutoCloseable {
        private final NodeAddress maker = new NodeAddress("maker.onion", 9999);
        private final NodeAddress taker = new NodeAddress("taker.onion", 9999);
        private final NodeAddress arbitrator = new NodeAddress("arbitrator.onion", 9999);
        private final PublicKey makerKey = mock(PublicKey.class);
        private final PublicKey takerKey = mock(PublicKey.class);
        private final PublicKey arbitratorKey = mock(PublicKey.class);
        private final PubKeyRing takerKeys = mock(PubKeyRing.class);
        private final User user = mock(User.class);
        private final MailboxMessageService mailbox = mock(MailboxMessageService.class);
        private final AccountAgeWitnessService witnesses = mock(AccountAgeWitnessService.class);
        private final OpenOfferManager openOffers = mock(OpenOfferManager.class);
        private final OfferBookService offerBook = mock(OfferBookService.class);
        private final NetworkNode networkNode = mock(NetworkNode.class);
        private final TradeManager originalManager = HavenoUtils.tradeManager;
        private final CoreNotificationService originalNotifications = HavenoUtils.notificationService;
        private final TradeManager manager;
        private final ThreadPoolExecutor executor;

        private TradeRequestContext() throws Exception {
            Arbitrator registeredArbitrator = mock(Arbitrator.class);
            PubKeyRing arbitratorKeys = mock(PubKeyRing.class);
            when(arbitratorKeys.getSignaturePubKey()).thenReturn(arbitratorKey);
            when(registeredArbitrator.getNodeAddress()).thenReturn(arbitrator);
            when(registeredArbitrator.getPubKeyRing()).thenReturn(arbitratorKeys);
            when(user.getRegisteredArbitrator()).thenReturn(registeredArbitrator);
            when(user.getAcceptedArbitratorByAddress(arbitrator)).thenReturn(registeredArbitrator);
            when(takerKeys.getSignaturePubKey()).thenReturn(takerKey);
            P2PService p2p = mock(P2PService.class);
            when(p2p.getNetworkNode()).thenReturn(networkNode);
            when(p2p.getMailboxMessageService()).thenReturn(mailbox);
            when(networkNode.getNodeAddress()).thenReturn(maker);
            FailedTradesManager failedTrades = mock(FailedTradesManager.class);
            when(failedTrades.getObservableList()).thenReturn(FXCollections.observableArrayList());
            ProcessModelServiceProvider provider = mock(ProcessModelServiceProvider.class);
            when(provider.getAccountAgeWitnessService()).thenReturn(witnesses);
            manager = new TradeManager(user, null, null, null, null, offerBook, openOffers,
                    mock(ClosedTradableManager.class), failedTrades, p2p, null, null, null, null, null, null, provider, null,
                    mock(PersistenceManager.class), null);
            var field = TradeManager.class.getDeclaredField("initTradeRequestExecutor");
            field.setAccessible(true);
            executor = (ThreadPoolExecutor) field.get(manager);
        }

        private InitTradeRequest request(String id) {
            return request(id, arbitrator);
        }

        private InitTradeRequest request(String id, NodeAddress arbitratorAddress) {
            return new InitTradeRequest(TradeProtocolVersion.MULTISIG_2_3, id, 1, 1, "SEPA", null,
                    "taker", "maker-payment", "taker-payment", takerKeys, "uid", "1", null, null, 1,
                    maker, taker, arbitratorAddress, null, null, null, null, null);
        }

        private DecryptedMessageWithPubKey message(InitTradeRequest request, PublicKey signatureKey) {
            DecryptedMessageWithPubKey message = mock(DecryptedMessageWithPubKey.class);
            when(message.getNetworkEnvelope()).thenReturn(request);
            when(message.getSignaturePubKey()).thenReturn(signatureKey);
            return message;
        }

        private boolean expects(InitTradeRequest request, PublicKey signatureKey, NodeAddress sender) throws Exception {
            var method = TradeManager.class.getDeclaredMethod("isInitTradeRequestExpected", DecryptedMessageWithPubKey.class, InitTradeRequest.class, NodeAddress.class);
            method.setAccessible(true);
            return (boolean) method.invoke(manager, message(request, signatureKey), request, sender);
        }

        @Override
        public void close() throws Exception {
            executor.shutdownNow();
            try {
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
            } finally {
                HavenoUtils.tradeManager = originalManager;
                HavenoUtils.notificationService = originalNotifications;
            }
        }
    }

    @Test
    public void testEditPublishReplacesEqualOpenOffer() throws Exception {
        keyRing.generateKeys(null);
        User user = mock(User.class);
        NodeAddress arbitratorAddress = new NodeAddress("arbitrator:9999");
        Arbitrator arbitrator = new Arbitrator(arbitratorAddress, keyRing.getPubKeyRing(), List.of("en"), 0, new byte[0], "", null, null, null);
        when(user.getAcceptedArbitratorByAddress(arbitratorAddress)).thenReturn(arbitrator);
        XmrConnectionService xmrConnectionService = mock(XmrConnectionService.class);
        when(xmrConnectionService.getKeyImagePoller()).thenReturn(mock(XmrKeyImagePoller.class));
        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class);
             MockedStatic<ThreadUtils> threadUtils = mockStatic(ThreadUtils.class)) {
            userThread.when(() -> UserThread.runAfter(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenReturn(mock(Timer.class));
            threadUtils.when(() -> ThreadUtils.execute(any(Runnable.class), anyString())).thenAnswer(invocation -> {
                invocation.<Runnable>getArgument(0).run();
                return null;
            });
            OpenOfferManager manager = createOfferManager(mock(P2PService.class), mock(OfferBookService.class), xmrConnectionService, null, user);
            OpenOffer openOffer = new OpenOffer(make(btcUsdOffer.but(with(OfferMaker.pubKeyRing, keyRing.getPubKeyRing()))));
            OfferPayload payload = openOffer.getOffer().getOfferPayload();
            payload.setArbitratorSigner(arbitratorAddress);
            payload.setArbitratorSignature(HavenoUtils.signOffer(payload, keyRing));
            openOffer.setState(OpenOffer.State.DEACTIVATED);
            manager.getObservableList().add(openOffer);
            Offer editedOffer = new Offer(payload);
            assertEquals(openOffer, new OpenOffer(editedOffer, 0, openOffer)); // an unchanged edit is equal by value
            ResultHandler success = mock(ResultHandler.class);

            manager.editOpenOfferPublish(editedOffer, 0, OpenOffer.State.DEACTIVATED, success, mock(ErrorMessageHandler.class));

            verify(success).handleResult();
            List<OpenOffer> openOffers = manager.getOpenOffers();
            assertEquals(1, openOffers.size());
            assertSame(editedOffer, openOffers.get(0).getOffer());
            assertEquals(OpenOffer.State.CANCELED, openOffer.getState());
        } finally {
            HavenoUtils.openOfferManager = originalManager;
        }
    }

    @Test
    public void testEditPublishSavesEditOfOfferWaitingForCurrentPrice() throws Exception {
        assertEditPublishWithUnavailablePrice(0, false);
    }

    @Test
    public void testEditPublishRejectsOfferCanceledWhileWaitingForPrice() throws Exception {
        assertEditPublishWithUnavailablePrice(0, true);
    }

    @Test
    public void testEditPublishRejectsInvalidMarginEvenWithoutPrice() throws Exception {
        assertEditPublishWithUnavailablePrice(1, false);
    }

    private void assertEditPublishWithUnavailablePrice(double margin, boolean cancelDuringPriceCheck) throws Exception {
        persistenceManager = spy(persistenceManager);
        User user = mock(User.class);
        AccountAgeWitnessService witnessService = mock(AccountAgeWitnessService.class);
        XmrWalletService walletService = mock(XmrWalletService.class);
        PriceFeedService priceFeedService = mock(PriceFeedService.class);
        when(user.getPaymentAccount(any())).thenReturn(mock(PaymentAccount.class));
        when(witnessService.getMyTradeLimit(any(), any(), any(), anyBoolean())).thenReturn(Long.MAX_VALUE);
        when(walletService.getWalletLock()).thenReturn(new Object());
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        OpenOfferManager originalOpenOfferManager = HavenoUtils.openOfferManager;
        XmrWalletService originalWalletService = HavenoUtils.xmrWalletService;
        try {
            HavenoUtils.tradeManager = mock(TradeManager.class);
            HavenoUtils.xmrWalletService = walletService;
            OpenOfferManager manager = new OpenOfferManager(coreContext, null, user, mock(P2PService.class), mock(XmrConnectionService.class), null, walletService, null, mock(OfferBookService.class),
                    mock(ClosedTradableManager.class), null, null, null, null, null, null, null, persistenceManager, signedOfferPersistenceManager, witnessService);
            OpenOffer openOffer = new OpenOffer(make(btcUsdOffer));
            openOffer.setState(OpenOffer.State.DEACTIVATED);
            openOffer.setReserveTxHash("reserve");
            manager.getObservableList().add(openOffer);
            when(priceFeedService.getMarketPrice("USD")).thenAnswer(invocation -> {
                // cancellation claims the edited offer before removing it from the list
                if (cancelDuringPriceCheck) manager.getOpenOffer(openOffer.getId()).orElseThrow().setState(OpenOffer.State.CANCELED);
                return new MarketPrice("USD", 100, System.currentTimeMillis() - MarketPrice.MARKET_PRICE_MAX_AGE_MS, true);
            });
            Offer editedOffer = spy(make(btcUsdOffer.but(with(OfferMaker.amount, 100000000000L), with(OfferMaker.minAmount, 100000000000L),
                    with(OfferMaker.price, 0L), with(OfferMaker.useMarketBasedPrice, true), with(OfferMaker.marketPriceMargin, margin))));
            editedOffer.setPriceFeedService(priceFeedService);
            doReturn(BigInteger.valueOf(100000000000L)).when(editedOffer).getMaxTradeLimit();
            doReturn(0.15).when(editedOffer).getBuyerSecurityDepositPct();
            doReturn(0.15).when(editedOffer).getSellerSecurityDepositPct();
            doReturn(new Date()).when(editedOffer).getDate();
            doReturn(mock(PubKeyRing.class)).when(editedOffer).getPubKeyRing();
            doReturn("1").when(editedOffer).getVersionNr();
            doReturn(1L).when(editedOffer).getMaxTradePeriod();
            manager.editOpenOfferStart(openOffer, () -> {}, null);
            CompletableFuture<String> error = new CompletableFuture<>();

            manager.editOpenOfferPublish(editedOffer, 0, OpenOffer.State.DEACTIVATED, () -> error.complete(null), error::complete);

            String errorMessage = error.get(10, TimeUnit.SECONDS);
            if (cancelDuringPriceCheck) {
                assertTrue(String.valueOf(errorMessage).contains(Offer.PRICE_NOT_AVAILABLE_MSG));
                assertTrue(manager.getOpenOffers().get(0).isCanceled());
            } else if (margin == 0) {
                assertNull(errorMessage);
                assertSame(editedOffer, manager.getOpenOffers().get(0).getOffer());
                verify(persistenceManager).requestPersistence();
            } else {
                assertTrue(errorMessage.contains("Market price margin must be within 100%"));
                assertTrue(manager.getOpenOffers().isEmpty()); // an invalid offer is canceled
            }
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.openOfferManager = originalOpenOfferManager;
            HavenoUtils.xmrWalletService = originalWalletService;
        }
    }

    @Test
    public void testEditPublishDoesNotRestoreRemovedOffer() throws Exception {
        assertEditPublishRejectsCanceledOffer(true);
    }

    @Test
    public void testEditPublishDoesNotReplaceCanceledOffer() throws Exception {
        assertEditPublishRejectsCanceledOffer(false);
    }

    private void assertEditPublishRejectsCanceledOffer(boolean finishCancellation) throws Exception {
        keyRing.generateKeys(null);
        User user = mock(User.class);
        NodeAddress arbitratorAddress = new NodeAddress("arbitrator:9999");
        Arbitrator arbitrator = new Arbitrator(arbitratorAddress, keyRing.getPubKeyRing(), List.of("en"), 0, new byte[0], "", null, null, null);
        when(user.getAcceptedArbitratorByAddress(arbitratorAddress)).thenReturn(arbitrator);
        XmrConnectionService xmrConnectionService = mock(XmrConnectionService.class);
        XmrKeyImagePoller keyImagePoller = mock(XmrKeyImagePoller.class);
        when(xmrConnectionService.getKeyImagePoller()).thenReturn(keyImagePoller);
        XmrWalletService walletService = mock(XmrWalletService.class);
        when(walletService.getWalletLock()).thenReturn(new Object());
        OpenOfferManager originalManager = HavenoUtils.openOfferManager;
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class);
             MockedStatic<ThreadUtils> threadUtils = mockStatic(ThreadUtils.class)) {
            HavenoUtils.tradeManager = null;
            userThread.when(() -> UserThread.runAfter(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenReturn(mock(Timer.class));
            threadUtils.when(() -> ThreadUtils.execute(any(Runnable.class), anyString())).thenAnswer(invocation -> {
                invocation.<Runnable>getArgument(0).run();
                return null;
            });
            threadUtils.when(() -> ThreadUtils.submitToPool(any(Runnable.class))).thenAnswer(invocation -> {
                if (finishCancellation) invocation.<Runnable>getArgument(0).run();
                return null;
            });
            OpenOfferManager manager = createOfferManager(mock(P2PService.class), mock(OfferBookService.class), xmrConnectionService, walletService, user);
            OpenOffer openOffer = new OpenOffer(make(btcUsdOffer.but(with(OfferMaker.pubKeyRing, keyRing.getPubKeyRing()))));
            OfferPayload payload = openOffer.getOffer().getOfferPayload();
            payload.setReserveTxKeyImages(List.of("reserve"));
            payload.setArbitratorSigner(arbitratorAddress);
            payload.setArbitratorSignature(HavenoUtils.signOffer(payload, keyRing));
            openOffer.setState(OpenOffer.State.DEACTIVATED);
            manager.getObservableList().add(openOffer);
            Offer editedOffer = spy(new Offer(payload));
            AtomicBoolean cancelBeforeReplacement = new AtomicBoolean(true);
            doAnswer(invocation -> {
                // cancel after the edit has looked up the original, before it locks and copies its funds
                if (cancelBeforeReplacement.compareAndSet(true, false)) {
                    manager.removeOpenOffer(openOffer, null, message -> { throw new AssertionError(message); });
                }
                return invocation.callRealMethod();
            }).when(editedOffer).getOfferPayload();
            ResultHandler success = mock(ResultHandler.class);
            ErrorMessageHandler failure = mock(ErrorMessageHandler.class);

            manager.editOpenOfferPublish(editedOffer, 0, OpenOffer.State.DEACTIVATED, success, failure);

            verify(success, never()).handleResult();
            verify(failure).handleErrorMessage("The offer with ID " + openOffer.getId() + " was canceled, closed, or replaced while editing.");
            assertEquals(OpenOffer.State.CANCELED, openOffer.getState());
            if (finishCancellation) {
                assertTrue(manager.getOpenOffers().isEmpty());
                verify(walletService).thawOutputs(List.of("reserve"));
            } else {
                assertEquals(1, manager.getOpenOffers().size());
                assertSame(openOffer, manager.getOpenOffers().get(0));
                verify(walletService, never()).thawOutputs(any());
            }
            verify(keyImagePoller, never()).addKeyImages(any(), anyString());
        } finally {
            HavenoUtils.openOfferManager = originalManager;
            HavenoUtils.tradeManager = originalTradeManager;
        }
    }

    @Test
    public void testRewrittenOfferAlwaysOwnsItsPreservedFunds() throws Exception {

        // an offer with an outdated owner address, which is rewritten with its funding preserved
        String keyImage = "reserved-key-image";
        PubKeyRing keys = new PubKeyRing(Sig.generateKeyPair().getPublic(), Encryption.generateKeyPair().getPublic());
        OfferPayload payload = OfferPayload.fromProto(make(btcUsdOffer.but(with(pubKeyRing, keys))).getOfferPayload().toProtoMessage().getOfferPayload().toBuilder()
                .setOwnerNodeAddress(new NodeAddress("outdated.onion", 9999).toProtoMessage())
                .setMakerFeePct(HavenoUtils.getMakerFeePct("USD", false))
                .setTakerFeePct(HavenoUtils.getTakerFeePct("USD", false))
                .setPenaltyFeePct(HavenoUtils.PENALTY_FEE_PCT)
                .setBuyerSecurityDepositPct(Restrictions.getMinSecurityDepositPct())
                .setSellerSecurityDepositPct(Restrictions.getMinSecurityDepositPct())
                .setProtocolVersion(Version.TRADE_PROTOCOL_VERSION)
                .putExtraData(OfferPayload.CAPABILITIES, Capability.MEDIATION.ordinal() + "," + Capability.REFUND_AGENT.ordinal())
                .addReserveTxKeyImages(keyImage).build());
        OpenOffer openOffer = new OpenOffer(new Offer(payload));
        openOffer.setReserveTxHash("reserve-tx");

        NodeAddress address = new NodeAddress("current.onion", 9999);
        P2PService p2PService = mock(P2PService.class);
        when(p2PService.getAddress()).thenReturn(address);
        XmrConnectionService xmrConnectionService = mock(XmrConnectionService.class);
        when(xmrConnectionService.getKeyImagePoller()).thenReturn(mock(XmrKeyImagePoller.class));
        ClosedTradableManager closedTradableManager = mock(ClosedTradableManager.class);
        OpenOfferManager manager = new OpenOfferManager(coreContext, null, null, p2PService, xmrConnectionService, null, null, null, mock(OfferBookService.class),
                closedTradableManager, null, null, null, null, null, filterManager, null, persistenceManager, signedOfferPersistenceManager, null);
        manager.getObservableList().add(openOffer);

        // at each change another thread reads the open offers, as the reconciliation of reserved outputs does
        List<CompletableFuture<Boolean>> ownerFound = new ArrayList<>();
        manager.getObservableList().addListener((ListChangeListener<OpenOffer>) change -> ownerFound.add(CompletableFuture.supplyAsync(() -> manager.getOpenOffers().stream()
                .anyMatch(offer -> offer.getOffer().getOfferPayload().getReserveTxKeyImages().contains(keyImage)))));
        doAnswer(invocation -> {
            try {
                if (!ownerFound.isEmpty()) ownerFound.get(0).get(1, TimeUnit.SECONDS); // a record made after the removal gives the read which follows it time to finish
            } catch (TimeoutException e) {
                // the read waits for the list lock
            }
            return null;
        }).when(closedTradableManager).add(any());

        var rewrite = OpenOfferManager.class.getDeclaredMethod("maybeUpdatePersistedOffers");
        rewrite.setAccessible(true);
        rewrite.invoke(manager);

        assertEquals(2, ownerFound.size());
        for (CompletableFuture<Boolean> found : ownerFound) assertTrue(found.get(10, TimeUnit.SECONDS));
        assertEquals(1, manager.getOpenOffers().size());
        OpenOffer rewritten = manager.getOpenOffers().get(0);
        assertEquals(address, rewritten.getOffer().getOfferPayload().getOwnerNodeAddress());
        assertEquals(List.of(keyImage), rewritten.getOffer().getOfferPayload().getReserveTxKeyImages());
        assertEquals("reserve-tx", rewritten.getReserveTxHash());
        assertTrue(openOffer.isCanceled());
        verify(closedTradableManager).add(openOffer);
    }

    private OpenOfferManager createOfferManager(P2PService p2PService,
                                                OfferBookService offerBookService,
                                                XmrConnectionService xmrConnectionService) {
        return createOfferManager(p2PService, offerBookService, xmrConnectionService, null);
    }

    private OpenOfferManager createOfferManager(P2PService p2PService,
                                                OfferBookService offerBookService,
                                                XmrConnectionService xmrConnectionService,
                                                XmrWalletService xmrWalletService) {
        return createOfferManager(p2PService, offerBookService, xmrConnectionService, xmrWalletService, null);
    }

    private OpenOfferManager createOfferManager(P2PService p2PService,
                                                OfferBookService offerBookService,
                                                XmrConnectionService xmrConnectionService,
                                                XmrWalletService xmrWalletService,
                                                User user) {
        return new OpenOfferManager(coreContext,
                null,
                user,
                p2PService,
                xmrConnectionService,
                null,
                xmrWalletService,
                null,
                offerBookService,
                mock(ClosedTradableManager.class),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                persistenceManager,
                signedOfferPersistenceManager,
                null);
    }

}
