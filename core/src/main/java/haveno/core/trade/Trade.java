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

import com.google.common.base.Preconditions;
import com.google.protobuf.ByteString;
import com.google.protobuf.Message;
import haveno.common.ThreadUtils;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.common.config.Config;
import haveno.common.crypto.AuthenticatedEncryption;
import haveno.common.crypto.Encryption;
import haveno.common.crypto.PubKeyRing;
import haveno.common.proto.ProtoUtil;
import haveno.common.taskrunner.Model;
import haveno.common.util.Utilities;
import haveno.core.api.XmrConnectionListener;
import haveno.core.locale.Res;
import haveno.core.monetary.Price;
import haveno.core.monetary.Volume;
import haveno.core.network.MessageState;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferDirection;
import haveno.core.offer.OpenOffer;
import haveno.core.payment.PaymentAccount;
import haveno.core.payment.PaymentAccountFactory;
import haveno.core.payment.payload.PaymentAccountPayload;
import haveno.core.payment.payload.PaymentMethod;
import haveno.core.proto.CoreProtoResolver;
import haveno.core.proto.network.CoreNetworkProtoResolver;
import haveno.core.support.dispute.Dispute;
import haveno.core.support.dispute.DisputeResult;
import haveno.core.support.dispute.DisputeResult.Winner;
import haveno.core.support.dispute.mediation.MediationResultState;
import haveno.core.support.dispute.refund.RefundResultState;
import haveno.core.support.messages.ChatMessage;
import haveno.core.trade.messages.TradeMessage;
import haveno.core.trade.protocol.ProcessModel;
import haveno.core.trade.protocol.ProcessModelServiceProvider;
import haveno.core.trade.protocol.SellerProtocol;
import haveno.core.trade.protocol.TradeListener;
import haveno.core.trade.protocol.TradePeer;
import haveno.core.trade.protocol.TradePeer.CancelState;
import haveno.core.trade.protocol.TradeProtocol;
import haveno.core.util.PriceUtil;
import haveno.core.util.VolumeUtil;
import haveno.core.xmr.exceptions.WalletUnavailableException;
import haveno.core.xmr.model.XmrAddressEntry;
import haveno.core.xmr.wallet.XmrWalletBase;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.network.p2p.AckMessage;
import haveno.network.p2p.DecryptedMessageWithPubKey;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.network.TorNetworkNode;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import monero.common.MoneroError;
import monero.common.MoneroRpcConnection;
import monero.common.TaskLooper;
import monero.daemon.MoneroDaemon;
import monero.daemon.model.MoneroKeyImage;
import monero.daemon.model.MoneroTx;
import monero.wallet.MoneroWallet;
import monero.wallet.MoneroWalletRpc;
import monero.wallet.model.MoneroCheckTx;
import monero.wallet.model.MoneroDestination;
import monero.wallet.model.MoneroIncomingTransfer;
import monero.wallet.model.MoneroMultisigSignResult;
import monero.wallet.model.MoneroOutputQuery;
import monero.wallet.model.MoneroOutputWallet;
import monero.wallet.model.MoneroSyncResult;
import monero.wallet.model.MoneroTxConfig;
import monero.wallet.model.MoneroTxQuery;
import monero.wallet.model.MoneroTxSet;
import monero.wallet.model.MoneroTxWallet;
import monero.wallet.model.MoneroWalletListener;

import org.apache.commons.lang3.StringUtils;
import org.bitcoinj.core.Coin;
import org.fxmisc.easybind.EasyBind;
import org.fxmisc.easybind.Subscription;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import javax.crypto.SecretKey;
import java.math.BigInteger;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

import static com.google.common.base.Preconditions.checkNotNull;
import static haveno.core.payment.CustomPaymentMethodUtil.checkPeerPaymentAccountPayload;

/**
 * Holds all data which are relevant to the trade, but not those which are only needed in the trade process as shared data between tasks. Those data are
 * stored in the task model.
 */
@Slf4j
public abstract class Trade extends XmrWalletBase implements Tradable, Model, XmrConnectionListener {

    @Getter
    public final Object lock = new Object();
    private static final String MONERO_TRADE_WALLET_PREFIX = "xmr_trade_";
    private static final long SHUTDOWN_TIMEOUT_MS = Config.baseCurrencyNetwork().isLocal() ? 20000 : 60000;
    private static final long SYNC_EVERY_NUM_BLOCKS = Config.baseCurrencyNetwork().isLocal() ? 40 : 360; // ~1/2 day
    private static final long DELETE_AFTER_NUM_BLOCKS = 2; // if deposit requested but not published
    private static final long EXTENDED_RPC_TIMEOUT_MS = 600000; // 10 minutes
    private static final boolean TRUST_DAEMON = true; // rescanning spent outputs requires a trusted daemon and only discloses the trade's deposit key images
    private static final long DELETE_AFTER_MS = TradeProtocol.TRADE_STEP_TIMEOUT_SECONDS * 1000L;
    private static final int NUM_CONFIRMATIONS_FOR_SCHEDULED_IMPORT = 5;
    public static final int NUM_BLOCKS_DEPOSITS_FINALIZED = 30; // ~1 hour before deposits are considered finalized
    public static final int NUM_BLOCKS_PAYOUT_FINALIZED = Config.baseCurrencyNetwork().isLocal() ? 60 : 720; // ~1 day before payout is considered finalized, after which the multisig wallet is retained but no longer opened or synced
    public static final int NUM_BLOCKS_PAYOUT_DELETED = Config.baseCurrencyNetwork().isLocal() ? 420 : 5040; // ~7 days before the retained multisig wallet is deleted (must be finalized first)
    private static final List<String> REFUSED_IMPORT_ERRORS = Arrays.asList("Bad multisig info file magic", "Unexpected ciphertext size", "Failed to authenticate ciphertext", "Bad data size", // other errors of the wallet for a multisig hex which it refuses
            "Failed to load output data", "is not in the main subgroup", "Signer is not a member of this multisig wallet", "Mismatched signers in imported multisig info");
    private static final BigInteger MAX_PAYOUT_TX_CHANGE = BigInteger.valueOf(100000); // max atomic units left in multisig after payout
    public static final long DEFER_PUBLISH_MS = 25000; // 25 seconds
    public static final long POLL_WALLET_NORMALLY_DEFAULT_PERIOD_MS = 120000; // 2 minutes
    private static final long KEEP_ALIVE_PERIOD_MINS = 28; // connection to monerod times out after 30 mins of inactivity
    private static final long TRADER_IDLE_SYNC_PERIOD_MS = Config.baseCurrencyNetwork().isLocal() ? 75000 : KEEP_ALIVE_PERIOD_MINS * 60 * 1000;
    private static final long MAX_REPROCESS_DELAY_SECONDS = 7200; // max delay to reprocess messages (once per 2 hours)
    private static final long REVERT_AFTER_NUM_CONFIRMATIONS = 3;
    private static final Object IDLE_BLOCK_POLLER_LOCK = new Object(); // global lock to serialize idle trade polling
    private static final Object SYNC_DELAY_LOCK = new Object();
    private static final long SYNC_DELAY_MS = 3000;
    private static final long MAX_SYNC_DELAY_MS = 30000;
    private static Long firstSyncDelay = null;
    protected final Object pollLock = new Object();
    private final Object removeTradeOnErrorLock = new Object();
    private boolean pollInProgress;
    private Subscription protocolErrorStateSubscription;
    private Subscription protocolErrorHeightSubscription;
    @Getter
    private volatile boolean superseded; // set when a new trade is created for the same id so this stale instance cannot act on it
    public static final String PROTOCOL_VERSION = "protocolVersion"; // key for extraDataMap in trade statistics
    public BooleanProperty wasWalletPolledProperty = new SimpleBooleanProperty(false);
    public BooleanProperty wasWalletSyncedAndPolledProperty = new SimpleBooleanProperty(false);
    private static final long MISSING_TXS_DELAY_MS = Config.baseCurrencyNetwork().isLocal() ? 5000 : 30000;
    private static final long DIRECT_SYNC_TIMEOUT_MS = 60000; // direct sync only refreshes after catching up, so fail fast
    private Long firstDepositTxMissingHeight; // height when we first saw missing deposit txs (to wait for a confirmation before reverting state)
    private Long firstPayoutTxMissingHeight; // height when we first saw missing payout tx (to wait for a confirmation before reverting state)
    private int payoutTxScanAttempts; // attempts to scan a confirmed payout tx missing from the trade wallet
    private Object closeWalletTimerLock = new Object();
    private Timer closeWalletTimer;
    private boolean importMultisigPending;

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Enums
    ///////////////////////////////////////////////////////////////////////////////////////////

    public enum State {

        // trade initialization
        PREPARATION(Phase.INIT),
        MULTISIG_PREPARED(Phase.INIT),
        MULTISIG_MADE(Phase.INIT),
        MULTISIG_EXCHANGED(Phase.INIT),
        MULTISIG_COMPLETED(Phase.INIT),
        CONTRACT_SIGNATURE_REQUESTED(Phase.INIT),
        CONTRACT_SIGNED(Phase.INIT),

        // deposit requested
        SENT_PUBLISH_DEPOSIT_TX_REQUEST(Phase.DEPOSIT_REQUESTED),
        SEND_FAILED_PUBLISH_DEPOSIT_TX_REQUEST(Phase.DEPOSIT_REQUESTED),
        SAW_ARRIVED_PUBLISH_DEPOSIT_TX_REQUEST(Phase.DEPOSIT_REQUESTED),
        PUBLISH_DEPOSIT_TX_REQUEST_FAILED(Phase.DEPOSIT_REQUESTED),

        // deposits published
        ARBITRATOR_PUBLISHED_DEPOSIT_TXS(Phase.DEPOSITS_PUBLISHED),
        DEPOSIT_TXS_SEEN_IN_NETWORK(Phase.DEPOSITS_PUBLISHED),

        // deposits confirmed
        DEPOSIT_TXS_CONFIRMED_IN_BLOCKCHAIN(Phase.DEPOSITS_CONFIRMED),

        // deposits unlocked
        DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN(Phase.DEPOSITS_UNLOCKED),

        // deposits finalized
        DEPOSIT_TXS_FINALIZED_IN_BLOCKCHAIN(Phase.DEPOSITS_FINALIZED),

        // payment sent
        BUYER_CONFIRMED_PAYMENT_SENT(Phase.PAYMENT_SENT),
        BUYER_SENT_PAYMENT_SENT_MSG(Phase.PAYMENT_SENT),
        BUYER_SEND_FAILED_PAYMENT_SENT_MSG(Phase.PAYMENT_SENT),
        BUYER_STORED_IN_MAILBOX_PAYMENT_SENT_MSG(Phase.PAYMENT_SENT),
        BUYER_SAW_ARRIVED_PAYMENT_SENT_MSG(Phase.PAYMENT_SENT),
        SELLER_RECEIVED_PAYMENT_SENT_MSG(Phase.PAYMENT_SENT),

        // payment received
        SELLER_CONFIRMED_PAYMENT_RECEIPT(Phase.PAYMENT_RECEIVED),
        SELLER_SENT_PAYMENT_RECEIVED_MSG(Phase.PAYMENT_RECEIVED),
        SELLER_SEND_FAILED_PAYMENT_RECEIVED_MSG(Phase.PAYMENT_RECEIVED),
        SELLER_STORED_IN_MAILBOX_PAYMENT_RECEIVED_MSG(Phase.PAYMENT_RECEIVED),
        SELLER_SAW_ARRIVED_PAYMENT_RECEIVED_MSG(Phase.PAYMENT_RECEIVED),
        BUYER_RECEIVED_PAYMENT_RECEIVED_MSG(Phase.PAYMENT_RECEIVED);

        @NotNull
        public Phase getPhase() {
            return phase;
        }

        @NotNull
        private final Phase phase;

        State(@NotNull Phase phase) {
            this.phase = phase;
        }

        public static Trade.State fromProto(protobuf.Trade.State state) {
            return ProtoUtil.enumFromProto(Trade.State.class, state.name());
        }

        public static protobuf.Trade.State toProtoMessage(Trade.State state) {
            return protobuf.Trade.State.valueOf(state.name());
        }


        // We allow a state change only if the phase is the next phase or if we do not change the phase by the
        // state change (e.g. detail change inside the same phase)
        public boolean isValidTransitionTo(State newState) {
            Phase newPhase = newState.getPhase();
            Phase currentPhase = this.getPhase();
            return currentPhase.isValidTransitionTo(newPhase) || newPhase.equals(currentPhase);
        }
    }

    public enum Phase {
        INIT,
        DEPOSIT_REQUESTED,
        DEPOSITS_PUBLISHED,
        DEPOSITS_CONFIRMED,
        DEPOSITS_UNLOCKED,
        DEPOSITS_FINALIZED,
        PAYMENT_SENT,
        PAYMENT_RECEIVED;

        public static Trade.Phase fromProto(protobuf.Trade.Phase phase) {
            return ProtoUtil.enumFromProto(Trade.Phase.class, phase.name());
        }

        public static protobuf.Trade.Phase toProtoMessage(Trade.Phase phase) {
            return protobuf.Trade.Phase.valueOf(phase.name());
        }

        // We allow a phase change only if the phase a future phase (we cannot limit it to next phase as we have cases where
        // we skip a phase as it is only relevant to one role -> states and phases need a redesign ;-( )
        public boolean isValidTransitionTo(Phase newPhase) {
            // this is current phase
            return newPhase.ordinal() > this.ordinal();
        }
    }

    public enum PayoutState {
        PAYOUT_UNPUBLISHED,
        PAYOUT_PUBLISHED,
        PAYOUT_CONFIRMED,
        PAYOUT_UNLOCKED,
        PAYOUT_FINALIZED;

        public static Trade.PayoutState fromProto(protobuf.Trade.PayoutState state) {
            return ProtoUtil.enumFromProto(Trade.PayoutState.class, state.name());
        }

        public static protobuf.Trade.PayoutState toProtoMessage(Trade.PayoutState state) {
            return protobuf.Trade.PayoutState.valueOf(state.name());
        }

        public boolean isValidTransitionTo(PayoutState newState) {
            return newState.ordinal() > this.ordinal();
        }
    }

    public enum DisputeState {
        NO_DISPUTE,
        DISPUTE_PREPARING,
        DISPUTE_REQUESTED,
        DISPUTE_OPENED,
        ARBITRATOR_SENT_DISPUTE_CLOSED_MSG,
        ARBITRATOR_SEND_FAILED_DISPUTE_CLOSED_MSG,
        ARBITRATOR_STORED_IN_MAILBOX_DISPUTE_CLOSED_MSG,
        ARBITRATOR_SAW_ARRIVED_DISPUTE_CLOSED_MSG,
        DISPUTE_CLOSED,

        // mediation
        MEDIATION_REQUESTED,
        MEDIATION_STARTED_BY_PEER,
        MEDIATION_CLOSED,

        // refund
        REFUND_REQUESTED,
        REFUND_REQUEST_STARTED_BY_PEER,
        REFUND_REQUEST_CLOSED;

        public static Trade.DisputeState fromProto(protobuf.Trade.DisputeState disputeState) {
            return ProtoUtil.enumFromProto(Trade.DisputeState.class, disputeState.name());
        }

        public static protobuf.Trade.DisputeState toProtoMessage(Trade.DisputeState disputeState) {
            return protobuf.Trade.DisputeState.valueOf(disputeState.name());
        }

        public boolean isMediated() {
            return this == Trade.DisputeState.MEDIATION_REQUESTED ||
                    this == Trade.DisputeState.MEDIATION_STARTED_BY_PEER ||
                    this == Trade.DisputeState.MEDIATION_CLOSED;
        }

        public boolean isDisputed() {
            return this.ordinal() >= DisputeState.DISPUTE_PREPARING.ordinal();
        }

        public boolean isPreparing() {
            return this == DisputeState.DISPUTE_PREPARING;
        }

        public boolean isRequested() {
            return ordinal() >= DisputeState.DISPUTE_REQUESTED.ordinal();
        }

        public boolean isOpen() {
            return ordinal() >= DisputeState.DISPUTE_OPENED.ordinal() && !isClosed();
        }

        public boolean isCloseRequested() {
            return this.ordinal() >= DisputeState.ARBITRATOR_SENT_DISPUTE_CLOSED_MSG.ordinal();
        }

        public boolean isClosed() {
            return this == DisputeState.DISPUTE_CLOSED;
        }
    }

    public enum TradePeriodState {
        FIRST_HALF,
        SECOND_HALF,
        TRADE_PERIOD_OVER;

        public static Trade.TradePeriodState fromProto(protobuf.Trade.TradePeriodState tradePeriodState) {
            return ProtoUtil.enumFromProto(Trade.TradePeriodState.class, tradePeriodState.name());
        }

        public static protobuf.Trade.TradePeriodState toProtoMessage(Trade.TradePeriodState tradePeriodState) {
            return protobuf.Trade.TradePeriodState.valueOf(tradePeriodState.name());
        }
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Fields
    ///////////////////////////////////////////////////////////////////////////////////////////

    // Persistable
    // Immutable
    @Getter
    private final ProcessModel processModel;
    @Getter
    private final Offer offer;

    // Added in 1.5.1
    @Getter
    private final String uid;

    @Setter
    private long takeOfferDate;
    @Getter
    private long paymentSentDate; // local time payment was first marked sent, 0 if unknown
    @Getter
    private long paymentReceivedDate; // local time payment was first marked received, 0 if unknown

    // Initialization
    private static final int TOTAL_INIT_STEPS = 24; // total estimated steps
    private int initStep = 0;
    @Getter
    private double initProgress = 0;
    @Getter
    @Setter
    private volatile Exception initError;

    //  Mutable
    private long amount;
    @Setter
    private long price;
    @Nullable
    @Getter
    private State state = State.PREPARATION;
    @Getter
    private PayoutState payoutState = PayoutState.PAYOUT_UNPUBLISHED;
    @Getter
    private DisputeState disputeState = DisputeState.NO_DISPUTE;
    @Getter
    private TradePeriodState periodState = TradePeriodState.FIRST_HALF;
    @Nullable
    @Getter
    @Setter
    private Contract contract;
    @Nullable
    @Getter
    @Setter
    private String contractAsJson;
    @Nullable
    @Getter
    @Setter
    private byte[] contractHash;
    @Nullable
    private volatile String errorMessage;
    @Getter
    @Setter
    @Nullable
    private String counterCurrencyTxId;
    @Getter
    private final ObservableList<ChatMessage> chatMessages = FXCollections.observableArrayList();

    // Transient
    // Immutable
    @Getter
    transient final private XmrWalletService xmrWalletService;
    transient final private DoubleProperty initProgressProperty = new SimpleDoubleProperty(0.0);
    transient final private ObjectProperty<State> stateProperty = new SimpleObjectProperty<>(state);
    transient final private ObjectProperty<Phase> phaseProperty = new SimpleObjectProperty<>(state.phase);
    transient final private ObjectProperty<PayoutState> payoutStateProperty = new SimpleObjectProperty<>(payoutState);
    transient final private ObjectProperty<DisputeState> disputeStateProperty = new SimpleObjectProperty<>(disputeState);
    transient final private ObjectProperty<TradePeriodState> tradePeriodStateProperty = new SimpleObjectProperty<>(periodState);
    @Getter
    transient public final IntegerProperty depositTxsUpdateCounter = new SimpleIntegerProperty(0);
    transient final private StringProperty errorMessageProperty = new SimpleStringProperty();
    transient private Subscription tradeStateSubscription;
    transient private Subscription tradePhaseSubscription;
    transient private Subscription payoutStateSubscription;
    transient private Subscription disputeStateSubscription;
    transient private TaskLooper pollLooper;
    transient private Long pollPeriodMs;
    transient private Long pollNormalStartTimeMs;

    //  Mutable
    @Getter
    transient private volatile boolean isInitialized;
    transient private volatile boolean isFullyInitialized;

    // Added in v1.2.0
    transient private ObjectProperty<BigInteger> tradeAmountProperty;
    transient private ObjectProperty<Volume> tradeVolumeProperty;

    // Added in v1.1.6
    @Getter
    @Nullable
    private MediationResultState mediationResultState = MediationResultState.UNDEFINED_MEDIATION_RESULT;
    transient final private ObjectProperty<MediationResultState> mediationResultStateProperty = new SimpleObjectProperty<>(mediationResultState);

    // Added in v1.2.0
    @Getter
    @Setter
    private long lockTime;
    @Setter
    private long startTime; // added for haveno
    private final Object startTimeLock = new Object();
    @Getter
    @Nullable
    private RefundResultState refundResultState = RefundResultState.UNDEFINED_REFUND_RESULT;
    transient final private ObjectProperty<RefundResultState> refundResultStateProperty = new SimpleObjectProperty<>(refundResultState);

    // Added at v1.3.8
    // We use that for the XMR txKey but want to keep it generic to be flexible for other payment methods or assets.
    @Getter
    @Setter
    private String counterCurrencyExtraData;

    // Added in XMR integration
    private transient List<TradeListener> tradeListeners; // notified on fully validated trade messages
    transient MoneroWalletListener depositTxListener;
    transient MoneroWalletListener payoutTxListener;
    transient Boolean makerDepositLocked; // null when unknown, true while locked, false when unlocked
    transient Boolean takerDepositLocked;
    @Nullable
    transient private MoneroTx payoutTx;
    @Getter
    @Setter
    private String payoutTxId;
    @Nullable
    @Getter
    @Setter
    private String payoutTxHex; // signed payout tx hex
    @Getter
    @Setter
    private String payoutTxKey;
    private long payoutTxFee;
    private Long payoutHeight;
    private IdleBlockPoller idleBlockPoller;
    @Getter
    private volatile boolean isCompleted;
    @Getter
    private volatile long completedRevision;
    @Getter
    private final String challenge;
    @Getter
    @Setter
    private volatile long tradeStatisticsPublishTime; // persisted so restarts resume the publish schedule, 0 until scheduled
    @Getter
    @Setter
    private volatile boolean tradeStatisticsPublished; // set once enough peers confirmed the broadcast
    @Getter
    @Setter
    private volatile boolean takerSignAgeVerified; // set by the maker once the taker's claimed account met the sign age of a signed taker offer

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Constructors
    ///////////////////////////////////////////////////////////////////////////////////////////

    // maker
    protected Trade(Offer offer,
                    BigInteger tradeAmount,
                    long tradePrice,
                    XmrWalletService xmrWalletService,
                    ProcessModel processModel,
                    String uid,
                    @Nullable NodeAddress makerNodeAddress,
                    @Nullable NodeAddress takerNodeAddress,
                    @Nullable NodeAddress arbitratorNodeAddress,
                    @Nullable String challenge) {
        super();
        this.offer = offer;
        this.amount = tradeAmount.longValueExact();
        this.price = tradePrice;
        this.xmrWalletService = xmrWalletService;
        this.xmrConnectionService = xmrWalletService.getXmrConnectionService();
        this.processModel = processModel;
        this.uid = uid;
        this.takeOfferDate = new Date().getTime();
        this.tradeListeners = new ArrayList<TradeListener>();
        this.challenge = challenge;

        getMaker().setNodeAddress(makerNodeAddress);
        getTaker().setNodeAddress(takerNodeAddress);
        getArbitrator().setNodeAddress(arbitratorNodeAddress);

        setAmount(tradeAmount);
    }


    // TODO (woodser): this constructor has mediator and refund agent (to be removed), otherwise use common
    // taker
    @SuppressWarnings("NullableProblems")
    protected Trade(Offer offer,
                    BigInteger tradeAmount,
                    BigInteger txFee,
                    long tradePrice,
                    @Nullable NodeAddress mediatorNodeAddress, // TODO (woodser): remove mediator, refund agent from trade
                    @Nullable NodeAddress refundAgentNodeAddress,
                    XmrWalletService xmrWalletService,
                    ProcessModel processModel,
                    String uid,
                    @Nullable NodeAddress makerNodeAddress,
                    @Nullable NodeAddress takerNodeAddress,
                    @Nullable NodeAddress arbitratorNodeAddress,
                    @Nullable String challenge) {

        this(offer,
                tradeAmount,
                tradePrice,
                xmrWalletService,
                processModel,
                uid,
                makerNodeAddress,
                takerNodeAddress,
                arbitratorNodeAddress,
                challenge);
    }

    // TODO: remove these constructors
    // arbitrator
    @SuppressWarnings("NullableProblems")
    protected Trade(Offer offer,
                    BigInteger tradeAmount,
                    Coin txFee,
                    long tradePrice,
                    NodeAddress makerNodeAddress,
                    NodeAddress takerNodeAddress,
                    NodeAddress arbitratorNodeAddress,
                    XmrWalletService xmrWalletService,
                    ProcessModel processModel,
                    String uid,
                    @Nullable String challenge) {

      this(offer,
              tradeAmount,
              tradePrice,
              xmrWalletService,
              processModel,
              uid,
              makerNodeAddress,
              takerNodeAddress,
              arbitratorNodeAddress,
              challenge);

        setAmount(tradeAmount);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Listeners
    ///////////////////////////////////////////////////////////////////////////////////////////

    public void addListener(TradeListener listener) {
        tradeListeners.add(listener);
    }

    public void removeListener(TradeListener listener) {
        if (!tradeListeners.remove(listener)) throw new RuntimeException("TradeMessageListener is not registered");
    }

    // notified from TradeProtocol of verified trade messages
    public void onVerifiedTradeMessage(TradeMessage message, NodeAddress sender) {
        for (TradeListener listener : new ArrayList<TradeListener>(tradeListeners)) {  // copy array to allow listener invocation to unregister listener without concurrent modification exception
            listener.onVerifiedTradeMessage(message, sender);
        }
    }

    // notified from TradeProtocol of ack messages
    public void onAckMessage(AckMessage ackMessage, NodeAddress sender) {
        for (TradeListener listener : new ArrayList<TradeListener>(tradeListeners)) {  // copy array to allow listener invocation to unregister listener without concurrent modification exception
            listener.onAckMessage(ackMessage, sender);
        }
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // INITIALIZATION
    ///////////////////////////////////////////////////////////////////////////////////////////

    public void initialize(ProcessModelServiceProvider serviceProvider) {
        if (isInitialized) throw new IllegalStateException(getClass().getSimpleName() + " " + getId() + " is already initialized");

        // reset initialization and shut down state
        initError = null;
        isFullyInitialized = false;
        isShutDownStarted = false;
        isShutDown = false;

        // close leftover offers before early returns or wallet errors when restoring a funded maker trade
        if (isMaker() && isDepositsPublished()) {
            processModel.getOpenOfferManager().closeSpentOffer(getOffer());
        }

        // skip initialization if trade is complete
        // starting in v1.0.19, seller resends payment received message until acked or stored in mailbox
        if (isFinished()) {
            clearAndShutDownBeforeInitialized();
            return;
        }

        // set arbitrator pub key ring once known
        serviceProvider.getArbitratorManager().getDisputeAgentByNodeAddress(getArbitratorNodeAddress()).ifPresent(arbitrator -> {
            if (getArbitrator().getPubKeyRing() == null) getArbitrator().setPubKeyRing(arbitrator.getPubKeyRing());
        });

        // handle connection changes
        xmrConnectionService.addConnectionListener(this);

        // reset states if not awaiting processing
        if (!isPayoutPublished()) {

            // keep the seller's ack of the payment sent message over an earlier persisted state
            if (this instanceof BuyerTrade && getSeller().isPaymentSentMessageAcked()) advanceState(Trade.State.SELLER_RECEIVED_PAYMENT_SENT_MSG);

            // reset buyer's payment sent state
            if (this instanceof BuyerTrade && (getState().ordinal() == Trade.State.BUYER_CONFIRMED_PAYMENT_SENT.ordinal() || getState() == State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG)) {
                log.warn("Resetting state of {} {} from {} to {} because sending PaymentSentMessage failed", getClass().getSimpleName(), getId(), getState(), Trade.State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN);
                setState(Trade.State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN);
            }

            // reset seller's payment received state
            if (this instanceof SellerTrade && (getState().ordinal() == Trade.State.SELLER_CONFIRMED_PAYMENT_RECEIPT.ordinal() || getState() == State.SELLER_SEND_FAILED_PAYMENT_RECEIVED_MSG)) {
                log.warn("Resetting state of {} {} from {} to {} because sending PaymentReceivedMessage failed", getClass().getSimpleName(), getId(), getState(), Trade.State.BUYER_SENT_PAYMENT_SENT_MSG);
                resetToPaymentSentState();
            }
        }

        // handle trade state events
        tradeStateSubscription = EasyBind.subscribe(stateProperty, newValue -> {
            if (!isInitialized || isShutDownStarted) return;
        });

        // handle trade phase events
        tradePhaseSubscription = EasyBind.subscribe(phaseProperty, newValue -> {
            if (!isInitialized || isShutDownStarted) return;
            ThreadUtils.execute(() -> {
                awaitInitialized();
                requestSaveWallet();
                if (newValue == Trade.Phase.DEPOSIT_REQUESTED) onDepositRequested();
                if (newValue == Trade.Phase.DEPOSITS_PUBLISHED) onDepositsPublished();
                if (newValue == Trade.Phase.DEPOSITS_CONFIRMED) onDepositsConfirmed();
                if (newValue == Trade.Phase.DEPOSITS_UNLOCKED) onDepositsUnlocked();
                if (newValue == Trade.Phase.DEPOSITS_FINALIZED) onDepositsFinalized();
                if (newValue == Trade.Phase.PAYMENT_SENT) onPaymentSent();
                if (isDepositsPublished() && !isPayoutFinalized()) updatePollPeriod();
                if (isPaymentReceived()) {
                    UserThread.execute(() -> {
                        if (tradePhaseSubscription != null) {
                            tradePhaseSubscription.unsubscribe();
                            tradePhaseSubscription = null;
                        }
                    });
                }
            }, getTradeEventThreadId());
        });

        // handle payout events
        payoutStateSubscription = EasyBind.subscribe(payoutStateProperty, newValue -> {
            if (!isInitialized || isShutDownStarted) return;
            ThreadUtils.execute(() -> {
                awaitInitialized();
                updatePollPeriod();
                requestSaveWallet();

                // handle when payout published
                if (newValue == Trade.PayoutState.PAYOUT_PUBLISHED) {
                    log.info("Payout published for {} {}", getClass().getSimpleName(), getId());

                    // sync main wallet to update pending balance
                    ThreadUtils.submitToPool(() -> {
                        HavenoUtils.waitFor(1000);
                        if (isPayoutConfirmed()) return;
                        if (isShutDownStarted) return;
                        if (xmrConnectionService.isConnected()) {
                            try {
                                xmrWalletService.doPollWallet();
                            } catch (Exception e) {
                                // use default error handling
                            }
                        }
                    });

                    // complete disputed trade
                    if (getDisputeState().isDisputed() && !getDisputeState().isClosed()) {
                        processModel.getTradeManager().closeDisputedTrade(getId(), Trade.DisputeState.DISPUTE_CLOSED);
                        if (!isArbitrator()) for (Dispute dispute : getDisputes()) dispute.setIsClosed(); // auto close trader tickets
                    }

                    // auto complete arbitrator trade
                    if (isArbitrator() && !isCompleted()) processModel.getTradeManager().onTradeCompleted(this);

                    // maybe publish trade statistic
                    maybePublishTradeStatistics();

                    // reset address entries
                    ThreadUtils.submitToPool(() -> {
                        processModel.getXmrWalletService().swapPayoutAddressEntryToAvailable(getId());
                    });

                    // notify api clients last, so a failure cannot skip the steps above
                    HavenoUtils.notificationService.sendTradeNotification(this, "Trade Payout Published", "The payout transaction has been published");
                }

                // handle when payout finalized
                if (newValue == Trade.PayoutState.PAYOUT_FINALIZED) {
                    if (!isInitialized) return;
                    log.info("Payout finalized for {} {}, retaining multisig wallet until deletion threshold", getClass().getSimpleName(), getId());
                    if (isInitialized && isFinished()) clearAndShutDown();
                    else ThreadUtils.execute(() -> deleteWallet(), getId());
                }
            }, getTradeEventThreadId());
        });

        // handle dispute events
        disputeStateSubscription = EasyBind.subscribe(disputeStateProperty, newValue -> {
            if (!isInitialized || isShutDownStarted) return;
            ThreadUtils.submitToPool(() -> {
                awaitInitialized();
                if (isDisputeClosed()) maybePublishTradeStatistics();
            });
        });

        // listen to wallet events to sync while idling
        idleBlockPoller = new IdleBlockPoller();
        xmrWalletService.addWalletListener(idleBlockPoller);

        // TODO: buyer's payment sent message state property became unsynced if shut down while awaiting ack from seller. fixed mismatch in v1.0.19, but can this check be removed?
        if (isBuyer()) {
            MessageState expectedState = getPaymentSentMessageState();
            if (expectedState != null && expectedState != getSeller().getPaymentSentMessageStateProperty().get()) {
                log.warn("Updating unexpected payment sent message state for {} {}, expected={}, actual={}", getClass().getSimpleName(), getId(), expectedState, processModel.getPaymentSentMessageStatePropertySeller().get());
                getSeller().getPaymentSentMessageStateProperty().set(expectedState);
            }
        }

        // done if deposit not requested or payout finalized
        if (!isDepositRequested() || isPayoutFinalized()) {
            isInitialized = true;
            isFullyInitialized = true;
            return;
        }

        // open wallet or done if wallet does not exist
        if (!walletExists()) {
            MoneroTx payoutTx = getPayoutTx();
            if (payoutTx != null) {

                // update payout state if necessary
                if (payoutTx.getNumConfirmations() != null) {
                    if (!isPayoutUnlocked() && payoutTx.getNumConfirmations() >= XmrWalletService.NUM_BLOCKS_UNLOCK) {
                        log.warn("Payout state for {} {} is {} but payout is unlocked, updating state", getClass().getSimpleName(), getId(), getPayoutState());
                        setPayoutStateUnlocked();
                    }
                    if (!isPayoutFinalized() && payoutTx.getNumConfirmations() >= NUM_BLOCKS_PAYOUT_FINALIZED) {
                        log.warn("Payout state for {} {} is {} but payout is finalized, updating state", getClass().getSimpleName(), getId(), getPayoutState());
                        setPayoutStateFinalized();
                    }
                }
                isInitialized = true;
                isFullyInitialized = true;
                return;
            } else {
                throw new RuntimeException("Missing trade wallet for " + getClass().getSimpleName() + " " + getShortId() + ", state=" + getState() + ", marked completed=" + isCompleted());
            }
        }

        // trade is initialized
        isInitialized = true;
    }

    void initializeWallet() {
        if (!isInitialized || isFullyInitialized || isShutDownStarted) return;
        maybeInitPolling(false);
        isFullyInitialized = true;
    }

    @Override
    public void onConnectionChanged(MoneroRpcConnection connection) {
        if (isShutDown) return;
        boolean wasPolling = isPolling();
        ThreadUtils.execute(() -> onConnectionChanged(connection, wasPolling), getId()); // handle off thread; notifier can hold a daemon lock, so taking walletLock here could deadlock
    }

    // close idle wallet periodically to prevent connection timeout with monerod
    private void startCloseWalletTimer() {
        if (getIdlePeriodMs() <= KEEP_ALIVE_PERIOD_MINS * 1000 * 60) return; // no need to close wallet if idle period is less than close period
        synchronized (closeWalletTimerLock) {
            if (closeWalletTimer != null) closeWalletTimer.stop();
            closeWalletTimer = UserThread.runPeriodically(() -> {
                if (isShutDownStarted()) {
                    synchronized (closeWalletTimerLock) {
                        closeWalletTimer.stop();
                        closeWalletTimer = null;
                    }
                    return;
                }
                maybeCloseIdlingWallet();
            }, KEEP_ALIVE_PERIOD_MINS * 60);
        }
    }

    // Note that this function is overriden by subclasses.
    public boolean isFinished() {
        if (!isCompleted()) return false;
        if (isPayoutUnlocked() && !walletExistsNoSync()) return true;
        return isPayoutFinalized();
    }

    public void resetToPaymentSentState() {
        setState(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG);
        for (TradePeer peer : getAllPeers()) {
            peer.setPaymentReceivedMessage(null);
        }
        setPayoutTxHex(null);
    }

    public void initializeAfterMailboxMessages() {

        // handle when wallet first synced
        if (wasWalletSyncedAndPolledProperty.get()) onWalletFirstSynced();
        else {
            wasWalletSyncedAndPolledProperty.addListener((observable, oldValue, newValue) -> {
                if (newValue) onWalletFirstSynced();
            });
        }
    }

    private void onWalletFirstSynced() {
        requestSaveWallet();
        checkForUnconfirmedTimeout();
    }

    private void checkForUnconfirmedTimeout() {
        if (isDepositsConfirmed()) return;
        long unconfirmedHours = Duration.between(getDate().toInstant(), Instant.now()).toHours();
        if (unconfirmedHours >= 3 && !hasFailed()) {
            String errorMessage = Res.get("portfolio.pending.unconfirmedTooLong", getShortId(), unconfirmedHours);
            prependErrorMessage(errorMessage);
        }
    }

    public void awaitInitialized() {
        while (!isFullyInitialized) {
            if (isShutDownStarted) throw new IllegalStateException("Trade shut down during initialization: " + getId());
            if (initError != null) throw new IllegalStateException("Trade initialization failed: " + getId(), initError);
            HavenoUtils.waitFor(100); // TODO: use proper notification and refactor isInitialized, fullyInitialized, and arbitrator idling
        }
    }

    // TODO: throw if trade manager is null
    public void requestPersistence() {
        if (processModel.getTradeManager() != null) processModel.getTradeManager().requestPersistence(this);
    }

    // TODO: throw if trade manager is null
    public void persistNow(@Nullable Runnable completeHandler) {
        if (processModel.getTradeManager() != null) processModel.getTradeManager().persistNow(this, completeHandler);
    }

    public TradeProtocol getProtocol() {
        return processModel.getTradeManager().getTradeProtocol(this);
    }

    public void setMyNodeAddress() {
        getSelf().setNodeAddress(P2PService.getMyNodeAddress());
    }

    public NodeAddress getTradePeerNodeAddress() {
        return getTradePeer() == null ? null : getTradePeer().getNodeAddress();
    }

    public NodeAddress getArbitratorNodeAddress() {
        return getArbitrator() == null ? null : getArbitrator().getNodeAddress();
    }

    public void setCompleted(boolean completed) {
        if (isCompleted != completed || completedRevision == 0) completedRevision = Math.incrementExact(completedRevision);
        this.isCompleted = completed;
        if (isInitialized && isFinished()) clearAndShutDown();
    }

    public boolean isReopened() {
        return completedRevision > 0 && !isCompleted;
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // WALLET MANAGEMENT
    ///////////////////////////////////////////////////////////////////////////////////////////

    public boolean walletExists() {
        synchronized (walletLock) {
            return xmrWalletService.walletExists(getWalletName());
        }
    }

    protected boolean walletExistsNoSync() {
        return xmrWalletService.walletExists(getWalletName());
    }

    public MoneroWallet createWallet() {
        synchronized (walletLock) {
            if (walletExists()) throw new RuntimeException("Cannot create trade wallet because it already exists");
            long time = System.currentTimeMillis();
            wallet = xmrWalletService.createWallet(getWalletName(), isProxyApplied(), TRUST_DAEMON);
            log.info("{} {} created multisig wallet in {} ms", getClass().getSimpleName(), getId(), System.currentTimeMillis() - time);
            return wallet;
        }
    }

    /**
     * Get the trade wallet, opening the wallet if necessary.
     * 
     * @return the trade wallet, or null if the wallet does not exist
     */
    public MoneroWallet getWallet() {
        synchronized (walletLock) {
            if (wallet != null) return wallet;
            if (!walletExists()) return null;
            if (isShutDownStarted) throw new RuntimeException("Cannot open wallet for " + getClass().getSimpleName() + " " + getId() + " because shut down is started");

            // log opening wallet
            String startOpenLogMsg = "Opening wallet for " + getClass().getSimpleName() + " " + getId();
            boolean logInfoLevel = logWalletFunctionsAtInfoLevel();
            if (logInfoLevel) log.info(startOpenLogMsg);
            else log.debug(startOpenLogMsg);
            
            // open wallet
            wallet = xmrWalletService.openWallet(getWalletName(), isProxyApplied(), TRUST_DAEMON);

            // backup wallet on successful open
            maybeBackupWallet();

            // log done opening wallet
            String doneOpenLogMsg = "Done opening wallet for " + getClass().getSimpleName() + " " + getId();
            if (logInfoLevel) log.info(doneOpenLogMsg);
            else log.debug(doneOpenLogMsg);

            // poll wallet
            walletHeight.set(wallet.getHeight());
            doPollWallet(true, null); // poll wallet without network calls
            return wallet;
        }
    }

    private void maybeBackupWallet() {
        if (isArbitrator()) return; // arbitrator does not create backup of trade wallets
        synchronized (walletLock) {
            if (Utilities.isWindows() && isWalletOpen()) {
                boolean logInfoLevel = logWalletFunctionsAtInfoLevel();
                if (logInfoLevel) log.info("Closing wallet for {} {} to create a backup on Windows", getClass().getSimpleName(), getShortId());
                closeWallet();
                doBackupWallet();
                if (isShutDownStarted) throw new IllegalStateException("Cannot reopen wallet for " + getClass().getSimpleName() + " " + getId() + " after backup because shut down is started");
                if (logInfoLevel) log.info("Reopening wallet for {} {} after backup on Windows", getClass().getSimpleName(), getShortId());
                wallet = xmrWalletService.openWallet(getWalletName(), isProxyApplied(), TRUST_DAEMON);
            } else {
                doBackupWallet();
            }
        }
    }

    private void doBackupWallet() {
        synchronized (walletLock) {
            xmrWalletService.backupWallet(getWalletName());
        }
    }

    public long getHeight() {
        return walletHeight.get();
    }

    public String getWalletName() {
        return MONERO_TRADE_WALLET_PREFIX + getShortId() + "_" + getShortUid();
    }

    public BigInteger getWalletBalance() {
        synchronized (walletLock) {
            return getWallet().getBalance();
        }
    }

    // the wallet's outputs which a deposit of the trade sent, since the buyer as taker without a deposit has none to verify
    private List<MoneroOutputWallet> getDepositOutputs() {
        List<String> depositTxHashes = Arrays.asList(getSeller().getDepositTxHash(), hasBuyerAsTakerWithoutDeposit() ? null : getBuyer().getDepositTxHash());
        List<MoneroOutputWallet> depositOutputs = new ArrayList<MoneroOutputWallet>();
        for (MoneroOutputWallet output : getWallet().getOutputs()) {
            if (output.getTx().getHash() != null && depositTxHashes.contains(output.getTx().getHash())) depositOutputs.add(output);
        }
        return depositOutputs;
    }

    // anyone who knows the multisig address can send to it, so funds beyond the deposits are not part of the trade
    private BigInteger limitToDeposits(BigInteger walletAmount) {
        BigInteger deposits = BigInteger.ZERO;
        for (MoneroOutputWallet depositOutput : getDepositOutputs()) deposits = deposits.add(depositOutput.getAmount());
        return deposits.signum() == 0 ? walletAmount : walletAmount.min(deposits);
    }

    // The wallet needs a multisig import while any of its outputs lacks one, including an output which no deposit sent.
    // A payout spends the deposits, whose outputs have a known key image once imported.
    private boolean isMultisigImportNeededForDeposits() {
        synchronized (walletLock) {
            if (!getWallet().isMultisigImportNeeded()) return false;
            for (MoneroOutputWallet depositOutput : getDepositOutputs()) {
                if (depositOutput.getKeyImage() == null) return true; // an output of a deposit still needs the import
            }
            return false;
        }
    }

    public void verifyDaemonConnection() {
        if (!Boolean.TRUE.equals(xmrConnectionService.isConnected())) throw new RuntimeException("Connection service is not connected to a Monero node");
    }

    public boolean isWalletConnectedToDaemon() {
        synchronized (walletLock) {
            try {
                if (wallet == null) return false;
                return wallet.isConnectedToDaemon();
            } catch (Exception e) {
                return false;
            }
        }
    }

    public boolean isIdling() {
        if (pollNormalStartTimeMs != null) return false;
        if (!walletExistsNoSync()) return false;
        if (isPayoutUnlocked()) return true;
        if (isPayoutPublished()) return false;
        if (isArbitrator() && isDepositsConfirmed()) return true;
        if (!isDepositsUnlocked()) return false;
        if ((isSeller() && isCancelAgreed()) || (isBuyer() && isCancelSigned())) return false; // the cancel payout may be published at any time
        if (isPaymentReceived() || isDisputeClosed()) return false;
        if (isBuyer() && !isDepositsFinalized()) return false;
        if (isSeller()) {
            if (!isPaymentSent()) return true;
            if (!isDepositsFinalized()) return false;
        }
        if (!isArbitrator() && (isPaymentReceived() || isDisputeClosed())) return false;
        return true;
    }

    public boolean isSyncedWithinTolerance() {
        synchronized (walletLock) {
            if (!xmrConnectionService.isSyncedWithinTolerance()) return false;
            Long targetHeight = xmrConnectionService.getTargetHeight();
            if (targetHeight == null) return false;
            if (targetHeight - 1 - walletHeight.get() <= 3) return true; // synced if within 3 blocks of target height
            return false;
        }
    }

    public void pollWalletNormallyForMs(long pollNormalDuration) {
        pollNormalStartTimeMs = System.currentTimeMillis();

        // override wallet poll period
        setPollPeriodMs(xmrConnectionService.getRefreshPeriodMs(), false);

        // reset wallet poll period after duration 
        new Thread(() -> {
            HavenoUtils.waitFor(pollNormalDuration);
            Long pollNormalStartTimeMsCopy = pollNormalStartTimeMs; // copy to avoid race condition
            if (pollNormalStartTimeMsCopy == null) return;
            if (!isShutDown && System.currentTimeMillis() >= pollNormalStartTimeMsCopy + pollNormalDuration) {
                pollNormalStartTimeMs = null;
                updatePollPeriod();
            }
        }).start();
    }

    // TODO: checking error strings isn't robust, but the library doesn't provide a way to check if multisig hex is invalid. throw IllegalArgumentException from library on invalid multisig hex?
    private boolean isInvalidImportError(String errMsg) {
        return errMsg.contains("Failed to parse hex") || errMsg.contains("Multisig info is for a different account");
    }

    private boolean isRefusedImportError(String errMsg) {
        for (String refusedImportError : REFUSED_IMPORT_ERRORS) if (errMsg.contains(refusedImportError)) return true;
        return false;
    }

    public void changeWalletPassword(String newPassword) {
        synchronized (walletLock) {
            if (!walletExists()) return;
            try {
                xmrWalletService.changeWalletPassword(getWalletName(), wallet, newPassword, TRUST_DAEMON);
            } catch (Throwable e) {
                // retain healthy handles when the service rejected the change before attempting a write
                if (xmrWalletService.isPasswordRecoveryRequired()) wallet = null;
                throw e;
            }
        }
    }

    @Override
    public void requestSaveWalletIfElapsedTime() {
        if (!isTimeElapsedForSave()) return;
        ThreadUtils.submitToPool(() -> { // TODO: do not submit save request if one is already submitted
            synchronized (walletLock) {
                if (walletExists()) saveWalletIfElapsedTime();
            }
        });
    }

    private void requestSaveWallet() {
        ThreadUtils.submitToPool(() -> {
            synchronized (walletLock) {
                if (walletExists()) saveWallet();
            }
        });
    }

    @Override
    protected void saveWalletNoSync() {
        if (!walletExistsNoSync()) {
            log.warn("Cannot save wallet for {} {} because it does not exist", getClass().getSimpleName(), getShortId());
            return;
        }
        if (wallet == null) return; // nothing to save if not open, e.g. closed while idling, and throwing would mask in-flight exceptions from finally blocks
        wallet.save();
        lastSaveTimeMs = System.currentTimeMillis();
    }

    private boolean isWalletOpen() {
        synchronized (walletLock) {
            return wallet != null;
        }
    }

    private void closeWallet() {
        synchronized (walletLock) {
            if (wallet == null) return; // already closed
            String closeLogMsg = "Closing wallet for " + getClass().getSimpleName() + " " + getId();
            boolean logInfoLevel = logWalletFunctionsAtInfoLevel();
            if (logInfoLevel) log.info(closeLogMsg);
            else log.debug(closeLogMsg);
            MoneroWallet walletRef = wallet;
            wallet = null; // nullify wallet before closing so state is updated for error handling
            xmrWalletService.closeWallet(walletRef, true);
        }
    }

    private void restartWallet() {
        synchronized (walletLock) {
            closeWallet();
            getWallet();
        }
    }

    private void forceCloseWallet() {
        forceCloseWallet(true);
    }

    private void forceCloseWallet(boolean logWarningLevel) {
        if (wallet != null) {
            String logMsg = "Force closing wallet for " + getClass().getSimpleName() + " " + getId();
            if (logWarningLevel) log.warn(logMsg);
            else log.info(logMsg);
            MoneroWallet walletRef = wallet;
            wallet = null; // nullify wallet before force closing so state is updated for error handling
            try {
                xmrWalletService.forceCloseWallet(walletRef, walletRef.getPath());
            } catch (Exception e) {
                log.warn("Error force closing wallet for {} {}: {}", getClass().getSimpleName(), getId(), e.getMessage());
            }
        }
    }

    private void forceRestartTradeWallet() {
        forceCloseWallet();
        getWallet();
    }

    public void deleteWallet() {
        synchronized (walletLock) {
            if (walletExists()) {

                // retain wallet after payout is finalized until it reaches the deletion threshold, then it is deleted by a periodic sweep
                if (shouldRetainWallet()) {
                    log.info("Retaining trade wallet for {} {} until finalized payout reaches {} blocks", getClass().getSimpleName(), getId(), NUM_BLOCKS_PAYOUT_DELETED);
                    forceCloseWallet(false);
                    return;
                }

                try {

                    // check wallet state if deposit requested and payout not finalized
                    if (isDepositRequested() && !isPayoutFinalized()) {

                        // ensure wallet is initialized
                        boolean syncedWallet = false;
                        if (wallet == null) {
                            log.warn("Wallet is not initialized for {} {}, opening", getClass().getSimpleName(), getId());
                            getWallet();
                            updateWallet();
                            syncedWallet = true;
                        }
    
                        // sync wallet if deposit requested
                        if (!syncedWallet) {
                            log.warn("Syncing wallet on deletion for trade {} {}, syncing", getClass().getSimpleName(), getId());
                            updateWallet();
                            syncedWallet = true;
                        }
    
                        // check if deposits published
                        if (isDepositsPublished() && !isPayoutFinalized()) {
                            throw new IllegalStateException("Refusing to delete wallet for " + getClass().getSimpleName() + " " + getId() + " because the deposit txs have been published but payout tx has not finalized");
                        }
    
                        // check for balance
                        if (wallet.getBalance().compareTo(BigInteger.ZERO) > 0) {
                            rescanSpent(true);
                            if (wallet.getBalance().compareTo(BigInteger.ZERO) > 0) {
                                if (isBuyer()) {
                                    processBuyerPayout(payoutTxId); // process payout to main wallet
                                    log.warn("Trade wallet for " + getClass().getSimpleName() + " " + getId() + " has a balance of " + wallet.getBalance() + ", but payout tx " + payoutTxId + " is verified, so proceeding to delete wallet");
                                } else {
                                    throw new IllegalStateException("Refusing to delete wallet for " + getClass().getSimpleName() + " " + getId() + " because it has a balance of " + wallet.getBalance());
                                }
                            }
                        }
                    }

                    // force close wallet without warning
                    forceCloseWallet(false);

                    // retain a backup unless the payout is finalized, since the local state which justifies deletion could be wrong
                    if (!isPayoutFinalized()) {
                        log.info("Deleting wallet and retaining backup for {} {}", getClass().getSimpleName(), getId());
                        xmrWalletService.deleteWalletAndRetainBackup(getWalletName());
                    } else {
                        log.info("Deleting wallet and backups for {} {}", getClass().getSimpleName(), getId());
                        xmrWalletService.deleteWallet(getWalletName());
                        xmrWalletService.deleteWalletBackups(getWalletName());
                    }
                } catch (Exception e) {
                    log.warn("Error deleting wallet for {} {}: {}\n", getClass().getSimpleName(), getId(), e.getMessage(), e);
                    prependErrorMessage(e.getMessage());
                    processModel.getTradeManager().getNotificationService().sendErrorNotification("Error", e.getMessage());
                }
            } else {
                log.warn("Multisig wallet to delete for trade {} does not exist", getId());
            }
        }
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // PROTOCOL API
    ///////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Create a contract based on the current state.
     *
     * @param trade is the trade to create the contract from
     * @return the contract
     */
    public Contract createContract() {
        boolean isBuyerMakerAndSellerTaker = getOffer().getDirection() == OfferDirection.BUY;
        Contract contract = new Contract(
                getOffer().getOfferPayload(),
                checkNotNull(getAmount()).longValueExact(),
                getPrice().getValue(),
                (isBuyerMakerAndSellerTaker ? getMaker() : getTaker()).getNodeAddress(), // buyer node address // TODO (woodser): use maker and taker node address instead of buyer and seller node address for consistency
                (isBuyerMakerAndSellerTaker ? getTaker() : getMaker()).getNodeAddress(), // seller node address
                getArbitrator().getNodeAddress(),
                isBuyerMakerAndSellerTaker,
                this instanceof MakerTrade ? processModel.getAccountId() : getMaker().getAccountId(), // maker account id
                this instanceof TakerTrade ? processModel.getAccountId() : getTaker().getAccountId(), // taker account id
                checkNotNull(this instanceof MakerTrade ? getMaker().getPaymentAccountPayload().getPaymentMethodId() : getOffer().getOfferPayload().getPaymentMethodId()),
                checkNotNull(this instanceof TakerTrade ? getTaker().getPaymentAccountPayload().getPaymentMethodId() : getTaker().getPaymentMethodId()),
                this instanceof MakerTrade ? getMaker().getPaymentAccountPayload().getHash() : getMaker().getPaymentAccountPayloadHash(),
                this instanceof TakerTrade ? getTaker().getPaymentAccountPayload().getHash() : getTaker().getPaymentAccountPayloadHash(),
                getMaker().getPubKeyRing(),
                getTaker().getPubKeyRing(),
                this instanceof MakerTrade ? xmrWalletService.getAddressEntry(getId(), XmrAddressEntry.Context.TRADE_PAYOUT).get().getAddressString() : getMaker().getPayoutAddressString(), // maker payout address
                this instanceof TakerTrade ? xmrWalletService.getAddressEntry(getId(), XmrAddressEntry.Context.TRADE_PAYOUT).get().getAddressString() : getTaker().getPayoutAddressString(), // taker payout address
                getMaker().getDepositTxHash(),
                getTaker().getDepositTxHash()
        );
        if (contract.getBuyerPayoutAddressString().equals(contract.getSellerPayoutAddressString())) throw new IllegalArgumentException("Buyer and seller payout addresses must not be equal");
        return contract;
    }

    public void updateWallet() {
        updateWalletAux(true, true, true);
    }

    public MoneroTxWallet createTx(MoneroTxConfig txConfig) {
        synchronized (walletLock) {
            if (getWallet() == null) throw new IllegalStateException("Cannot create transaction for trade wallet because it doesn't exist for " + getClass().getSimpleName() + " " + getId());
            synchronized (HavenoUtils.getWalletFunctionLock()) {
                MoneroTxWallet tx = wallet.createTx(txConfig);
                exportMultisigHex();
                return tx;
            }
        }
    }

    public void exportMultisigHex() {
        synchronized (walletLock) {
            log.info("Exporting multisig info for {} {}", getClass().getSimpleName(), getShortId());
            if (getWallet() == null) throw new IllegalStateException("Cannot export multisig hex for trade wallet because it doesn't exist for " + getClass().getSimpleName() + " " + getId());
            getSelf().setUpdatedMultisigHex(wallet.exportMultisigHex());
            saveWallet();
        }
    }

    public void scheduleImportMultisigHex() {
        processModel.setImportMultisigHexScheduled(true);
        requestPersistence();
    }

    private String getMultisigHexRole(String multisigHex) {
        if (multisigHex.equals(getArbitrator().getUpdatedMultisigHex())) return "arbitrator";
        if (multisigHex.equals(getBuyer().getUpdatedMultisigHex())) return "buyer";
        if (multisigHex.equals(getSeller().getUpdatedMultisigHex())) return "seller";
        throw new IllegalArgumentException("Multisig hex does not belong to any peer");
    }

    /**
     * Create the payout tx.
     *
     * @return the payout tx when the trade is successfully completed
     */
    public MoneroTxWallet createPayoutTx() {
        return createPayoutTx(false);
    }

    /**
     * Create the payout tx which cancels the trade by returning each trader's deposit.
     */
    public MoneroTxWallet createCancelPayoutTx() {
        return createPayoutTx(true);
    }

    private MoneroTxWallet createPayoutTx(boolean isCancel) {

        // check connection to monero daemon
        verifyDaemonConnection();

        // create payout tx
        synchronized (walletLock) {
            synchronized (HavenoUtils.getWalletFunctionLock()) {

                // import multisig hex if needed
                importMultisigHexIfNeeded();

                // create payout tx
                for (int i = 0; i < TradeProtocol.MAX_ATTEMPTS; i++) {
                    MoneroRpcConnection sourceConnection = xmrConnectionService.getConnection();
                    try {
                        MoneroTxWallet unsignedPayoutTx = doCreatePayoutTx(isCancel);
                        log.info("Done creating unsigned payout tx for {} {}", getClass().getSimpleName(), getShortId());
                        return unsignedPayoutTx;
                    } catch (IllegalArgumentException | IllegalStateException e) {
                        throw e;
                    } catch (Throwable e) {
                        handleWalletError(e, false, true, sourceConnection, i + 1);
                        if (isPayoutPublished()) throw new RuntimeException("Cannot create payout tx for " + getClass().getSimpleName() + " " + getShortId() + " because payout tx is already published");
                        log.warn("Failed to create payout tx, tradeId={}, attempt={}/{}, error={}", getShortId(), i + 1, TradeProtocol.MAX_ATTEMPTS, e.getMessage());
                        if (i == TradeProtocol.MAX_ATTEMPTS - 1) throw e;
                        HavenoUtils.waitFor(TradeProtocol.REPROCESS_DELAY_MS); // wait before retrying
                    }
                }
                throw new RuntimeException("Failed to create payout tx but did not throw for " + getClass().getSimpleName() + " " + getId() + ". That should never happen.");
            }
        }
    }

    private MoneroTxWallet doCreatePayoutTx(boolean isCancel) {

        // check if multisig import needed
        if (isMultisigImportNeededForDeposits()) throw new IllegalStateException("Cannot create payout tx because multisig import is needed for " + getClass().getSimpleName() + " " + getShortId());

        // recover if missing wallet data
        recoverIfMissingWalletData();
        if (!isCancel && !hasValidDepositAmounts()) throw new IllegalStateException("Invalid deposit amounts for trade " + getId());

        // gather info
        String sellerPayoutAddress = getSeller().getPayoutAddressString();
        String buyerPayoutAddress = getBuyer().getPayoutAddressString();
        Preconditions.checkNotNull(sellerPayoutAddress, "Seller payout address must not be null");
        Preconditions.checkNotNull(buyerPayoutAddress, "Buyer payout address must not be null");
        BigInteger sellerDepositAmount = getSeller().getDepositTx().getIncomingAmount();
        BigInteger buyerDepositAmount = hasBuyerAsTakerWithoutDeposit() ? BigInteger.ZERO : getBuyer().getDepositTx().getIncomingAmount();
        BigInteger tradeAmount = isCancel ? BigInteger.ZERO : getAmount(); // the trade amount stays with the seller on cancel
        BigInteger buyerPayoutAmount = buyerDepositAmount.add(tradeAmount);
        BigInteger sellerPayoutAmount = sellerDepositAmount.subtract(tradeAmount);

        // create payout tx
        MoneroTxWallet payoutTx;
        try {
            payoutTx = createTx(new MoneroTxConfig()
                .setAccountIndex(0)
                .addDestination(buyerPayoutAddress, buyerPayoutAmount)
                .addDestination(sellerPayoutAddress, sellerPayoutAmount)
                .setSubtractFeeFrom(0, 1) // split tx fee
                .setRelay(false)
                .setPriority(XmrWalletService.PROTOCOL_FEE_PRIORITY));
        } catch (Exception e) {
            if (HavenoUtils.isMultisigError(e)) throw new IllegalStateException(e);
            else throw e;
        }

        // update state unless canceling, which the peer has yet to agree to
        if (isCancel) return payoutTx;
        BigInteger payoutTxFeeSplit = payoutTx.getFee().divide(BigInteger.valueOf(2));
        getBuyer().setPayoutTxFee(payoutTxFeeSplit);
        getBuyer().setPayoutAmount(HavenoUtils.getDestination(buyerPayoutAddress, payoutTx).getAmount());
        getSeller().setPayoutTxFee(payoutTxFeeSplit);
        getSeller().setPayoutAmount(HavenoUtils.getDestination(sellerPayoutAddress, payoutTx).getAmount());
        return payoutTx;
    }

    // true when the unsigned payout tx pays the dispute result's amounts, so a revised ruling is not sent with a prior
    // ruling's tx; a decode failure propagates so the caller aborts rather than creating a conflicting tx
    public boolean isDisputePayoutTxFor(String unsignedPayoutTxHex, DisputeResult disputeResult) {
        synchronized (walletLock) {
            MoneroTxSet txSet = getWallet().describeTxSet(new MoneroTxSet().setMultisigTxHex(unsignedPayoutTxHex));
            if (txSet.getTxs() == null || txSet.getTxs().size() != 1) return false;
            MoneroTxWallet payoutTx = txSet.getTxs().get(0);
            BigInteger buyerAmount = BigInteger.ZERO;
            BigInteger sellerAmount = BigInteger.ZERO;
            if (payoutTx.getOutgoingTransfer() != null && payoutTx.getOutgoingTransfer().getDestinations() != null) {
                for (MoneroDestination destination : payoutTx.getOutgoingTransfer().getDestinations()) {
                    if (destination.getAddress().equals(getContract().getBuyerPayoutAddressString())) buyerAmount = buyerAmount.add(destination.getAmount());
                    else if (destination.getAddress().equals(getContract().getSellerPayoutAddressString())) sellerAmount = sellerAmount.add(destination.getAmount());
                }
            }
            BigInteger[] buyerSellerPayoutTxFee = getBuyerSellerPayoutTxFee(disputeResult, payoutTx.getFee());
            return buyerAmount.equals(disputeResult.getBuyerPayoutAmountBeforeCost().subtract(buyerSellerPayoutTxFee[0]))
                    && sellerAmount.equals(disputeResult.getSellerPayoutAmountBeforeCost().subtract(buyerSellerPayoutTxFee[1]));
        }
    }

    public MoneroTxWallet createDisputePayoutTx(Contract contract, DisputeResult disputeResult, boolean updateState) {
        synchronized (walletLock) {

            // update wallet
            updateWallet();

            // recover if missing wallet data
            recoverIfMissingWalletData();

            // check if payout tx already published
            String alreadyPublishedMsg = "Cannot create dispute payout tx because payout tx is already published for trade " + getId();
            if (isPayoutPublished()) throw new RuntimeException(alreadyPublishedMsg);

            // create unsigned dispute payout tx
            if (updateState) log.info("Creating unsigned dispute payout tx for trade {}", getId());
            try {

                // trade wallet must be synced
                if (isMultisigImportNeededForDeposits()) throw new RuntimeException("Arbitrator's wallet needs updated multisig hex to create payout tx which means a trader must have already broadcast the payout tx for trade " + getId());

                // check amounts
                if (disputeResult.getBuyerPayoutAmountBeforeCost().compareTo(BigInteger.ZERO) < 0) throw new RuntimeException("Buyer payout cannot be negative");
                if (disputeResult.getSellerPayoutAmountBeforeCost().compareTo(BigInteger.ZERO) < 0) throw new RuntimeException("Seller payout cannot be negative");
                if (disputeResult.getBuyerPayoutAmountBeforeCost().add(disputeResult.getSellerPayoutAmountBeforeCost()).compareTo(getWallet().getUnlockedBalance()) > 0) {
                    throw new RuntimeException("The payout amounts are more than the wallet's unlocked balance, unlocked balance=" + getWallet().getUnlockedBalance() + " vs " + disputeResult.getBuyerPayoutAmountBeforeCost() + " + " + disputeResult.getSellerPayoutAmountBeforeCost() + " = " + (disputeResult.getBuyerPayoutAmountBeforeCost().add(disputeResult.getSellerPayoutAmountBeforeCost())));
                }

                // create dispute payout tx config
                MoneroTxConfig txConfig = new MoneroTxConfig().setAccountIndex(0);
                String buyerPayoutAddress = contract.isBuyerMakerAndSellerTaker() ? contract.getMakerPayoutAddressString() : contract.getTakerPayoutAddressString();
                String sellerPayoutAddress = contract.isBuyerMakerAndSellerTaker() ? contract.getTakerPayoutAddressString() : contract.getMakerPayoutAddressString();
                txConfig.setPriority(XmrWalletService.PROTOCOL_FEE_PRIORITY);
                if (disputeResult.getBuyerPayoutAmountBeforeCost().compareTo(BigInteger.ZERO) > 0) txConfig.addDestination(buyerPayoutAddress, disputeResult.getBuyerPayoutAmountBeforeCost());
                if (disputeResult.getSellerPayoutAmountBeforeCost().compareTo(BigInteger.ZERO) > 0) txConfig.addDestination(sellerPayoutAddress, disputeResult.getSellerPayoutAmountBeforeCost());

                // configure who pays mining fee
                BigInteger loserPayoutAmount = disputeResult.getWinner() == Winner.BUYER ? disputeResult.getSellerPayoutAmountBeforeCost() : disputeResult.getBuyerPayoutAmountBeforeCost();
                if (loserPayoutAmount.equals(BigInteger.ZERO)) txConfig.setSubtractFeeFrom(0); // winner pays fee if loser gets 0
                else {
                    switch (disputeResult.getSubtractFeeFrom()) {
                        case BUYER_AND_SELLER:
                            txConfig.setSubtractFeeFrom(0, 1);
                            break;
                        case BUYER_ONLY:
                            txConfig.setSubtractFeeFrom(0);
                            break;
                        case SELLER_ONLY:
                            txConfig.setSubtractFeeFrom(1);
                            break;
                    }
                }

                // create dispute payout tx
                MoneroTxWallet payoutTx = createDisputePayoutTx(txConfig);

                // update trade state
                if (updateState) {
                    getProcessModel().setUnsignedPayoutTx(payoutTx);
                    setPayoutTx(payoutTx);
                    if (getBuyer().getUpdatedMultisigHex() != null) getBuyer().setUnsignedPayoutTxHex(payoutTx.getTxSet().getMultisigTxHex());
                    if (getSeller().getUpdatedMultisigHex() != null) getSeller().setUnsignedPayoutTxHex(payoutTx.getTxSet().getMultisigTxHex());
                }
                requestPersistence();
                return payoutTx;
            } catch (Exception e) {
                updateWallet();
                if (isPayoutPublished()) throw new IllegalStateException(alreadyPublishedMsg);
                throw e;
            } catch (AssertionError e) { // tx creation throws assertion error with invalid config
                updateWallet();
                if (isPayoutPublished()) throw new IllegalStateException(alreadyPublishedMsg);
                throw new RuntimeException(e);
            }
        }
    }

    private MoneroTxWallet createDisputePayoutTx(MoneroTxConfig txConfig) {
        synchronized (walletLock) {
            if (getWallet() == null) throw new IllegalStateException("Cannot create dispute payout tx for trade wallet because it doesn't exist for " + getClass().getSimpleName() + " " + getId());
            synchronized (HavenoUtils.getWalletFunctionLock()) {
                for (int i = 0; i < TradeProtocol.MAX_ATTEMPTS; i++) {
                    MoneroRpcConnection sourceConnection = xmrConnectionService.getConnection();
                    try {
                        if (isMultisigImportNeededForDeposits()) throw new IllegalStateException("Cannot create dispute payout tx because multisig import is needed for " + getClass().getSimpleName() + " " + getShortId());
                        return createTx(txConfig);
                    } catch (IllegalArgumentException | IllegalStateException e) {
                        throw e;
                    } catch (Exception e) {
                        if (HavenoUtils.isMultisigError(e)) throw new IllegalStateException(e);
                        if (e.getMessage().contains("not possible")) throw new IllegalArgumentException("Loser payout is too small to cover the mining fee");
                        handleWalletError(e, false, true, sourceConnection, i + 1);
                        if (isPayoutPublished()) break;
                        log.warn("Failed to create dispute payout tx, tradeId={}, attempt={}/{}, error={}", getShortId(), i + 1, TradeProtocol.MAX_ATTEMPTS, e.getMessage());
                        if (i == TradeProtocol.MAX_ATTEMPTS - 1) throw e;
                        HavenoUtils.waitFor(TradeProtocol.REPROCESS_DELAY_MS); // wait before retrying
                    }
                }
                throw new RuntimeException("Failed to create dispute payout tx but did not throw for " + getClass().getSimpleName() + " " + getId() + ". That should never happen.");
            }
        }
    }

    /**
     * Process a payout tx.
     *
     * @param payoutTxHex is the payout tx hex to verify
     * @param sign signs the payout tx if true
     * @param publish publishes the signed payout tx if true
     */
    public void processPayoutTx(String payoutTxHex, boolean sign, boolean publish) {
        processPayoutTx(payoutTxHex, sign, publish, false);
    }

    /**
     * Verify, sign and publish the seller's payout tx which cancels the trade by returning each trader's deposit.
     */
    public void processCancelPayoutTx(String payoutTxHex) {
        processPayoutTx(payoutTxHex, true, true, true);
    }

    private void processPayoutTx(String payoutTxHex, boolean sign, boolean publish, boolean isCancel) {
        synchronized (walletLock) {
            synchronized (HavenoUtils.getWalletFunctionLock()) {
                for (int i = 0; i < TradeProtocol.MAX_ATTEMPTS; i++) {
                    MoneroRpcConnection sourceConnection = xmrConnectionService.getConnection();
                    try {
                        doProcessPayoutTx(payoutTxHex, sign, publish, isCancel);
                        break;
                    } catch (IllegalArgumentException | IllegalStateException e) {
                        throw e;
                    } catch (Exception e) {
                        handleWalletError(e, false, true, sourceConnection, i + 1);
                        if (isPayoutPublished()) break;
                        log.warn("Failed to process payout tx, tradeId={}, attempt={}/{}, error={}", getShortId(), i + 1, TradeProtocol.MAX_ATTEMPTS, e.getMessage(), e);
                        if (i == TradeProtocol.MAX_ATTEMPTS - 1) throw e;
                        HavenoUtils.waitFor(TradeProtocol.REPROCESS_DELAY_MS); // wait before retrying
                    } finally {
                        saveWallet();
                        persistNow(null);
                    }
                }
            }
        }
    }

    private void doProcessPayoutTx(String payoutTxHex, boolean sign, boolean publish, boolean isCancel) {
        log.info("Processing payout tx for {} {}", getClass().getSimpleName(), getId());

        // recover if missing wallet data
        recoverIfMissingWalletData();
        if (!isCancel && !hasValidDepositAmounts()) throw new IllegalStateException("Invalid deposit amounts for trade " + getId());

        // gather relevant info
        getWallet();
        Contract contract = getContract();
        BigInteger sellerDepositAmount = getSeller().getDepositTx().getIncomingAmount();
        BigInteger buyerDepositAmount = hasBuyerAsTakerWithoutDeposit() ? BigInteger.ZERO : getBuyer().getDepositTx().getIncomingAmount();
        BigInteger tradeAmount = isCancel ? BigInteger.ZERO : getAmount(); // the trade amount stays with the seller on cancel

        // describe payout tx
        MoneroTxSet describedTxSet = wallet.describeTxSet(new MoneroTxSet().setMultisigTxHex(payoutTxHex));
        if (describedTxSet.getTxs() == null || describedTxSet.getTxs().size() != 1) throw new IllegalArgumentException("Bad payout tx"); // TODO (woodser): test nack
        MoneroTxWallet payoutTx = describedTxSet.getTxs().get(0);
        if (payoutTxId == null) setPayoutTx(payoutTx); // update payout tx if id currently unknown

        // verify payout tx has exactly 2 destinations
        if (payoutTx.getOutgoingTransfer() == null || payoutTx.getOutgoingTransfer().getDestinations() == null || payoutTx.getOutgoingTransfer().getDestinations().size() != 2) throw new IllegalArgumentException("Payout tx does not have exactly two destinations");

        // get buyer and seller destinations (order not preserved)
        boolean buyerFirst = payoutTx.getOutgoingTransfer().getDestinations().get(0).getAddress().equals(contract.getBuyerPayoutAddressString());
        MoneroDestination buyerPayoutDestination = payoutTx.getOutgoingTransfer().getDestinations().get(buyerFirst ? 0 : 1);
        MoneroDestination sellerPayoutDestination = payoutTx.getOutgoingTransfer().getDestinations().get(buyerFirst ? 1 : 0);

        // verify payout addresses
        if (!buyerPayoutDestination.getAddress().equals(contract.getBuyerPayoutAddressString())) throw new IllegalArgumentException("Buyer payout address does not match contract");
        if (!sellerPayoutDestination.getAddress().equals(contract.getSellerPayoutAddressString())) throw new IllegalArgumentException("Seller payout address does not match contract");

        // each trader receives their deposit amount +/- trade amount, less half the tx fee
        BigInteger txFeeSplit = payoutTx.getFee().divide(BigInteger.valueOf(2));
        BigInteger expectedBuyerPayout = buyerDepositAmount.add(tradeAmount).subtract(txFeeSplit);
        BigInteger expectedSellerPayout = sellerDepositAmount.subtract(tradeAmount).subtract(txFeeSplit);
        verifyPayoutTx(payoutTx, buyerPayoutDestination.getAmount(), sellerPayoutDestination.getAmount(), expectedBuyerPayout, expectedSellerPayout);

        // update payout tx
        setPayoutTx(payoutTx);

        // check connection
        boolean hadSignedPayoutTxHex = getSignedPayoutTxHex(isCancel) != null;
        boolean doSign = sign && !hadSignedPayoutTxHex;
        if (doSign || publish) verifyDaemonConnection();

        // handle tx signing
        if (doSign) {

            // sign tx
            String signedPayoutTxHex;
            try {
                MoneroMultisigSignResult result = wallet.signMultisigTxHex(payoutTxHex);
                if (result.getSignedMultisigTxHex() == null) throw new IllegalArgumentException("Error signing payout tx, signed multisig hex is null");
                signedPayoutTxHex = result.getSignedMultisigTxHex();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }

            // verify miner fee is within tolerance unless outdated offer version, which does not apply to a cancel
            if (isCancel || getOffer().getOfferPayload().getProtocolVersion() >= 2) {

                // verify fee is within tolerance of estimate from tx weight, else recreate payout tx to estimate fee
                if (payoutTx.getWeight() != null) {
                    HavenoUtils.verifyMinerFee(xmrWalletService.getFeeEstimate(payoutTx.getWeight()), payoutTx.getFee());
                } else {
                    log.info("Creating fee estimate tx for {} {}", getClass().getSimpleName(), getShortId());
                    saveWallet(); // save wallet before creating fee estimate tx
                    MoneroTxWallet feeEstimateTx = createPayoutTx(isCancel);
                    HavenoUtils.verifyMinerFee(feeEstimateTx.getFee(), payoutTx.getFee());
                }
                log.info("Payout tx fee is within tolerance for {} {}", getClass().getSimpleName(), getShortId());
            }

            // set signed payout tx hex
            setSignedPayoutTxHex(signedPayoutTxHex, isCancel);

            // describe result
            describedTxSet = wallet.describeMultisigTxSet(getSignedPayoutTxHex(isCancel));
            payoutTx = describedTxSet.getTxs().get(0);
            setPayoutTx(payoutTx);
        } else if (!sign) {
            setSignedPayoutTxHex(payoutTxHex, isCancel); // record verified signed payout tx hex before publishing
        }

        // save trade state, durably before publishing a cancel payout since the buyer cannot mark the payment sent after
        saveWallet();
        if (isCancel) {
            try {
                processModel.getTradeManager().persistNowAndWait();
            } catch (Exception e) {
                throw new IllegalStateException("Failed to persist signed cancel payout", e);
            }
        } else requestPersistence();

        // submit payout tx
        boolean doPublish = publish && !isPayoutPublished();
        if (doPublish) {
            try {
                List<String> payoutTxIds = wallet.submitMultisigTxHex(getSignedPayoutTxHex(isCancel));
                payoutTxId = payoutTxIds.get(0);
                setPayoutStatePublished();
            } catch (Exception e) {
                if (!isPayoutPublished()) {
                    // a cancel which reached the daemon keeps its hex, since the daemon could still publish it, and is submitted again
                    boolean isRejectedCancel = isCancel && HavenoUtils.isTransactionRejected(e);
                    if (!isRejectedCancel && (HavenoUtils.isTransactionRejected(e) || HavenoUtils.isMultisigError(e))) {
                        if (!hadSignedPayoutTxHex) setSignedPayoutTxHex(null, isCancel); // clear hex recorded this call
                        throw new IllegalArgumentException(e);
                    }
                    throw new RuntimeException("Failed to submit payout tx for " + getClass().getSimpleName() + " " + getId() + ", error=" + e.getMessage(), e);
                }
            }
        }
    }

    // the buyer's signed cancel payout tx is kept apart, so no other payout can publish it
    private String getSignedPayoutTxHex(boolean isCancel) {
        return isCancel ? getBuyer().getCancelPayoutTxHex() : getPayoutTxHex();
    }

    private void setSignedPayoutTxHex(String signedPayoutTxHex, boolean isCancel) {
        if (isCancel) getBuyer().setCancelPayoutTxHex(signedPayoutTxHex);
        else setPayoutTxHex(signedPayoutTxHex);
    }

    public void processDisputePayoutTx() {
        synchronized (walletLock) {
            synchronized (HavenoUtils.getWalletFunctionLock()) {
                for (int i = 0; i < TradeProtocol.MAX_ATTEMPTS; i++) {
                    MoneroRpcConnection sourceConnection = xmrConnectionService.getConnection();
                    try {
                        doProcessDisputePayoutTx();
                        break;
                    } catch (IllegalArgumentException | IllegalStateException e) {
                        throw e;
                    } catch (Exception e) {
                        handleWalletError(e, false, true, sourceConnection, i + 1);
                        if (isPayoutPublished()) break;
                        log.warn("Failed to process dispute payout tx, tradeId={}, attempt={}/{}, error={}", getShortId(), i + 1, TradeProtocol.MAX_ATTEMPTS, e.getMessage(), e);
                        if (i == TradeProtocol.MAX_ATTEMPTS - 1) throw e;
                        HavenoUtils.waitFor(TradeProtocol.REPROCESS_DELAY_MS); // wait before retrying
                    } finally {
                        saveWallet();
                        persistNow(null);
                    }
                }
            }
        }
    }

    private MoneroTxSet doProcessDisputePayoutTx() {
        log.info("Processing dispute payout tx for {} {}", getClass().getSimpleName(), getId());

        // recover if missing wallet data
        recoverIfMissingWalletData();

        // gather trade info
        getWallet();
        Optional<Dispute> disputeOptional = HavenoUtils.arbitrationManager.findDispute(getId());
        if (!disputeOptional.isPresent()) throw new IllegalArgumentException("Trader has no dispute when signing dispute payout tx. This should never happen. TradeId = " + getId());
        Dispute dispute = disputeOptional.get();
        Contract contract = getContract();
        if (!contract.equals(dispute.getContract())) throw new IllegalArgumentException("Dispute contract does not match trade contract for trade " + getId());
        DisputeResult disputeResult = dispute.getDisputeResultProperty().get();
        String unsignedPayoutTxHex = getArbitrator().getDisputeClosedMessage().getUnsignedPayoutTxHex();

        // Offer offer = checkNotNull(trade.getOffer(), "offer must not be null");
        // BigInteger sellerDepositAmount = wallet.getTx(trade instanceof MakerTrade ? trade.getMaker().getDepositTxHash() : trade.getTaker().getDepositTxHash()).getIncomingAmount();   // TODO (woodser): use contract instead of trade to get deposit tx ids when contract has deposit tx ids
        // BigInteger buyerDepositAmount = wallet.getTx(trade instanceof MakerTrade ? trade.getTaker().getDepositTxHash() : trade.getMaker().getDepositTxHash()).getIncomingAmount();
        // BigInteger tradeAmount = BigInteger.valueOf(contract.getTradeAmount().value).multiply(ParsingUtils.XMR_SATOSHI_MULTIPLIER);

        // parse arbitrator-signed payout tx
        MoneroTxSet disputeTxSet = wallet.describeTxSet(new MoneroTxSet().setMultisigTxHex(unsignedPayoutTxHex));
        if (disputeTxSet.getTxs() == null || disputeTxSet.getTxs().size() != 1) throw new IllegalArgumentException("Bad arbitrator-signed payout tx");  // TODO (woodser): nack
        MoneroTxWallet arbitratorSignedPayoutTx = disputeTxSet.getTxs().get(0);

        // verify payout tx has 1 or 2 destinations
        int numDestinations = arbitratorSignedPayoutTx.getOutgoingTransfer() == null || arbitratorSignedPayoutTx.getOutgoingTransfer().getDestinations() == null ? 0 : arbitratorSignedPayoutTx.getOutgoingTransfer().getDestinations().size();
        if (numDestinations != 1 && numDestinations != 2) throw new IllegalArgumentException("Buyer-signed payout tx does not have 1 or 2 destinations");

        // get buyer and seller destinations (order not preserved)
        List<MoneroDestination> destinations = arbitratorSignedPayoutTx.getOutgoingTransfer().getDestinations();
        boolean buyerFirst = destinations.get(0).getAddress().equals(contract.getBuyerPayoutAddressString());
        MoneroDestination buyerPayoutDestination = buyerFirst ? destinations.get(0) : numDestinations == 2 ? destinations.get(1) : null;
        MoneroDestination sellerPayoutDestination = buyerFirst ? (numDestinations == 2 ? destinations.get(1) : null) : destinations.get(0);

        // verify payout addresses
        if (buyerPayoutDestination != null && !buyerPayoutDestination.getAddress().equals(contract.getBuyerPayoutAddressString())) throw new IllegalArgumentException("Buyer payout address does not match contract");
        if (sellerPayoutDestination != null && !sellerPayoutDestination.getAddress().equals(contract.getSellerPayoutAddressString())) throw new IllegalArgumentException("Seller payout address does not match contract");

        // get actual payout amounts
        BigInteger actualBuyerAmount = buyerPayoutDestination == null ? BigInteger.ZERO : buyerPayoutDestination.getAmount();
        BigInteger actualSellerAmount = sellerPayoutDestination == null ? BigInteger.ZERO : sellerPayoutDestination.getAmount();

        // each trader receives their dispute payout amount, less their share of the tx fee
        BigInteger[] buyerSellerPayoutTxFee = getBuyerSellerPayoutTxFee(disputeResult, arbitratorSignedPayoutTx.getFee());
        BigInteger expectedBuyerAmount = disputeResult.getBuyerPayoutAmountBeforeCost().subtract(buyerSellerPayoutTxFee[0]);
        BigInteger expectedSellerAmount = disputeResult.getSellerPayoutAmountBeforeCost().subtract(buyerSellerPayoutTxFee[1]);
        verifyPayoutTx(arbitratorSignedPayoutTx, actualBuyerAmount, actualSellerAmount, expectedBuyerAmount, expectedSellerAmount);

        // check daemon connection
        verifyDaemonConnection();

        // sign arbitrator-signed payout tx
        if (getPayoutTxHex() == null) {
            try {
                log.info("Signing dispute payout tx for {} {}", getClass().getSimpleName(), getShortId());
                MoneroMultisigSignResult result = wallet.signMultisigTxHex(unsignedPayoutTxHex);
                if (result.getSignedMultisigTxHex() == null) throw new RuntimeException("Error signing arbitrator-signed payout tx");
                String signedMultisigTxHex = result.getSignedMultisigTxHex();
                disputeTxSet.setMultisigTxHex(signedMultisigTxHex);
                setPayoutTxHex(signedMultisigTxHex);
                HavenoUtils.arbitrationManager.requestPersistence(this); // TODO: no need to update disputes so far?
            } catch (Exception e) {
                throw new IllegalStateException(e.getMessage());
            }

            // verify miner fee is within tolerance of estimate from tx weight, else recreate payout tx to estimate fee
            if (arbitratorSignedPayoutTx.getWeight() != null) {
                HavenoUtils.verifyMinerFee(xmrWalletService.getFeeEstimate(arbitratorSignedPayoutTx.getWeight()), arbitratorSignedPayoutTx.getFee());
                log.info("Dispute payout tx fee is within tolerance for {} {}", getClass().getSimpleName(), getShortId());
            } else {
                MoneroTxWallet feeEstimateTx = null;
                try {
                    log.info("Creating dispute fee estimate tx for {} {}", getClass().getSimpleName(), getShortId());
                    feeEstimateTx = createDisputePayoutTx(contract, disputeResult, false);
                } catch (Exception e) {
                    if (isPayoutPublished()) log.warn("Payout tx already published for {} {}, skipping fee verification", getClass().getSimpleName(), getShortId());
                    else throw new RuntimeException("Could not recreate dispute payout tx to verify fee: " + e.getMessage(), e);
                }
                if (feeEstimateTx != null) {
                    HavenoUtils.verifyMinerFee(feeEstimateTx.getFee(), arbitratorSignedPayoutTx.getFee());
                    log.info("Dispute payout tx fee is within tolerance for {} {}", getClass().getSimpleName(), getShortId());
                }
            }
        } else {
            log.warn("Payout tx already signed for {} {}, skipping signing", getClass().getSimpleName(), getShortId());
            disputeTxSet.setMultisigTxHex(getPayoutTxHex());
        }

        // submit fully signed payout tx to the network
        for (int i = 0; i < TradeProtocol.MAX_ATTEMPTS; i++) {
            MoneroRpcConnection sourceConnection = xmrConnectionService.getConnection();
            try {
                List<String> txHashes = wallet.submitMultisigTxHex(disputeTxSet.getMultisigTxHex());
                disputeTxSet.getTxs().get(0).setHash(txHashes.get(0)); // manually update hash which is known after signed
                break;
            } catch (Exception e) {
                if (isPayoutPublished()) return null;
                if (HavenoUtils.isMultisigError(e)) throw new IllegalArgumentException(e);
                log.warn("Failed to submit dispute payout tx, tradeId={}, attempt={}/{}, error={}", getShortId(), i + 1, TradeProtocol.MAX_ATTEMPTS, e.getMessage());
                if (i == TradeProtocol.MAX_ATTEMPTS - 1) throw e;
                if (getXmrConnectionService().isConnected()) requestConnectionSwitchSynchronous(sourceConnection);
                HavenoUtils.waitFor(TradeProtocol.REPROCESS_DELAY_MS); // wait before retrying
            }
        }

        // update state
        setPayoutTx(disputeTxSet.getTxs().get(0));
        setPayoutState(Trade.PayoutState.PAYOUT_PUBLISHED);
        dispute.setDisputePayoutTxId(disputeTxSet.getTxs().get(0).getHash());
        HavenoUtils.arbitrationManager.requestPersistence(this);
        return disputeTxSet;
    }

    private void verifyPayoutTx(MoneroTxWallet payoutTx, BigInteger buyerAmount, BigInteger sellerAmount, BigInteger expectedBuyerAmount, BigInteger expectedSellerAmount) {

        // verify tx is not time-locked
        if (!BigInteger.ZERO.equals(payoutTx.getUnlockTime())) throw new IllegalArgumentException("Payout tx unlock time must be 0");

        // verify any change returns to the multisig wallet
        BigInteger change = payoutTx.getChangeAmount();
        if (!change.equals(BigInteger.ZERO)) {
            log.warn("Dust left in multisig wallet for {} {}: {}", getClass().getSimpleName(), getId(), change);
            if (!payoutTx.getChangeAddress().equals(wallet.getPrimaryAddress())) throw new IllegalArgumentException("Change address is not multisig wallet's primary address");
        }

        // verify sum of outputs = destination amounts + change amount
        if (!payoutTx.getOutputSum().equals(buyerAmount.add(sellerAmount).add(change))) throw new IllegalArgumentException("Sum of outputs != destination amounts + change amount");

        // verify tx releases the deposits to the traders, leaving at most dust in the multisig
        BigInteger leftInMultisig = limitToDeposits(wallet.getUnlockedBalance()).subtract(buyerAmount).subtract(sellerAmount).subtract(payoutTx.getFee());
        if (leftInMultisig.compareTo(MAX_PAYOUT_TX_CHANGE) > 0) throw new IllegalArgumentException("Payout tx does not release the multisig balance, " + leftInMultisig + " left exceeds dust limit " + MAX_PAYOUT_TX_CHANGE);

        // verify each trader's payout amount
        if (!buyerAmount.equals(expectedBuyerAmount)) throw new IllegalArgumentException("Unexpected buyer payout: " + expectedBuyerAmount + " vs " + buyerAmount);
        if (!sellerAmount.equals(expectedSellerAmount)) throw new IllegalArgumentException("Unexpected seller payout: " + expectedSellerAmount + " vs " + sellerAmount);
    }

    private static BigInteger[] getBuyerSellerPayoutTxFee(DisputeResult disputeResult, BigInteger payoutTxFee) {
        boolean isBuyerWinner = disputeResult.getWinner() == Winner.BUYER;
        BigInteger loserAmount = isBuyerWinner ? disputeResult.getSellerPayoutAmountBeforeCost() : disputeResult.getBuyerPayoutAmountBeforeCost();
        if (loserAmount.equals(BigInteger.ZERO)) {
            BigInteger buyerPayoutTxFee = isBuyerWinner ? payoutTxFee : BigInteger.ZERO;
            BigInteger sellerPayoutTxFee = isBuyerWinner ? BigInteger.ZERO : payoutTxFee;
            return new BigInteger[] { buyerPayoutTxFee, sellerPayoutTxFee };
        } else {
            switch (disputeResult.getSubtractFeeFrom()) {
                case BUYER_AND_SELLER:
                    BigInteger payoutTxFeeSplit = payoutTxFee.divide(BigInteger.valueOf(2));
                    return new BigInteger[] { payoutTxFeeSplit, payoutTxFeeSplit };
                case BUYER_ONLY:
                    return new BigInteger[] { payoutTxFee, BigInteger.ZERO };
                case SELLER_ONLY:
                    return new BigInteger[] { BigInteger.ZERO, payoutTxFee };
                default:
                    throw new RuntimeException("Unsupported subtract fee from: " + disputeResult.getSubtractFeeFrom());
            }
        }
    }

    /**
     * In case there's a problem observing the payout tx (e.g. due to stale multisig state),
     * peers can communicate the payout tx id.
     * 
     * @param payoutTxId is the payout tx id to process
     */
    public void processBuyerPayout(String payoutTxId) {
        if (payoutTxId == null) throw new IllegalArgumentException("Payout tx id cannot be null");
        if (!isBuyer()) throw new IllegalStateException("Only buyer can process buyer payout tx for " + getClass().getSimpleName() + " " + getShortId());

        // poll the main wallet until the seller's published payout tx is seen (allow time to propagate)
        log.warn("Processing payout tx for {} {} by polling main wallet", getClass().getSimpleName(), getShortId());
        MoneroTxWallet payoutTx = null;
        for (int i = 0; i < TradeProtocol.MAX_ATTEMPTS; i++) {
            try {
                xmrWalletService.doPollWallet();
            } catch (Exception e) {
                // use default error handling
            }
            payoutTx = xmrWalletService.getTx(payoutTxId);
            if (payoutTx != null || isPayoutPublished()) break;
            if (i < TradeProtocol.MAX_ATTEMPTS - 1) HavenoUtils.waitFor(TradeProtocol.REPROCESS_DELAY_MS); // wait for tx to propagate before retrying
        }

        // done if payout observed as published, else fail if still not found
        if (payoutTx == null) {
            if (isPayoutPublished()) return;
            throw new IllegalStateException("Payout tx id " + payoutTxId + " not found for " + getClass().getSimpleName() + " " + getId());
        }
        if (payoutTx.isFailed()) throw new IllegalStateException("Payout tx " + payoutTxId + " is failed for " + getClass().getSimpleName() + " " + getId());

        // verify amount credited to this trade's buyer payout address (a unique per-trade subaddress),
        // binding the tx to this trade so a coincident equal-amount payout of another trade cannot match
        BigInteger txFeeSplit = payoutTx.getFee().divide(BigInteger.valueOf(2));
        BigInteger expectedAmount = getBuyer().getSecurityDeposit().add(getAmount()).subtract(txFeeSplit);
        String buyerPayoutAddress = getContract().getBuyerPayoutAddressString();
        BigInteger incomingAmount = BigInteger.ZERO;
        if (payoutTx.getIncomingTransfers() != null) {
            for (MoneroIncomingTransfer transfer : payoutTx.getIncomingTransfers()) {
                if (buyerPayoutAddress.equals(transfer.getAddress())) incomingAmount = incomingAmount.add(transfer.getAmount());
            }
        }
        if (!incomingAmount.equals(expectedAmount)) throw new IllegalStateException("Payout tx " + payoutTxId + " does not credit the buyer payout address the deposit amount + trade amount - 1/2 tx fee, " + incomingAmount + " vs " + expectedAmount + " for " + getClass().getSimpleName() + " " + getId());

        // update payout tx
        setPayoutTx(payoutTx);
    }

    /**
     * Decrypt the peer's payment account payload using the given key.
     *
     * @param paymentAccountKey is the key to decrypt the payment account payload
     */
    public void decryptPeerPaymentAccountPayload(byte[] paymentAccountKey) {
        try {

            // decrypt payment account payload
            getTradePeer().setPaymentAccountKey(paymentAccountKey);
            SecretKey sk = Encryption.getSecretKeyFromBytes(getTradePeer().getPaymentAccountKey());
            byte[] encryptedPaymentAccountPayload = getTradePeer().getEncryptedPaymentAccountPayload();
            byte[] decryptedPaymentAccountPayload = AuthenticatedEncryption.isEnvelope(encryptedPaymentAccountPayload)
                    ? AuthenticatedEncryption.decrypt(encryptedPaymentAccountPayload, sk, "payment-account")
                    : Encryption.decrypt(encryptedPaymentAccountPayload, sk);
            CoreNetworkProtoResolver resolver = new CoreNetworkProtoResolver(Clock.systemDefaultZone()); // TODO: reuse resolver from elsewhere?
            PaymentAccountPayload paymentAccountPayload = resolver.fromProto(protobuf.PaymentAccountPayload.parseFrom(decryptedPaymentAccountPayload));

            // verify payment account payload is for the offer's custom payment method, if it has one
            checkPeerPaymentAccountPayload(paymentAccountPayload, getOffer());

            // verify hash of payment account payload
            byte[] peerPaymentAccountPayloadHash = this instanceof MakerTrade ? getContract().getTakerPaymentAccountPayloadHash() : getContract().getMakerPaymentAccountPayloadHash();
            HavenoUtils.verifyPaymentAccountPayloadHash(paymentAccountPayload, peerPaymentAccountPayloadHash, "peer");

            // verify payment method of payment account payload, which the hash does not bind to the contract
            String peerPaymentMethodId = this instanceof MakerTrade ? getContract().getTakerPaymentMethodId() : getContract().getMakerPaymentMethodId();
            if (!peerPaymentMethodId.equals(paymentAccountPayload.getPaymentMethodId())) {
                throw new IllegalArgumentException("Payment method of peer's payment account payload does not match contract, expected=" + peerPaymentMethodId + ", actual=" + paymentAccountPayload.getPaymentMethodId());
            }

            // bind the payload type to the method, including retired methods supported by the factory
            PaymentAccount peerPaymentAccount = PaymentAccountFactory.getPaymentAccount(PaymentMethod.getDummyPaymentMethod(peerPaymentMethodId));
            peerPaymentAccount.init();
            if (!peerPaymentAccount.getPaymentAccountPayload().getClass().equals(paymentAccountPayload.getClass())) {
                throw new IllegalArgumentException("Type of peer's payment account payload does not match contract payment method " + peerPaymentMethodId);
            }

            // set payment account payload
            getTradePeer().setPaymentAccountPayload(paymentAccountPayload);
            processModel.getPaymentAccountDecryptedProperty().set(true);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Nullable
    public MoneroTxWallet getTakerDepositTx() {
        return getTaker().getDepositTx();
    }

    @Nullable
    public MoneroTxWallet getMakerDepositTx() {
        return getMaker().getDepositTx();
    }

    public Long getNumDepositConfirmations() {
        MoneroTxWallet makerDepositTx = getMakerDepositTx();
        MoneroTxWallet takerDepositTx = getTakerDepositTx();
        if (makerDepositTx == null || (takerDepositTx == null && !hasBuyerAsTakerWithoutDeposit())) return null;
        if (Boolean.TRUE.equals(makerDepositTx.isFailed()) || (takerDepositTx != null && Boolean.TRUE.equals(takerDepositTx.isFailed()))) return null;
        if (makerDepositTx.getHeight() == null || (takerDepositTx != null && takerDepositTx.getHeight() == null)) return null;
        return hasBuyerAsTakerWithoutDeposit() ? makerDepositTx.getNumConfirmations() : Math.min(makerDepositTx.getNumConfirmations(), takerDepositTx.getNumConfirmations());
    }

    private Long getDepositsConfirmedHeight() {
        MoneroTxWallet makerDepositTx = getMakerDepositTx();
        MoneroTxWallet takerDepositTx = getTakerDepositTx();
        if (makerDepositTx == null || (takerDepositTx == null && !hasBuyerAsTakerWithoutDeposit())) return null;
        if (Boolean.TRUE.equals(makerDepositTx.isFailed()) || (takerDepositTx != null && Boolean.TRUE.equals(takerDepositTx.isFailed()))) return null;
        if (makerDepositTx.getHeight() == null || (takerDepositTx != null && takerDepositTx.getHeight() == null)) return null;
        return Math.max(makerDepositTx.getHeight(), hasBuyerAsTakerWithoutDeposit() ? 0l : takerDepositTx.getHeight());
    }

    private Long getDepositsFinalizedHeight() {
        Long depositsConfirmedHeight = getDepositsConfirmedHeight();
        if (depositsConfirmedHeight == null) return null;
        return depositsConfirmedHeight + NUM_BLOCKS_DEPOSITS_FINALIZED - 1;
    }

    public void addAndPersistChatMessage(ChatMessage chatMessage) {
        synchronized (chatMessages) {
            if (!chatMessages.contains(chatMessage)) {
                chatMessages.add(chatMessage);
            } else {
                log.error("Trade ChatMessage already exists");
            }
        }
    }

    public boolean removeAllChatMessages() {
        synchronized (chatMessages) {
            if (chatMessages.size() > 0) {
                chatMessages.clear();
                return true;
            }
            return false;
        }
    }

    public boolean mediationResultAppliedPenaltyToSeller() {
        // If mediated payout is same or more then normal payout we enable otherwise a penalty was applied
        // by mediators and we keep the confirm disabled to avoid that the seller can complete the trade
        // without the penalty.
        long payoutAmountFromMediation = processModel.getSellerPayoutAmountFromMediation();
        long normalPayoutAmount = getSeller().getSecurityDeposit().longValueExact();
        return payoutAmountFromMediation < normalPayoutAmount;
    }

    public void clearAndShutDown() {

        // unregister p2p message listener immediately
        removeDecryptedDirectMessageListener();
        
        // clear process data and shut down trade
        ThreadUtils.execute(() -> {
            if (clearProcessData()) requestPersistence(); // routes to the closed-trades log if closed
            onShutDownStarted();
            ThreadUtils.submitToPool(() -> { // run off trade thread
                try {
                    shutDown();
                } catch (Throwable t) {
                    log.warn("Error shutting down trade {} {}: {}\n", getClass().getSimpleName(), getId(), t.getMessage(), t);
                    throw t;
                }
            });
        }, getId());
    }

    // TODO: The full clear and shut down routine is heavy for active trades. This avoids that overhead and avoids submitting tasks per trade if not initialized.
    private void clearAndShutDownBeforeInitialized() {
        if (isShutDown) return; // ignore if already shut down
        onShutDownStarted();
        if (clearProcessData()) requestPersistence(); // routes to the closed-trades log if closed
        onShutDownStarted();
        removeDecryptedDirectMessageListener();
        xmrConnectionService.removeConnectionListener(this);
        ThreadUtils.shutDown(getId());
        ThreadUtils.shutDown(getTradeEventThreadId());
        stopProtocolTimeout();
        isShutDown = true;
    }

    /**
     * Clears process data (trade wallet and peer tx/message fields) once the trade is finished.
     *
     * @return true if it cleared this call, so callers can persist the cleared state.
     */
    private boolean clearProcessData() {

        // delete trade wallet
        boolean changed;
        synchronized (walletLock) {
            if (!walletExists()) return false; // done if already cleared
            deleteWallet();
            changed = !walletExists();
        }

        // TODO: clear other process data
        if (isPayoutFinalized() || processModel.isPaymentReceivedMessagesAcked()) {
            changed |= getPayoutTxHex() != null;
            setPayoutTxHex(null);
        }
        for (TradePeer peer : getAllPeers()) {
            changed |= peer.getUpdatedMultisigHex() != null || peer.getDisputeClosedMessage() != null
                    || peer.getPaymentSentMessage() != null || peer.getDepositTxHex() != null || peer.getDepositTxKey() != null;
            peer.setUpdatedMultisigHex(null);
            peer.setDisputeClosedMessage(null);
            peer.setPaymentSentMessage(null);
            peer.setDepositTxHex(null);
            peer.setDepositTxKey(null);
            changed |= peer.getCancelPayoutTxHex() != null || peer.getCancelTradeMessage() != null;
            peer.setCancelPayoutTxHex(null);
            peer.setCancelTradeMessage(null);
            if (peer.isPaymentReceivedMessageAckedOrNacked() || isPayoutFinalized()) {
                changed |= peer.getUnsignedPayoutTxHex() != null;
                peer.setUnsignedPayoutTxHex(null);
            }
            if (peer.isPaymentReceivedMessageAckedOrNacked()) {
                changed |= peer.getPaymentReceivedMessage() != null;
                peer.setPaymentReceivedMessage(null);
            }
        }
        return changed;
    }

    private void removeDecryptedDirectMessageListener() {
        if (getProcessModel() == null || getProcessModel().getProvider() == null || getProcessModel().getP2PService() == null) return;
        getProcessModel().getP2PService().removeDecryptedDirectMessageListener(getProtocol());
    }

    /**
     * Clears any sensitive data still held by this trade.
     *
     * @return true if anything changed, so callers persist only changed trades.
     */
    public boolean maybeClearSensitiveData() {
        String change = "";
        if (contract != null && contract.maybeClearSensitiveData()) {
            change += "contract;";
        }
        if (processModel != null && processModel.maybeClearSensitiveData()) {
            change += "processModel;";
        }
        if (contractAsJson != null) {
            String edited = Contract.sanitizeContractAsJson(contractAsJson);
            if (!edited.equals(contractAsJson)) {
                contractAsJson = edited;
                change += "contractAsJson;";
            }
        }
        if (removeAllChatMessages()) {
            change += "chat messages;";
        }
        if (change.length() > 0) {
            log.info("Cleared sensitive data from {} of {} {}", change, getClass().getSimpleName(), getShortId());
        }
        return change.length() > 0;
    }

    public void onShutDownStarted() {
        if (!isShutDownStarted) {
            if (wallet != null) log.info("Preparing to shut down {} {}", getClass().getSimpleName(), getId());
            isShutDownStarted = true;
            stopPolling();
        }
    }

    public void shutDown() {
        if (isShutDown) return; // ignore if already shut down
        onShutDownStarted();
        boolean isUnlockedAndDeleted = isPayoutUnlocked() && !walletExistsNoSync(); // previous versions deleted wallet after payout unlocked
        if (!isPayoutFinalized() && !isUnlockedAndDeleted) log.info("Shutting down {} {}", getClass().getSimpleName(), getId());

        // unregister listeners
        removeDecryptedDirectMessageListener();
        xmrConnectionService.removeConnectionListener(this);

        // create task to shut down trade
        Runnable shutDownTask = () -> {

            // repeatedly acquire lock to clear tasks
            for (int i = 0; i < 20; i++) {
                synchronized (getLock()) {
                    HavenoUtils.waitFor(10);
                }
            }

            // shut down trade threads, unless superseded since their executors are keyed by trade id and shared with the new trade
            isShutDown = true;
            if (!superseded) {
                List<Runnable> shutDownThreads = new ArrayList<>();
                shutDownThreads.add(() -> ThreadUtils.shutDown(getId()));
                shutDownThreads.add(() -> ThreadUtils.shutDown(getTradeEventThreadId()));
                ThreadUtils.awaitTasks(shutDownThreads);
            }
            stopProtocolTimeout();
            isInitialized = false;

            // close trade wallet, force close if syncing
            stopPolling();
            if (isSyncing()) forceCloseWallet(false);
            else {
                try {
                    closeWallet();
                } catch (Exception e) {
                    // warning will be logged for main wallet, so skip logging here
                    //log.warn("Error closing monero-wallet-rpc subprocess for {} {}: {}. Was Haveno stopped manually with ctrl+c?", getClass().getSimpleName(), getId(), e.getMessage());
                }
            }
        };

        // shut down trade with timeout
        try {
            ThreadUtils.awaitTask(shutDownTask, SHUTDOWN_TIMEOUT_MS);
        } catch (Exception e) {
            log.warn("Error shutting down {} {}: {}\n", getClass().getSimpleName(), getId(), e.getMessage(), e);

            // force close wallet
            forceCloseWallet();
        }

        // de-initialize
        if (idleBlockPoller != null) {
            xmrWalletService.removeWalletListener(idleBlockPoller);
            idleBlockPoller = null;
        }
        UserThread.execute(() -> {
            if (tradeStateSubscription != null) tradeStateSubscription.unsubscribe();
            if (tradePhaseSubscription != null) tradePhaseSubscription.unsubscribe();
            if (payoutStateSubscription != null) payoutStateSubscription.unsubscribe();
            if (disputeStateSubscription != null) disputeStateSubscription.unsubscribe();
        });
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Trade error cleanup
    ///////////////////////////////////////////////////////////////////////////////////////////

    public void onProtocolInitializationError() {

        // check if deposits published
        if (isDepositsPublished()) {
            restoreDepositsPublishedTrade();
            return;
        }

        // remove immediately if deposit not requested, else schedule retries below
        if (!isDepositRequested()) {
            if (removeTradeOnError()) return;
        }

        // remove immediately on deposit request nack if deposit txs verified unpublished, since they are only relayed on ack
        if (isDepositRequestFailed() && !(this instanceof ArbitratorTrade)) {
            try {
                if (!hasPublishedDepositTx()) {
                    if (removeTradeOnError()) return;
                } else {
                    log.warn("Deposit tx published for {} {} despite deposit request nack, scheduling error handling", getClass().getSimpleName(), getShortId());
                }
            } catch (Exception e) {
                log.warn("Could not verify deposit txs unpublished for {} {} on deposit request nack, scheduling error handling: {}", getClass().getSimpleName(), getShortId(), e.getMessage());
            }
        }

        // wallet deletion can discover deposits while syncing
        if (isDepositsPublished()) {
            restoreDepositsPublishedTrade();
            return;
        }

        // done if wallet already deleted
        if (!walletExists()) {
            removeTradeOnError();
            return;
        }

        // set error height
        if (processModel.getTradeProtocolErrorHeight() == 0) {
            log.warn("Scheduling to remove trade if unfunded for {} {} from height {}", getClass().getSimpleName(), getId(), xmrConnectionService.getTargetHeight());
            processModel.setTradeProtocolErrorHeight(xmrConnectionService.getTargetHeight() - 1); // height denotes scheduled error handling
        }

        // move to failed trades
        processModel.getTradeManager().onMoveInvalidTradeToFailedTrades(this);
        requestPersistence();

        // listen for deposits published to restore trade
        protocolErrorStateSubscription = EasyBind.subscribe(stateProperty(), state -> {
            if (isDepositsPublished()) {
                restoreDepositsPublishedTrade();
                if (protocolErrorStateSubscription != null) {    // unsubscribe
                    protocolErrorStateSubscription.unsubscribe();
                    protocolErrorStateSubscription = null;
                }
            }
        });

        // listen for block confirmations to remove trade
        long startTime = System.currentTimeMillis();
        protocolErrorHeightSubscription = EasyBind.subscribe(walletHeight, lastWalletHeight -> {
            if (isShutDownStarted || isDepositsPublished()) return;
            if (lastWalletHeight.longValue() < processModel.getTradeProtocolErrorHeight() + DELETE_AFTER_NUM_BLOCKS) return;
            if (System.currentTimeMillis() - startTime < DELETE_AFTER_MS) return;

            // remove on trade thread
            ThreadUtils.execute(() -> {
                try {

                    // skip if shut down started or superseded while queued
                    if (isShutDownStarted || superseded) return;

                    // remove trade and wallet if no deposit tx published
                    if (!hasPublishedDepositTx()) {
                        log.warn("Deleting {} {} after protocol error", getClass().getSimpleName(), getId());
                        if (this instanceof ArbitratorTrade && (getMaker().getReserveTxHash() != null || getTaker().getReserveTxHash() != null)) {
                            processModel.getTradeManager().onMoveInvalidTradeToFailedTrades(this); // arbitrator retains trades with reserved funds for analysis and penalty
                            deleteWallet();
                            onShutDownStarted();
                            ThreadUtils.submitToPool(() -> shutDown()); // run off thread
                        } else {
                            if (!removeTradeOnError()) return;
                        }
                    } else if (!isPayoutPublished()) {

                        // set error if wallet may be partially funded
                        String errorMessage = "Refusing to delete " + getClass().getSimpleName() + " " + getId() + " after protocol error because its wallet might be funded";
                        prependErrorMessage(errorMessage);
                        log.warn(errorMessage);
                    }

                    // unsubscribe
                    if (protocolErrorHeightSubscription != null) {
                        protocolErrorHeightSubscription.unsubscribe();
                        protocolErrorHeightSubscription = null;
                    }
                } catch (Exception e) {
                    log.warn("Error during protocol error handling for {} {}: {}", getClass().getSimpleName(), getId(), e.getMessage(), e);
                }
            }, getId());
        });
    }

    public boolean isProtocolErrorHandlingScheduled() {
        return processModel.getTradeProtocolErrorHeight() > 0;
    }

    // marks this trade superseded by a new trade for the same id, stopping message processing and scheduled error handling
    public void onSuperseded() {
        superseded = true;
        removeDecryptedDirectMessageListener();
        if (protocolErrorStateSubscription != null) {
            protocolErrorStateSubscription.unsubscribe();
            protocolErrorStateSubscription = null;
        }
        if (protocolErrorHeightSubscription != null) {
            protocolErrorHeightSubscription.unsubscribe();
            protocolErrorHeightSubscription = null;
        }
    }

    // completes scheduled protocol error cleanup early if the deposit txs are verified unpublished,
    // so the wallet is deleted now and the trade is not re-initialized on restart
    public void maybeCompleteProtocolErrorCleanup() {
        if (!isProtocolErrorHandlingScheduled()) return;
        if (hasPublishedDepositTx()) return;
        deleteWallet();
        if (walletExists()) return;
        processModel.setTradeProtocolErrorHeight(0);
        requestPersistence();
    }

    // checks the daemon directly since the trade state is not authoritative after errors
    private boolean hasPublishedDepositTx() {
        List<String> txHashes = new ArrayList<>();
        if (getMaker().getDepositTxHash() != null) txHashes.add(getMaker().getDepositTxHash());
        if (getTaker().getDepositTxHash() != null) txHashes.add(getTaker().getDepositTxHash());
        return !txHashes.isEmpty() && !xmrConnectionService.getTxs(txHashes).isEmpty();
    }

    private void restoreDepositsPublishedTrade() {

        // close open offer
        if (this instanceof MakerTrade && processModel.getOpenOfferManager().getOpenOffer(getId()).isPresent()) {
            log.info("Closing open offer because {} {} was restored after protocol error", getClass().getSimpleName(), getShortId());
            processModel.getOpenOfferManager().closeSpentOffer(checkNotNull(getOffer()));
        }

        // re-freeze outputs
        xmrWalletService.freezeOutputs(getSelf().getReserveTxKeyImages());

        // restore trade from failed trades
        processModel.getTradeManager().onMoveFailedTradeToPendingTrades(this);
    }

    private boolean removeTradeOnError() {
        synchronized (removeTradeOnErrorLock) {

            // skip if shutting down, superseded, or this instance is no longer tracked
            if (isShutDownStarted || superseded || !processModel.getTradeManager().hasTradeInstance(this)) return true;
            log.warn("removeTradeOnError() for {} {}, state={}", getClass().getSimpleName(), getShortId(), getState());

            // force close wallet in case stuck, then delete before releasing its reservations
            forceCloseWallet(false);
            deleteWallet();
            if (isShutDownStarted || superseded || !processModel.getTradeManager().hasTradeInstance(this)) return true;
            if (walletExists()) {
                log.warn("Retaining {} {} after protocol error because its wallet could not be deleted", getClass().getSimpleName(), getShortId());
                return false;
            }

            // unreserve taker's key images
            if (this instanceof TakerTrade) {
                ThreadUtils.submitToPool(() -> {
                    xmrWalletService.thawOutputs(getSelf().getReserveTxKeyImages());
                });
            }

            // unreserve maker's open offer
            Optional<OpenOffer> openOffer = processModel.getOpenOfferManager().getOpenOffer(this.getId());
            if (this instanceof MakerTrade && openOffer.isPresent()) {
                processModel.getOpenOfferManager().unreserveOpenOffer(openOffer.get());
            }

            // clear and shut down trade
            clearAndShutDown();

            // unregister trade
            processModel.getTradeManager().unregisterTrade(this);

            // retry spent-input cleanup after releasing ownership, preserving any new trade reservation
            if (this instanceof MakerTrade && openOffer.isPresent()) {
                processModel.getOpenOfferManager().removeOpenOfferIfSpent(openOffer.get());
            }
            return true;
        }
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Model implementation
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Override
    public void onComplete() {
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Abstract
    ///////////////////////////////////////////////////////////////////////////////////////////

    public abstract BigInteger getPayoutAmountBeforeCost();

    public abstract boolean confirmPermitted();


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Setters
    ///////////////////////////////////////////////////////////////////////////////////////////

    public void addInitProgressStep() {
        startProtocolTimeout();
        initProgress = Math.min(1.0, (double) ++initStep / TOTAL_INIT_STEPS);
        //if (this instanceof TakerTrade) log.warn("Init step count: " + initStep); // log init step count for taker trades in order to update total steps
        UserThread.execute(() -> initProgressProperty.set(initProgress));
    }

    public void startProtocolTimeout() {
        getProtocol().startTimeout(TradeProtocol.TRADE_STEP_TIMEOUT_SECONDS);
    }

    public void stopProtocolTimeout() {
        if (!isInitialized) return;
        TradeProtocol protocol = getProtocol();
        if (protocol == null) return;
        protocol.stopTimeout();
    }

    public void setStateIfValidTransitionTo(State newState) {
        if (state.isValidTransitionTo(newState)) {
            setState(newState);
        }
    }

    public void setState(State state) {

        // skip if no change
        if (state.ordinal() == this.state.ordinal()) return;

        // skip logging until initialized
        if (isInitialized) {
            log.info("Set new state for trade {} {}: {}", getShortId(), this.getClass().getSimpleName(), state);
        }

        // warn if reverting state
        if (state.getPhase().ordinal() < this.state.getPhase().ordinal()) {
            String message = "We got a state change to a previous phase for " + getClass().getSimpleName() + " " + getShortId() + "\n" +
                    "Old state is: " + this.state + ". New state is: " + state;
            log.warn(message);
        }

        // record when payment is first marked sent or received, excluding persisted state applied over the initial state
        if (this.state != State.PREPARATION && state.getPhase().ordinal() > this.state.getPhase().ordinal()) {
            if (state.getPhase() == Phase.PAYMENT_SENT && paymentSentDate == 0) paymentSentDate = System.currentTimeMillis();
            if (state.getPhase() == Phase.PAYMENT_RECEIVED && paymentReceivedDate == 0) paymentReceivedDate = System.currentTimeMillis();
        }

        this.state = state;

        persistNow(null);
        UserThread.execute(() -> {
            stateProperty.set(state);
            phaseProperty.set(state.getPhase());
        });

        // automatically advance unlocked state to finalized if sufficient confirmations
        if (state == State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN) {
            Long numDepositsConfirmations = getNumDepositConfirmations();
            if (numDepositsConfirmations != null && numDepositsConfirmations >= NUM_BLOCKS_DEPOSITS_FINALIZED) {
                log.info("Auto-advancing state to {} for {} {} because deposits are unlocked and have at least {} confirmations", State.DEPOSIT_TXS_FINALIZED_IN_BLOCKCHAIN, this.getClass().getSimpleName(), getShortId(), NUM_BLOCKS_DEPOSITS_FINALIZED);
                setStateDepositsFinalized();
            }
        }
    }

    public void advanceState(State state) {
        if (state.ordinal() > getState().ordinal()) setState(state);
    }

    public void setPayoutStateIfValidTransitionTo(PayoutState newPayoutState) {
        if (payoutState.isValidTransitionTo(newPayoutState)) {
            setPayoutState(newPayoutState);
        } else {
            log.warn("Payout state change is not getting applied because it would cause an invalid transition. " +
                    "Trade payout state={}, intended payout state={}", payoutState, newPayoutState);
        }
    }

    public void setPayoutState(PayoutState payoutState) {

        // skip if no change
        if (payoutState.ordinal() == this.payoutState.ordinal()) return;

        // warn if reverting state
        if (payoutState.ordinal() < this.payoutState.ordinal()) {
            log.warn("Reverting payout state from {} to {} for trade {} {}. Possible reorg?", this.payoutState, payoutState, this.getClass().getSimpleName(), getShortId());
        }

        // skip logging until initialized
        if (isInitialized) {
            log.info("Set new payout state for trade {} {}: {}", getShortId(), this.getClass().getSimpleName(), payoutState);
        }

        this.payoutState = payoutState;
        persistNow(null);
        UserThread.execute(() -> payoutStateProperty.set(payoutState));
    }

    public void setDisputeState(DisputeState disputeState) {

        // skip if no change
        if (disputeState.ordinal() == this.disputeState.ordinal()) return;

        // skip logging until initialized
        if (isInitialized) {
            log.info("Set new dispute state for trade {} {}: {}", getShortId(), this.getClass().getSimpleName(), disputeState);
        }

        // warn if reverting state
        if (disputeState.ordinal() < this.disputeState.ordinal()) {
            String message = "We got a dispute state change to a previous state (id=" + getShortId() + ").\n" +
                    "Old dispute state is: " + this.disputeState + ". New dispute state is: " + disputeState;
            log.warn(message);
        }

        this.disputeState = disputeState;
        persistNow(null);
        UserThread.execute(() -> {
            disputeStateProperty.set(disputeState);
        });
    }

    public void advanceDisputeState(DisputeState disputeState) {
        if (disputeState.ordinal() > getDisputeState().ordinal()) setDisputeState(disputeState);
    }

    public List<Dispute> getDisputes() {
        return HavenoUtils.arbitrationManager.findDisputes(getId());
    }

    public void setMediationResultState(MediationResultState mediationResultState) {
        this.mediationResultState = mediationResultState;
        mediationResultStateProperty.set(mediationResultState);
    }

    public void setRefundResultState(RefundResultState refundResultState) {
        this.refundResultState = refundResultState;
        refundResultStateProperty.set(refundResultState);
    }

    public void setPeriodState(TradePeriodState tradePeriodState) {
        this.periodState = tradePeriodState;
        UserThread.execute(() -> tradePeriodStateProperty.set(tradePeriodState));
    }

    public void setAmount(BigInteger tradeAmount) {
        this.amount = tradeAmount.longValueExact();
        getAmountProperty().set(getAmount());
        getVolumeProperty().set(getVolume());
    }

    public DisputeResult getDisputeResult() {
        if (getDisputes().isEmpty()) return null;
        return getDisputes().get(getDisputes().size() - 1).getDisputeResultProperty().get();
    }

    // amount an arbitrator's ruling paid the buyer beyond their security deposit, or null if no ruling paid out the trade
    @Nullable
    public BigInteger getArbitratedBuyerGain() {
        if (!isPayoutPublished() || isPaymentReceived()) return null; // confirmed payments take precedence, as in setPayoutTx
        DisputeResult ruling = getArbitrationRuling();
        return ruling == null ? null : ruling.getBuyerPayoutAmountBeforeCost().subtract(getBuyer().getSecurityDeposit());
    }

    @Nullable
    private DisputeResult getArbitrationRuling() {
        return getDisputes().stream() // an arbitrator's mirrored ticket can lack the ruling
                .map(dispute -> dispute.getDisputeResultProperty().get())
                .filter(result -> result != null && result.getWinner() != null) // tickets can close without a ruling
                .max(Comparator.comparing(DisputeResult::getCloseDate))
                .orElse(null);
    }

    @Nullable
    public MoneroTx getPayoutTx() {
        if (payoutTx == null && payoutTxId != null) {
            if (this instanceof ArbitratorTrade) {
                payoutTx = xmrConnectionService.getTxWithCache(payoutTxId);
            } else {
                payoutTx = xmrWalletService.getTx(payoutTxId);
                if (payoutTx == null) {
                    log.warn("Main wallet is missing payout tx for {} {}, fetching from daemon", getClass().getSimpleName(), getShortId());
                    payoutTx = xmrConnectionService.getTxWithCache(payoutTxId);
                }
            }
        }
        return payoutTx;
    }

    public void setPayoutTxFee(BigInteger payoutTxFee) {
        this.payoutTxFee = payoutTxFee.longValueExact();
    }

    public BigInteger getPayoutTxFee() {
        return BigInteger.valueOf(payoutTxFee);
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
        UserThread.execute(() -> errorMessageProperty.set(errorMessage));
    }

    public void prependErrorMessage(String errorMessage) {
        StringBuilder sb = new StringBuilder();
        sb.append(errorMessage);
        if (this.errorMessage != null && !this.errorMessage.isEmpty()) {
            sb.append("\n\n---- Previous Error -----\n\n");
            sb.append(this.errorMessage);
        }
        String appendedErrorMessage = sb.toString();
        this.errorMessage = appendedErrorMessage;
        UserThread.execute(() -> errorMessageProperty.set(appendedErrorMessage));
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Getter
    ///////////////////////////////////////////////////////////////////////////////////////////

    public boolean isArbitrator() {
        return this instanceof ArbitratorTrade;
    }

    public boolean isBuyer() {
        return getBuyer() == getSelf();
    }

    public boolean isSeller() {
        return getSeller() == getSelf();
    }

    public boolean isMaker() {
        return this instanceof MakerTrade;
    }

    public boolean isTaker() {
        return this instanceof TakerTrade;
    }

    public TradePeer getSelf() {
        if (this instanceof MakerTrade) return processModel.getMaker();
        if (this instanceof TakerTrade) return processModel.getTaker();
        if (this instanceof ArbitratorTrade) return processModel.getArbitrator();
        throw new RuntimeException("Trade is not maker, taker, or arbitrator");
    }

    public List<TradePeer> getOtherPeers() {
        List<TradePeer> peers = getAllPeers();
        if (!peers.remove(getSelf())) throw new IllegalStateException("Failed to remove self from list of peers");
        return peers;
    }

    public List<TradePeer> getAllPeers() {
        List<TradePeer> peers = new ArrayList<TradePeer>();
        peers.add(getMaker());
        peers.add(getTaker());
        peers.add(getArbitrator());
        return peers;
    }

    public TradePeer getArbitrator() {
        return processModel.getArbitrator();
    }

    public TradePeer getMaker() {
        return processModel.getMaker();
    }

    public TradePeer getTaker() {
        return processModel.getTaker();
    }

    public TradePeer getBuyer() {
        return offer.getDirection() == OfferDirection.BUY ? processModel.getMaker() : processModel.getTaker();
    }

    public TradePeer getSeller() {
        return offer.getDirection() == OfferDirection.BUY ? processModel.getTaker() : processModel.getMaker();
    }

    public TradePeer getOtherPeer(TradePeer peer) {
        List<TradePeer> peers = getAllPeers();
        if (!peers.remove(peer)) throw new IllegalArgumentException("Peer is not maker, taker, or arbitrator");
        if (!peers.remove(getSelf())) throw new IllegalStateException("Self is not maker, taker, or arbitrator");
        if (peers.size() != 1) throw new IllegalStateException("There should be exactly one other peer");
        return peers.get(0);
    }

    // get the taker if maker, maker if taker, null if arbitrator
    public TradePeer getTradePeer() {
        if (this instanceof MakerTrade) return processModel.getTaker();
        else if (this instanceof TakerTrade) return processModel.getMaker();
        else if (this instanceof ArbitratorTrade) return null;
        else throw new RuntimeException("Unknown trade type: " + getClass().getName());
    }

    // TODO (woodser): this naming convention is confusing
    public TradePeer getTradePeer(NodeAddress address) {
        if (address.equals(getMaker().getNodeAddress())) return processModel.getMaker();
        if (address.equals(getTaker().getNodeAddress())) return processModel.getTaker();
        if (address.equals(getArbitrator().getNodeAddress())) return processModel.getArbitrator();
        return null;
    }

    public TradePeer getTradePeer(PubKeyRing pubKeyRing) {
        if (getMaker() != null && getMaker().getPubKeyRing().equals(pubKeyRing)) return getMaker();
        if (getTaker() != null && getTaker().getPubKeyRing().equals(pubKeyRing)) return getTaker();
        if (getArbitrator() != null && getArbitrator().getPubKeyRing().equals(pubKeyRing)) return getArbitrator();
        return null;
    }

    // reject a trade where the same identity holds more than one role, collapsing the 2-of-3 multisig;
    // peers are authenticated by their signature key, so no two roles may share one
    public void verifyPeerIdentitiesDiffer() {
        PublicKey maker = signaturePubKeyOrNull(getMaker().getPubKeyRing());
        PublicKey taker = signaturePubKeyOrNull(getTaker().getPubKeyRing());
        PublicKey arbitrator = signaturePubKeyOrNull(getArbitrator().getPubKeyRing());
        if (maker != null && maker.equals(taker)) throw new RuntimeException("Maker and taker must have different identities");
        if (arbitrator != null && arbitrator.equals(maker)) throw new RuntimeException("Arbitrator and maker must have different identities");
        if (arbitrator != null && arbitrator.equals(taker)) throw new RuntimeException("Arbitrator and taker must have different identities");
        // dispute trader ids derive from the pub key ring hash, so the traders' key rings must not collide on it either
        if (getMaker().getPubKeyRing() != null && getTaker().getPubKeyRing() != null && getMaker().getPubKeyRing().hashCode() == getTaker().getPubKeyRing().hashCode()) throw new RuntimeException("Maker and taker must have different trader ids");
    }

    private static PublicKey signaturePubKeyOrNull(PubKeyRing pubKeyRing) {
        return pubKeyRing == null ? null : pubKeyRing.getSignaturePubKey();
    }

    public TradePeer getVerifiedTradePeer(DecryptedMessageWithPubKey message) {
        for (TradePeer peer : getAllPeers()) {
            if (peer.getPubKeyRing() != null && peer.getPubKeyRing().getSignaturePubKey().equals(message.getSignaturePubKey())) {
                return peer;
            }
        }
        return null;
    }

    public String getRole() {
        if (isBuyer()) return "Buyer";
        if (isSeller()) return "Seller";
        if (isArbitrator()) return "Arbitrator";
        throw new IllegalArgumentException("Trade is not buyer, seller, or arbitrator");
    }

    private MessageState getPaymentSentMessageState() {
        if (isPaymentReceived()) return MessageState.ACKNOWLEDGED;
        if (getSeller().getPaymentSentMessageStateProperty().get() == MessageState.ACKNOWLEDGED) return MessageState.ACKNOWLEDGED;
        if (getSeller().getPaymentSentMessageStateProperty().get() == MessageState.NACKED) return MessageState.NACKED;
        switch (state) {
            case BUYER_SENT_PAYMENT_SENT_MSG:
                return MessageState.SENT;
            case BUYER_SAW_ARRIVED_PAYMENT_SENT_MSG:
                return MessageState.ARRIVED;
            case BUYER_STORED_IN_MAILBOX_PAYMENT_SENT_MSG:
                return MessageState.STORED_IN_MAILBOX;
            case SELLER_RECEIVED_PAYMENT_SENT_MSG:
                return MessageState.ACKNOWLEDGED;
            case BUYER_SEND_FAILED_PAYMENT_SENT_MSG:
                return MessageState.FAILED;
            default:
                return null;
        }
    }

    public String getPeerRole(TradePeer peer) {
        if (peer == getBuyer()) return "Buyer";
        if (peer == getSeller()) return "Seller";
        if (peer == getArbitrator()) return "Arbitrator";
        throw new IllegalArgumentException("Peer is not buyer, seller, or arbitrator");
    }

    public Date getTakeOfferDate() {
        return new Date(takeOfferDate);
    }

    public Phase getPhase() {
        return state.getPhase();
    }

    @Nullable
    public Volume getVolume() {
        return getVolume(price);
    }

    @Nullable
    public Volume getVolume(long price) {
        try {
            if (getAmount() != null && offer != null) {
                Volume volumeByAmount = getPrice(price).getVolumeByAmount(getAmount());
                volumeByAmount = VolumeUtil.getAdjustedVolume(volumeByAmount, offer.getPaymentMethod().getId());
                return volumeByAmount;
            } else {
                return null;
            }
        } catch (Throwable ignore) {
            return null;
        }
    }

    public void maybeUpdateTradePeriod() {

        // skip if possible
        synchronized (startTimeLock) {
            if (startTime > 0) return; // already set
            if (getTakeOfferDate() == null) return; // trade not started yet
            if (!isDepositsFinalized()) return; // deposits not finalized yet
        }

        // get last finalized height of deposit txs (do not keep lock to prevent deadlock)
        Long finalizedHeight = null;
        synchronized (walletLock) {
            if (getWallet() == null) throw new RuntimeException("Cannot set start time for trade " + getId() + " because cannot get its wallet");
            finalizedHeight = getDepositsFinalizedHeight();
            if (finalizedHeight == null || finalizedHeight > xmrConnectionService.getTargetHeight() - 1) return; // TODO: isDepositsFinalized() can assume true, so skip if finalized height not reached
        }

        // set start time
        synchronized (startTimeLock) {
            if (startTime > 0) return; // already set

            // get finalized time from block timestamp
            long now = System.currentTimeMillis();
            long tradeTime = getTakeOfferDate().getTime();
            MoneroDaemon monerod = xmrWalletService.getMonerod();
            if (monerod == null) throw new RuntimeException("Cannot set start time for trade " + getId() + " because it has no connection to monerod");
            long finalizedTime = monerod.getBlockByHeight(finalizedHeight).getTimestamp() * 1000;

            // use current date if block timestamp is in future (date can be off by +/- 2 hours), otherwise use trade date
            startTime = finalizedTime > now ? now : Math.max(finalizedTime, tradeTime);

            log.debug("We set the start for the trade period to {}. Trade started at: {}. Block got mined at: {}",
                    new Date(startTime), new Date(tradeTime), new Date(finalizedTime));
        }
    }

    public long getMaxTradePeriod() {
        return getOffer().getPaymentMethod().getMaxTradePeriod();
    }

    public Date getHalfTradePeriodDate() {
        return new Date(getEffectiveStartTime() + getMaxTradePeriod() / 2);
    }

    public Date getMaxTradePeriodDate() {
        return new Date(getEffectiveStartTime() + getMaxTradePeriod());
    }

    public Date getStartDate() {
        return new Date(getEffectiveStartTime());
    }

    /**
     * Returns the effective start time for the trade period.
     * Returns the current time until the deposits are finalized.
     */
    private long getEffectiveStartTime() {
        synchronized (startTimeLock) {
            return startTime > 0 ? startTime : System.currentTimeMillis();
        }
    }

    public boolean hasFailed() {
        return errorMessage != null;
    }

    public boolean isInPreparation() {
        return getState().getPhase().ordinal() == Phase.INIT.ordinal();
    }

    public boolean isReservingMainWallet() {
        if (isArbitrator()) return false;
        return getState().ordinal() >= State.PREPARATION.ordinal() && getState().ordinal() < State.CONTRACT_SIGNATURE_REQUESTED.ordinal(); // reserve main wallet during initialization protocol until deposit tx created
    }

    public boolean isFundsLockedIn() {
        return isDepositsPublished() && !isPayoutPublished();
    }

    public boolean isDepositRequested() {
        return getState().getPhase().ordinal() >= Phase.DEPOSIT_REQUESTED.ordinal();
    }

    public boolean isDepositRequestFailed() {
        return getState() == Trade.State.PUBLISH_DEPOSIT_TX_REQUEST_FAILED;
    }

    public boolean isMissingUnlockedDepositTx () {
        if (!wasWalletPolledProperty.get()) getWallet(); // open and poll the wallet if needed
        if (!wasWalletPolledProperty.get()) throw new IllegalStateException("Cannot determine if deposit tx is missing for " + getClass().getSimpleName() + " " + getId() + " because wallet has not been polled");
        MoneroTxWallet makerDepositTx = getMakerDepositTx();
        MoneroTxWallet takerDepositTx = getTakerDepositTx();
        boolean hasUnlockedDepositTx = (makerDepositTx != null && Boolean.FALSE.equals(makerDepositTx.isLocked())) || (takerDepositTx != null && Boolean.FALSE.equals(takerDepositTx.isLocked()));
        if (!hasUnlockedDepositTx) return false;
        boolean hasMissingDepositTx = (makerDepositTx == null || !makerDepositTx.isConfirmed()) || (!hasBuyerAsTakerWithoutDeposit() && (takerDepositTx == null || !takerDepositTx.isConfirmed()));
        return hasMissingDepositTx;
    }

    public boolean isDepositsPublished() {
        if (isDepositRequestFailed()) return false;
        return getState().getPhase().ordinal() >= Phase.DEPOSITS_PUBLISHED.ordinal() && getMaker().getDepositTxHash() != null && (getTaker().getDepositTxHash() != null || hasBuyerAsTakerWithoutDeposit());
    }

    public boolean isDepositsSeen() {
        return isDepositsPublished() && getState().ordinal() >= State.DEPOSIT_TXS_SEEN_IN_NETWORK.ordinal();
    }

    public boolean isDepositsUnseen() {
        if (!isDepositsSeen()) return false;
        if (!wasWalletPolledProperty.get()) getWallet(); // open and poll the wallet if needed
        if (!wasWalletPolledProperty.get()) throw new IllegalStateException("Cannot determine if deposit tx is missing for " + getClass().getSimpleName() + " " + getId() + " because wallet has not been polled");
        return getMakerDepositTx() == null || (!hasBuyerAsTakerWithoutDeposit() && getTakerDepositTx() == null);
    }

    public boolean isDepositsConfirmed() {
        return isDepositsPublished() && getState().getPhase().ordinal() >= Phase.DEPOSITS_CONFIRMED.ordinal();
    }

    // TODO: hacky way to check for deposits confirmed acks, redundant with getDepositsConfirmedTasks()
    public boolean isDepositsConfirmedAcked() {
        if (this instanceof BuyerTrade) {
            return getArbitrator().isDepositsConfirmedMessageAcked();
        } else {
            for (TradePeer peer : getOtherPeers()) if (!peer.isDepositsConfirmedMessageAcked()) return false;
            return true;
        }
    }

    public boolean isDepositsUnlocked() {
        return isDepositsPublished() && getState().getPhase().ordinal() >= Phase.DEPOSITS_UNLOCKED.ordinal();
    }

    public boolean isDepositsFinalized() {
        if (getState().getPhase().ordinal() < Phase.DEPOSITS_FINALIZED.ordinal()) return false;
        else if (getState().getPhase() == Phase.DEPOSITS_FINALIZED) return true;
        else if (isPayoutFinalized()) return true;
        else {

            // TODO: state can be past finalized (e.g. payment_sent) before the deposits are finalized, ideally use separate enum for deposits, or a single published state + num confirmations
            Long numDepositsConfirmations = getNumDepositConfirmations();
            if (numDepositsConfirmations == null) {
                if (isBuyer()) { // log a warning for the buyer, since only they are at risk of reorg after payment sent
                    log.warn("Assuming that deposit txs are finalized for trade {} {} because trade is in state {} but has unknown confirmations", getClass().getSimpleName(), getShortId(), getState());
                    Thread.dumpStack();
                }
                return true;
            } else {
                return numDepositsConfirmations >= NUM_BLOCKS_DEPOSITS_FINALIZED;
            }
        }
    }

    public boolean hasPaymentSentMessage() {
        return (isBuyer() ? getSeller() : getBuyer()).getPaymentSentMessage() != null; // buyer stores message to seller and arbitrator, peers store message from buyer
    }

    public boolean hasPaymentReceivedMessage() {
        return (isSeller() ? getBuyer() : getSeller()).getPaymentReceivedMessage() != null; // seller stores message to buyer and arbitrator, peers store message from seller
    }

    public boolean hasDisputeClosedMessage() {

        // arbitrator stores message to buyer and seller, peers store message from arbitrator
        return isArbitrator() ? getBuyer().getDisputeClosedMessage() != null || getSeller().getDisputeClosedMessage() != null : getArbitrator().getDisputeClosedMessage() != null;
    }

    public boolean isDisputeClosed() {
        return getDisputeState().isClosed();
    }

    public boolean isPaymentMarkedSent() {
        return getState().getPhase().ordinal() >= Phase.PAYMENT_SENT.ordinal();
    }

    public boolean isPaymentSent() {
        return getState().getPhase().ordinal() >= Phase.PAYMENT_SENT.ordinal() && getState() != State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG;
    }

    public boolean isPaymentSentMessageProcessed() {
        if (isPaymentReceived()) return true;
        if (isBuyer()) return getState() == State.SELLER_RECEIVED_PAYMENT_SENT_MSG;
        return getState() == Trade.State.BUYER_SENT_PAYMENT_SENT_MSG;
    }

    public boolean isPaymentMarkedReceived() {
        return getState().getPhase().ordinal() >= Phase.PAYMENT_RECEIVED.ordinal();
    }

    public boolean isPaymentReceived() {
        return getState().getPhase().ordinal() >= Phase.PAYMENT_RECEIVED.ordinal() && getState() != State.SELLER_SEND_FAILED_PAYMENT_RECEIVED_MSG;
    }

    public boolean isPaymentReceivedMessageProcessed() {
        if (isSeller()) return getState() == State.BUYER_RECEIVED_PAYMENT_RECEIVED_MSG;
        return getState() == Trade.State.SELLER_SENT_PAYMENT_RECEIVED_MSG;
    }

    public boolean isPayoutPublished() {
        return getPayoutState().ordinal() >= PayoutState.PAYOUT_PUBLISHED.ordinal();
    }

    // traders can agree to cancel until the buyer first marks the payment sent, a dispute opens or the payout is published
    public boolean isCancelPermitted() {
        return !isArbitrator() && !hasBuyerAsTakerWithoutDeposit() && !isPaymentMarkedSent() && getPaymentSentDate() == 0 && !isPayoutPublished() && !getDisputeState().isDisputed();
    }

    // both traders asked to cancel, so the buyer can publish the seller's cancel payout
    public boolean isCancelAgreed() {
        return isCancelPermitted() && getBuyer().getCancelState() == CancelState.REQUESTED && getSeller().getCancelState() == CancelState.REQUESTED;
    }

    // the peer asked or agreed to cancel, which this trader can answer or, as the buyer, complete
    public boolean isCancelActionable() {
        if (!isCancelPermitted() || !isDepositsUnlocked() || getTradePeer().getCancelState() != CancelState.REQUESTED) return false;
        return isBuyer() || getSelf().getCancelState() != CancelState.REQUESTED;
    }

    // the buyer signed the cancel payout, which could be published at any time, so the payment must not be sent
    public boolean isCancelSigned() {
        return getBuyer().getCancelPayoutTxHex() != null;
    }

    // only the seller's request creates the cancel payout tx; the buyer discards it on declining, which the seller cannot verify
    // opening a dispute cannot revoke a cancel payout; a recorded ruling takes precedence
    private boolean isCancelPayout() {
        CancelState sellerState = getSeller().getCancelState();
        boolean hasCancelPayoutTx = sellerState == CancelState.REQUESTED || (isSeller() && sellerState == CancelState.DECLINED);
        return hasCancelPayoutTx && !isPaymentMarkedSent() && getPaymentSentDate() == 0 && getArbitrationRuling() == null;
    }

    public boolean isCanceled() {
        return isPayoutPublished() && isCancelPayout();
    }

    public boolean isPayoutConfirmed() {
        return getPayoutState().ordinal() >= PayoutState.PAYOUT_CONFIRMED.ordinal();
    }

    public boolean isPayoutUnlocked() {
        return getPayoutState().ordinal() >= PayoutState.PAYOUT_UNLOCKED.ordinal();
    }

    public boolean isPayoutFinalized() {
        return getPayoutState().ordinal() >= PayoutState.PAYOUT_FINALIZED.ordinal();
    }

    // counted from the recorded payout height, which is persisted unlike the payout tx
    @Nullable
    public Long getNumPayoutConfirmations() {
        if (!isPayoutPublished()) return null;
        if (!isPayoutConfirmed()) return 0L;
        Long height = xmrConnectionService.getHeight();
        Long payoutHeight = this.payoutHeight;
        return height == null || payoutHeight == null ? null : Math.max(1, height - payoutHeight);
    }

    /**
     * The trade wallet is retained (but no longer opened or synced) after the payout is finalized,
     * then deleted once the payout tx reaches {@link #NUM_BLOCKS_PAYOUT_DELETED} confirmations.
     */
    public boolean isPayoutDeletable() {
        if (!isPayoutFinalized()) return false;
        if (payoutHeight == null) return true; // finalized before the height was recorded
        Long targetHeight = xmrConnectionService.getTargetHeight();
        if (targetHeight == null) return false;
        long currentHeight = targetHeight - 1;
        return currentHeight >= payoutHeight + NUM_BLOCKS_PAYOUT_DELETED;
    }

    // whether to retain the wallet on deletion because payout is finalized but has not yet reached the deletion threshold
    private boolean shouldRetainWallet() {
        return isPayoutFinalized() && !isPayoutDeletable();
    }

    public ReadOnlyDoubleProperty initProgressProperty() {
        return initProgressProperty;
    }

    public ReadOnlyObjectProperty<State> stateProperty() {
        return stateProperty;
    }

    public ReadOnlyObjectProperty<Phase> statePhaseProperty() {
        return phaseProperty;
    }

    public ReadOnlyObjectProperty<PayoutState> payoutStateProperty() {
        return payoutStateProperty;
    }

    public ReadOnlyObjectProperty<DisputeState> disputeStateProperty() {
        return disputeStateProperty;
    }

    public ReadOnlyObjectProperty<MediationResultState> mediationResultStateProperty() {
        return mediationResultStateProperty;
    }

    public ReadOnlyObjectProperty<RefundResultState> refundResultStateProperty() {
        return refundResultStateProperty;
    }

    public ReadOnlyObjectProperty<TradePeriodState> tradePeriodStateProperty() {
        return tradePeriodStateProperty;
    }

    public ReadOnlyObjectProperty<BigInteger> tradeAmountProperty() {
        return tradeAmountProperty;
    }

    public ReadOnlyObjectProperty<Volume> tradeVolumeProperty() {
        return tradeVolumeProperty;
    }

    public ReadOnlyStringProperty errorMessageProperty() {
        return errorMessageProperty;
    }

    @Override
    public Date getDate() {
        return getTakeOfferDate();
    }

    @Override
    public String getId() {
        return offer.getId();
    }

    private String getTradeEventThreadId() {
        return getId() + "_events";
    }

    @Override
    public String getShortId() {
        return offer.getShortId();
    }

    public String getShortUid() {
        return Utilities.getShortId(getUid());
    }

    public BigInteger getFrozenAmount() {
        BigInteger sum = BigInteger.ZERO;
        if (getSelf().getReserveTxKeyImages() != null) {
            for (String keyImage : getSelf().getReserveTxKeyImages()) {
                List<MoneroOutputWallet> outputs = xmrWalletService.getOutputs(new MoneroOutputQuery().setIsFrozen(true).setIsSpent(false).setKeyImage(new MoneroKeyImage(keyImage)));
                if (!outputs.isEmpty()) sum = sum.add(outputs.get(0).getAmount());
            }
        }
        return sum;
    }

    public BigInteger getReservedAmount() {
        if (isArbitrator() || !isDepositsPublished() || isPayoutPublished()) return BigInteger.ZERO;
        return isBuyer() ? getBuyer().getSecurityDeposit() : getAmount().add(getSeller().getSecurityDeposit());
    }

    /**
     * Returns the price as XMR/QUOTE.
     */
    public Price getPrice() {
        return getPrice(price);
    }

    private Price getPrice(long price) {
        boolean isInverted = getOffer().isInverted(); // return uninverted price
        return Price.valueOf(offer.getCounterCurrencyCode(), isInverted ? PriceUtil.invertLongPrice(price, offer.getCounterCurrencyCode()) : price);
    }

    public Price getRawPrice() {
        return Price.valueOf(offer.getCounterCurrencyCode(), price);
    }

    @Nullable
    public BigInteger getAmount() {
        return BigInteger.valueOf(amount);
    }

    public BigInteger getMakerFee() {
        return offer.getMakerFee(getAmount());
    }

    public BigInteger getTakerFee() {
        return hasBuyerAsTakerWithoutDeposit() ? BigInteger.ZERO : offer.getTakerFee(getAmount());
    }

    public BigInteger getSecurityDepositBeforeMiningFee() {
        return isBuyer() ? getBuyerSecurityDepositBeforeMiningFee() : getSellerSecurityDepositBeforeMiningFee();
    }

    public BigInteger getBuyerSecurityDepositBeforeMiningFee() {
        return offer.getOfferPayload().getBuyerSecurityDepositForTradeAmount(getAmount());
    }

    public BigInteger getSellerSecurityDepositBeforeMiningFee() {
        return offer.getOfferPayload().getSellerSecurityDepositForTradeAmount(getAmount());
    }

    public boolean isBuyerAsTakerWithoutDeposit() {
        return isBuyer() && isTaker() && BigInteger.ZERO.equals(getBuyerSecurityDepositBeforeMiningFee());
    }

    public boolean hasBuyerAsTakerWithoutDeposit() {
        return getOffer().getOfferPayload().isBuyerAsTakerWithoutDeposit();
    }

    @Override
    public BigInteger getTotalTxFee() {
        return getSelf().getDepositTxFee().add(getSelf().getPayoutTxFee()); // sum my tx fees
    }

    public boolean hasErrorMessage() {
        return getErrorMessage() != null && !getErrorMessage().isEmpty();
    }

    @Nullable
    public String getErrorMessage() {
        return errorMessage;
    }

    public boolean isTxChainInvalid() {
        return processModel.getMaker().getDepositTxHash() == null || (processModel.getTaker().getDepositTxHash() == null && !hasBuyerAsTakerWithoutDeposit());
    }

    /**
     * Get the duration to delay reprocessing a message based on its reprocess count.
     *
     * @return the duration to delay in seconds
     */
    public long getReprocessDelayInSeconds(int reprocessCount) {
        int retryCycles = 3; // reprocess on next refresh periods for first few attempts (app might auto switch to a good connection)
        if (reprocessCount < retryCycles) return xmrConnectionService.getRefreshPeriodMs() / 1000;
        long delay = 60;
        for (int i = retryCycles; i < reprocessCount; i++) delay *= 2;
        return Math.min(MAX_REPROCESS_DELAY_SECONDS, delay);
    }

    public void maybePublishTradeStatistics() {
        if (shouldPublishTradeStatistics()) doPublishTradeStatistics();
    }

    public boolean shouldPublishTradeStatistics() {

        // do not publish if funds not transferred
        if (!tradeAmountTransferred()) return false;

        // only seller or arbitrator publish trade stats
        if (!isSeller() && !isArbitrator()) return false;

        // prior to v3 protocol, only seller publishes trade stats
        if (getOffer().getOfferPayload().getProtocolVersion() < 3 && !isSeller()) return false;

        return true;
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Private
    ///////////////////////////////////////////////////////////////////////////////////////////

    private boolean logWalletFunctionsAtInfoLevel() {
        return !isArbitrator() || !isIdling() || !isInitialized;
    }
    
    private boolean tradeAmountTransferred() {
        if (isPayoutPublished() && isPaymentReceived()) return true;
        BigInteger arbitratedBuyerGain = getArbitratedBuyerGain();
        return arbitratedBuyerGain != null && arbitratedBuyerGain.compareTo(getAmount()) >= 0;
    }

    private void doPublishTradeStatistics() {
        String referralId = processModel.getReferralIdService().getOptionalReferralId().orElse(null);
        boolean isTorNetworkNode = getProcessModel().getP2PService().getNetworkNode() instanceof TorNetworkNode;
        HavenoUtils.tradeStatisticsManager.maybePublishTradeStatistics(this, referralId, isTorNetworkNode);
    }

    // lazy initialization
    private ObjectProperty<BigInteger> getAmountProperty() {
        if (tradeAmountProperty == null)
            tradeAmountProperty = getAmount() != null ? new SimpleObjectProperty<>(getAmount()) : new SimpleObjectProperty<>();

        return tradeAmountProperty;
    }

    // lazy initialization
    private ObjectProperty<Volume> getVolumeProperty() {
        if (tradeVolumeProperty == null)
            tradeVolumeProperty = getVolume() != null ? new SimpleObjectProperty<>(getVolume()) : new SimpleObjectProperty<>();
        return tradeVolumeProperty;
    }

    private boolean requestConnectionSwitchSynchronous(MoneroRpcConnection sourceConnection) {
        return requestConnectionSwitchSynchronous(sourceConnection, false);
    }

    private boolean requestConnectionSwitchSynchronous(MoneroRpcConnection sourceConnection, boolean skipCooldown) {
        boolean wasPolling = isPolling();
        if (xmrConnectionService.requestConnectionSwitch(sourceConnection, this, skipCooldown)) {
            onConnectionChanged(xmrConnectionService.getConnection(), wasPolling); // change connection on same thread
            return true;
        }
        return false;
    }

    protected void onConnectionChanged(MoneroRpcConnection connection, boolean wasPolling) {
        synchronized (walletLock) {
            if (wallet == null || isShutDownStarted) return;

            // configure wallet connection
            connection = new MoneroRpcConnection(xmrConnectionService.getConnection());
            xmrConnectionService.applyWalletProxyUri(connection, getWalletName(), isProxyApplied());

            // ignore if no change
            if (HavenoUtils.connectionConfigsEqual(connection, wallet.getDaemonConnection())) {
                updatePollPeriod();
                return;
            }

            // set daemon connection (must restart monero-wallet-rpc if proxy uri changed)
            String oldProxyUri = wallet.getDaemonConnection() == null ? null : wallet.getDaemonConnection().getProxyUri();
            String newProxyUri = connection == null ? null : connection.getProxyUri();
            log.info("Setting daemon connection for {} {}: uri={}, proxyUri={}", getClass().getSimpleName(), getId() , connection == null ? null : connection.getUri(), newProxyUri);
            if (wallet instanceof MoneroWalletRpc && !StringUtils.equals(oldProxyUri, newProxyUri)) {
                log.info("Restarting trade wallet {} because proxy URI has changed, old={}, new={}", getId(), oldProxyUri, newProxyUri); // TODO: remove this when wallet server is not started with proxy uri
                restartWallet();
            } else {
                setDaemonConnection(wallet, connection, TRUST_DAEMON);
            }

            // sync and reprocess messages on new thread
            if (isInitialized && wasPolling && connection != null && !Boolean.FALSE.equals(xmrConnectionService.isConnected())) {
                ThreadUtils.execute(() -> maybeInitPolling(false), getId());
            }

            log.info("Done setting daemon connection for {} {}", getClass().getSimpleName(), getId());
        }
    }

    private void maybeInitPolling(boolean skipFirstPoll) {
        if (isShutDownStarted || !isDepositRequested()) return;

        // start polling
        if (isArbitrator() && isIdling()) {
            long syncDelayInMs = Math.max(1, ThreadLocalRandom.current().nextLong(0, getPollPeriodMs())); // random delay to start polling
            UserThread.runAfter(() -> {
                if (isShutDownStarted) return;
                ThreadUtils.execute(() -> {
                    if (!isShutDownStarted) doTryInitPolling(skipFirstPoll);
                }, getId());
            }, syncDelayInMs, TimeUnit.MILLISECONDS);
        } else {

            // stagger wallet syncs on startup up to 30s
            if (!isFullyInitialized && !isArbitrator() && !xmrConnectionService.isConnectionLocalHost()) {
                synchronized (SYNC_DELAY_LOCK) {
                    if (firstSyncDelay == null) firstSyncDelay = System.currentTimeMillis();
                    if (System.currentTimeMillis() - firstSyncDelay < MAX_SYNC_DELAY_MS) {
                        HavenoUtils.waitFor(SYNC_DELAY_MS);
                    }
                }
            }
            doTryInitPolling(skipFirstPoll);
        }
    }
    
    private void doTryInitPolling(boolean skipFirstPoll) {
        getWallet(); // ensure wallet is initialized
        updatePollPeriod();
        startPolling(skipFirstPoll);
        startCloseWalletTimer();
    }

    private void updatePollPeriod() {
        updatePollPeriod(false);
    }

    private void updatePollPeriod(boolean skipFirstPoll) {
        if (isShutDownStarted) return;
        setPollPeriodMs(getPollPeriodMs(), skipFirstPoll);
    }

    private void setPollPeriodMs(long pollPeriodMs, boolean skipFirstPoll) {
        synchronized (pollLock) {
            if (this.isShutDownStarted) return;
            if (this.pollPeriodMs != null && this.pollPeriodMs == pollPeriodMs) return;
            this.pollPeriodMs = pollPeriodMs;
            resetPolling(false);
        }
    }

    private long getPollPeriodMs() {
        if (isIdling()) return getIdlePeriodMs();
        return xmrConnectionService.getRefreshPeriodMs();
    }

    private long getIdlePeriodMs() {
        return isArbitrator() ? HavenoUtils.ARBITRATOR_IDLE_SYNC_PERIOD_MS : TRADER_IDLE_SYNC_PERIOD_MS;
    }

    private void startPolling() {
        startPolling(false);
    }

    private void startPolling(boolean skipFirstPoll) {
        synchronized (pollLock) {
            if (isShutDownStarted || isPolling()) return;
            updatePollPeriod();
            AtomicReference<Boolean> skipNextPoll = new AtomicReference<>(skipFirstPoll);
            if (!skipFirstPoll) log.info("Starting to poll wallet for {} {}", getClass().getSimpleName(), getId()); // TODO: why only logging this if not skipping?
            pollLooper = new TaskLooper(() -> {
                if (skipNextPoll.get()) {
                    skipNextPoll.set(false);
                    return;
                }
                pollWallet();
            });
            pollLooper.start(pollPeriodMs);
        }
    }

    private void stopPolling() {
        synchronized (pollLock) {
            if (isPolling()) {
                pollLooper.stop();
                pollLooper = null;
            }
        }
    }

    private void resetPolling(boolean skipFirstPoll) {
        synchronized (pollLock) {
            if (isShutDownStarted || !isPolling()) return;
            stopPolling();
            startPolling(skipFirstPoll);
        }
    }
    
    private boolean isPolling() {
        synchronized (pollLock) {
            return pollLooper != null;
        }
    }

    private void pollWallet() {
        synchronized (pollLock) {
            if (pollInProgress) return;
            pollInProgress = true;
        }
        try {
            doPollWallet();
        } finally {
            synchronized (pollLock) {
                pollInProgress = false;
            }
            maybeCloseIdlingWallet();
        }
    }

    private void maybeCloseIdlingWallet() {
        if (isShutDownStarted || !isArbitrator() || isPayoutFinalized()) return;
        MoneroWallet sourceWallet = wallet;
        if (sourceWallet == null) return;

        // close arbitrator trade wallet while idling
        ThreadUtils.execute(() -> {
            if (!isIdling()) return;
            synchronized (walletLock) {
                synchronized (pollLock) {
                    if (pollInProgress) return;
                }
                if (isShutDownStarted || wallet != sourceWallet || !isIdling() || isPayoutFinalized()) return;

                // new polls wait on walletLock until the close finishes
                try {
                    closeWallet();
                } catch (Exception e) {
                    log.warn("Error closing wallet for idling {} {}: {}", getClass().getSimpleName(), getId(), e.getMessage(), e);
                }
            }
        }, getId());
    }

    private void doPollWallet() {
        doPollWallet(false, null);
    }

    // TODO: this does not throw an error, maybe it should for upstream handling?
    private void doPollWallet(boolean offlinePoll, Boolean importMultisigHex) {

        // skip if shut down started
        if (isShutDownStarted) return;

        // set poll in progress
        boolean pollInProgressSet = false;
        synchronized (pollLock) {
            if (!pollInProgress) pollInProgressSet = true;
            pollInProgress = true;
        }

        // poll wallet
        boolean exceptionFromUpdateWallet = false;
        MoneroRpcConnection sourceConnection = xmrConnectionService.getConnection();
        try {

            // skip if payout finalized
            if (isPayoutFinalized()) return;

            // skip if deposit txs unknown or not expected
            if (!isDepositRequested() || isDepositRequestFailed() || processModel.getMaker().getDepositTxHash() == null || (processModel.getTaker().getDepositTxHash() == null && !hasBuyerAsTakerWithoutDeposit())) return;

            // skip if daemon not synced
            if (!offlinePoll && (xmrConnectionService.getTargetHeight() == null || !xmrConnectionService.isSyncedWithinTolerance())) return;

            // skip if shut down started
            synchronized (walletLock) {
                if (isShutDownStarted) return;
            }

            // sync wallet
            boolean longSync = false;
            if (!offlinePoll) {
                if (!wasWalletSynced || walletHeight.get() < xmrConnectionService.getTargetHeight() - 1 - SYNC_EVERY_NUM_BLOCKS) {
                    longSync = true;
                }
                synchronized (walletLock) {
                    try {
                        boolean doImportMultisigHex = importMultisigHex == null ? shouldImportMultisigHex() : importMultisigHex;
                        updateWalletAux(!wasWalletSynced && !isArbitrator(), doImportMultisigHex, false); // update wallet in background
                    } catch (Exception e) {
                        exceptionFromUpdateWallet = true;
                        throw e;
                    }
                }
            }

            // update deposit txs
            boolean depositTxsUninitialized = isDepositRequested() && (getMaker().getDepositTx() == null || (getTaker().getDepositTx() == null && !hasBuyerAsTakerWithoutDeposit()));
            if (depositTxsUninitialized || !isDepositsFinalized()) {

                // set deposit txs from trade wallet
                List<MoneroTxWallet> txs = getTxs(false);
                if (hasDepositTxs(txs)) {
                    setDepositTxs(txs, false);
                } else if (!offlinePoll) {
                    txs = getTxs(true);

                    // txs may not be fetched if confirmed after last sync
                    if (isDepositsSeen() && !hasDepositTxs(txs)) {
                        log.warn("Deposits are missing for {} {} after being published, resyncing", getClass().getSimpleName(), getId());
                        HavenoUtils.waitFor(MISSING_TXS_DELAY_MS);
                        sync();
                        txs = getTxs(true);
                    }
                    setDepositTxs(txs, true);
                }
            }

            // update payout tx
            boolean hasUnlockedDeposit = hasUnlockedTx();
            if (isDepositsUnlocked() || hasUnlockedDeposit) { // arbitrator idles so these may not be the same

                // determine if payout tx expected
                boolean isPayoutExpected = isPaymentReceivedMessageProcessed() || hasPaymentReceivedMessage() || hasDisputeClosedMessage() || disputeState.ordinal() >= DisputeState.ARBITRATOR_SENT_DISPUTE_CLOSED_MSG.ordinal() || (isSeller() && isCancelAgreed()) || (isBuyer() && isCancelSigned()) || isCanceled();

                // rescan spent outputs to detect unconfirmed payout tx
                // TODO: can this be removed after https://github.com/monero-project/monero/pull/10255 in monero-project v0.18.4.5?
                if (getPayoutState() == PayoutState.PAYOUT_PUBLISHED || (isPayoutExpected && wallet != null && wallet.getBalance().compareTo(BigInteger.ZERO) > 0) || (isDepositsPublished() && longSync)) {
                    try {
                        rescanSpent(!wasWalletSynced);
                    } catch (Exception e) {
                        // TODO: rescan error is common, e.g. "no connection to daemon"
                        //ThreadUtils.submitToPool(() -> requestConnectionSwitchSynchronous(sourceConnection)); // do not block polling thread
                    }
                }

                // get txs from trade wallet, skipping pool check if payout height already known
                boolean checkPool = !offlinePoll && isPayoutExpected && !isPayoutConfirmed() && payoutHeight == null;
                List<MoneroTxWallet> txs = null;
                if (depositTxsUninitialized || wallet != null) { // get txs if deposits uninitialized or wallet is open
                    try {
                        txs = getTxs(checkPool);
                    } catch (Exception e) {
                        if (!checkPool) throw e;
                        log.warn("Error fetching txs with pool for {} {}, using stored txs, error={}", getClass().getSimpleName(), getShortId(), e.getMessage());
                        checkPool = false;
                        txs = getTxs(false); // stored txs need no daemon
                    }
                }

                // txs may not be fetched if confirmed after last sync
                if (!offlinePoll && isPayoutExpected && isPayoutPublished() && getPayoutTxId() != null && !hasPayoutTx(txs)) {
                    log.warn("Payout is missing for {} {} after being published, resyncing. checkedPool={}", getClass().getSimpleName(), getId(), checkPool);
                    HavenoUtils.waitFor(MISSING_TXS_DELAY_MS);
                    sync();
                    txs = getTxs(true);
                    checkPool = true;
                }

                // set deposit and payout txs
                if (txs != null) {
                    setDepositTxs(txs, checkPool);
                    setPayoutTx(txs, checkPool);
                }
            }

            // update trade period and poll properties
            if (!offlinePoll) maybeUpdateTradePeriod(); // no update possible if offline poll
            wasWalletPolledProperty.set(true);
            if (!offlinePoll) {
                resetDisconnectionTracking();
                wasWalletSyncedAndPolledProperty.set(true);
                resetPolling(true); // do not poll again until next period
            }
        } catch (Exception e) {
            if (isShutDownStarted) return;
            if (wallet == null && !(e instanceof WalletUnavailableException)) return; // skip error handling if another thread force closes while polling, but surface failures to open the wallet
            if (Boolean.TRUE.equals(xmrConnectionService.isConnected())) {
                if (isExpectedWalletError(e) || e instanceof WalletUnavailableException) { // wallet open failures are logged with cause on open
                    log.warn("Error polling trade wallet for {} {}, errorMessage={}. Monerod={}", getClass().getSimpleName(), getShortId(), e.getMessage(), getXmrConnectionService().getConnection());
                } else {
                    log.warn("Error polling trade wallet for {} {}, errorMessage={}. Monerod={}", getClass().getSimpleName(), getShortId(), e.getMessage(), getXmrConnectionService().getConnection(), e); // include stack trace for unexpected errors
                }
            }

            // restart wallet on frequent disconnections despite healthy connection, which indicates a stuck native client that switching connections cannot fix
            boolean restartWallet = !offlinePoll && HavenoUtils.isNotConnectedToDaemon(e) && Boolean.TRUE.equals(xmrConnectionService.isConnected()) && shouldRestartFromDisconnections();
            if (restartWallet) {
                log.warn("Restarting wallet for {} {} after frequent disconnections while connected to daemon", getClass().getSimpleName(), getShortId());
                handleWalletError(e, true, false, sourceConnection, false, true, false);
            } else if (!exceptionFromUpdateWallet) { // skip redundant error handling with update wallet

                // request connection switch on failure until synced and polled, or on sustained disconnection
                boolean requestConnectionSwitch = !offlinePoll && !HavenoUtils.isIllegal(e) && xmrConnectionService.isConnected() && (!wasWalletSyncedAndPolledProperty.get() || isSustainedDisconnection(e));
                if (HavenoUtils.isUnresponsive(e) || (HavenoUtils.isNotConnectedToDaemon(e) && requestConnectionSwitch)) { // wallet can be stuck a while
                    handleWalletError(e, true, false, sourceConnection, requestConnectionSwitch);
                }
            }
        } finally {
            if (pollInProgressSet) {
                synchronized (pollLock) {
                    pollInProgress = false;
                }
            }
            requestSaveWalletIfElapsedTime();
        }
    }

    private boolean shouldImportMultisigHex() {
        if (!isInitialized || isShutDownStarted) return false;
        if (!isDepositsConfirmed()) return false;
        if (!wasWalletSyncedAndPolledProperty.get()) return true;
        synchronized (walletLock) {
            if (!isInitialized || isShutDownStarted) return false;
            if (processModel.isImportMultisigHexScheduled()) {
                MoneroTxWallet makerDepositTx = getMaker().getDepositTx();
                if (makerDepositTx == null) return false;
                if (xmrConnectionService.getHeight() - makerDepositTx.getHeight() < NUM_CONFIRMATIONS_FOR_SCHEDULED_IMPORT) return false;
                return true;
            }
            if (importMultisigPending) return true; // a past attempt failed
            return false;
        }
    }

    private void updateWalletAux(boolean logInfoLevel, boolean importMultisigHex, boolean pollWallet) {
        MoneroRpcConnection sourceConnection = xmrConnectionService.getConnection();
        synchronized (walletLock) {
            try {

                // validate state
                if (getWallet() == null) throw new IllegalStateException("Cannot sync trade wallet because it doesn't exist for " + getClass().getSimpleName() + " " + getId());
                if (getWallet().getDaemonConnection() == null) throw new RuntimeException("Cannot sync trade wallet because it's not connected to a Monero daemon for " + getClass().getSimpleName() + " " + getId());
                if (!isDepositRequested()) throw new IllegalStateException("Cannot sync trade wallet because deposit txs are not requested for " + getClass().getSimpleName() + " " + getId());

                // import multisig info if applicable
                boolean isFirstSync = !wasWalletSynced;
                if (importMultisigHex && !getPeerMultisigHexes().isEmpty()) {
                    importMultisigPending = true;
                    importMultisigHex(logInfoLevel);
                    importMultisigPending = false;
                } else {

                    // attempt sync multiple times if behind
                    if (isWalletBehind()) {
                        long initialSyncTimeoutMs = getInitialSyncTimeoutMs();
                        for (int i = 0; i < MAX_SYNC_ATTEMPTS; i++) {
                            MoneroRpcConnection syncConnection = xmrConnectionService.getConnection();
                            try {
                                if (isShutDownStarted) throw new RuntimeException("Aborting wallet sync for " + getClass().getSimpleName() + " " + getShortId() + " because shut down is started");
                                doSyncWithProgress(logInfoLevel, initialSyncTimeoutMs);
                                break;
                            } catch (Exception e) {
                                if (isShutDownStarted) throw e;
                                String errorMsg = String.format("Error syncing wallet for %s %s on attempt %d/%d: %s", getClass().getSimpleName(), getId(), i + 1, MAX_SYNC_ATTEMPTS, e.getMessage());
                                if (i < 1) log.info(errorMsg); // don't warn on first error which is common
                                else log.warn(errorMsg);
                                handleWalletError(e, false, false, syncConnection, i + 1);
                                if (i == MAX_SYNC_ATTEMPTS - 1) throw e;
                                initialSyncTimeoutMs = Math.min(XmrWalletBase.SYNC_TIMEOUT_MS, initialSyncTimeoutMs * 2);
                                HavenoUtils.waitFor(TradeProtocol.REPROCESS_DELAY_MS); // wait before retrying
                            }
                        }
                        saveWalletIfElapsedTime();
                    } else if (importMultisigHex) {
                        clearSyncProgress(); // full update reports no sync so status listeners can advance
                    }
                }

                // reapply connection after wallet synced for config changes
                if (isFirstSync) {
                    onConnectionChanged(xmrConnectionService.getConnection(), isPolling());
                }

                // poll wallet
                if (pollWallet) doPollWallet(false, false);
            } catch (Exception e) {
                if (isShutDownStarted) {
                    forceCloseWallet(false);
                    throw e;
                }
                if (wallet == null) throw e;
                if (!(e instanceof IllegalStateException || e instanceof WalletUnavailableException)) {
                    ThreadUtils.execute(() -> requestConnectionSwitchSynchronous(sourceConnection), getId()); // TODO: why do this on separate thread?
                }
                throw e;
            }
        }
    }

    private void doSyncWithProgress(boolean logInfoLevel, Long initialSyncTimeoutMs) {
        String startSyncLogMsg = "Syncing wallet for " + getShortId() + " " + getClass().getSimpleName() + " from height " + wallet.getHeight();
        if (logInfoLevel) log.info(startSyncLogMsg);
        else log.debug(startSyncLogMsg);
        long startTime = System.currentTimeMillis();
        ReentrantLock daemonLock = HavenoUtils.acquireDaemonLock(); // lock on daemon to limit concurrent wallet syncs
        try {
            syncWithProgress(initialSyncTimeoutMs);
        } finally {
            HavenoUtils.releaseDaemonLock(daemonLock);
        }
        String doneSyncLogMsg = "Done syncing wallet for " + getShortId() + " " + getClass().getSimpleName() + " in " + (System.currentTimeMillis() - startTime) + " ms";
        if (logInfoLevel) log.info(doneSyncLogMsg);
        else log.debug(doneSyncLogMsg);
    }

    private void importMultisigHex(boolean logInfoLevel) {
        synchronized (walletLock) {
            if (getWallet() == null) throw new IllegalStateException("Cannot import multisig hex for trade wallet because it doesn't exist for " + getClass().getSimpleName() + " " + getId());
            synchronized (HavenoUtils.getImportMultisigLock()) {

                // save wallet in case it's force restarted
                saveWallet();

                // attempt import multiple times
                long initialSyncTimeoutMs = getInitialSyncTimeoutMs();
                for (int i = 0; i < MAX_SYNC_ATTEMPTS; i++) {
                    MoneroRpcConnection sourceConnection = xmrConnectionService.getConnection();
                    try {
                        if (isShutDownStarted) throw new RuntimeException("Aborting import of multisig hex for " + getClass().getSimpleName() + " " + getShortId() + " because shut down is started");
                        doImportMultisigHex(logInfoLevel, initialSyncTimeoutMs);
                        break;
                    } catch (IllegalArgumentException | IllegalStateException e) {
                        log.warn("Illegal error importing multisig hex for {} {} on attempt {}/{}: {}", getClass().getSimpleName(), getShortId(), i + 1, MAX_SYNC_ATTEMPTS, e.getMessage());
                        throw e;
                    } catch (Exception e) {
                        if (isShutDownStarted) throw e;
                        String errorMsg = String.format("Error importing multisig hex for %s %s on attempt %d/%d: %s", getClass().getSimpleName(), getId(), i + 1, MAX_SYNC_ATTEMPTS, e.getMessage());
                        if (i < 1) log.info(errorMsg); // don't warn on first error which is common
                        else log.warn(errorMsg);
                        handleWalletError(e, false, false, sourceConnection, i + 1);
                        if (isPayoutPublished()) break; // TODO: continue importing if payout published?
                        if (i == MAX_SYNC_ATTEMPTS - 1) throw e;
                        initialSyncTimeoutMs = Math.min(XmrWalletBase.SYNC_TIMEOUT_MS, initialSyncTimeoutMs * 2);
                        HavenoUtils.waitFor(TradeProtocol.REPROCESS_DELAY_MS); // wait before retrying
                    }
                }
            }
        }
    }

    private List<String> getPeerMultisigHexes() {
        List<String> multisigHexes = new ArrayList<String>();
        for (TradePeer peer : getOtherPeers()) if (peer.getUpdatedMultisigHex() != null) multisigHexes.add(peer.getUpdatedMultisigHex());
        return multisigHexes;
    }

    private void doImportMultisigHex(boolean logInfoLevel, Long initialSyncTimeoutSec) {

        // sync and poll wallet if never polled or deposits not confirmed (unless only one deposit unlocked)
        if (!hasUnlockedTx() && (!wasWalletPolledProperty.get() || !isDepositsConfirmed() || isDepositsUnseen())) {
            log.warn("Updating wallet before importing multisig hex for {} {} because deposits are unconfirmed or missing", getClass().getSimpleName(), getShortId());
            updateWalletAux(logInfoLevel, false, true);
            log.warn("Done updating wallet before importing multisig hex for {} {}", getClass().getSimpleName(), getShortId());
        }

        // collect multisig hex from peers
        List<String> multisigHexes = getPeerMultisigHexes();

        // import multisig hex
        if (!multisigHexes.isEmpty()) {
            try {

                // import the multisig info
                doImportMultisigHex(logInfoLevel, multisigHexes, initialSyncTimeoutSec);

                // check if import is still needed // TODO: we once received a multisig hex which was too short, causing import to still be needed
                if (wallet.isMultisigImportNeeded()) {
                    String errorMessage = "Multisig import still needed for " + getClass().getSimpleName() + " " + getShortId() + " after already importing";
                    log.warn("{}, multisigHexes={}", errorMessage, multisigHexes); // log hexes once, excluded from thrown message

                    // remove shortest multisig hex if applicable
                    int maxLength = 0;
                    String shortestMultisigHex = null;
                    for (String hex : multisigHexes) {
                        if (shortestMultisigHex == null || hex.length() < shortestMultisigHex.length()) shortestMultisigHex = hex;
                        if (hex.length() > maxLength) maxLength = hex.length();
                    }
                    if (shortestMultisigHex.length() < maxLength) {
                        log.warn("Removing multisig hex from " + getMultisigHexRole(shortestMultisigHex) + " for " + getClass().getSimpleName() + " " + getShortId() + " because it's the shortest, length=" + shortestMultisigHex.length());
                        multisigHexes.remove(shortestMultisigHex);
                        doImportMultisigHex(logInfoLevel, multisigHexes, initialSyncTimeoutSec);
                    }

                    // throw only if the deposits still need it, since an output which no deposit sent also asks for an import
                    if (isMultisigImportNeededForDeposits()) throw new IllegalStateException(errorMessage);
                }
            } catch (MoneroError e) {

                // import multisig hex individually if one is invalid
                MoneroError refusedError = isRefusedImportError(e.getMessage()) ? e : null;
                if (refusedError != null || isInvalidImportError(e.getMessage())) {
                    log.warn("Peer has invalid multisig hex for {} {}, importing individually", getClass().getSimpleName(), getShortId());
                    boolean imported = false;
                    Exception lastError = null;
                    for (TradePeer peer : getOtherPeers()) {
                        if (peer.getUpdatedMultisigHex() == null) continue;
                        try {
                            doImportMultisigHex(logInfoLevel, Arrays.asList(peer.getUpdatedMultisigHex()), initialSyncTimeoutSec);
                            imported = true;
                        } catch (MoneroError e2) {
                            lastError = e2;
                            if (isInvalidImportError(e2.getMessage()) || isRefusedImportError(e2.getMessage())) {
                                log.warn("{} has invalid multisig hex for {} {}, error={}, multisigHex={}", getPeerRole(peer), getClass().getSimpleName(), getShortId(), e2.getMessage(), peer.getUpdatedMultisigHex());
                                if (refusedError == null && !isInvalidImportError(e2.getMessage())) refusedError = e2;
                            } else {
                                throw e2;
                            }
                        }
                    }
                    // throw the wallet's refusal as without importing individually, unless the other hexes complete the deposits' import
                    if (refusedError != null && (!imported || isMultisigImportNeededForDeposits())) throw refusedError;
                    if (!imported) throw new IllegalArgumentException("Could not import any multisig hexes for " + getClass().getSimpleName() + " " + getShortId(), lastError);
                } else {
                    throw e;
                }
            }

            // update state
            processModel.setImportMultisigHexScheduled(false);
            saveWallet();
            requestPersistence();
        }
    }

    private void doImportMultisigHex(boolean logInfoLevel, List<String> multisigHexes, Long initialSyncTimeoutMs) {

        // import multisig info
        log.info("Ingesting multisig hexes for {} {}, count={}", getClass().getSimpleName(), getShortId(), multisigHexes.size());
        long startTime = System.currentTimeMillis();
        setUnknownSyncProgress();
        try {
            int numOutputsImported;
            ReentrantLock daemonLock = HavenoUtils.acquireDaemonLock(); // lock on daemon because import can refresh pending rescan state
            try {
                numOutputsImported = wallet.importMultisigHex(multisigHexes, false); // import without refreshing, which is handled later
            } finally {
                HavenoUtils.releaseDaemonLock(daemonLock);
            }
            log.info("Done ingesting multisig hexes for {} {} in {} ms, count={}, numOutputsImported={}", getClass().getSimpleName(), getShortId(), System.currentTimeMillis() - startTime, multisigHexes.size(), numOutputsImported);

            // sync from new wallet height
            walletHeight.set(wallet.getHeight()); // import detaches the blockchain to the last export point
            if (isWalletBehind()) {
                doSyncWithProgress(logInfoLevel, initialSyncTimeoutMs); // catch-up reprocesses blocks with the imported info; rescanning spent and pool queries cover the rest
            } else {
                sync(); // refresh directly since there are no blocks to reprocess
            }

            // rescan spent outputs to update spent status of imported outputs
            rescanSpent(logInfoLevel);
        } catch (Exception e) {
            clearSyncProgress(); // otherwise the wallet displays as syncing forever
            throw e;
        }
    }

    private void importMultisigHexIfNeeded() {
        synchronized (walletLock) {
            if (getWallet() == null) throw new IllegalStateException("Cannot import multisig hex if needed for trade wallet because it doesn't exist for " + getClass().getSimpleName() + " " + getId());
            if (wallet.isMultisigImportNeeded()) {
                updateWallet();
            }
        }
    }

    private void handleWalletError(Throwable t, boolean restartPolling, boolean pollImmediately, MoneroRpcConnection sourceConnection, int numAttempts) {
        boolean requestConnectionSwitch = numAttempts % TradeProtocol.REQUEST_CONNECTION_SWITCH_EVERY_NUM_ATTEMPTS == 0 && !HavenoUtils.isIllegal(t) && xmrConnectionService.isConnected();
        handleWalletError(t, restartPolling, pollImmediately, sourceConnection, requestConnectionSwitch, false, true); // bounded retries can exhaust their attempts before the switch cooldown expires
    }

    private void handleWalletError(Throwable t, boolean restartPolling, boolean pollImmediately, MoneroRpcConnection sourceConnection, boolean requestConnectionSwitch) {
        handleWalletError(t, restartPolling, pollImmediately, sourceConnection, requestConnectionSwitch, false, false);
    }

    private void handleWalletError(Throwable t, boolean restartPolling, boolean pollImmediately, MoneroRpcConnection sourceConnection, boolean requestConnectionSwitch, boolean restartWallet, boolean skipCooldown) {
        synchronized (walletLock) {
            boolean doRestartPolling = restartPolling && isPolling();
            if (doRestartPolling) stopPolling();
            try {
                MoneroRpcConnection walletConnection = wallet == null ? null : wallet.getDaemonConnection();
                boolean usedSourceConnection = sourceConnection != null && walletConnection != null && StringUtils.equals(sourceConnection.getUri(), walletConnection.getUri()); // a concurrent switch can apply after the source is captured
                if (HavenoUtils.isUnresponsive(t) || restartWallet) forceCloseWallet(false); // wallet can be stuck a while
                if (requestConnectionSwitch && (!skipCooldown || usedSourceConnection)) requestConnectionSwitchSynchronous(sourceConnection, skipCooldown);
                onConnectionChanged(xmrConnectionService.getConnection(), isPolling()); // apply a concurrent switch whose listener waits on walletLock
                getWallet(); // re-open wallet if necessary
            } finally {
                if (doRestartPolling) { // restart polling even if reopening fails, so it keeps retrying
                    HavenoUtils.waitFor(TradeProtocol.REPROCESS_DELAY_MS); // delay polling to avoid immediate repeat
                    maybeInitPolling(pollImmediately); // skip first poll if polling immediately
                }
            }
            if (pollImmediately) doPollWallet();
        }
    }

    private boolean isWalletBehind() {
        return walletHeight.get() < xmrConnectionService.getTargetHeight() - 1;
    }

    public MoneroSyncResult sync() {
        synchronized (walletLock) {
            if (!isDepositRequested()) throw new IllegalStateException("Cannot sync trade wallet because deposit txs are not requested for " + getClass().getSimpleName() + ", " + getId());

            // catch up with progress-based sync first, whose timeout extends while progressing, unlike the direct sync's fixed timeout
            walletHeight.set(wallet.getHeight());
            if (isWalletBehind()) doSyncWithProgress(true, null);

            log.info("Syncing wallet directly for {} {}", getClass().getSimpleName(), getShortId());
            long startTime = System.currentTimeMillis();
            MoneroSyncResult result = super.syncWithTimeout(DIRECT_SYNC_TIMEOUT_MS); // shorter timeout to fail fast, since only refreshing after catch-up
            log.info("Done syncing wallet directly for {} {} in {} ms", getClass().getSimpleName(), getShortId(), System.currentTimeMillis() - startTime);
            return result;
        }
    }

    private List<MoneroTxWallet> getTxs(boolean checkPool) {
        MoneroTxQuery query = new MoneroTxQuery().setIncludeOutputs(true);
        if (!checkPool) query.setInTxPool(false);
        synchronized (walletLock) {
            if (getWallet() == null) throw new IllegalStateException("Cannot get transactions from trade wallet because it doesn't exist for " + getClass().getSimpleName() + ", " + getId());
            if (checkPool) {
                ReentrantLock daemonLock = HavenoUtils.acquireDaemonLock();
                try {
                    return wallet.getTxs(query);
                } finally {
                    HavenoUtils.releaseDaemonLock(daemonLock);
                }
            } else {
                return wallet.getTxs(query);
            }
        }
    }

    public void verifyDepositsBeforeRelay() {
        synchronized (walletLock) {
            MoneroWallet multisigWallet = getWallet();
            verifyDepositReceipt(multisigWallet, getSeller());
            if (!hasBuyerAsTakerWithoutDeposit()) verifyDepositReceipt(multisigWallet, getBuyer());
        }
    }

    private void verifyDepositReceipt(MoneroWallet multisigWallet, TradePeer trader) {
        String hash = trader.getDepositTxHash();
        String address = processModel.getMultisigAddress();
        String proof = multisigWallet.getTxProof(hash, address, "");
        MoneroCheckTx check = multisigWallet.checkTxProof(hash, address, "", proof);
        if (!Boolean.TRUE.equals(check.isGood()) || !Boolean.TRUE.equals(check.inTxPool()) ||
                !isValidDepositAmount(trader, check.getReceivedAmount(), trader.getDepositTxFee())) {
            throw new IllegalArgumentException("Invalid deposit to multisig for trade " + getId() + ", txId=" + hash);
        }
    }

    public boolean hasValidDepositAmounts() {
        return isValidDepositAmount(getSeller()) && (hasBuyerAsTakerWithoutDeposit() || isValidDepositAmount(getBuyer()));
    }

    private boolean isValidDepositAmount(TradePeer trader) {
        MoneroTxWallet tx = trader.getDepositTx();
        return tx != null && isValidDepositAmount(trader, tx.getIncomingAmount(), tx.getFee());
    }

    private boolean isValidDepositAmount(TradePeer trader, BigInteger received, BigInteger fee) {
        if (received == null || fee == null || fee.signum() <= 0) return false;
        boolean buyer = trader == getBuyer();
        BigInteger deposit = buyer ? getBuyerSecurityDepositBeforeMiningFee() : getSellerSecurityDepositBeforeMiningFee();
        BigInteger expected = buyer ? deposit : deposit.add(getAmount());
        return fee.compareTo(deposit) < 0 && XmrWalletService.equalsWithinFractionError(received, expected.subtract(fee));
    }

    private void setDepositTxs(List<MoneroTxWallet> txs, boolean poolChecked) {

        // get deposit txs
        MoneroTxWallet makerDepositTx = getMakerDepositTx(txs);
        MoneroTxWallet takerDepositTx = getTakerDepositTx(txs);
        MoneroTxWallet buyerDepositTx = getBuyerDepositTx(txs);
        MoneroTxWallet sellerDepositTx = getSellerDepositTx(txs);

        // set txs if known
        if (makerDepositTx != null) getMaker().setDepositTx(makerDepositTx);
        if (takerDepositTx != null) getTaker().setDepositTx(takerDepositTx);

        // set actual buyer security deposit
        if (isSeen(buyerDepositTx)) {
            BigInteger buyerSecurityDeposit = buyerDepositTx.getIncomingAmount();
            if (!getBuyer().getSecurityDeposit().equals(BigInteger.ZERO) && !buyerSecurityDeposit.equals(getBuyer().getSecurityDeposit())) {
                log.warn("Overwriting buyer security deposit for {} {}, old={}, new={}", getClass().getSimpleName(), getShortId(), getBuyer().getSecurityDeposit(), buyerSecurityDeposit);
            }
            getBuyer().setSecurityDeposit(buyerSecurityDeposit);
        }

        // set actual seller security deposit
        if (isSeen(sellerDepositTx)) {
            BigInteger sellerSecurityDeposit = sellerDepositTx.getIncomingAmount().subtract(getAmount());
            if (!getSeller().getSecurityDeposit().equals(BigInteger.ZERO) && !sellerSecurityDeposit.equals(getSeller().getSecurityDeposit())) {
                log.warn("Overwriting seller security deposit for {} {}, old={}, new={}", getClass().getSimpleName(), getShortId(), getSeller().getSecurityDeposit(), sellerSecurityDeposit);
            }
            getSeller().setSecurityDeposit(sellerSecurityDeposit);
        }

        // advance deposit state
        if (isSeen(makerDepositTx) && (hasBuyerAsTakerWithoutDeposit() || isSeen(takerDepositTx))) {
            setStateDepositsSeen();

            // check for deposit txs confirmed
            if (makerDepositTx.isConfirmed() && (hasBuyerAsTakerWithoutDeposit() || takerDepositTx.isConfirmed())) {

                // keep tracking confirmations so the traders can dispute or cancel
                if (!hasValidDepositAmounts()) {
                    String warning = "Invalid deposit amounts for trade " + getShortId() + ". Do not send payment or release funds. Contact the arbitrator.";
                    if (!hasErrorMessage() || !getErrorMessage().contains(warning)) prependErrorMessage(warning);
                }
                setStateDepositsConfirmed();
            }

            if (makerDepositTx.getNumConfirmations() != null) {

                // check for deposit txs unlocked
                if (makerDepositTx.getNumConfirmations() >= XmrWalletService.NUM_BLOCKS_UNLOCK && (hasBuyerAsTakerWithoutDeposit() || (takerDepositTx.getNumConfirmations() != null && takerDepositTx.getNumConfirmations() >= XmrWalletService.NUM_BLOCKS_UNLOCK))) {
                    setStateDepositsUnlocked();
                }

                // check for deposit txs finalized
                if (makerDepositTx.getNumConfirmations() >= NUM_BLOCKS_DEPOSITS_FINALIZED && (hasBuyerAsTakerWithoutDeposit() || (takerDepositTx.getNumConfirmations() != null && takerDepositTx.getNumConfirmations() >= NUM_BLOCKS_DEPOSITS_FINALIZED))) {
                    setStateDepositsFinalized();
                }
            }
        }

        // revert deposit state if necessary
        State depositsState = getDepositsState(makerDepositTx, takerDepositTx);
        State minDepositsState = isPaymentSent() ? State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN : getState();
        if (depositsState.ordinal() >= minDepositsState.ordinal()) {
            firstDepositTxMissingHeight = null;
        } else if (poolChecked) {

            // skip reverting state until next confirmation // TODO: sometimes txs are missing from the wallet and reappear without reorg
            if (firstDepositTxMissingHeight != null && walletHeight.get() > firstDepositTxMissingHeight + REVERT_AFTER_NUM_CONFIRMATIONS - 1) {
                log.warn("Reverting deposits state from {} to {} for {} {}. Possible reorg?", minDepositsState, depositsState, getClass().getSimpleName(), getShortId());
                getMaker().setDepositTx(makerDepositTx);
                getTaker().setDepositTx(takerDepositTx);
                if (depositsState == State.ARBITRATOR_PUBLISHED_DEPOSIT_TXS) setErrorMessage("Deposit transactions are missing for trade " + getShortId() + ". This can happen after a blockchain reorganization.\n\nIf the issue continues, you can contact support or mark the trade as failed.");
                if (!isPaymentSent()) setState(depositsState); // only revert state if payment not sent
            } else if (firstDepositTxMissingHeight == null) {
                log.warn("Missing deposit txs for {} {} at height {}. Waiting {} confirmation before reverting state", getClass().getSimpleName(), getShortId(), walletHeight.get(), REVERT_AFTER_NUM_CONFIRMATIONS);
                firstDepositTxMissingHeight = walletHeight.get();
            }
        }

        // announce deposits update
        depositTxsUpdateCounter.set(depositTxsUpdateCounter.get() + 1);
    }

    private void setPayoutTx(List<MoneroTxWallet> txs, boolean poolChecked) {

        // collect payout info
        boolean hasSpentOutputs = false;
        MoneroTxWallet payoutTx = null;
        for (MoneroTxWallet tx : txs) {
            if (!Boolean.TRUE.equals(tx.isIncoming()) && !tx.isFailed()) {
                payoutTx = tx;
                break;
            } else {
                for (MoneroOutputWallet output : tx.getOutputsWallet()) {
                    if (Boolean.TRUE.equals(output.isSpent())) hasSpentOutputs = true; // spent outputs observed on payout published (after rescanning)
                }
            }
        }

        // set payout state
        MoneroTx payoutTxSeenElsewhere;
        if (payoutTx != null) {
            firstPayoutTxMissingHeight = null;
            setPayoutTx(payoutTx);
        } else if (poolChecked && (payoutTxSeenElsewhere = getPayoutTxSeenElsewhere()) != null) { // trade wallet can lag the main wallet and daemon
            if (firstPayoutTxMissingHeight != null || !isPayoutPublished()) log.warn("Payout tx {} is missing from the trade wallet but seen by the main wallet or daemon for {} {}, setting payout state published", payoutTxId, getClass().getSimpleName(), getShortId());
            firstPayoutTxMissingHeight = null;
            if (!isPayoutPublished()) setPayoutState(PayoutState.PAYOUT_PUBLISHED);
            maybeScanPayoutTx(payoutTxSeenElsewhere);
        } else if (hasSpentOutputs) {
            firstPayoutTxMissingHeight = null;
            if (!isPayoutPublished() && xmrConnectionService.isTrustedDaemon()) setPayoutState(PayoutState.PAYOUT_PUBLISHED); // spent state can be faked by a remote daemon, so it holds but never sets payout state
        } else if (poolChecked && isPayoutPublished()) { // payout tx seen then lost (e.g. reorg)

            // skip reverting state until confirmations
            if (firstPayoutTxMissingHeight != null && walletHeight.get() > firstPayoutTxMissingHeight + REVERT_AFTER_NUM_CONFIRMATIONS - 1) {

                // reset payment received and dispute closed messages
                for (TradePeer peer : getAllPeers()) {
                    peer.setPaymentReceivedMessage(null);
                    peer.setPaymentReceivedMessageState(MessageState.UNDEFINED);
                    peer.setDisputeClosedMessage(null);
                }

                // revert state
                setPayoutState(PayoutState.PAYOUT_UNPUBLISHED);
                payoutHeight = null; // resume pool checks for re-published payout
                String errorMsg = "The payout transaction is not seen for trade " + getShortId() + ". This can happen after a blockchain reorganization..\n\nIf the payout does not confirm automatically, you can contact support or mark the trade as failed.";
                if (getState().ordinal() >= State.SELLER_SENT_PAYMENT_RECEIVED_MSG.ordinal()) {
                    log.warn("Reverting state of {} {} from {} to {} because payout is unseen. Possible reorg?", getClass().getSimpleName(), getId(), getState(), Trade.State.SELLER_CONFIRMED_PAYMENT_RECEIPT);
                    setState(State.SELLER_CONFIRMED_PAYMENT_RECEIPT);
                    if (isSeller()) onPayoutError(false, true, null);
                    setErrorMessage(errorMsg);
                }

                // move trade back to pending if marked completed
                if (isCompleted()) processModel.getTradeManager().onMoveClosedTradeToPendingTrades(this);
            } else if (firstPayoutTxMissingHeight == null) {
                log.warn("Missing payout tx for {} {} at height {}. Waiting {} confirmations before reverting state", getClass().getSimpleName(), getShortId(), walletHeight.get(), REVERT_AFTER_NUM_CONFIRMATIONS);
                firstPayoutTxMissingHeight = walletHeight.get();
            }
        }
    }

    // get a payout tx missing from the trade wallet by checking the main wallet then the daemon
    private MoneroTx getPayoutTxSeenElsewhere() {
        if (payoutTxId == null) return null;
        try {
            MoneroTx tx = xmrWalletService.getTx(payoutTxId);
            if (tx != null) return tx;
        } catch (Exception e) {
            // ignore
        }
        try {
            return xmrConnectionService.getTx(payoutTxId);
        } catch (Exception e) {
            return null;
        }
    }

    // scan a confirmed payout tx the trade wallet has not attributed, e.g. if multisig key images were imported after its block was scanned
    private void maybeScanPayoutTx(MoneroTx tx) {
        if (payoutTxScanAttempts >= TradeProtocol.MAX_ATTEMPTS) return;
        if (!Boolean.TRUE.equals(tx.isConfirmed())) return;
        try {
            payoutTxScanAttempts++;
            log.warn("Scanning payout tx {} for {} {} because it is confirmed but not attributed by the trade wallet, attempt {}/{}", payoutTxId, getClass().getSimpleName(), getShortId(), payoutTxScanAttempts, TradeProtocol.MAX_ATTEMPTS);
            wallet.scanTxs(Arrays.asList(payoutTxId));
        } catch (Exception e) {
            log.warn("Error scanning payout tx {} for {} {}: {}", payoutTxId, getClass().getSimpleName(), getShortId(), e.getMessage());
        }
    }

    public void setPayoutTx(MoneroTx payoutTx) {

        // set payout tx fields
        this.payoutTx = payoutTx;
        this.payoutTxId = payoutTx.getHash();
        this.payoutTxFee = payoutTx.getFee() == null ? 0 : payoutTx.getFee().longValueExact();
        this.payoutTxKey = payoutTx.getKey();
        if ("".equals(payoutTxId)) this.payoutTxId = null; // tx id is empty until signed
        if (payoutTx.getHeight() != null) this.payoutHeight = payoutTx.getHeight(); // record height to anchor finalization and deletion

        // set payout tx id in dispute(s)
        for (Dispute dispute : getDisputes()) dispute.setDisputePayoutTxId(payoutTxId);

        // set final payout amounts
        if (isPaymentReceived()) {
            BigInteger splitTxFee = payoutTx.getFee().divide(BigInteger.valueOf(2));
            getBuyer().setPayoutTxFee(splitTxFee);
            getSeller().setPayoutTxFee(splitTxFee);
            getBuyer().setPayoutAmount(getBuyer().getSecurityDeposit().subtract(getBuyer().getPayoutTxFee()).add(getAmount()));
            getSeller().setPayoutAmount(getSeller().getSecurityDeposit().subtract(getSeller().getPayoutTxFee()));
        } else if (isCancelPayout()) {
            BigInteger splitTxFee = payoutTx.getFee().divide(BigInteger.valueOf(2));
            getBuyer().setPayoutTxFee(splitTxFee);
            getSeller().setPayoutTxFee(splitTxFee);
            getBuyer().setPayoutAmount(getBuyer().getSecurityDeposit().subtract(getBuyer().getPayoutTxFee()));
            getSeller().setPayoutAmount(getSeller().getSecurityDeposit().subtract(getSeller().getPayoutTxFee()).add(getAmount()));
        } else {
            DisputeResult disputeResult = getDisputeResult();
            if (disputeResult != null) {
                BigInteger[] buyerSellerPayoutTxFees = getBuyerSellerPayoutTxFee(disputeResult, payoutTx.getFee());
                getBuyer().setPayoutTxFee(buyerSellerPayoutTxFees[0]);
                getSeller().setPayoutTxFee(buyerSellerPayoutTxFees[1]);
                getBuyer().setPayoutAmount(disputeResult.getBuyerPayoutAmountBeforeCost().subtract(getBuyer().getPayoutTxFee()));
                getSeller().setPayoutAmount(disputeResult.getSellerPayoutAmountBeforeCost().subtract(getSeller().getPayoutTxFee()));
            }
        }

        // advance payout state
        if (Boolean.TRUE.equals(payoutTx.isRelayed()) || Boolean.TRUE.equals(payoutTx.inTxPool())) setPayoutStatePublished();
        if (payoutTx.isConfirmed()) setPayoutStateConfirmed();
        if (payoutTx.getNumConfirmations() != null) {
            if (payoutTx.getNumConfirmations() >= XmrWalletService.NUM_BLOCKS_UNLOCK) setPayoutStateUnlocked();
            if (payoutTx.getNumConfirmations() >= NUM_BLOCKS_PAYOUT_FINALIZED) setPayoutStateFinalized();
        }

        // revert payout state if evidenced by the tx (e.g. failed or demoted by reorg); txs without chain state cannot revert
        PayoutState evidencedPayoutState = getPayoutState(payoutTx);
        if (evidencedPayoutState != null && evidencedPayoutState != getPayoutState()) {
            if (evidencedPayoutState.ordinal() < PayoutState.PAYOUT_CONFIRMED.ordinal()) payoutHeight = null; // resume pool checks for a demoted or failed payout, persisted with the state
            setPayoutState(evidencedPayoutState);
        }
    }

    /**
     * Handle a payout error due to NACK or the transaction failing (e.g. due to reorg).
     * 
     * @param updateWallet whether to update the wallet
     * @param resendPaymentReceivedMessages whether to resend payment received messages if previously confirmed
     * @param paymentReceivedNackSender the peer that sent the payment received NACK, or null if not applicable
     * @return true if the payment received were resent, false otherwise
     */
    public boolean onPayoutError(boolean updateWallet, boolean resendPaymentReceivedMessages, TradePeer paymentReceivedNackSender) {
        log.warn("Handling payout error for {} {}", getClass().getSimpleName(), getId());
        if (updateWallet) {
            try {
                updateWallet();
            } catch (Exception e) {
                log.warn("Error updating wallet for {} {}: {}", getClass().getSimpleName(), getId(), e.getMessage());
            }
        }

        // reset trade state
        log.warn("Resetting trade state after payout error for {} {}, nackSender={}", getClass().getSimpleName(), getId(), paymentReceivedNackSender == null ? null : getPeerRole(paymentReceivedNackSender));
        processModel.setPaymentSentPayoutTxStale(true);
        if (paymentReceivedNackSender != null) {
            paymentReceivedNackSender.setPaymentReceivedMessage(null);
            paymentReceivedNackSender.setPaymentReceivedMessageState(MessageState.NACKED);
        }
        if (!isPayoutFinalized()) { // payout tx may be stale and show as published after reorg, so clear local info for reprocessing until finalized
            if (isPublishedPayoutTxLive()) {
                log.warn("Keeping live published payout tx {} for {} {} to re-broadcast after payout error", getPayoutTxId(), getClass().getSimpleName(), getId());
            } else {
                log.warn("Resetting missing or failed payout tx after payout error for {} {}", getClass().getSimpleName(), getId());
                getSelf().setUnsignedPayoutTxHex(null);
                setPayoutTxHex(null);
                setPayoutTxId(null);
            }
        }

        persistNow(null);

        // send updated payment received message if applicable
        if (resendPaymentReceivedMessages && walletExists()) {
            if (!isSeller()) throw new IllegalArgumentException("Only the seller can resend PaymentReceivedMessages after a payout error for " + getClass().getSimpleName() + " " + getId());
            if (!isPaymentReceived()) throw new IllegalStateException("Cannot resend PaymentReceivedMessages after a payout error for " + getClass().getSimpleName() + " " + getId() + " because payment not marked received");
            log.warn("Sending updated PaymentReceivedMessages for {} {} after payout error", getClass().getSimpleName(), getId());
            ((SellerProtocol) getProtocol()).onPaymentReceived(() -> {
                log.info("Done sending updated PaymentReceivedMessages on payout error for {} {}", getClass().getSimpleName(), getId());
            }, (errorMessage) -> {
                log.warn("Error sending updated PaymentReceivedMessages on payout error for {} {}: {}", getClass().getSimpleName(), getId(), errorMessage);
                setErrorMessage(errorMessage);
                requestPersistence();
            });
            return true;
        }
        return false;
    }

    // whether the published payout tx may still be live, i.e. our node does not report it as failed (unknown to the node is assumed live).
    private boolean isPublishedPayoutTxLive() {
        if (!isPayoutPublished() || getPayoutTxId() == null) return false;
        try {
            MoneroTx tx = xmrConnectionService.getTx(getPayoutTxId());
            if (tx != null && Boolean.TRUE.equals(tx.isFailed())) return false;
        } catch (Exception e) {
            log.warn("Error querying node for payout tx {} of {} {}, assuming still live: {}", getPayoutTxId(), getClass().getSimpleName(), getId(), e.getMessage());
        }
        return true;
    }

    private boolean hasDepositTxs(List<MoneroTxWallet> txs) {
        return getMakerDepositTx(txs) != null && (getTakerDepositTx(txs) != null || hasBuyerAsTakerWithoutDeposit());
    }

    private boolean hasPayoutTx(List<MoneroTxWallet> txs) {
        for (MoneroTxWallet tx : txs) {
            if (tx.getHash().equals(getPayoutTxId())) return true;
        }
        return false;
    }

    private static boolean isUnlocked(MoneroTx tx) {
        if (tx == null) return false;
        if (tx.getNumConfirmations() == null || tx.getNumConfirmations() < XmrWalletService.NUM_BLOCKS_UNLOCK) return false;
        return true;
    }

    private boolean hasUnlockedTx() {
        return isUnlocked(getMaker().getDepositTx()) || isUnlocked(getTaker().getDepositTx());
    }

    private MoneroTxWallet getMakerDepositTx(List<MoneroTxWallet> txs) {
        return getValidDepositTx(txs, getMaker());
    }

    private MoneroTxWallet getTakerDepositTx(List<MoneroTxWallet> txs) {
        return getValidDepositTx(txs, getTaker());
    }

    private MoneroTxWallet getBuyerDepositTx(List<MoneroTxWallet> txs) {
        return getValidDepositTx(txs, getBuyer());
    }

    private MoneroTxWallet getSellerDepositTx(List<MoneroTxWallet> txs) {
        return getValidDepositTx(txs, getSeller());
    }

    private MoneroTxWallet getValidDepositTx(List<MoneroTxWallet> txs, TradePeer peer) {
        for (MoneroTxWallet tx : txs) {
            if (tx.getHash().equals(peer.getDepositTxHash()) && !Boolean.TRUE.equals(tx.isFailed())) {
                return tx;
            }
        }
        return null;
    }

    private static boolean isSeen(MoneroTx tx) {
        if (tx == null) return false;
        if (Boolean.TRUE.equals(tx.isFailed())) return false;
        if (!Boolean.TRUE.equals(tx.inTxPool()) && !Boolean.TRUE.equals(tx.isConfirmed())) return false;
        return true;
    }

    private State getDepositsState(MoneroTxWallet makerDepositTx, MoneroTxWallet takerDepositTx) {
        if (makerDepositTx == null || (!hasBuyerAsTakerWithoutDeposit() && takerDepositTx == null)) return State.ARBITRATOR_PUBLISHED_DEPOSIT_TXS;
        if (makerDepositTx.isFailed() || (!hasBuyerAsTakerWithoutDeposit() && takerDepositTx.isFailed())) return State.ARBITRATOR_PUBLISHED_DEPOSIT_TXS;
        if (makerDepositTx.getNumConfirmations() == null || (!hasBuyerAsTakerWithoutDeposit() && takerDepositTx.getNumConfirmations() == null)) return State.ARBITRATOR_PUBLISHED_DEPOSIT_TXS;
        if (makerDepositTx.getNumConfirmations() >= NUM_BLOCKS_DEPOSITS_FINALIZED && (hasBuyerAsTakerWithoutDeposit() || takerDepositTx.getNumConfirmations() >= NUM_BLOCKS_DEPOSITS_FINALIZED)) return State.DEPOSIT_TXS_FINALIZED_IN_BLOCKCHAIN;
        if (makerDepositTx.getNumConfirmations() >= XmrWalletService.NUM_BLOCKS_UNLOCK && (hasBuyerAsTakerWithoutDeposit() || takerDepositTx.getNumConfirmations() >= XmrWalletService.NUM_BLOCKS_UNLOCK)) return State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN;
        if (makerDepositTx.isConfirmed() && (hasBuyerAsTakerWithoutDeposit() || takerDepositTx.isConfirmed())) return State.DEPOSIT_TXS_CONFIRMED_IN_BLOCKCHAIN;
        if (isSeen(makerDepositTx) && (hasBuyerAsTakerWithoutDeposit() || isSeen(takerDepositTx))) return State.DEPOSIT_TXS_SEEN_IN_NETWORK;
        return State.ARBITRATOR_PUBLISHED_DEPOSIT_TXS;
    }

    // returns the payout state evidenced by the tx, or null if the tx carries no chain state (e.g. described txs)
    private static PayoutState getPayoutState(MoneroTx payoutTx) {
        if (Boolean.TRUE.equals(payoutTx.isFailed())) return PayoutState.PAYOUT_UNPUBLISHED;
        if (payoutTx.getNumConfirmations() != null) {
            if (payoutTx.getNumConfirmations() >= NUM_BLOCKS_PAYOUT_FINALIZED) return PayoutState.PAYOUT_FINALIZED;
            if (payoutTx.getNumConfirmations() >= XmrWalletService.NUM_BLOCKS_UNLOCK) return PayoutState.PAYOUT_UNLOCKED;
        }
        if (Boolean.TRUE.equals(payoutTx.isConfirmed())) return PayoutState.PAYOUT_CONFIRMED;
        if (Boolean.TRUE.equals(payoutTx.isRelayed()) || Boolean.TRUE.equals(payoutTx.inTxPool())) return PayoutState.PAYOUT_PUBLISHED;
        return null;
    }

    // TODO: wallet is sometimes missing balance or deposits, due to reorgs, specific daemon connections, not saving?
    public void recoverIfMissingWalletData() {
        synchronized (walletLock) {
            if (isWalletMissingData()) {
                log.warn("Wallet is missing data for {} {}, attempting to recover", getClass().getSimpleName(), getShortId());

                // force restart wallet
                forceRestartTradeWallet();

                // skip if payout published in the meantime
                if (isPayoutPublished()) return;

                // rescan blockchain
                rescanBlockchain();

                // must import multisig hex after rescan blockchain
                log.warn("Importing multisig hex after rescanning blockchain for {} {}", getClass().getSimpleName(), getShortId());
                updateWallet();

                // check again if missing data
                if (isWalletMissingData()) throw new IllegalStateException("Wallet is still missing data after attempting recovery for " + getClass().getSimpleName() + " " + getShortId());
            }
        }
    }

    public void rescanBlockchain() {
        synchronized (walletLock) {
            if (getWallet() == null) throw new IllegalStateException("Cannot rescan blockchain because trade wallet doesn't exist for " + getClass().getSimpleName() + ", " + getId());
            if (getWallet().getDaemonConnection() == null) throw new RuntimeException("Cannot rescan blockchain because trade wallet is not connected to a Monero daemon for " + getClass().getSimpleName() + ", " + getId());
            MoneroRpcConnection sourceConnection = xmrConnectionService.getConnection();
            Long timeout = null;
            try {

                // extend rpc timeout for rescan
                if (wallet instanceof MoneroWalletRpc) {
                    timeout = ((MoneroWalletRpc) wallet).getRpcConnection().getTimeout();
                    ((MoneroWalletRpc) wallet).getRpcConnection().setTimeout(EXTENDED_RPC_TIMEOUT_MS);
                }

                // rescan blockchain
                log.warn("Rescanning blockchain for {} {}", getClass().getSimpleName(), getShortId());
                ReentrantLock daemonLock = HavenoUtils.acquireDaemonLock(); // lock on daemon because rescan reprocesses the blockchain
                try {
                    wallet.rescanBlockchain();
                } finally {
                    HavenoUtils.releaseDaemonLock(daemonLock);
                }
            } catch (Exception e) {
                log.warn("Error rescanning blockchain for {} {}, errorMessage={}", getClass().getSimpleName(), getShortId(), e.getMessage());
                if (HavenoUtils.isUnresponsive(e)) handleWalletError(e, true, false, sourceConnection, true);
                throw e;
            } finally {

                // restore rpc timeout
                if (wallet instanceof MoneroWalletRpc) {
                    ((MoneroWalletRpc) wallet).getRpcConnection().setTimeout(timeout);
                }
            }
        }
    }

    private void rescanSpent(boolean logInfoLevel) {
        if (!(wallet instanceof MoneroWalletRpc) && !xmrConnectionService.isTrustedDaemon()) return; // native wallets can only trust a local daemon
        synchronized (walletLock) {
            if (getWallet() == null) throw new IllegalStateException("Cannot rescan spent outputs because trade wallet doesn't exist for " + getClass().getSimpleName() + ", " + getId());
            if (getWallet().getDaemonConnection() == null) throw new RuntimeException("Cannot rescan spent outputs because trade wallet is not connected to a Monero daemon for " + getClass().getSimpleName() + ", " + getId());
            MoneroRpcConnection sourceConnection = xmrConnectionService.getConnection();
            Long timeout = null;
            try {

                // extend rpc timeout for rescan
                if (wallet instanceof MoneroWalletRpc) {
                    timeout = ((MoneroWalletRpc) wallet).getRpcConnection().getTimeout();
                    ((MoneroWalletRpc) wallet).getRpcConnection().setTimeout(EXTENDED_RPC_TIMEOUT_MS);
                }

                // rescan spent outputs
                if (logInfoLevel) log.info("Rescanning spent outputs for {} {}", getClass().getSimpleName(), getShortId());
                ReentrantLock daemonLock = HavenoUtils.acquireDaemonLock(); // lock on daemon because rescan queries key images
                try {
                    wallet.rescanSpent();
                } finally {
                    HavenoUtils.releaseDaemonLock(daemonLock);
                }
                if (logInfoLevel) log.info("Done rescanning spent outputs for {} {}", getClass().getSimpleName(), getShortId());
                saveWalletIfElapsedTime();
            } catch (Exception e) {
                log.warn("Error rescanning spent outputs for {} {}, errorMessage={}", getClass().getSimpleName(), getShortId(), e.getMessage());
                if (HavenoUtils.isUnresponsive(e)) handleWalletError(e, true, false, sourceConnection, true);
                throw e;
            } finally {

                // restore rpc timeout
                if (wallet instanceof MoneroWalletRpc) {
                    ((MoneroWalletRpc) wallet).getRpcConnection().setTimeout(timeout);
                }
            }
        }
    }

    private boolean isWalletMissingData() {
        synchronized (walletLock) {
            if (getWallet() == null) throw new IllegalStateException("Cannot check for missing wallet data for trade wallet because it doesn't exist for " + getClass().getSimpleName() + " " + getId());
            if (!isDepositsUnlocked() || isPayoutPublished()) return false;
            if (getMakerDepositTx() == null) {
                log.warn("Missing maker deposit tx for {} {}", getClass().getSimpleName(), getId());
                return true;
            }
            if (getTakerDepositTx() == null && !hasBuyerAsTakerWithoutDeposit()) {
                log.warn("Missing taker deposit tx for {} {}", getClass().getSimpleName(), getId());
                return true;
            }
            if (wallet.getBalance().equals(BigInteger.ZERO)) {
                doPollWallet(); // poll once more to be sure
                if (isPayoutPublished()) return false; // payout can become published while checking balance
                log.warn("Wallet balance is zero for {} {}", getClass().getSimpleName(), getId());
                return true;
            }
            return false;
        }
    }

    private void setStateDepositsSeen() {
        if (getState().ordinal() < State.DEPOSIT_TXS_SEEN_IN_NETWORK.ordinal()) setState(State.DEPOSIT_TXS_SEEN_IN_NETWORK);
    }

    private void setStateDepositsConfirmed() {
        if (!isDepositsConfirmed()) setState(State.DEPOSIT_TXS_CONFIRMED_IN_BLOCKCHAIN);
    }

    private void setStateDepositsUnlocked() {
        if (!isDepositsUnlocked()) setState(State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN);
    }

    private void setStateDepositsFinalized() {
        if (!isPaymentSent() && !isDepositsFinalized()) setStateIfValidTransitionTo(State.DEPOSIT_TXS_FINALIZED_IN_BLOCKCHAIN); // do not revert state if payment already sent
        try {
            maybeUpdateTradePeriod();
        } catch (Exception e) {
            log.warn("Error updating trade period after deposits finalized for {} {}: {}", getClass().getSimpleName(), getId(), e.getMessage());
        }
    }

    private void setPayoutStatePublished() {
        if (!isPayoutPublished()) setPayoutState(PayoutState.PAYOUT_PUBLISHED);
    }

    private void setPayoutStateConfirmed() {
        if (!isPayoutConfirmed()) setPayoutState(PayoutState.PAYOUT_CONFIRMED);
    }

    private void setPayoutStateUnlocked() {
        if (!isPayoutUnlocked()) setPayoutState(PayoutState.PAYOUT_UNLOCKED);
    }

    private void setPayoutStateFinalized() {
        if (!isPayoutFinalized()) setPayoutState(PayoutState.PAYOUT_FINALIZED);
    }

    private Trade getTrade() {
        return this;
    }

    /**
     * Listen to block notifications from the main wallet in order to sync
     * idling trade wallets if necessary.
     */
    private class IdleBlockPoller extends MoneroWalletListener {

        boolean processing = false;

        @Override
        public void onNewBlock(long height) {
            if (isShutDownStarted) return;
            ThreadUtils.submitToPool(() -> {

                // skip rapid succession blocks
                synchronized (this) {
                    if (processing) return;
                    processing = true;
                }

                try {

                    // skip unless idling or waiting for finalization
                    if (isShutDownStarted || !isInitialized || !wasWalletPolledProperty.get() || !isIdling() || (isDepositsFinalized() && (!isPayoutPublished() || isPayoutFinalized())))  {
                        return;
                    }

                    // get payout height if unknown
                    if (payoutHeight == null && getPayoutTxId() != null && isPayoutPublished()) {
                        synchronized (IDLE_BLOCK_POLLER_LOCK) {
                            MoneroTx tx = xmrConnectionService.getTx(getPayoutTxId());
                            if (tx == null) log.warn("Payout tx not found for {} {}, txId={}", getTrade().getClass().getSimpleName(), getId(), getPayoutTxId());
                            else if (tx.isConfirmed()) payoutHeight = tx.getHeight();
                        }
                    }

                    // update if idling wallet is expected to change state
                    long currentHeight = xmrConnectionService.getTargetHeight() - 1;
                    boolean depositsFinalizeExpected = !isDepositsFinalized() && (currentHeight - getDepositsConfirmedHeight() >= NUM_BLOCKS_DEPOSITS_FINALIZED);
                    boolean payoutConfirmExpected = payoutHeight != null && !isPayoutConfirmed() && currentHeight >= payoutHeight;
                    boolean payoutUnlockExpected = payoutHeight != null && !isPayoutUnlocked() && currentHeight >= payoutHeight + XmrWalletService.NUM_BLOCKS_UNLOCK;
                    boolean payoutFinalizeExpected = payoutHeight != null && !isPayoutFinalized() && currentHeight >= payoutHeight + NUM_BLOCKS_PAYOUT_FINALIZED;
                    if (depositsFinalizeExpected || payoutConfirmExpected || payoutUnlockExpected || payoutFinalizeExpected) {
                        log.info("Updating idle trade wallet for {} {}", getTrade().getClass().getSimpleName(), getId());
                        updateWalletAux(logWalletFunctionsAtInfoLevel(), true, true);
                    }
                } catch (Exception e) {
                    if (!isInitialized || isShutDownStarted) return;
                    if (Boolean.TRUE.equals(xmrConnectionService.isConnected())) {
                        log.warn("Error updating idle trade wallet for {} {}: {}. Monerod={}\n", getClass().getSimpleName(), getId(), e.getMessage(), getXmrWalletService().getXmrConnectionService().getConnection());
                    };
                } finally {
                    processing = false;
                }
            });
        }
    }

    private void onDepositRequested() {
        if (!isArbitrator()) startPolling(); // peers start polling after deposits requested
    }

    private void onDepositsPublished() {

        // arbitrator starts polling after deposits published
        if (isArbitrator()) {
            startPolling();
            return;
        }

        // close open offer or reset address entries
        if (this instanceof MakerTrade) {
            processModel.getOpenOfferManager().closeSpentOffer(getOffer());

            // TODO: use language translation
            // TODO: this will send notification if deposits are reverted to published
            HavenoUtils.notificationService.sendTradeNotification(this, Phase.DEPOSITS_PUBLISHED, "Offer Taken", "Your offer " + offer.getId() + " has been accepted"); 
        } else {
            getXmrWalletService().resetAddressEntriesForOpenOffer(getId());
        }
        
        // process off thread
        ThreadUtils.submitToPool(() -> {

            // freeze outputs until spent
            xmrWalletService.freezeOutputs(getSelf().getReserveTxKeyImages());

            // release offer inputs not spent by the deposit tx; failed-trade restoration reconciles after restoring ownership
            if (this instanceof MakerTrade && processModel.getTradeManager().hasOpenTrade(this)) {
                try {
                    xmrWalletService.fixReservedOutputs(offer.getOfferPayload().getReserveTxKeyImages());
                } catch (Exception e) {
                    log.warn("Error updating reserved outputs after publishing deposits for trade {}", getId(), e);
                }
            }
            
            // backup trade wallet after creation
            maybeBackupWallet();
        });
    }

    private void onDepositsConfirmed() {
        HavenoUtils.notificationService.sendTradeNotification(this, Phase.DEPOSITS_CONFIRMED, "Trade Deposits Confirmed", "The deposit transactions have confirmed");
    }

    private void onDepositsUnlocked() {
        HavenoUtils.notificationService.sendTradeNotification(this, Phase.DEPOSITS_UNLOCKED, "Trade Deposits Unlocked", "The deposit transactions have unlocked");
    }

    private void onDepositsFinalized() {
        HavenoUtils.notificationService.sendTradeNotification(this, Phase.DEPOSITS_FINALIZED, "Trade Deposits Finalized", "The deposit transactions have finalized");
    }

    private void onPaymentSent() {
        HavenoUtils.notificationService.sendTradeNotification(this, Phase.PAYMENT_SENT, "Payment Sent", "The buyer has sent the payment");
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // PROTO BUFFER
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Override
    public Message toProtoMessage() {
        protobuf.Trade.Builder builder = protobuf.Trade.newBuilder()
                .setOffer(offer.toProtoMessage())
                .setTakeOfferDate(takeOfferDate)
                .setPaymentSentDate(paymentSentDate)
                .setPaymentReceivedDate(paymentReceivedDate)
                .setProcessModel(processModel.toProtoMessage())
                .setAmount(amount)
                .setPrice(price)
                .setState(Trade.State.toProtoMessage(state))
                .setPayoutState(Trade.PayoutState.toProtoMessage(payoutState))
                .setDisputeState(Trade.DisputeState.toProtoMessage(disputeState))
                .setPeriodState(Trade.TradePeriodState.toProtoMessage(periodState))
                .setLockTime(lockTime)
                .setStartTime(startTime)
                .setUid(uid)
                .setIsCompleted(isCompleted)
                .setCompletedRevision(completedRevision)
                .setTradeStatisticsPublishTime(tradeStatisticsPublishTime)
                .setTradeStatisticsPublished(tradeStatisticsPublished)
                .setTakerSignAgeVerified(takerSignAgeVerified);

        synchronized (getChatMessages()) {
            builder.addAllChatMessage(getChatMessages().stream()
                        .map(msg -> msg.toProtoNetworkEnvelope().getChatMessage())
                        .collect(Collectors.toList()));
        }

        Optional.ofNullable(payoutTxId).ifPresent(builder::setPayoutTxId);
        Optional.ofNullable(contract).ifPresent(e -> builder.setContract(contract.toProtoMessage()));
        Optional.ofNullable(contractAsJson).ifPresent(builder::setContractAsJson);
        Optional.ofNullable(contractHash).ifPresent(e -> builder.setContractHash(ByteString.copyFrom(contractHash)));
        Optional.ofNullable(errorMessage).ifPresent(builder::setErrorMessage);
        Optional.ofNullable(counterCurrencyTxId).ifPresent(e -> builder.setCounterCurrencyTxId(counterCurrencyTxId));
        Optional.ofNullable(mediationResultState).ifPresent(e -> builder.setMediationResultState(MediationResultState.toProtoMessage(mediationResultState)));
        Optional.ofNullable(refundResultState).ifPresent(e -> builder.setRefundResultState(RefundResultState.toProtoMessage(refundResultState)));
        Optional.ofNullable(payoutTxHex).ifPresent(e -> builder.setPayoutTxHex(payoutTxHex));
        Optional.ofNullable(payoutTxKey).ifPresent(e -> builder.setPayoutTxKey(payoutTxKey));
        Optional.ofNullable(counterCurrencyExtraData).ifPresent(e -> builder.setCounterCurrencyExtraData(counterCurrencyExtraData));
        Optional.ofNullable(challenge).ifPresent(e -> builder.setChallenge(challenge));
        Optional.ofNullable(payoutHeight).ifPresent(builder::setPayoutHeight);
        return builder.build();
    }

    public static Trade fromProto(Trade trade, protobuf.Trade proto, CoreProtoResolver coreProtoResolver) {
        trade.setTakeOfferDate(proto.getTakeOfferDate());
        trade.paymentSentDate = proto.getPaymentSentDate();
        trade.paymentReceivedDate = proto.getPaymentReceivedDate();
        trade.setState(State.fromProto(proto.getState()));
        trade.setPayoutState(PayoutState.fromProto(proto.getPayoutState()));
        trade.setDisputeState(DisputeState.fromProto(proto.getDisputeState()));
        trade.setPeriodState(TradePeriodState.fromProto(proto.getPeriodState()));
        trade.setPayoutTxId(ProtoUtil.stringOrNullFromProto(proto.getPayoutTxId()));
        trade.setPayoutTxHex(ProtoUtil.stringOrNullFromProto(proto.getPayoutTxHex()));
        trade.setPayoutTxKey(ProtoUtil.stringOrNullFromProto(proto.getPayoutTxKey()));
        trade.setContract(proto.hasContract() ? Contract.fromProto(proto.getContract(), coreProtoResolver) : null);
        trade.setContractAsJson(ProtoUtil.stringOrNullFromProto(proto.getContractAsJson()));
        trade.setContractHash(ProtoUtil.byteArrayOrNullFromProto(proto.getContractHash()));
        trade.setErrorMessage(ProtoUtil.stringOrNullFromProto(proto.getErrorMessage()));
        trade.setCounterCurrencyTxId(proto.getCounterCurrencyTxId().isEmpty() ? null : proto.getCounterCurrencyTxId());
        trade.setMediationResultState(MediationResultState.fromProto(proto.getMediationResultState()));
        trade.setRefundResultState(RefundResultState.fromProto(proto.getRefundResultState()));
        trade.setLockTime(proto.getLockTime());
        trade.setStartTime(proto.getStartTime());
        trade.setCounterCurrencyExtraData(ProtoUtil.stringOrNullFromProto(proto.getCounterCurrencyExtraData()));
        trade.isCompleted = proto.getIsCompleted();
        trade.completedRevision = proto.getCompletedRevision();
        trade.tradeStatisticsPublishTime = proto.getTradeStatisticsPublishTime();
        trade.tradeStatisticsPublished = proto.getTradeStatisticsPublished();
        trade.takerSignAgeVerified = proto.getTakerSignAgeVerified();
        trade.payoutHeight = proto.getPayoutHeight() == 0 || !trade.isPayoutConfirmed() ? null : proto.getPayoutHeight(); // drop a height stored without a confirmed payout, e.g. after a reorg, so pool checks resume

        // a peer's node address is the contract's, also where an earlier version moved it
        if (trade.contract != null) {
            if (!trade.isBuyer()) trade.getBuyer().setNodeAddress(trade.contract.getBuyerNodeAddress());
            if (!trade.isSeller()) trade.getSeller().setNodeAddress(trade.contract.getSellerNodeAddress());
            if (!trade.isArbitrator()) trade.getArbitrator().setNodeAddress(trade.contract.getArbitratorNodeAddress());
        }

        trade.chatMessages.addAll(proto.getChatMessageList().stream()
                .map(ChatMessage::fromPayloadProto)
                .collect(Collectors.toList()));

        return trade;
    }

    @Override
    public String toString() {
        return "Trade{" +
                "\n     offer=" + offer +
                ",\n     totalTxFee=" + getTotalTxFee() +
                ",\n     takeOfferDate=" + takeOfferDate +
                ",\n     processModel=" + processModel +
                ",\n     payoutTxId='" + payoutTxId + '\'' +
                ",\n     amount=" + amount +
                ",\n     tradePrice=" + price +
                ",\n     state=" + state +
                ",\n     payoutState=" + payoutState +
                ",\n     disputeState=" + disputeState +
                ",\n     tradePeriodState=" + periodState +
                ",\n     contract=" + contract +
                ",\n     contractAsJson='" + contractAsJson + '\'' +
                ",\n     contractHash=" + Utilities.bytesAsHexString(contractHash) +
                ",\n     errorMessage='" + errorMessage + '\'' +
                ",\n     counterCurrencyTxId='" + counterCurrencyTxId + '\'' +
                ",\n     counterCurrencyExtraData='" + counterCurrencyExtraData + '\'' +
                ",\n     chatMessages=" + chatMessages +
                ",\n     xmrWalletService=" + xmrWalletService +
                ",\n     stateProperty=" + stateProperty +
                ",\n     statePhaseProperty=" + phaseProperty +
                ",\n     disputeStateProperty=" + disputeStateProperty +
                ",\n     tradePeriodStateProperty=" + tradePeriodStateProperty +
                ",\n     errorMessageProperty=" + errorMessageProperty +
                ",\n     payoutTx=" + payoutTx +
                ",\n     amount=" + amount +
                ",\n     tradeAmountProperty=" + tradeAmountProperty +
                ",\n     tradeVolumeProperty=" + tradeVolumeProperty +
                ",\n     mediationResultState=" + mediationResultState +
                ",\n     mediationResultStateProperty=" + mediationResultStateProperty +
                ",\n     lockTime=" + lockTime +
                ",\n     startTime=" + startTime +
                ",\n     refundResultState=" + refundResultState +
                ",\n     refundResultStateProperty=" + refundResultStateProperty +
                ",\n     isCompleted=" + isCompleted +
                ",\n     challenge='" + challenge + '\'' +
                "\n}";
    }
}
