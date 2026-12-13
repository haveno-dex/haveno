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
import haveno.common.util.Utilities;
import haveno.core.offer.CreateOfferService;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferBookService;
import haveno.core.offer.OfferFilterService;
import haveno.core.offer.OfferUtil;
import haveno.core.offer.OpenOfferManager;
import haveno.core.proto.persistable.CorePersistenceProtoResolver;
import haveno.core.provider.price.PriceFeedService;
import haveno.core.user.User;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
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
        OfferBookService offerBookService = mock(OfferBookService.class);
        when(offerBookService.getOffers()).thenReturn(List.of(offer));
        OfferFilterService offerFilter = mock(OfferFilterService.class);
        when(offerFilter.canTakeOffer(eq(offer), anyBoolean())).thenReturn(OfferFilterService.Result.VALID);
        CoreOffersService service = new CoreOffersService(mock(CoreContext.class), mock(KeyRing.class),
                mock(CoreWalletsService.class), mock(CreateOfferService.class), offerBookService, offerFilter,
                mock(OpenOfferManager.class), mock(OfferUtil.class), mock(User.class), mock(PriceFeedService.class),
                mock(CorePersistenceProtoResolver.class));

        // the offer is found without a hash and with the hash of its payload
        String payloadHash = Utilities.encodeToHex(hash);
        assertSame(offer, service.getOffer(OFFER_ID, ""));
        assertSame(offer, service.getOffer(OFFER_ID, payloadHash));
        assertSame(offer, service.getOffer(OFFER_ID, payloadHash.toUpperCase(Locale.ROOT)));

        // the offer is not found with the hash of another payload, as after an edit
        assertThrows(IllegalStateException.class, () -> service.getOffer(OFFER_ID, Utilities.encodeToHex(new byte[32])));
        assertThrows(IllegalStateException.class, () -> service.getOffer(OFFER_ID, "ab"));
    }
}
