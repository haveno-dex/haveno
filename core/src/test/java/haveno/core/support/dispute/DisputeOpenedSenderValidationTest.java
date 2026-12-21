package haveno.core.support.dispute;

import haveno.common.ThreadUtils;
import haveno.common.UserThread;
import haveno.common.app.Version;
import haveno.common.config.Config;
import haveno.common.crypto.Hash;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.KeyStorage;
import haveno.common.crypto.PubKeyRing;
import haveno.common.crypto.PubKeyRingProvider;
import haveno.common.file.FileUtil;
import haveno.common.persistence.PersistenceManager;
import haveno.core.api.CoreNotificationService;
import haveno.core.api.XmrConnectionService;
import haveno.core.locale.Res;
import haveno.core.offer.OfferMaker;
import haveno.core.support.SupportType;
import haveno.core.support.dispute.arbitration.ArbitrationDisputeListService;
import haveno.core.support.dispute.arbitration.ArbitrationManager;
import haveno.core.support.dispute.messages.DisputeClosedMessage;
import haveno.core.support.dispute.messages.DisputeOpenedMessage;
import haveno.core.support.messages.ChatMessage;
import haveno.core.support.traderchat.TraderChatManager;
import haveno.core.trade.Contract;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.Trade;
import haveno.core.trade.TradeManager;
import haveno.core.util.JsonUtil;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.core.trade.protocol.TradePeer;
import haveno.network.p2p.AckMessage;
import haveno.network.p2p.AckMessageSourceType;
import haveno.network.p2p.DecryptedDirectMessageListener;
import haveno.network.p2p.DecryptedMessageWithPubKey;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.mailbox.MailboxMessageService;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.collections.FXCollections;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.natpryce.makeiteasy.MakeItEasy.make;
import static com.natpryce.makeiteasy.MakeItEasy.with;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class DisputeOpenedSenderValidationTest {
    private static final String TRADE_ID = "trade-sender-validation";

    private File dir;
    private PubKeyRing buyerPubKeyRing;
    private PubKeyRing sellerPubKeyRing;
    private PubKeyRing arbitratorPubKeyRing;
    private Trade trade;

    @BeforeEach
    public void setup() throws Exception {
        Version.setBaseCryptoNetworkId(1);
        dir = File.createTempFile("temp_tests", "");
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
        //noinspection ResultOfMethodCallIgnored
        dir.mkdir();
        buyerPubKeyRing = newPubKeyRing("buyer");
        sellerPubKeyRing = newPubKeyRing("seller");
        arbitratorPubKeyRing = newPubKeyRing("arbitrator");

        TradePeer arbitratorPeer = new TradePeer();
        arbitratorPeer.setPubKeyRing(arbitratorPubKeyRing);
        trade = mock(Trade.class);
        when(trade.getId()).thenReturn(TRADE_ID);
        when(trade.isArbitrator()).thenReturn(true);
        when(trade.getArbitrator()).thenReturn(arbitratorPeer);
    }

    @AfterEach
    public void tearDown() throws Exception {
        FileUtil.deleteDirectory(dir);
    }

    @Test
    public void newDisputeFromOpenerPasses() {
        Dispute dispute = buildDispute(buyerPubKeyRing, buyerPubKeyRing.hashCode());
        assertDoesNotThrow(() -> DisputeValidation.validateSenderRole(dispute, trade, peer(buyerPubKeyRing), false));
    }

    @Test
    public void newDisputeWithCounterpartyIdentityRejected() {
        // opener claims the counterparty's trader identity fields
        Dispute dispute = buildDispute(sellerPubKeyRing, sellerPubKeyRing.hashCode());
        assertThrows(DisputeValidation.ValidationException.class,
                () -> DisputeValidation.validateSenderRole(dispute, trade, peer(buyerPubKeyRing), false));
    }

    @Test
    public void reOpenByDisputeOwnerPasses() {
        Dispute stored = buildDispute(sellerPubKeyRing, sellerPubKeyRing.hashCode());
        assertDoesNotThrow(() -> DisputeValidation.validateSenderRole(stored, trade, peer(sellerPubKeyRing), true));
    }

    @Test
    public void reOpenByCounterpartyRejected() {
        // a trader must not re-open the counterparty's stored dispute
        Dispute stored = buildDispute(sellerPubKeyRing, sellerPubKeyRing.hashCode());
        assertThrows(DisputeValidation.ValidationException.class,
                () -> DisputeValidation.validateSenderRole(stored, trade, peer(buyerPubKeyRing), true));
    }

    @Test
    public void arbitratorAsSenderRejected() {
        Dispute dispute = buildDispute(buyerPubKeyRing, buyerPubKeyRing.hashCode());
        assertThrows(DisputeValidation.ValidationException.class,
                () -> DisputeValidation.validateSenderRole(dispute, trade, peer(arbitratorPubKeyRing), false));
    }

    @Test
    public void unknownAndUnauthenticatedAcksDoNotBlockOrMutateChat() {
        P2PService p2p = mock(P2PService.class);
        MailboxMessageService mailbox = mock(MailboxMessageService.class);
        when(p2p.getMailboxMessageService()).thenReturn(mailbox);
        XmrConnectionService connection = mock(XmrConnectionService.class);
        XmrWalletService wallet = mock(XmrWalletService.class);
        when(wallet.downloadPercentageProperty()).thenReturn(new SimpleDoubleProperty());
        when(connection.isDownloadComplete()).thenReturn(true);
        when(connection.hasSufficientPeersForBroadcast()).thenReturn(true);
        when(wallet.wasWalletSynced()).thenReturn(true);
        TradeManager trades = mock(TradeManager.class);
        when(trades.getTrade(TRADE_ID)).thenReturn(trade);
        ChatMessage chat = new ChatMessage(SupportType.TRADE, TRADE_ID, 0, true,
                "hello", new NodeAddress("peer:9999"));
        when(trade.getChatMessages()).thenReturn(FXCollections.observableArrayList(chat));
        TraderChatManager manager = new TraderChatManager(p2p, connection, wallet,
                mock(CoreNotificationService.class), trades, mock(PubKeyRingProvider.class));
        ArgumentCaptor<DecryptedDirectMessageListener> listener = ArgumentCaptor.forClass(DecryptedDirectMessageListener.class);
        verify(p2p).addDecryptedDirectMessageListener(listener.capture());
        manager.onAllServicesInitialized();

        AckMessage unknown = chatAck("unknown-trade", chat, true);
        listener.getValue().onDirectMessage(new DecryptedMessageWithPubKey(unknown,
                sellerPubKeyRing.getSignaturePubKey()), unknown.getSenderNodeAddress());
        when(p2p.isBootstrapped()).thenReturn(true);
        assertDoesNotThrow(manager::tryApplyMessages);
        assertTrue(manager.getAllChatMessages("unknown-trade").isEmpty());

        for (boolean success : new boolean[]{true, false}) {
            AckMessage forged = chatAck(TRADE_ID, chat, success);
            listener.getValue().onDirectMessage(new DecryptedMessageWithPubKey(forged,
                    arbitratorPubKeyRing.getSignaturePubKey()), forged.getSenderNodeAddress());
            assertFalse(chat.acknowledgedProperty().get());
            assertNull(chat.ackErrorProperty().get());
        }

        AckMessage valid = chatAck(TRADE_ID, chat, true);
        DecryptedMessageWithPubKey authenticated = new DecryptedMessageWithPubKey(valid, sellerPubKeyRing.getSignaturePubKey());
        when(trade.getVerifiedTradePeer(authenticated)).thenReturn(peer(sellerPubKeyRing));
        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
            userThread.when(() -> UserThread.execute(any(Runnable.class))).thenAnswer(invocation -> {
                ((Runnable) invocation.getArgument(0)).run();
                return null;
            });
            listener.getValue().onDirectMessage(authenticated, valid.getSenderNodeAddress());
        }
        assertTrue(chat.acknowledgedProperty().get());
    }

    @Test
    public void traderChatRejectsForgedRolesAndResetsDisplayState() {
        P2PService p2p = mock(P2PService.class);
        when(p2p.getMailboxMessageService()).thenReturn(mock(MailboxMessageService.class));
        TradeManager trades = mock(TradeManager.class);
        when(trades.getTrade(TRADE_ID)).thenReturn(trade);
        when(trade.isArbitrator()).thenReturn(false);
        TradePeer counterparty = peer(sellerPubKeyRing);
        NodeAddress address = new NodeAddress("peer:9999");
        counterparty.setNodeAddress(address);
        when(trade.getTaker()).thenReturn(counterparty);
        when(trade.getTradePeer()).thenReturn(counterparty);
        List<ChatMessage> accepted = new ArrayList<>();
        TraderChatManager manager = new TraderChatManager(p2p, null, null, null, trades, null) {
            @Override
            protected void handle(ChatMessage chat) {
                accepted.add(chat);
            }
        };
        TradePeer arbitrator = trade.getArbitrator();
        for (int variant = 0; variant < 4; variant++) {
            ChatMessage chat = new ChatMessage(SupportType.TRADE, TRADE_ID, 0, variant != 1, "hello", address);
            chat.setSystemMessage(variant == 0);
            chat.setWasDisplayed(true);
            DecryptedMessageWithPubKey envelope = new DecryptedMessageWithPubKey(chat, sellerPubKeyRing.getSignaturePubKey());
            when(trade.getVerifiedTradePeer(envelope)).thenReturn(variant == 2 ? arbitrator : counterparty);
            manager.onSupportMessage(envelope, chat);
            assertEquals(variant == 3 ? 1 : 0, accepted.size());
            if (variant == 3) assertFalse(chat.isWasDisplayed());
        }
    }

    @Test
    public void traderIgnoresCounterpartysDisputeForwardedWithArbitratorSignature() throws Exception {
        // the seller can encrypt for the buyer what the arbitrator signed for the seller
        P2PService p2p = mock(P2PService.class);
        when(p2p.getMailboxMessageService()).thenReturn(mock(MailboxMessageService.class));
        TradeManager trades = mock(TradeManager.class);
        when(trades.getTrade(TRADE_ID)).thenReturn(trade);
        NodeAddress arbitratorAddress = new NodeAddress("arbitrator:9999");
        TradePeer arbitrator = trade.getArbitrator();
        arbitrator.setNodeAddress(arbitratorAddress);
        when(trade.isArbitrator()).thenReturn(false);
        when(trade.getVerifiedTradePeer(any())).thenReturn(arbitrator);
        when(trade.getLock()).thenReturn(new Object());
        when(trade.getSelf()).thenReturn(peer(buyerPubKeyRing));
        ArbitrationManager previousManager = HavenoUtils.arbitrationManager;
        ArbitrationManager manager = spy(new ArbitrationManager(p2p, null, null, null, null, trades, null, null, null,
                mock(ArbitrationDisputeListService.class), null, null));
        doNothing().when(manager).handle(any(DisputeClosedMessage.class));
        try {
            for (PubKeyRing trader : List.of(sellerPubKeyRing, buyerPubKeyRing)) {
                int accepted = trader == buyerPubKeyRing ? 1 : 0;
                DisputeOpenedMessage opened = new DisputeOpenedMessage(buildDispute(trader, trader.hashCode()), arbitratorAddress,
                        "opened", SupportType.ARBITRATION, null, null);
                manager.onSupportMessage(new DecryptedMessageWithPubKey(opened, arbitratorPubKeyRing.getSignaturePubKey()), opened);
                ThreadUtils.execute(() -> {}, TRADE_ID).get(5, TimeUnit.SECONDS);
                verify(trade, times(accepted)).getLock(); // taken only to process the dispute
                DisputeClosedMessage ruling = new DisputeClosedMessage(new DisputeResult(TRADE_ID, trader.hashCode()), arbitratorAddress,
                        "closed", SupportType.ARBITRATION, null, null, false);
                manager.onSupportMessage(new DecryptedMessageWithPubKey(ruling, arbitratorPubKeyRing.getSignaturePubKey()), ruling);
                verify(manager, times(accepted)).handle(any(DisputeClosedMessage.class));
            }
        } finally {
            ThreadUtils.shutDown(TRADE_ID, 5000L);
            HavenoUtils.arbitrationManager = previousManager;
        }
    }

    @Test
    public void traderTakesDisputeWhenAStoredNodeAddressIsNotAnOnionAddress() throws Exception {
        Res.setBaseCurrencyCode("XMR");
        Res.setBaseCurrencyName("Monero");
        P2PService p2p = mock(P2PService.class);
        when(p2p.getMailboxMessageService()).thenReturn(mock(MailboxMessageService.class));
        TradeManager trades = mock(TradeManager.class);
        when(trades.getTrade(TRADE_ID)).thenReturn(trade);
        Dispute dispute = buildDispute(buyerPubKeyRing, buyerPubKeyRing.hashCode());
        TradePeer arbitrator = trade.getArbitrator();
        TradePeer buyer = peer(buyerPubKeyRing);
        TradePeer seller = peer(sellerPubKeyRing);
        for (TradePeer peer : List.of(arbitrator, buyer, seller)) peer.setNodeAddress(new NodeAddress("invalid:1"));
        when(trade.isArbitrator()).thenReturn(false);
        when(trade.getVerifiedTradePeer(any())).thenReturn(arbitrator);
        when(trade.getLock()).thenReturn(new Object());
        when(trade.getSelf()).thenReturn(buyer);
        when(trade.getBuyer()).thenReturn(buyer);
        when(trade.getSeller()).thenReturn(seller);
        when(trade.getContract()).thenReturn(dispute.getContract());
        ArbitrationDisputeListService disputes = new ArbitrationDisputeListService(mock(PersistenceManager.class));
        ArbitrationManager previousManager = HavenoUtils.arbitrationManager;
        ArbitrationManager manager = new ArbitrationManager(p2p, null, null, null, null, trades, null, null, null,
                disputes, mock(Config.class), null);
        try {
            DisputeOpenedMessage opened = new DisputeOpenedMessage(dispute, arbitrator.getNodeAddress(), "opened", SupportType.ARBITRATION, null, null);
            manager.onSupportMessage(new DecryptedMessageWithPubKey(opened, arbitratorPubKeyRing.getSignaturePubKey()), opened);
            ThreadUtils.execute(() -> {}, TRADE_ID).get(5, TimeUnit.SECONDS);
            assertEquals(List.of(dispute), disputes.getDisputeList().getList());
            assertEquals(1, manager.getValidationExceptions().size()); // the address is still reported
        } finally {
            ThreadUtils.shutDown(TRADE_ID, 5000L);
            HavenoUtils.arbitrationManager = previousManager;
        }
    }

    private AckMessage chatAck(String tradeId, ChatMessage chat, boolean success) {
        return new AckMessage(new NodeAddress("peer:9999"), AckMessageSourceType.TRADE_CHAT_MESSAGE,
                ChatMessage.class.getSimpleName(), chat.getUid(), tradeId, success, success ? null : "rejected");
    }

    private PubKeyRing newPubKeyRing(String name) {
        File keyDir = new File(dir, name);
        //noinspection ResultOfMethodCallIgnored
        keyDir.mkdir();
        return new KeyRing(new KeyStorage(keyDir), null, true).getPubKeyRing();
    }

    private TradePeer peer(PubKeyRing pubKeyRing) {
        TradePeer peer = new TradePeer();
        peer.setPubKeyRing(pubKeyRing);
        return peer;
    }

    // builds a dispute opened by the buyer with the given trader identity fields
    private Dispute buildDispute(PubKeyRing traderPubKeyRing, int traderId) {
        Contract contract = new Contract(make(OfferMaker.btcUsdOffer.but(with(OfferMaker.id, TRADE_ID))).getOfferPayload(),
                100000L,
                100000L,
                new NodeAddress("127.0.0.1", 1000),
                new NodeAddress("127.0.0.1", 1001),
                new NodeAddress("127.0.0.1", 1002),
                true,
                "makerAccountId",
                "takerAccountId",
                "SEPA",
                "SEPA",
                new byte[32],
                new byte[32],
                buyerPubKeyRing,
                sellerPubKeyRing,
                "makerPayoutAddress",
                "takerPayoutAddress",
                "makerDepositTxHash",
                null);
        return new Dispute(new Date().getTime(),
                TRADE_ID,
                traderId,
                true,
                true,
                true,
                traderPubKeyRing,
                new Date().getTime(),
                new Date().getTime(),
                contract,
                Hash.getSha256Hash(JsonUtil.objectToJson(contract)),
                null,
                null,
                JsonUtil.objectToJson(contract),
                null,
                null,
                null,
                null,
                arbitratorPubKeyRing,
                false,
                SupportType.ARBITRATION);
    }
}
