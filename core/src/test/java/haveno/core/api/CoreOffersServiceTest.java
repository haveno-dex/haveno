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

import haveno.common.crypto.KeyRing;
import haveno.common.crypto.PubKeyRing;
import haveno.common.handlers.ErrorMessageHandler;
import haveno.common.handlers.ResultHandler;
import haveno.common.util.Utilities;
import haveno.core.monetary.Price;
import haveno.core.offer.CreateOfferService;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferBookService;
import haveno.core.offer.OfferDirection;
import haveno.core.offer.OfferFilterService;
import haveno.core.offer.OfferPayload;
import haveno.core.offer.OfferUtil;
import haveno.core.offer.OpenOffer;
import haveno.core.offer.OpenOfferManager;
import haveno.core.payment.PaymentAccount;
import haveno.core.payment.payload.PaymentMethod;
import haveno.core.proto.persistable.CorePersistenceProtoResolver;
import haveno.core.provider.price.PriceFeedService;
import haveno.core.trade.HavenoUtils;
import haveno.core.user.User;
import haveno.core.xmr.wallet.Restrictions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

public class CoreOffersServiceTest {

    private static final String OFFER_ID = "offerId";

    @Test
    public void testOfferIsFoundOnlyWithThePayloadHashOfItsListing() {
        byte[] hash = new byte[32];
        hash[0] = (byte) 0xab;
        Offer offer = mock(Offer.class);
        when(offer.getId()).thenReturn(OFFER_ID);
        when(offer.getOfferPayloadHash()).thenReturn(hash);
        OfferPayload offerPayload = mock(OfferPayload.class);
        when(offer.getOfferPayload()).thenReturn(offerPayload);
        OfferBookService offerBookService = mock(OfferBookService.class);
        when(offerBookService.getOffers()).thenReturn(List.of(offer));
        OfferFilterService offerFilter = mock(OfferFilterService.class);
        when(offerFilter.canTakeOffer(eq(offer), anyBoolean())).thenReturn(OfferFilterService.Result.VALID);
        CoreContext coreContext = mock(CoreContext.class);
        when(coreContext.isApiUser()).thenReturn(true);
        CoreOffersService service = new CoreOffersService(coreContext, mock(KeyRing.class),
                mock(CoreWalletsService.class), mock(CreateOfferService.class), offerBookService, offerFilter,
                mock(OpenOfferManager.class), mock(OfferUtil.class), mock(User.class), mock(PriceFeedService.class),
                mock(CorePersistenceProtoResolver.class));

        // the offer is found with the hash of its payload
        String payloadHash = Utilities.encodeToHex(hash);
        assertSame(offer, service.getOffer(OFFER_ID, payloadHash));
        assertSame(offer, service.getOffer(OFFER_ID, payloadHash.toUpperCase(Locale.ROOT)));

        // the offer is not found without a hash
        assertThrows(IllegalArgumentException.class, () -> service.getOffer(OFFER_ID, ""));

        // the offer is not found with the hash of another payload, as after an edit
        assertThrows(IllegalStateException.class, () -> service.getOffer(OFFER_ID, Utilities.encodeToHex(new byte[32])));
        assertThrows(IllegalStateException.class, () -> service.getOffer(OFFER_ID, "ab"));

        // next to the desktop a take gets its own instance of the offer
        when(coreContext.isApiUser()).thenReturn(false);
        Offer ownOffer = service.getOffer(OFFER_ID, payloadHash);
        assertNotSame(offer, ownOffer);
        assertSame(offerPayload, ownOffer.getOfferPayload());
    }

    // an edit of extra info alone keeps the arbitrator signature, so its length is checked before the offer is touched
    @Test
    public void testEditIsRefusedWithExtraInfoAboveTheLimit() {
        OpenOfferManager openOfferManager = mock(OpenOfferManager.class);
        CoreOffersService service = new CoreOffersService(mock(CoreContext.class), mock(KeyRing.class),
                mock(CoreWalletsService.class), mock(CreateOfferService.class), mock(OfferBookService.class), mock(OfferFilterService.class),
                openOfferManager, mock(OfferUtil.class), mock(User.class), mock(PriceFeedService.class),
                mock(CorePersistenceProtoResolver.class));
        ErrorMessageHandler errorMessageHandler = mock(ErrorMessageHandler.class);

        service.editOffer(OFFER_ID, "", "", true, 0, "", "", "x".repeat(Restrictions.getMaxExtraInfoLength() + 1), offer -> { }, errorMessageHandler);
        verify(errorMessageHandler).handleErrorMessage(contains("Extra info is too long"));
        verifyNoInteractions(openOfferManager);

        // extra info at the limit passes the check, so the edit goes on to look up the offer
        service.editOffer(OFFER_ID, "", "", true, 0, "", "", "x".repeat(Restrictions.getMaxExtraInfoLength()), offer -> { }, errorMessageHandler);
        verify(openOfferManager).getOpenOffer(OFFER_ID);
    }

    // the manager answers a deactivation of an offer which is not available as done without changing the offer
    @Test
    public void testDeactivationIsRefusedForAnOfferWhichStaysToBePosted() {
        Offer offer = mock(Offer.class);
        when(offer.isMyOffer(any())).thenReturn(true);
        OpenOffer openOffer = mock(OpenOffer.class);
        when(openOffer.getOffer()).thenReturn(offer);
        OpenOfferManager openOfferManager = mock(OpenOfferManager.class);
        when(openOfferManager.getOpenOffer(OFFER_ID)).thenReturn(Optional.of(openOffer));
        doAnswer(invocation -> {
            ((ResultHandler) invocation.getArgument(2)).handleResult();
            return null;
        }).when(openOfferManager).deactivateOpenOffer(eq(openOffer), eq(false), any(), any());
        CoreOffersService service = new CoreOffersService(mock(CoreContext.class), mock(KeyRing.class),
                mock(CoreWalletsService.class), mock(CreateOfferService.class), mock(OfferBookService.class), mock(OfferFilterService.class),
                openOfferManager, mock(OfferUtil.class), mock(User.class), mock(PriceFeedService.class),
                mock(CorePersistenceProtoResolver.class));

        // a pending offer is posted once its funds are ready, and a reserved offer if its take fails
        for (OpenOffer.State state : new OpenOffer.State[] { OpenOffer.State.PENDING, OpenOffer.State.RESERVED, OpenOffer.State.AVAILABLE }) {
            ResultHandler resultHandler = mock(ResultHandler.class);
            ErrorMessageHandler errorMessageHandler = mock(ErrorMessageHandler.class);
            when(openOffer.getState()).thenReturn(state);
            service.deactivateOffer(OFFER_ID, resultHandler, errorMessageHandler);
            verify(errorMessageHandler).handleErrorMessage(contains("because it was not available"));
            verifyNoInteractions(resultHandler);
        }

        // an offer which is deactivated, closed or canceled is not posted, so it is reported as done
        for (OpenOffer.State state : new OpenOffer.State[] { OpenOffer.State.DEACTIVATED, OpenOffer.State.CLOSED, OpenOffer.State.CANCELED }) {
            ResultHandler resultHandler = mock(ResultHandler.class);
            ErrorMessageHandler errorMessageHandler = mock(ErrorMessageHandler.class);
            when(openOffer.getState()).thenReturn(state);
            service.deactivateOffer(OFFER_ID, resultHandler, errorMessageHandler);
            verify(resultHandler).handleResult();
            verifyNoInteractions(errorMessageHandler);
        }

        // an offer in edit mode returns to its state when the edit ends
        ResultHandler resultHandler = mock(ResultHandler.class);
        ErrorMessageHandler errorMessageHandler = mock(ErrorMessageHandler.class);
        when(openOfferManager.isInEditMode(openOffer)).thenReturn(true);
        service.deactivateOffer(OFFER_ID, resultHandler, errorMessageHandler);
        verify(errorMessageHandler).handleErrorMessage(contains("because it's being edited"));
        verifyNoInteractions(resultHandler);
    }

    // an edit of the margin alone keeps the arbitrator signature, so an edit is checked before the offer is touched
    @Test
    public void testInvalidEditIsRefusedBeforeItStarts() {
        double makerFeePct = HavenoUtils.getMakerFeePct("USD", false);
        OfferPayload offerPayload = mock(OfferPayload.class);
        when(offerPayload.getId()).thenReturn(OFFER_ID);
        when(offerPayload.getDirection()).thenReturn(OfferDirection.SELL);
        when(offerPayload.getMakerPaymentAccountId()).thenReturn("accountId");
        when(offerPayload.getMakerFeePct()).thenReturn(makerFeePct);
        when(offerPayload.getAmount()).thenReturn(HavenoUtils.xmrToAtomicUnits(1).longValueExact());
        when(offerPayload.getMinAmount()).thenReturn(HavenoUtils.xmrToAtomicUnits(1).longValueExact());
        Offer offer = new Offer(offerPayload);
        OpenOffer openOffer = mock(OpenOffer.class);
        when(openOffer.getOffer()).thenReturn(offer);
        KeyRing keyRing = mock(KeyRing.class);
        PubKeyRing pubKeyRing = mock(PubKeyRing.class);
        when(keyRing.getPubKeyRing()).thenReturn(pubKeyRing);
        when(offerPayload.getPubKeyRing()).thenReturn(pubKeyRing);
        OpenOfferManager openOfferManager = mock(OpenOfferManager.class);
        when(openOfferManager.getOpenOffer(OFFER_ID)).thenReturn(Optional.of(openOffer));
        User user = mock(User.class);
        when(user.getPaymentAccount("accountId")).thenReturn(mock(PaymentAccount.class));
        CreateOfferService createOfferService = mock(CreateOfferService.class);
        when(createOfferService.createAndGetOffer(eq(OFFER_ID), any(), eq("USD"), any(), any(), any(), anyBoolean(), anyDouble(), anyDouble(), any(),
                anyBoolean(), anyBoolean(), anyBoolean(), any())).thenAnswer(invocation -> {
            Price price = invocation.getArgument(5);
            OfferPayload newOfferPayload = mock(OfferPayload.class);
            when(newOfferPayload.getCurrencyCode()).thenReturn("USD");
            when(newOfferPayload.getBaseCurrencyCode()).thenReturn("XMR");
            when(newOfferPayload.getCounterCurrencyCode()).thenReturn("USD");
            when(newOfferPayload.getPaymentMethodId()).thenReturn(PaymentMethod.SEPA_ID);
            when(newOfferPayload.getPrice()).thenReturn(price == null ? 0 : price.getValue());
            when(newOfferPayload.isUseMarketBasedPrice()).thenReturn(invocation.getArgument(6));
            when(newOfferPayload.getMarketPriceMarginPct()).thenReturn(invocation.getArgument(7));
            return new Offer(newOfferPayload);
        });
        CoreOffersService service = new CoreOffersService(mock(CoreContext.class), keyRing,
                mock(CoreWalletsService.class), createOfferService, mock(OfferBookService.class), mock(OfferFilterService.class),
                openOfferManager, mock(OfferUtil.class), user, mock(PriceFeedService.class),
                mock(CorePersistenceProtoResolver.class));
        ErrorMessageHandler errorMessageHandler = mock(ErrorMessageHandler.class);

        // a margin of 1.5 is 150%, as when a percent is given in place of a fraction
        service.editOffer(OFFER_ID, "USD", "", true, 1.5, "", "", "", editedOffer -> { }, errorMessageHandler);
        verify(errorMessageHandler).handleErrorMessage(contains("Market price margin must be within 100%"));

        // a fixed price of zero gives no volume
        service.editOffer(OFFER_ID, "USD", "0", false, 0, "", "", "", editedOffer -> { }, errorMessageHandler);
        verify(errorMessageHandler).handleErrorMessage(contains("give no volume"));

        // a trigger price for a fixed price is refused by the manager only once the offer has left the book
        service.editOffer(OFFER_ID, "USD", "100", false, 0, "90", "", "", editedOffer -> { }, errorMessageHandler);
        verify(errorMessageHandler).handleErrorMessage(contains("Cannot set trigger price for fixed price offers"));

        // an offer in edit mode would be replaced by the edit which ends last
        when(openOfferManager.isInEditMode(openOffer)).thenReturn(true);
        service.editOffer(OFFER_ID, "USD", "", true, 0.015, "", "", "", editedOffer -> { }, errorMessageHandler);
        verify(errorMessageHandler).handleErrorMessage(contains("because it's being edited"));
        when(openOfferManager.isInEditMode(openOffer)).thenReturn(false);
        verify(openOfferManager, never()).editOpenOfferStart(any(), any(), any());

        // a valid margin passes the check, so the edit starts
        service.editOffer(OFFER_ID, "USD", "", true, 0.015, "", "", "", editedOffer -> { }, errorMessageHandler);
        verify(openOfferManager).editOpenOfferStart(eq(openOffer), any(), any());
        verifyNoMoreInteractions(errorMessageHandler);
    }
}
