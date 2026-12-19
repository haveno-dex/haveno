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

package haveno.core.trade.protocol.tasks;

import haveno.common.taskrunner.TaskRunner;
import haveno.core.account.sign.SignedWitness;
import haveno.core.support.dispute.Dispute;
import haveno.core.trade.BuyerTrade;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.Trade;
import haveno.core.trade.messages.PaymentReceivedMessage;
import haveno.core.trade.messages.PaymentSentMessage;
import haveno.core.util.Validator;
import lombok.extern.slf4j.Slf4j;

import static com.google.common.base.Preconditions.checkNotNull;

@Slf4j
public class ProcessPaymentReceivedMessage extends TradeTask {

    public ProcessPaymentReceivedMessage(TaskRunner<Trade> taskHandler, Trade trade) {
        super(taskHandler, trade);
    }

    @Override
    protected void run() {
        try {
            runInterceptHook();

            log.debug("current trade state " + trade.getState());
            PaymentReceivedMessage message = (PaymentReceivedMessage) processModel.getTradeMessage();
            checkNotNull(message);
            Validator.checkTradeId(processModel.getOfferId(), message);

            // verify signature of payment received message
            HavenoUtils.verifyPaymentReceivedMessage(trade, message);
            trade.requestPersistence();

            // ack and complete if already processed
            if (trade.isPaymentReceivedMessageProcessed() && trade.isPayoutPublished()) {
                log.warn("Received another PaymentReceivedMessage which was already processed, ACKing");
                complete();
                return;
            }

            // set state to confirmed payment receipt before processing
            trade.setStateIfValidTransitionTo(Trade.State.SELLER_CONFIRMED_PAYMENT_RECEIPT);

            // cannot process until wallet sees deposits unlocked
            if (!trade.isDepositsUnlocked()) {
                trade.updateWallet();
                if (!trade.isDepositsUnlocked()) {
                    throw new RuntimeException("Cannot process PaymentReceivedMessage until the trade wallet sees that the deposits are unlocked for " + trade.getClass().getSimpleName() + " " + trade.getId());
                }
            }

            // set state
            if (!trade.isPayoutPublished()) trade.getSeller().setUpdatedMultisigHex(message.getUpdatedMultisigHex(), true);
            trade.getBuyer().setAccountAgeWitness(message.getBuyerAccountAgeWitness());
            if (trade.isArbitrator() && trade.getBuyer().getPaymentSentMessage() == null) {
                checkNotNull(message.getPaymentSentMessage(), "PaymentSentMessage is null for arbitrator");
                trade.getBuyer().setPaymentSentMessage(message.getPaymentSentMessage());
                trade.getBuyer().setUpdatedMultisigHex(message.getPaymentSentMessage().getUpdatedMultisigHex(), true);
            }
            trade.requestPersistence();

            // process payout tx if not confirmed
            if (!trade.isPayoutConfirmed()) processPayoutTx(message);

            // close open disputes
            if (trade.isPayoutPublished() && trade.getDisputeState().isDisputed()) {
                trade.advanceDisputeState(Trade.DisputeState.DISPUTE_CLOSED);
                for (Dispute dispute : trade.getDisputes()) dispute.setIsClosed();
            }

            // advance state, arbitrator auto completes when payout published
            trade.setStateIfValidTransitionTo(Trade.State.SELLER_SENT_PAYMENT_RECEIVED_MSG);

            // store the signer chain sent in-band so we can validate the signed witness locally (#2182)
            processModel.getAccountAgeWitnessService().addValidSignerChain(message.getSignerChain(), trade.getSeller().getPubKeyRing().getSignaturePubKeyBytes());

            // buyer republishes signed witness for resilience; the data is peer controlled, so it is
            // accepted only if it matches the witness the seller was supposed to create for that trade
            SignedWitness signedWitness = message.getBuyerSignedWitness();
            if (signedWitness != null && trade instanceof BuyerTrade) {
                processModel.getAccountAgeWitnessService().publishOwnSignedWitness(signedWitness, trade);
            }

            // complete
            trade.requestPersistence();
            complete();
        } catch (Throwable t) {

            // handle illegal exception
            if (HavenoUtils.isIllegal(t)) {
                trade.getSeller().setPaymentReceivedMessage(null); // stops reprocessing
                trade.requestPersistence();
            }

            failed(t);
        }
    }

    private void processPayoutTx(PaymentReceivedMessage message) {

        // update wallet
        trade.updateWallet();

        // handle if payout tx not published
        if (!trade.isPayoutPublished()) {

            // nack with updated multisig info if no payout tx provided
            if (message.getUnsignedPayoutTxHex() == null && message.getSignedPayoutTxHex() == null && message.getPayoutTxId() == null) {
                throw new IllegalStateException("No payout tx provided in PaymentReceivedMessage for " + trade.getClass().getSimpleName() + " " + trade.getId());
            }

            // wait to publish payout tx if defer flag set from seller (payout is expected)
            if (message.isDeferPublishPayout()) {
                log.info("Deferring publishing payout tx for {} {}", trade.getClass().getSimpleName(), trade.getId());
                trade.pollWalletNormallyForMs(Trade.POLL_WALLET_NORMALLY_DEFAULT_PERIOD_MS); // override idling
                for (int i = 0; i < 5; i++) {
                    if (trade.isPayoutPublished()) break;
                    HavenoUtils.waitFor(Trade.DEFER_PUBLISH_MS / 5);
                }
                if (!trade.isPayoutPublished()) trade.updateWallet();
            }

            // verify and publish payout tx
            if (!trade.isPayoutPublished()) {
                try {
                    if (message.getSignedPayoutTxHex() != null) {
                        try {
                            log.info("{} {} publishing signed payout tx from seller", trade.getClass().getSimpleName(), trade.getId());
                            trade.processPayoutTx(message.getSignedPayoutTxHex(), false, true); // re-verifies the seller's signed tx against the contract and re-broadcasts it, never creates a conflicting payout
                        } catch (Exception e) {
                            if (message.getPayoutTxId() == null || !trade.isBuyer()) throw e;
                            log.warn("Failed to process seller's signed payout tx for {} {}, observing payout tx {} by id. error={}", trade.getClass().getSimpleName(), trade.getId(), message.getPayoutTxId(), e.getMessage());
                            trade.processBuyerPayout(message.getPayoutTxId()); // buyer can validate payout tx by id with main wallet (in case of multisig issues)
                        }
                    } else if (message.getPayoutTxId() != null && trade.isBuyer()) {
                        trade.processBuyerPayout(message.getPayoutTxId());
                    } else if (trade.isBuyer()) {
                        PaymentSentMessage paymentSentMessage = trade.getArbitrator().getPaymentSentMessage();
                        if (paymentSentMessage == null) throw new RuntimeException("Process model does not have payment sent message for " + trade.getClass().getSimpleName() + " " + trade.getId());
                        if (trade.getPayoutTxHex() == null) { // unsigned
                            log.info("{} {} verifying, signing, and publishing payout tx", trade.getClass().getSimpleName(), trade.getId());
                            trade.processPayoutTx(message.getUnsignedPayoutTxHex(), true, true);
                        } else {
                            log.info("{} {} re-verifying and publishing signed payout tx", trade.getClass().getSimpleName(), trade.getId());
                            trade.processPayoutTx(trade.getPayoutTxHex(), false, true);
                        }
                    } else if (canArbitratorSignPayout(message)) {
                        trade.processPayoutTx(message.getUnsignedPayoutTxHex(), true, true);
                    }
                } catch (Exception e) {
                    HavenoUtils.waitFor(trade.getXmrConnectionService().getRefreshPeriodMs()); // wait to see published tx
                    trade.updateWallet();
                    if (trade.isPayoutPublished()) log.info("Payout tx already published for {} {}", trade.getClass().getName(), trade.getId());
                    else throw e;
                }
            }
        }
    }

    private boolean canArbitratorSignPayout(PaymentReceivedMessage message) {
        // recheck the seller's authorization on every attempt, never substitute a cached payout
        return trade.isArbitrator() && trade.getDisputeState() == Trade.DisputeState.NO_DISPUTE &&
                trade.getPayoutTxHex() == null && trade.getContractHash() != null &&
                message.getUnsignedPayoutTxHex() != null && message.getPaymentSentMessage() != null &&
                message.getArbitratorPayoutSignature() != null && HavenoUtils.isSignatureValid(trade.getSeller().getPubKeyRing(),
                        message.getArbitratorPayoutSignaturePayload(trade.getContractHash()), message.getArbitratorPayoutSignature());
    }
}
