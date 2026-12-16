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

import haveno.common.app.Version;
import haveno.common.handlers.ErrorMessageHandler;
import haveno.common.handlers.ResultHandler;
import haveno.common.taskrunner.TaskRunner;
import haveno.core.offer.availability.DisputeAgentSelection;
import haveno.core.support.dispute.arbitration.arbitrator.Arbitrator;
import haveno.core.trade.Trade;
import haveno.core.trade.messages.InitTradeRequest;
import haveno.core.xmr.model.XmrAddressEntry;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.SendDirectMessageListener;
import lombok.extern.slf4j.Slf4j;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@Slf4j
public class MakerSendInitTradeRequestToArbitrator extends TradeTask {

    @SuppressWarnings({"unused"})
    public MakerSendInitTradeRequestToArbitrator(TaskRunner taskHandler, Trade trade) {
        super(taskHandler, trade);
    }

    @Override
    protected void run() {
        try {
            runInterceptHook();

            // get random arbitrator
            Arbitrator arbitrator = DisputeAgentSelection.getRandomArbitrator(processModel.getArbitratorManager());
            if (arbitrator == null) {
                failed("Could not get random arbitrator to send " + InitTradeRequest.class.getSimpleName() + " for offer " + trade.getId());
                return;
            }

            // send request to available arbitrators until success
            sendInitTradeRequests(arbitrator.getNodeAddress(), new HashSet<NodeAddress>(), () -> {
                trade.addInitProgressStep();
                complete();
            }, (errorMessage) -> {
                log.warn("Cannot initialize trade with arbitrators: " + errorMessage);
                failed(errorMessage);
            });
        } catch (Throwable t) {
          failed(t);
        }
    }

    private void sendInitTradeRequests(NodeAddress arbitratorNodeAddress, Set<NodeAddress> excludedArbitrators, ResultHandler resultHandler, ErrorMessageHandler errorMessageHandler) {
        try {
            sendInitTradeRequest(arbitratorNodeAddress, new SendDirectMessageListener() {
                @Override
                public void onArrived() {
                    log.info("{} arrived at arbitrator: offerId={}", InitTradeRequest.class.getSimpleName(), trade.getId());

                    // check if trade still exists
                    if (!processModel.getTradeManager().hasOpenTrade(trade)) {
                        errorMessageHandler.handleErrorMessage("Trade protocol no longer exists, tradeId=" + trade.getId());
                        return;
                    }
                    resultHandler.handleResult();
                }

                // if unavailable, try alternative arbitrator
                @Override
                public void onFault(String errorMessage) {
                    log.warn("Arbitrator unavailable: address={}, error={}", arbitratorNodeAddress, errorMessage);
                    tryAlternativeArbitrator(arbitratorNodeAddress, excludedArbitrators, resultHandler, errorMessageHandler);
                }
            });
        } catch (Exception e) {
            // an arbitrator rejected before sending (e.g. sharing an identity with a trader) is excluded like an unavailable one
            log.warn("Cannot send {} to arbitrator: address={}, error={}", InitTradeRequest.class.getSimpleName(), arbitratorNodeAddress, e.getMessage());
            tryAlternativeArbitrator(arbitratorNodeAddress, excludedArbitrators, resultHandler, errorMessageHandler);
        }
    }

    private void tryAlternativeArbitrator(NodeAddress excludedArbitrator, Set<NodeAddress> excludedArbitrators, ResultHandler resultHandler, ErrorMessageHandler errorMessageHandler) {
        excludedArbitrators.add(excludedArbitrator);

        // check if trade still exists
        if (!processModel.getTradeManager().hasOpenTrade(trade)) {
            errorMessageHandler.handleErrorMessage("Trade protocol no longer exists, tradeId=" + trade.getId());
            return;
        }

        Arbitrator altArbitrator = DisputeAgentSelection.getRandomArbitrator(processModel.getArbitratorManager(), excludedArbitrators);
        if (altArbitrator == null) {
            errorMessageHandler.handleErrorMessage("Cannot take offer because no arbitrators are available");
            return;
        }
        log.info("Using alternative arbitrator {}", altArbitrator.getNodeAddress());
        sendInitTradeRequests(altArbitrator.getNodeAddress(), excludedArbitrators, resultHandler, errorMessageHandler);
    }

    private void sendInitTradeRequest(NodeAddress arbitratorNodeAddress, SendDirectMessageListener listener) {

        // get registered arbitrator
        Arbitrator arbitrator = processModel.getUser().getAcceptedArbitratorByAddress(arbitratorNodeAddress);
        if (arbitrator == null) throw new RuntimeException("Node address " + arbitratorNodeAddress + " is not a registered arbitrator");

        // set pub keys
        processModel.getArbitrator().setPubKeyRing(arbitrator.getPubKeyRing());
        trade.getArbitrator().setNodeAddress(arbitratorNodeAddress);
        trade.getArbitrator().setPubKeyRing(processModel.getArbitrator().getPubKeyRing());

        // re-check identities now that the arbitrator is known, since it was unset when the maker processed the request
        trade.verifyPeerIdentitiesDiffer();

        // create request to arbitrator
        InitTradeRequest takerRequest = (InitTradeRequest) processModel.getTradeMessage(); // taker's InitTradeRequest to maker
        InitTradeRequest arbitratorRequest = new InitTradeRequest(
                takerRequest.getTradeProtocolVersion(),
                trade.getId(),
                trade.getAmount().longValueExact(),
                trade.getPrice().getValue(),
                trade.getOffer().getOfferPayload().getPaymentMethodId(),
                trade.getProcessModel().getAccountId(),
                takerRequest.getTakerAccountId(),
                trade.getOffer().getOfferPayload().getMakerPaymentAccountId(),
                takerRequest.getTakerPaymentAccountId(),
                trade.getTaker().getPubKeyRing(),
                UUID.randomUUID().toString(),
                Version.getP2PMessageVersion(),
                null,
                null,
                trade.getTakeOfferDate().getTime(), // maker's date is used as shared timestamp
                trade.getMaker().getNodeAddress(),
                trade.getTaker().getNodeAddress(),
                trade.getArbitrator().getNodeAddress(),
                trade.getSelf().getReserveTxHash(),
                trade.getSelf().getReserveTxHex(),
                trade.getSelf().getReserveTxKey(),
                model.getXmrWalletService().getOrCreateAddressEntry(trade.getOffer().getId(), XmrAddressEntry.Context.TRADE_PAYOUT).getAddressString(),
                trade.getChallenge());

        // send request to arbitrator
        processModel.getInitTradeRequestUids().add(arbitratorRequest.getUid());
        log.info("Sending {} with offerId {} and uid {} to arbitrator {}", arbitratorRequest.getClass().getSimpleName(), arbitratorRequest.getOfferId(), arbitratorRequest.getUid(), trade.getArbitrator().getNodeAddress());
        processModel.getP2PService().sendEncryptedDirectMessage(
                arbitratorNodeAddress,
                arbitrator.getPubKeyRing(),
                arbitratorRequest,
                listener,
                DisputeAgentSelection.getAckTimeoutSeconds(processModel.getArbitratorManager())
        );
    }
}
