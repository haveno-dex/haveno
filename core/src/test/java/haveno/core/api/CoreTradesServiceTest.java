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

package haveno.core.api;

import haveno.common.handlers.ErrorMessageHandler;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferDirection;
import haveno.core.offer.OfferPayload;
import haveno.core.offer.OfferUtil;
import haveno.core.offer.takeoffer.TakeOfferModel;
import haveno.core.payment.PaymentAccount;
import haveno.core.payment.PaymentAccountUtil;
import haveno.core.support.traderchat.TraderChatManager;
import haveno.core.trade.ClosedTradableManager;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.TradeManager;
import haveno.core.trade.TradeUtil;
import haveno.core.user.User;
import haveno.core.xmr.wallet.BtcWalletService;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.math.BigInteger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class CoreTradesServiceTest {

    private static final String ACCOUNT_ID = "accountId";
    private static final String OFFER_ID = "offerId";

    @Test
    public void testTakeOfferIsRefusedAboveTheTakersTradeLimit() {
        // a sell offer of 1 to 2 XMR, which the taker buys
        Offer offer = mock(Offer.class);
        OfferPayload offerPayload = mock(OfferPayload.class);
        when(offer.getOfferPayload()).thenReturn(offerPayload);
        when(offerPayload.getDirection()).thenReturn(OfferDirection.SELL);
        when(offer.getMirroredDirection()).thenReturn(OfferDirection.BUY);
        when(offer.getCounterCurrencyCode()).thenReturn("USD");
        when(offer.getMinAmount()).thenReturn(xmr(1));
        when(offer.getAmount()).thenReturn(xmr(2));

        // the taker can buy up to 1.5 XMR and sell any amount of the offer
        PaymentAccount paymentAccount = mock(PaymentAccount.class);
        User user = mock(User.class);
        when(user.getPaymentAccount(ACCOUNT_ID)).thenReturn(paymentAccount);
        OfferUtil offerUtil = mock(OfferUtil.class);
        when(offerUtil.getMaxTradeLimit(paymentAccount, "USD", OfferDirection.BUY, false)).thenReturn(xmr(1.5));
        when(offerUtil.getMaxTradeLimit(paymentAccount, "USD", OfferDirection.SELL, false)).thenReturn(xmr(100));

        TakeOfferModel takeOfferModel = mock(TakeOfferModel.class);
        when(takeOfferModel.getFundsNeededForTrade()).thenReturn(BigInteger.ONE);
        TradeManager tradeManager = mock(TradeManager.class);
        CoreTradesService service = new CoreTradesService(mock(CoreContext.class), mock(CoreWalletsService.class),
                mock(BtcWalletService.class), mock(ClosedTradableManager.class), takeOfferModel, tradeManager,
                mock(TraderChatManager.class), mock(TradeUtil.class), offerUtil, user);

        try (MockedStatic<PaymentAccountUtil> paymentAccountUtil = mockStatic(PaymentAccountUtil.class)) {
            paymentAccountUtil.when(() -> PaymentAccountUtil.isPaymentAccountValidForOffer(offer, paymentAccount)).thenReturn(true);

            // the amount of the offer, also as the default, is above the limit
            for (long amount : new long[] { xmr(2).longValueExact(), 0 }) {
                ErrorMessageHandler errorMessageHandler = mock(ErrorMessageHandler.class);
                service.takeOffer(offer, ACCOUNT_ID, amount, () -> { }, trade -> { }, errorMessageHandler);
                verify(errorMessageHandler).handleErrorMessage(contains("trade limit"));
            }
            verify(tradeManager, never()).onTakeOffer(any(), any(), any(), any(), anyBoolean(), anyBoolean(), any(), any(), any());

            // an amount within the limit is taken
            ErrorMessageHandler errorMessageHandler = mock(ErrorMessageHandler.class);
            service.takeOffer(offer, ACCOUNT_ID, xmr(1.5).longValueExact(), () -> { }, trade -> { }, errorMessageHandler);
            verify(errorMessageHandler, never()).handleErrorMessage(any());
            verify(tradeManager).onTakeOffer(eq(xmr(1.5)), any(), eq(offer), eq(ACCOUNT_ID), anyBoolean(), anyBoolean(), any(), any(), any());
        }
    }

    @Test
    public void testTakeOfferIsRefusedIfThePassphraseDoesNotMatchTheOffer() {
        OfferPayload offerPayload = mock(OfferPayload.class);
        CoreOffersService offersService = mock(CoreOffersService.class);
        when(offersService.getOffer(OFFER_ID, "hash")).thenReturn(new Offer(offerPayload));
        CoreTradesService tradesService = new CoreTradesService(mock(CoreContext.class), mock(CoreWalletsService.class),
                mock(BtcWalletService.class), mock(ClosedTradableManager.class), mock(TakeOfferModel.class), mock(TradeManager.class),
                mock(TraderChatManager.class), mock(TradeUtil.class), mock(OfferUtil.class), mock(User.class));
        CoreApi api = new CoreApi(null, null, null, null, null, null, offersService, null, null, tradesService, null, null, null, null, null, null, null);

        // each case is the passphrase of the offer, the passphrase of the take and the check which refuses the take
        String[][] cases = {
                { "apple banana", "apple cherry", "passphrase" },
                { "apple banana", "", "passphrase" },
                { "apple banana", null, "passphrase" },
                { null, "apple banana", "passphrase" },
                { "apple banana", "Apple Banana", "payment account" },
                { null, "", "payment account" },
                { null, null, "payment account" }
        };
        for (String[] c : cases) {
            when(offerPayload.getChallengeHash()).thenReturn(HavenoUtils.getChallengeHash(c[0]));
            ErrorMessageHandler errorMessageHandler = mock(ErrorMessageHandler.class);
            api.takeOffer(OFFER_ID, "hash", ACCOUNT_ID, 0, c[1], trade -> { }, errorMessageHandler);
            verify(errorMessageHandler).handleErrorMessage(contains(c[2]));
        }
    }

    private static BigInteger xmr(double amount) {
        return HavenoUtils.xmrToAtomicUnits(amount);
    }
}
