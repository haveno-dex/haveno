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

package haveno.core.trade.protocol;

import haveno.common.ThreadUtils;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.common.config.Config;
import haveno.common.crypto.PubKeyRing;
import haveno.common.handlers.ErrorMessageHandler;
import haveno.common.handlers.ResultHandler;
import haveno.common.proto.network.NetworkEnvelope;
import haveno.common.taskrunner.Task;
import haveno.core.offer.Offer;
import haveno.core.support.messages.ChatMessage;
import haveno.core.trade.ArbitratorTrade;
import haveno.core.trade.BuyerTrade;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.SellerTrade;
import haveno.core.trade.Trade;
import haveno.core.trade.TradeManager;
import haveno.core.trade.TradeManager.MailboxMessageComparator;
import haveno.core.trade.handlers.TradeResultHandler;
import haveno.core.trade.messages.CancelTradeMessage;
import haveno.core.trade.messages.DepositRequest;
import haveno.core.trade.messages.DepositResponse;
import haveno.core.trade.messages.DepositsConfirmedMessage;
import haveno.core.trade.messages.InitMultisigRequest;
import haveno.core.trade.messages.InitTradeRequest;
import haveno.core.trade.messages.PaymentReceivedMessage;
import haveno.core.trade.messages.PaymentSentMessage;
import haveno.core.trade.messages.SignContractRequest;
import haveno.core.trade.messages.SignContractResponse;
import haveno.core.trade.messages.TradeMessage;
import haveno.core.trade.protocol.FluentProtocol.Condition;
import haveno.core.trade.protocol.FluentProtocol.Event;
import haveno.core.trade.protocol.TradePeer.CancelState;
import haveno.core.trade.protocol.tasks.ApplyFilter;
import haveno.core.trade.protocol.tasks.MakerRecreateReserveTx;
import haveno.core.trade.protocol.tasks.MakerSendInitTradeRequestToArbitrator;
import haveno.core.trade.protocol.tasks.MaybeSendSignContractRequest;
import haveno.core.trade.protocol.tasks.ProcessDepositResponse;
import haveno.core.trade.protocol.tasks.ProcessDepositsConfirmedMessage;
import haveno.core.trade.protocol.tasks.ProcessInitMultisigRequest;
import haveno.core.trade.protocol.tasks.ProcessPaymentReceivedMessage;
import haveno.core.trade.protocol.tasks.ProcessPaymentSentMessage;
import haveno.core.trade.protocol.tasks.ProcessSignContractRequest;
import haveno.core.trade.protocol.tasks.SendDepositRequest;
import haveno.core.trade.protocol.tasks.SendMailboxMessageTask;
import haveno.core.trade.protocol.tasks.MaybeResendDisputeClosedMessageWithPayout;
import haveno.core.trade.protocol.tasks.TradeTask;
import haveno.core.trade.protocol.tasks.VerifyPeersAccountAgeWitness;
import haveno.core.util.Validator;
import haveno.network.p2p.AckMessage;
import haveno.network.p2p.AckMessageSourceType;
import haveno.network.p2p.DecryptedDirectMessageListener;
import haveno.network.p2p.DecryptedMessageWithPubKey;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.SendMailboxMessageListener;
import haveno.network.p2p.mailbox.MailboxMessage;
import haveno.network.p2p.mailbox.MailboxMessageService;
import haveno.network.p2p.messaging.DecryptedMailboxListener;
import haveno.network.p2p.network.CloseConnectionReason;
import haveno.network.p2p.network.NetworkNode;
import lombok.extern.slf4j.Slf4j;
import org.fxmisc.easybind.EasyBind;

import javax.annotation.Nullable;
import java.util.Collection;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

@Slf4j
public abstract class TradeProtocol implements DecryptedDirectMessageListener, DecryptedMailboxListener {

    public static final int TRADE_STEP_TIMEOUT_SECONDS = Config.baseCurrencyNetwork().isLocal() ? 90 : 180;
    private static final String TIMEOUT_REACHED = "Timeout reached.";
    public static final int MAX_ATTEMPTS = 5; // max attempts to create txs and other protocol functions
    public static final int MAX_CANCEL_RESEND_ATTEMPTS = 20; // max attempts to send a cancel message again without an ack, as for other trade messages
    public static final int REQUEST_CONNECTION_SWITCH_EVERY_NUM_ATTEMPTS = 2; // request connection switch on even attempts
    public static final long REPROCESS_DELAY_MS = 5000;
    public static final String LOG_HIGHLIGHT = ""; // TODO: how to highlight some logs with cyan? ("\u001B[36m")? coloring works in the terminal but prints character literals to .log files
    public static final String SEND_INIT_TRADE_REQUEST_FAILED = "Sending InitTradeRequest failed";

    protected final ProcessModel processModel;
    protected final Trade trade;
    protected CountDownLatch tradeLatch; // to synchronize on trade
    private Timer timeoutTimer;
    private Object timeoutTimerLock = new Object();
    protected TradeResultHandler tradeResultHandler;
    protected ErrorMessageHandler errorMessageHandler;

    private boolean depositsConfirmedTasksCalled;
    private int reprocessPaymentSentMessageCount;
    private int reprocessPaymentReceivedMessageCount;
    private boolean makerInitTradeRequestHasBeenNacked = false;
    private PaymentReceivedMessage lastAckedPaymentReceivedMessage = null;
    private int numPaymentReceivedNacks = 0;
    protected final ReentrantLock cancelLock = new ReentrantLock(); // the buyer cannot mark the payment sent while completing a cancel
    private int numCancelPayoutTxsResent = 0;
    private Timer cancelResendTimer;
    private int numCancelMessageResends = 0;
    private boolean lastCancelSendArrived;
    private boolean cancelSavePending; // the peer's applied or declined cancel message is not saved yet
    private boolean ineligibleCancelDeclined;

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Constructor
    ///////////////////////////////////////////////////////////////////////////////////////////

    public TradeProtocol(Trade trade) {
        this.trade = trade;
        this.processModel = trade.getProcessModel();
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Message dispatching
    ///////////////////////////////////////////////////////////////////////////////////////////

    protected void onTradeMessage(TradeMessage message, NodeAddress peerNodeAddress) {
        log.info("Received {} as TradeMessage from {} with tradeId {} and uid {}", message.getClass().getSimpleName(), peerNodeAddress, message.getOfferId(), message.getUid());
        handle(message, peerNodeAddress);
    }

    protected void onMailboxMessage(TradeMessage message, NodeAddress peerNodeAddress) {
        log.info("Received {} as MailboxMessage from {} with tradeId {} and uid {}", message.getClass().getSimpleName(), peerNodeAddress, message.getOfferId(), message.getUid());
        handle(message, peerNodeAddress);
    }

    private void handle(TradeMessage message, NodeAddress peerNodeAddress) {
        if (message instanceof InitMultisigRequest) {
            handleInitMultisigRequest((InitMultisigRequest) message, peerNodeAddress);
        } else if (message instanceof SignContractRequest) {
            handleSignContractRequest((SignContractRequest) message, peerNodeAddress);
        } else if (message instanceof SignContractResponse) {
            handleSignContractResponse((SignContractResponse) message, peerNodeAddress);
        } else if (message instanceof DepositResponse) {
            handleDepositResponse((DepositResponse) message, peerNodeAddress);
        } else if (message instanceof DepositsConfirmedMessage) {
            handle((DepositsConfirmedMessage) message, peerNodeAddress);
        } else if (message instanceof PaymentSentMessage) {
            handle((PaymentSentMessage) message, peerNodeAddress);
        } else if (message instanceof PaymentReceivedMessage) {
            handle((PaymentReceivedMessage) message, peerNodeAddress);
        } else if (message instanceof CancelTradeMessage) {
            handle((CancelTradeMessage) message, peerNodeAddress);
        }
    }

    @Override
    public void onDirectMessage(DecryptedMessageWithPubKey decryptedMessageWithPubKey, NodeAddress sender) {
        NetworkEnvelope networkEnvelope = decryptedMessageWithPubKey.getNetworkEnvelope();
        if (!isMyMessage(networkEnvelope)) {
            return;
        }

        if (!isPubKeyValid(decryptedMessageWithPubKey)) {
            return;
        }

        TradePeer verifiedPeer = trade.getVerifiedTradePeer(decryptedMessageWithPubKey);
        if (networkEnvelope instanceof TradeMessage) {

            // InitTradeRequest bootstraps the trade's pub key rings and is only processed in TradeManager
            if (networkEnvelope instanceof InitTradeRequest) {
                return;
            }

            // every other trade message requires an authenticated sender (matched by signature pub key)
            if (verifiedPeer == null) {
                log.warn("Ignoring {} for {} {} from {} because the sender could not be verified against the trade's pub key rings", networkEnvelope.getClass().getSimpleName(), trade.getClass().getSimpleName(), trade.getId(), sender);
                return;
            }

            // a deposit response must come from the arbitrator
            if (networkEnvelope instanceof DepositResponse && verifiedPeer != trade.getArbitrator()) {
                log.warn("Ignoring DepositResponse for {} {} because it was not sent by the arbitrator", trade.getClass().getSimpleName(), trade.getId());
                return;
            }

            // update verified peer node address if changed
            if (sender != null && !sender.equals(verifiedPeer.getNodeAddress())) {
                log.info("Updating verified peer node address from {} to {} based on direct message of type {}", verifiedPeer.getNodeAddress(), sender, networkEnvelope.getClass().getSimpleName());
                try {
                    trade.updateNodeAddress(verifiedPeer, sender);
                } catch (Throwable t) {
                    log.warn("Failed to update verified peer node address for {} {} with sender {} based on direct message of type {}. Error: {}", trade.getClass().getSimpleName(), trade.getId(), sender, networkEnvelope.getClass().getSimpleName(), t.getMessage(), t);
                    return;
                }
            }

            onTradeMessage((TradeMessage) networkEnvelope, sender);

            // notify trade listeners
            // TODO (woodser): better way to register message notifications for trade?
            if (((TradeMessage) networkEnvelope).getOfferId().equals(processModel.getOfferId())) {
              trade.onVerifiedTradeMessage((TradeMessage) networkEnvelope, sender);
            }
        } else if (networkEnvelope instanceof AckMessage) {
            onAckMessage((AckMessage) networkEnvelope, verifiedPeer, sender);
        }
    }

    @Override
    public void onMailboxMessageAdded(DecryptedMessageWithPubKey decryptedMessageWithPubKey, NodeAddress peer) {
        handleMailboxCollection(Collections.singletonList(decryptedMessageWithPubKey));
    }

    private void handleMailboxCollection(Collection<DecryptedMessageWithPubKey> collection) {
        collection.stream()
                .filter(this::isPubKeyValid)
                .filter(msg -> isMyMessage(msg.getNetworkEnvelope()))
                .filter(msg -> msg.getNetworkEnvelope() instanceof MailboxMessage)
                .sorted((a, b) -> new MailboxMessageComparator().compare(
                        (MailboxMessage) a.getNetworkEnvelope(), 
                        (MailboxMessage) b.getNetworkEnvelope()))
                .forEach(msg -> {
                    MailboxMessage mailboxMessage = (MailboxMessage) msg.getNetworkEnvelope();
                    handleMailboxMessage(mailboxMessage, trade.getVerifiedTradePeer(msg));
                });
    }

    private void handleMailboxMessage(MailboxMessage mailboxMessage, TradePeer verifiedPeer) {
        if (mailboxMessage instanceof TradeMessage) {

            // require an authenticated sender for every trade message
            if (verifiedPeer == null) {
                log.warn("Ignoring {} for {} {} from {} because the sender could not be verified against the trade's pub key rings", mailboxMessage.getClass().getSimpleName(), trade.getClass().getSimpleName(), trade.getId(), mailboxMessage.getSenderNodeAddress());
                return;
            }

            // update verified peer node address if changed
            if (mailboxMessage.getSenderNodeAddress() != null && !mailboxMessage.getSenderNodeAddress().equals(verifiedPeer.getNodeAddress())) {
                log.info("Updating verified peer node address from {} to {} based on mailbox message of type {}", verifiedPeer.getNodeAddress(), mailboxMessage.getSenderNodeAddress(), mailboxMessage.getClass().getSimpleName());
                try {
                    trade.updateNodeAddress(verifiedPeer, mailboxMessage.getSenderNodeAddress());
                } catch (Throwable t) {
                    log.warn("Failed to update verified peer node address for {} {} with sender {} based on mailbox message of type {}. Error: {}", trade.getClass().getSimpleName(), trade.getId(), mailboxMessage.getSenderNodeAddress(), mailboxMessage.getClass().getSimpleName(), t.getMessage(), t);
                    return;
                }
            }

            TradeMessage tradeMessage = (TradeMessage) mailboxMessage;
            // We only remove here if we have already completed the trade.
            // Otherwise removal is done after successfully applied the task runner.
            if (trade.isCompleted()) {
                processModel.getP2PService().getMailboxMessageService().removeMailboxMsg(mailboxMessage);
                log.info("Remove {} from the P2P network as trade is already completed.",
                        tradeMessage.getClass().getSimpleName());
                return;
            }
            onMailboxMessage(tradeMessage, mailboxMessage.getSenderNodeAddress());
        } else if (mailboxMessage instanceof AckMessage) {
            AckMessage ackMessage = (AckMessage) mailboxMessage;
            onAckMessage(ackMessage, verifiedPeer, mailboxMessage.getSenderNodeAddress());
            processModel.getP2PService().getMailboxMessageService().removeMailboxMsg(ackMessage);
            log.info("Remove {} from the P2P network.", ackMessage.getClass().getSimpleName());
        }
    }

    public void removeMailboxMessageAfterProcessing(TradeMessage tradeMessage) {
        if (tradeMessage instanceof MailboxMessage) {
            processModel.getP2PService().getMailboxMessageService().removeMailboxMsg((MailboxMessage) tradeMessage);
            log.info("Remove {} from the P2P network.", tradeMessage.getClass().getSimpleName());
        }
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // API
    ///////////////////////////////////////////////////////////////////////////////////////////

    public abstract Class<? extends TradeTask>[] getDepositsConfirmedTasks();

    public void initialize(ProcessModelServiceProvider serviceProvider, TradeManager tradeManager) {
        processModel.applyTransient(serviceProvider, tradeManager, trade.getOffer());
        onInitialized();
    }

    protected void onInitialized() {

        // listen for direct messages unless finished (assumes this is called before mailbox message service is intialized)
        MailboxMessageService mailboxMessageService = processModel.getP2PService().getMailboxMessageService();
        if (!trade.isFinished()) {
            processModel.getP2PService().addDecryptedDirectMessageListener(this);
            mailboxMessageService.addDecryptedMailboxListener(this);
        }
        
        // initialize trade
        synchronized (trade.getLock()) {
            trade.initialize(processModel.getProvider());

            // initialize trade after mailbox messages processed
            UserThread.execute(() -> { // subscribe on user thread to avoid concurrent modification
                EasyBind.subscribe(mailboxMessageService.getIsInitializedProperty(), changed -> {
                    if (Boolean.TRUE.equals(changed)) {
                        onInitializeAfterMailboxMessages();
                    }
                });
            });
        }

        // send deposits confirmed message if applicable
        EasyBind.subscribe(trade.stateProperty(), state -> maybeSendDepositsConfirmedMessages());
    }

    protected void onInitializeAfterMailboxMessages() {

        // run on initialization thread to preserve ordering processing messages
        if (ignoreMailboxMessages()) return;
        ThreadUtils.execute(() -> {
            if (ignoreMailboxMessages()) return;

            // reprocess messages if applicable
            maybeReprocessPaymentSentMessage(false);
            maybeReprocessPaymentReceivedMessage(false);
            maybeReprocessDisputeClosedMessage(false);
            resendCancelTradeMessage(trade.getSelf().getCancelTradeMessage(), SendMailboxMessageTask.INITIAL_RESEND_DELAY_MINS);

            // initialize trade after startup mailbox messages processed
            trade.initializeAfterMailboxMessages();
        }, getInitId());
    }

    private boolean ignoreMailboxMessages() {
        return !trade.isDepositRequested() || trade.isPayoutFinalized() || trade.isCompleted() || trade.isShutDownStarted();
    }

    public String getInitId() {
        return trade.getId() + "_INIT";
    }

    public void maybeSendDepositsConfirmedMessages() {
        if (!trade.isInitialized() || trade.isShutDownStarted()) return; // skip if shutting down
        ThreadUtils.execute(() -> {
            if (!trade.isInitialized() || trade.isShutDownStarted()) return;
            if (!trade.isDepositsConfirmed() || trade.isDepositsConfirmedAcked() || trade.isPayoutPublished() || depositsConfirmedTasksCalled) return;
            depositsConfirmedTasksCalled = true;
            synchronized (trade.getLock()) {
                if (!trade.isInitialized() || trade.isShutDownStarted()) return;
                latchTrade();
                expect(new Condition(trade))
                        .setup(tasks(getDepositsConfirmedTasks())
                        .using(new TradeTaskRunner(trade,
                                () -> {
                                    handleTaskRunnerSuccess(null, null, "maybeSendDepositsConfirmedMessages");
                                },
                                (errorMessage) -> {
                                    handleTaskRunnerFault(null, null, "maybeSendDepositsConfirmedMessages", errorMessage, null);
                                })))
                        .executeTasks(true);
                awaitTradeLatch();
            }
        }, trade.getId());
    }

    public void maybeReprocessPaymentSentMessage(boolean reprocessOnError) {
        if (trade.isShutDownStarted()) return;
        ThreadUtils.execute(() -> {
            if (trade.isShutDownStarted()) return;
            synchronized (trade.getLock()) {

                // skip if no need to reprocess
                if (trade.isShutDownStarted() || trade.isBuyer() || trade.getBuyer().getPaymentSentMessage() == null || trade.getState().ordinal() >= Trade.State.BUYER_SENT_PAYMENT_SENT_MSG.ordinal()) {
                    return;
                }

                log.warn("Reprocessing PaymentSentMessage for {} {}", trade.getClass().getSimpleName(), trade.getId());
                handle(trade.getBuyer().getPaymentSentMessage(), trade.getBuyer().getPaymentSentMessage().getSenderNodeAddress(), reprocessOnError);
            }
        }, trade.getId());
    }

    public void maybeReprocessPaymentReceivedMessage(boolean reprocessOnError) {
        if (trade.isShutDownStarted()) return;
        ThreadUtils.execute(() -> {
            if (trade.isShutDownStarted()) return;
            synchronized (trade.getLock()) {

                // skip if no need to reprocess
                if (trade.isShutDownStarted() || trade.isSeller() || trade.getSeller().getPaymentReceivedMessage() == null || (trade.getState().ordinal() >= Trade.State.SELLER_SENT_PAYMENT_RECEIVED_MSG.ordinal() && trade.isPayoutPublished())) {
                    return;
                }

                log.warn("Reprocessing PaymentReceivedMessage for {} {}", trade.getClass().getSimpleName(), trade.getId());
                handle(trade.getSeller().getPaymentReceivedMessage(), trade.getSeller().getPaymentReceivedMessage().getSenderNodeAddress(), reprocessOnError);
            }
        }, trade.getId());
    }

    public void maybeReprocessDisputeClosedMessage(boolean reprocessOnError) {
        if (trade.isShutDownStarted()) return;
        ThreadUtils.execute(() -> {
            synchronized (trade.getLock()) {

                // skip if no need to reprocess
                if (trade.isShutDownStarted() || trade.isArbitrator() || trade.getArbitrator().getDisputeClosedMessage() == null || trade.getArbitrator().getDisputeClosedMessage().getUnsignedPayoutTxHex() == null || trade.getDisputeState().ordinal() >= Trade.DisputeState.DISPUTE_CLOSED.ordinal()) {
                    return;
                }

                log.warn("Reprocessing dispute closed message for {} {}", trade.getClass().getSimpleName(), trade.getId());
                HavenoUtils.arbitrationManager.handle(trade.getArbitrator().getDisputeClosedMessage(), reprocessOnError);
            }
        }, trade.getId());
    }

    protected void handleInitMultisigRequest(InitMultisigRequest request, NodeAddress sender) {
        log.info(LOG_HIGHLIGHT + "handleInitMultisigRequest() for " + trade.getClass().getSimpleName() + " " + trade.getShortId() + " from " + sender);
        trade.addInitProgressStep();
        ThreadUtils.execute(() -> {
            synchronized (trade.getLock()) {

                // check trade
                if (trade.hasFailed()) {
                    log.warn("{} {} ignoring {} from {} because trade failed with previous error: {}", trade.getClass().getSimpleName(), trade.getId(), request.getClass().getSimpleName(), sender, trade.getErrorMessage());
                    return;
                }
                Validator.checkTradeId(processModel.getOfferId(), request);

                // process message
                latchTrade();
                processModel.setTradeMessage(request);
                expect(anyPhase(Trade.Phase.INIT)
                        .with(request)
                        .from(sender))
                        .setup(tasks(
                                ProcessInitMultisigRequest.class,
                                MaybeSendSignContractRequest.class)
                        .using(new TradeTaskRunner(trade,
                            () -> {
                                startTimeout();
                                handleTaskRunnerSuccess(sender, request);
                            },
                            errorMessage -> {
                                handleTaskRunnerFault(sender, request, errorMessage);
                            }))
                        .withTimeout(TRADE_STEP_TIMEOUT_SECONDS))
                        .executeTasks(true);
                awaitTradeLatch();
            }
        }, trade.getId());
    }

    protected void handleSignContractRequest(SignContractRequest message, NodeAddress sender) {
        log.info(LOG_HIGHLIGHT + "handleSignContractRequest() for " + trade.getClass().getSimpleName() + " " + trade.getShortId() + " from " + sender);
        ThreadUtils.execute(() -> {
            synchronized (trade.getLock()) {

                // check trade
                if (trade.hasFailed()) {
                    log.warn("{} {} ignoring {} from {} because trade failed with previous error: {}", trade.getClass().getSimpleName(), trade.getId(), message.getClass().getSimpleName(), sender, trade.getErrorMessage());
                    return;
                }
                Validator.checkTradeId(processModel.getOfferId(), message);

                // process message
                if (trade.getState() == Trade.State.MULTISIG_COMPLETED || trade.getState() == Trade.State.CONTRACT_SIGNATURE_REQUESTED) {
                    latchTrade();
                    Validator.checkTradeId(processModel.getOfferId(), message);
                    processModel.setTradeMessage(message);
                    expect(anyState(Trade.State.MULTISIG_COMPLETED, Trade.State.CONTRACT_SIGNATURE_REQUESTED)
                            .with(message)
                            .from(sender))
                            .setup(tasks(
                                    // TODO (woodser): validate request
                                    ProcessSignContractRequest.class)
                            .using(new TradeTaskRunner(trade,
                                    () -> {
                                        handleTaskRunnerSuccess(sender, message);
                                    },
                                    errorMessage -> {
                                        handleTaskRunnerFault(sender, message, errorMessage);
                                    })))
                            .executeTasks(true);
                    awaitTradeLatch();
                } else {
                    
                    // process sign contract request after multisig created
                    EasyBind.subscribe(trade.stateProperty(), state -> {
                        if (state == Trade.State.MULTISIG_COMPLETED) ThreadUtils.execute(() -> handleSignContractRequest(message, sender), trade.getId()); // process notification without trade lock
                    });
                }
            }
        }, trade.getId());
    }

    protected void handleSignContractResponse(SignContractResponse message, NodeAddress sender) {
        log.info(LOG_HIGHLIGHT + "handleSignContractResponse() for " + trade.getClass().getSimpleName() + " " + trade.getShortId() + " from " + sender);
        trade.addInitProgressStep();
        ThreadUtils.execute(() -> {
            synchronized (trade.getLock()) {

                // check trade
                if (trade.hasFailed()) {
                    log.warn("{} {} ignoring {} from {} because trade failed with previous error: {}", trade.getClass().getSimpleName(), trade.getId(), message.getClass().getSimpleName(), sender, trade.getErrorMessage());
                    return;
                }
                Validator.checkTradeId(processModel.getOfferId(), message);

                // process message
                if (trade.getState() == Trade.State.CONTRACT_SIGNED) {
                    latchTrade();
                    Validator.checkTradeId(processModel.getOfferId(), message);
                    processModel.setTradeMessage(message);
                    expect(state(Trade.State.CONTRACT_SIGNED)
                            .with(message)
                            .from(sender))
                            .setup(tasks(
                                    SendDepositRequest.class)
                            .using(new TradeTaskRunner(trade,
                                    () -> {
                                        startTimeout();
                                        handleTaskRunnerSuccess(sender, message);
                                    },
                                    errorMessage -> {
                                        handleTaskRunnerFault(sender, message, errorMessage);
                                    }))
                            .withTimeout(TRADE_STEP_TIMEOUT_SECONDS)) // extend timeout
                            .executeTasks(true);
                    awaitTradeLatch();
                } else {
                    
                    // process sign contract response after contract signed
                    EasyBind.subscribe(trade.stateProperty(), state -> {
                        if (state == Trade.State.CONTRACT_SIGNED) ThreadUtils.execute(() -> handleSignContractResponse(message, sender), trade.getId()); // process notification without trade lock
                    });
                }
            }
        }, trade.getId());
    }

    protected void handleDepositResponse(DepositResponse response, NodeAddress sender) {
        log.info(LOG_HIGHLIGHT + "handleDepositResponse() for " + trade.getClass().getSimpleName() + " " + trade.getShortId() + " from " + sender);
        trade.addInitProgressStep();
        ThreadUtils.execute(() -> {
            synchronized (trade.getLock()) {
                Validator.checkTradeId(processModel.getOfferId(), response);
                latchTrade();
                processModel.setTradeMessage(response);
                expect(anyPhase(Trade.Phase.INIT, Trade.Phase.DEPOSIT_REQUESTED, Trade.Phase.DEPOSITS_PUBLISHED, Trade.Phase.DEPOSITS_CONFIRMED)
                        .with(response)
                        .from(sender))
                        .setup(tasks(
                                ProcessDepositResponse.class)
                        .using(new TradeTaskRunner(trade,
                            () -> {
                                stopTimeout();
                                
                                // tasks may complete successfully but process an error
                                if (trade.getInitError() == null) {
                                    this.errorMessageHandler = null; // TODO: set this when trade state is >= DEPOSIT_PUBLISHED
                                    handleTaskRunnerSuccess(sender, response);
                                    if (tradeResultHandler != null) tradeResultHandler.handleResult(trade); // trade is initialized
                                } else {
                                    handleTaskRunnerSuccess(sender, response);
                                    if (errorMessageHandler != null) errorMessageHandler.handleErrorMessage(trade.getInitError().getMessage());
                                }

                                this.tradeResultHandler = null;
                                this.errorMessageHandler = null;
                            },
                            errorMessage -> {
                                handleTaskRunnerFault(sender, response, errorMessage);
                            }))
                        .withTimeout(TRADE_STEP_TIMEOUT_SECONDS))
                        .executeTasks(true);
                awaitTradeLatch();
            }
        }, trade.getId());
    }

    protected void handle(DepositsConfirmedMessage message, NodeAddress sender) {
        log.info(LOG_HIGHLIGHT + "handle(DepositsConfirmedMessage) for " + trade.getClass().getSimpleName() + " " + trade.getShortId() + " from " + sender);
        if (!trade.isInitialized() || trade.isShutDown()) return;
        ThreadUtils.execute(() -> {
            synchronized (trade.getLock()) {
                if (!trade.isInitialized() || trade.isShutDown()) return;
                latchTrade();
                this.errorMessageHandler = null;
                expect(new Condition(trade)
                        .with(message)
                        .from(sender))
                        .setup(tasks(
                            ProcessDepositsConfirmedMessage.class,
                            VerifyPeersAccountAgeWitness.class,
                            MaybeResendDisputeClosedMessageWithPayout.class)
                        .using(new TradeTaskRunner(trade,
                                () -> {
                                    handleTaskRunnerSuccess(sender, message);
                                },
                                errorMessage -> {
                                    handleTaskRunnerFault(sender, message, errorMessage);
                                })))
                        .executeTasks();
                awaitTradeLatch();
            }
        }, trade.getId());
    }

    // received by seller and arbitrator
    protected void handle(PaymentSentMessage message, NodeAddress peer) {
        handle(message, peer, true);
    }

    // received by seller and arbitrator
    protected void handle(PaymentSentMessage message, NodeAddress peer, boolean reprocessOnError) {
        log.info(LOG_HIGHLIGHT + "handle(PaymentSentMessage) for " + trade.getClass().getSimpleName() + " " + trade.getShortId() + " from " + peer);

        // ignore if not seller or arbitrator
        if (!(trade instanceof SellerTrade || trade instanceof ArbitratorTrade)) {
            log.warn("Ignoring PaymentSentMessage since not seller or arbitrator");
            return;
        }

        // log warning if trade not open
        if (!processModel.getTradeManager().hasOpenTrade(trade)) {
            log.warn("We received a PaymentSentMessage for {} {} but it is not an open trade. This can happen if the trade is pending processing as a failed trade.", trade.getClass().getSimpleName(), trade.getId());
        }

        // validate signature
        try {
            HavenoUtils.verifyPaymentSentMessage(trade, message);
        } catch (Throwable t) {
            log.warn("Ignoring PaymentSentMessage with invalid signature for {} {}, error={}", trade.getClass().getSimpleName(), trade.getId(), t.getMessage());
            return;
        }

        // set message for reprocessing
        trade.getBuyer().setPaymentSentMessage(message);

        // persist trade and return when processing on trade thread
        ThreadUtils.execute(() -> {

            // get latest message
            HavenoUtils.waitFor(100);
            if (message != trade.getBuyer().getPaymentSentMessage()) {
                log.info("Ignoring PaymentSentMessage because a newer message was received for {} {}", trade.getClass().getSimpleName(), trade.getId());
                return;
            }

            // persist before processing on trade thread
            CountDownLatch initLatch = new CountDownLatch(1);
            trade.persistNow(() -> {

                // process message on trade thread
                if (!trade.isInitialized() || trade.isShutDownStarted()) {
                    initLatch.countDown();
                    return;
                }
                ThreadUtils.execute(() -> {
                    initLatch.countDown();

                    // We are more tolerant with expected phase and allow also DEPOSITS_PUBLISHED as it can be the case
                    // that the wallet is still syncing and so the DEPOSITS_CONFIRMED state to yet triggered when we received
                    // a mailbox message with PaymentSentMessage.
                    // TODO A better fix would be to add a listener for the wallet sync state and process
                    // the mailbox msg once wallet is ready and trade state set.
                    synchronized (trade.getLock()) {
                        if (!trade.isInitialized() || trade.isShutDownStarted()) return;
                        if (trade.isPaymentSentMessageProcessed()) {
                            log.warn("Received another PaymentSentMessage which was already processed for {} {}, ACKing", trade.getClass().getSimpleName(), trade.getId());
                            handleTaskRunnerSuccess(trade.getBuyer().getNodeAddress(), message);
                            return;
                        }
                        if (trade.getPayoutTx() != null) {
                            log.warn("We received a PaymentSentMessage but we have already created the payout tx " +
                                                    "so we ignore the message. This can happen if the ACK message to the peer did not " +
                                                    "arrive and the peer repeats sending us the message. We send another ACK msg.");
                            sendAckMessage(trade.getBuyer().getNodeAddress(), message, true, null);
                            removeMailboxMessageAfterProcessing(message);
                            return;
                        }
                        latchTrade();
                        expect(anyPhase()
                                .with(message)
                                .from(peer))
                                .setup(tasks(
                                        ApplyFilter.class,
                                        ProcessPaymentSentMessage.class,
                                        VerifyPeersAccountAgeWitness.class)
                                .using(new TradeTaskRunner(trade,
                                        () -> {
                                            handleTaskRunnerSuccess(peer, message);
                                        },
                                        (errorMessage) -> {
                                            log.warn("Error processing payment sent message: " + errorMessage);
                                            trade.requestPersistence();
                                            if (trade.isShutDownStarted()) {
                                                log.warn("Skipping error handling for PaymentSentMessage for {} {} because trade is shutting down", trade.getClass().getSimpleName(), trade.getId());
                                                unlatchTrade();
                                                return;
                                            }

                                            // record the error on the trade if the state already advanced, since the message is not reprocessed
                                            if (trade.isPaymentSentMessageProcessed()) {
                                                trade.setErrorMessage(errorMessage);
                                                trade.requestPersistence();
                                            }

                                            // schedule to reprocess message unless deleted
                                            if (trade.getBuyer().getPaymentSentMessage() != null) {
                                                UserThread.runAfter(() -> {
                                                    reprocessPaymentSentMessageCount++;
                                                    maybeReprocessPaymentSentMessage(reprocessOnError);
                                                }, trade.getReprocessDelayInSeconds(reprocessPaymentSentMessageCount));
                                                unlatchTrade();
                                            } else {
                                                handleTaskRunnerFault(peer, message, errorMessage); // otherwise send nack
                                            }
                                        })))
                                .executeTasks(true);
                        awaitTradeLatch();
                    }
                }, trade.getId());
            });
            HavenoUtils.awaitLatch(initLatch);
        }, getInitId());
    }

    // received by buyer and arbitrator
    protected void handle(PaymentReceivedMessage message, NodeAddress peer) {
        handle(message, peer, true);
    }

    private void handle(PaymentReceivedMessage message, NodeAddress peer, boolean reprocessOnError) {
        log.info(LOG_HIGHLIGHT + "handle(PaymentReceivedMessage) for " + trade.getClass().getSimpleName() + " " + trade.getShortId() + " from " + peer);

        // ignore if not buyer or arbitrator
        if (!(trade instanceof BuyerTrade || trade instanceof ArbitratorTrade)) {
            log.warn("Ignoring PaymentReceivedMessage since not buyer or arbitrator");
            return;
        }

        // validate signature
        try {
            HavenoUtils.verifyPaymentReceivedMessage(trade, message);
        } catch (Throwable t) {
            log.warn("Ignoring PaymentReceivedMessage with invalid signature for {} {}, error={}", trade.getClass().getSimpleName(), trade.getId(), t.getMessage());
            return;
        }

        // save message for reprocessing
        trade.getSeller().setPaymentReceivedMessage(message);

        // process on initialization thread after delay to get latest message
        ThreadUtils.execute(() -> {

            // get latest message
            HavenoUtils.waitFor(100);
            if (message != trade.getSeller().getPaymentReceivedMessage()) {
                log.info("Ignoring PaymentReceivedMessage because a newer message was received for {} {}", trade.getClass().getSimpleName(), trade.getId());
                return;
            }

            // persist trade and return when processing on trade thread
            CountDownLatch initLatch = new CountDownLatch(1);
            trade.persistNow(() -> {

                // process message on trade thread
                if (!trade.isInitialized() || trade.isShutDownStarted()) {
                    initLatch.countDown();
                    return;
                }
                ThreadUtils.execute(() -> {
                    initLatch.countDown();
                    synchronized (trade.getLock()) {
                        if (!trade.isInitialized() || trade.isShutDownStarted()) {
                            log.warn("Skipping processing PaymentReceivedMessage because the trade is not initialized or it's shutting down for {} {}", trade.getClass().getSimpleName(), trade.getId());
                            return;
                        }
                        if (trade.isPaymentReceivedMessageProcessed() && trade.isPayoutPublished()) {
                            log.warn("Received another PaymentReceivedMessage after processed and payout is published for {} {}, ACKing", trade.getClass().getSimpleName(), trade.getId());
                            handleTaskRunnerSuccess(trade.getSeller().getNodeAddress(), message);
                            return;
                        }
                        if (lastAckedPaymentReceivedMessage != null && lastAckedPaymentReceivedMessage.equals(trade.getSeller().getPaymentReceivedMessage())) {
                            log.warn("Ignoring PaymentReceivedMessage which was already processed and responded to for {} {}", trade.getClass().getSimpleName(), trade.getId());
                            return;
                        }
                        latchTrade();
                        Validator.checkTradeId(processModel.getOfferId(), message);
                        processModel.setTradeMessage(message);

                        // check minimum trade phase
                        if (trade.isBuyer() && trade.getPhase().ordinal() < Trade.Phase.PAYMENT_SENT.ordinal()) {
                            log.warn("Received PaymentReceivedMessage before payment sent for {} {}, ignoring", trade.getClass().getSimpleName(), trade.getId());
                            return;
                        }
                        if (trade.isArbitrator() && trade.getPhase().ordinal() < Trade.Phase.DEPOSITS_CONFIRMED.ordinal()) {
                            log.warn("Received PaymentReceivedMessage before deposits confirmed for {} {}, ignoring", trade.getClass().getSimpleName(), trade.getId());
                            return;
                        }
                        if (trade.isSeller() && trade.getPhase().ordinal() < Trade.Phase.DEPOSITS_UNLOCKED.ordinal()) {
                            log.warn("Received PaymentReceivedMessage before deposits unlocked for {} {}, ignoring", trade.getClass().getSimpleName(), trade.getId());
                            return;
                        }

                        expect(anyPhase()
                            .with(message)
                            .from(peer))
                            .setup(tasks(
                                ProcessPaymentReceivedMessage.class)
                                .using(new TradeTaskRunner(trade,
                                    () -> {
                                        lastAckedPaymentReceivedMessage = message;
                                        handleTaskRunnerSuccess(peer, message);
                                    },
                                    errorMessage -> {
                                        log.warn("Error processing payment received message: " + errorMessage);
                                        trade.requestPersistence();
                                        if (trade.isShutDownStarted()) {
                                            log.warn("Skipping error handling for PaymentReceivedMessage for {} {} because trade is shutting down", trade.getClass().getSimpleName(), trade.getId());
                                            unlatchTrade();
                                            return;
                                        }

                                        // schedule to reprocess message or nack
                                        if (trade.getSeller().getPaymentReceivedMessage() != null) {
                                            if (reprocessOnError) {
                                                UserThread.runAfter(() -> {
                                                    reprocessPaymentReceivedMessageCount++;
                                                    maybeReprocessPaymentReceivedMessage(reprocessOnError);
                                                }, trade.getReprocessDelayInSeconds(reprocessPaymentReceivedMessageCount));
                                            }
                                            unlatchTrade();
                                        } else {

                                            // export fresh multisig info for nack
                                            trade.exportMultisigHex();

                                            // handle payout error
                                            boolean isFirstNack = lastAckedPaymentReceivedMessage == null; // TODO: this is "poor man's" first nack because it's only in memory
                                            lastAckedPaymentReceivedMessage = message;
                                            trade.onPayoutError(false, false, null);
                                            handleTaskRunnerFault(peer, message, null, errorMessage, trade.getSelf().getUpdatedMultisigHex(), !isFirstNack); // send nack
                                        }
                                    })))
                            .executeTasks(true);
                        awaitTradeLatch();
                    }
                }, trade.getId());
            });
            HavenoUtils.awaitLatch(initLatch);
        }, getInitId());
    }

    // applies the peer's request or answer, where a peer who asked can only update it and a declined peer is ignored
    private void handle(CancelTradeMessage message, NodeAddress sender) {
        log.info(LOG_HIGHLIGHT + "handle(CancelTradeMessage) for " + trade.getClass().getSimpleName() + " " + trade.getShortId() + " from " + sender);
        if (!trade.isInitialized() || trade.isShutDownStarted()) return;
        ThreadUtils.execute(() -> {
            synchronized (trade.getLock()) {
                if (!trade.isInitialized() || trade.isShutDownStarted()) return;
                try {
                    TradePeer self = trade.getSelf();
                    TradePeer peer = trade.getTradePeer();
                    if (sender == null || trade.getTradePeer(sender) != peer) {
                        log.warn("Ignoring CancelTradeMessage for {} {} because it is not from the trade peer", trade.getClass().getSimpleName(), trade.getId());
                        removeMailboxMessageAfterProcessing(message);
                        return;
                    }
                    if (processModel.isCancelMessageProcessed(message.getUid())) {
                        log.info("Acking CancelTradeMessage for {} {} again because it was already processed", trade.getClass().getSimpleName(), trade.getId());
                    } else if (!trade.isCancelPermitted()) {
                        log.info("Ignoring CancelTradeMessage for {} {} because the trade can no longer be canceled", trade.getClass().getSimpleName(), trade.getId());
                        if (!message.isDeclined() && !trade.isPayoutPublished() && !ineligibleCancelDeclined) { // declined once, so each further request is only acked
                            sendCancelTradeMessage(true, null, () -> {}, errorMessage -> log.warn("Error declining to cancel {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), errorMessage));
                            ineligibleCancelDeclined = true;
                            cancelSavePending = true; // keep the declined uid, since a restart can make the trade cancelable again
                        }
                    } else if (message.isDeclined()) {
                        if (self.getCancelState() == CancelState.REQUESTED && peer.getCancelState() != CancelState.REQUESTED) { // a stale decline cannot undo the peer's later request
                            cancelSavePending = true;
                            self.setCancelState(CancelState.DECLINED);
                            notifyCancel("Cancel Declined", "declined");
                        }
                    } else if ((peer.getCancelState() == CancelState.REQUESTED || peer.canRequestCancel(self)) && (trade.isSeller() || message.getPayoutTxHex() != null)) {
                        cancelSavePending = true;
                        if (message.getUpdatedMultisigHex() != null) peer.setUpdatedMultisigHex(message.getUpdatedMultisigHex(), true);
                        if (trade.isBuyer() && !trade.isCancelSigned()) peer.setCancelPayoutTxHex(message.getPayoutTxHex()); // the seller's latest payout tx, unless already signed
                        boolean isNew = peer.getCancelState() != CancelState.REQUESTED && (trade.isBuyer() || self.getCancelState() != CancelState.REQUESTED); // a new request or agreement this trader can act on
                        peer.setCancelState(CancelState.REQUESTED);
                        if (isNew && self.getCancelState() == CancelState.REQUESTED) notifyCancel("Cancel Agreed", "agreed");
                        else if (isNew) notifyCancel("Cancel Requested", "asked");

                        // seller sends a payout tx for the buyer's latest multisig hex if both ask, in case the last was lost or could not be signed
                        if (trade.isSeller() && self.getCancelState() == CancelState.REQUESTED) {
                            if (numCancelPayoutTxsResent >= MAX_ATTEMPTS) {
                                log.warn("Not sending another cancel payout tx for {} {} after {} attempts", trade.getClass().getSimpleName(), trade.getId(), MAX_ATTEMPTS);
                                return;
                            }
                            sendCancelRequest(() -> {}, errorMessage -> {});
                            numCancelPayoutTxsResent++;
                        }
                    } else {
                        log.warn("Ignoring declined or invalid request to cancel {} {}", trade.getClass().getSimpleName(), trade.getId());
                    }
                    processModel.setCancelMessageProcessed(message.getUid()); // last, so a kept uid always comes with what the message changed
                } catch (Exception e) {
                    log.warn("Error processing CancelTradeMessage for {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), e.getMessage(), e);
                } finally {
                    try {
                        if (cancelSavePending) processModel.getTradeManager().persistNowAndWait(); // keep the request or answer before acking it and removing it from the mailbox
                        cancelSavePending = false;
                    } catch (Exception e) {
                        log.warn("Error persisting CancelTradeMessage for {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), e.getMessage(), e);
                        throw e;
                    }

                    // a message which is not processed stays unacked and in the mailbox, to process it when sent again or after a restart
                    if (processModel.isCancelMessageProcessed(message.getUid())) {
                        sendAckMessage(sender, message, true, null);
                        removeMailboxMessageAfterProcessing(message);
                    }
                }
            }
        }, trade.getId());
    }

    public void onWithdrawCompleted() {
        log.info("Withdraw completed");
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Cancel
    ///////////////////////////////////////////////////////////////////////////////////////////

    // asks the peer to cancel the trade, or as the seller agrees to the buyer's request by sending the payout tx
    public void onCancelRequested(ResultHandler resultHandler, ErrorMessageHandler errorMessageHandler) {
        log.info(LOG_HIGHLIGHT + "onCancelRequested() for {} {}", trade.getClass().getSimpleName(), trade.getShortId());
        ThreadUtils.execute(() -> {
            synchronized (trade.getLock()) {
                TradePeer self = trade.getSelf();
                CancelState previousState = self.getCancelState();
                CancelTradeMessage previousMessage = self.getCancelTradeMessage();
                try {
                    if (!trade.isCancelPermitted() || !trade.isDepositsUnlocked()) throw new IllegalStateException("Trade " + trade.getShortId() + " cannot be canceled in its current state");
                    if (!self.canRequestCancel(trade.getTradePeer())) throw new IllegalStateException("Already asked to cancel trade " + trade.getShortId());

                    // the request stands if its delivery is uncertain, since it is sent again until acked
                    sendCancelRequest(resultHandler, errorMessage -> errorMessageHandler.handleErrorMessage("The cancel request is not delivered yet and will be sent again automatically.\n\n" + errorMessage));
                } catch (Exception e) {
                    log.warn("Error requesting to cancel {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), e.getMessage(), e);
                    self.setCancelTradeMessage(previousMessage);
                    self.setCancelState(previousState);
                    errorMessageHandler.handleErrorMessage(e.getMessage());
                }
            }
        }, trade.getId());
    }

    // buyer cancels the trade with the payout tx of a seller who asked or agreed, only ever on the buyer's own action
    public void onCancelConfirmed(ResultHandler resultHandler, ErrorMessageHandler errorMessageHandler) {
        log.info(LOG_HIGHLIGHT + "onCancelConfirmed() for {} {}", trade.getClass().getSimpleName(), trade.getShortId());
        ThreadUtils.execute(() -> {
            synchronized (trade.getLock()) {
                try {
                    TradePeer self = trade.getSelf();
                    if (!trade.isBuyer() || trade.getSeller().getCancelState() != CancelState.REQUESTED) throw new IllegalStateException("Seller has not asked to cancel trade " + trade.getShortId());
                    completeCancel();

                    // tell a seller who does not know the buyer agreed, which otherwise sees the payout on a later poll
                    if (self.getCancelState() != CancelState.REQUESTED) {
                        try {
                            sendCancelTradeMessage(false, null, () -> {}, errorMessage -> {});
                        } catch (Exception e) {
                            log.warn("Error notifying seller of canceled {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), e.getMessage(), e);
                        }
                    }
                    resultHandler.handleResult();
                } catch (Exception e) {
                    log.warn("Error canceling {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), e.getMessage(), e);
                    errorMessageHandler.handleErrorMessage(e.getMessage());
                }
            }
        }, trade.getId());
    }

    // declines the peer's request to cancel, which they cannot repeat
    public void onCancelDeclined(ResultHandler resultHandler, ErrorMessageHandler errorMessageHandler) {
        log.info(LOG_HIGHLIGHT + "onCancelDeclined() for {} {}", trade.getClass().getSimpleName(), trade.getShortId());
        ThreadUtils.execute(() -> {
            synchronized (trade.getLock()) {
                TradePeer self = trade.getSelf();
                TradePeer peer = trade.getTradePeer();
                if (!trade.isCancelActionable() || self.getCancelState() == CancelState.REQUESTED || trade.isCancelSigned()) {
                    errorMessageHandler.handleErrorMessage("There is no request to cancel trade " + trade.getShortId() + " which can be declined");
                    return;
                }
                CancelTradeMessage previousMessage = self.getCancelTradeMessage();
                String previousPayoutTxHex = peer.getCancelPayoutTxHex();
                try {
                    peer.setCancelState(CancelState.DECLINED);
                    peer.setCancelPayoutTxHex(null);
                    trade.requestPersistence();

                    // the answer stands if its delivery is uncertain, since it is sent again until acked
                    sendCancelTradeMessage(true, null, () -> {}, errorMessage -> log.warn("Error declining to cancel {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), errorMessage));
                } catch (Exception e) {
                    log.warn("Error declining to cancel {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), e.getMessage(), e);
                    self.setCancelTradeMessage(previousMessage);
                    peer.setCancelState(CancelState.REQUESTED);
                    peer.setCancelPayoutTxHex(previousPayoutTxHex);
                    errorMessageHandler.handleErrorMessage(e.getMessage());
                    return;
                }
                resultHandler.handleResult();
            }
        }, trade.getId());
    }

    // chimes and notifies api clients of the peer's request or answer, which cannot fail its message
    private void notifyCancel(String title, String action) {
        HavenoUtils.playChimeSound();
        try {
            HavenoUtils.notificationService.sendTradeNotification(trade, title, "The " + (trade.isBuyer() ? "seller" : "buyer") + " has " + action + " to cancel the trade");
        } catch (Exception e) {
            log.warn("Error notifying of the peer's cancel message for {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), e.getMessage(), e);
        }
    }

    // sends the request to cancel, where the seller includes the payout tx returning the deposits for the buyer to sign
    private void sendCancelRequest(ResultHandler resultHandler, ErrorMessageHandler errorMessageHandler) {
        String payoutTxHex = null;
        if (trade.isSeller()) {
            trade.awaitInitialized();
            trade.updateWallet();
            if (!trade.isPayoutPublished()) {
                try {
                    payoutTxHex = trade.createCancelPayoutTx().getTxSet().getMultisigTxHex();
                } catch (RuntimeException e) {
                    if (!trade.isPayoutPublished()) throw e; // the buyer can publish the previous payout tx before the wallet sees it
                }
            }
            if (trade.isPayoutPublished()) {
                resultHandler.handleResult();
                return;
            }
            if (trade.getBuyer().getCancelState() == CancelState.REQUESTED) trade.pollWalletNormallyForMs(Trade.POLL_WALLET_NORMALLY_DEFAULT_PERIOD_MS); // the buyer publishes the payout
        }
        sendCancelTradeMessage(false, payoutTxHex, resultHandler, errorMessageHandler);
    }

    // buyer signs and publishes the seller's payout tx returning the deposits, unless the payment is being marked sent
    private void completeCancel() {
        trade.awaitInitialized();
        trade.updateWallet();
        if (trade.isCanceled()) return; // the cancel payout is already published
        if (!cancelLock.tryLock()) throw new IllegalStateException("Trade " + trade.getShortId() + " cannot be canceled while the payment is marked sent");
        try {
            if (!trade.isCancelPermitted() || !trade.isDepositsUnlocked()) throw new IllegalStateException("Trade " + trade.getShortId() + " cannot be canceled in its current state");
            TradePeer seller = trade.getSeller();
            try {
                if (seller.getCancelPayoutTxHex() == null) throw new IllegalStateException("The seller's payout tx is not received");
                log.info("Buyer signing and publishing cancel payout tx for {} {}", trade.getClass().getSimpleName(), trade.getId());
                trade.processCancelPayoutTx(seller.getCancelPayoutTxHex());
            } catch (IllegalArgumentException | IllegalStateException e) {
                if (trade.isCancelSigned()) throw e; // the signed payout tx can be published again

                // otherwise ask the seller for a payout tx created from the buyer's latest multisig hex
                if (seller.getCancelPayoutTxHex() != null) trade.exportMultisigHex(); // signing can use up the exported multisig hex
                seller.setCancelPayoutTxHex(null);
                sendCancelTradeMessage(false, null, () -> {}, errorMessage -> {});
                throw new IllegalStateException("Asked the seller for a new payout tx to cancel trade " + trade.getShortId() + ", try again later. If the problem persists, both traders should restart Haveno. Error: " + e.getMessage(), e);
            }
        } finally {
            cancelLock.unlock();
        }
    }

    private void sendCancelTradeMessage(boolean declined, @Nullable String payoutTxHex, ResultHandler resultHandler, ErrorMessageHandler errorMessageHandler) {
        CancelTradeMessage message = new CancelTradeMessage(trade.getId(), processModel.getMyNodeAddress(), UUID.randomUUID().toString(), declined, payoutTxHex, declined ? null : trade.getSelf().getUpdatedMultisigHex());
        trade.getSelf().setCancelTradeMessage(message);
        if (!declined) trade.getSelf().setCancelState(CancelState.REQUESTED); // set with its message, so a request is never kept without one to send
        try {
            processModel.getTradeManager().persistNowAndWait(); // keep the cancel intent before the peer can act on it
        } catch (Exception e) {
            log.warn("Error persisting CancelTradeMessage for {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), e.getMessage(), e);
            throw e;
        }
        lastCancelSendArrived = false;
        numCancelMessageResends = 0;
        sendCancelTradeMessage(message, SendMailboxMessageTask.INITIAL_RESEND_DELAY_MINS, resultHandler, errorMessageHandler);
    }

    // sends the cancel message again until acked, with bounded backoff and attempts even if the peer remains offline
    private void sendCancelTradeMessage(CancelTradeMessage message, long resendDelayMins, ResultHandler resultHandler, ErrorMessageHandler errorMessageHandler) {
        TradePeer peer = trade.getTradePeer();
        log.info("Send {} to peer {} for {} {}, uid={}", message.getClass().getSimpleName(), peer.getNodeAddress(), trade.getClass().getSimpleName(), trade.getId(), message.getUid());
        scheduleCancelTradeMessageResend(message, resendDelayMins);
        try {

            // use a fresh connection if the previous send arrived without an ack, as for other trade messages
            if (lastCancelSendArrived) {
                lastCancelSendArrived = false;
                NetworkNode networkNode = processModel.getP2PService().getNetworkNode();
                boolean hasOtherConnections = networkNode.getAllConnections().stream().anyMatch(connection -> !connection.isStopped() && !peer.getNodeAddress().equals(connection.getPeersNodeAddressOptional().orElse(null)));
                if (hasOtherConnections) networkNode.closeConnections(peer.getNodeAddress(), CloseConnectionReason.NO_ACK_RECEIVED);
            }
            processModel.getP2PService().getMailboxMessageService().sendEncryptedMailboxMessage(peer.getNodeAddress(), peer.getPubKeyRing(), message, new SendMailboxMessageListener() {
                @Override
                public void onArrived() {
                    if (!trade.isShutDownStarted()) ThreadUtils.execute(() -> {
                        if (message == trade.getSelf().getCancelTradeMessage()) lastCancelSendArrived = true;
                    }, trade.getId());
                    resultHandler.handleResult();
                }

                @Override
                public void onStoredInMailbox() {
                    if (!trade.isShutDownStarted()) ThreadUtils.execute(() -> {
                        if (message != trade.getSelf().getCancelTradeMessage() || trade.isShutDownStarted()) return;
                        scheduleCancelTradeMessageResend(message, SendMailboxMessageTask.INITIAL_RESEND_DELAY_MINS_MAILBOX);
                    }, trade.getId());
                    resultHandler.handleResult();
                }

                @Override
                public void onFault(String errorMessage) {
                    errorMessageHandler.handleErrorMessage(errorMessage);
                }
            });
        } catch (Exception e) {
            errorMessageHandler.handleErrorMessage(e.toString());
        }
    }

    // mailbox storage is not an ack: the entry can expire or disappear before the peer receives it
    private void scheduleCancelTradeMessageResend(CancelTradeMessage message, long resendDelayMins) {
        if (cancelResendTimer != null) cancelResendTimer.stop();
        long nextDelayMins = Math.min(resendDelayMins * SendMailboxMessageTask.RESEND_DELAY_MULTIPLIER, SendMailboxMessageTask.INITIAL_RESEND_DELAY_MINS_MAILBOX);
        cancelResendTimer = UserThread.runAfter(() -> resendCancelTradeMessage(message, nextDelayMins), resendDelayMins, TimeUnit.MINUTES);
    }

    // sends this trader's latest cancel message again, e.g. if lost on a dead connection or before a restart
    private void resendCancelTradeMessage(@Nullable CancelTradeMessage message, long resendDelayMins) {
        if (message == null || trade.isShutDownStarted()) return;
        ThreadUtils.execute(() -> {
            TradePeer self = trade.getSelf();
            if (message != self.getCancelTradeMessage() || trade.isShutDownStarted()) return;
            if (!message.isDeclined() && (!trade.isCancelPermitted() || self.getCancelState() != CancelState.REQUESTED)) return; // a request is only sent again while it stands
            if (numCancelMessageResends >= MAX_CANCEL_RESEND_ATTEMPTS) {
                log.warn("Not sending CancelTradeMessage again for {} {} after {} attempts without an ack", trade.getClass().getSimpleName(), trade.getId(), MAX_CANCEL_RESEND_ATTEMPTS);
                return;
            }
            numCancelMessageResends++;
            sendCancelTradeMessage(message, resendDelayMins, () -> {}, errorMessage -> {});
        }, trade.getId());
    }

    // stops sending the cancel message again once it is acked
    private void onCancelTradeMessageDelivered(String uid) {
        TradePeer self = trade.getSelf();
        if (self.getCancelTradeMessage() == null || !self.getCancelTradeMessage().getUid().equals(uid)) return;
        self.setCancelTradeMessage(null);
        if (cancelResendTimer != null) cancelResendTimer.stop();
        cancelResendTimer = null;
        lastCancelSendArrived = false;
        trade.requestPersistence();
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // FluentProtocol
    ///////////////////////////////////////////////////////////////////////////////////////////

    // We log an error if condition is not met and call the protocol error handler
    protected FluentProtocol expect(FluentProtocol.Condition condition) {
        return new FluentProtocol(this)
                .condition(condition)
                .resultHandler(result -> {
                    if (!result.isValid()) {
                        log.warn(result.getInfo());
                        handleTaskRunnerFault(null,
                                null,
                                result.name(),
                                result.getInfo(),
                                null);
                    }
                });
    }

    // We execute only if condition is met but do not log an error.
    protected FluentProtocol given(FluentProtocol.Condition condition) {
        return new FluentProtocol(this)
                .condition(condition);
    }

    protected FluentProtocol.Condition phase(Trade.Phase expectedPhase) {
        return new FluentProtocol.Condition(trade).phase(expectedPhase);
    }

    protected FluentProtocol.Condition anyPhase(Trade.Phase... expectedPhases) {
        return new FluentProtocol.Condition(trade).anyPhase(expectedPhases);
    }

    protected FluentProtocol.Condition state(Trade.State expectedState) {
        return new FluentProtocol.Condition(trade).state(expectedState);
    }

    protected FluentProtocol.Condition anyState(Trade.State... expectedStates) {
        return new FluentProtocol.Condition(trade).anyState(expectedStates);
    }

    @SafeVarargs
    public final FluentProtocol.Setup tasks(Class<? extends Task<Trade>>... tasks) {
        return new FluentProtocol.Setup(this, trade).tasks(tasks);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // ACK msg
    ///////////////////////////////////////////////////////////////////////////////////////////

    private void onAckMessage(AckMessage ackMessage, TradePeer verifiedPeer, NodeAddress sender) {
        boolean processOnTradeThread = !ackMessage.getSourceMsgClassName().equals(ChatMessage.class.getSimpleName()); // handle chat message acks off trade thread for responsiveness if the thread is busy
        if (processOnTradeThread) {
            ThreadUtils.execute(() -> onAckMessageAux(ackMessage, verifiedPeer, sender), trade.getId());
        } else {
            onAckMessageAux(ackMessage, verifiedPeer, sender);
        }
    }

    // TODO: this has grown in complexity over time and could use refactoring
    private void onAckMessageAux(AckMessage ackMessage, TradePeer verifiedPeer, NodeAddress sender) {
        
        // ignore if trade is completely finished
        if (trade.isFinished()) return;

        // ignore if peer is not verified
        if (verifiedPeer == null) {
            if (ackMessage.isSuccess()) log.warn("Received AckMessage from unverified peer for {}, sender={}, trade={} {}, messageUid={}", ackMessage.getSourceMsgClassName(), sender, trade.getClass().getSimpleName(), trade.getId(), ackMessage.getSourceUid());
            else log.warn("Received AckMessage with error state from unverified peer for {}, sender={}, trade={} {}, messageUid={}, errorMessage={}", ackMessage.getSourceMsgClassName(), sender, trade.getClass().getSimpleName(), trade.getId(), ackMessage.getSourceUid(), ackMessage.getErrorMessage());
            return;
        }

        // update verified peer node address if changed
        if (sender != null && !sender.equals(verifiedPeer.getNodeAddress())) {

            // only allow updating node address from ACK messages after multisig created
            if (!trade.isDepositRequested()) {
                log.warn("Refusing to process AckMessage with updated node address from {} to {} for {} {} because deposits not requested yet, sourceMsg={}", verifiedPeer.getNodeAddress(), sender, trade.getClass().getSimpleName(), trade.getId(), ackMessage.getSourceUid());
                return;
            }
            log.info("Updating verified peer node address from {} to {} using ACK message to {} for {} {}", verifiedPeer.getNodeAddress(), sender, ackMessage.getSourceMsgClassName(), trade.getClass().getSimpleName(), trade.getId());
            try {
                trade.updateNodeAddress(verifiedPeer, sender);
            } catch (Throwable t) {
                log.warn("Failed to update peer node address from {} to {} for {} {}, sourceMsg={}, error={}", verifiedPeer.getNodeAddress(), sender, trade.getClass().getSimpleName(), trade.getId(), ackMessage.getSourceUid(), t.getMessage(), t);
                return;
            }
        }

        // handle nack of InitTradeRequest from arbitrator to maker
        if (!ackMessage.isSuccess() && trade.isMaker() && verifiedPeer == trade.getArbitrator() && ackMessage.getSourceMsgClassName().equals(InitTradeRequest.class.getSimpleName())) {
            if (ignoreInitTradeRequestNackFromArbitrator(ackMessage)) {
                log.warn("Ignoring InitTradeRequest NACK from arbitrator, offerId={}, errorMessage={}", processModel.getOfferId(), ackMessage.getErrorMessage());
                // use default postprocessing
            } else {
                if (makerInitTradeRequestHasBeenNacked) {
                    handleSecondMakerInitTradeRequestNack(ackMessage);
                    // use default postprocessing
                } else {
                    makerInitTradeRequestHasBeenNacked = true;
                    handleFirstMakerInitTradeRequestNack(ackMessage);
                    return;
                }
            }
        }

        // handle nack of InitTradeRequest from maker to taker, e.g. offer is already taken
        if (!ackMessage.isSuccess() && trade.isTaker() && verifiedPeer == trade.getMaker() && ackMessage.getSourceMsgClassName().equals(InitTradeRequest.class.getSimpleName())) {
            if (trade.getPhase() == Trade.Phase.INIT) {
                handleError(ackMessage.getErrorMessage());
                return;
            }
            log.warn("Ignoring InitTradeRequest NACK from maker for {} {} because trade is past init, phase={}, errorMessage={}", trade.getClass().getSimpleName(), trade.getId(), trade.getPhase(), ackMessage.getErrorMessage());
        }

        // handle nack of DepositRequest from arbitrator to buyer or seller
        if (ackMessage.getSourceMsgClassName().equals(DepositRequest.class.getSimpleName())) {
            if (!ackMessage.isSuccess()) {
                if (verifiedPeer != trade.getArbitrator()) {
                    log.warn("Ignoring DepositRequest NACK from non-arbitrator peer for {} {}, sender={}", trade.getClass().getSimpleName(), trade.getId(), sender);
                    return;
                }
                trade.setStateIfValidTransitionTo(Trade.State.PUBLISH_DEPOSIT_TX_REQUEST_FAILED);
                trade.requestPersistence();
            }
        }

        // handle ack message for DepositsConfirmedMessage, which automatically re-sends if not ACKed in a certain time
        if (ackMessage.getSourceMsgClassName().equals(DepositsConfirmedMessage.class.getSimpleName())) {
            verifiedPeer.setDepositsConfirmedAckMessage(ackMessage);
            trade.requestPersistence();
        }

        // handle ack message for PaymentSentMessage, which automatically re-sends if not ACKed in a certain time
        if (ackMessage.getSourceMsgClassName().equals(PaymentSentMessage.class.getSimpleName())) {
            if (!trade.isPaymentMarkedSent()) {
                log.warn("Received AckMessage for PaymentSentMessage but trade is in unexpected state, ignoring. Sender={}, trade={} {}, state={}, success={}, error={}, messageUid={}", sender, trade.getClass().getSimpleName(), trade.getId(), trade.getState(), ackMessage.isSuccess(), ackMessage.getErrorMessage(), ackMessage.getSourceUid());
                return;
            }
            if (verifiedPeer == trade.getSeller()) {
                trade.getSeller().setPaymentSentAckMessage(ackMessage);
                if (ackMessage.isSuccess()) trade.setStateIfValidTransitionTo(Trade.State.SELLER_RECEIVED_PAYMENT_SENT_MSG);
                else trade.setState(Trade.State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG);
                trade.requestPersistence();
            } else if (verifiedPeer == trade.getArbitrator()) {
                trade.getArbitrator().setPaymentSentAckMessage(ackMessage);
                trade.requestPersistence();
            } else {
                log.warn("Received AckMessage from unexpected peer. Sender={}, trade={} {}, state={}, success={}, error={}, messageUid={}", sender, trade.getClass().getSimpleName(), trade.getId(), trade.getState(), ackMessage.isSuccess(), ackMessage.getErrorMessage(), ackMessage.getSourceUid());
                return;
            }
        }

        // handle ack message for PaymentReceivedMessage, which automatically re-sends if not ACKed in a certain time
        // TODO: trade state can be reset twice if both peers nack before published payout is detected
        // TODO: do not reset state if payment received message is acknowledged because payout is likely broadcast?
        if (ackMessage.getSourceMsgClassName().equals(PaymentReceivedMessage.class.getSimpleName())) {

            // ack message from buyer
            if (verifiedPeer == trade.getBuyer()) {
                trade.getBuyer().setPaymentReceivedAckMessage(ackMessage);
                trade.persistNow(null);

                // handle successful ack
                if (ackMessage.isSuccess()) {

                    // validate state
                    if (!trade.isPaymentMarkedReceived()) {
                        log.warn("Received AckMessage for PaymentReceivedMessage but trade is in unexpected state, ignoring. Sender={}, trade={} {}, state={}, success={}, error={}, messageUid={}", sender, trade.getClass().getSimpleName(), trade.getId(), trade.getState(), ackMessage.isSuccess(), ackMessage.getErrorMessage(), ackMessage.getSourceUid());
                        return;
                    }

                    trade.setStateIfValidTransitionTo(Trade.State.BUYER_RECEIVED_PAYMENT_RECEIVED_MSG);
                    trade.persistNow(null);
                }
                
                // handle nack
                else {
                    log.warn("We received a NACK for our PaymentReceivedMessage to the buyer for {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), ackMessage.getErrorMessage());

                    // nack includes updated multisig hex since v1.1.1
                    if (ackMessage.getUpdatedMultisigHex() != null) {
                        trade.getBuyer().setUpdatedMultisigHex(ackMessage.getUpdatedMultisigHex());
                        trade.persistNow(null);
                        onPaymentReceivedNack(true, verifiedPeer, ackMessage);
                        return; // skip remaining processing
                    }
                }
            }
            
            // ack message from arbitrator
            else if (verifiedPeer == trade.getArbitrator()) {
                trade.getArbitrator().setPaymentReceivedAckMessage(ackMessage);
                trade.persistNow(null);

                // handle nack
                if (!ackMessage.isSuccess()) {
                    log.warn("We received a NACK for our PaymentReceivedMessage to the arbitrator for {} {}: {}", trade.getClass().getSimpleName(), trade.getId(), ackMessage.getErrorMessage());

                    // nack includes updated multisig hex since v1.1.1
                    if (ackMessage.getUpdatedMultisigHex() != null) {
                        trade.getArbitrator().setUpdatedMultisigHex(ackMessage.getUpdatedMultisigHex());
                        trade.persistNow(null);
                        onPaymentReceivedNack(true, verifiedPeer, ackMessage);
                        return; // skip remaining processing
                    }
                }
            } else {
                log.warn("Received AckMessage from unexpected peer. Sender={}, trade={} {}, state={}, success={}, error={}, messageUid={}", sender, trade.getClass().getSimpleName(), trade.getId(), trade.getState(), ackMessage.isSuccess(), ackMessage.getErrorMessage(), ackMessage.getSourceUid());
                return;
            }

            // clear and shut down trade if completely finished after ack
            if (trade.isFinished()) {
                log.info("Trade {} {} is finished after PaymentReceivedMessage ACK, shutting it down", trade.getClass().getSimpleName(), trade.getId());
                trade.clearAndShutDown();
            }
        }

        // handle ack message for CancelTradeMessage, which is sent again until acked
        if (ackMessage.getSourceMsgClassName().equals(CancelTradeMessage.class.getSimpleName()) && ackMessage.isSuccess() && verifiedPeer == trade.getTradePeer()) {
            onCancelTradeMessageDelivered(ackMessage.getSourceUid());
        }

        // generic handling
        if (ackMessage.isSuccess()) {
            log.info("Received AckMessage for {}, sender={}, trade={} {}, messageUid={}", ackMessage.getSourceMsgClassName(), sender, trade.getClass().getSimpleName(), trade.getId(), ackMessage.getSourceUid());
        } else {
            log.warn("Received AckMessage with error state for {}, sender={}, trade={} {}, messageUid={}, errorMessage={}", ackMessage.getSourceMsgClassName(), sender, trade.getClass().getSimpleName(), trade.getId(), ackMessage.getSourceUid(), ackMessage.getErrorMessage());
            handleError("Your peer had a problem processing your message. Please ensure you and your peer are running the latest version and try again.\n\nError details:\n" + ackMessage.getErrorMessage());
        }

        // notify trade listeners
        trade.onAckMessage(ackMessage, sender);
    }

    private static boolean ignoreInitTradeRequestNackFromArbitrator(AckMessage ackMessage) {
        return ackMessage.getErrorMessage() != null && ackMessage.getErrorMessage().contains(SEND_INIT_TRADE_REQUEST_FAILED); // ignore if arbitrator's request failed to taker
    }

    private boolean onPaymentReceivedNack(boolean syncAndPoll, TradePeer verifiedPeer, AckMessage ackMessage) {

        // prevent infinite nack loop with max attempts
        numPaymentReceivedNacks++;
        if (numPaymentReceivedNacks > MAX_ATTEMPTS) {
            String errorMsg = "Failed to process the payment confirmation after " + MAX_ATTEMPTS + " attempts for " + trade.getClass().getSimpleName() + " " + trade.getId() + ". Restart the application to try again.\n\nMessage from peer:\n" + ackMessage.getErrorMessage();
            log.warn(errorMsg);
            trade.setErrorMessage(errorMsg);
            return false;
        }

        // handle payout error
        return trade.onPayoutError(syncAndPoll, true, verifiedPeer);
    }

    private void handleFirstMakerInitTradeRequestNack(AckMessage ackMessage) {
        log.warn("Maker received NACK to InitTradeRequest from arbitrator for {} {}, messageUid={}, errorMessage={}", trade.getClass().getSimpleName(), trade.getId(), ackMessage.getSourceUid(), ackMessage.getErrorMessage());
        ThreadUtils.execute(() -> {
            Event event = new Event() {
                @Override
                public String name() {
                    return "MakerRecreateReserveTx";
                }
            };
            synchronized (trade.getLock()) {
                latchTrade();
                expect(phase(Trade.Phase.INIT)
                        .with(event))
                        .setup(tasks(
                                MakerRecreateReserveTx.class,
                                MakerSendInitTradeRequestToArbitrator.class)
                        .using(new TradeTaskRunner(trade,
                                () -> {
                                    startTimeout();
                                    unlatchTrade();
                                },
                                errorMessage -> {
                                    handleError("Failed to re-send InitTradeRequest to arbitrator for " + trade.getClass().getSimpleName() + " " + trade.getId() + ": " + errorMessage);
                                }))
                        .withTimeout(TRADE_STEP_TIMEOUT_SECONDS))
                        .executeTasks(true);
                awaitTradeLatch();
            }
        }, trade.getId());
    }

    private void handleSecondMakerInitTradeRequestNack(AckMessage ackMessage) {
        log.warn("Maker received 2nd NACK to InitTradeRequest from arbitrator for {} {}, messageUid={}, errorMessage={}", trade.getClass().getSimpleName(), trade.getId(), ackMessage.getSourceUid(), ackMessage.getErrorMessage());

        // nack taker's InitTradeRequest so taker fails fast instead of timing out
        if (processModel.getTradeMessage() instanceof InitTradeRequest && trade.getTaker().getNodeAddress() != null) {
            sendAckMessage(trade.getTaker().getNodeAddress(), (InitTradeRequest) processModel.getTradeMessage(), false, ackMessage.getErrorMessage());
        }

        // skip removing offer if nack is acceptable
        if (isAcceptableInitTradeRequestNack(ackMessage)) {
            log.warn("Not removing offer {} on 2nd InitTradeRequest NACK from arbitrator because the NACK is for an acceptable reason, errorMessage={}", trade.getOffer().getShortId(), ackMessage.getErrorMessage());
            return;
        }

        // remove offer on unacceptable 2nd nack
        String warningMessage = "Your offer (" + trade.getOffer().getShortId() + ") has been removed because there was a problem taking the trade.\n\nError message: " + ackMessage.getErrorMessage();
        if (HavenoUtils.openOfferManager.removeOpenOfferOnTradeError(trade)) {
            HavenoUtils.setTopError(warningMessage);
            log.warn(warningMessage);
        }
    }

    private static boolean isAcceptableInitTradeRequestNack(AckMessage ackMessage) {
        String errorMessage = ackMessage.getErrorMessage();
        if (errorMessage == null) return false;
        return errorMessage.contains(Offer.TRADE_PRICE_OUT_OF_TOLERANCE_MSG) || errorMessage.contains(Offer.MARKET_PRICE_NOT_AVAILABLE_MSG);
    }

    protected void sendAckMessage(NodeAddress peer, TradeMessage message, boolean result, @Nullable String errorMessage) {
        sendAckMessage(peer, message, result, errorMessage, null);
    }

    protected void sendAckMessage(NodeAddress peer, TradeMessage message, boolean result, @Nullable String errorMessage, String updatedMultisigHex) {

        // get peer's pub key ring
        PubKeyRing peersPubKeyRing = getPeersPubKeyRing(peer);
        if (peersPubKeyRing == null) {
            log.error("We cannot send the ACK message as peersPubKeyRing is null");
            return;
        }

        // send ack message
        processModel.getTradeManager().sendAckMessage(peer, peersPubKeyRing, message, result, errorMessage, updatedMultisigHex);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Timeout
    ///////////////////////////////////////////////////////////////////////////////////////////

    public synchronized void startTimeout() {
        startTimeout(TradeProtocol.TRADE_STEP_TIMEOUT_SECONDS);
    }

    public synchronized void startTimeout(long timeoutSec) {
        synchronized (timeoutTimerLock) {
            stopTimeout();
            timeoutTimer = UserThread.runAfter(() -> {

                // do not flag trade with error if deposits are published (e.g. deposit txs seen but DepositResponse not received within timeout)
                if (trade.isDepositsPublished()) {
                    log.warn("Trade step timeout reached after {} sec for {} {} but deposits are published, so not flagging trade with error, state={}", timeoutSec, trade.getClass().getSimpleName(), trade.getId(), trade.stateProperty().get());
                    stopTimeout();
                    unlatchTrade();
                    if (tradeResultHandler != null) tradeResultHandler.handleResult(trade); // trade is initialized
                    tradeResultHandler = null;
                    errorMessageHandler = null;
                    return;
                }

                handleError(TIMEOUT_REACHED + " Protocol did not complete in " + timeoutSec + " sec. TradeID=" + trade.getId() + ", state=" + trade.stateProperty().get());
            }, timeoutSec);
        }
    }

    public synchronized void stopTimeout() {
        synchronized (timeoutTimerLock) {
            if (timeoutTimer != null) {
                timeoutTimer.stop();
                timeoutTimer = null;
            }
        }
    }

    public static boolean isTimeoutError(String errorMessage) {
        return errorMessage != null && errorMessage.contains(TIMEOUT_REACHED);
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Task runner
    ///////////////////////////////////////////////////////////////////////////////////////////

    protected void handleTaskRunnerSuccess(NodeAddress sender, TradeMessage message) {
        handleTaskRunnerSuccess(sender, message, message.getClass().getSimpleName());
    }

    protected void handleTaskRunnerSuccess(FluentProtocol.Event event) {
        handleTaskRunnerSuccess(null, null, event.name());
    }

    protected void handleTaskRunnerFault(NodeAddress sender, TradeMessage message, String errorMessage) {
        handleTaskRunnerFault(sender, message, message.getClass().getSimpleName(), errorMessage, null);
    }

    protected void handleTaskRunnerFault(FluentProtocol.Event event, String errorMessage) {
        handleTaskRunnerFault(null, null, event.name(), errorMessage, null);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Validation
    ///////////////////////////////////////////////////////////////////////////////////////////

    private PubKeyRing getPeersPubKeyRing(NodeAddress address) {
      trade.setMyNodeAddress(); // TODO: this is a hack to update my node address before verifying the message
      TradePeer peer = trade.getTradePeer(address);
      if (peer == null) {
        log.warn("Cannot get peer's pub key ring because peer is not maker, taker, or arbitrator. Their address might have changed: " + address);
        return null;
      }
      return peer.getPubKeyRing();
    }

    public boolean isPubKeyValid(DecryptedMessageWithPubKey message) {
        // require the payment message itself to come from the trader who signed it
        if (message.getNetworkEnvelope() instanceof PaymentReceivedMessage && trade.getVerifiedTradePeer(message) != trade.getSeller()) return false;
        if (message.getNetworkEnvelope() instanceof PaymentSentMessage && trade.getVerifiedTradePeer(message) != trade.getBuyer()) return false;

        if (this instanceof ArbitratorProtocol) {

            // valid if traders unknown
            if (trade.getMaker().getPubKeyRing() == null || trade.getTaker().getPubKeyRing() == null) return true;

            // valid if maker pub key
            if (message.getSignaturePubKey().equals(trade.getMaker().getPubKeyRing().getSignaturePubKey())) return true;

            // valid if taker pub key
            if (message.getSignaturePubKey().equals(trade.getTaker().getPubKeyRing().getSignaturePubKey())) return true;
        } else {

            // valid if arbitrator or peer unknown
            if (trade.getArbitrator().getPubKeyRing() == null || (trade.getTradePeer() == null || trade.getTradePeer().getPubKeyRing() == null)) return true;

            // valid if arbitrator's pub key ring
            if (message.getSignaturePubKey().equals(trade.getArbitrator().getPubKeyRing().getSignaturePubKey())) return true;

            // valid if peer's pub key ring
            if (message.getSignaturePubKey().equals(trade.getTradePeer().getPubKeyRing().getSignaturePubKey())) return true;
        }

        // invalid
        return false;
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Private
    ///////////////////////////////////////////////////////////////////////////////////////////

    protected void handleTaskRunnerSuccess(NodeAddress sender, @Nullable TradeMessage message, String source) {
        log.info("TaskRunner successfully completed. Triggered from {}, tradeId={}", source, trade.getId());
        if (message != null) {
            sendAckMessage(sender, message, true, null);

            // Once a taskRunner is completed we remove the mailbox message. To not remove it directly at the task
            // adds some resilience in case of minor errors, so after a restart the mailbox message can be applied
            // again.
            removeMailboxMessageAfterProcessing(message);
        }
        unlatchTrade();
    }

    void handleTaskRunnerFault(NodeAddress ackReceiver, @Nullable TradeMessage message, String source, String errorMessage, String updatedMultisigHex) {
        handleTaskRunnerFault(ackReceiver, message, source, errorMessage, updatedMultisigHex, true);
    }

    void handleTaskRunnerFault(NodeAddress ackReceiver, @Nullable TradeMessage message, String source, String errorMessage, String updatedMultisigHex, boolean setTradeError) {
        log.error("Task runner failed with error {}. Triggered from {}. Monerod={}" , errorMessage, source, trade.getXmrWalletService().getXmrConnectionService().getConnection());

        handleError(errorMessage, setTradeError);

        if (message != null) {
            sendAckMessage(ackReceiver, message, false, errorMessage, updatedMultisigHex);
        }
    }

    // NOTE: these are not thread safe, so they must be used within a lock on the trade

    protected void handleError(String errorMessage) {
        handleError(errorMessage, true);
    }

    protected void handleError(String errorMessage, boolean setTradeError) {
        stopTimeout();
        log.error(errorMessage);
        if (setTradeError) trade.setErrorMessage(errorMessage);
        trade.requestPersistence();
        ErrorMessageHandler handler = errorMessageHandler; // capture before unlatching, since queued trade tasks can replace it
        errorMessageHandler = null;
        unlatchTrade();
        if (handler != null) handler.handleErrorMessage(errorMessage);
    }

    protected void latchTrade() {
        trade.awaitInitialized();
        if (tradeLatch != null) throw new RuntimeException("Trade latch is not null. That should never happen.");
        if (trade.isShutDown()) throw new RuntimeException("Cannot latch trade " + trade.getId() + " for protocol because it's shut down");
        tradeLatch = new CountDownLatch(1);
    }

    protected void unlatchTrade() {
        CountDownLatch lastLatch = tradeLatch;
        tradeLatch = null;
        if (lastLatch != null) lastLatch.countDown();
    }

    protected void awaitTradeLatch() {
        if (tradeLatch == null) return;
        HavenoUtils.awaitLatch(tradeLatch);
    }

    private boolean isMyMessage(NetworkEnvelope message) {
        if (message instanceof TradeMessage) {
            TradeMessage tradeMessage = (TradeMessage) message;
            return tradeMessage.getOfferId().equals(trade.getId());
        } else if (message instanceof AckMessage) {
            AckMessage ackMessage = (AckMessage) message;
            return ackMessage.getSourceType() == AckMessageSourceType.TRADE_MESSAGE && ackMessage.getSourceId().equals(trade.getId());
        } else {
            return false;
        }
    }
}
