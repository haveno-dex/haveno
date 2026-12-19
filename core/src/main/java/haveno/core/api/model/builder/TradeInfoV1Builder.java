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

package haveno.core.api.model.builder;

import haveno.core.api.model.ContractInfo;
import haveno.core.api.model.OfferInfo;
import haveno.core.api.model.TradeInfo;
import lombok.Getter;

/**
 * A builder helps avoid bungling use of a large TradeInfo constructor
 * argument list.  If consecutive argument values of the same type are not
 * ordered correctly, the compiler won't complain but the resulting bugs could
 * be hard to find and fix.
 */
@Getter
public final class TradeInfoV1Builder {

    private OfferInfo offer;
    private String tradeId;
    private String shortId;
    private long date;
    private String role;
    private boolean isCurrencyForTakerFeeBtc;
    private long totalTxFee;
    private long makerFee;
    private long takerFee;
    private long buyerSecurityDeposit;
    private long sellerSecurityDeposit;
    private long buyerDepositTxFee;
    private long sellerDepositTxFee;
    private long buyerPayoutTxFee;
    private long sellerPayoutTxFee;
    private long buyerPayoutAmount;
    private long sellerPayoutAmount;
    private String makerDepositTxId;
    private String takerDepositTxId;
    private String payoutTxId;
    private long amount;
    private String price;
    private String volume;
    private String arbitratorNodeAddress;
    private String tradePeerNodeAddress;
    private String state;
    private String phase;
    private String periodState;
    private String payoutState;
    private String disputeState;
    private boolean isDepositsPublished;
    private boolean isDepositsConfirmed;
    private boolean isDepositsUnlocked;
    private boolean isDepositsFinalized;
    private boolean depositAmountsValid;
    private boolean isPaymentSent;
    private boolean isPaymentReceived;
    private boolean isPayoutPublished;
    private boolean isPayoutConfirmed;
    private boolean isPayoutUnlocked;
    private boolean isPayoutFinalized;
    private boolean isCompleted;
    private String contractAsJson;
    private ContractInfo contract;
    private String closingStatus;
    private long startTime;
    private long maxDurationMs;
    private long deadlineTime;
    private String buyerCancelState;
    private String sellerCancelState;
    private boolean isCanceled;
    private boolean isCancelSigned;

    public TradeInfoV1Builder withOffer(OfferInfo offer) {
        this.offer = offer;
        return this;
    }

    public TradeInfoV1Builder withTradeId(String tradeId) {
        this.tradeId = tradeId;
        return this;
    }

    public TradeInfoV1Builder withShortId(String shortId) {
        this.shortId = shortId;
        return this;
    }

    public TradeInfoV1Builder withDate(long date) {
        this.date = date;
        return this;
    }

    public TradeInfoV1Builder withRole(String role) {
        this.role = role;
        return this;
    }

    public TradeInfoV1Builder withIsCurrencyForTakerFeeBtc(boolean isCurrencyForTakerFeeBtc) {
        this.isCurrencyForTakerFeeBtc = isCurrencyForTakerFeeBtc;
        return this;
    }

    public TradeInfoV1Builder withTotalTxFee(long totalTxFee) {
        this.totalTxFee = totalTxFee;
        return this;
    }

    public TradeInfoV1Builder withMakerFee(long makerFee) {
        this.makerFee = makerFee;
        return this;
    }

    public TradeInfoV1Builder withTakerFee(long takerFee) {
        this.takerFee = takerFee;
        return this;
    }

    public TradeInfoV1Builder withBuyerSecurityDeposit(long buyerSecurityDeposit) {
        this.buyerSecurityDeposit = buyerSecurityDeposit;
        return this;
    }

    public TradeInfoV1Builder withSellerSecurityDeposit(long sellerSecurityDeposit) {
        this.sellerSecurityDeposit = sellerSecurityDeposit;
        return this;
    }

    public TradeInfoV1Builder withBuyerDepositTxFee(long buyerDepositTxFee) {
        this.buyerDepositTxFee = buyerDepositTxFee;
        return this;
    }

    public TradeInfoV1Builder withSellerDepositTxFee(long sellerDepositTxFee) {
        this.sellerDepositTxFee = sellerDepositTxFee;
        return this;
    }

    public TradeInfoV1Builder withBuyerPayoutTxFee(long buyerPayoutTxFee) {
        this.buyerPayoutTxFee = buyerPayoutTxFee;
        return this;
    }

    public TradeInfoV1Builder withSellerPayoutTxFee(long sellerPayoutTxFee) {
        this.sellerPayoutTxFee = sellerPayoutTxFee;
        return this;
    }

    public TradeInfoV1Builder withBuyerPayoutAmount(long buyerPayoutAmount) {
        this.buyerPayoutAmount = buyerPayoutAmount;
        return this;
    }

    public TradeInfoV1Builder withSellerPayoutAmount(long sellerPayoutAmount) {
        this.sellerPayoutAmount = sellerPayoutAmount;
        return this;
    }

    public TradeInfoV1Builder withMakerDepositTxId(String makerDepositTxId) {
        this.makerDepositTxId = makerDepositTxId;
        return this;
    }

    public TradeInfoV1Builder withTakerDepositTxId(String takerDepositTxId) {
        this.takerDepositTxId = takerDepositTxId;
        return this;
    }

    public TradeInfoV1Builder withPayoutTxId(String payoutTxId) {
        this.payoutTxId = payoutTxId;
        return this;
    }

    public TradeInfoV1Builder withAmount(long amount) {
        this.amount = amount;
        return this;
    }

    public TradeInfoV1Builder withPrice(String price) {
        this.price = price;
        return this;
    }

    public TradeInfoV1Builder withVolume(String volume) {
        this.volume = volume;
        return this;
    }
    
    public TradeInfoV1Builder withState(String state) {
        this.state = state;
        return this;
    }

    public TradeInfoV1Builder withPhase(String phase) {
        this.phase = phase;
        return this;
    }

    public TradeInfoV1Builder withPeriodState(String periodState) {
        this.periodState = periodState;
        return this;
    }

    public TradeInfoV1Builder withPayoutState(String payoutState) {
        this.payoutState = payoutState;
        return this;
    }

    public TradeInfoV1Builder withDisputeState(String disputeState) {
        this.disputeState = disputeState;
        return this;
    }

    public TradeInfoV1Builder withArbitratorNodeAddress(String arbitratorNodeAddress) {
        this.arbitratorNodeAddress = arbitratorNodeAddress;
        return this;
    }

    public TradeInfoV1Builder withTradePeerNodeAddress(String tradePeerNodeAddress) {
        this.tradePeerNodeAddress = tradePeerNodeAddress;
        return this;
    }

    public TradeInfoV1Builder withIsDepositsPublished(boolean isDepositsPublished) {
        this.isDepositsPublished = isDepositsPublished;
        return this;
    }

    public TradeInfoV1Builder withIsDepositsConfirmed(boolean isDepositsConfirmed) {
        this.isDepositsConfirmed = isDepositsConfirmed;
        return this;
    }

    public TradeInfoV1Builder withIsDepositsUnlocked(boolean isDepositsUnlocked) {
        this.isDepositsUnlocked = isDepositsUnlocked;
        return this;
    }

    public TradeInfoV1Builder withIsDepositsFinalized(boolean isDepositsFinalized) {
        this.isDepositsFinalized = isDepositsFinalized;
        return this;
    }

    public TradeInfoV1Builder withDepositAmountsValid(boolean depositAmountsValid) {
        this.depositAmountsValid = depositAmountsValid;
        return this;
    }

    public TradeInfoV1Builder withIsPaymentSent(boolean isPaymentSent) {
        this.isPaymentSent = isPaymentSent;
        return this;
    }

    public TradeInfoV1Builder withIsPaymentReceived(boolean isPaymentReceived) {
        this.isPaymentReceived = isPaymentReceived;
        return this;
    }

    public TradeInfoV1Builder withIsPayoutPublished(boolean isPayoutPublished) {
        this.isPayoutPublished = isPayoutPublished;
        return this;
    }

    public TradeInfoV1Builder withIsPayoutConfirmed(boolean isPayoutConfirmed) {
        this.isPayoutConfirmed = isPayoutConfirmed;
        return this;
    }

    public TradeInfoV1Builder withIsPayoutUnlocked(boolean isPayoutUnlocked) {
        this.isPayoutUnlocked = isPayoutUnlocked;
        return this;
    }

    public TradeInfoV1Builder withIsPayoutFinalized(boolean isPayoutFinalized) {
        this.isPayoutFinalized = isPayoutFinalized;
        return this;
    }

    public TradeInfoV1Builder withIsCompleted(boolean isCompleted) {
        this.isCompleted = isCompleted;
        return this;
    }

    public TradeInfoV1Builder withContractAsJson(String contractAsJson) {
        this.contractAsJson = contractAsJson;
        return this;
    }

    public TradeInfoV1Builder withContract(ContractInfo contract) {
        this.contract = contract;
        return this;
    }

    public TradeInfoV1Builder withClosingStatus(String closingStatus) {
        this.closingStatus = closingStatus;
        return this;
    }

    public TradeInfoV1Builder withStartTime(long startTime) {
        this.startTime = startTime;
        return this;
    }

    public TradeInfoV1Builder withMaxDurationMs(long maxDurationMs) {
        this.maxDurationMs = maxDurationMs;
        return this;
    }

    public TradeInfoV1Builder withDeadlineTime(long deadlineTime) {
        this.deadlineTime = deadlineTime;
        return this;
    }

    public TradeInfoV1Builder withBuyerCancelState(String buyerCancelState) {
        this.buyerCancelState = buyerCancelState;
        return this;
    }

    public TradeInfoV1Builder withSellerCancelState(String sellerCancelState) {
        this.sellerCancelState = sellerCancelState;
        return this;
    }

    public TradeInfoV1Builder withIsCanceled(boolean isCanceled) {
        this.isCanceled = isCanceled;
        return this;
    }

    public TradeInfoV1Builder withIsCancelSigned(boolean isCancelSigned) {
        this.isCancelSigned = isCancelSigned;
        return this;
    }

    public TradeInfo build() {
        return new TradeInfo(this);
    }
}
