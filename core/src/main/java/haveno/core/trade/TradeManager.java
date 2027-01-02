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

package haveno.core.trade;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import com.google.common.collect.ImmutableList;
import com.google.inject.Inject;
import haveno.common.ClockWatcher;
import haveno.common.ThreadUtils;
import haveno.common.UserThread;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.PubKeyRing;
import haveno.common.handlers.ErrorMessageHandler;
import haveno.common.handlers.FaultHandler;
import haveno.common.handlers.ResultHandler;
import haveno.common.persistence.PersistenceManager;
import haveno.common.proto.network.NetworkEnvelope;
import haveno.common.proto.persistable.PersistedDataHost;
import haveno.common.util.Utilities;
import haveno.core.api.AccountServiceListener;
import haveno.core.api.CoreAccountService;
import haveno.core.api.CoreNotificationService;
import haveno.core.locale.Res;
import haveno.core.monetary.Volume;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferBookService;
import haveno.core.offer.OfferDirection;
import haveno.core.offer.OfferUtil;
import haveno.core.offer.OpenOffer;
import haveno.core.offer.OpenOfferManager;
import haveno.core.offer.SignedOffer;
import haveno.core.offer.availability.OfferAvailabilityModel;
import haveno.core.provider.price.PriceFeedService;
import haveno.core.support.dispute.arbitration.arbitrator.Arbitrator;
import haveno.core.support.dispute.arbitration.arbitrator.ArbitratorManager;
import haveno.core.support.dispute.mediation.mediator.MediatorManager;
import haveno.core.support.dispute.messages.DisputeClosedMessage;
import haveno.core.support.dispute.messages.DisputeOpenedMessage;
import haveno.core.support.messages.ChatMessage;
import haveno.core.trade.Trade.DisputeState;
import haveno.core.trade.failed.FailedTradesManager;
import haveno.core.trade.handlers.TradeResultHandler;
import haveno.core.trade.messages.CancelTradeMessage;
import haveno.core.trade.messages.DepositsConfirmedMessage;
import haveno.core.trade.messages.InitTradeRequest;
import haveno.core.trade.messages.PaymentReceivedMessage;
import haveno.core.trade.messages.PaymentSentMessage;
import haveno.core.trade.messages.TradeMessage;
import haveno.core.trade.protocol.ArbitratorProtocol;
import haveno.core.trade.protocol.MakerProtocol;
import haveno.core.trade.protocol.ProcessModel;
import haveno.core.trade.protocol.ProcessModelServiceProvider;
import haveno.core.trade.protocol.TakerProtocol;
import haveno.core.trade.protocol.TradeProtocol;
import haveno.core.trade.protocol.TradeProtocolFactory;
import haveno.core.trade.statistics.ReferralIdService;
import haveno.core.trade.statistics.TradeStatisticsManager;
import haveno.core.user.User;
import haveno.core.util.Validator;
import haveno.core.xmr.model.XmrAddressEntry;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.network.p2p.AckMessage;
import haveno.network.p2p.AckMessageSourceType;
import haveno.network.p2p.BootstrapListener;
import haveno.network.p2p.DecryptedDirectMessageListener;
import haveno.network.p2p.DecryptedMessageWithPubKey;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.SendMailboxMessageListener;
import haveno.network.p2p.mailbox.MailboxMessage;
import haveno.network.p2p.mailbox.MailboxMessageService;
import haveno.network.p2p.network.TorNetworkNode;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.LongProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleLongProperty;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javax.annotation.Nullable;
import lombok.Getter;
import lombok.Setter;
import monero.daemon.model.MoneroTx;
import org.bitcoinj.core.Coin;
import org.bouncycastle.crypto.params.KeyParameter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public class TradeManager implements PersistedDataHost, DecryptedDirectMessageListener {

    private static final Logger log = LoggerFactory.getLogger(TradeManager.class);

    private static class AmbiguousPaymentException extends IllegalArgumentException {
        private AmbiguousPaymentException(String message) {
            super(message);
        }
    }

    private volatile boolean isShutDownStarted;
    private volatile boolean isShutDown;
    private final User user;
    @Getter
    private final KeyRing keyRing;
    private final CoreAccountService accountService;
    private final XmrWalletService xmrWalletService;
    @Getter
    private final CoreNotificationService notificationService;
    private final OfferBookService offerBookService;
    @Getter
    private final OpenOfferManager openOfferManager;
    private final ClosedTradableManager closedTradableManager;
    private final FailedTradesManager failedTradesManager;
    private final P2PService p2PService;
    private final PriceFeedService priceFeedService;
    private final TradeStatisticsManager tradeStatisticsManager;
    private final OfferUtil offerUtil;
    private final TradeUtil tradeUtil;
    @Getter
    private final ArbitratorManager arbitratorManager;
    private final MediatorManager mediatorManager;
    private final ProcessModelServiceProvider processModelServiceProvider;
    private final ClockWatcher clockWatcher;

    private final Map<String, TradeProtocol> tradeProtocolByUid = new HashMap<>();
    private final ExecutorService initTradeRequestExecutor = Utilities.getThreadPoolExecutor("InitTradeRequests", 1, 1, 64, 60);
    private final List<Consumer<String>> ambiguousPaymentRejectedListeners = new CopyOnWriteArrayList<>();
    private final PersistenceManager<TradableList<Trade>> persistenceManager;
    private final TradableList<Trade> tradableList = new TradableList<>();
    @Getter
    private final BooleanProperty tradesInitialized = new SimpleBooleanProperty();
    @Getter
    private final CompletableFuture<Void> tradeInitializationFuture = new CompletableFuture<>();
    @Getter
    private final LongProperty numPendingTrades = new SimpleLongProperty();
    private final ReferralIdService referralIdService;

    @Setter
    @Nullable
    private Consumer<String> lockedUpFundsHandler; // TODO: this is unused

    // set comparator for processing mailbox messages
    static {
        MailboxMessageService.setMailboxMessageComparator(new MailboxMessageComparator());
    }

    /**
     * Sort mailbox messages for processing.
     */
    public static class MailboxMessageComparator implements Comparator<MailboxMessage> {
        private static List<Class<? extends MailboxMessage>> messageOrder = Arrays.asList(
            AckMessage.class,
            DepositsConfirmedMessage.class,
            CancelTradeMessage.class,
            PaymentSentMessage.class,
            PaymentReceivedMessage.class,
            DisputeOpenedMessage.class,
            ChatMessage.class,
            DisputeClosedMessage.class);

        @Override
        public int compare(MailboxMessage m1, MailboxMessage m2) {
            int idx1 = messageOrder.indexOf(m1.getClass());
            int idx2 = messageOrder.indexOf(m2.getClass());
            return idx1 - idx2;
        }
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Constructor
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Inject
    public TradeManager(User user,
                        KeyRing keyRing,
                        CoreAccountService accountService,
                        XmrWalletService xmrWalletService,
                        CoreNotificationService notificationService,
                        OfferBookService offerBookService,
                        OpenOfferManager openOfferManager,
                        ClosedTradableManager closedTradableManager,
                        FailedTradesManager failedTradesManager,
                        P2PService p2PService,
                        PriceFeedService priceFeedService,
                        TradeStatisticsManager tradeStatisticsManager,
                        OfferUtil offerUtil,
                        TradeUtil tradeUtil,
                        ArbitratorManager arbitratorManager,
                        MediatorManager mediatorManager,
                        ProcessModelServiceProvider processModelServiceProvider,
                        ClockWatcher clockWatcher,
                        PersistenceManager<TradableList<Trade>> persistenceManager,
                        ReferralIdService referralIdService) {
        this.user = user;
        this.keyRing = keyRing;
        this.accountService = accountService;
        this.xmrWalletService = xmrWalletService;
        this.notificationService = notificationService;
        this.offerBookService = offerBookService;
        this.openOfferManager = openOfferManager;
        this.closedTradableManager = closedTradableManager;
        this.failedTradesManager = failedTradesManager;
        this.p2PService = p2PService;
        this.priceFeedService = priceFeedService;
        this.tradeStatisticsManager = tradeStatisticsManager;
        this.offerUtil = offerUtil;
        this.tradeUtil = tradeUtil;
        this.arbitratorManager = arbitratorManager;
        this.mediatorManager = mediatorManager;
        this.processModelServiceProvider = processModelServiceProvider;
        this.clockWatcher = clockWatcher;
        this.referralIdService = referralIdService;
        this.persistenceManager = persistenceManager;

        this.persistenceManager.initialize(tradableList, "PendingTrades", PersistenceManager.Source.PRIVATE);

        p2PService.addDecryptedDirectMessageListener(this);

        failedTradesManager.setUnFailTradeCallback(this::unFailTrade);

        HavenoUtils.tradeManager = this; // TODO: better way to share references?
        HavenoUtils.notificationService = notificationService;
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // PersistedDataHost
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Override
    public void readPersisted(Runnable completeHandler) {
        persistenceManager.readPersisted(persisted -> {
            synchronized (persisted.getList()) {
                tradableList.setAll(persisted.getList());
                tradableList.stream()
                        .filter(trade -> trade.getOffer() != null)
                        .forEach(trade -> trade.getOffer().setPriceFeedService(priceFeedService));
            }
            completeHandler.run();
        },
        completeHandler);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // DecryptedDirectMessageListener
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Override
    public void onDirectMessage(DecryptedMessageWithPubKey decryptedMessageWithPubKey, NodeAddress sender) {
        NetworkEnvelope networkEnvelope = decryptedMessageWithPubKey.getNetworkEnvelope();
        if (!(networkEnvelope instanceof InitTradeRequest) || isShutDownStarted) return;
        InitTradeRequest initTradeRequest = (InitTradeRequest) networkEnvelope;
        try {
            initTradeRequestExecutor.execute(() -> dispatchInitTradeRequest(decryptedMessageWithPubKey, initTradeRequest, sender));
        } catch (RejectedExecutionException e) {
            log.debug("Ignoring InitTradeRequest because admission is busy or shutting down");
        }
    }

    private void dispatchInitTradeRequest(DecryptedMessageWithPubKey message, InitTradeRequest request, NodeAddress sender) {
        String tradeId = request.getOfferId();
        try {
            // reject untrusted ids before allocating a trade thread
            if (isShutDownStarted || !isInitTradeRequestExpected(message, request, sender)) return;
            ThreadUtils.execute(() -> {
                if (!isShutDownStarted) handleInitTradeRequest(message, request, sender);
            }, tradeId);
        } catch (Throwable t) {
            log.warn("Error dispatching InitTradeRequest for tradeId={}: {}", tradeId, t.getMessage());
        }
    }

    private boolean isInitTradeRequestExpected(DecryptedMessageWithPubKey message, InitTradeRequest request, NodeAddress sender) {
        String tradeId = request.getOfferId();
        if (tradeId == null || tradeId.isEmpty() || sender == null || request.getMakerNodeAddress() == null
                || request.getTakerNodeAddress() == null || request.getTakerPubKeyRing() == null) return false;
        NodeAddress thisAddress = p2PService.getNetworkNode().getNodeAddress();
        if (thisAddress == null || request.getMakerNodeAddress().equals(request.getTakerNodeAddress())
                || request.getMakerNodeAddress().equals(request.getArbitratorNodeAddress())
                || request.getTakerNodeAddress().equals(request.getArbitratorNodeAddress())) return false;

        if (thisAddress.equals(request.getMakerNodeAddress())) {
            if (!sender.equals(request.getTakerNodeAddress())
                    || !message.getSignaturePubKey().equals(request.getTakerPubKeyRing().getSignaturePubKey())) return false;
            Optional<OpenOffer> openOffer = openOfferManager.getOpenOffer(tradeId);
            if (openOffer.isEmpty() || !openOffer.get().isAvailable()) {
                Optional<Trade> trade = getOpenOrClosedTrade(tradeId);
                if (trade.isEmpty() || !request.getTakerPubKeyRing().equals(trade.get().getTaker().getPubKeyRing())) {
                    sendAckMessage(sender, request.getTakerPubKeyRing(), request, false, "The offer with ID " + tradeId + " " + Offer.OFFER_UNAVAILABLE_MSG, null);
                }
                return false;
            }
            if (openOffer.get().getOffer().getPubKeyRing().equals(request.getTakerPubKeyRing())) return false;
            return openOffer.get().getChallenge() == null
                    || HavenoUtils.getChallengeHash(openOffer.get().getChallenge()).equals(HavenoUtils.getChallengeHash(request.getChallenge()));
        }

        if (thisAddress.equals(request.getArbitratorNodeAddress())) {
            Arbitrator arbitrator = user.getRegisteredArbitrator();
            if (arbitrator == null || !thisAddress.equals(arbitrator.getNodeAddress())) return false;
            Optional<Offer> offer = offerBookService.getOffers().stream().filter(e -> tradeId.equals(e.getId())).findFirst();
            if (offer.isEmpty() || !offer.get().getOwnerNodeAddress().equals(request.getMakerNodeAddress())) return false;
            // recheck the signing arbitrator before admitting the trade request
            if (offer.get().getOfferPayload().getArbitratorSignature() == null) return false;
            NodeAddress signerAddress = offer.get().getOfferPayload().getArbitratorSigner();
            Arbitrator signer = thisAddress.equals(signerAddress) ? arbitrator : user.getAcceptedArbitratorByAddress(signerAddress);
            if (signer == null || !HavenoUtils.isArbitratorSignatureValid(offer.get().getOfferPayload(), signer)) return false;
            if (offer.get().getChallengeHash() != null && !offer.get().getChallengeHash().equals(HavenoUtils.getChallengeHash(request.getChallenge()))) return false;
            if (!HavenoUtils.isGeneralPrivateOffersEnabled() && offer.get().isPrivateOffer() && !offer.get().hasBuyerAsTakerWithoutDeposit()) return false;
            Optional<Trade> trade = getOpenOrClosedTrade(tradeId);
            if (trade.isPresent() && (!(trade.get() instanceof ArbitratorTrade) || !hasOpenTrade(trade.get()))) return false;
            if (sender.equals(request.getMakerNodeAddress())) {
                return message.getSignaturePubKey().equals(offer.get().getPubKeyRing().getSignaturePubKey());
            }
            return trade.isPresent() && sender.equals(trade.get().getTaker().getNodeAddress())
                    && trade.get().getTaker().getPubKeyRing() != null
                    && message.getSignaturePubKey().equals(trade.get().getTaker().getPubKeyRing().getSignaturePubKey());
        }

        if (thisAddress.equals(request.getTakerNodeAddress()) && getOpenTrade(tradeId).filter(t -> t instanceof TakerTrade).isPresent()) {
            Arbitrator arbitrator = user.getAcceptedArbitratorByAddress(sender);
            return arbitrator != null && sender.equals(request.getArbitratorNodeAddress())
                    && message.getSignaturePubKey().equals(arbitrator.getPubKeyRing().getSignaturePubKey());
        }
        return false;
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Lifecycle
    ///////////////////////////////////////////////////////////////////////////////////////////

    public void onAllServicesInitialized() {
        if (p2PService.isBootstrapped()) {
            initTrades();
        } else {
            p2PService.addP2PServiceListener(new BootstrapListener() {
                @Override
                public void onDataReceived() {
                    initTrades();
                }
            });
        }

        // listen for account updates
        accountService.addListener(new AccountServiceListener() {

            @Override
            public void onAccountCreated() {
                log.info(TradeManager.class + ".accountService.onAccountCreated()");
                initTrades();
            }

            @Override
            public void onAccountOpened() {
                log.info(TradeManager.class + ".accountService.onAccountOpened()");
                initTrades();
            }

            @Override
            public void onAccountClosed() {
                log.info(TradeManager.class + ".accountService.onAccountClosed()");
                closeAllTrades();
            }

            @Override
            public void onPasswordChanged(String oldPassword, String newPassword) {
                // handled in XmrWalletService
            }
        });

        // periodically delete retained trade wallets whose finalized payout has reached the deletion threshold
        clockWatcher.addListener(new ClockWatcher.Listener() {
            @Override
            public void onSecondTick() {
            }

            @Override
            public void onMinuteTick() {
                ThreadUtils.submitToPool(() -> maybeDeleteExpiredTradeWallets());
            }
        });
    }

    private final Set<String> deletedTradeWalletIds = new HashSet<String>(); // cache of trade ids whose wallets have been deleted
    private final AtomicBoolean isDeletingExpiredTradeWallets = new AtomicBoolean(); // guard against overlapping sweeps
    private void maybeDeleteExpiredTradeWallets() {
        if (isShutDownStarted) return;
        if (!isDeletingExpiredTradeWallets.compareAndSet(false, true)) return; // skip if a sweep is already running
        try {
            for (Trade trade : getAllTrades()) {
                if (isShutDownStarted) return;
                try {
                    if (deletedTradeWalletIds.contains(trade.getId())) continue;
                    if (!trade.isPayoutDeletable()) continue;
                    if (!trade.walletExists()) {
                        deletedTradeWalletIds.add(trade.getId());
                        continue;
                    }
                    log.info("Deleting retained trade wallet for {} {} because finalized payout reached deletion threshold", trade.getClass().getSimpleName(), trade.getId());
                    trade.deleteWallet();
                    if (!trade.walletExists()) deletedTradeWalletIds.add(trade.getId());
                } catch (Exception e) {
                    log.warn("Error deleting expired trade wallet for {}: {}", trade.getId(), e.getMessage(), e);
                }
            }
        } finally {
            isDeletingExpiredTradeWallets.set(false);
        }
    }

    public void onShutDownStarted() {
        log.info("{}.onShutDownStarted()", getClass().getSimpleName());
        isShutDownStarted = true;
        initTradeRequestExecutor.shutdownNow();

        // collect trades to prepare for shut down
        List<Trade> trades = getAllTrades();

        // prepare to shut down trades in parallel
        Set<Runnable> tasks = new HashSet<Runnable>();
        for (Trade trade : trades) tasks.add(() -> {
            if (!trade.isInitialized()) return;
            try {
                trade.onShutDownStarted();
            } catch (Exception e) {
                if (e.getMessage() != null && e.getMessage().contains("Connection reset")) return; // expected if shut down with ctrl+c
                log.warn("Error notifying {} {} that shut down started: {}\n", trade.getClass().getSimpleName(), trade.getId(), e.getMessage(), e);
            }
        });
        try {
            ThreadUtils.awaitTasks(tasks);
        } catch (Exception e) {
            log.warn("Error notifying trades that shut down started: {}", e.getMessage());
            throw e;
        }
    }

    public void shutDown() {
        log.info("Shutting down {}", getClass().getSimpleName());
        isShutDown = true;
        initTradeRequestExecutor.shutdownNow();
        closeAllTrades();
        closedTradableManager.shutDown();
    }

    private void closeAllTrades() {

        // collect trades to shutdown
        List<Trade> trades = getAllTrades();

        // shut down trades in parallel
        Set<Runnable> tasks = new HashSet<Runnable>();
        for (Trade trade : trades) tasks.add(() -> {
            if (!trade.isInitialized()) return;
            try {
                trade.shutDown();
            } catch (Exception e) {
                if (e.getMessage() != null && (e.getMessage().contains("Connection reset") || e.getMessage().contains("Connection refused"))) return; // expected if shut down with ctrl+c
                log.warn("Error closing {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), e.getMessage(), e);
            }
        });
        try {
            ThreadUtils.awaitTasks(tasks);
        } catch (Exception e) {
            log.warn("Error shutting down trades: {}\n", e.getMessage(), e);
        }
    }

    public TradeProtocol getTradeProtocol(Trade trade) {
        synchronized (tradeProtocolByUid) {
            return tradeProtocolByUid.get(trade.getUid());
        }
    }

    private void unregisterTradeProtocol(Trade trade) {
        synchronized (tradeProtocolByUid) {
            tradeProtocolByUid.remove(trade.getUid());
        }
    }

    public TradeProtocol createTradeProtocol(Trade trade) {
        synchronized (tradeProtocolByUid) {
            TradeProtocol tradeProtocol = TradeProtocolFactory.getNewTradeProtocol(trade);
            TradeProtocol prev = tradeProtocolByUid.put(trade.getUid(), tradeProtocol);
            if (prev != null) log.error("We had already an entry with uid {}", trade.getUid());
            return tradeProtocol;
        }
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Init trades
    ///////////////////////////////////////////////////////////////////////////////////////////

    private void initTrades() {
        try {
            log.info("Initializing trades");

            // get all trades
            List<Trade> trades = getAllTrades();

            // remove trades duplicated across stores by an interrupted move
            removeDuplicateTrades(trades);
            resumeInterruptedTradeMoves();

            // initialize trades in parallel
            int threadPoolSize = 10;
            Set<Runnable> initTradeTasks = new HashSet<Runnable>();
            Set<Trade> tradesToSkip = new HashSet<Trade>();
            for (Trade trade : trades) {
                initTradeTasks.add(getInitTradeTask(trade, tradesToSkip));
            };
            ThreadUtils.awaitTasks(initTradeTasks, threadPoolSize);
            log.info("Done initializing trades");
            if (isShutDownStarted) return;

            // remove skipped trades
            trades.removeAll(tradesToSkip);

            // repair main wallet reservations before offers or UI actions can spend its outputs
            if (!HavenoUtils.isSeedNode()) {
                try {
                    xmrWalletService.fixReservedOutputs();
                } catch (Exception e) {
                    log.warn("Error repairing reserved outputs before trade wallet initialization: {}\n", e.getMessage(), e);
                }
            }

            // open trade wallets off the setup thread after all protocols have registered their listeners
            ThreadUtils.submitToPool(() -> initTradeWallets(trades));
        } catch (Exception e) {
            log.warn("Error initializing trades: {}\n", e.getMessage(), e);
            if (!isShutDownStarted) tradeInitializationFuture.completeExceptionally(e);
        }
    }

    private void initTradeWallets(List<Trade> trades) {
        try {
            Set<Trade> uninitializedTrades = new HashSet<Trade>();
            Set<Runnable> initWalletTasks = new HashSet<Runnable>();
            for (Trade trade : trades) {
                initWalletTasks.add(() -> {
                    if (isShutDownStarted) return;
                    if (trade.getInitError() != null) {

                        // complete cleanup which deleted the wallet but did not finish before the last shutdown
                        ThreadUtils.submitToPool(() -> {
                            try {
                                if (failedTradesManager.getObservableList().contains(trade) && !trade.isArbitrator() && !trade.walletExists()) trade.maybeCompleteProtocolErrorCleanup();
                            } catch (Exception e) {
                                log.warn("Error cleaning up failed {} {} whose wallet is deleted: {}", trade.getClass().getSimpleName(), trade.getShortId(), e.getMessage(), e);
                            }
                        });
                        return;
                    }
                    try {
                        trade.initializeWallet();

                        // record if protocol didn't initialize, except closed trades, which are terminal
                        if (!trade.isDepositsPublished() && !closedTradableManager.getClosedTrades().contains(trade)) {
                            synchronized (uninitializedTrades) {
                                uninitializedTrades.add(trade);
                            }
                        }
                    } catch (Exception e) {
                        handleTradeInitializationError(trade, e);
                    }
                });
            }
            ThreadUtils.awaitTasks(initWalletTasks, 10);
            if (isShutDownStarted) return;

            // process after all trades initialized
            if (!HavenoUtils.isSeedNode()) {

                // handle uninitialized trades
                for (Trade trade : uninitializedTrades) {
                    trade.onProtocolInitializationError();
                }

                // freeze or thaw outputs
                if (isShutDownStarted) return;
                xmrWalletService.fixReservedOutputs(); // TODO: this can cause application to hang on startup

                // reset any available funded address entries
                if (isShutDownStarted) return;
                xmrWalletService.getAddressEntriesForAvailableBalanceStream()
                        .filter(addressEntry -> addressEntry.getOfferId() != null)
                        .forEach(addressEntry -> {
                            log.warn("Swapping pending {} entries at startup. offerId={}", addressEntry.getContext(), addressEntry.getOfferId());
                            xmrWalletService.swapAddressEntryToAvailable(addressEntry.getOfferId(), addressEntry.getContext());
                        });

                checkForLockedUpFunds();
            }

            // apply trade period state
            if (isShutDownStarted) return;
            applyTradePeriodState();

            // notify that persisted trades initialized
            log.info("Done postprocessing after initializing trades");
            if (isShutDownStarted) return;
            UserThread.execute(() -> {
                if (!isShutDownStarted) tradesInitialized.set(true);
            });
            getObservableList().addListener((ListChangeListener<Trade>) change -> onTradesChanged());
            onTradesChanged();

            // We do not include failed trades as they should not be counted anyway in the trade statistics
            // TODO: remove stats?
            Set<Trade> nonFailedTrades = new HashSet<>(closedTradableManager.getClosedTrades());
            nonFailedTrades.addAll(tradableList.getList());
            String referralId = referralIdService.getOptionalReferralId().orElse(null);
            boolean isTorNetworkNode = p2PService.getNetworkNode() instanceof TorNetworkNode;
            tradeStatisticsManager.maybePublishTradeStatistics(nonFailedTrades, referralId, isTorNetworkNode);
            if (!isShutDownStarted) tradeInitializationFuture.complete(null);
        } catch (Exception e) {
            log.warn("Error initializing trades: {}\n", e.getMessage(), e);
            if (!isShutDownStarted) tradeInitializationFuture.completeExceptionally(e);
        }
    }

    private Runnable getInitTradeTask(Trade trade, Set<Trade> tradesToSkip) {
        return () -> {
            try {

                // skip if failed and error handling not scheduled
                if (failedTradesManager.getObservableList().contains(trade)) {
                    if (!trade.isProtocolErrorHandlingScheduled()) {
                        log.warn("Skipping initialization of failed trade {} {}", trade.getClass().getSimpleName(), trade.getId());
                        synchronized (tradesToSkip) {
                            tradesToSkip.add(trade);
                        }
                        return;
                    }

                    // skip if superseded by an open trade for the same id, completing cleanup which did not finish before the last shutdown
                    if (getOpenTrade(trade.getId()).isPresent()) {
                        log.warn("Skipping initialization of failed {} {} superseded by an open trade for the same id", trade.getClass().getSimpleName(), trade.getShortId());
                        trade.onSuperseded();
                        ThreadUtils.submitToPool(() -> {
                            try {
                                trade.maybeCompleteProtocolErrorCleanup();
                            } catch (Exception e) {
                                log.warn("Error cleaning up superseded failed {} {}: {}", trade.getClass().getSimpleName(), trade.getShortId(), e.getMessage(), e);
                            }
                        });
                        synchronized (tradesToSkip) {
                            tradesToSkip.add(trade);
                        }
                        return;
                    }
                }

                // initialize trade
                initTrade(trade, false);
            } catch (Exception e) {
                handleTradeInitializationError(trade, e);
            }
        };
    }

    private void handleTradeInitializationError(Trade trade, Exception e) {
        if (isShutDownStarted) return;
        log.warn("Error initializing {} {}: {}\n", trade.getClass().getSimpleName(), trade.getId(), e.getMessage(), e);
        trade.setInitError(e);
        trade.prependErrorMessage(e.getMessage());
    }

    // remove trades with duplicate uids from their stores, which can happen when a move between stores is interrupted
    // by shutdown. prefer the latest completion transition, then completed closed over pending over failed
    private void removeDuplicateTrades(List<Trade> trades) {
        Map<String, Trade> tradesByUid = new HashMap<String, Trade>();
        for (Trade trade : new ArrayList<Trade>(trades)) {
            Trade other = tradesByUid.get(trade.getUid());
            if (other == null) {
                tradesByUid.put(trade.getUid(), trade);
                continue;
            }
            int revisionOrder = Long.compare(trade.getCompletedRevision(), other.getCompletedRevision());
            Trade duplicate = revisionOrder > 0 || (revisionOrder == 0 && getStorePriority(trade) > getStorePriority(other)) ? other : trade;
            if (duplicate == other) tradesByUid.put(trade.getUid(), trade);
            log.warn("Removing {} {} with duplicate uid from its store. That should never happen. uid={}", duplicate.getClass().getSimpleName(), duplicate.getId(), duplicate.getUid());
            removeDuplicateTrade(duplicate);
            trades.remove(duplicate);
        }
    }

    private int getStorePriority(Trade trade) {
        if (closedTradableManager.getClosedTrades().contains(trade)) return trade.isReopened() ? 0 : 3;
        if (failedTradesManager.getObservableList().contains(trade)) return 1;
        return 2; // pending
    }

    private void resumeInterruptedTradeMoves() {
        for (Trade trade : closedTradableManager.getClosedTrades()) {
            synchronized (trade) {
                if (!trade.isReopened()) continue;
                addTrade(trade); // initialization follows once all interrupted moves have been recovered
                persistReopenedTrade(trade);
            }
        }
    }

    // remove a duplicate trade from whichever store holds it
    private void removeDuplicateTrade(Trade trade) {
        if (closedTradableManager.getClosedTrades().contains(trade)) closedTradableManager.removeTrade(trade);
        else if (failedTradesManager.getObservableList().contains(trade)) failedTradesManager.removeTrade(trade);
        else removeTrade(trade);
    }

    private void initTrade(Trade trade) {
        initTrade(trade, true);
    }

    private void initTrade(Trade trade, boolean initializeWallet) {
        if (isShutDown) return;
        if (getTradeProtocol(trade) != null) return;
        initTradeAndProtocol(trade, createTradeProtocol(trade));
        if (initializeWallet) trade.initializeWallet();
        requestPersistence();
    }

    private void initTradeAndProtocol(Trade trade, TradeProtocol tradeProtocol) {
        tradeProtocol.initialize(processModelServiceProvider, this);
        requestPersistence(); // TODO requesting persistence twice with initTrade()
    }

    public void requestPersistence() {
        persistenceManager.requestPersistence();
    }

    public void persistNow(@Nullable Runnable completeHandler) {
        persistenceManager.persistNow(completeHandler);
    }

    public void persistNowAndWait() {
        persistenceManager.persistNowAndWait();
    }

    /**
     * Persists a mutation of the given trade to whichever container owns it: post-close mutations
     * (payout/dispute state, ack state) go to the closed-trades log, failed trades to the failed-trades
     * store, the rest to the pending store.
     */
    public void requestPersistence(Trade trade) {
        if (isClosedTradeOwner(trade)) {
            closedTradableManager.persistClosedTrade(trade);
        } else if (failedTradesManager.getObservableList().contains(trade)) {
            failedTradesManager.requestPersistence();
        } else {
            requestPersistence();
        }
    }

    public void persistNow(Trade trade, @Nullable Runnable completeHandler) {
        if (isClosedTradeOwner(trade)) {
            closedTradableManager.persistClosedTrade(trade); // durable (or queued for retry) on return
            if (completeHandler != null) completeHandler.run();
        } else if (failedTradesManager.getObservableList().contains(trade)) {
            failedTradesManager.persistNow(completeHandler);
        } else {
            persistNow(completeHandler);
        }
    }

    private boolean isClosedTradeOwner(Trade trade) {
        // a reopened trade can retain a closed recovery copy until its pending write succeeds
        return closedTradableManager.getClosedTrades().contains(trade)
                && (trade.isCompleted() || !hasTradeInstance(trade));
    }

    private void handleInitTradeRequest(DecryptedMessageWithPubKey decryptedMessageWithPubKey, InitTradeRequest request, NodeAddress sender) {
        log.info("TradeManager handling InitTradeRequest for tradeId={}, sender={}, uid={}", request.getOfferId(), sender, request.getUid());

        try {
            Validator.nonEmptyStringOf(request.getOfferId());
        } catch (Throwable t) {
            log.warn("Invalid InitTradeRequest message " + request.toString());
            return;
        }

        // verify that maker, taker, and arbitrator addresses are different
        if (request.getMakerNodeAddress().equals(request.getTakerNodeAddress()) ||
                request.getMakerNodeAddress().equals(request.getArbitratorNodeAddress()) ||
                request.getTakerNodeAddress().equals(request.getArbitratorNodeAddress())) {
            log.warn("Ignoring InitTradeRequest because maker, taker, and arbitrator addresses must be different, tradeId={}, sender={}", request.getOfferId(), sender);
            return;
        }

        // handle request as maker
        if (request.getMakerNodeAddress().equals(p2PService.getNetworkNode().getNodeAddress())) {

            // get open offer
            Optional<OpenOffer> openOfferOptional = openOfferManager.getOpenOffer(request.getOfferId());

            // reject if offer is unavailable so taker fails fast instead of timing out
            if (!openOfferOptional.isPresent() || openOfferOptional.get().getState() != OpenOffer.State.AVAILABLE) {
                log.warn("Rejecting InitTradeRequest to maker because offer is not available, offerId={}, sender={}", request.getOfferId(), sender);
                Optional<Trade> existingTrade = getOpenOrClosedTrade(request.getOfferId());
                boolean isCurrentTaker = existingTrade.isPresent() && request.getTakerPubKeyRing().equals(existingTrade.get().getTaker().getPubKeyRing());
                if (!isCurrentTaker) sendAckMessage(sender, request.getTakerPubKeyRing(), request, false, "The offer with ID " + request.getOfferId() + " " + Offer.OFFER_UNAVAILABLE_MSG, null); // skip nack on duplicate request from current taker
                return;
            }
            OpenOffer openOffer = openOfferOptional.get();
            Offer offer = openOffer.getOffer();

            // validate challenge
            if (openOffer.getChallenge() != null && !HavenoUtils.getChallengeHash(openOffer.getChallenge()).equals(HavenoUtils.getChallengeHash(request.getChallenge()))) {
                log.warn("Ignoring InitTradeRequest to maker because challenge is incorrect, tradeId={}, sender={}", request.getOfferId(), sender);
                return;
            }
  
            // ensure trade does not already exist
            Optional<Trade> tradeOptional = getOpenOrClosedTrade(request.getOfferId());
            if (tradeOptional.isPresent()) {
                log.warn("Ignoring InitTradeRequest to maker because trade already exists with id " + request.getOfferId() + ". This should never happen.");
                return;
            }
  
            // verify maker and taker pubKeyRings are different
            if (offer.getPubKeyRing().equals(request.getTakerPubKeyRing())) {
                log.warn("Ignoring InitTradeRequest to maker because maker and taker pubKeyRings are the same, tradeId={}, sender={}", request.getOfferId(), sender);
                return;
            }

            // validate the amount and price before they can block another trade's payment
            try {
                checkArgument(request.getTradeAmount() > 0, "Trade amount must be positive");
                checkArgument(BigInteger.valueOf(request.getTradeAmount()).compareTo(offer.getMinAmount()) >= 0, "Trade amount is less than minimum offer amount");
                checkArgument(BigInteger.valueOf(request.getTradeAmount()).compareTo(offer.getAmount()) <= 0, "Trade amount exceeds offer amount");
                checkArgument(processModelServiceProvider.getAccountAgeWitnessService().verifyTakersTradeAmount(offer, BigInteger.valueOf(request.getTradeAmount()), decryptedMessageWithPubKey.getSignaturePubKey(), request.getAccountAgeWitnessHash()), "Trade amount exceeds the taker's trade limit");
                checkArgument(request.getTradePrice() > 0, "Trade price must be positive");
                offer.verifyTradePrice(request.getTradePrice(), true);
            } catch (Exception e) {
                log.warn("Rejecting InitTradeRequest to maker, tradeId={}, error={}", request.getOfferId(), e.getMessage());
                sendAckMessage(sender, request.getTakerPubKeyRing(), request, false, e.getMessage(), null);
                return;
            }

            // initialize trade
            Trade trade;
            if (offer.isBuyOffer())
                trade = new BuyerAsMakerTrade(offer,
                        BigInteger.valueOf(request.getTradeAmount()),
                        request.getTradePrice(),
                        xmrWalletService,
                        getNewProcessModel(offer),
                        UUID.randomUUID().toString(),
                        p2PService.getNetworkNode().getNodeAddress(),
                        sender,
                        null, // maker selects arbitrator later
                        openOffer.getChallenge());
            else
                trade = new SellerAsMakerTrade(offer,
                        BigInteger.valueOf(request.getTradeAmount()),
                        request.getTradePrice(),
                        xmrWalletService,
                        getNewProcessModel(offer),
                        UUID.randomUUID().toString(),
                        p2PService.getNetworkNode().getNodeAddress(),
                        sender,
                        null,
                        openOffer.getChallenge());
            trade.getMaker().setPaymentAccountId(trade.getOffer().getOfferPayload().getMakerPaymentAccountId()); // TODO: initialize these fields in ProcessInitTradeRequest
            trade.getTaker().setPaymentAccountId(request.getTakerPaymentAccountId());
            trade.getMaker().setPubKeyRing(trade.getOffer().getPubKeyRing());
            trade.getTaker().setPubKeyRing(request.getTakerPubKeyRing());
            trade.getSelf().setPaymentAccountId(offer.getOfferPayload().getMakerPaymentAccountId());
            trade.getSelf().setReserveTxHash(openOffer.getReserveTxHash());
            trade.getSelf().setReserveTxHex(openOffer.getReserveTxHex());
            trade.getSelf().setReserveTxKey(openOffer.getReserveTxKey());
            trade.getSelf().setReserveTxKeyImages(offer.getOfferPayload().getReserveTxKeyImages());

            // claim the offer atomically with cancellation
            if (!openOfferManager.reserveOpenOffer(openOffer)) {
                sendAckMessage(sender, request.getTakerPubKeyRing(), request, false, "The offer with ID " + request.getOfferId() + " " + Offer.OFFER_UNAVAILABLE_MSG, null);
                return;
            }

            boolean tradeAdded = false;
            boolean ambiguousPaymentRejected = false;
            try {
                addMakerTrade(trade);
                tradeAdded = true;
            } catch (AmbiguousPaymentException e) {
                sendAckMessage(sender, request.getTakerPubKeyRing(), request, false, e.getMessage(), null);
                ambiguousPaymentRejected = true;
            } catch (IllegalArgumentException e) {
                sendAckMessage(sender, request.getTakerPubKeyRing(), request, false, e.getMessage(), null);
                return;
            } finally {
                if (!tradeAdded) openOfferManager.unreserveOpenOffer(openOffer);
            }
            if (ambiguousPaymentRejected) {
                notifyAmbiguousPaymentRejected(offer.getId());
                return;
            }

            // initialize only after the offer and payment amount have been claimed
            try {
                shutDownPriorFailedTrades(request.getOfferId());
                initTradeAndProtocol(trade, createTradeProtocol(trade));
            } catch (Exception e) {
                log.warn("Maker error initializing trade protocol, tradeId={}", trade.getId(), e);
                trade.onProtocolInitializationError();
                sendAckMessage(sender, request.getTakerPubKeyRing(), request, false, e.getMessage(), null);
                return;
            }
  
            // process with protocol
            ((MakerProtocol) getTradeProtocol(trade)).handleInitTradeRequest(request, sender, errorMessage -> {
                log.warn("Maker error during trade initialization: " + errorMessage);
                trade.onProtocolInitializationError();
            });
        }

        // handle request as arbitrator
        else if (request.getArbitratorNodeAddress().equals(p2PService.getNetworkNode().getNodeAddress())) {

            // verify this node is registered arbitrator
            Arbitrator thisArbitrator = user.getRegisteredArbitrator();
            NodeAddress thisAddress = p2PService.getNetworkNode().getNodeAddress();
            if (thisArbitrator == null || !thisArbitrator.getNodeAddress().equals(thisAddress)) {
                log.warn("Ignoring InitTradeRequest because we are not an arbitrator, tradeId={}, sender={}", request.getOfferId(), sender);
                return;
            }

            // get offer associated with trade
            Offer offer = null;
            for (Offer anOffer : offerBookService.getOffers()) {
                if (anOffer.getId().equals(request.getOfferId())) {
                    offer = anOffer;
                }
            }
            if (offer == null) {
                log.warn("Ignoring InitTradeRequest to arbitrator because offer is not on the books, tradeId={}, sender={}", request.getOfferId(), sender);
                return;
            }

            // verify maker is offer owner
            if (!offer.getOwnerNodeAddress().equals(request.getMakerNodeAddress())) {
                log.warn("Ignoring InitTradeRequest to arbitrator because maker is not offer owner, tradeId={}, sender={}", request.getOfferId(), sender);
                return;
            }

            // validate challenge hash
            if (offer.getChallengeHash() != null && !offer.getChallengeHash().equals(HavenoUtils.getChallengeHash(request.getChallenge()))) {
                log.warn("Ignoring InitTradeRequest to arbitrator because challenge hash is incorrect, tradeId={}, sender={}", request.getOfferId(), sender);
                return;
            }

            // reject private offer with a buyer deposit if disabled
            if (!HavenoUtils.isGeneralPrivateOffersEnabled() && offer.isPrivateOffer() && !offer.hasBuyerAsTakerWithoutDeposit()) {
                log.warn("Ignoring InitTradeRequest to arbitrator because private offers with a buyer deposit are not enabled, tradeId={}, sender={}", request.getOfferId(), sender);
                return;
            }

            // handle trade
            Trade trade;
            Optional<Trade> tradeOptional = getOpenOrClosedTrade(offer.getId());

            // supersede open unfunded trade on new request from maker, e.g. a prior attempt failed without cleanup on this node
            if (tradeOptional.isPresent()
                    && hasOpenTrade(tradeOptional.get())
                    && !tradeOptional.get().isDepositRequested()
                    && sender.equals(tradeOptional.get().getMaker().getNodeAddress())
                    && offer.getPubKeyRing().getSignaturePubKey().equals(decryptedMessageWithPubKey.getSignaturePubKey())) {
                supersedeOpenTrade(tradeOptional.get());
                tradeOptional = Optional.empty();
            }

            if (tradeOptional.isPresent()) {
                trade = tradeOptional.get();

                // verify request is from taker
                if (!sender.equals(trade.getTaker().getNodeAddress())) {
                    if (sender.equals(trade.getMaker().getNodeAddress())) {
                        log.warn("Received InitTradeRequest from maker to arbitrator for trade that is already initializing, tradeId={}, sender={}", request.getOfferId(), sender);
                        sendAckMessage(sender, trade.getMaker().getPubKeyRing(), request, false, "Trade is already initializing for " + getClass().getSimpleName() + " " + trade.getId(), null);
                    } else {
                        log.warn("Ignoring InitTradeRequest from non-taker, tradeId={}, sender={}", request.getOfferId(), sender);
                    }
                    return;
                }
            } else {

                // verify request is from maker
                if (!offer.getPubKeyRing().getSignaturePubKey().equals(decryptedMessageWithPubKey.getSignaturePubKey())) {
                    log.warn("Ignoring InitTradeRequest to arbitrator because signature pub key does not match maker pub key, tradeId={}, sender={}", request.getOfferId(), sender);
                    return;
                }
                if (!sender.equals(offer.getOwnerNodeAddress())) {
                    log.warn("Ignoring InitTradeRequest to arbitrator because request must be from maker when trade is not initialized, tradeId={}, sender={}", request.getOfferId(), sender);
                    return;
                }

                // shut down any prior failed trades for this id so they stop processing messages for the new attempt
                shutDownPriorFailedTrades(offer.getId());

                // create arbitrator trade
                trade = new ArbitratorTrade(offer,
                        BigInteger.valueOf(request.getTradeAmount()),
                        offer.getOfferPayload().getPrice(),
                        xmrWalletService,
                        getNewProcessModel(offer),
                        UUID.randomUUID().toString(),
                        offer.getOwnerNodeAddress(),
                        request.getTakerNodeAddress(),
                        p2PService.getNetworkNode().getNodeAddress(),
                        request.getChallenge());

                // set reserve tx hash if available
                Optional<SignedOffer> signedOfferOptional = openOfferManager.getSignedOfferById(request.getOfferId());
                if (signedOfferOptional.isPresent()) {
                    SignedOffer signedOffer = signedOfferOptional.get();
                    trade.getMaker().setReserveTxHash(signedOffer.getReserveTxHash());
                }

                // initialize trade protocol
                initTradeAndProtocol(trade, createTradeProtocol(trade));
                addTrade(trade);
            }

            // process with protocol
            ((ArbitratorProtocol) getTradeProtocol(trade)).handleInitTradeRequest(request, sender, errorMessage -> {
                log.warn("Arbitrator error during trade initialization for trade {}: {}", trade.getId(), errorMessage);
                trade.onProtocolInitializationError(); // TODO: this should be called internally in the protocol instead?
            });

            requestPersistence();
        }

        // handle request as taker
        else if (request.getTakerNodeAddress().equals(p2PService.getNetworkNode().getNodeAddress())) {

            // verify request is from arbitrator
            Arbitrator arbitrator = user.getAcceptedArbitratorByAddress(sender);
            if (arbitrator == null) {
                log.warn("Ignoring InitTradeRequest to taker because request is not from accepted arbitrator, tradeId={}, sender={}", request.getOfferId(), sender);
                return;
            }

            // get trade
            Optional<Trade> tradeOptional = getOpenTrade(request.getOfferId());
            if (!tradeOptional.isPresent()) {
                log.warn("Ignoring InitTradeRequest to taker because trade is not initialized, tradeId={}, sender={}", request.getOfferId(), sender);
                return;
            }
            Trade trade = tradeOptional.get();

            // process with protocol
            ((TakerProtocol) getTradeProtocol(trade)).handleInitTradeRequest(request, sender);
        }
        
        // invalid sender
        else {
            log.warn("Ignoring InitTradeRequest because sender is not maker, arbitrator, or taker, tradeId={}, sender={}", request.getOfferId(), sender);
            return;
        }
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Take offer
    ///////////////////////////////////////////////////////////////////////////////////////////

    public void checkOfferAvailability(Offer offer,
                                       boolean isTakerApiUser,
                                       String paymentAccountId,
                                       BigInteger tradeAmount,
                                       ResultHandler resultHandler,
                                       ErrorMessageHandler errorMessageHandler) {
        offer.checkOfferAvailability(getOfferAvailabilityModel(offer, isTakerApiUser, paymentAccountId, tradeAmount), resultHandler, errorMessageHandler);
    }

    // First we check if offer is still available then we create the trade with the protocol
    public void onTakeOffer(BigInteger tradeAmount,
                            BigInteger fundsNeededForTrade,
                            Offer offer,
                            String paymentAccountId,
                            boolean useSavingsWallet,
                            boolean isTakerApiUser,
                            ResultHandler offerAvailableHandler,
                            TradeResultHandler tradeResultHandler,
                            ErrorMessageHandler errorMessageHandler) {

        // check offer availability and create trade if available
        String challenge = offer.getChallenge(); // the take keeps the challenge it starts with
        checkOfferAvailability(offer, isTakerApiUser, paymentAccountId, tradeAmount, () -> {
            if (offer.getState() == Offer.State.AVAILABLE) {
                offerAvailableHandler.handleResult();
                ThreadUtils.execute(() -> {
                    try {

                        // check that offer is not already used in an open, closed, or failed trade
                        checkArgument(!wasOfferAlreadyUsedInTrade(offer.getId()), "Cannot take offer because it was already used in a trade");

                        // check that trade is not already open
                        Optional<Trade> tradeOptional = getOpenTrade(offer.getId());
                        if (tradeOptional.isPresent()) throw new RuntimeException("Cannot create trade protocol because trade with ID " + offer.getId() + " is already open");

                        // check that failed trade is not processing
                        tradeOptional = getFailedTrade(offer.getId());
                        if (tradeOptional.isPresent() && tradeOptional.get().walletExists()) throw new RuntimeException("Cannot create trade protocol because trade with ID " + offer.getId() + " has failed but is not processed");

                        // create trade
                        Trade trade;
                        if (offer.isBuyOffer()) {
                            trade = new SellerAsTakerTrade(offer,
                                    tradeAmount,
                                    offer.getPrice().getValue(),
                                    xmrWalletService,
                                    getNewProcessModel(offer),
                                    UUID.randomUUID().toString(),
                                    offer.getMakerNodeAddress(),
                                    P2PService.getMyNodeAddress(),
                                    null,
                                    challenge);
                        } else {
                            trade = new BuyerAsTakerTrade(offer,
                                    tradeAmount,
                                    offer.getPrice().getValue(),
                                    xmrWalletService,
                                    getNewProcessModel(offer),
                                    UUID.randomUUID().toString(),
                                    offer.getMakerNodeAddress(),
                                    P2PService.getMyNodeAddress(),
                                    null,
                                    challenge);
                        }
                        trade.getProcessModel().setUseSavingsWallet(useSavingsWallet);
                        trade.getProcessModel().setFundsNeededForTrade(fundsNeededForTrade.longValueExact());
                        trade.getMaker().setPaymentAccountId(offer.getOfferPayload().getMakerPaymentAccountId());
                        trade.getMaker().setPubKeyRing(offer.getPubKeyRing());
                        trade.getSelf().setPubKeyRing(keyRing.getPubKeyRing());
                        trade.getSelf().setPaymentAccountId(paymentAccountId);
                        trade.getSelf().setPaymentMethodId(user.getPaymentAccount(paymentAccountId).getPaymentAccountPayload().getPaymentMethodId());
                
                        // initialize trade protocol
                        TradeProtocol tradeProtocol = createTradeProtocol(trade);

                        // check again together with the add, since takes of one offer can run on two threads
                        synchronized (tradableList.getList()) {
                            if (getOpenTrade(offer.getId()).isPresent()) throw new RuntimeException("Cannot create trade protocol because another trade of the offer is already open");
                            addTrade(trade);
                        }
                        initTradeAndProtocol(trade, tradeProtocol);
                        trade.addInitProgressStep();

                        // process with protocol
                        ((TakerProtocol) tradeProtocol).onTakeOffer(result -> {
                            tradeResultHandler.handleResult(trade);
                            requestPersistence();
                        }, errorMessage -> {
                            log.warn("Taker error during trade initialization: " + errorMessage);
                            trade.onProtocolInitializationError();
                            xmrWalletService.resetAddressEntriesForOpenOffer(trade.getId()); // TODO: move this into protocol error handling
                            errorMessageHandler.handleErrorMessage(errorMessage);
                        });

                        requestPersistence();
                    } catch (Throwable t) {
                        log.warn("Error taking offer: " + t.getMessage(), t);
                        errorMessageHandler.handleErrorMessage(t.getMessage());
                    }
                }, offer.getId());
            } else {
                String errorMessage = "Cannot take offer " + offer.getId() + " because it's not available, state=" + offer.getState();
                log.warn(errorMessage);
                errorMessageHandler.handleErrorMessage(errorMessage);
            }
        }, errorMessageHandler);
    }

    private ProcessModel getNewProcessModel(Offer offer) {
        return new ProcessModel(checkNotNull(offer).getId(),
                processModelServiceProvider.getUser().getAccountId(),
                processModelServiceProvider.getKeyRing().getPubKeyRing());
    }

    private OfferAvailabilityModel getOfferAvailabilityModel(Offer offer, boolean isTakerApiUser, String paymentAccountId, BigInteger tradeAmount) {
        return new OfferAvailabilityModel(
                offer,
                keyRing.getPubKeyRing(),
                xmrWalletService,
                p2PService,
                user,
                mediatorManager,
                tradeStatisticsManager,
                processModelServiceProvider.getAccountAgeWitnessService(),
                isTakerApiUser,
                paymentAccountId,
                tradeAmount,
                offerUtil);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Complete trade
    ///////////////////////////////////////////////////////////////////////////////////////////

    // TODO (woodser): remove this function
    public void onWithdrawRequest(String toAddress,
          Coin amount,
          Coin fee,
          KeyParameter aesKey,
          Trade trade,
          @Nullable String memo,
          ResultHandler resultHandler,
          FaultHandler faultHandler) {
        throw new RuntimeException("Withdraw trade funds after payout to Haveno wallet not supported");
    }

    // If trade was completed (closed without fault but might be closed by a dispute) we move it to the closed trades
    public void onTradeCompleted(Trade trade) {
        synchronized (trade) {
            if (trade.isCompleted()) return; // already completed, e.g. automatically
            // Mark completed BEFORE adding: add() synchronously appends a snapshot to the closed log,
            // so this persisted flag must already be set. Do not reorder.
            trade.setCompleted(true);
            closedTradableManager.add(trade);
            removeTrade(trade);
        }
        xmrWalletService.swapPayoutAddressEntryToAvailable(trade.getId()); // TODO The address entry should have been removed already. Check and if its the case remove that.
        requestPersistence();
    }

    // complete undisputed trades which settled normally or were canceled once their payout is unlocked
    private void autoCompleteTrades() {
        if (isShutDownStarted || !HavenoUtils.preferences.isAutoCompleteTrades()) return;
        if (!p2PService.getMailboxMessageService().getIsInitializedProperty().get()) return; // a mailbox message from before startup can still open a dispute
        for (Trade trade : getOpenTrades()) {
            boolean isSettled = trade.isCanceled() || (trade.isBuyer() ? trade.isPaymentReceivedMessageProcessed() : trade.isPaymentReceived()); // buyer awaits the seller's message
            if (!isSettled || !trade.isPayoutUnlocked() || trade.getDisputeState().isDisputed()) continue;
            log.info("Completing {} {} automatically", trade.getClass().getSimpleName(), trade.getShortId());
            onTradeCompleted(trade);
        }
    }

    public void unregisterTrade(Trade trade) {
        log.warn("Unregistering {} {}", trade.getClass().getSimpleName(), trade.getId());
        removeTrade(trade);
        removeFailedTrade(trade);
        if (!trade.isMaker()) xmrWalletService.swapPayoutAddressEntryToAvailable(trade.getId()); // TODO The address entry should have been removed already. Check and if its the case remove that.
        requestPersistence();
        ThreadUtils.submitToPool(() -> {
            if (isShutDownStarted) return;
            try {
                // release inputs no longer owned by an open offer or trade
                xmrWalletService.fixReservedOutputs();
            } catch (Exception e) {
                log.warn("Error updating reserved outputs after removing trade {}", trade.getId(), e);
            }
        });
    }

    public void removeTrade(Trade trade) {
        log.info("TradeManager.removeTrade() " + trade.getId());
        
        // remove trade
        synchronized (tradableList.getList()) {
            if (!tradableList.remove(trade)) return;
        }
        requestPersistence();
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Dispute
    ///////////////////////////////////////////////////////////////////////////////////////////

    public void closeDisputedTrade(String tradeId, DisputeState disputeState) {
        Optional<Trade> tradeOptional = getOpenTrade(tradeId);
        if (tradeOptional.isPresent()) {
            Trade trade = tradeOptional.get();
            trade.setDisputeState(disputeState);
            xmrWalletService.swapPayoutAddressEntryToAvailable(trade.getId());
            requestPersistence();
        }
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Trade period state
    ///////////////////////////////////////////////////////////////////////////////////////////

    private boolean tradePeriodStateApplied; // guard so the clock watcher listener is only registered once
    private void applyTradePeriodState() {
        updateTradePeriodState();
        if (tradePeriodStateApplied) return;
        tradePeriodStateApplied = true;
        clockWatcher.addListener(new ClockWatcher.Listener() {
            @Override
            public void onSecondTick() {
            }

            @Override
            public void onMinuteTick() {
                ThreadUtils.submitToPool(() -> { // update trades off main thread
                    updateTradePeriodState();
                    autoCompleteTrades();
                });
            }
        });
        HavenoUtils.preferences.getAutoCompleteTradesProperty().addListener((observable, oldValue, newValue) -> ThreadUtils.submitToPool(() -> autoCompleteTrades())); // apply as soon as enabled
    }

    // TODO: could use monerod.getBlocksByHeight() to more efficiently update trade period state
    private void updateTradePeriodState() {
        if (isShutDownStarted) return;
        for (Trade trade : getOpenTrades()) {
            if (!trade.isInitialized() || trade.isPayoutPublished()) continue;
            try {
                trade.maybeUpdateTradePeriod();
                Date maxTradePeriodDate = trade.getMaxTradePeriodDate();
                Date halfTradePeriodDate = trade.getHalfTradePeriodDate();
                if (maxTradePeriodDate != null && halfTradePeriodDate != null) {
                    Date now = new Date();
                    if (now.after(maxTradePeriodDate)) {
                        trade.setPeriodState(Trade.TradePeriodState.TRADE_PERIOD_OVER);
                        requestPersistence();
                    } else if (now.after(halfTradePeriodDate)) {
                        trade.setPeriodState(Trade.TradePeriodState.SECOND_HALF);
                        requestPersistence();
                    }
                }
            } catch (Exception e) {
                log.warn("Error updating trade period state for {} {}: {}", trade.getClass().getSimpleName(), trade.getShortId(), e.getMessage(), e);
                continue;
            }
        }
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Failed trade handling
    ///////////////////////////////////////////////////////////////////////////////////////////

    // If trade is in already in critical state (if taker role: taker fee; both roles: after deposit published)
    // we move the trade to FailedTradesManager
    public void onMoveInvalidTradeToFailedTrades(Trade trade) {
        log.warn("Moving {} {} to failed trades", trade.getClass().getSimpleName(), trade.getShortId());

        // shut down trade unless protocol error handling is scheduled, so it stays alive for polling
        if (trade.isInitialized() && !trade.isProtocolErrorHandlingScheduled()) {
            ThreadUtils.submitToPool(() -> {
                try {
                    trade.shutDown();
                } catch (Exception e) {
                    log.warn("Error shutting down {} {} on move to failed trades", trade.getClass().getSimpleName(), trade.getShortId(), e);
                } finally {
                    unregisterTradeProtocol(trade);
                }
            });
        }
        failedTradesManager.add(trade);
        removeTrade(trade);
        xmrWalletService.fixReservedOutputs();
    }

    public void onMoveFailedTradeToPendingTrades(Trade trade) {
        log.warn("Moving {} {} from failed trades to pending trades", trade.getClass().getSimpleName(), trade.getShortId());
        addTradeToPendingTrades(trade);
        failedTradesManager.removeTrade(trade);
        xmrWalletService.fixReservedOutputs();
    }

    public void onMoveClosedTradeToPendingTrades(Trade trade) {
        synchronized (trade) {
            log.warn("Moving {} {} from closed trades to pending trades", trade.getClass().getSimpleName(), trade.getShortId());
            trade.setCompleted(false);
            closedTradableManager.persistClosedTrade(trade);
            addTradeToPendingTrades(trade);
            persistReopenedTrade(trade);
        }
    }

    private void persistReopenedTrade(Trade trade) {
        try {
            // the ordinary persistence callback also runs on failure, so require a successful write
            persistenceManager.persistNowAndWait();
        } catch (RuntimeException e) {
            log.error("Could not persist reopened trade {}; retaining its closed record for recovery", trade.getId(), e);
            requestPersistence();
            UserThread.runAfter(() -> ThreadUtils.execute(() -> retryReopenedTrade(trade), trade.getId()), 30);
            return;
        }
        closedTradableManager.removeTrade(trade);
    }

    void retryReopenedTrade(Trade trade) {
        synchronized (trade) {
            if (isShutDownStarted || !trade.isReopened() || !hasOpenTrade(trade)
                    || !closedTradableManager.getClosedTrades().contains(trade)) return;
            persistReopenedTrade(trade);
        }
    }

    private void removeFailedTrade(Trade trade) {
        failedTradesManager.removeTrade(trade);
    }

    // shut down prior failed trades for the same id so they stop processing messages routed by offer id,
    // while retaining them in the failed trades list for records
    private void shutDownPriorFailedTrades(String tradeId) {
        for (Trade priorFailed : failedTradesManager.getTradesById(tradeId)) {
            if (priorFailed.isShutDown() || priorFailed.isSuperseded()) continue; // already handled by a prior attempt
            log.warn("Shutting down prior failed {} {} because a new trade is being created for the same id", priorFailed.getClass().getSimpleName(), priorFailed.getShortId());
            priorFailed.onSuperseded(); // keeps the shared trade-id executors for the new trade
            ThreadUtils.submitToPool(() -> {

                // complete scheduled error cleanup early so the wallet is deleted and not re-initialized on restart
                try {
                    priorFailed.maybeCompleteProtocolErrorCleanup();
                } catch (Exception e) {
                    log.warn("Error cleaning up prior failed {} {}: {}", priorFailed.getClass().getSimpleName(), priorFailed.getShortId(), e.getMessage(), e);
                }

                // shut down trade
                try {
                    priorFailed.shutDown();
                } catch (Exception e) {
                    log.warn("Error shutting down prior failed {} {}: {}", priorFailed.getClass().getSimpleName(), priorFailed.getShortId(), e.getMessage(), e);
                } finally {
                    unregisterTradeProtocol(priorFailed);
                }
            });
        }
    }

    // remove an open unfunded trade so a new trade can be created for the same id
    private void supersedeOpenTrade(Trade trade) {
        log.warn("Removing open {} {} superseded by a new trade for the same id", trade.getClass().getSimpleName(), trade.getShortId());
        trade.onSuperseded(); // keeps the shared trade-id executors for the new trade
        removeTrade(trade);
        trade.clearAndShutDown(); // deletes the unfunded trade's wallet
    }

    private void addTradeToPendingTrades(Trade trade) {
        if (!trade.isInitialized()) {
            ThreadUtils.submitToPool(() -> {
                try {
                    initTrade(trade);
                } catch (Exception e) {
                    handleTradeInitializationError(trade, e);
                }
            });
        }
        addTrade(trade);
    }

    public Stream<Trade> getTradesStreamWithFundsLockedIn() {
        synchronized (tradableList.getList()) {
            return getObservableList().stream().filter(Trade::isFundsLockedIn);
        }
    }

    private void checkForLockedUpFunds() {
        try {
            getSetOfFailedOrClosedTradeIdsFromLockedInFunds();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public Set<String> getSetOfFailedOrClosedTradeIdsFromLockedInFunds() throws TradeTxException {
        AtomicReference<TradeTxException> tradeTxException = new AtomicReference<>();
        synchronized (tradableList.getList()) {
            Set<String> tradesIdSet = getTradesStreamWithFundsLockedIn()
                    .filter(Trade::hasFailed)
                    .map(Trade::getId)
                    .collect(Collectors.toSet());
            tradesIdSet.addAll(failedTradesManager.getTradesStreamWithFundsLockedIn()
                    .filter(trade -> trade.getMakerDepositTx() != null || trade.getTakerDepositTx() != null)
                    .map(trade -> {
                        log.warn("We found a failed trade with locked up funds. " +
                                "That should never happen. trade ID=" + trade.getId());
                        return trade.getId();
                    })
                    .collect(Collectors.toSet()));
            tradesIdSet.addAll(closedTradableManager.getTradesStreamWithFundsLockedIn()
                    .map(trade -> {
                        MoneroTx makerDepositTx = trade.getMakerDepositTx();
                        if (makerDepositTx != null) {
                            if (!makerDepositTx.isConfirmed()) {
                                tradeTxException.set(new TradeTxException(Res.get("error.closedTradeWithUnconfirmedDepositTx", trade.getShortId()))); // TODO (woodser): rename to closedTradeWithLockedDepositTx
                            } else {
                                log.warn("We found a closed trade with locked up funds. " +
                                        "That should never happen. {} ID={}, state={}, payoutState={}, disputeState={}", trade.getClass().getSimpleName(), trade.getId(), trade.getState(), trade.getPayoutState(), trade.getDisputeState());
                            }
                        } else {
                            log.warn("Closed trade with locked up funds missing maker deposit tx. {} ID={}, state={}, payoutState={}, disputeState={}", trade.getClass().getSimpleName(), trade.getId(), trade.getState(), trade.getPayoutState(), trade.getDisputeState());
                            tradeTxException.set(new TradeTxException(Res.get("error.closedTradeWithNoDepositTx", trade.getShortId())));
                        }

                        MoneroTx takerDepositTx = trade.getTakerDepositTx();
                        if (takerDepositTx != null) {
                            if (!takerDepositTx.isConfirmed()) {
                                tradeTxException.set(new TradeTxException(Res.get("error.closedTradeWithUnconfirmedDepositTx", trade.getShortId())));
                            } else {
                                log.warn("We found a closed trade with locked up funds. " +
                                        "That should never happen. trade ID={} ID={}, state={}, payoutState={}, disputeState={}", trade.getClass().getSimpleName(), trade.getId(), trade.getState(), trade.getPayoutState(), trade.getDisputeState());
                            }
                        } else if (!trade.hasBuyerAsTakerWithoutDeposit()) {
                            log.warn("Closed trade with locked up funds missing taker deposit tx. {} ID={}, state={}, payoutState={}, disputeState={}", trade.getClass().getSimpleName(), trade.getId(), trade.getState(), trade.getPayoutState(), trade.getDisputeState());
                            tradeTxException.set(new TradeTxException(Res.get("error.closedTradeWithNoDepositTx", trade.getShortId())));
                        }
                        return trade.getId();
                    })
                    .collect(Collectors.toSet()));

            if (tradeTxException.get() != null)
                throw tradeTxException.get();

            return tradesIdSet;
        }
    }

    // If trade still has funds locked up it might come back from failed trades
    // Aborts unfailing if the address entries needed are not available
    private boolean unFailTrade(Trade trade) {
        if (!recoverAddresses(trade)) {
            log.warn("Failed to recover address during unFail trade");
            return false;
        }

        initTrade(trade);

        UserThread.execute(() -> {
            synchronized (tradableList.getList()) {
                if (!tradableList.contains(trade)) {
                    tradableList.add(trade);
                }
            }
        });

        return true;
    }

    // The trade is added to pending trades if the associated address entries are AVAILABLE and
    // the relevant entries are changed, otherwise it's not added and no address entries are changed
    private boolean recoverAddresses(Trade trade) {
        // Find addresses associated with this trade.
        var entries = tradeUtil.getAvailableAddresses(trade);
        if (entries == null)
            return false;

        xmrWalletService.recoverAddressEntry(trade.getId(), entries.second,
                XmrAddressEntry.Context.TRADE_PAYOUT);
        return true;
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Getters, Utils
    ///////////////////////////////////////////////////////////////////////////////////////////

    public void sendAckMessage(NodeAddress peer, PubKeyRing peersPubKeyRing, TradeMessage message, boolean result, @Nullable String errorMessage, String updatedMultisigHex) {

        // create ack message
        String tradeId = message.getOfferId();
        String sourceUid = message.getUid();
        AckMessage ackMessage = new AckMessage(P2PService.getMyNodeAddress(),
                AckMessageSourceType.TRADE_MESSAGE,
                message.getClass().getSimpleName(),
                sourceUid,
                tradeId,
                result,
                errorMessage,
                updatedMultisigHex);

        // send ack message
        if (!result) {
            if (errorMessage == null) {
                log.warn("Sending NACK for {} to peer {} without error message. That should never happen. tradeId={}, sourceUid={}",
                    ackMessage.getSourceMsgClassName(), peer, tradeId, sourceUid);
            }
            log.warn("Sending NACK for {} to peer {}. tradeId={}, sourceUid={}, errorMessage={}, updatedMultisigHex={}",
                    ackMessage.getSourceMsgClassName(), peer, tradeId, sourceUid, errorMessage, updatedMultisigHex == null ? "null" : updatedMultisigHex.length() + " characters");
        } else {
            log.info("Sending AckMessage for {} to peer {}. tradeId={}, sourceUid={}",
                    ackMessage.getSourceMsgClassName(), peer, tradeId, sourceUid);
        }
        p2PService.getMailboxMessageService().sendEncryptedMailboxMessage(
                peer,
                peersPubKeyRing,
                ackMessage,
                new SendMailboxMessageListener() {
                    @Override
                    public void onArrived() {
                        log.info("AckMessage for {} arrived at peer {}. tradeId={}, sourceUid={}",
                                ackMessage.getSourceMsgClassName(), peer, tradeId, sourceUid);
                    }

                    @Override
                    public void onStoredInMailbox() {
                        log.info("AckMessage for {} stored in mailbox for peer {}. tradeId={}, sourceUid={}",
                                ackMessage.getSourceMsgClassName(), peer, tradeId, sourceUid);
                    }

                    @Override
                    public void onFault(String errorMessage) {
                        log.error("AckMessage for {} failed. Peer {}. tradeId={}, sourceUid={}, errorMessage={}",
                                ackMessage.getSourceMsgClassName(), peer, tradeId, sourceUid, errorMessage);
                    }
                }
        );
    }

    public ObservableList<Trade> getObservableList() {
        synchronized (tradableList.getList()) {
            return tradableList.getObservableList();
        }
    }

    public BooleanProperty tradesInitializedProperty() {
        return tradesInitialized;
    }

    public boolean isMyOffer(Offer offer) {
        return offer.isMyOffer(keyRing);
    }

    public boolean wasOfferAlreadyUsedInTrade(String offerId) {
        return getOpenTrade(offerId).isPresent() ||
                failedTradesManager.getTradeById(offerId).isPresent() ||
                closedTradableManager.getTradableById(offerId).isPresent();
    }

    public boolean isBuyer(Offer offer) {
        // If I am the maker, we use the OfferDirection, otherwise the mirrored direction
        if (isMyOffer(offer))
            return offer.isBuyOffer();
        else
            return offer.getDirection() == OfferDirection.SELL;
    }

    // TODO: make Optional<Trade> versus Trade return types consistent
    public Trade getTrade(String tradeId) {
        return getOpenTrade(tradeId).orElseGet(() -> getClosedTrade(tradeId).orElseGet(() -> getFailedTrade(tradeId).orElseGet(() -> null)));
    }

    public boolean hasTrade(String tradeId) {
        return getTrade(tradeId) != null;
    }

    public Optional<Trade> getOpenTrade(String tradeId) {
        synchronized (tradableList.getList()) {
            return tradableList.stream().filter(e -> e.getId().equals(tradeId)).findFirst();
        }
    }

    public boolean hasOpenTrade(Trade trade) {
        synchronized (tradableList.getList()) {
            return tradableList.contains(trade);
        }
    }

    // checks for the trade instance, since id lookups can match another trade with the same id
    public boolean hasTradeInstance(Trade trade) {
        return hasOpenTrade(trade) || failedTradesManager.getObservableList().contains(trade);
    }

    public boolean hasFailedScheduledTrade(String offerId) {
        return failedTradesManager.getTradesById(offerId).stream().anyMatch(Trade::isProtocolErrorHandlingScheduled);
    }

    public Optional<Trade> getOpenTradeByUid(String tradeUid) {
        synchronized (tradableList.getList()) {
            return tradableList.stream().filter(e -> e.getUid().equals(tradeUid)).findFirst();
        }
    }

    public List<Trade> getAllTrades() {
        synchronized (tradableList.getList()) {
            List<Trade> trades = new ArrayList<Trade>();
            synchronized (tradableList.getList()) {
                trades.addAll(tradableList.getList());
            }
            trades.addAll(closedTradableManager.getClosedTrades());
            trades.addAll(failedTradesManager.getObservableList());
            return trades;
        }
    }

    public List<Trade> getTradesReservingMainWallet() {
        synchronized (tradableList.getList()) {
            return tradableList.getList().stream()
                    .filter(trade -> trade.isReservingMainWallet())
                    .collect(Collectors.toList());
        }
    }

    public List<Trade> getOpenTrades() {
        synchronized (tradableList.getList()) {
            return ImmutableList.copyOf(getObservableList().stream()
                    .filter(e -> e instanceof Trade)
                    .map(e -> e)
                    .collect(Collectors.toList()));
        }
    }

    public List<Trade> getFailedTrades() {
        List<Trade> failedTrades = failedTradesManager.getObservableList();
        synchronized (failedTrades) {
            return ImmutableList.copyOf(failedTrades);
        }
    }

    public List<Trade> getClosedTrades() {
        return closedTradableManager.getClosedTrades();
    }

    public Optional<Trade> getClosedTrade(String tradeId) {
        return closedTradableManager.getTradeById(tradeId);
    }

    public Optional<Trade> getOpenOrClosedTrade(String tradeId) {
        Optional<Trade> tradeOptional = getOpenTrade(tradeId);
        if (tradeOptional.isPresent()) return tradeOptional;
        return closedTradableManager.getTradeById(tradeId);
    }

    public Optional<Trade> getFailedTrade(String tradeId) {
        return failedTradesManager.getTradeById(tradeId);
    }

    public void addAmbiguousPaymentRejectedListener(Consumer<String> listener) {
        ambiguousPaymentRejectedListeners.add(listener);
    }

    private void notifyAmbiguousPaymentRejected(String offerId) {
        ambiguousPaymentRejectedListeners.forEach(listener -> {
            try {
                listener.accept(offerId);
            } catch (RuntimeException e) {
                log.warn("Failed to notify ambiguous payment rejection listener for offer {}: {}", offerId, e.getMessage());
            }
        });
    }

    private void addTrade(Trade trade) {
        synchronized (tradableList.getList()) {
            if (tradableList.add(trade)) {
                requestPersistence();
            }
        }
    }

    void addMakerTrade(Trade trade) {
        // Different offers initialize on different threads; checking and adding must be atomic.
        synchronized (tradableList.getList()) {
            setTradePrice(trade, trade.getRawPrice().getValue());
            addTrade(trade);
        }
    }

    public void setTradePrice(Trade trade, long price) {
        if (!trade.isMaker()) {
            trade.setPrice(price);
            return;
        }
        synchronized (tradableList.getList()) {
            Volume volume = trade.getVolume(price);
            checkArgument(price > 0 && volume != null, "Cannot determine trade payment amount");
            Trade other = findAmbiguousPaymentTrade(trade.getOffer(), volume, trade);
            if (other != null) {
                log.warn("Rejecting ambiguous maker payment, tradeId={}, conflictingTradeId={}, paymentAmount={} {}",
                        trade.getId(), other.getId(), volume, volume.getCurrencyCode());
                throw new AmbiguousPaymentException("This offer is temporarily unavailable for the selected amount. Please choose a different amount or try again later.");
            }
            // Keep repricing atomic with admission, including the arbitrator's final price.
            trade.setPrice(price);
        }
    }

    public boolean hasAmbiguousPayment(Offer offer, Volume volume) {
        synchronized (tradableList.getList()) {
            return findAmbiguousPaymentTrade(offer, volume, null) != null;
        }
    }

    @Nullable
    private Trade findAmbiguousPaymentTrade(Offer offer, Volume volume, Trade excludedTrade) {
        List<Trade> trades = new ArrayList<>(tradableList.getList());
        trades.addAll(closedTradableManager.getClosedTrades());
        ObservableList<Trade> failedTrades = failedTradesManager.getObservableList();
        synchronized (failedTrades) {
            // Retain failed deposits while cleanup is pending, deposits are published, or a wallet remains.
            // Check wallet files without taking the wallet lock while holding the trade-list locks.
            failedTrades.stream()
                    .filter(Trade::isDepositRequested)
                    .filter(t -> t.isProtocolErrorHandlingScheduled() || t.isDepositsPublished() || t.walletExistsNoSync())
                    .forEach(trades::add);
        }
        for (Trade other : trades) {
            if (other == excludedTrade || !other.isMaker() || other.isPayoutPublished()) continue;
            if (other.getOffer().getDirection() != offer.getDirection()) continue;
            if (!other.getOffer().getCounterCurrencyCode().equals(offer.getCounterCurrencyCode())) continue;
            if (!other.getOffer().getMakerPaymentAccountId().equals(offer.getMakerPaymentAccountId())) continue;
            Volume otherVolume = other.getVolume();
            if (otherVolume == null || otherVolume.getValue() == volume.getValue()) return other;
        }
        return null;
    }

    // TODO Remove once tradableList is refactored to a final field
    //  (part of the persistence refactor PR)
    private void onTradesChanged() {
        synchronized (numPendingTrades) {
            numPendingTrades.set(getObservableList().size());
        }
    }
}
