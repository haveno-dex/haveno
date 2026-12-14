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

package haveno.core.payment;

import com.google.common.collect.Lists;
import haveno.core.locale.CryptoCurrency;
import haveno.core.offer.Offer;
import haveno.core.payment.payload.PaymentMethod;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ReceiptPredicatesTest {
    private final ReceiptPredicates predicates = new ReceiptPredicates();

    @Test
    public void testIsMatchingCurrency() {
        Offer offer = mock(Offer.class);
        when(offer.getCounterCurrencyCode()).thenReturn("USD");

        PaymentAccount account = mock(PaymentAccount.class);
        when(account.getTradeCurrencies()).thenReturn(Lists.newArrayList(
                new CryptoCurrency("BTC", "Bitcoin"),
                new CryptoCurrency("ETH", "Ether")));

        assertFalse(predicates.isMatchingCurrency(offer, account));
    }

    @Test
    public void testIsMatchingSepaOffer() {
        Offer offer = mock(Offer.class);
        when(offer.getPaymentMethod()).thenReturn(PaymentMethod.SEPA);

        assertTrue(predicates.isMatchingSepaOffer(offer, mock(SepaInstantAccount.class)));
        assertTrue(predicates.isMatchingSepaOffer(offer, mock(SepaAccount.class)));
    }

    @Test
    public void testIsMatchingSepaInstant() {
        Offer offer = mock(Offer.class);
        when(offer.getPaymentMethod()).thenReturn(PaymentMethod.SEPA_INSTANT);

        assertTrue(predicates.isMatchingSepaInstant(offer, mock(SepaInstantAccount.class)));
        assertFalse(predicates.isMatchingSepaInstant(offer, mock(SepaAccount.class)));
    }

    @Test
    public void testIsMatchingCountryCodes() {
        CountryBasedPaymentAccount account = mock(CountryBasedPaymentAccount.class);
        when(account.getCountry()).thenReturn(null);

        assertFalse(predicates.isMatchingCountryCodes(mock(Offer.class), account));
    }

    @Test
    public void testIsSameOrSpecificBank() {
        Offer offer = mock(Offer.class);
        when(offer.getPaymentMethod()).thenReturn(PaymentMethod.SAME_BANK);

        assertTrue(predicates.isOfferRequireSameOrSpecificBank(offer, mock(NationalBankAccount.class)));
    }

    @Test
    public void testMatchingBankIdRequiresAcceptedBanks() {
        Offer offer = mock(Offer.class);
        when(offer.getBankId()).thenReturn("bank");
        SpecificBanksAccount specificBanks = mock(SpecificBanksAccount.class);
        when(specificBanks.getAcceptedBanks()).thenReturn(Lists.newArrayList("bank"));

        for (GeneralBankAccount account : List.of(mock(SameBankAccount.class), specificBanks)) {
            when(account.getBankId()).thenReturn("bank");
            when(offer.getAcceptedBankIds()).thenReturn(null);
            assertFalse(predicates.isMatchingBankId(offer, account));
            when(offer.getAcceptedBankIds()).thenReturn(List.of());
            assertFalse(predicates.isMatchingBankId(offer, account));
            when(offer.getAcceptedBankIds()).thenReturn(List.of("bank"));
            assertTrue(predicates.isMatchingBankId(offer, account));
        }
    }

    @Test
    public void testIsEqualPaymentMethods() {
        PaymentMethod method = PaymentMethod.getDummyPaymentMethod("1");

        Offer offer = mock(Offer.class);
        when(offer.getPaymentMethod()).thenReturn(method);

        PaymentAccount account = mock(PaymentAccount.class);
        when(account.getPaymentMethod()).thenReturn(method);

        assertTrue(predicates.isEqualPaymentMethods(offer, account));
    }
}
