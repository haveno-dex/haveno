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

package haveno.core.trade;

import haveno.common.ThreadUtils;
import haveno.common.crypto.KeyRing;
import haveno.common.handlers.ErrorMessageHandler;
import haveno.common.handlers.ResultHandler;
import haveno.common.persistence.PersistenceManager;
import haveno.core.api.CoreNotificationService;
import haveno.core.offer.Offer;
import haveno.core.payment.PaymentAccount;
import haveno.core.trade.failed.FailedTradesManager;
import haveno.core.trade.handlers.TradeResultHandler;
import haveno.core.trade.protocol.BuyerAsTakerProtocol;
import haveno.core.trade.protocol.ProcessModelServiceProvider;
import haveno.core.user.User;
import haveno.network.p2p.P2PService;
import javafx.collections.FXCollections;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

public class TradeManagerTest {

    @Test
    @SuppressWarnings("unchecked")
    public void testTakeOfferKeepsItsChallengeAndReportsAnAvailableOffer() {
        FailedTradesManager failedTrades = mock(FailedTradesManager.class);
        when(failedTrades.getObservableList()).thenReturn(FXCollections.observableArrayList());
        when(failedTrades.getTradeById(anyString())).thenReturn(Optional.empty());
        ClosedTradableManager closedTrades = mock(ClosedTradableManager.class);
        when(closedTrades.getTradableById(anyString())).thenReturn(Optional.empty());
        Offer offer = mock(Offer.class, RETURNS_DEEP_STUBS);
        when(offer.getId()).thenReturn("offer");
        when(offer.getState()).thenReturn(Offer.State.AVAILABLE);
        when(offer.getChallenge()).thenReturn("first");
        doAnswer(invocation -> {
            ((ResultHandler) invocation.getArgument(1)).handleResult();
            return null;
        }).when(offer).checkOfferAvailability(any(), any(), any());
        TradeResultHandler result = mock(TradeResultHandler.class);
        ErrorMessageHandler error = mock(ErrorMessageHandler.class);
        List<Object> challenges = new ArrayList<>();
        AtomicInteger available = new AtomicInteger();
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        CoreNotificationService originalNotificationService = HavenoUtils.notificationService;
        try (MockedStatic<ThreadUtils> threads = mockStatic(ThreadUtils.class);
             MockedConstruction<BuyerAsTakerTrade> trades = mockConstruction(BuyerAsTakerTrade.class, withSettings().defaultAnswer(RETURNS_DEEP_STUBS), (trade, context) -> {
                 challenges.add(context.arguments().get(context.arguments().size() - 1));
                 when(trade.getId()).thenReturn("offer");
                 when(trade.getUid()).thenReturn("uid");
             });
             MockedConstruction<BuyerAsTakerProtocol> protocols = mockConstruction(BuyerAsTakerProtocol.class)) {
            TradeManager manager = new TradeManager(mock(User.class, RETURNS_DEEP_STUBS), mock(KeyRing.class), null, null, null, null, null,
                    closedTrades, failedTrades, mock(P2PService.class), null, null, null, null, null, null,
                    mock(ProcessModelServiceProvider.class, RETURNS_DEEP_STUBS), null, mock(PersistenceManager.class), null);

            // the next take of the offer writes its challenge once this take reports the offer as available
            ResultHandler offerAvailable = () -> {
                available.incrementAndGet();
                when(offer.getChallenge()).thenReturn("second");
            };

            // the report comes before the trade creation is queued, so a queue which rejects it cannot hold it back
            threads.when(() -> ThreadUtils.execute(any(Runnable.class), eq("offer"))).thenThrow(new RejectedExecutionException());
            assertThrows(RejectedExecutionException.class, () -> manager.onTakeOffer(BigInteger.ONE, BigInteger.ONE, offer, "account", true, true, offerAvailable, result, error));
            assertEquals(1, available.get());

            // the trade is created with the challenge the take started with
            when(offer.getChallenge()).thenReturn("first");
            threads.when(() -> ThreadUtils.execute(any(Runnable.class), eq("offer"))).thenAnswer(invocation -> {
                ((Runnable) invocation.getArgument(0)).run();
                return null;
            });
            manager.onTakeOffer(BigInteger.ONE, BigInteger.ONE, offer, "account", true, true, offerAvailable, result, error);
            assertEquals(2, available.get());
            assertEquals(List.of("first"), challenges);
            verify(protocols.constructed().get(0)).onTakeOffer(any(), any());
            verifyNoInteractions(error, result);

            // an offer which is not available is reported through the error handler only
            when(offer.getState()).thenReturn(Offer.State.NOT_AVAILABLE);
            manager.onTakeOffer(BigInteger.ONE, BigInteger.ONE, offer, "account", true, true, offerAvailable, result, error);
            verify(error).handleErrorMessage("Cannot take offer offer because it's not available, state=NOT_AVAILABLE");
            assertEquals(2, available.get());
            assertEquals(1, trades.constructed().size());
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.notificationService = originalNotificationService;
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testTakeOfferAddsNoSecondTradeOfAnOffer() {
        FailedTradesManager failedTrades = mock(FailedTradesManager.class);
        when(failedTrades.getObservableList()).thenReturn(FXCollections.observableArrayList());
        when(failedTrades.getTradeById(anyString())).thenReturn(Optional.empty());
        ClosedTradableManager closedTrades = mock(ClosedTradableManager.class);
        when(closedTrades.getTradableById(anyString())).thenReturn(Optional.empty());
        Offer offer = mock(Offer.class, RETURNS_DEEP_STUBS);
        when(offer.getId()).thenReturn("offer");
        when(offer.getState()).thenReturn(Offer.State.AVAILABLE);
        doAnswer(invocation -> {
            ((ResultHandler) invocation.getArgument(1)).handleResult();
            return null;
        }).when(offer).checkOfferAvailability(any(), any(), any());
        TradeResultHandler result = mock(TradeResultHandler.class);
        ErrorMessageHandler error = mock(ErrorMessageHandler.class);
        ErrorMessageHandler otherError = mock(ErrorMessageHandler.class);
        AtomicReference<TradeManager> manager = new AtomicReference<>();
        AtomicInteger takes = new AtomicInteger();

        // another take of the offer creates and adds its trade after this take has checked for one and before it adds its own
        User user = mock(User.class);
        when(user.getPaymentAccount("account")).thenAnswer(invocation -> {
            if (takes.incrementAndGet() == 1) manager.get().onTakeOffer(BigInteger.ONE, BigInteger.ONE, offer, "account", true, true, () -> {}, result, otherError);
            return mock(PaymentAccount.class, RETURNS_DEEP_STUBS);
        });
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        CoreNotificationService originalNotificationService = HavenoUtils.notificationService;
        try (MockedStatic<ThreadUtils> threads = mockStatic(ThreadUtils.class);
             MockedConstruction<BuyerAsTakerTrade> trades = mockConstruction(BuyerAsTakerTrade.class, withSettings().defaultAnswer(RETURNS_DEEP_STUBS), (trade, context) -> {
                 when(trade.getId()).thenReturn("offer");
                 when(trade.getUid()).thenReturn("uid" + context.getCount());
             });
             MockedConstruction<BuyerAsTakerProtocol> protocols = mockConstruction(BuyerAsTakerProtocol.class)) {
            threads.when(() -> ThreadUtils.execute(any(Runnable.class), eq("offer"))).thenAnswer(invocation -> {
                ((Runnable) invocation.getArgument(0)).run();
                return null;
            });
            manager.set(new TradeManager(user, mock(KeyRing.class), null, null, null, null, null,
                    closedTrades, failedTrades, mock(P2PService.class), null, null, null, null, null, null,
                    mock(ProcessModelServiceProvider.class, RETURNS_DEEP_STUBS), null, mock(PersistenceManager.class), null));
            manager.get().onTakeOffer(BigInteger.ONE, BigInteger.ONE, offer, "account", true, true, () -> {}, result, error);
            assertEquals(2, trades.constructed().size());
            assertEquals(List.of(trades.constructed().get(1)), manager.get().getOpenTrades());
            verify(error).handleErrorMessage("Cannot create trade protocol because another trade of the offer is already open");
            verifyNoInteractions(otherError);
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.notificationService = originalNotificationService;
        }
    }

    @Test
    public void testFailedTradeWhoseWalletIsDeletedCompletesItsCleanupAtStartup() throws Exception {
        Trade trade = mock(Trade.class);
        when(trade.getId()).thenReturn("trade");
        when(trade.isProtocolErrorHandlingScheduled()).thenReturn(true);
        FailedTradesManager failedTrades = mock(FailedTradesManager.class);
        when(failedTrades.getObservableList()).thenReturn(FXCollections.observableArrayList(trade));
        TradeManager originalTradeManager = HavenoUtils.tradeManager;
        CoreNotificationService originalNotificationService = HavenoUtils.notificationService;
        try (MockedStatic<ThreadUtils> threads = mockStatic(ThreadUtils.class)) {
            threads.when(() -> ThreadUtils.submitToPool(any(Runnable.class))).thenAnswer(invocation -> {
                ((Runnable) invocation.getArgument(0)).run();
                return null;
            });
            threads.when(() -> ThreadUtils.awaitTasks(any(), anyInt())).thenAnswer(invocation -> {
                invocation.<Collection<Runnable>>getArgument(0).forEach(Runnable::run);
                return null;
            });
            TradeManager manager = new TradeManager(mock(User.class, RETURNS_DEEP_STUBS), mock(KeyRing.class), null, null, null, null, null,
                    mock(ClosedTradableManager.class), failedTrades, mock(P2PService.class), null, null, null, null, null, null,
                    mock(ProcessModelServiceProvider.class, RETURNS_DEEP_STUBS), null, mock(PersistenceManager.class), null);
            var initTask = TradeManager.class.getDeclaredMethod("getInitTradeTask", Trade.class, Set.class);
            initTask.setAccessible(true);
            var initWallets = TradeManager.class.getDeclaredMethod("initTradeWallets", List.class);
            initWallets.setAccessible(true);

            // the trade fails to initialize, which completes nothing while other trades are still being initialized
            Set<Trade> skipped = new HashSet<>();
            ((Runnable) initTask.invoke(manager, trade, skipped)).run();
            verify(trade).setInitError(any());
            assertEquals(Set.of(), skipped);
            when(trade.getInitError()).thenReturn(new RuntimeException("Missing trade wallet"));

            // a trade with its wallet keeps its scheduled cleanup, and an arbitrator keeps the record of a trade whose wallet it deleted
            when(trade.walletExists()).thenReturn(true);
            initWallets.invoke(manager, List.of(trade));
            when(trade.walletExists()).thenReturn(false);
            when(trade.isArbitrator()).thenReturn(true);
            initWallets.invoke(manager, List.of(trade));
            verify(trade, never()).maybeCompleteProtocolErrorCleanup();

            // a trader's cleanup which deleted the wallet and did not finish is completed after all trades were initialized
            when(trade.isArbitrator()).thenReturn(false);
            initWallets.invoke(manager, List.of(trade));
            verify(trade).maybeCompleteProtocolErrorCleanup();
        } finally {
            HavenoUtils.tradeManager = originalTradeManager;
            HavenoUtils.notificationService = originalNotificationService;
        }
    }
}
