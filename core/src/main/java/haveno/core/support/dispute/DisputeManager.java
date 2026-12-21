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

package haveno.core.support.dispute;

import haveno.common.ThreadUtils;
import haveno.common.UserThread;
import haveno.common.app.Version;
import haveno.common.config.Config;
import haveno.common.crypto.Hash;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.PubKeyRing;
import haveno.common.handlers.FaultHandler;
import haveno.common.handlers.ResultHandler;
import haveno.common.util.MathUtils;
import haveno.common.util.Tuple2;
import haveno.core.api.XmrConnectionService;
import haveno.core.api.CoreNotificationService;
import haveno.core.locale.CurrencyUtil;
import haveno.core.locale.Res;
import haveno.core.monetary.CryptoMoney;
import haveno.core.monetary.Price;
import haveno.core.monetary.TraditionalMoney;
import haveno.core.offer.OfferPayload;
import haveno.core.offer.OpenOfferManager;
import haveno.core.provider.price.MarketPrice;
import haveno.core.provider.price.PriceFeedService;
import haveno.core.support.SupportManager;
import haveno.core.support.dispute.messages.DisputeClosedMessage;
import haveno.core.support.dispute.messages.DisputeOpenedMessage;
import haveno.core.support.messages.ChatMessage;
import haveno.core.support.messages.SupportMessage;
import haveno.core.trade.ArbitratorTrade;
import haveno.core.trade.ClosedTradableManager;
import haveno.core.trade.Contract;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.SellerTrade;
import haveno.core.trade.Trade;
import haveno.core.trade.Trade.DisputeState;
import haveno.core.trade.TradeManager;
import haveno.core.trade.protocol.ArbitratorProtocol;
import haveno.core.trade.protocol.TradePeer;
import haveno.core.xmr.wallet.Restrictions;
import haveno.core.xmr.wallet.TradeWalletService;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.network.p2p.BootstrapListener;
import haveno.network.p2p.DecryptedMessageWithPubKey;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.SendMailboxMessageListener;
import javafx.beans.property.IntegerProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import javax.annotation.Nullable;

import org.apache.commons.lang3.exception.ExceptionUtils;

import java.math.BigInteger;
import java.security.KeyPair;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;



@Slf4j
public abstract class DisputeManager<T extends DisputeList<Dispute>> extends SupportManager {
    protected final TradeWalletService tradeWalletService;
    protected final XmrWalletService xmrWalletService;
    protected final ClosedTradableManager closedTradableManager;
    protected final OpenOfferManager openOfferManager;
    protected final KeyRing keyRing;
    protected final DisputeListService<T> disputeListService;
    private final Config config;
    private final PriceFeedService priceFeedService;
    private final Set<String> processedDisputeOpenedMessageUids = ConcurrentHashMap.newKeySet();
    protected String pendingOutgoingMessage;

    @Getter
    protected final ObservableList<DisputeValidation.ValidationException> validationExceptions =
            FXCollections.observableArrayList();

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Constructor
    ///////////////////////////////////////////////////////////////////////////////////////////

    public DisputeManager(P2PService p2PService,
                          TradeWalletService tradeWalletService,
                          XmrWalletService xmrWalletService,
                          XmrConnectionService xmrConnectionService,
                          CoreNotificationService notificationService,
                          TradeManager tradeManager,
                          ClosedTradableManager closedTradableManager,
                          OpenOfferManager openOfferManager,
                          KeyRing keyRing,
                          DisputeListService<T> disputeListService,
                          Config config,
                          PriceFeedService priceFeedService) {
        super(p2PService, xmrConnectionService, xmrWalletService, notificationService, tradeManager);

        this.tradeWalletService = tradeWalletService;
        this.xmrWalletService = xmrWalletService;
        this.closedTradableManager = closedTradableManager;
        this.openOfferManager = openOfferManager;
        this.keyRing = keyRing;
        this.disputeListService = disputeListService;
        this.config = config;
        this.priceFeedService = priceFeedService;
        clearPendingMessage();
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Implement template methods
    ///////////////////////////////////////////////////////////////////////////////////////////

    public KeyPair getSignatureKeyPair() {
        return keyRing.getSignatureKeyPair();
    }

    @Override
    public void requestPersistence() {
        tradeManager.requestPersistence();
        disputeListService.requestPersistence();
    }

    public void requestPersistence(Trade trade) {
        trade.requestPersistence();
        disputeListService.requestPersistence();
    }

    @Override
    public void persistNow(@Nullable Runnable completeHandler) {
        tradeManager.persistNow(null);
        disputeListService.persistNow(completeHandler);
    }

    @Override
    public NodeAddress getPeerNodeAddress(ChatMessage message) {
        Optional<Dispute> disputeOptional = findDispute(message);
        if (disputeOptional.isEmpty()) {
            log.warn("Could not find dispute for tradeId = {} traderId = {}",
                    message.getTradeId(), message.getTraderId());
            return null;
        }
        return getNodeAddressPubKeyRingTuple(disputeOptional.get()).first;
    }

    @Override
    public PubKeyRing getPeerPubKeyRing(ChatMessage message) {
        Optional<Dispute> disputeOptional = findDispute(message);
        if (disputeOptional.isEmpty()) {
            log.warn("Could not find dispute for tradeId = {} traderId = {}",
                    message.getTradeId(), message.getTraderId());
            return null;
        }

        return getNodeAddressPubKeyRingTuple(disputeOptional.get()).second;
    }

    @Override
    public List<ChatMessage> getAllChatMessages(String tradeId) {
        synchronized (getDisputeList().getList()) {
            return getDisputeList().stream()
                    .filter(dispute -> dispute.getTradeId().equals(tradeId))
                    .flatMap(dispute -> dispute.getChatMessages().stream())
                    .collect(Collectors.toList());
        }
    }

    @Override
    public boolean channelOpen(ChatMessage message) {
        return findDispute(message).isPresent();
    }

    @Override
    public void addAndPersistChatMessage(ChatMessage message) {
        findDispute(message).ifPresent(dispute -> {
            if (dispute.getChatMessages().stream().noneMatch(m -> m.getUid().equals(message.getUid()))) {
                dispute.addAndPersistChatMessage(message);
                requestPersistence();
            } else {
                log.warn("We got a chatMessage that we have already stored. UId = {} TradeId = {}",
                        message.getUid(), message.getTradeId());
            }
        });
    }


    @Override
    protected void onSupportMessage(DecryptedMessageWithPubKey decryptedMessageWithPubKey, SupportMessage message) {
        super.onSupportMessage(decryptedMessageWithPubKey, message);
        if (message instanceof DisputeClosedMessage) verifyDisputeClosedMessageSender(decryptedMessageWithPubKey, (DisputeClosedMessage) message);
        if (message instanceof ChatMessage) verifyChatMessageSender(decryptedMessageWithPubKey, (ChatMessage) message);
    }

    // a DisputeClosedMessage is only valid from the trade's arbitrator and for this trader's own dispute,
    // since the counterparty can pass on its own ruling with the arbitrator's signature
    private void verifyDisputeClosedMessageSender(DecryptedMessageWithPubKey decryptedMessageWithPubKey, DisputeClosedMessage message) {
        Trade trade = tradeManager.getTrade(message.getTradeId());
        if (trade == null) throw new IllegalStateException("DisputeClosedMessage for unknown trade " + message.getTradeId() + " cannot be verified"); // fail closed
        if (trade.getVerifiedTradePeer(decryptedMessageWithPubKey) != trade.getArbitrator()) {
            throw new IllegalStateException("DisputeClosedMessage for trade " + message.getTradeId() + " was not sent by the trade's arbitrator");
        }
        if (message.getDisputeResult().getTraderId() != trade.getSelf().getPubKeyRing().hashCode()) {
            throw new IllegalStateException("DisputeClosedMessage for trade " + message.getTradeId() + " is not for this trader's dispute");
        }
    }

    // a trader's dispute chat message must carry the trader's own id and authorship flags, so it can neither
    // be planted in the counterparty's dispute nor rendered as an agent-authored or system message
    private void verifyChatMessageSender(DecryptedMessageWithPubKey decryptedMessageWithPubKey, ChatMessage message) {
        Trade trade = tradeManager.getTrade(message.getTradeId());
        if (trade == null) throw new IllegalStateException("ChatMessage for unknown trade " + message.getTradeId() + " cannot be verified"); // fail closed
        TradePeer sender = trade.getVerifiedTradePeer(decryptedMessageWithPubKey);
        if (sender == trade.getArbitrator()) {
            if (message.isSenderIsTrader()) throw new IllegalStateException("ChatMessage from the arbitrator claims trader authorship for trade " + message.getTradeId());
        } else if (sender == null || sender.getPubKeyRing().hashCode() != message.getTraderId() || !message.isSenderIsTrader() || message.isSystemMessage()) {
            throw new IllegalStateException("ChatMessage trader identity does not match the signed message sender for trade " + message.getTradeId());
        }
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Abstract methods
    ///////////////////////////////////////////////////////////////////////////////////////////

    // We get this message at both peers. The dispute object is in context of the trader
    public abstract void handle(DisputeClosedMessage disputeClosedMessage);

    public abstract NodeAddress getAgentNodeAddress(Dispute dispute);

    public abstract void cleanupDisputes();

    protected abstract String getDisputeInfo(Dispute dispute);

    protected abstract String getDisputeIntroForPeer(String disputeInfo);

    protected abstract String getDisputeIntroForDisputeCreator(String disputeInfo);


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Delegates for disputeListService
    ///////////////////////////////////////////////////////////////////////////////////////////

    public IntegerProperty getNumOpenDisputes() {
        return disputeListService.getNumOpenDisputes();
    }

    public ObservableList<Dispute> getDisputesAsObservableList() {
        synchronized(disputeListService.getDisputeList().getList()) {
            return disputeListService.getObservableList();
        }
    }

    public String getNrOfDisputes(boolean isBuyer, Contract contract) {
        return disputeListService.getNrOfDisputes(isBuyer, contract);
    }

    protected T getDisputeList() {
        synchronized(disputeListService.getDisputeList().getList()) {
            return disputeListService.getDisputeList();
        }
    }

    public Set<String> getDisputedTradeIds() {
        return disputeListService.getDisputedTradeIds();
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // API
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Override
    public void onAllServicesInitialized() {
        mergeDuplicateDisputes(); // recover persisted duplicates before processing messages
        super.onAllServicesInitialized();
        disputeListService.onAllServicesInitialized();

        p2PService.addP2PServiceListener(new BootstrapListener() {
            @Override
            public void onDataReceived() {
                tryApplyMessages();
            }
        });

        xmrWalletService.downloadPercentageProperty().addListener((observable, oldValue, newValue) -> {
            if (xmrWalletService.isSyncedWithinTolerance())
                tryApplyMessages();
        });

        tryApplyMessages();
        cleanupDisputes();

        List<Dispute> disputes = getDisputeList().getList();
        synchronized (disputes) {
            disputes.forEach(dispute -> {
                try {
                    Trade trade = tradeManager.getTrade(dispute.getTradeId());
                    if (trade != null) DisputeValidation.validateNodeAddresses(dispute, config, trade);
                } catch (DisputeValidation.ValidationException e) {
                    log.error(e.toString());
                    validationExceptions.add(e);
                }
            });
        }

        maybeClearSensitiveData();
    }

    public boolean isTrader(Dispute dispute) {
        return keyRing.getPubKeyRing().equals(dispute.getTraderPubKeyRing());
    }

    public Optional<Dispute> findOwnDispute(String tradeId) {
        synchronized (getDisputeList().getList()) {
            T disputeList = getDisputeList();
            if (disputeList == null) {
                log.warn("disputes is null");
                return Optional.empty();
            }
            return disputeList.stream().filter(e -> e.getTradeId().equals(tradeId)).findAny();
        }
    }

    public void maybeClearSensitiveData() {
        log.info("{} checking closed disputes eligibility for having sensitive data cleared", super.getClass().getSimpleName());
        Instant safeDate = closedTradableManager.getSafeDateForSensitiveDataClearing();
        synchronized (getDisputeList().getList()) {
            getDisputeList().getList().stream()
                    .filter(e -> e.isClosed())
                    .filter(e -> e.getOpeningDate().toInstant().isBefore(safeDate))
                    .forEach(Dispute::maybeClearSensitiveData);
            requestPersistence();
        }
    }

    // merge and remove disputes with the same id, caused by duplicate message processing
    private void mergeDuplicateDisputes() {
        synchronized (getDisputeList().getList()) {

            // group disputes by id
            Map<String, List<Dispute>> disputesById = new LinkedHashMap<>();
            for (Dispute dispute : getDisputeList().getList()) disputesById.computeIfAbsent(dispute.getId(), id -> new ArrayList<>()).add(dispute);

            // merge each group's chat messages into its most resolved dispute
            List<Dispute> duplicates = new ArrayList<>();
            for (List<Dispute> group : disputesById.values()) {
                if (group.size() == 1) continue;
                Dispute original = getMostResolvedDispute(group);
                for (Dispute duplicate : group) {
                    if (duplicate == original) continue;
                    if (original.getDisputePayoutTxId() == null) original.setDisputePayoutTxId(duplicate.getDisputePayoutTxId());
                    mergeChatMessages(duplicate, original);
                    duplicates.add(duplicate);
                }
            }

            // remove duplicates by identity, since disputes sharing an id are equal
            for (Dispute duplicate : duplicates) {
                log.warn("Removing duplicate dispute, tradeId={}, disputeId={}", duplicate.getTradeId(), duplicate.getId());
                getDisputeList().getList().removeIf(e -> e == duplicate);
            }
            if (!duplicates.isEmpty()) requestPersistence();
        }
    }

    // prefer the dispute holding the agent's newest resolution so it is not lost when duplicates are removed
    private static Dispute getMostResolvedDispute(List<Dispute> disputes) {
        return disputes.stream().filter(dispute -> dispute.getDisputeResultProperty().get() != null)
                .max(Comparator.comparing((Dispute dispute) -> dispute.getDisputeResultProperty().get().getCloseDate()))
                .or(() -> disputes.stream().filter(Dispute::isClosed).findFirst())
                .orElse(disputes.get(0));
    }

    private static void mergeChatMessages(Dispute from, Dispute to) {
        List<ChatMessage> messages;
        synchronized (from.getChatMessages()) {
            messages = new ArrayList<>(from.getChatMessages());
        }
        synchronized (to.getChatMessages()) {
            for (ChatMessage message : messages) {
                if (to.getChatMessages().stream().noneMatch(m -> m.getUid().equals(message.getUid()))) to.addAndPersistChatMessage(message);
            }
            to.getChatMessages().sort(Comparator.comparingLong(ChatMessage::getDate)); // keep chronological so the last message stays the latest
        }
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Dispute handling
    ///////////////////////////////////////////////////////////////////////////////////////////

    // trader sends message to arbitrator to open dispute
    public void sendDisputeOpenedMessage(Dispute dispute,
                                            ResultHandler resultHandler,
                                            FaultHandler faultHandler) {

        // get trade
        Trade trade = tradeManager.getTrade(dispute.getTradeId());
        if (trade == null) {
            String errorMsg = "Dispute trade does not exist, tradeId=" + dispute.getTradeId();
            faultHandler.handleFault(errorMsg, new IllegalStateException(errorMsg));
            return;
        }

        // update dispute state
        trade.setDisputeState(Trade.DisputeState.DISPUTE_PREPARING);

        // open dispute on trade thread
        ThreadUtils.execute(() -> {

            // try to send dispute
            try {
                sendDisputeOpenedMessageAux(trade, dispute, resultHandler, (errorMessage, throwable) -> {
                    log.warn("Failed to open dispute for trade: " + dispute.getTradeId() + ": " + errorMessage, throwable);
                    removeDisputes(trade);
                    faultHandler.handleFault(errorMessage, throwable);
                });
            } catch (Exception e) {
                String errorMsg = "Failed to open dispute for trade " + dispute.getTradeId() + ": " + e.getMessage();
                log.error(errorMsg, e);
                removeDisputes(trade);
                faultHandler.handleFault(errorMsg, e);
            }
        }, trade.getId());
    }

    private void sendDisputeOpenedMessageAux(Trade trade,
                                             Dispute dispute,
                                             ResultHandler resultHandler,
                                             FaultHandler faultHandler) {
        log.info("Opening dispute for {} {}, dispute {}",
                trade.getClass().getSimpleName(), dispute.getTradeId(), dispute.getId());

        // arbitrator cannot open disputes
        if (trade.isArbitrator()) {
            String errorMsg = "Arbitrators cannot open disputes.";
            faultHandler.handleFault(errorMsg, new IllegalStateException(errorMsg));
            return;
        }

        // verify deposits unlocked or one is missing
        if (trade.getPhase().ordinal() < Trade.Phase.DEPOSITS_UNLOCKED.ordinal() && !trade.isMissingUnlockedDepositTx()) {
            String errorMsg = Res.get("portfolio.pending.error.depositTxNotConfirmed");
            faultHandler.handleFault(errorMsg, new IllegalStateException(errorMsg));
            return;
        }

        // skip if payout is confirmed
        if (trade.isPayoutConfirmed()) {
            String errorMsg = "Cannot open dispute because payout is already confirmed for " + trade.getClass().getSimpleName() + " " + trade.getId();
            faultHandler.handleFault(errorMsg, new IllegalStateException(errorMsg));
            return;
        }

        // set dispute
        T disputeList = getDisputeList();
        synchronized (disputeList.getList()) {

            // add if new; re-opening reuses the stored dispute (identified by tradeId + traderId),
            // keeping its ruling, which the closeDate ordering supersedes once the dispute is re-opened
            Optional<Dispute> storedDisputeOptional = findDispute(dispute);
            boolean reOpen = storedDisputeOptional.isPresent();
            if (reOpen) {
                dispute = storedDisputeOptional.get();
            } else {
                addDisputeIfNew(disputeList, dispute);
            }
        }

        // save state
        persistNow(null);

        // add dispute system message once
        boolean hasSystemMessage = dispute.getChatMessages().stream().anyMatch(ChatMessage::isSystemMessage);
        if (!hasSystemMessage) {
            String disputeInfo = getDisputeInfo(dispute);
            String sysMsg = dispute.isSupportTicket() ?
                    Res.get("support.youOpenedTicket", disputeInfo, Version.VERSION) :
                    Res.get("support.youOpenedDispute", disputeInfo, Version.VERSION);
            ChatMessage chatMessage = new ChatMessage(
                    getSupportType(),
                    dispute.getTradeId(),
                    keyRing.getPubKeyRing().hashCode(),
                    false,
                    Res.get("support.systemMsg", sysMsg),
                    p2PService.getAddress());
            chatMessage.setSystemMessage(true);
            dispute.addAndPersistChatMessage(chatMessage);
        }
        ChatMessage chatMessage = dispute.getChatMessages().get(dispute.getChatMessages().size() - 1); // last message // TODO: why can't this be assigned to local variable above?

        // update wallet
        try {
            trade.updateWallet();
        } catch (Exception e) {
            if (!trade.isShutDownStarted()) log.error("Failed to import multisig hex", e);
        }

        // abort if shutting down
        if (trade.isShutDownStarted()) {
            String errorMsg = "Aborting opening dispute for " + trade.getClass().getSimpleName() + " " + trade.getId() + " because shut down is started";
            faultHandler.handleFault(errorMsg, new IllegalStateException(errorMsg));
            return;
        }

        // try to export latest multisig info
        try {
            trade.exportMultisigHex();
            if (trade instanceof SellerTrade) {
                trade.getProcessModel().setPaymentSentPayoutTxStale(true); // exporting multisig hex will invalidate previously unsigned payout txs
                trade.getSelf().setUnsignedPayoutTxHex(null);
            }
        } catch (Exception e) {
            if (!trade.isShutDownStarted()) log.error("Failed to export multisig hex", e);
        }

        // abort if shutting down
        if (trade.isShutDownStarted()) {
            String errorMsg = "Aborting opening dispute for " + trade.getClass().getSimpleName() + " " + trade.getId() + " because shut down is started";
            faultHandler.handleFault(errorMsg, new IllegalStateException(errorMsg));
            return;
        }

        // create dispute opened message
        NodeAddress agentNodeAddress = getAgentNodeAddress(dispute);
        DisputeOpenedMessage disputeOpenedMessage = new DisputeOpenedMessage(dispute,
                p2PService.getAddress(),
                UUID.randomUUID().toString(),
                getSupportType(),
                trade.getSelf().getUpdatedMultisigHex(),
                trade.getArbitrator().getPaymentSentMessage());
        log.info("Send {} to peer {}. tradeId={}, openNewDisputeMessage.uid={}, " +
                "chatMessage.uid={}",
                disputeOpenedMessage.getClass().getSimpleName(), agentNodeAddress,
                disputeOpenedMessage.getTradeId(), disputeOpenedMessage.getUid(),
                chatMessage.getUid());
        recordPendingMessage(disputeOpenedMessage.getClass().getSimpleName());

        // send dispute opened message
        mailboxMessageService.sendEncryptedMailboxMessage(agentNodeAddress,
                dispute.getAgentPubKeyRing(),
                disputeOpenedMessage,
                new SendMailboxMessageListener() {
                    @Override
                    public void onArrived() {
                        log.info("{} arrived at peer {}. tradeId={}, openNewDisputeMessage.uid={}, " +
                                "chatMessage.uid={}",
                                disputeOpenedMessage.getClass().getSimpleName(), agentNodeAddress,
                                disputeOpenedMessage.getTradeId(), disputeOpenedMessage.getUid(),
                                chatMessage.getUid());
                        clearPendingMessage();

                        // We use the chatMessage wrapped inside the openNewDisputeMessage for
                        // the state, as that is displayed to the user and we only persist that msg
                        chatMessage.setArrived(true);
                        trade.advanceDisputeState(Trade.DisputeState.DISPUTE_REQUESTED);
                        persistNow(null);
                        if (resultHandler != null) resultHandler.handleResult();
                    }

                    @Override
                    public void onStoredInMailbox() {
                        log.info("{} stored in mailbox for peer {}. tradeId={}, openNewDisputeMessage.uid={}, " +
                                        "chatMessage.uid={}",
                                disputeOpenedMessage.getClass().getSimpleName(), agentNodeAddress,
                                disputeOpenedMessage.getTradeId(), disputeOpenedMessage.getUid(),
                                chatMessage.getUid());
                        clearPendingMessage();

                        // We use the chatMessage wrapped inside the openNewDisputeMessage for
                        // the state, as that is displayed to the user and we only persist that msg
                        chatMessage.setStoredInMailbox(true);
                        trade.advanceDisputeState(Trade.DisputeState.DISPUTE_REQUESTED);
                        trade.persistNow(null);
                        persistNow(null);
                        if (resultHandler != null) resultHandler.handleResult();
                    }

                    @Override
                    public void onFault(String errorMessage) {
                        log.error("{} failed: Peer {}. tradeId={}, openNewDisputeMessage.uid={}, " +
                                "chatMessage.uid={}, errorMessage={}",
                                disputeOpenedMessage.getClass().getSimpleName(), agentNodeAddress,
                                disputeOpenedMessage.getTradeId(), disputeOpenedMessage.getUid(),
                                chatMessage.getUid(), errorMessage);

                        clearPendingMessage();
                        // We use the chatMessage wrapped inside the openNewDisputeMessage for
                        // the state, as that is displayed to the user and we only persist that msg
                        chatMessage.setSendMessageError(errorMessage);
                        trade.setDisputeState(Trade.DisputeState.NO_DISPUTE);
                        persistNow(null);
                        faultHandler.handleFault("Sending dispute message failed: " +
                                errorMessage, new DisputeMessageDeliveryFailedException());
                    }
                });

        persistNow(null);
    }

    public void removeDisputes(Trade trade) {
        UserThread.execute(() -> {
            T disputeList = getDisputeList();
            synchronized (disputeList.getList()) {
                for (Dispute dispute : trade.getDisputes()) {
                    disputeList.remove(dispute);
                }
            }
            trade.setDisputeState(Trade.DisputeState.NO_DISPUTE);
            clearPendingMessage();
            requestPersistence();
        });
    }

    // arbitrator receives dispute opened message from opener, opener's peer receives from arbitrator
    protected void handle(DecryptedMessageWithPubKey decryptedMessageWithPubKey, DisputeOpenedMessage message) {
        Dispute msgDispute = message.getDispute();
        log.info("Processing DisputeOpenedMessage for trade {}, dispute {}", msgDispute.getTradeId(), msgDispute.getId());

        // get trade
        Trade trade = tradeManager.getTrade(msgDispute.getTradeId());
        if (trade == null) {
            log.warn("Ignoring DisputeOpenedMessage for trade {} because it does not exist", msgDispute.getTradeId());
            return;
        }

        // get verified sender
        TradePeer sender = trade.getVerifiedTradePeer(decryptedMessageWithPubKey);
        if (sender == null) throw new RuntimeException("DisputeOpenedMessage for trade " + trade.getId() + " is not signed by a trade participant");

        // a trader takes only its own dispute, since the counterparty can pass on the one the arbitrator sent it
        if (!trade.isArbitrator() && !trade.getSelf().getPubKeyRing().equals(msgDispute.getTraderPubKeyRing())) {
            log.warn("Ignoring DisputeOpenedMessage for trade {} because its dispute is not this trader's", trade.getId());
            return;
        }

        // TODO: save message for reprocessing (arbitrator must remove this when processed or it'll attempt to be sent to peer)
        // sender.setDisputeOpenedMessage(message);

        // process on trade thread
        ThreadUtils.execute(() -> {
            synchronized (trade.getLock()) {
                String errorMessage = null;
                try {

                    // initialize
                    T disputeList = getDisputeList();
                    if (disputeList == null) {
                        log.warn("disputes is null");
                        return;
                    }

                    // skip and re-ack if already processed, since the message can be re-delivered
                    if (processedDisputeOpenedMessageUids.contains(message.getUid())) {
                        log.info("Skipping DisputeOpenedMessage which was already processed, tradeId={}, uid={}", trade.getId(), message.getUid());
                        ackDisputeOpenedMessage(message, sender, null);
                        return;
                    }

                    // find existing dispute at processing time, since earlier messages can still be queued
                    Optional<Dispute> storedDisputeOptional = findDispute(msgDispute);
                    boolean reOpen = storedDisputeOptional.isPresent();
                    Dispute dispute = reOpen ? storedDisputeOptional.get() : msgDispute;
                    Contract contract = dispute.getContract();

                    // the incoming dispute must declare the expected support type
                    checkArgument(msgDispute.getSupportType() == message.getSupportType(), "Dispute support type does not match message support type");
                    if (!reOpen && msgDispute.getDisputeState() != Dispute.State.NEW) log.warn("Dispute for trade {} opened with state {}, processing to allow recovery by re-opening", msgDispute.getTradeId(), msgDispute.getDisputeState());

                    // only a re-open request can re-open a resolved dispute, so neither the original
                    // open nor a historical re-open replays against a newer ruling
                    if (reOpen && dispute.isClosed() && !isReopenRequest(trade, dispute, msgDispute)) {
                        log.info("Skipping replayed DisputeOpenedMessage for resolved dispute, tradeId={}, uid={}", trade.getId(), message.getUid());
                        ackDisputeOpenedMessage(message, sender, null);
                        // resend the current ruling to the dispute's own trader so one who missed it is not left waiting
                        // on a re-open which did not happen; adopt their multisig update so the resend can carry a payout
                        DisputeResult storedResult = dispute.getDisputeResultProperty().get();
                        if (trade.isArbitrator() && storedResult != null && storedResult.getChatMessage() != null && sender.getPubKeyRing().equals(dispute.getTraderPubKeyRing())) {
                            processedDisputeOpenedMessageUids.add(message.getUid()); // a redelivery acks without resending again
                            if (message.getOpenerUpdatedMultisigHex() != null) sender.setUpdatedMultisigHex(message.getOpenerUpdatedMultisigHex(), true);
                            closeDisputeTicket(storedResult, dispute, storedResult.getChatMessage().getMessage(), () -> {},
                                    (errMessage, err) -> log.warn("Failed to resend DisputeClosedMessage for trade {}: {}", trade.getId(), errMessage));
                        }
                        return;
                    }

                    // validate dispute
                    try {
                        DisputeValidation.validateDisputeData(dispute);
                        DisputeValidation.validateTradeAndDispute(dispute, trade);
                        DisputeValidation.validateSenderRole(dispute, trade, sender, reOpen);
                    } catch (DisputeValidation.ValidationException e) {
                        log.error(ExceptionUtils.getStackTrace(e));
                        validationExceptions.add(e);
                        throw e;
                    }

                    // warn about a node address which is not a valid onion address without refusing the dispute
                    try {
                        DisputeValidation.validateNodeAddresses(dispute, config, trade);
                    } catch (DisputeValidation.NodeAddressException e) {
                        UserThread.execute(() -> validationExceptions.add(e));
                    }

                    // try to validate payment accounts
                    try {
                        DisputeValidation.validatePaymentAccountPayloads(dispute); // TODO: add field to dispute details: valid, invalid, missing
                    } catch (Exception e) {
                        log.error(ExceptionUtils.getStackTrace(e));
                        trade.prependErrorMessage(e.getMessage());
                        throw e;
                    }

                    // set arbitrator's payment account payloads
                    if (trade.isArbitrator()) {
                        if (trade.getBuyer().getPaymentAccountPayload() == null) trade.getBuyer().setPaymentAccountPayload(dispute.getBuyerPaymentAccountPayload());
                        if (trade.getSeller().getPaymentAccountPayload() == null) trade.getSeller().setPaymentAccountPayload(dispute.getSellerPaymentAccountPayload());
                    }

                    // arbitrator verifies signature of payment sent message if given
                    if (trade.isArbitrator() && message.getPaymentSentMessage() != null) {
                        HavenoUtils.verifyPaymentSentMessage(trade, message.getPaymentSentMessage());
                        trade.getBuyer().setUpdatedMultisigHex(message.getPaymentSentMessage().getUpdatedMultisigHex(), true);
                        trade.setStateIfValidTransitionTo(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG);
                    }

                    // update opener's multisig hex
                    TradePeer opener = sender == trade.getArbitrator() ? trade.getTradePeer() : sender;
                    if (message.getOpenerUpdatedMultisigHex() != null) opener.setUpdatedMultisigHex(message.getOpenerUpdatedMultisigHex(), true);

                    // TODO: peer needs to import multisig hex at some point
                    // TODO: DisputeOpenedMessage should include arbitrator's updated multisig hex too
                    // TODO: arbitrator needs to import multisig info then scan for updated state?

                    // update wallet unless finalized
                    if (!trade.isPayoutFinalized()) {
                        trade.updateWallet();
                        trade.recoverIfMissingWalletData();
                    }

                    // nack if payout published
                    if (trade.isPayoutPublished()) {
                        throw new RuntimeException("Ignoring DisputeOpenedMessage because payout is already published for " + trade.getClass().getSimpleName() + " " + trade.getId() + ", payoutTxId=" + trade.getPayoutTxId());
                    }

                    // add chat message with price info
                    if (trade instanceof ArbitratorTrade) addPriceInfoMessage(dispute, 0);

                    // only a new dispute starts as NEW; a genuine re-open (locally closed, or adopting a newer ruling this
                    // arbitrator signed) supersedes the embedded ruling, so a replayed open cannot regress state
                    boolean genuineReopen = false;
                    if (!reOpen) {
                        dispute.setSupportType(message.getSupportType());
                        dispute.setState(Dispute.State.NEW);
                        // discard the sender's ruling unless the trade's arbitrator signed it for this
                        // dispute, so a new open cannot attach a forged result but can restore a genuine one
                        DisputeResult newResult = dispute.getDisputeResultProperty().get();
                        if (newResult != null && !isRulingSignedForDispute(trade, dispute, newResult)) {
                            log.warn("Discarding unverified dispute result on new dispute, tradeId={}, disputeId={}", dispute.getTradeId(), dispute.getId());
                            dispute.setDisputeResult(null);
                        }
                        // drop embedded chat messages which would render as authored by the arbitrator, or which
                        // collide with the verified ruling's summary uid, so a trader cannot plant agent-authored content
                        if (trade.isArbitrator()) {
                            DisputeResult verifiedResult = dispute.getDisputeResultProperty().get();
                            ChatMessage rulingMessage = verifiedResult == null ? null : verifiedResult.getChatMessage();
                            synchronized (dispute.getChatMessages()) {
                                dispute.getChatMessages().removeIf(m -> (!m.isSenderIsTrader() && !m.isSystemMessage())
                                        || (rulingMessage != null && m.getUid().equals(rulingMessage.getUid())));
                            }
                        }
                    } else if (msgDispute.isClosed() || msgDispute.getDisputeState() == Dispute.State.REOPENED) {
                        DisputeResult msgResult = msgDispute.getDisputeResultProperty().get();
                        DisputeResult storedResult = dispute.getDisputeResultProperty().get();
                        if (msgResult != null && (storedResult == null || storedResult.getCloseDate().getTime() < msgResult.getCloseDate().getTime()) && isRulingSignedForDispute(trade, dispute, msgResult)) {
                            dispute.setDisputeResult(msgResult);
                            genuineReopen = true;
                        }
                        genuineReopen = genuineReopen || dispute.isClosed(); // a closed dispute passed the re-open guard above
                        if (genuineReopen) dispute.reOpen();
                    }

                    // add or re-open dispute
                    synchronized (disputeList.getList()) {
                        // add if new; re-opening reuses the stored dispute. monotonic state and the
                        // result-guard below keep a replayed open from regressing state or nulling payout.
                        if (!reOpen) {
                            addDisputeIfNew(disputeList, dispute);
                        }

                        // update trade state; a genuine re-open resets a closed trade so a revised ruling
                        // can process and reprocess, while a replayed open cannot regress a closing dispute
                        if (genuineReopen) {
                            trade.setDisputeState(Trade.DisputeState.DISPUTE_OPENED);
                            clearObsoleteDisputeClosedMessages(trade, dispute.getDisputeResultProperty().get());
                        } else {
                            trade.advanceDisputeState(Trade.DisputeState.DISPUTE_OPENED);
                        }

                        // reset payout tx hexes on a new or genuinely re-opened dispute so a revised ruling
                        // re-signs the payout, but not for a replayed open of a dispute with a pending result
                        if (dispute.getDisputeResultProperty().get() == null || genuineReopen) {
                            trade.getBuyer().setUnsignedPayoutTxHex(null);
                            trade.getSeller().setUnsignedPayoutTxHex(null);
                            if (genuineReopen) trade.setPayoutTxHex(null);
                        }

                        // send dispute opened message to other peer if arbitrator
                        if (trade.isArbitrator()) {
                            TradePeer senderPeer = sender == trade.getMaker() ? trade.getTaker() : trade.getMaker();
                            if (senderPeer != trade.getMaker() && senderPeer != trade.getTaker()) throw new RuntimeException("Sender peer is not maker or taker, address=" + senderPeer.getNodeAddress());
                            sendDisputeOpenedMessageToPeer(dispute, contract, senderPeer.getPubKeyRing(), opener.getUpdatedMultisigHex());
                        }
                        tradeManager.requestPersistence();

                        // add chat message with mediation info if applicable
                        addMediationResultMessage(dispute);
                    }
                } catch (Exception e) {
                    log.error(ExceptionUtils.getStackTrace(e));
                    errorMessage = e.getMessage() == null ? e.toString() : e.getMessage(); // never null so failure is not mistaken for success
                    if (trade != null && !trade.isPayoutPublished()) trade.setErrorMessage(errorMessage);
                }

                // record processed message on success
                if (errorMessage == null) processedDisputeOpenedMessageUids.add(message.getUid());

                ackDisputeOpenedMessage(message, sender, errorMessage);
                requestPersistence();
            }
        }, trade.getId());
    }

    // drop any retained DisputeClosedMessage at or before the superseded ruling so reprocessing cannot re-close the
    // re-opened dispute with its payout, keeping a newer pending one; the peer monitor guards concurrent installs
    private static void clearObsoleteDisputeClosedMessages(Trade trade, @Nullable DisputeResult supersededResult) {
        if (supersededResult == null) return;
        for (TradePeer peer : trade.getAllPeers()) {
            synchronized (peer) {
                DisputeClosedMessage pending = peer.getDisputeClosedMessage();
                if (pending != null && pending.getDisputeResult().getCloseDate().getTime() <= supersededResult.getCloseDate().getTime()) peer.setDisputeClosedMessage(null);
            }
        }
    }

    // a ruling is only adopted from a re-open when it targets this dispute and the trade's arbitrator
    // signed its summary and payout fields, so a party cannot transplant a ruling from another dispute
    private static boolean isRulingSignedForDispute(Trade trade, Dispute dispute, DisputeResult result) {
        try {
            if (!dispute.getTradeId().equals(result.getTradeId()) || dispute.getTraderId() != result.getTraderId()) return false;
            // the summary signature covers only the ruling text, so reject unsigned extras on its chat
            // message and bind the text to this dispute rather than another ruling by the same arbitrator
            ChatMessage rulingMessage = result.getChatMessage();
            if (rulingMessage.isSenderIsTrader() || rulingMessage.isSystemMessage() || !rulingMessage.getAttachments().isEmpty()) return false;
            if (!DisputeSummaryVerification.isWellFormed(rulingMessage.getMessage())) return false;
            if (!rulingMessage.getMessage().contains(dispute.getShortTradeId())) return false;
            PubKeyRing arbitratorPubKeyRing = trade.getArbitrator().getPubKeyRing();
            DisputeSummaryVerification.verifySignature(result.getChatMessage().getMessage(), arbitratorPubKeyRing);
            HavenoUtils.verifySignature(arbitratorPubKeyRing, Hash.getSha256Hash(result.getPayoutSignaturePayload()), result.getArbitratorSignature());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // a re-open request marks its dispute closed or re-opened and embeds the latest arbitrator-signed
    // ruling, so a redelivered historical message cannot re-open a dispute which was since resolved again
    private static boolean isReopenRequest(Trade trade, Dispute storedDispute, Dispute msgDispute) {
        if (!msgDispute.isClosed() && msgDispute.getDisputeState() != Dispute.State.REOPENED) return false;
        DisputeResult storedResult = storedDispute.getDisputeResultProperty().get();
        if (storedResult == null) return true;
        DisputeResult msgResult = msgDispute.getDisputeResultProperty().get();
        return msgResult != null && isRulingSignedForDispute(trade, storedDispute, msgResult) && msgResult.getCloseDate().getTime() >= storedResult.getCloseDate().getTime();
    }

    private void ackDisputeOpenedMessage(DisputeOpenedMessage message, TradePeer sender, @Nullable String errorMessage) {
        // ack the dispute's last chat message, which the sender awaits, but address the ack to the
        // message sender, since the last chat message can be authored by us (e.g. when re-opening)
        ObservableList<ChatMessage> messages = message.getDispute().getChatMessages();
        if (!messages.isEmpty()) {
            ChatMessage msg = messages.get(messages.size() - 1);
            sendAckMessage(message.getSenderNodeAddress(), msg, sender.getPubKeyRing(), errorMessage == null, errorMessage);
        }
    }

    // arbitrator sends dispute opened message to opener's peer
    private void sendDisputeOpenedMessageToPeer(Dispute disputeFromOpener,
                                              Contract contractFromOpener,
                                              PubKeyRing pubKeyRing,
                                              String updatedMultisigHex) {
        log.info("{} sendPeerOpenedDisputeMessage() with trade {}, dispute {}", getClass().getSimpleName(), disputeFromOpener.getTradeId(), disputeFromOpener.getId());
        // We delay a bit for sending the message to the peer to allow that a openDispute message from the peer is
        // being used as the valid msg. If dispute agent was offline and both peer requested we want to see the correct
        // message and not skip the system message of the peer as it would be the case if we have created the system msg
        // from the code below.
        UserThread.runAfter(() -> doSendPeerOpenedDisputeMessage(disputeFromOpener,
                contractFromOpener,
                pubKeyRing,
                updatedMultisigHex),
                100, TimeUnit.MILLISECONDS);
    }

    private void doSendPeerOpenedDisputeMessage(Dispute disputeFromOpener,
                                                Contract contractFromOpener,
                                                PubKeyRing pubKeyRing,
                                                String updatedMultisigHex) {
        T disputeList = getDisputeList();
        if (disputeList == null) {
            log.warn("disputes is null");
            return;
        }

        // get trade
        Trade trade = tradeManager.getTrade(disputeFromOpener.getTradeId());
        if (trade == null) {
            log.warn("Dispute trade {} does not exist", disputeFromOpener.getTradeId());
            return;
        }

        // create mirrored dispute
        Dispute dispute = new Dispute(new Date().getTime(),
                disputeFromOpener.getTradeId(),
                pubKeyRing.hashCode(),
                false,
                disputeFromOpener.isDisputeOpenerIsBuyer(),
                disputeFromOpener.isDisputeOpenerIsMaker(),
                pubKeyRing,
                disputeFromOpener.getTradeDate().getTime(),
                disputeFromOpener.getTradePeriodEnd().getTime(),
                contractFromOpener,
                disputeFromOpener.getContractHash(),
                disputeFromOpener.getPayoutTxSerialized(),
                disputeFromOpener.getPayoutTxId(),
                disputeFromOpener.getContractAsJson(),
                disputeFromOpener.getMakerContractSignature(),
                disputeFromOpener.getTakerContractSignature(),
                disputeFromOpener.getMakerPaymentAccountPayload(),
                disputeFromOpener.getTakerPaymentAccountPayload(),
                trade.getArbitrator().getPubKeyRing(),
                disputeFromOpener.isSupportTicket(),
                disputeFromOpener.getSupportType());
        dispute.setExtraDataMap(disputeFromOpener.getExtraDataMap());
        dispute.setDelayedPayoutTxId(disputeFromOpener.getDelayedPayoutTxId());
        dispute.setDonationAddressOfDelayedPayoutTx(disputeFromOpener.getDonationAddressOfDelayedPayoutTx());

        // skip if dispute already open
        Optional<Dispute> storedDisputeOptional = findDispute(dispute);
        if (storedDisputeOptional.isPresent() && !storedDisputeOptional.get().isClosed()) {
            log.info("We got a dispute already open for that trade and trading peer. TradeId = {}", dispute.getTradeId());
            return;
        }

        String disputeInfo = getDisputeInfo(dispute);
        String disputeMessage = getDisputeIntroForPeer(disputeInfo);
        String sysMsg = dispute.isSupportTicket() ?
                Res.get("support.peerOpenedTicket", disputeInfo, Version.VERSION)
                : disputeMessage;
        ChatMessage chatMessage = new ChatMessage(
                getSupportType(),
                dispute.getTradeId(),
                pubKeyRing.hashCode(),
                false,
                Res.get("support.systemMsg", sysMsg),
                p2PService.getAddress());
        chatMessage.setSystemMessage(true);
        dispute.addAndPersistChatMessage(chatMessage);

        addPriceInfoMessage(dispute, 0);

        // add or re-open dispute
        boolean reOpen = storedDisputeOptional.isPresent() && storedDisputeOptional.get().isClosed();
        if (reOpen) {
            dispute = storedDisputeOptional.get();
            dispute.reOpen();
        } else {
            addDisputeIfNew(disputeList, dispute);
        }

        // create dispute opened message with peer dispute
        TradePeer peer = trade.getTradePeer(pubKeyRing);
        DisputeOpenedMessage peerOpenedDisputeMessage = new DisputeOpenedMessage(dispute,
                p2PService.getAddress(),
                UUID.randomUUID().toString(),
                getSupportType(),
                updatedMultisigHex,
                trade.getArbitrator().getPaymentSentMessage());

        // save message for resending if needed
        peer.setDisputeOpenedMessage(peerOpenedDisputeMessage);

        // send dispute opened message
        ((ArbitratorProtocol) trade.getProtocol()).sendDisputeOpenedMessageIfApplicable();
        persistNow(null);
    }

    // arbitrator sends result to trader when their dispute is closed
    public void closeDisputeTicket(DisputeResult disputeResult, Dispute dispute, String summaryText, ResultHandler resultHandler, FaultHandler faultHandler) {
        try {

            // get trade
            Trade trade = tradeManager.getTrade(dispute.getTradeId());
            if (trade == null) throw new RuntimeException("Dispute trade " + dispute.getTradeId() + " does not exist");

            // persist result in dispute's chat message once
            boolean exists = disputeResult.getChatMessage() != null && disputeResult.getChatMessage().getMessage() != null && !disputeResult.getChatMessage().getMessage().isEmpty();
            if (!exists) {
                ChatMessage chatMessage = new ChatMessage(
                        getSupportType(),
                        dispute.getTradeId(),
                        dispute.getTraderPubKeyRing().hashCode(),
                        false,
                        summaryText,
                        p2PService.getAddress());
                disputeResult.setChatMessage(chatMessage);
                dispute.addAndPersistChatMessage(chatMessage);
            }

            // create dispute payout tx unless the existing one pays this ruling, so a revised ruling is not sent with a prior ruling's
            // tx; send the tx validated or created here, since a concurrent close for another ruling can replace the stored one
            TradePeer receiver = trade.getTradePeer(dispute.getTraderPubKeyRing());
            String unsignedPayoutTxHex = receiver.getUnsignedPayoutTxHex();
            if (!trade.isPayoutPublished() && receiver.getUpdatedMultisigHex() != null && (unsignedPayoutTxHex == null || !trade.isDisputePayoutTxFor(unsignedPayoutTxHex, disputeResult))) {
                unsignedPayoutTxHex = trade.createDisputePayoutTx(dispute.getContract(), disputeResult, true).getTxSet().getMultisigTxHex();
            }

            // create dispute closed message
            TradePeer receiverPeer = receiver == trade.getBuyer() ? trade.getSeller() : trade.getBuyer();
            boolean deferPublishPayout = !exists && unsignedPayoutTxHex != null && receiverPeer.getUpdatedMultisigHex() != null && (trade.getDisputeState() == Trade.DisputeState.ARBITRATOR_SENT_DISPUTE_CLOSED_MSG || trade.getDisputeState().ordinal() >= Trade.DisputeState.ARBITRATOR_SAW_ARRIVED_DISPUTE_CLOSED_MSG.ordinal());
            DisputeClosedMessage disputeClosedMessage = new DisputeClosedMessage(disputeResult,
                    p2PService.getAddress(),
                    UUID.randomUUID().toString(),
                    getSupportType(),
                    trade.getSelf().getUpdatedMultisigHex(),
                    unsignedPayoutTxHex, // include dispute payout tx if arbitrator has their updated multisig info
                    deferPublishPayout); // instruct trader to defer publishing payout tx because peer is expected to publish imminently
            receiverPeer.setDisputeClosedMessage(disputeClosedMessage);

            // send dispute closed message to the trader's address in the contract, as for chat messages
            NodeAddress receiverAddress = getNodeAddressPubKeyRingTuple(dispute).first;
            log.info("Send {} to trader {}. tradeId={}, {}.uid={}, chatMessage.uid={}",
                    disputeClosedMessage.getClass().getSimpleName(), receiverAddress,
                    disputeClosedMessage.getClass().getSimpleName(), disputeClosedMessage.getTradeId(),
                    disputeClosedMessage.getUid(), disputeResult.getChatMessage().getUid());
            recordPendingMessage(disputeClosedMessage.getClass().getSimpleName());
            mailboxMessageService.sendEncryptedMailboxMessage(receiverAddress,
                    dispute.getTraderPubKeyRing(),
                    disputeClosedMessage,
                    new SendMailboxMessageListener() {
                        @Override
                        public void onArrived() {
                            log.info("{} arrived at trader {}. tradeId={}, disputeClosedMessage.uid={}, " +
                                            "chatMessage.uid={}",
                                    disputeClosedMessage.getClass().getSimpleName(), receiverAddress,
                                    disputeClosedMessage.getTradeId(), disputeClosedMessage.getUid(),
                                    disputeResult.getChatMessage().getUid());

                            clearPendingMessage();
                            dispute.setIsClosed();
                            // We use the chatMessage wrapped inside the DisputeClosedMessage for
                            // the state, as that is displayed to the user and we only persist that msg
                            disputeResult.getChatMessage().setArrived(true);
                            trade.advanceDisputeState(Trade.DisputeState.ARBITRATOR_SAW_ARRIVED_DISPUTE_CLOSED_MSG);
                            trade.pollWalletNormallyForMs(Trade.POLL_WALLET_NORMALLY_DEFAULT_PERIOD_MS);
                            requestPersistence(trade);
                            resultHandler.handleResult();
                        }

                        @Override
                        public void onStoredInMailbox() {
                            log.info("{} stored in mailbox for trader {}. tradeId={}, DisputeClosedMessage.uid={}, " +
                                            "chatMessage.uid={}",
                                    disputeClosedMessage.getClass().getSimpleName(), receiverAddress,
                                    disputeClosedMessage.getTradeId(), disputeClosedMessage.getUid(),
                                    disputeResult.getChatMessage().getUid());

                            clearPendingMessage();
                            dispute.setIsClosed();
                            // We use the chatMessage wrapped inside the DisputeClosedMessage for
                            // the state, as that is displayed to the user and we only persist that msg
                            disputeResult.getChatMessage().setStoredInMailbox(true);
                            Trade trade = tradeManager.getTrade(dispute.getTradeId());
                            trade.advanceDisputeState(Trade.DisputeState.ARBITRATOR_STORED_IN_MAILBOX_DISPUTE_CLOSED_MSG);
                            requestPersistence(trade);
                            resultHandler.handleResult();
                        }

                        @Override
                        public void onFault(String errorMessage) {
                            log.error("{} failed: Trader {}. tradeId={}, DisputeClosedMessage.uid={}, " +
                                            "chatMessage.uid={}, errorMessage={}",
                                    disputeClosedMessage.getClass().getSimpleName(), receiverAddress,
                                    disputeClosedMessage.getTradeId(), disputeClosedMessage.getUid(),
                                    disputeResult.getChatMessage().getUid(), errorMessage);

                            clearPendingMessage();
                            // We use the chatMessage wrapped inside the DisputeClosedMessage for
                            // the state, as that is displayed to the user and we only persist that msg
                            disputeResult.getChatMessage().setSendMessageError(errorMessage);
                            trade.advanceDisputeState(Trade.DisputeState.ARBITRATOR_SEND_FAILED_DISPUTE_CLOSED_MSG);
                            requestPersistence(trade);
                            faultHandler.handleFault(errorMessage, new RuntimeException(errorMessage));
                        }
                    }
            );
            trade.advanceDisputeState(Trade.DisputeState.ARBITRATOR_SENT_DISPUTE_CLOSED_MSG);
            requestPersistence(trade);
        } catch (Exception e) {
            faultHandler.handleFault(e.getMessage(), e);
        }
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Utils
    ///////////////////////////////////////////////////////////////////////////////////////////

    private Tuple2<NodeAddress, PubKeyRing> getNodeAddressPubKeyRingTuple(Dispute dispute) {
        PubKeyRing receiverPubKeyRing = null;
        NodeAddress peerNodeAddress = null;
        if (isTrader(dispute)) {
            receiverPubKeyRing = dispute.getAgentPubKeyRing();
            peerNodeAddress = getAgentNodeAddress(dispute);
        } else if (isAgent(dispute)) {
            receiverPubKeyRing = dispute.getTraderPubKeyRing();
            Contract contract = dispute.getContract();
            if (contract.getBuyerPubKeyRing().equals(receiverPubKeyRing))
                peerNodeAddress = contract.getBuyerNodeAddress();
            else
                peerNodeAddress = contract.getSellerNodeAddress();
        } else {
            log.error("That must not happen. Trader cannot communicate to other trader.");
        }
        return new Tuple2<>(peerNodeAddress, receiverPubKeyRing);
    }

    public boolean isAgent(Dispute dispute) {
        return keyRing.getPubKeyRing().equals(dispute.getAgentPubKeyRing());
    }

    // insertion is queued to the user thread, so re-check for a stored dispute at insertion time
    // and merge into it, since a concurrent open with a different message uid can land in between
    private void addDisputeIfNew(T disputeList, Dispute dispute) {
        UserThread.execute(() -> {
            synchronized (disputeList.getList()) {
                Optional<Dispute> storedDisputeOptional = findDispute(dispute);
                if (storedDisputeOptional.isPresent()) {
                    log.warn("Merging duplicate dispute at insertion, tradeId={}, disputeId={}", dispute.getTradeId(), dispute.getId());
                    mergeDuplicateDispute(dispute, storedDisputeOptional.get());
                    requestPersistence();
                } else {
                    disputeList.add(dispute);
                }
            }
        });
    }

    // merge a duplicate's newer ruling, payout tx id, and chat into the stored dispute; results
    // are arbitrator-verified on ingress, so the signed closeDate ordering selects the ruling
    private static void mergeDuplicateDispute(Dispute duplicate, Dispute stored) {
        DisputeResult duplicateResult = duplicate.getDisputeResultProperty().get();
        DisputeResult storedResult = stored.getDisputeResultProperty().get();
        if (duplicateResult != null && (storedResult == null || storedResult.getCloseDate().getTime() < duplicateResult.getCloseDate().getTime())) stored.setDisputeResult(duplicateResult);
        if (stored.getDisputePayoutTxId() == null) stored.setDisputePayoutTxId(duplicate.getDisputePayoutTxId());
        mergeChatMessages(duplicate, stored);
    }

    public Optional<Dispute> findDispute(Dispute dispute) {
        return findDispute(dispute.getTradeId(), dispute.getTraderId());
    }

    public Optional<Dispute> findDispute(DisputeResult disputeResult) {
        ChatMessage chatMessage = disputeResult.getChatMessage();
        checkNotNull(chatMessage, "chatMessage must not be null");
        return findDispute(disputeResult.getTradeId(), disputeResult.getTraderId());
    }

    public Optional<Dispute> findDispute(ChatMessage message) {
        return findDispute(message.getTradeId(), message.getTraderId());
    }

    public Optional<Dispute> findDispute(String tradeId, int traderId) {
        synchronized (getDisputeList().getList()) {
            T disputeList = getDisputeList();
            if (disputeList == null) {
                log.warn("disputes is null");
                return Optional.empty();
            }
            return disputeList.stream()
                    .filter(e -> e.getTradeId().equals(tradeId) && e.getTraderId() == traderId)
                    .findAny();
        }
    }

    // TODO: throw if more than one dispute found? should not be called then
    public Optional<Dispute> findDispute(String tradeId) {
        synchronized (getDisputeList().getList()) {
            T disputeList = getDisputeList();
            if (disputeList == null) {
                log.warn("disputes is null");
                return Optional.empty();
            }
            return disputeList.stream()
                    .filter(e -> e.getTradeId().equals(tradeId))
                    .findAny();
        }
    }

    public List<Dispute> findDisputes(String tradeId) {
        synchronized (getDisputeList().getList()) {
            T disputeList = getDisputeList();
            if (disputeList == null) return new ArrayList<Dispute>();
            return disputeList.stream()
                    .filter(e -> e.getTradeId().equals(tradeId))
                    .collect(Collectors.toList());
        }
    }

    public Optional<Dispute> findDisputeById(String disputeId) {
        synchronized (getDisputeList().getList()) {
            T disputeList = getDisputeList();
            if (disputeList == null) {
                log.warn("disputes is null");
                return Optional.empty();
            }
            return disputeList.stream()
                    .filter(e -> e.getId().equals(disputeId))
                    .findAny();
        }
    }

    public Optional<Trade> findTrade(Dispute dispute) {
        Optional<Trade> retVal = tradeManager.getOpenTrade(dispute.getTradeId());
        if (!retVal.isPresent()) {
            retVal = tradeManager.getClosedTrade(dispute.getTradeId());
        }
        return retVal;
    }

    public boolean canSendChatMessages(Dispute dispute) {
        if (dispute.isClosed()) return false;
        Optional<Trade> tradeOptional = findTrade(dispute);
        if (!tradeOptional.isPresent()) {
            //log.warn("Dispute trade {} does not exist", dispute.getTradeId());
            return false;
        }
        Trade trade = tradeOptional.get();
        if (trade.isPayoutPublished()) return false;
        if (trade.getDisputeState() == DisputeState.DISPUTE_REQUESTED) {
            for (ChatMessage msg : dispute.getChatMessages()) {
                if (Boolean.TRUE.equals(msg.getStoredInMailboxProperty().get())) {
                    return true;
                }
            }
        }
        return trade.getDisputeState().isOpen();
    }

    private void addMediationResultMessage(Dispute dispute) {
        // In case of refundAgent we add a message with the mediatorsDisputeSummary. Only visible for refundAgent.
        if (dispute.getMediatorsDisputeResult() != null) {
            String mediatorsDisputeResult = Res.get("support.mediatorsDisputeSummary", dispute.getMediatorsDisputeResult());
            ChatMessage mediatorsDisputeClosedMessage = new ChatMessage(
                    getSupportType(),
                    dispute.getTradeId(),
                    keyRing.getPubKeyRing().hashCode(),
                    false,
                    mediatorsDisputeResult,
                    p2PService.getAddress());
            mediatorsDisputeClosedMessage.setSystemMessage(true);
            dispute.addAndPersistChatMessage(mediatorsDisputeClosedMessage);
            requestPersistence();
        }
    }

    public void addMediationReOpenedMessage(Dispute dispute, boolean senderIsTrader) {
        ChatMessage chatMessage = new ChatMessage(
                getSupportType(),
                dispute.getTradeId(),
                dispute.getTraderId(),
                senderIsTrader,
                Res.get("support.info.disputeReOpened"),
                p2PService.getAddress());
        chatMessage.setSystemMessage(false);
        dispute.addAndPersistChatMessage(chatMessage);
        this.sendChatMessage(chatMessage);
        requestPersistence();
    }

    // If price was going down between take offer time and open dispute time the buyer has an incentive to
    // not send the payment but to try to make a new trade with the better price. We risks to lose part of the
    // security deposit (in mediation we will always get back 0.003 BTC to keep some incentive to accept mediated
    // proposal). But if gain is larger than this loss he has economically an incentive to default in the trade.
    // We do all those calculations to give a hint to mediators to detect option trades.
    protected void addPriceInfoMessage(Dispute dispute, int counter) {
        if (!priceFeedService.hasExternalPrices()) {
            if (counter < 3) {
                log.info("Price provider has still no data. This is expected at startup. We try again in 10 sec.");
                UserThread.runAfter(() -> addPriceInfoMessage(dispute, counter + 1), 10);
            } else {
                log.warn("Price provider still has no data after 3 repeated requests and 30 seconds delay. We give up.");
            }
            return;
        }

        Contract contract = dispute.getContract();
        OfferPayload offerPayload = contract.getOfferPayload();
        Price priceAtDisputeOpening = getPrice(offerPayload.getCurrencyCode());
        if (priceAtDisputeOpening == null) {
            log.info("Price provider did not provide a price for {}. " +
                            "This is expected if this currency is not supported by the price providers.",
                    offerPayload.getCurrencyCode());
            return;
        }

        // The amount we would get if we do a new trade with current price
        BigInteger potentialAmountAtDisputeOpening = priceAtDisputeOpening.getAmountByVolume(contract.getTradeVolume());
        BigInteger buyerSecurityDeposit = offerPayload.getMaxBuyerSecurityDeposit();
        BigInteger minRefundAtMediatedDispute = Restrictions.getMinRefundAtMediatedDispute();
        // minRefundAtMediatedDispute is always larger as buyerSecurityDeposit at mediated payout, we ignore refund agent case here as there it can be 0.
        BigInteger maxLossSecDeposit = buyerSecurityDeposit.subtract(minRefundAtMediatedDispute);
        BigInteger tradeAmount = contract.getTradeAmount();
        BigInteger potentialGain = potentialAmountAtDisputeOpening.subtract(tradeAmount).subtract(maxLossSecDeposit);
        String optionTradeDetails;
        // We don't translate those strings (yet) as it is only displayed to mediators/arbitrators.
        String headline;
        if (potentialGain.compareTo(BigInteger.ZERO) > 0) {
            headline = "This might be a potential option trade!";
            optionTradeDetails = "\nBTC amount calculated with price at dispute opening: " + HavenoUtils.formatXmr(potentialAmountAtDisputeOpening, true) +
                    "\nMax loss of security deposit is: " + HavenoUtils.formatXmr(maxLossSecDeposit, true) +
                    "\nPossible gain from an option trade is: " + HavenoUtils.formatXmr(potentialGain, true);
        } else {
            headline = "It does not appear to be an option trade.";
            optionTradeDetails = "\nBTC amount calculated with price at dispute opening: " + HavenoUtils.formatXmr(potentialAmountAtDisputeOpening, true) +
                    "\nMax loss of security deposit is: " + HavenoUtils.formatXmr(maxLossSecDeposit, true) +
                    "\nPossible loss from an option trade is: " + HavenoUtils.formatXmr(potentialGain.multiply(BigInteger.valueOf(-1)), true);
        }

        String percentagePriceDetails = offerPayload.isUseMarketBasedPrice() ?
                " (market based price was used: " + offerPayload.getMarketPriceMarginPct() * 100 + "%)" :
                " (fix price was used)";

        String priceInfoText = "System message: " + headline +
                "\n\nTrade price: " + contract.getPrice().toFriendlyString() + percentagePriceDetails +
                "\nTrade amount: " + HavenoUtils.formatXmr(tradeAmount, true) +
                "\nPrice at dispute opening: " + priceAtDisputeOpening.toFriendlyString() +
                optionTradeDetails;

        // We use the existing msg to copy over the users data
        ChatMessage priceInfoMessage = new ChatMessage(
                getSupportType(),
                dispute.getTradeId(),
                keyRing.getPubKeyRing().hashCode(),
                false,
                priceInfoText,
                p2PService.getAddress());
        priceInfoMessage.setSystemMessage(true);
        dispute.addAndPersistChatMessage(priceInfoMessage);
        requestPersistence();
    }

    @Nullable
    private Price getPrice(String currencyCode) {
        MarketPrice marketPrice = priceFeedService.getMarketPrice(currencyCode);
        if (marketPrice != null && marketPrice.isRecentExternalPriceAvailable()) {
            double marketPriceAsDouble = marketPrice.getPrice();
            try {
                int precision = CurrencyUtil.isTraditionalCurrency(currencyCode) ?
                        TraditionalMoney.SMALLEST_UNIT_EXPONENT :
                        CryptoMoney.SMALLEST_UNIT_EXPONENT;
                double scaled = MathUtils.scaleUpByPowerOf10(marketPriceAsDouble, precision);
                long roundedToLong = MathUtils.roundDoubleToLong(scaled);
                return Price.valueOf(currencyCode, roundedToLong);
            } catch (Exception e) {
                log.error("Exception at getPrice / parseToFiat: " + e.toString());
                return null;
            }
        } else {
            return null;
        }
    }

    public boolean hasPendingMessageAtShutdown() {
        if (pendingOutgoingMessage.length() > 0) {
            log.warn("{} has an outgoing message pending: {}", this.getClass().getSimpleName(), pendingOutgoingMessage);
            return true;
        }
        return false;
    }

    private void recordPendingMessage(String className) {
        pendingOutgoingMessage = className;
    }

    private void clearPendingMessage() {
        pendingOutgoingMessage = "";
    }
}
