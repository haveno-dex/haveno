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

package haveno.core.provider.price;

import haveno.core.locale.Res;
import haveno.core.notifications.MobileNotificationService;
import haveno.core.notifications.alerts.price.PriceAlert;
import haveno.core.notifications.alerts.price.PriceAlertFilter;
import haveno.core.provider.PriceHttpClient;
import haveno.core.provider.ProvidersRepository;
import haveno.core.trade.statistics.TradeStatistics3;
import haveno.core.user.Preferences;
import haveno.core.user.User;
import javafx.beans.property.SimpleIntegerProperty;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

public class MarketPriceFeedServiceTest {
    private static final Logger log = LoggerFactory.getLogger(MarketPriceFeedServiceTest.class);

    @Test
    public void testLatestTradePriceAcrossCurrencyNetworks() {
        PriceFeedService feed = new PriceFeedService(mock(PriceHttpClient.class),
                mock(ProvidersRepository.class), mock(Preferences.class));
        TradeStatistics3 newer = new TradeStatistics3("USDT-ERC20", 18_000_000_000L, 1_000_000_000_000L,
                "BLOCK_CHAINS", 2000L, null, Map.of("v", "2"));
        TradeStatistics3 older = new TradeStatistics3("USDT-TRC20", 17_500_000_000L, 1_000_000_000_000L,
                "BLOCK_CHAINS", 1000L, null, Map.of("v", "2"));

        feed.applyLatestHavenoMarketPrice(List.of(newer, older));
        assertEquals(180d, feed.getHavenoMarketPrice("USDT").getPrice());
        feed.applyHavenoMarketPrice(older);
        assertEquals(180d, feed.getHavenoMarketPrice("USDT-TRC20").getPrice());
    }

    @Test
    public void testPriceAlertRequiresRecentExternalPrice() throws Exception {
        Res.setup();
        PriceFeedService feed = mock(PriceFeedService.class);
        SimpleIntegerProperty updates = new SimpleIntegerProperty();
        when(feed.updateCounterProperty()).thenReturn(updates);
        MobileNotificationService notifications = mock(MobileNotificationService.class);
        when(notifications.sendMessage(any())).thenReturn(true);
        User user = mock(User.class);
        when(user.getPriceAlertFilter()).thenReturn(new PriceAlertFilter("USD", 10_000_000_000L, 9_000_000_000L));
        new PriceAlert(feed, notifications, user).onAllServicesInitialized();

        when(feed.getMarketPrice("USD")).thenReturn(new MarketPrice("USD", 110, System.currentTimeMillis(), false));
        updates.set(1);
        when(feed.getMarketPrice("USD")).thenReturn(new MarketPrice("USD", 110, 0, true));
        updates.set(2);
        verifyNoInteractions(notifications);
        verify(user, never()).removePriceAlertFilter();

        when(feed.getMarketPrice("USD")).thenReturn(new MarketPrice("USD", 110, System.currentTimeMillis(), true));
        updates.set(3);
        verify(notifications).sendMessage(any());
        verify(user).removePriceAlertFilter();
    }

    @Disabled
    @Test
    public void testGetPrice() throws InterruptedException {
        PriceFeedService priceFeedService = new PriceFeedService(null, null, null);
        priceFeedService.setCurrencyCode("EUR");
        priceFeedService.startRequestingPrices(tradeCurrency -> {
                    log.debug(tradeCurrency.toString());
                    assertTrue(true);
                },
                (errorMessage, throwable) -> {
                    log.debug(errorMessage);
                    assertTrue(false);
                }
        );
        Thread.sleep(10000);
    }
}
