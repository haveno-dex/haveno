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


import java.math.BigInteger;

import haveno.common.taskrunner.TaskRunner;
import haveno.core.trade.Trade;
import haveno.core.trade.messages.DepositResponse;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class ProcessDepositResponse extends TradeTask {
    
    @SuppressWarnings({"unused"})
    public ProcessDepositResponse(TaskRunner taskHandler, Trade trade) {
        super(taskHandler, trade);
    }

    @Override
    protected void run() {
        try {
          runInterceptHook();

          // ignore if deposits confirmed
          if (trade.isDepositsConfirmed()) {
            complete();
            return;
          }

          // handle error
          DepositResponse message = (DepositResponse) processModel.getTradeMessage();
          if (message.getErrorMessage() != null) {
            log.warn("Deposit response has error message for {} {}: {}", trade.getClass().getSimpleName(), trade.getShortId(), message.getErrorMessage());

            // a maker's scheduled error handling goes on by polling the wallet for the deposit txs, which the failed state stops
            boolean isPolledForErrorHandling = trade.isMaker() && trade.isProtocolErrorHandlingScheduled() && trade.getMaker().getDepositTxHash() != null && (trade.getTaker().getDepositTxHash() != null || trade.hasBuyerAsTakerWithoutDeposit());
            if (!isPolledForErrorHandling) trade.setStateIfValidTransitionTo(Trade.State.PUBLISH_DEPOSIT_TX_REQUEST_FAILED);
            trade.setInitError(new RuntimeException(message.getErrorMessage()));
            complete();
            return;
          }

          // publish deposit transaction for redundancy
          try {
            model.getXmrWalletService().getMonerod().submitTxHex(trade.getSelf().getDepositTxHex());
          } catch (Exception e) {
            log.warn("Failed to redundantly publish deposit transaction for {} {}: {}", trade.getClass().getSimpleName(), trade.getShortId(), e.getMessage());
          }

          // record security deposits
          trade.getBuyer().setSecurityDeposit(BigInteger.valueOf(message.getBuyerSecurityDeposit()));
          trade.getSeller().setSecurityDeposit(BigInteger.valueOf(message.getSellerSecurityDeposit()));

          // set success state
          trade.setStateIfValidTransitionTo(Trade.State.ARBITRATOR_PUBLISHED_DEPOSIT_TXS);
          processModel.getTradeManager().requestPersistence();

          // update balances
          trade.getXmrWalletService().updateBalanceListeners();
          complete();
        } catch (Throwable t) {
          failed(t);
        }
    }
}
