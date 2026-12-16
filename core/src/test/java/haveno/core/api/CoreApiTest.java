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

package haveno.core.api;

import haveno.common.handlers.ErrorMessageHandler;
import haveno.common.handlers.ResultHandler;
import haveno.core.offer.Offer;
import haveno.core.trade.Trade;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class CoreApiTest {

    @Test
    @SuppressWarnings("unchecked")
    public void testOneTakeOfAnOfferIsAdmittedWhileItIsChecked() {
        CoreOffersService offers = mock(CoreOffersService.class);
        CoreTradesService trades = mock(CoreTradesService.class);
        CoreApi api = new CoreApi(null, null, null, null, null, null, offers, null, null, trades, null, null, null, null, null, null, null);
        Offer offer = mock(Offer.class);
        Offer other = mock(Offer.class);
        when(offers.getOffer("offer", "hash")).thenReturn(offer);
        when(offers.getOffer("other", "hash")).thenReturn(other);
        when(offers.getOffer("missing", "hash")).thenThrow(new IllegalStateException("offer with id 'missing' not found"));
        ArgumentCaptor<ResultHandler> available = ArgumentCaptor.forClass(ResultHandler.class);
        ArgumentCaptor<ErrorMessageHandler> errors = ArgumentCaptor.forClass(ErrorMessageHandler.class);
        Consumer<Trade> result = mock(Consumer.class);
        ErrorMessageHandler error = mock(ErrorMessageHandler.class);

        // a second take of an offer is refused before it writes to the offer, and another offer is taken meanwhile
        api.takeOffer("offer", "hash", "account", 1, "first", result, error);
        assertEquals("Offer offer is already being taken", assertThrows(IllegalStateException.class, () -> api.takeOffer("offer", "hash", "account", 1, "second", result, error)).getMessage());
        verify(offer, never()).setChallenge("second");
        api.takeOffer("other", "hash", "account", 1, null, result, error);
        verify(trades, times(2)).takeOffer(any(), anyString(), anyLong(), available.capture(), eq(result), errors.capture());

        // a take which fails admits the next, and a later call of its handlers does not end that one
        errors.getAllValues().get(0).handleErrorMessage("failed");
        verify(error).handleErrorMessage("failed");
        api.takeOffer("offer", "hash", "account", 1, "third", result, error);
        verify(offer).setChallenge("third");
        errors.getAllValues().get(0).handleErrorMessage("failed again");
        available.getAllValues().get(0).handleResult();
        assertThrows(IllegalStateException.class, () -> api.takeOffer("offer", "hash", "account", 1, "fourth", result, error));

        // a take whose offer was found available admits the next
        available.getAllValues().get(1).handleResult();
        api.takeOffer("other", "hash", "account", 1, null, result, error);
        verify(trades, times(2)).takeOffer(eq(other), anyString(), anyLong(), any(), any(), any());

        // a take which cannot start admits the next
        for (int i = 0; i < 2; i++) assertEquals("offer with id 'missing' not found", assertThrows(IllegalStateException.class, () -> api.takeOffer("missing", "hash", "account", 1, null, result, error)).getMessage());
    }
}
