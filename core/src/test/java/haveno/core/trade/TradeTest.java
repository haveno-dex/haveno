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

package haveno.core.trade;

import haveno.common.ThreadUtils;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.common.app.Version;
import haveno.common.crypto.Encryption;
import haveno.common.crypto.Hash;
import haveno.common.crypto.PubKeyRing;
import haveno.common.crypto.Sig;
import haveno.common.handlers.ErrorMessageHandler;
import haveno.common.handlers.ResultHandler;
import haveno.common.proto.network.NetworkEnvelope;
import haveno.common.taskrunner.TaskRunner;
import haveno.core.api.CoreNotificationService;
import haveno.core.api.XmrConnectionService;
import haveno.core.api.model.OfferInfo;
import haveno.core.api.model.TradeInfo;
import haveno.core.locale.Res;
import haveno.core.network.MessageState;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferDirection;
import haveno.core.offer.OfferPayload;
import haveno.core.payment.PaymentAccount;
import haveno.core.payment.PaymentAccountFactory;
import haveno.core.payment.payload.CustomPaymentMethodAccountPayload;
import haveno.core.payment.payload.PaymentAccountPayload;
import haveno.core.payment.payload.PaymentMethod;
import haveno.core.payment.payload.ZelleAccountPayload;
import haveno.core.support.dispute.Dispute;
import haveno.core.support.dispute.DisputeResult;
import haveno.core.support.dispute.DisputeResult.Winner;
import haveno.core.trade.messages.CancelTradeMessage;
import haveno.core.trade.messages.DepositResponse;
import haveno.core.trade.messages.DepositsConfirmedMessage;
import haveno.core.trade.messages.InitMultisigRequest;
import haveno.core.trade.messages.InitTradeRequest;
import haveno.core.trade.messages.PaymentReceivedMessage;
import haveno.core.trade.messages.PaymentSentMessage;
import haveno.core.trade.messages.TradeMessage;
import haveno.core.trade.protocol.ArbitratorProtocol;
import haveno.core.trade.protocol.BuyerProtocol;
import haveno.core.trade.protocol.ProcessModel;
import haveno.core.trade.protocol.ProcessModelServiceProvider;
import haveno.core.trade.protocol.SellerProtocol;
import haveno.core.trade.protocol.TradePeer;
import haveno.core.trade.protocol.TradePeer.CancelState;
import haveno.core.trade.protocol.TradeProtocol;
import haveno.core.trade.protocol.tasks.ArbitratorSendDisputeOpenedMessageToBuyer;
import haveno.core.trade.protocol.tasks.ArbitratorSendDisputeOpenedMessageToSeller;
import haveno.core.trade.protocol.tasks.BuyerSendPaymentSentMessageToSeller;
import haveno.core.trade.protocol.tasks.ProcessInitMultisigRequest;
import haveno.core.trade.protocol.tasks.ProcessInitTradeRequest;
import haveno.core.trade.protocol.tasks.ProcessPaymentReceivedMessage;
import haveno.core.trade.protocol.tasks.SellerSendPaymentReceivedMessageToArbitrator;
import haveno.core.trade.protocol.tasks.SellerSendPaymentReceivedMessageToBuyer;
import haveno.core.trade.protocol.tasks.SendMailboxMessageTask;
import haveno.core.trade.protocol.tasks.TradeTask;
import haveno.core.util.JsonUtil;
import haveno.core.xmr.wallet.XmrWalletBase;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.network.p2p.AckMessage;
import haveno.network.p2p.AckMessageSourceType;
import haveno.network.p2p.DecryptedMessageWithPubKey;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.SendMailboxMessageListener;
import haveno.network.p2p.mailbox.MailboxMessageService;
import haveno.network.p2p.network.CloseConnectionReason;
import haveno.network.p2p.network.Connection;
import haveno.network.p2p.network.NetworkNode;
import javafx.beans.property.SimpleObjectProperty;
import monero.common.MoneroError;
import monero.common.MoneroRpcConnection;
import monero.daemon.model.MoneroKeyImage;
import monero.wallet.MoneroWallet;
import monero.wallet.model.MoneroCheckTx;
import monero.wallet.model.MoneroDestination;
import monero.wallet.model.MoneroIncomingTransfer;
import monero.wallet.model.MoneroMultisigSignResult;
import monero.wallet.model.MoneroOutgoingTransfer;
import monero.wallet.model.MoneroOutputWallet;
import monero.wallet.model.MoneroTxSet;
import monero.wallet.model.MoneroTxWallet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;

import javax.crypto.SecretKey;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

public class TradeTest {

    private static final long AMOUNT = 1000;
    private static final long BUYER_DEPOSIT = 150;

    @BeforeEach
    public void setup() {
        Version.setBaseCryptoNetworkId(1);
    }

    @Test
    public void testArbitratedBuyerGain() {
        assertEquals(BigInteger.valueOf(AMOUNT), mockTrade(false, mockDispute(Winner.BUYER, BUYER_DEPOSIT + AMOUNT, 1)).getArbitratedBuyerGain());
        assertEquals(BigInteger.ZERO, mockTrade(false, mockDispute(Winner.SELLER, BUYER_DEPOSIT, 1)).getArbitratedBuyerGain());
        assertNull(mockTrade(true, mockDispute(Winner.SELLER, BUYER_DEPOSIT, 1)).getArbitratedBuyerGain()); // seller confirmed payment
        assertNull(mockTrade(false, mockDispute(null, 0, 1)).getArbitratedBuyerGain()); // ticket closed without a ruling
        assertNull(mockTrade(false).getArbitratedBuyerGain());
    }

    @Test
    public void testLatestRulingAmongTickets() {
        Dispute noRuling = mock(Dispute.class);
        when(noRuling.getDisputeResultProperty()).thenReturn(new SimpleObjectProperty<>());
        Trade trade = mockTrade(false, mockDispute(Winner.BUYER, BUYER_DEPOSIT + AMOUNT, 2), mockDispute(Winner.SELLER, BUYER_DEPOSIT, 1), noRuling);
        assertEquals(BigInteger.valueOf(AMOUNT), trade.getArbitratedBuyerGain());
        trade = mockTrade(false, mockDispute(Winner.SELLER, BUYER_DEPOSIT, 1), mockDispute(null, 0, 2)); // later ticket closed without a ruling
        assertEquals(BigInteger.ZERO, trade.getArbitratedBuyerGain());
    }

    @Test
    public void testShouldPublishTradeStatistics() {
        assertTrue(mockTrade(true).shouldPublishTradeStatistics()); // seller confirmed payment
        assertTrue(mockTrade(false, mockDispute(Winner.BUYER, BUYER_DEPOSIT + AMOUNT, 1)).shouldPublishTradeStatistics());
        assertFalse(mockTrade(false, mockDispute(Winner.BUYER, BUYER_DEPOSIT + AMOUNT - 1, 1)).shouldPublishTradeStatistics());
        assertFalse(mockTrade(false, mockDispute(Winner.BUYER, BUYER_DEPOSIT, 1)).shouldPublishTradeStatistics()); // buyer gets all without a seller deposit
        assertFalse(mockTrade(false, mockDispute(Winner.SELLER, BUYER_DEPOSIT, 1)).shouldPublishTradeStatistics());
        assertFalse(mockTrade(false).shouldPublishTradeStatistics());
    }

    @Test
    public void testPeerPaymentAccountPayloadMustBeOfContractPaymentMethod() throws Exception {
        assertPeerPaymentAccountRejected(new ZelleAccountPayload(PaymentMethod.ZELLE_ID, "id"), PaymentMethod.REVOLUT_ID);
    }

    @Test
    public void testPeerPaymentAccountPayloadTypeMustMatchContractMethod() throws Exception {
        assertPeerPaymentAccountRejected(new ZelleAccountPayload(PaymentMethod.REVOLUT_ID, "id"), PaymentMethod.REVOLUT_ID);
    }

    @Test
    public void testCustomPeerPaymentAccountPayloadMustBeForCustomOffer() throws Exception {
        assertPeerPaymentAccountRejected(new CustomPaymentMethodAccountPayload(PaymentMethod.CUSTOM_ID, "id"), PaymentMethod.CUSTOM_ID);
    }

    @Test
    public void testMatchingPeerPaymentAccountPayloads() throws Exception {
        for (PaymentMethod method : List.of(PaymentMethod.ZELLE, PaymentMethod.REVOLUT, PaymentMethod.SEPA,
                PaymentMethod.SEPA_INSTANT, PaymentMethod.BLOCK_CHAINS, PaymentMethod.BLOCK_CHAINS_INSTANT,
                PaymentMethod.getDummyPaymentMethod(PaymentMethod.OK_PAY_ID),
                PaymentMethod.getDummyPaymentMethod(PaymentMethod.POPMONEY_ID),
                PaymentMethod.getDummyPaymentMethod(PaymentMethod.CHASE_QUICK_PAY_ID))) {
            PaymentAccount account = PaymentAccountFactory.getPaymentAccount(method);
            account.init();
            PaymentAccountPayload payload = account.getPaymentAccountPayload();
            for (boolean maker : List.of(true, false)) {
                Trade trade = tradeWithPeerPaymentAccount(maker, payload, method.getId());
                if (maker && method == PaymentMethod.SEPA_INSTANT) when(trade.getContract().getMakerPaymentMethodId()).thenReturn(PaymentMethod.SEPA_ID);
                if (!maker && method == PaymentMethod.SEPA) when(trade.getContract().getTakerPaymentMethodId()).thenReturn(PaymentMethod.SEPA_INSTANT_ID);
                trade.decryptPeerPaymentAccountPayload(trade.getTradePeer().getPaymentAccountKey());
                assertEquals(payload.toProtoMessage(), trade.getTradePeer().getPaymentAccountPayload().toProtoMessage());
                assertTrue(trade.getProcessModel().getPaymentAccountDecryptedProperty().get());
            }
        }
    }

    @Test
    public void testPaymentSentDeliveryCallbacksPreserveAcknowledgment() {
        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
            Trade trade = newTrade(false);
            trade.setState(Trade.State.SELLER_RECEIVED_PAYMENT_SENT_MSG);
            trade.getSeller().setPaymentSentMessageState(MessageState.ACKNOWLEDGED);
            List<Runnable> callbacks = new BuyerSendPaymentSentMessageToSeller(null, trade) {
                List<Runnable> deliveryCallbacks() {
                    return List.of(this::setStateSent, this::setStateArrived, this::setStateStoredInMailbox, this::setStateFault);
                }
            }.deliveryCallbacks();
            for (Runnable callback : callbacks) {
                callback.run();
                assertEquals(Trade.State.SELLER_RECEIVED_PAYMENT_SENT_MSG, trade.getState());
                assertTrue(trade.getSeller().isPaymentSentMessageAcked());
            }

            // an ack which landed while a delivery callback set the state is applied again
            for (Trade.State state : List.of(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG, Trade.State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG,
                    Trade.State.BUYER_SAW_ARRIVED_PAYMENT_SENT_MSG, Trade.State.BUYER_STORED_IN_MAILBOX_PAYMENT_SENT_MSG)) {
                for (Runnable callback : callbacks) {
                    trade.setState(state);
                    callback.run();
                    assertEquals(Trade.State.SELLER_RECEIVED_PAYMENT_SENT_MSG, trade.getState());
                }
            }

            // an explicit negative acknowledgment still permits a retry
            trade.getSeller().setPaymentSentMessageState(MessageState.NACKED);
            assertEquals(MessageState.NACKED, trade.getSeller().getPaymentSentMessageStateProperty().get());
            trade.setState(Trade.State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG);
            callbacks.get(1).run();
            assertEquals(Trade.State.BUYER_SAW_ARRIVED_PAYMENT_SENT_MSG, trade.getState());
            assertEquals(MessageState.ARRIVED, trade.getSeller().getPaymentSentMessageStateProperty().get());

            // a resend stored in the mailbox replaces an arrival which was not acked
            callbacks.get(2).run();
            assertEquals(Trade.State.BUYER_STORED_IN_MAILBOX_PAYMENT_SENT_MSG, trade.getState());
            assertEquals(MessageState.STORED_IN_MAILBOX, trade.getSeller().getPaymentSentMessageStateProperty().get());
        }
    }

    @Test
    public void testPaymentSentAcknowledgmentDuringDeliveryCallback() throws Exception {
        TradePeer peer = new TradePeer();
        CountDownLatch deliveryRead = new CountDownLatch(1);
        CountDownLatch releaseDelivery = new CountDownLatch(1);
        AtomicBoolean firstRead = new AtomicBoolean(true);
        peer.setPaymentSentMessageStateProperty(new SimpleObjectProperty<>(MessageState.SENT) {
            @Override
            public MessageState get() {
                MessageState value = super.get();
                if (firstRead.getAndSet(false)) {
                    deliveryRead.countDown();
                    try {
                        assertTrue(releaseDelivery.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                }
                return value;
            }
        });
        CompletableFuture<Void> delivery = CompletableFuture.runAsync(() -> peer.setPaymentSentMessageState(MessageState.ARRIVED));
        FutureTask<Void> acknowledgment = new FutureTask<>(() -> peer.setPaymentSentMessageState(MessageState.ACKNOWLEDGED), null);
        Thread acknowledging = new Thread(acknowledgment);
        try {
            assertTrue(deliveryRead.await(10, TimeUnit.SECONDS));
            acknowledging.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (acknowledging.getState() != Thread.State.BLOCKED && acknowledging.isAlive() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(acknowledging.getState() == Thread.State.BLOCKED || !acknowledging.isAlive());
        } finally {
            releaseDelivery.countDown();
            acknowledging.join(10_000);
            delivery.get(10, TimeUnit.SECONDS);
        }
        acknowledgment.get(10, TimeUnit.SECONDS);
        assertTrue(peer.isPaymentSentMessageAcked());
    }

    @Test
    public void testPaymentSentRetryPreservesFailedSendState() {
        try (MockedStatic<UserThread> userThread = mockStatic(UserThread.class);
             MockedStatic<ThreadUtils> threadUtils = mockStatic(ThreadUtils.class)) {
            Trade trade = fundedTrade(false);
            trade.getSeller().setPaymentAccountPayload(new ZelleAccountPayload(PaymentMethod.ZELLE_ID, "id"));
            trade.setState(Trade.State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG);
            ErrorMessageHandler error = mock(ErrorMessageHandler.class);
            new BuyerProtocol((BuyerTrade) trade).onPaymentSent(mock(ResultHandler.class), error);
            verify(error, never()).handleErrorMessage(anyString());
            assertEquals(Trade.State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG, trade.getState());
        }
    }

    @Test
    public void testArbitratorSendsDisputeOpenedMessageToContractAddress() {
        NodeAddress buyerAddress = new NodeAddress("buyer.onion", 9999);
        NodeAddress sellerAddress = new NodeAddress("seller.onion", 9999);
        Trade trade = mock(Trade.class);
        Contract contract = mock(Contract.class);
        when(contract.getBuyerNodeAddress()).thenReturn(buyerAddress);
        when(contract.getSellerNodeAddress()).thenReturn(sellerAddress);
        when(trade.getContract()).thenReturn(contract);

        // the trade's stored addresses of the traders differ from the contract's
        TradePeer buyer = new TradePeer();
        TradePeer seller = new TradePeer();
        buyer.setNodeAddress(new NodeAddress("moved.onion", 9999));
        seller.setNodeAddress(new NodeAddress("moved.onion", 9998));
        when(trade.getBuyer()).thenReturn(buyer);
        when(trade.getSeller()).thenReturn(seller);
        assertEquals(buyerAddress, new ArbitratorSendDisputeOpenedMessageToBuyer(null, trade) {
            NodeAddress receiverAddress() {
                return getReceiverNodeAddress();
            }
        }.receiverAddress());
        assertEquals(sellerAddress, new ArbitratorSendDisputeOpenedMessageToSeller(null, trade) {
            NodeAddress receiverAddress() {
                return getReceiverNodeAddress();
            }
        }.receiverAddress());
    }

    @Test
    public void testPaymentMessagesRequireTheSigningTrader() throws Exception {
        Trade trade = newTrade(false);
        ArbitratorTrade arbitrator = new ArbitratorTrade(trade.getOffer(), trade.getAmount(), 1, trade.getXmrWalletService(),
                trade.getProcessModel(), "uid", null, null, null, null);
        var encryptionKey = Encryption.generateKeyPair().getPublic();
        var buyerKey = Sig.generateKeyPair().getPublic();
        var sellerKey = Sig.generateKeyPair().getPublic();
        arbitrator.getBuyer().setPubKeyRing(new PubKeyRing(buyerKey, encryptionKey));
        arbitrator.getSeller().setPubKeyRing(new PubKeyRing(sellerKey, encryptionKey));
        ArbitratorProtocol protocol = new ArbitratorProtocol(arbitrator);
        DecryptedMessageWithPubKey envelope = mock(DecryptedMessageWithPubKey.class);
        when(envelope.getSignaturePubKey()).thenReturn(buyerKey);
        when(envelope.getNetworkEnvelope()).thenReturn(mock(PaymentReceivedMessage.class));
        assertFalse(protocol.isPubKeyValid(envelope));
        when(envelope.getSignaturePubKey()).thenReturn(sellerKey);
        assertTrue(protocol.isPubKeyValid(envelope));
        when(envelope.getNetworkEnvelope()).thenReturn(mock(PaymentSentMessage.class));
        assertFalse(protocol.isPubKeyValid(envelope));
        when(envelope.getSignaturePubKey()).thenReturn(buyerKey);
        assertTrue(protocol.isPubKeyValid(envelope));
    }

    @Test
    public void testEarlyPaymentReceivedMessageDoesNotLatchTrade() {
        try (MockedStatic<ThreadUtils> threads = mockStatic(ThreadUtils.class)) {
            threads.when(() -> ThreadUtils.execute(any(Runnable.class), anyString())).thenAnswer(invocation -> {
                invocation.getArgument(0, Runnable.class).run();
                return null;
            });
            var sellerKey = Sig.generateKeyPair();
            PaymentReceivedMessage message = new PaymentReceivedMessage("trade-id", new NodeAddress("seller.onion", 9999), "uid", null, null, null, false, null, null, null, null);
            message.setSellerSignature(HavenoUtils.sign(sellerKey.getPrivate(), JsonUtil.objectToJsonWithBuyerSignature(message)));
            Trade trade = mock(BuyerTrade.class, RETURNS_DEEP_STUBS);
            when(trade.getId()).thenReturn("trade-id");
            when(trade.getProcessModel().getOfferId()).thenReturn("trade-id");
            when(trade.getLock()).thenReturn(new Object());
            when(trade.isInitialized()).thenReturn(true);
            when(trade.isBuyer()).thenReturn(true);
            when(trade.getContractHash()).thenReturn(null);
            when(trade.getSeller().getPubKeyRing()).thenReturn(new PubKeyRing(sellerKey.getPublic(), Encryption.generateKeyPair().getPublic()));
            when(trade.getSeller().getPaymentReceivedMessage()).thenReturn(message);
            doAnswer(invocation -> {
                invocation.getArgument(0, Runnable.class).run();
                return null;
            }).when(trade).persistNow(any());
            TestProtocol protocol = new TestProtocol(trade);

            // a message which arrives before the buyer confirmed the payment is ignored, and the trade can be latched again
            when(trade.getPhase()).thenReturn(Trade.Phase.DEPOSITS_UNLOCKED);
            protocol.receive(message);
            InOrder order = inOrder(trade);
            order.verify(trade).awaitInitialized();
            order.verify(trade).getPhase();
            verify(trade.getProcessModel(), never()).setTradeMessage(any());
            protocol.complete(message.getSenderNodeAddress(), mock(DepositResponse.class));
        }
    }

    @Test
    public void testOnlyBuyerSignsUnsignedPayoutWithoutPaymentSentMessage() throws Exception {
        Trade trade = mock(Trade.class, RETURNS_DEEP_STUBS);
        PaymentReceivedMessage message = mock(PaymentReceivedMessage.class);
        when(message.getUnsignedPayoutTxHex()).thenReturn("unsigned");
        ProcessPaymentReceivedMessage task = new ProcessPaymentReceivedMessage(null, trade);
        var process = ProcessPaymentReceivedMessage.class.getDeclaredMethod("processPayoutTx", PaymentReceivedMessage.class);
        process.setAccessible(true);
        when(trade.isArbitrator()).thenReturn(true);
        when(trade.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
        process.invoke(task, message);
        when(trade.getPayoutTxHex()).thenReturn("cached");
        process.invoke(task, message);
        verify(trade, never()).processPayoutTx(any(), anyBoolean(), anyBoolean());
        when(message.getSignedPayoutTxHex()).thenReturn("signed");
        process.invoke(task, message);
        verify(trade).processPayoutTx("signed", false, true);

        when(trade.isArbitrator()).thenReturn(false);
        when(trade.isBuyer()).thenReturn(true);
        when(trade.getPayoutTxHex()).thenReturn(null);
        when(message.getSignedPayoutTxHex()).thenReturn(null);
        process.invoke(task, message);
        verify(trade).processPayoutTx("unsigned", true, true);
    }

    @Test
    public void testSellerSignatureAuthorizesArbitratorForExactPayout() throws Exception {
        Trade seller = newTrade(true);
        var sellerKey = Sig.generateKeyPair();
        var buyerKey = Sig.generateKeyPair();
        var encryptionKey = Encryption.generateKeyPair().getPublic();
        var provider = mock(ProcessModelServiceProvider.class, RETURNS_DEEP_STUBS);
        when(provider.getP2PService().getAddress()).thenReturn(new NodeAddress("seller:1000"));
        when(provider.getP2PService().getKeyRing().getSignatureKeyPair()).thenReturn(sellerKey);
        seller.getProcessModel().applyTransient(provider, mock(TradeManager.class), seller.getOffer());
        seller.setContractHash(Hash.getSha256Hash("contract"));
        seller.getSelf().setUnsignedPayoutTxHex("unsigned");
        seller.getArbitrator().setNodeAddress(new NodeAddress("arbitrator:1001"));
        seller.getBuyer().setNodeAddress(new NodeAddress("buyer:1002"));
        Trade buyer = newTrade(false);
        var buyerProvider = mock(ProcessModelServiceProvider.class, RETURNS_DEEP_STUBS);
        when(buyerProvider.getP2PService().getAddress()).thenReturn(new NodeAddress("buyer:1002"));
        when(buyerProvider.getP2PService().getKeyRing().getSignatureKeyPair()).thenReturn(buyerKey);
        buyer.getProcessModel().applyTransient(buyerProvider, mock(TradeManager.class), buyer.getOffer());
        buyer.setContractHash(seller.getContractHash());
        buyer.getSeller().setNodeAddress(new NodeAddress("seller:1000"));
        new BuyerSendPaymentSentMessageToSeller(null, buyer) {
            void compose() { getMailboxMessage(buyer.getId()); }
        }.compose();
        PaymentSentMessage sent = buyer.getSeller().getPaymentSentMessage();
        seller.getBuyer().setPaymentSentMessage(sent);

        new SellerSendPaymentReceivedMessageToBuyer(null, seller) {
            void compose() { getMailboxMessage(seller.getId()); }
        }.compose();
        new SellerSendPaymentReceivedMessageToArbitrator(null, seller) {
            void compose() { getMailboxMessage(seller.getId()); }
        }.compose();
        PaymentReceivedMessage buyerReceipt = seller.getBuyer().getPaymentReceivedMessage();
        var saved = (protobuf.TradePeer) seller.getArbitrator().toProtoMessage();
        PaymentReceivedMessage receipt = TradePeer.fromProto(saved, null).getPaymentReceivedMessage();

        Trade arbitrator = mock(ArbitratorTrade.class, RETURNS_DEEP_STUBS);
        when(arbitrator.getId()).thenReturn(receipt.getOfferId());
        when(arbitrator.isArbitrator()).thenReturn(true);
        when(arbitrator.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
        when(arbitrator.getContractHash()).thenReturn(seller.getContractHash());
        when(arbitrator.getSeller().getPubKeyRing()).thenReturn(new PubKeyRing(sellerKey.getPublic(), encryptionKey));
        when(arbitrator.getBuyer().getPubKeyRing()).thenReturn(new PubKeyRing(buyerKey.getPublic(), encryptionKey));
        HavenoUtils.verifyPaymentReceivedMessage(arbitrator, receipt);
        HavenoUtils.verifyPaymentReceivedMessage(arbitrator, buyerReceipt);
        ProcessPaymentReceivedMessage task = new ProcessPaymentReceivedMessage(null, arbitrator);
        var process = ProcessPaymentReceivedMessage.class.getDeclaredMethod("processPayoutTx", PaymentReceivedMessage.class);
        process.setAccessible(true);

        // the signatures are valid only for the contract and the exact message
        when(arbitrator.getContractHash()).thenReturn(Hash.getSha256Hash("other contract"));
        assertThrows(IllegalArgumentException.class, () -> HavenoUtils.verifyPaymentSentMessage(arbitrator, sent));
        assertThrows(IllegalArgumentException.class, () -> HavenoUtils.verifyPaymentReceivedMessage(arbitrator, receipt));
        process.invoke(task, receipt);
        when(arbitrator.getContractHash()).thenReturn(seller.getContractHash());
        var changed = saved.getPaymentReceivedMessage().toBuilder().setUnsignedPayoutTxHex("other payout").build();
        PaymentReceivedMessage other = PaymentReceivedMessage.fromProto(changed, Version.getP2PMessageVersion());
        assertThrows(IllegalArgumentException.class, () -> HavenoUtils.verifyPaymentReceivedMessage(arbitrator, other));
        process.invoke(task, other);

        // a signature over the message alone, as made before v1.15, is still valid but lets no arbitrator sign
        PaymentSentMessage legacy = new PaymentSentMessage(seller.getId(), sent.getSenderNodeAddress(), null, null, "legacy", null, null, null, null);
        legacy.setBuyerSignature(HavenoUtils.sign(buyerKey.getPrivate(), JsonUtil.objectToJson(legacy)));
        HavenoUtils.verifyPaymentSentMessage(arbitrator, legacy);
        String otherAsJson = JsonUtil.objectToJsonWithBuyerSignature(other);
        assertTrue(otherAsJson.contains("buyerSignature") && !JsonUtil.objectToJson(other).contains("buyerSignature"));
        other.setSellerSignature(HavenoUtils.sign(sellerKey.getPrivate(), otherAsJson));
        HavenoUtils.verifyPaymentReceivedMessage(arbitrator, other);
        process.invoke(task, other);

        // the arbitrator signs only without a dispute or cached payout and with the buyer's payment sent message
        when(arbitrator.getDisputeState()).thenReturn(Trade.DisputeState.DISPUTE_OPENED);
        process.invoke(task, receipt);
        when(arbitrator.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
        when(arbitrator.getPayoutTxHex()).thenReturn("cached");
        process.invoke(task, receipt);
        when(arbitrator.getPayoutTxHex()).thenReturn(null);
        process.invoke(task, buyerReceipt);
        verify(arbitrator, never()).processPayoutTx(any(), anyBoolean(), anyBoolean());
        process.invoke(task, receipt);
        verify(arbitrator).processPayoutTx("unsigned", true, true);
    }

    @Test
    public void testFundsBeyondDepositsDoNotBlockPayout() throws Exception {
        Trade trade = fundedTrade(true);
        MoneroWallet wallet = mock(MoneroWallet.class);
        setField(XmrWalletBase.class, trade, "wallet", wallet);
        BigInteger deposits = trade.getBuyer().getDepositTx().getIncomingAmount().add(trade.getSeller().getDepositTx().getIncomingAmount());
        BigInteger fee = BigInteger.TEN;
        BigInteger buyerAmount = BigInteger.valueOf(AMOUNT);
        BigInteger sellerAmount = deposits.subtract(buyerAmount).subtract(fee);
        MoneroTxWallet payoutTx = mock(MoneroTxWallet.class);
        when(payoutTx.getUnlockTime()).thenReturn(BigInteger.ZERO);
        when(payoutTx.getChangeAmount()).thenReturn(BigInteger.ZERO);
        when(payoutTx.getOutputSum()).thenReturn(buyerAmount.add(sellerAmount));
        when(payoutTx.getFee()).thenReturn(fee);
        var verifyPayoutTx = Trade.class.getDeclaredMethod("verifyPayoutTx", MoneroTxWallet.class, BigInteger.class, BigInteger.class, BigInteger.class, BigInteger.class);
        verifyPayoutTx.setAccessible(true);

        // funds which no deposit sent are not part of the trade
        BigInteger buyerDeposit = trade.getBuyer().getDepositTx().getIncomingAmount();
        BigInteger sellerDeposit = trade.getSeller().getDepositTx().getIncomingAmount();
        BigInteger extra = BigInteger.valueOf(1000000);
        when(wallet.getUnlockedBalance()).thenReturn(deposits.add(extra));
        doReturn(List.of(output("buyer", buyerDeposit), output("seller", sellerDeposit), output("extra", extra))).when(wallet).getOutputs();
        verifyPayoutTx.invoke(trade, payoutTx, buyerAmount, sellerAmount, buyerAmount, sellerAmount);

        // the payout must still release the deposits, which are read from the wallet and not from the trade's deposit txs
        trade.getSeller().setDepositTx(null);
        doReturn(List.of(output("buyer", buyerDeposit), output("seller", sellerDeposit.add(extra)))).when(wallet).getOutputs();
        InvocationTargetException e = assertThrows(InvocationTargetException.class, () -> verifyPayoutTx.invoke(trade, payoutTx, buyerAmount, sellerAmount, buyerAmount, sellerAmount));
        assertTrue(e.getCause() instanceof IllegalArgumentException);

        // a dropped deposit leaves the balance of the other, so the payout is not held to the dropped amount
        doReturn(List.of(output("buyer", buyerDeposit), output("extra", extra))).when(wallet).getOutputs();
        verifyPayoutTx.invoke(trade, payoutTx, buyerAmount, sellerAmount, buyerAmount, sellerAmount);
    }

    @Test
    public void testMultisigImportIsNeededOnlyForDeposits() throws Exception {
        Trade trade = fundedTrade(true);
        MoneroWallet wallet = mock(MoneroWallet.class);
        setField(XmrWalletBase.class, trade, "wallet", wallet);
        when(wallet.isMultisigImportNeeded()).thenReturn(true);
        var isNeeded = Trade.class.getDeclaredMethod("isMultisigImportNeededForDeposits");
        isNeeded.setAccessible(true);

        // the deposits need the import
        doReturn(List.of(output("buyer", false), output("seller", false))).when(wallet).getOutputs();
        assertEquals(true, isNeeded.invoke(trade));

        // only one deposit has it
        doReturn(List.of(output("buyer", true), output("seller", false))).when(wallet).getOutputs();
        assertEquals(true, isNeeded.invoke(trade));

        // funds which no deposit sent do not need it
        doReturn(List.of(output("buyer", true), output("seller", true), output("extra", false))).when(wallet).getOutputs();
        assertEquals(false, isNeeded.invoke(trade));

        // a deposit of two outputs needs it for both
        doReturn(List.of(output("buyer", true), output("buyer", false), output("seller", true))).when(wallet).getOutputs();
        assertEquals(true, isNeeded.invoke(trade));

        // a deposit which the chain dropped has no output to import
        doReturn(List.of(output("buyer", true), output("extra", false))).when(wallet).getOutputs();
        assertEquals(false, isNeeded.invoke(trade));

        // a deposit's output needs it before the trade's deposit tx is updated
        trade.getSeller().setDepositTx(null);
        doReturn(List.of(output("buyer", true), output("seller", false))).when(wallet).getOutputs();
        assertEquals(true, isNeeded.invoke(trade));

        // the buyer as taker without a deposit has no deposit output
        when(trade.getOffer().getOfferPayload().isBuyerAsTakerWithoutDeposit()).thenReturn(true);
        doReturn(List.of(output("buyer", false), output("seller", true))).when(wallet).getOutputs();
        assertEquals(false, isNeeded.invoke(trade));
        when(trade.getOffer().getOfferPayload().isBuyerAsTakerWithoutDeposit()).thenReturn(false);

        // the wallet does not ask for an import
        when(wallet.isMultisigImportNeeded()).thenReturn(false);
        doReturn(List.of(output("buyer", false), output("seller", false))).when(wallet).getOutputs();
        assertEquals(false, isNeeded.invoke(trade));
    }

    // a multisig wallet knows an output's key image once the multisig info of its outputs is imported
    private static MoneroOutputWallet output(String txHash, boolean imported) {
        MoneroOutputWallet output = mock(MoneroOutputWallet.class);
        when(output.getTx()).thenReturn(new MoneroTxWallet().setHash(txHash));
        when(output.getKeyImage()).thenReturn(imported ? new MoneroKeyImage("ki_" + txHash) : null);
        return output;
    }

    private static MoneroOutputWallet output(String txHash, BigInteger amount) {
        MoneroOutputWallet output = output(txHash, true);
        when(output.getAmount()).thenReturn(amount);
        return output;
    }

    @Test
    public void testDepositReceiptsBeforeRelayAndAfterUnlock() throws Exception {
        Trade trade = fundedTrade(true);
        MoneroWallet wallet = mock(MoneroWallet.class);
        setField(XmrWalletBase.class, trade, "wallet", wallet);
        trade.getProcessModel().setMultisigAddress("multisig");
        for (TradePeer trader : List.of(trade.getBuyer(), trade.getSeller())) {
            String hash = trader.getDepositTxHash();
            MoneroCheckTx check = new MoneroCheckTx();
            check.setIsGood(true);
            check.setInTxPool(true);
            check.setReceivedAmount(trader.getDepositTx().getIncomingAmount());
            when(wallet.getTxProof(hash, "multisig", "")).thenReturn("proof-" + hash);
            when(wallet.checkTxProof(hash, "multisig", "", "proof-" + hash)).thenReturn(check);
        }
        trade.verifyDepositsBeforeRelay();
        assertTrue(trade.hasValidDepositAmounts());
        MoneroCheckTx receipt = wallet.checkTxProof("buyer", "multisig", "", "proof-buyer");
        receipt.setIsGood(false);
        assertThrows(IllegalArgumentException.class, trade::verifyDepositsBeforeRelay);
        receipt.setIsGood(true);
        receipt.setReceivedAmount(BigInteger.TEN);
        assertThrows(IllegalArgumentException.class, trade::verifyDepositsBeforeRelay);
        trade.getBuyer().setSecurityDeposit(BigInteger.TEN); // already overwritten before upgrading
        trade.getBuyer().getDepositTx().getIncomingTransfers().get(0).setAmount(BigInteger.TEN);
        assertFalse(trade.hasValidDepositAmounts());
        var poll = Trade.class.getDeclaredMethod("setDepositTxs", List.class, boolean.class);
        poll.setAccessible(true);
        trade.setErrorMessage("Earlier error");
        poll.invoke(trade, List.of(trade.getMakerDepositTx(), trade.getTakerDepositTx()), true);
        assertTrue(trade.isDepositsUnlocked());
        assertTrue(trade.isCancelPermitted());
        assertTrue(trade.getErrorMessage().startsWith("Invalid deposit amounts"));
        assertTrue(trade.getErrorMessage().contains("Earlier error"));
        String warning = trade.getErrorMessage();
        poll.invoke(trade, List.of(trade.getMakerDepositTx(), trade.getTakerDepositTx()), true);
        assertEquals(warning, trade.getErrorMessage());

        trade.setState(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG);
        ErrorMessageHandler error = mock(ErrorMessageHandler.class);
        new SellerProtocol((SellerTrade) trade).onPaymentReceived(mock(ResultHandler.class), error);
        verify(error).handleErrorMessage(anyString());
        assertEquals(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG, trade.getState());

        when(trade.getOffer().getOfferPayload().isBuyerAsTakerWithoutDeposit()).thenReturn(true);
        trade.getBuyer().setDepositTx(null);
        trade.verifyDepositsBeforeRelay();
        assertTrue(trade.hasValidDepositAmounts());
        trade.getSeller().getDepositTx().getIncomingTransfers().get(0).setAmount(BigInteger.valueOf(AMOUNT));
        assertFalse(trade.hasValidDepositAmounts());
    }

    @Test
    public void testRefusedMultisigHexDoesNotBlockImportOfOtherPeer() throws Exception {
        Trade trade = fundedTrade(true);
        trade.setState(Trade.State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN);
        MoneroWallet wallet = mock(MoneroWallet.class);
        setField(XmrWalletBase.class, trade, "wallet", wallet);
        setField(XmrWalletBase.class, trade, "xmrConnectionService", mock(XmrConnectionService.class));
        trade.getBuyer().setUpdatedMultisigHex("refused");
        trade.getArbitrator().setUpdatedMultisigHex("valid");

        // the wallet refuses every hex of an import if it cannot authenticate one of them
        when(wallet.importMultisigHex(any(), anyBoolean())).thenAnswer(invocation -> {
            if (((List<?>) invocation.getArgument(0)).contains("refused")) throw new MoneroError("Error calling import_multisig: Failed to authenticate ciphertext");
            return 2;
        });
        var doImportMultisigHex = Trade.class.getDeclaredMethod("doImportMultisigHex", boolean.class, Long.class);
        doImportMultisigHex.setAccessible(true);
        doImportMultisigHex.invoke(trade, true, null);
        verify(wallet).importMultisigHex(List.of("valid"), false);

        // the other hex must complete the import of the deposits, whatever an output which no deposit sent still needs
        when(wallet.isMultisigImportNeeded()).thenReturn(true);
        doReturn(List.of(output("seller", true), output("buyer", false))).when(wallet).getOutputs();
        assertTrue(assertThrows(InvocationTargetException.class, () -> doImportMultisigHex.invoke(trade, true, null)).getCause() instanceof MoneroError);
        doReturn(List.of(output("seller", true), output("buyer", true), output("extra", false))).when(wallet).getOutputs();
        doImportMultisigHex.invoke(trade, true, null);
        when(wallet.isMultisigImportNeeded()).thenReturn(false);

        // with no other hex to import, the wallet's error is thrown as before
        trade.getArbitrator().setUpdatedMultisigHex(null);
        assertTrue(assertThrows(InvocationTargetException.class, () -> doImportMultisigHex.invoke(trade, true, null)).getCause() instanceof MoneroError);
    }

    @Test
    public void testTradeInfoReportsDepositAmountsSeparatelyFromUnlock() {
        Res.setup();
        Trade trade = fundedTrade(false);
        trade.setState(Trade.State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN);
        Offer offer = trade.getOffer();
        when(offer.getShortId()).thenReturn("offer");
        when(offer.getCounterCurrencyCode()).thenReturn("USD");
        when(offer.getPaymentMethod()).thenReturn(PaymentMethod.ZELLE);
        when(offer.getMakerFee(trade.getAmount())).thenReturn(BigInteger.ZERO);
        when(offer.getTakerFee(trade.getAmount())).thenReturn(BigInteger.ZERO);
        OfferInfo offerInfo = OfferInfo.fromProto(haveno.proto.grpc.OfferInfo.getDefaultInstance());
        try (MockedStatic<OfferInfo> offers = mockStatic(OfferInfo.class)) {
            offers.when(() -> OfferInfo.toOfferInfo(offer, false)).thenReturn(offerInfo);
            assertTrue(TradeInfo.toTradeInfo(trade).toProtoMessage().getHasValidDepositAmounts());

            trade.getSeller().getDepositTx().getIncomingTransfers().get(0).setAmount(BigInteger.valueOf(AMOUNT));
            var info = TradeInfo.toTradeInfo(trade).toProtoMessage();
            assertTrue(info.getIsDepositsUnlocked());
            assertFalse(info.getHasValidDepositAmounts());

            trade.getSeller().setDepositTx(null);
            assertFalse(TradeInfo.toTradeInfo(trade).toProtoMessage().getHasValidDepositAmounts());
        }
    }

    @Test
    public void testSellerRecoversMissingDepositsBeforeConfirmingPayment() {
        for (boolean shortDeposit : new boolean[]{false, true}) {
            try (MockedStatic<ThreadUtils> threads = mockStatic(ThreadUtils.class)) {
                SellerTrade trade = spy((SellerTrade) fundedTrade(true));
                trade.setState(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG);
                MoneroTxWallet deposit = trade.getMakerDepositTx();
                trade.getMaker().setDepositTx(null);
                if (shortDeposit) deposit.getIncomingTransfers().get(0).setAmount(BigInteger.TEN);
                doNothing().when(trade).updateWallet();
                doAnswer(invocation -> {
                    trade.getMaker().setDepositTx(deposit);
                    return null;
                }).when(trade).recoverIfMissingWalletData();

                ErrorMessageHandler error = mock(ErrorMessageHandler.class);
                new SellerProtocol(trade).onPaymentReceived(mock(ResultHandler.class), error);
                ArgumentCaptor<Runnable> recovery = ArgumentCaptor.forClass(Runnable.class);
                threads.verify(() -> ThreadUtils.execute(recovery.capture(), eq("offer")));
                assertEquals(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG, trade.getState());
                recovery.getValue().run();
                InOrder order = inOrder(trade);
                order.verify(trade).updateWallet();
                order.verify(trade).recoverIfMissingWalletData();
                if (shortDeposit) {
                    verify(error).handleErrorMessage(anyString());
                    assertEquals(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG, trade.getState());
                } else {
                    verify(error, never()).handleErrorMessage(anyString());
                    assertEquals(Trade.State.SELLER_CONFIRMED_PAYMENT_RECEIPT, trade.getState());
                }
            }
        }
    }

    @Test
    public void testCancelRequests() {
        TradePeer buyer = new TradePeer();
        TradePeer seller = new TradePeer();
        assertTrue(seller.canRequestCancel(buyer));
        seller.setCancelState(CancelState.REQUESTED);
        assertFalse(seller.canRequestCancel(buyer)); // repeated request
        seller.setCancelState(CancelState.DECLINED);
        assertFalse(seller.canRequestCancel(buyer)); // request after a decline
        assertTrue(buyer.canRequestCancel(seller));
        buyer.setCancelState(CancelState.REQUESTED);
        assertTrue(seller.canRequestCancel(buyer)); // agrees to the buyer's request
        seller.setCancelState(CancelState.REQUESTED);
        assertFalse(seller.canRequestCancel(buyer));
        assertFalse(buyer.canRequestCancel(seller));
    }

    @Test
    public void testCanceled() {
        Trade trade = mockTrade(false);
        TradePeer seller = new TradePeer();
        when(trade.getSeller()).thenReturn(seller);
        when(trade.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
        when(trade.isCancelPermitted()).thenCallRealMethod();
        when(trade.isCancelAgreed()).thenCallRealMethod();
        when(trade.isCanceled()).thenCallRealMethod();
        assertFalse(trade.isCanceled()); // payout without a request to cancel
        trade.getBuyer().setCancelState(CancelState.REQUESTED);
        assertFalse(trade.isCanceled()); // only the seller's request creates a payout tx
        trade.getBuyer().setCancelState(CancelState.UNDEFINED);
        seller.setCancelState(CancelState.DECLINED);
        assertTrue(trade.isCanceled()); // a decline cannot revoke an already delivered payout tx
        when(trade.isSeller()).thenReturn(false);
        assertFalse(trade.isCanceled()); // the buyer discarded the payout tx on declining
        when(trade.isSeller()).thenReturn(true);
        trade.getBuyer().setCancelState(CancelState.REQUESTED);
        assertTrue(trade.isCanceled()); // the seller's earlier payout tx can still be published
        trade.getBuyer().setCancelState(CancelState.UNDEFINED);
        seller.setCancelState(CancelState.REQUESTED);
        assertTrue(trade.isCanceled());
        when(trade.isSeller()).thenReturn(false);
        assertTrue(trade.isCanceled()); // the buyer can publish the seller's payout tx
        when(trade.isSeller()).thenReturn(true);
        assertFalse(trade.isCancelPermitted()); // payout is published
        assertFalse(trade.shouldPublishTradeStatistics());
        when(trade.isPaymentMarkedSent()).thenReturn(true);
        assertFalse(trade.isCanceled()); // payout after the payment was marked sent
        when(trade.isPaymentMarkedSent()).thenReturn(false);
        when(trade.getDisputeState()).thenReturn(Trade.DisputeState.DISPUTE_OPENED);
        assertTrue(trade.isCanceled()); // opening a dispute cannot revoke a cancel payout

        // traders can agree to cancel until the payment is marked sent, a dispute opens or the payout is published
        when(trade.isPayoutPublished()).thenReturn(false);
        assertFalse(trade.isCancelPermitted());
        when(trade.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
        assertTrue(trade.isCancelPermitted());
        assertFalse(trade.isCancelAgreed()); // buyer has not asked
        trade.getBuyer().setCancelState(CancelState.REQUESTED);
        assertTrue(trade.isCancelAgreed());
        when(trade.isPaymentMarkedSent()).thenReturn(true);
        assertFalse(trade.isCancelPermitted());
        assertFalse(trade.isCancelAgreed());
        when(trade.isPaymentMarkedSent()).thenReturn(false);
        when(trade.getPaymentSentDate()).thenReturn(1L);
        assertFalse(trade.isCancelPermitted()); // payment was marked sent before the state was reset
        when(trade.isPayoutPublished()).thenReturn(true);
        assertFalse(trade.isCanceled()); // so its payout is not a cancel
    }

    @Test
    public void testCancelPayoutWhileDisputeOpens() {
        Dispute dispute = mockDispute(null, 0, 1); // a ticket can close without a ruling
        Trade trade = mockTrade(false, dispute);
        TradePeer seller = new TradePeer();
        seller.setSecurityDeposit(BigInteger.valueOf(BUYER_DEPOSIT));
        seller.setCancelState(CancelState.REQUESTED);
        when(trade.getSeller()).thenReturn(seller);
        when(trade.getDisputeState()).thenReturn(Trade.DisputeState.DISPUTE_OPENED);
        when(trade.getDisputeResult()).thenCallRealMethod();
        when(trade.isCanceled()).thenCallRealMethod();
        when(trade.getOptionalAmount()).thenReturn(Optional.of(BigInteger.valueOf(AMOUNT)));
        MoneroTxWallet payout = new MoneroTxWallet().setFee(BigInteger.TEN).setIsConfirmed(false);
        doCallRealMethod().when(trade).setPayoutTx(payout);

        trade.setPayoutTx(payout);
        assertTrue(trade.isCanceled());
        assertEquals(BigInteger.valueOf(BUYER_DEPOSIT - 5), trade.getBuyer().getPayoutAmount());
        assertEquals(BigInteger.valueOf(BUYER_DEPOSIT + AMOUNT - 5), seller.getPayoutAmount());
        assertEquals(BigInteger.ZERO, ClosedTradableUtil.getTotalAmount(List.of(trade)));

        // an arbitrator's payout can be observed before its ruling arrives
        DisputeResult ruling = mockDispute(Winner.BUYER, BUYER_DEPOSIT + AMOUNT, 2).getDisputeResultProperty().get();
        ruling.setSellerPayoutAmountBeforeCost(BigInteger.valueOf(BUYER_DEPOSIT));
        ruling.setSubtractFeeFrom(DisputeResult.SubtractFeeFrom.BUYER_AND_SELLER);
        dispute.getDisputeResultProperty().set(ruling);
        trade.setPayoutTx(payout);
        assertFalse(trade.isCanceled());
        assertEquals(BigInteger.valueOf(BUYER_DEPOSIT + AMOUNT - 5), trade.getBuyer().getPayoutAmount());
        assertEquals(BigInteger.valueOf(BUYER_DEPOSIT - 5), seller.getPayoutAmount());
        assertEquals(BigInteger.valueOf(AMOUNT), ClosedTradableUtil.getTotalAmount(List.of(trade)));

        // a mirrored ticket without a result must not hide the ruling
        Dispute noRuling = mockDispute(null, 0, 3);
        when(trade.getDisputes()).thenReturn(List.of(dispute, noRuling));
        assertFalse(trade.isCanceled());
    }

    @Test
    public void testCancelActionable() {
        Trade trade = mockTrade(false);
        TradePeer seller = new TradePeer();
        TradePeer buyer = trade.getBuyer();
        when(trade.getSelf()).thenReturn(seller);
        when(trade.getTradePeer()).thenReturn(buyer);
        when(trade.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
        when(trade.isPayoutPublished()).thenReturn(false);
        when(trade.isDepositsUnlocked()).thenReturn(true);
        when(trade.isCancelPermitted()).thenCallRealMethod();
        when(trade.isCancelActionable()).thenCallRealMethod();
        assertFalse(trade.isCancelActionable()); // the peer has not asked
        buyer.setCancelState(CancelState.REQUESTED);
        assertTrue(trade.isCancelActionable()); // the peer's request can be answered
        seller.setCancelState(CancelState.REQUESTED);
        assertFalse(trade.isCancelActionable()); // the seller agreed and waits for the buyer
        when(trade.isBuyer()).thenReturn(true);
        assertTrue(trade.isCancelActionable()); // the buyer completes an agreed cancel
        when(trade.isDepositsUnlocked()).thenReturn(false);
        assertFalse(trade.isCancelActionable());
    }

    @Test
    public void testSignedCancelKeepsBuyerPolling() {
        Trade trade = mockTrade(false);
        when(trade.isIdling()).thenCallRealMethod();
        when(trade.walletExistsNoSync()).thenReturn(true);
        when(trade.isPayoutPublished()).thenReturn(false);
        when(trade.isDepositsUnlocked()).thenReturn(true);
        when(trade.isDepositsFinalized()).thenReturn(true);
        when(trade.isBuyer()).thenReturn(true);
        when(trade.isSeller()).thenReturn(false);
        when(trade.isCancelSigned()).thenCallRealMethod();
        assertTrue(trade.isIdling());
        trade.getBuyer().setCancelPayoutTxHex("signed-cancel");
        assertFalse(trade.isIdling()); // the daemon may have accepted a broadcast which returned an error
        when(trade.isPayoutUnlocked()).thenReturn(true);
        assertTrue(trade.isIdling());
    }

    @Test
    public void testCancelSubmissionFailureKeepsOnlyPotentiallyPublishedHex() throws Exception {
        for (boolean previouslySigned : List.of(false, true)) {
            for (String error : List.of("Failed to parse multisig tx data.", "Not enough signers signed this transaction.", "Transaction was rejected by daemon")) {
                try (CancelFixture fixture = new CancelFixture(); MockedStatic<HavenoUtils> utils = mockStatic(HavenoUtils.class, CALLS_REAL_METHODS)) {
                    utils.when(() -> HavenoUtils.waitFor(anyLong())).thenAnswer(invocation -> null); // skip the delay between attempts
                    MoneroWallet wallet = fixture.prepareCancelWallet();
                    if (previouslySigned) fixture.self.setCancelPayoutTxHex("signed-cancel");
                    when(wallet.submitMultisigTxHex("signed-cancel")).thenThrow(new MoneroError(error));

                    boolean isRejected = error.contains("was rejected");
                    RuntimeException e = assertThrows(RuntimeException.class, () -> fixture.trade.processCancelPayoutTx("cancel-payout"));
                    assertEquals(!isRejected, e instanceof IllegalArgumentException);
                    boolean mayBePublished = previouslySigned || isRejected;
                    assertEquals(mayBePublished ? "signed-cancel" : null, fixture.self.getCancelPayoutTxHex());
                    assertEquals(mayBePublished, fixture.trade.isCancelSigned()); // only an unsubmitted cancel can release the payment guard
                    InOrder order = inOrder(fixture.manager, wallet);
                    order.verify(fixture.manager).persistNowAndWait();
                    order.verify(wallet).submitMultisigTxHex("signed-cancel");
                    verify(wallet, times(isRejected ? TradeProtocol.MAX_ATTEMPTS : 1)).submitMultisigTxHex("signed-cancel"); // a rejected cancel is submitted again
                    verify(wallet, times(previouslySigned ? 0 : 1)).signMultisigTxHex("cancel-payout");
                }
            }
        }
    }

    @Test
    public void testRejectedCancelIsSubmittedAgainThroughOtherConnections() throws Exception {
        try (CancelFixture fixture = new CancelFixture(); MockedStatic<HavenoUtils> utils = mockStatic(HavenoUtils.class, CALLS_REAL_METHODS)) {
            utils.when(() -> HavenoUtils.waitFor(anyLong())).thenAnswer(invocation -> null); // skip the delay between attempts
            MoneroWallet wallet = fixture.prepareCancelWallet();
            MoneroRpcConnection connection = new MoneroRpcConnection("http://localhost:18081");
            when(fixture.connectionService.getConnection()).thenReturn(connection);
            when(fixture.connectionService.isConnected()).thenReturn(true);
            when(wallet.getDaemonConnection()).thenReturn(connection);
            MoneroError rejection = new MoneroError("Transaction was rejected by daemon");
            when(wallet.submitMultisigTxHex("signed-cancel")).thenThrow(rejection, rejection).thenReturn(List.of("cancel-tx"));

            fixture.trade.processCancelPayoutTx("cancel-payout");
            verify(wallet, times(3)).submitMultisigTxHex("signed-cancel");
            verify(wallet).signMultisigTxHex("cancel-payout"); // the same signed payout tx is submitted each time
            verify(fixture.connectionService).requestConnectionSwitch(connection, fixture.trade, true);
            verify(fixture.trade).setPayoutState(Trade.PayoutState.PAYOUT_PUBLISHED);
            assertEquals("signed-cancel", fixture.self.getCancelPayoutTxHex());
        }
    }

    @Test
    public void testCancelPayoutIsNotSubmittedIfPersistenceFails() throws Exception {
        try (CancelFixture fixture = new CancelFixture()) {
            MoneroWallet wallet = fixture.prepareCancelWallet();
            CompletionException failure = new CompletionException(new IllegalStateException("disk unavailable"));
            doThrow(failure).when(fixture.manager).persistNowAndWait();

            IllegalStateException error = assertThrows(IllegalStateException.class, () -> fixture.trade.processCancelPayoutTx("cancel-payout"));
            assertSame(failure, error.getCause());
            assertEquals("signed-cancel", fixture.self.getCancelPayoutTxHex());
            assertTrue(fixture.trade.isCancelSigned());
            verify(fixture.manager).persistNowAndWait();
            verify(wallet).signMultisigTxHex("cancel-payout");
            verify(wallet, never()).submitMultisigTxHex(anyString());
        }
    }

    @Test
    public void testCancelRequestPersistsBeforeSending() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.createCancelPayoutTx()).thenAnswer(invocation -> {
                assertEquals(CancelState.UNDEFINED, fixture.self.getCancelState()); // not requested until the message can be sent
                return fixture.payout;
            });
            doAnswer(invocation -> {
                assertEquals(CancelState.REQUESTED, fixture.self.getCancelState());
                return null;
            }).when(fixture.manager).persistNowAndWait();
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            InOrder order = inOrder(fixture.manager, fixture.mailbox);
            order.verify(fixture.manager).persistNowAndWait();
            order.verify(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(CancelTradeMessage.class), any());
        }
    }

    @Test
    public void testCancelRequestDoesNotSendIfPersistenceFails() {
        try (CancelFixture fixture = new CancelFixture()) {
            doThrow(new IllegalStateException("disk unavailable")).when(fixture.manager).persistNowAndWait();
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), errorHandler);
            verify(fixture.mailbox, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());
            verify(errorHandler).handleErrorMessage(anyString());
            assertEquals(CancelState.UNDEFINED, fixture.self.getCancelState());
        }
    }

    @Test
    public void testCancelStateIsPersisted() {
        for (CancelState state : CancelState.values()) {
            TradePeer peer = new TradePeer();
            peer.setCancelState(state);
            assertEquals(state, TradePeer.fromProto((protobuf.TradePeer) peer.toProtoMessage(), null).getCancelState());
        }
    }

    @Test
    public void testCancelDeclineAnswersOnceApplied() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.isBuyer()).thenReturn(true);
            when(fixture.trade.isSeller()).thenReturn(false);
            ResultHandler resultHandler = mock(ResultHandler.class);
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);
            fixture.protocol.onCancelDeclined(resultHandler, errorHandler); // the peer has not asked
            verify(errorHandler).handleErrorMessage(anyString());

            // a decline which cannot be kept leaves the request and its payout tx to answer
            fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "request", false, "cancel-payout", "multisig"));
            doThrow(new IllegalStateException("disk unavailable")).when(fixture.manager).persistNowAndWait();
            fixture.protocol.onCancelDeclined(resultHandler, errorHandler);
            verify(errorHandler).handleErrorMessage("disk unavailable");
            verify(resultHandler, never()).handleResult();
            assertEquals(CancelState.REQUESTED, fixture.peer.getCancelState());
            assertEquals("cancel-payout", fixture.peer.getCancelPayoutTxHex());
            assertNull(fixture.self.getCancelTradeMessage());

            doNothing().when(fixture.manager).persistNowAndWait();
            fixture.protocol.onCancelDeclined(resultHandler, errorHandler);
            verify(resultHandler).handleResult();
            assertEquals(CancelState.DECLINED, fixture.peer.getCancelState());
            assertNull(fixture.peer.getCancelPayoutTxHex());
            assertTrue(fixture.self.getCancelTradeMessage().isDeclined());
        }
    }

    @Test
    public void testFailedCancelRequestKeepsPendingDecline() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.receive();
            fixture.protocol.onCancelDeclined(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            CancelTradeMessage decline = fixture.self.getCancelTradeMessage();
            assertTrue(decline.isDeclined());

            doThrow(new IllegalStateException("disk unavailable")).when(fixture.manager).persistNowAndWait();
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            assertEquals(CancelState.UNDEFINED, fixture.self.getCancelState());
            assertEquals(decline, fixture.self.getCancelTradeMessage());
            fixture.resend();
            verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), eq(decline), any());
        }
    }

    @Test
    public void testCancelSucceedsIfPersistingCompletionNoticeFails() throws Exception {
        try (CancelFixture fixture = new CancelFixture()) {
            MoneroWallet wallet = fixture.prepareCancelWallet();
            fixture.peer.setCancelState(CancelState.REQUESTED);
            fixture.peer.setCancelPayoutTxHex("cancel-payout");
            when(wallet.submitMultisigTxHex("signed-cancel")).thenAnswer(invocation -> {
                when(fixture.trade.isPayoutPublished()).thenReturn(true);
                return List.of("cancel-tx");
            });
            doAnswer(invocation -> null).doThrow(new IllegalStateException("disk unavailable"))
                    .when(fixture.manager).persistNowAndWait();
            ResultHandler resultHandler = mock(ResultHandler.class);
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);

            fixture.protocol.onCancelConfirmed(resultHandler, errorHandler);
            InOrder order = inOrder(fixture.manager, wallet, resultHandler);
            order.verify(fixture.manager).persistNowAndWait();
            order.verify(wallet).submitMultisigTxHex("signed-cancel");
            order.verify(fixture.manager).persistNowAndWait();
            order.verify(resultHandler).handleResult();
            verify(errorHandler, never()).handleErrorMessage(any());
            assertTrue(fixture.trade.isPayoutPublished());
            assertTrue(fixture.trade.isCancelSigned());
        }
    }

    @Test
    public void testCancelIsOnlyConfirmedForCancelPayout() throws Exception {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.prepareCancelWallet();
            fixture.peer.setCancelState(CancelState.REQUESTED);
            when(fixture.trade.isPayoutPublished()).thenReturn(true); // e.g. after the buyer paid and the seller confirmed
            when(fixture.trade.isCancelPermitted()).thenReturn(false);
            ResultHandler resultHandler = mock(ResultHandler.class);
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);

            fixture.protocol.onCancelConfirmed(resultHandler, errorHandler);
            verify(resultHandler, never()).handleResult();
            verify(errorHandler).handleErrorMessage(any());
            assertEquals(CancelState.UNDEFINED, fixture.self.getCancelState());
            verify(fixture.mailbox, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());

            when(fixture.trade.isCanceled()).thenReturn(true);
            fixture.protocol.onCancelConfirmed(resultHandler, errorHandler);
            verify(resultHandler).handleResult();
        }
    }

    @Test
    public void testCancelRequestSurvivesUncertainDelivery() {
        try (CancelFixture fixture = new CancelFixture()) {
            doAnswer(invocation -> {
                invocation.getArgument(3, SendMailboxMessageListener.class).onFault("not sufficiently broadcast");
                return null;
            }).when(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(), any());
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), errorHandler);
            assertEquals(CancelState.REQUESTED, fixture.self.getCancelState());
            verify(errorHandler).handleErrorMessage(anyString());

            // the buyer can receive the request and publish without its completion notice arriving
            when(fixture.trade.getBuyer()).thenReturn(fixture.peer);
            when(fixture.trade.getSeller()).thenReturn(fixture.self);
            when(fixture.trade.getDisputeState()).thenReturn(Trade.DisputeState.NO_DISPUTE);
            when(fixture.trade.isPayoutPublished()).thenReturn(true);
            when(fixture.trade.isCanceled()).thenCallRealMethod();
            assertEquals(CancelState.UNDEFINED, fixture.peer.getCancelState());
            assertTrue(fixture.trade.isCanceled());
        }
    }

    @Test
    public void testCancelRequestRollsBackIfPayoutCreationFails() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.createCancelPayoutTx()).thenThrow(new IllegalStateException("wallet unavailable"));
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), errorHandler);
            assertEquals(CancelState.UNDEFINED, fixture.self.getCancelState());
            verify(fixture.mailbox, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());
            verify(errorHandler).handleErrorMessage(anyString());
        }
    }

    @Test
    public void testCancelMessageIsResentUntilAcked() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.peer.setCancelState(CancelState.REQUESTED);
            doAnswer(invocation -> {
                invocation.getArgument(3, SendMailboxMessageListener.class).onFault("no connections");
                return null;
            }).doAnswer(invocation -> {
                invocation.getArgument(3, SendMailboxMessageListener.class).onArrived();
                return null;
            }).when(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(), any());
            ErrorMessageHandler errorHandler = mock(ErrorMessageHandler.class);
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), errorHandler);
            verify(errorHandler).handleErrorMessage(anyString());
            assertEquals(CancelState.REQUESTED, fixture.self.getCancelState());
            CancelTradeMessage sent = fixture.self.getCancelTradeMessage();

            // the agreement is sent again after a fault, and after it arrived without an ack
            fixture.resend();
            fixture.resend();
            verify(fixture.mailbox, times(3)).sendEncryptedMailboxMessage(any(), any(), eq(sent), any());
            assertEquals(List.of(2L, 4L, 8L), fixture.resendDelayMins);

            fixture.receive(new AckMessage(fixture.peer.getNodeAddress(), AckMessageSourceType.TRADE_MESSAGE, CancelTradeMessage.class.getSimpleName(), sent.getUid(), "trade-id", true, null));
            assertNull(fixture.self.getCancelTradeMessage());
            fixture.resend();
            verify(fixture.mailbox, times(3)).sendEncryptedMailboxMessage(any(), any(), any(), any());
        }
    }

    @Test
    public void testCancelMessageStoredInMailboxIsResentUntilAcked() {
        try (CancelFixture fixture = new CancelFixture()) {
            doAnswer(invocation -> {
                invocation.getArgument(3, SendMailboxMessageListener.class).onStoredInMailbox();
                return null;
            }).when(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(), any());
            ResultHandler resultHandler = mock(ResultHandler.class);
            fixture.protocol.onCancelRequested(resultHandler, mock(ErrorMessageHandler.class));
            verify(resultHandler).handleResult();
            CancelTradeMessage sent = fixture.self.getCancelTradeMessage();
            assertNotNull(sent);
            assertEquals(sent, TradePeer.fromProto((protobuf.TradePeer) fixture.self.toProtoMessage(), null).getCancelTradeMessage());
            assertEquals(SendMailboxMessageTask.INITIAL_RESEND_DELAY_MINS_MAILBOX, fixture.resendDelayMins.get(fixture.resendDelayMins.size() - 1));
            fixture.resend();
            verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), eq(sent), any());
            fixture.protocol.onRestart();
            verify(fixture.mailbox, times(3)).sendEncryptedMailboxMessage(any(), any(), eq(sent), any());
            fixture.receive(new AckMessage(fixture.peer.getNodeAddress(), AckMessageSourceType.TRADE_MESSAGE, CancelTradeMessage.class.getSimpleName(), sent.getUid(), "trade-id", true, null));
            assertNull(fixture.self.getCancelTradeMessage());
            assertTrue(fixture.resends.isEmpty());
        }
    }

    @Test
    public void testRejectedAckDoesNotInterruptTradeCompletion() {
        try (CancelFixture fixture = new CancelFixture()) {
            doThrow(new RejectedExecutionException()).when(fixture.manager).sendAckMessage(any(), any(), any(), eq(true), any(), any());
            DepositResponse response = mock(DepositResponse.class);
            DepositsConfirmedMessage confirmed = mock(DepositsConfirmedMessage.class);
            fixture.protocol.complete(fixture.peer.getNodeAddress(), response);
            fixture.protocol.complete(fixture.peer.getNodeAddress(), confirmed);
            verify(fixture.manager).sendAckMessage(any(), any(), eq(response), eq(true), any(), any());
            verify(fixture.manager).sendAckMessage(any(), any(), eq(confirmed), eq(true), any(), any());
            verify(fixture.mailbox).removeMailboxMsg(confirmed);
        }
    }

    @Test
    public void testPeerNodeAddressIsFixed() {
        try (CancelFixture fixture = new CancelFixture()) {
            NodeAddress peerAddress = fixture.peer.getNodeAddress();
            NodeAddress otherAddress = new NodeAddress("other.onion", 9999);

            // a direct message which arrives from another address is handled at the peer's address
            fixture.receiveDirect(fixture.message, otherAddress);
            verify(fixture.manager).sendAckMessage(eq(peerAddress), any(), eq(fixture.message), eq(true), any(), any());

            // as is a mailbox message which names another address
            CancelTradeMessage named = new CancelTradeMessage("trade-id", otherAddress, "uid2", false, null, "multisig");
            fixture.receive(named);
            verify(fixture.manager).sendAckMessage(eq(peerAddress), any(), eq(named), eq(true), any(), any());
            assertEquals(peerAddress, fixture.peer.getNodeAddress());
        }
    }

    @Test
    public void testLoadedTradeHasPeerNodeAddressesOfContract() {
        PubKeyRing pubKeyRing = new PubKeyRing(Sig.generateKeyPair().getPublic(), Encryption.generateKeyPair().getPublic());
        NodeAddress buyerAddress = new NodeAddress("buyer.onion", 9999);
        NodeAddress arbitratorAddress = new NodeAddress("arbitrator.onion", 9999);
        NodeAddress ownAddress = new NodeAddress("own.onion", 9999);
        NodeAddress movedAddress = new NodeAddress("moved.onion", 9999);
        protobuf.Contract contract = protobuf.Contract.newBuilder()
                .setOfferPayload(protobuf.OfferPayload.newBuilder().setPubKeyRing(pubKeyRing.toProtoMessage()))
                .setBuyerNodeAddress(buyerAddress.toProtoMessage())
                .setSellerNodeAddress(new NodeAddress("seller.onion", 9999).toProtoMessage())
                .setArbitratorNodeAddress(arbitratorAddress.toProtoMessage())
                .setMakerPubKeyRing(pubKeyRing.toProtoMessage())
                .setTakerPubKeyRing(pubKeyRing.toProtoMessage())
                .build();

        // the peers' addresses are the contract's, the node's own is kept
        Trade trade = newTrade(true);
        trade.getBuyer().setNodeAddress(movedAddress);
        trade.getArbitrator().setNodeAddress(movedAddress);
        trade.getSeller().setNodeAddress(ownAddress);
        Trade.fromProto(trade, protobuf.Trade.newBuilder()
                .setState(Trade.State.toProtoMessage(trade.getState()))
                .setPayoutState(Trade.PayoutState.toProtoMessage(trade.getPayoutState()))
                .setDisputeState(Trade.DisputeState.toProtoMessage(trade.getDisputeState()))
                .setPeriodState(Trade.TradePeriodState.toProtoMessage(trade.getPeriodState()))
                .setContract(contract)
                .build(), null);
        assertEquals(buyerAddress, trade.getBuyer().getNodeAddress());
        assertEquals(arbitratorAddress, trade.getArbitrator().getNodeAddress());
        assertEquals(ownAddress, trade.getSeller().getNodeAddress());
    }

    @Test
    public void testCancelRetriesAreBounded() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            for (int i = 0; i < TradeProtocol.MAX_CANCEL_RESEND_ATTEMPTS + 5; i++) fixture.resend();
            assertTrue(fixture.resendDelayMins.stream().allMatch(delay -> delay > 0 && delay <= SendMailboxMessageTask.INITIAL_RESEND_DELAY_MINS_MAILBOX));
            verify(fixture.mailbox, times(TradeProtocol.MAX_CANCEL_RESEND_ATTEMPTS + 1)).sendEncryptedMailboxMessage(any(), any(), any(), any());
        }
    }

    @Test
    public void testInitTradeRequestNackFailsOnlyTheTradeWhichSentTheRequest() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.isTaker()).thenReturn(true);
            when(fixture.trade.getMaker()).thenReturn(fixture.peer);
            when(fixture.trade.getPhase()).thenReturn(Trade.Phase.INIT);
            when(fixture.trade.getProcessModel().getInitTradeRequestUids()).thenCallRealMethod();
            fixture.trade.getProcessModel().getInitTradeRequestUids().add("sent");

            // a nack of a request of an earlier take of the offer leaves the trade as it is, as does one which names no request
            fixture.receive(new AckMessage(fixture.peer.getNodeAddress(), AckMessageSourceType.TRADE_MESSAGE, InitTradeRequest.class.getSimpleName(), "earlier", "trade-id", false, "price out of tolerance"));
            fixture.receive(new AckMessage(fixture.peer.getNodeAddress(), AckMessageSourceType.TRADE_MESSAGE, InitTradeRequest.class.getSimpleName(), null, "trade-id", false, "unnamed"));
            verify(fixture.trade, never()).setErrorMessage(any());

            // a nack of the request which the trade sent fails it
            fixture.receive(new AckMessage(fixture.peer.getNodeAddress(), AckMessageSourceType.TRADE_MESSAGE, InitTradeRequest.class.getSimpleName(), "sent", "trade-id", false, "offer taken"));
            verify(fixture.trade).setErrorMessage("offer taken");
        }
    }

    @Test
    public void testArbitratorPriceAdoptedOnlyUntilContractIsCreated() throws Exception {
        Trade trade = mock(Trade.class, RETURNS_DEEP_STUBS);
        TradePeer arbitrator = mock(TradePeer.class);
        InitMultisigRequest request = mock(InitMultisigRequest.class);
        when(request.getOfferId()).thenReturn("offer");
        when(request.getTradePrice()).thenReturn(2L);
        when(request.getPreparedMultisigHex()).thenReturn("other"); // ends the task after the price is handled
        when(arbitrator.getPreparedMultisigHex()).thenReturn("prepared");
        when(trade.getProcessModel().getOfferId()).thenReturn("offer");
        when(trade.getProcessModel().getTradeMessage()).thenReturn(request);
        when(trade.getTradePeer(any(NodeAddress.class))).thenReturn(arbitrator);
        when(trade.getArbitrator()).thenReturn(arbitrator);
        when(trade.getPrice().getValue()).thenReturn(1L);
        var run = ProcessInitMultisigRequest.class.getDeclaredMethod("run");
        run.setAccessible(true);

        run.invoke(new ProcessInitMultisigRequest(mock(TaskRunner.class), trade));
        verify(trade.getOffer(), never()).verifyTradePrice(anyLong(), anyBoolean());
        verify(trade.getProcessModel().getTradeManager(), never()).setTradePrice(any(), anyLong());

        when(trade.getContract()).thenReturn(null);
        run.invoke(new ProcessInitMultisigRequest(mock(TaskRunner.class), trade));
        verify(trade.getOffer()).verifyTradePrice(2L, true);
        verify(trade.getProcessModel().getTradeManager()).setTradePrice(trade, 2L);
    }

    @Test
    public void testTakerAdoptsArbitratorPriceOnlyUntilContractIsCreated() throws Exception {
        Trade trade = mock(BuyerAsTakerTrade.class, RETURNS_DEEP_STUBS);
        NodeAddress maker = new NodeAddress("maker.onion", 1);
        NodeAddress taker = new NodeAddress("taker.onion", 1);
        InitTradeRequest request = mock(InitTradeRequest.class);
        when(request.getOfferId()).thenReturn("offer");
        when(request.getTradeAmount()).thenReturn(1L);
        when(request.getTradePrice()).thenReturn(2L);
        when(request.getMakerNodeAddress()).thenReturn(maker);
        when(request.getTakerNodeAddress()).thenReturn(taker);
        when(request.getArbitratorNodeAddress()).thenReturn(new NodeAddress("other.onion", 1)); // ends the task after the price is handled
        when(trade.getArbitrator().getNodeAddress()).thenReturn(new NodeAddress("arbitrator.onion", 1));
        when(trade.getProcessModel().getOfferId()).thenReturn("offer");
        when(trade.getProcessModel().getTradeMessage()).thenReturn(request);
        when(trade.getOffer().getId()).thenReturn("offer");
        when(trade.getOffer().getAmount()).thenReturn(BigInteger.ONE);
        when(trade.getOffer().getMinAmount()).thenReturn(BigInteger.ONE);
        when(trade.getAmount()).thenReturn(BigInteger.ONE);
        when(trade.getMaker().getNodeAddress()).thenReturn(maker);
        when(trade.getTaker().getNodeAddress()).thenReturn(taker);
        var run = ProcessInitTradeRequest.class.getDeclaredMethod("run");
        run.setAccessible(true);

        run.invoke(new ProcessInitTradeRequest(mock(TaskRunner.class), trade));
        verify(trade.getOffer()).verifyTradePrice(2L, true);
        verify(trade, never()).setPrice(anyLong());

        when(trade.getContract()).thenReturn(null);
        run.invoke(new ProcessInitTradeRequest(mock(TaskRunner.class), trade));
        verify(trade).setPrice(2L);
    }

    @Test
    public void testCancelRetryUsesFreshConnectionAfterArrivalWithoutAck() {
        try (CancelFixture fixture = new CancelFixture()) {
            NetworkNode network = fixture.trade.getProcessModel().getP2PService().getNetworkNode();
            Connection other = mock(Connection.class);
            when(other.getPeersNodeAddressOptional()).thenReturn(Optional.of(new NodeAddress("other.onion", 9999)));
            when(network.getAllConnections()).thenReturn(Set.of(other));
            doAnswer(invocation -> {
                invocation.getArgument(3, SendMailboxMessageListener.class).onArrived();
                return null;
            }).when(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(), any());
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            verify(network, never()).closeConnections(any(), any());
            fixture.resend();
            verify(network).closeConnections(fixture.peer.getNodeAddress(), CloseConnectionReason.NO_ACK_RECEIVED);

            // sending needs another connection, so keep the trade peer's connection if it is the only one
            when(other.getPeersNodeAddressOptional()).thenReturn(Optional.of(fixture.peer.getNodeAddress()));
            fixture.resend();
            verify(network).closeConnections(any(), any());
        }
    }

    @Test
    public void testCancelPayoutRecoversAfterTemporaryWalletFailures() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.self.setCancelState(CancelState.REQUESTED);
            int[] attempts = {0};
            when(fixture.trade.createCancelPayoutTx()).thenAnswer(invocation -> {
                if (++attempts[0] <= TradeProtocol.MAX_ATTEMPTS) throw new IllegalStateException("wallet unavailable");
                return fixture.payout;
            });
            for (int i = 0; i <= TradeProtocol.MAX_ATTEMPTS; i++) fixture.receive();
            verify(fixture.trade, times(TradeProtocol.MAX_ATTEMPTS + 1)).createCancelPayoutTx();
            verify(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(CancelTradeMessage.class), any());
            verify(fixture.manager).sendAckMessage(any(), any(), eq(fixture.message), eq(true), any(), any());
        }
    }

    @Test
    public void testOldCancelDeliveryDoesNotStopLatestMessage() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            CancelTradeMessage first = fixture.self.getCancelTradeMessage();
            ArgumentCaptor<SendMailboxMessageListener> listener = ArgumentCaptor.forClass(SendMailboxMessageListener.class);
            verify(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), eq(first), listener.capture());
            fixture.receive();
            CancelTradeMessage latest = fixture.self.getCancelTradeMessage();
            assertFalse(first.getUid().equals(latest.getUid()));
            listener.getValue().onStoredInMailbox();
            fixture.receive(new AckMessage(fixture.peer.getNodeAddress(), AckMessageSourceType.TRADE_MESSAGE, CancelTradeMessage.class.getSimpleName(), first.getUid(), "trade-id", true, null));
            assertEquals(latest, fixture.self.getCancelTradeMessage());
            fixture.resend();
            verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), eq(latest), any());
        }
    }

    @Test
    public void testStaleCancelDeclineCannotUndoAgreement() {
        for (boolean restart : List.of(false, true)) {
            try (CancelFixture fixture = new CancelFixture()) {
                fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
                CancelTradeMessage decline = new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "decline", true, null, null);
                fixture.receive(decline);
                assertEquals(CancelState.DECLINED, fixture.self.getCancelState());

                // the peer changes their mind and asks, then this trader agrees
                fixture.receive();
                fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
                CancelTradeMessage agreement = fixture.self.getCancelTradeMessage();
                assertEquals(CancelState.REQUESTED, fixture.self.getCancelState());
                assertEquals(CancelState.REQUESTED, fixture.peer.getCancelState());

                // an earlier decline can arrive again, including after the processed uid is lost on restart
                TestProtocol protocol = restart ? new TestProtocol(fixture.trade) : fixture.protocol;
                DecryptedMessageWithPubKey decrypted = mock(DecryptedMessageWithPubKey.class);
                when(decrypted.getNetworkEnvelope()).thenReturn(decline);
                protocol.onMailboxMessageAdded(decrypted, fixture.peer.getNodeAddress());
                assertEquals(CancelState.REQUESTED, fixture.self.getCancelState());
                assertEquals(agreement, fixture.self.getCancelTradeMessage());
                verify(fixture.manager, times(2)).sendAckMessage(any(), any(), eq(decline), eq(true), any(), any());
                protocol.onRestart();
                verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), eq(agreement), any());
            }
        }
    }

    @Test
    public void testDeclinedCancelRequestIsNotAppliedAgain() {
        for (boolean isBuyer : List.of(false, true)) {
            for (boolean agrees : List.of(false, true)) {
                try (CancelFixture fixture = new CancelFixture()) {
                    when(fixture.trade.isBuyer()).thenReturn(isBuyer);
                    when(fixture.trade.isSeller()).thenReturn(!isBuyer);
                    CancelTradeMessage request = new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "request", false, isBuyer ? "cancel-payout" : null, "multisig");

                    // this trader declines the peer's request, then asks
                    fixture.receive(request);
                    fixture.protocol.onCancelDeclined(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
                    fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
                    assertEquals(CancelState.REQUESTED, fixture.self.getCancelState());

                    // a late copy of the declined request is no agreement, also after a restart
                    TestProtocol protocol = new TestProtocol(fixture.trade);
                    fixture.receive(protocol, request);
                    assertEquals(CancelState.DECLINED, fixture.peer.getCancelState());
                    assertNull(fixture.peer.getCancelPayoutTxHex());
                    verify(fixture.manager, times(2)).sendAckMessage(any(), any(), eq(request), eq(true), any(), any());
                    verify(fixture.trade, times(isBuyer ? 0 : 1)).createCancelPayoutTx();

                    // the peer's answer still applies
                    fixture.receive(protocol, new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "answer", !agrees, agrees && isBuyer ? "cancel-payout-2" : null, null));
                    CancelState answer = agrees ? CancelState.REQUESTED : CancelState.DECLINED;
                    assertEquals(answer, fixture.self.getCancelState());
                    assertEquals(answer, fixture.peer.getCancelState());
                    assertEquals(agrees && isBuyer ? "cancel-payout-2" : null, fixture.peer.getCancelPayoutTxHex());
                    verify(fixture.trade, times(isBuyer ? 0 : agrees ? 2 : 1)).createCancelPayoutTx();
                }
            }
        }
    }

    @Test
    public void testCancelRequestIsNotAppliedAgainAfterNewerRequest() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.self.setCancelState(CancelState.REQUESTED);
            CancelTradeMessage older = new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "older", false, null, "multisig-1");
            CancelTradeMessage newer = new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "newer", false, null, "multisig-2");

            // late copies keep the newer multisig data and use none of the seller's attempts
            for (CancelTradeMessage message : List.of(older, newer, older, newer, older)) fixture.receive(message);
            assertEquals("multisig-2", fixture.peer.getUpdatedMultisigHex());
            verify(fixture.trade, times(2)).createCancelPayoutTx();
            verify(fixture.manager, times(5)).sendAckMessage(any(), any(), any(), eq(true), any(), any());
        }
    }

    @Test
    public void testProcessedCancelMessagesArePersistedAndBounded() {
        TradePeer maker = mock(TradePeer.class);
        PubKeyRing pubKeyRing = new PubKeyRing(Sig.generateKeyPair().getPublic(), Encryption.generateKeyPair().getPublic());
        ProcessModel processModel = new ProcessModel("trade-id", "account", pubKeyRing, new TradePeer(), maker, new TradePeer());
        when(maker.toProtoMessage()).thenReturn(new TradePeer().toProtoMessage());
        for (int i = 0; i < 100; i++) processModel.setCancelMessageProcessed("uid-" + i);
        ProcessModel restored = ProcessModel.fromProto(processModel.toProtoMessage(), null);
        assertEquals(processModel.getProcessedCancelMessageUids(), restored.getProcessedCancelMessageUids());
        assertTrue(restored.isCancelMessageProcessed("uid-99"));
        assertFalse(restored.isCancelMessageProcessed("uid-0"));

        // a uid recorded while the traders are serialized is not kept without what its message changed
        when(maker.toProtoMessage()).thenAnswer(invocation -> {
            processModel.setCancelMessageProcessed("late");
            return new TradePeer().toProtoMessage();
        });
        assertFalse(processModel.toProtoMessage().getProcessedCancelMessageUidsList().contains("late"));
        assertTrue(processModel.toProtoMessage().getProcessedCancelMessageUidsList().contains("late"));
    }

    @Test
    public void testCancelMessageIsResentAfterRestartWhileItStands() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.protocol.onCancelRequested(mock(ResultHandler.class), mock(ErrorMessageHandler.class));
            CancelTradeMessage sent = fixture.self.getCancelTradeMessage();
            assertEquals(sent, TradePeer.fromProto((protobuf.TradePeer) fixture.self.toProtoMessage(), null).getCancelTradeMessage());
            fixture.protocol.onRestart();
            verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), eq(sent), any());

            // not once the peer declined the request or the trade can no longer be canceled
            fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "decline", true, null, null));
            assertEquals(CancelState.DECLINED, fixture.self.getCancelState());
            fixture.protocol.onRestart();
            fixture.self.setCancelState(CancelState.REQUESTED);
            when(fixture.trade.isCancelPermitted()).thenReturn(false);
            fixture.protocol.onRestart();
            verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), any(), any());
        }
    }

    @Test
    public void testCancelMessageIsAckedOnceProcessed() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.self.setCancelState(CancelState.REQUESTED);
            when(fixture.trade.createCancelPayoutTx()).thenThrow(new IllegalStateException("wallet unavailable")).thenReturn(fixture.payout);
            fixture.receive();
            verify(fixture.manager, never()).sendAckMessage(any(), any(), any(), anyBoolean(), any(), any());
            verify(fixture.mailbox, never()).removeMailboxMsg(any());

            // the peer's next send is processed and acked, and a repeat is only acked
            fixture.receive();
            fixture.receive();
            verify(fixture.manager, times(2)).sendAckMessage(any(), any(), eq(fixture.message), eq(true), any(), any());
            verify(fixture.mailbox, times(2)).removeMailboxMsg(fixture.message);
            verify(fixture.trade, times(2)).createCancelPayoutTx();
            verify(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(), any());
        }
    }

    @Test
    public void testCancelMessageIsAckedIfPayoutIsPublishedWhileCreatingAnother() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.self.setCancelState(CancelState.REQUESTED);
            boolean[] published = {false};
            when(fixture.trade.isPayoutPublished()).thenAnswer(invocation -> published[0]);
            when(fixture.trade.createCancelPayoutTx()).thenAnswer(invocation -> {
                published[0] = true; // seen by the poll after the wallet fails to spend the outputs again
                throw new RuntimeException("payout tx is already published");
            });
            fixture.receive();
            verify(fixture.mailbox, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());
            verify(fixture.manager).sendAckMessage(any(), any(), eq(fixture.message), eq(true), any(), any());
            verify(fixture.mailbox).removeMailboxMsg(fixture.message);
        }
    }

    @Test
    public void testCancelRequestPersistsBeforeRemovingMailboxMessage() {
        try (CancelFixture fixture = new CancelFixture()) {
            doAnswer(invocation -> {
                assertEquals(CancelState.REQUESTED, fixture.peer.getCancelState());
                assertTrue(fixture.trade.getProcessModel().isCancelMessageProcessed(fixture.message.getUid()));
                return null;
            }).when(fixture.manager).persistNowAndWait();
            fixture.receive();
            InOrder order = inOrder(fixture.manager, fixture.mailbox);
            order.verify(fixture.manager).persistNowAndWait();
            order.verify(fixture.manager).sendAckMessage(any(), any(), eq(fixture.message), eq(true), any(), any());
            order.verify(fixture.mailbox).removeMailboxMsg(fixture.message);
        }
    }

    @Test
    public void testCancelRequestRemainsInMailboxIfPersistenceFails() {
        try (CancelFixture fixture = new CancelFixture()) {
            doThrow(new IllegalStateException("disk unavailable")).when(fixture.manager).persistNowAndWait();
            assertThrows(IllegalStateException.class, fixture::receive);
            verify(fixture.manager, never()).sendAckMessage(any(), any(), any(), anyBoolean(), any(), any());
            verify(fixture.mailbox, never()).removeMailboxMsg(any());

            // the peer's next send is saved before it is acked
            doNothing().when(fixture.manager).persistNowAndWait();
            fixture.receive();
            InOrder order = inOrder(fixture.manager);
            order.verify(fixture.manager, times(2)).persistNowAndWait();
            order.verify(fixture.manager).sendAckMessage(any(), any(), eq(fixture.message), eq(true), any(), any());
        }
    }

    @Test
    public void testIgnoredCancelMessagesAreNotPersisted() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.receive();
            fixture.receive(); // a repeat is only acked
            verify(fixture.manager).persistNowAndWait();
            verify(fixture.manager, times(2)).sendAckMessage(any(), any(), any(), eq(true), any(), any());

            // requests to cancel a trade which cannot be canceled are declined once, saving only the decline and its request
            when(fixture.trade.isCancelPermitted()).thenReturn(false);
            for (int i = 0; i < 3; i++) fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "uid-" + i, false, null, "multisig"));
            verify(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), any(CancelTradeMessage.class), any());
            verify(fixture.manager, times(3)).persistNowAndWait();
            verify(fixture.manager, times(5)).sendAckMessage(any(), any(), any(), eq(true), any(), any());

            // an arbitrator has no trade peer to cancel with
            when(fixture.trade.getTradePeer()).thenReturn(null);
            fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "uid-3", false, null, "multisig"));
            verify(fixture.manager, times(3)).persistNowAndWait();
            verify(fixture.manager, times(5)).sendAckMessage(any(), any(), any(), eq(true), any(), any());
        }
    }

    @Test
    public void testIneligibleCancelRequestGetsDecline() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.isCancelPermitted()).thenReturn(false);
            fixture.receive();
            ArgumentCaptor<CancelTradeMessage> reply = ArgumentCaptor.forClass(CancelTradeMessage.class);
            verify(fixture.mailbox).sendEncryptedMailboxMessage(any(), any(), reply.capture(), any());
            assertTrue(reply.getValue().isDeclined());
            assertEquals(CancelState.UNDEFINED, fixture.peer.getCancelState());

            // unlike a request, the decline is sent again while the trade cannot be canceled
            fixture.resend();
            verify(fixture.mailbox, times(2)).sendEncryptedMailboxMessage(any(), any(), eq(reply.getValue()), any());
        }
    }

    @Test
    public void testIneligibleCancelDeclineDoesNotGetAnotherDecline() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.isCancelPermitted()).thenReturn(false);
            fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "decline", true, null, null));
            verify(fixture.mailbox, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());
        }
    }

    @Test
    public void testPublishedCancelDoesNotGetDecline() {
        try (CancelFixture fixture = new CancelFixture()) {
            when(fixture.trade.isCancelPermitted()).thenReturn(false);
            when(fixture.trade.isPayoutPublished()).thenReturn(true);
            fixture.receive();
            verify(fixture.mailbox, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());
            verify(fixture.mailbox).removeMailboxMsg(fixture.message);
        }
    }

    @Test
    public void testCancelResendsRemainBoundedWithNewMultisigData() {
        try (CancelFixture fixture = new CancelFixture()) {
            fixture.self.setCancelState(CancelState.REQUESTED);
            for (int i = 0; i <= TradeProtocol.MAX_ATTEMPTS; i++) {
                fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "uid-" + i, false, null, "multisig-" + i));
            }
            verify(fixture.trade, times(TradeProtocol.MAX_ATTEMPTS)).createCancelPayoutTx();
            verify(fixture.manager, times(TradeProtocol.MAX_ATTEMPTS)).sendAckMessage(any(), any(), any(), eq(true), any(), any()); // the unanswered request stays for a restart
        }
    }

    @Test
    public void testCancelMessagesNotifyOnce() {
        try (CancelFixture fixture = new CancelFixture(); MockedStatic<HavenoUtils> sounds = mockStatic(HavenoUtils.class)) {
            when(fixture.trade.isDepositsUnlocked()).thenReturn(false); // the peer's wallet can see the unlock first
            fixture.receive();
            fixture.receive(); // a repeated request is no news
            sounds.verify(HavenoUtils::playChimeSound);
            verify(fixture.notifications).sendTradeNotification(fixture.trade, "Cancel Requested", "The buyer has asked to cancel the trade");

            // a seller who asked waits for the buyer, who can complete the cancel once the seller agrees
            fixture.self.setCancelState(CancelState.REQUESTED);
            fixture.peer.setCancelState(CancelState.UNDEFINED);
            fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "ask", false, null, "multisig"));
            sounds.verify(HavenoUtils::playChimeSound);
            fixture.peer.setCancelState(CancelState.UNDEFINED);
            when(fixture.trade.isSeller()).thenReturn(false);
            when(fixture.trade.isBuyer()).thenReturn(true);
            fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "agree", false, "cancel-payout", "multisig"));
            sounds.verify(HavenoUtils::playChimeSound, times(2));
            verify(fixture.notifications).sendTradeNotification(fixture.trade, "Cancel Agreed", "The seller has agreed to cancel the trade");

            fixture.peer.setCancelState(CancelState.UNDEFINED);
            for (int i = 0; i < 2; i++) fixture.receive(new CancelTradeMessage("trade-id", fixture.peer.getNodeAddress(), "decline-" + i, true, null, null));
            assertEquals(CancelState.DECLINED, fixture.self.getCancelState());
            sounds.verify(HavenoUtils::playChimeSound, times(3));
            verify(fixture.notifications).sendTradeNotification(fixture.trade, "Cancel Declined", "The seller has declined to cancel the trade");
            verify(fixture.notifications, times(3)).sendTradeNotification(any(), anyString(), anyString());
        }
    }

    @Test
    public void testFailedCancelNotificationKeepsMessageProcessed() {
        try (CancelFixture fixture = new CancelFixture()) {
            doThrow(new NullPointerException("no volume")).when(fixture.notifications).sendTradeNotification(any(), anyString(), anyString());
            fixture.receive();
            assertEquals(CancelState.REQUESTED, fixture.peer.getCancelState());
            verify(fixture.manager).sendAckMessage(any(), any(), eq(fixture.message), eq(true), any(), any());
            verify(fixture.mailbox).removeMailboxMsg(fixture.message);
        }
    }

    private static class CancelFixture implements AutoCloseable {
        private final Trade trade = mock(Trade.class);
        private final TradePeer self = new TradePeer();
        private final TradePeer peer = new TradePeer();
        private final TradeManager manager = mock(TradeManager.class);
        private final MailboxMessageService mailbox = mock(MailboxMessageService.class);
        private final CancelTradeMessage message = new CancelTradeMessage("trade-id", new NodeAddress("peer.onion", 9999), "uid", false, null, "multisig");
        private final MoneroTxWallet payout = mock(MoneroTxWallet.class, RETURNS_DEEP_STUBS);
        private final MockedStatic<ThreadUtils> threads = mockStatic(ThreadUtils.class);
        private final MockedStatic<UserThread> timers = mockStatic(UserThread.class);
        private final CoreNotificationService notifications = mock(CoreNotificationService.class);
        private final CoreNotificationService originalNotifications = HavenoUtils.notificationService;
        private final XmrConnectionService connectionService = mock(XmrConnectionService.class);
        private final List<Runnable> resends = new ArrayList<>();
        private final List<Long> resendDelayMins = new ArrayList<>();
        private final TestProtocol protocol;

        private CancelFixture() {
            threads.when(() -> ThreadUtils.execute(any(Runnable.class), anyString())).thenAnswer(invocation -> {
                invocation.getArgument(0, Runnable.class).run();
                return null;
            });
            timers.when(() -> UserThread.runAfter(any(Runnable.class), anyLong(), eq(TimeUnit.MINUTES))).thenAnswer(invocation -> {
                Runnable resend = invocation.getArgument(0, Runnable.class);
                resends.add(resend);
                resendDelayMins.add(invocation.getArgument(1, Long.class));
                Timer timer = mock(Timer.class);
                doAnswer(ignored -> resends.remove(resend)).when(timer).stop();
                return timer;
            });
            ProcessModel process = mock(ProcessModel.class, withSettings().useConstructor("trade-id", "account", mock(PubKeyRing.class)).defaultAnswer(RETURNS_DEEP_STUBS));
            when(process.isCancelMessageProcessed(anyString())).thenCallRealMethod();
            doCallRealMethod().when(process).setCancelMessageProcessed(anyString());
            when(process.getTradeManager()).thenReturn(manager);
            when(process.getP2PService().getMailboxMessageService()).thenReturn(mailbox);
            when(process.getMyNodeAddress()).thenReturn(new NodeAddress("self.onion", 9999));
            when(trade.getProcessModel()).thenReturn(process);
            when(trade.getId()).thenReturn("trade-id");
            when(trade.getLock()).thenReturn(new Object());
            when(trade.getSelf()).thenReturn(self);
            when(trade.getArbitrator()).thenReturn(new TradePeer());
            when(trade.getTradePeer()).thenReturn(peer);
            when(trade.getTradePeer(message.getSenderNodeAddress())).thenReturn(peer);
            when(trade.getVerifiedTradePeer(any())).thenReturn(peer);
            peer.setNodeAddress(message.getSenderNodeAddress());
            peer.setPubKeyRing(mock(PubKeyRing.class));
            when(trade.getBuyer()).thenReturn(peer);
            when(trade.isDepositRequested()).thenReturn(true);
            when(trade.isSeller()).thenReturn(true);
            when(trade.isInitialized()).thenReturn(true);
            when(trade.isCancelPermitted()).thenReturn(true);
            when(trade.isCancelActionable()).thenCallRealMethod();
            when(trade.isDepositsUnlocked()).thenReturn(true);
            HavenoUtils.notificationService = notifications;
            when(payout.getTxSet().getMultisigTxHex()).thenReturn("cancel-payout");
            when(trade.createCancelPayoutTx()).thenReturn(payout);
            protocol = new TestProtocol(trade);
        }

        private MoneroWallet prepareCancelWallet() throws Exception {
            MoneroWallet wallet = mock(MoneroWallet.class);
            XmrWalletService walletService = mock(XmrWalletService.class);
            setField(XmrWalletBase.class, trade, "wallet", wallet);
            setField(XmrWalletBase.class, trade, "walletLock", new Object());
            setField(XmrWalletBase.class, trade, "xmrConnectionService", connectionService);
            setField(Trade.class, trade, "pollLock", new Object());
            setField(Trade.class, trade, "xmrWalletService", walletService);
            setField(Trade.class, trade, "processModel", trade.getProcessModel());
            when(trade.getWallet()).thenReturn(wallet);
            when(trade.isBuyer()).thenReturn(true);
            when(trade.isSeller()).thenReturn(false);
            when(trade.getBuyer()).thenReturn(self);
            when(trade.getSeller()).thenReturn(peer);
            self.setDepositTx(new MoneroTxWallet().setIncomingTransfers(List.of(new MoneroIncomingTransfer().setAmount(BigInteger.valueOf(BUYER_DEPOSIT)))));
            peer.setDepositTx(new MoneroTxWallet().setIncomingTransfers(List.of(new MoneroIncomingTransfer().setAmount(BigInteger.valueOf(BUYER_DEPOSIT + AMOUNT)))));
            Contract contract = mock(Contract.class);
            when(contract.getBuyerPayoutAddressString()).thenReturn("buyer-address");
            when(contract.getSellerPayoutAddressString()).thenReturn("seller-address");
            when(trade.getContract()).thenReturn(contract);
            MoneroTxWallet tx = new MoneroTxWallet().setFee(BigInteger.TEN).setWeight(100L)
                    .setUnlockTime(BigInteger.ZERO).setChangeAmount(BigInteger.ZERO)
                    .setOutputSum(BigInteger.valueOf(BUYER_DEPOSIT * 2 + AMOUNT - 10))
                    .setOutgoingTransfer(new MoneroOutgoingTransfer().setDestinations(List.of(
                            new MoneroDestination("buyer-address", BigInteger.valueOf(BUYER_DEPOSIT - 5)),
                            new MoneroDestination("seller-address", BigInteger.valueOf(BUYER_DEPOSIT + AMOUNT - 5)))));
            MoneroTxSet txSet = new MoneroTxSet().setTxs(List.of(tx));
            when(wallet.describeTxSet(any())).thenReturn(txSet);
            when(wallet.describeMultisigTxSet("signed-cancel")).thenReturn(txSet);
            MoneroMultisigSignResult signed = new MoneroMultisigSignResult();
            signed.setSignedMultisigTxHex("signed-cancel");
            when(wallet.signMultisigTxHex("cancel-payout")).thenReturn(signed);
            when(wallet.getUnlockedBalance()).thenReturn(BigInteger.valueOf(BUYER_DEPOSIT * 2 + AMOUNT));
            when(walletService.getFeeEstimate(100L)).thenReturn(BigInteger.TEN);
            when(trade.isCancelSigned()).thenCallRealMethod();
            doCallRealMethod().when(trade).processCancelPayoutTx(anyString());
            return wallet;
        }

        // runs the next scheduled resend
        private void resend() {
            if (!resends.isEmpty()) resends.remove(0).run();
        }

        private void receive() {
            receive(message);
        }

        private void receive(NetworkEnvelope received) {
            receive(protocol, received);
        }

        private void receive(TradeProtocol protocol, NetworkEnvelope received) {
            DecryptedMessageWithPubKey decrypted = mock(DecryptedMessageWithPubKey.class);
            when(decrypted.getNetworkEnvelope()).thenReturn(received);
            protocol.onMailboxMessageAdded(decrypted, peer.getNodeAddress());
        }

        private void receiveDirect(NetworkEnvelope received, NodeAddress deliverer) {
            DecryptedMessageWithPubKey decrypted = mock(DecryptedMessageWithPubKey.class);
            when(decrypted.getNetworkEnvelope()).thenReturn(received);
            protocol.onDirectMessage(decrypted, deliverer);
        }

        @Override
        public void close() {
            HavenoUtils.notificationService = originalNotifications;
            timers.close();
            threads.close();
        }
    }

    private static void setField(Class<?> type, Object target, String name, Object value) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static class TestProtocol extends TradeProtocol {

        private TestProtocol(Trade trade) {
            super(trade);
        }

        @Override
        public Class<? extends TradeTask>[] getDepositsConfirmedTasks() {
            return null;
        }

        private void complete(NodeAddress sender, TradeMessage message) {
            latchTrade();
            handleTaskRunnerSuccess(sender, message);
        }

        private void receive(PaymentReceivedMessage message) {
            handle(message, message.getSenderNodeAddress());
        }

        private void onRestart() {
            onInitializeAfterMailboxMessages();
        }
    }

    private static void assertPeerPaymentAccountRejected(PaymentAccountPayload payload, String method) throws Exception {
        for (boolean maker : List.of(true, false)) {
            Trade trade = tradeWithPeerPaymentAccount(maker, payload, method);
            RuntimeException e = assertThrows(RuntimeException.class, () -> trade.decryptPeerPaymentAccountPayload(trade.getTradePeer().getPaymentAccountKey()));
            assertTrue(e.getCause() instanceof IllegalArgumentException, String.valueOf(e.getCause()));
            assertNull(trade.getTradePeer().getPaymentAccountPayload());
            assertFalse(trade.getProcessModel().getPaymentAccountDecryptedProperty().get());
        }
    }

    private static Trade tradeWithPeerPaymentAccount(boolean maker, PaymentAccountPayload payload, String method) throws Exception {
        Trade trade = newTrade(maker);
        SecretKey key = Encryption.generateSecretKey(256);
        trade.getTradePeer().setPaymentAccountKey(key.getEncoded());
        trade.getTradePeer().setEncryptedPaymentAccountPayload(Encryption.encrypt(payload.toProtoMessage().toByteArray(), key));
        Contract contract = mock(Contract.class);
        when(contract.getMakerPaymentAccountPayloadHash()).thenReturn(payload.getHash());
        when(contract.getTakerPaymentAccountPayloadHash()).thenReturn(payload.getHash());
        when(contract.getMakerPaymentMethodId()).thenReturn(method);
        when(contract.getTakerPaymentMethodId()).thenReturn(method);
        trade.setContract(contract);
        return trade;
    }

    private static Trade fundedTrade(boolean maker) {
        Trade trade = newTrade(maker);
        OfferPayload payload = mock(OfferPayload.class);
        when(trade.getOffer().getOfferPayload()).thenReturn(payload);
        when(payload.getBuyerSecurityDepositForTradeAmount(trade.getAmount())).thenReturn(BigInteger.valueOf(BUYER_DEPOSIT));
        when(payload.getSellerSecurityDepositForTradeAmount(trade.getAmount())).thenReturn(BigInteger.valueOf(BUYER_DEPOSIT));
        for (TradePeer trader : List.of(trade.getBuyer(), trade.getSeller())) {
            boolean buyer = trader == trade.getBuyer();
            BigInteger received = BigInteger.valueOf((buyer ? 0 : AMOUNT) + BUYER_DEPOSIT - 10);
            trader.setDepositTxHash(buyer ? "buyer" : "seller");
            trader.setDepositTxFee(BigInteger.TEN);
            trader.setDepositTx(new MoneroTxWallet().setHash(trader.getDepositTxHash()).setFee(BigInteger.TEN)
                    .setIsConfirmed(true).setIsFailed(false).setNumConfirmations(20L)
                    .setIncomingTransfers(List.of(new MoneroIncomingTransfer().setAmount(received))));
        }
        return trade;
    }

    private static Trade newTrade(boolean maker) {
        Offer offer = mock(Offer.class);
        when(offer.getId()).thenReturn("offer");
        when(offer.getDirection()).thenReturn(OfferDirection.SELL);
        ProcessModel processModel = new ProcessModel("offer", "account", null);
        processModel.applyTransient(null, mock(TradeManager.class), offer);
        XmrWalletService walletService = mock(XmrWalletService.class);
        return maker ? new SellerAsMakerTrade(offer, BigInteger.valueOf(AMOUNT), 1, walletService, processModel, "uid", null, null, null, null)
                : new BuyerAsTakerTrade(offer, BigInteger.valueOf(AMOUNT), 1, walletService, processModel, "uid", null, null, null, null);
    }

    private static Trade mockTrade(boolean isPaymentReceived, Dispute... disputes) {
        TradePeer buyer = new TradePeer();
        buyer.setSecurityDeposit(BigInteger.valueOf(BUYER_DEPOSIT));
        Offer offer = mock(Offer.class, RETURNS_DEEP_STUBS);
        Trade trade = mock(Trade.class);
        when(trade.isPayoutPublished()).thenReturn(true);
        when(trade.isPaymentReceived()).thenReturn(isPaymentReceived);
        when(trade.isSeller()).thenReturn(true);
        when(trade.getOffer()).thenReturn(offer);
        when(trade.getBuyer()).thenReturn(buyer);
        when(trade.getAmount()).thenReturn(BigInteger.valueOf(AMOUNT));
        when(trade.getDisputes()).thenReturn(List.of(disputes));
        when(trade.getArbitratedBuyerGain()).thenCallRealMethod();
        when(trade.shouldPublishTradeStatistics()).thenCallRealMethod();
        return trade;
    }

    private static Dispute mockDispute(Winner winner, long buyerPayoutAmount, long closeDate) {
        DisputeResult disputeResult = new DisputeResult("tradeId", 0);
        disputeResult.setWinner(winner);
        disputeResult.setBuyerPayoutAmountBeforeCost(BigInteger.valueOf(buyerPayoutAmount));
        disputeResult.setCloseDate(new Date(closeDate));
        Dispute dispute = mock(Dispute.class);
        when(dispute.getDisputeResultProperty()).thenReturn(new SimpleObjectProperty<>(disputeResult));
        return dispute;
    }
}
