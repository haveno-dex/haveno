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

package haveno.desktop.main.overlays;

import haveno.common.ClockWatcher;
import haveno.desktop.main.overlays.windows.PaymentConfirmationWindow;
import haveno.desktop.main.overlays.windows.TxDetailsWindow;
import haveno.desktop.main.overlays.windows.TxHeroWindow;
import haveno.desktop.main.overlays.windows.PaymentInstructionsWindow;
import haveno.desktop.main.overlays.windows.TradePeriodWindow;
import haveno.core.payment.payload.AssetAccountPayload;
import haveno.core.payment.payload.CashDepositAccountPayload;
import haveno.core.payment.payload.WesternUnionAccountPayload;
import haveno.core.payment.payload.MoneyGramAccountPayload;
import haveno.core.payment.payload.HalCashAccountPayload;
import haveno.core.payment.payload.SepaAccountPayload;
import haveno.core.payment.payload.BlikAccountPayload;
import java.util.Date;
import haveno.common.ThreadUtils;
import haveno.common.config.Config;
import haveno.common.persistence.PersistenceManager;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.common.app.Version;
import haveno.common.util.Utilities;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.PubKeyRing;
import haveno.common.crypto.PubKeyRingProvider;
import haveno.core.api.CoreNotificationService;
import haveno.core.api.XmrConnectionService;
import haveno.core.api.XmrLocalNode;
import haveno.core.filter.Filter;
import haveno.core.filter.FilterManager;
import haveno.core.locale.GlobalSettings;
import haveno.core.locale.Res;
import haveno.core.monetary.Price;
import haveno.core.monetary.Volume;
import haveno.core.provider.price.PriceFeedService;
import haveno.core.support.SupportSession;
import haveno.core.support.SupportManager;
import haveno.core.support.SupportType;
import haveno.core.support.dispute.Dispute;
import haveno.core.support.dispute.DisputeSession;
import haveno.core.support.dispute.arbitration.ArbitrationManager;
import haveno.core.support.dispute.mediation.MediationManager;
import haveno.core.support.dispute.refund.RefundManager;
import haveno.core.support.messages.ChatMessage;
import haveno.core.support.traderchat.TraderChatManager;
import haveno.core.trade.Contract;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.Trade;
import haveno.core.trade.TradeManager;
import haveno.core.trade.BuyerTrade;
import haveno.core.trade.SellerTrade;
import haveno.core.trade.protocol.BuyerProtocol;
import haveno.core.trade.protocol.SellerProtocol;
import haveno.core.trade.protocol.TradePeer;
import haveno.core.user.Preferences;
import haveno.core.user.Preferences.UseTorForXmr;
import haveno.core.xmr.nodes.XmrNodes;
import haveno.core.xmr.nodes.XmrNodes.MoneroNodesOption;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.desktop.Navigation;
import haveno.desktop.common.model.WithDataModel;
import haveno.desktop.common.view.AbstractView;
import haveno.desktop.common.view.CachingViewLoader;
import haveno.desktop.common.view.View;
import haveno.desktop.common.view.ViewPath;
import haveno.desktop.main.MainView;
import haveno.desktop.main.funds.transactions.TransactionsListItem;
import haveno.desktop.main.settings.network.MoneroNetworkListItem;
import haveno.desktop.main.settings.network.NetworkSettingsView;
import haveno.desktop.main.overlays.windows.TorNetworkSettingsWindow;
import haveno.desktop.main.overlays.notifications.Notification;
import haveno.desktop.main.overlays.notifications.NotificationCenter;
import haveno.desktop.main.overlays.notifications.NotificationManager;
import haveno.desktop.main.overlays.popups.PopupManager;
import haveno.desktop.main.portfolio.PortfolioView;
import haveno.desktop.main.portfolio.closedtrades.ClosedTradesView;
import haveno.desktop.main.portfolio.closedtrades.ClosedTradesViewModel;
import haveno.desktop.main.portfolio.pendingtrades.PendingTradesDataModel;
import haveno.desktop.main.portfolio.pendingtrades.PendingTradesListItem;
import haveno.desktop.main.portfolio.pendingtrades.PendingTradesView;
import haveno.desktop.main.portfolio.pendingtrades.PendingTradesViewModel;
import haveno.desktop.main.shared.ChatView;
import haveno.desktop.main.support.SupportView;
import haveno.desktop.main.support.dispute.DisputeChatPopup;
import haveno.desktop.main.support.dispute.agent.DisputeAgentView;
import haveno.desktop.main.support.dispute.client.arbitration.ArbitrationClientView;
import haveno.desktop.util.GUIUtil;
import haveno.desktop.util.CssTheme;
import haveno.desktop.util.Transitions;
import haveno.network.p2p.DecryptedMessageWithPubKey;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.mailbox.MailboxMessageService;
import haveno.proto.grpc.NotificationMessage;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.binding.BooleanBinding;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleLongProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.ObservableMap;
import javafx.collections.transformation.FilteredList;
import javafx.event.EventHandler;
import javafx.event.EventType;
import javafx.fxml.FXMLLoader;
import javafx.geometry.Insets;
import javafx.geometry.NodeOrientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.TextArea;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.Tooltip;
import javafx.scene.effect.BoxBlur;
import javafx.scene.effect.ColorAdjust;
import javafx.scene.effect.GaussianBlur;
import javafx.scene.input.DragEvent;
import javafx.scene.input.InputEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.input.TouchEvent;
import javafx.scene.layout.AnchorPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.stage.Popup;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import monero.common.MoneroRpcConnection;
import monero.daemon.MoneroDaemonRpc;
import monero.daemon.model.MoneroDaemonInfo;
import monero.daemon.model.MoneroTx;
import monero.wallet.model.MoneroTxWallet;
import monero.wallet.model.MoneroWalletListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

public class OverlayTest {

    @Test
    public void popupLinksOnlyComeFromOwnTexts() throws Exception {
        Res.setup();
        String ownTag = "[HYPERLINK:https://haveno.exchange/downloads]";
        assertTrue(Res.get("displayUpdateDownloadWindow.download.failed").contains(ownTag));
        String peerText = "[HYPERLINK:file:///tmp/test] [HYPERLINK:javascript:alert(1)] [HYPERLINK:https://example.org/$1] ";
        A overlay = new A();
        overlay.error(peerText + ownTag + " [HYPERLINK:http://example.org]");
        Field field = Overlay.class.getDeclaredField("messageHyperlinks");
        field.setAccessible(true);
        assertEquals(List.of("https://haveno.exchange/downloads"), field.get(overlay));
        assertEquals(peerText + "[1] [HYPERLINK:http://example.org]", overlay.message);

        // a message without a tag of our own texts gets no links
        overlay = new A();
        overlay.error(peerText);
        assertNull(field.get(overlay));
    }

    @Test
    public void typeSafeCreation() {
        new A();
        new C();
        new D<>();
    }

    @Test
    public void typeUnsafeCreation() {
        assertThrows(RuntimeException.class, () -> new B());
    }

    @Test
    void transactionStatusSurvivesUnavailableDaemonAndAcceptsLaterUpdates() throws ReflectiveOperationException {
        class StatusWindow extends TxHeroWindow<StatusWindow> {
            @Override
            protected void addContent() {
            }

            Label seed(MoneroTx tx) {
                return (Label) txStatusRow(tx, null).getChildren().getLast();
            }
        }

        Res.setup();
        Executor originalExecutor = UserThread.getExecutor();
        UserThread.setExecutor(Runnable::run);
        try (MockedStatic<Application> application = mockStatic(Application.class)) {
            application.when(Application::getUserAgentStylesheet).thenReturn(Application.STYLESHEET_MODENA);
            StatusWindow window = new StatusWindow();
            MoneroTx tx = new MoneroTxWallet().setHash("tx").setIsRelayed(true)
                    .setIsConfirmed(true).setNumConfirmations(4L);
            Label status = window.seed(tx);
            assertEquals(Res.get("txDetailsWindow.status.confirmations", 4L, 10), status.getText());

            XmrWalletService wallet = mock(XmrWalletService.class);
            XmrConnectionService connection = mock(XmrConnectionService.class);
            when(wallet.getXmrConnectionService()).thenReturn(connection);
            var service = TxHeroWindow.class.getDeclaredField("xmrWalletService");
            service.setAccessible(true);
            service.set(window, wallet);
            var refresh = TxHeroWindow.class.getDeclaredMethod("updateConfidence", boolean.class, MoneroWalletListener.class);
            refresh.setAccessible(true);

            refresh.invoke(window, true, null);
            assertEquals(Res.get("txDetailsWindow.status.confirmations", 4L, 10), status.getText());

            when(connection.getTx("tx")).thenThrow(new IllegalStateException("disconnected"));
            refresh.invoke(window, false, null);
            assertEquals(Res.get("txDetailsWindow.status.confirmations", 4L, 10), status.getText());

            when(connection.getTxWithCache("tx")).thenReturn(tx.copy().setNumConfirmations(10L));
            refresh.invoke(window, true, null);
            assertEquals(Res.get("txDetailsWindow.status.confirmed"), status.getText());
        } finally {
            UserThread.setExecutor(originalExecutor);
        }
    }

    @Nested
    class TransactionMemos {
        private final XmrWalletService wallet = mock(XmrWalletService.class);
        private final Runnable refresh = mock(Runnable.class);
        private final List<Runnable> background = new ArrayList<>();
        private Executor originalExecutor;
        private MockedStatic<Application> application;
        private MockedStatic<GUIUtil> gui;
        private MockedStatic<ThreadUtils> tasks;
        private MockedConstruction<Tooltip> tooltips;
        private MockedConstruction<haveno.desktop.main.overlays.popups.Popup> popups;
        private TxDetailsWindow window;
        private TextArea memo;
        private TextArea displayedMemo;
        private Label edit;
        private Button add;
        private Button save;
        private Button cancel;
        private int closes;
        private boolean deferHide;

        @BeforeEach
        void setUp() {
            Res.setup();
            originalExecutor = UserThread.getExecutor();
            UserThread.setExecutor(Runnable::run);
            application = mockStatic(Application.class);
            application.when(Application::getUserAgentStylesheet).thenReturn(Application.STYLESHEET_MODENA);
            gui = mockStatic(GUIUtil.class);
            tooltips = mockConstruction(Tooltip.class);
            popups = mockConstruction(haveno.desktop.main.overlays.popups.Popup.class, withSettings().defaultAnswer(RETURNS_SELF));
            tasks = mockStatic(ThreadUtils.class);
            tasks.when(() -> ThreadUtils.submitToPool(any(Runnable.class))).thenAnswer(invocation -> {
                background.add(invocation.getArgument(0));
                return CompletableFuture.completedFuture(null);
            });
            window = new TxDetailsWindow(wallet, mock(Preferences.class), mock(PriceFeedService.class)) {
                @Override
                protected HBox txStatusRow(MoneroTx tx, XmrWalletService service) {
                    return new HBox();
                }

                @Override
                @SuppressWarnings("unchecked")
                protected void onShow() {
                    isDisplayed = true;
                    Scene scene = mock(Scene.class);
                    setupKeyHandler(scene);
                    ArgumentCaptor<EventHandler<KeyEvent>> handler = ArgumentCaptor.forClass(EventHandler.class);
                    verify(scene).setOnKeyPressed(handler.capture());
                    gridPane.addEventHandler(KeyEvent.KEY_PRESSED, event -> {
                        if (event.getCode() == KeyCode.ESCAPE) handler.getValue().handle(event);
                    });
                }

                @Override
                protected void animateHide() {
                    closes++;
                    if (!deferHide) onHidden();
                }
            };
        }

        @AfterEach
        void tearDown() {
            tasks.close();
            popups.close();
            tooltips.close();
            gui.close();
            application.close();
            UserThread.setExecutor(originalExecutor);
        }

        @Test
        void addEditAndClearMemoRefreshOnlyAfterSaving() {
            show("tx", null);
            assertFalse(shown(save));
            assertFalse(shown(displayedMemo));
            assertFalse(displayedMemo.isEditable());
            assertTrue(shown(add));
            VBox sheet = (VBox) ((Overlay<?>) window).gridPane.lookup(".confirm-send-sheet");
            assertEquals(add.getParent(), sheet.getChildren().getLast());
            int saves = 0;
            List<String> drafts = List.of("\n \t added \t \n", "\u2003edited\n  with unicode: café\n\nlast\u2003", " \n \t ");
            List<String> notes = List.of("added", "edited\n  with unicode: café\n\nlast", "");
            for (String note : notes) {
                beginEdit();
                assertTrue(shown(save));
                assertFalse(shown(displayedMemo));
                assertFalse(shown(edit));
                assertFalse(shown(add));
                memo.setText(drafts.get(saves));
                save.fire();
                assertTrue(memo.isDisabled());
                assertTrue(cancel.isDisabled());
                verify(refresh, times(saves)).run();
                background.remove(0).run();
                verify(wallet).setTxNote("tx", note);
                verify(refresh, times(++saves)).run();
                assertFalse(memo.isDisabled());
                assertFalse(shown(save));
                assertEquals(!note.isEmpty(), shown(displayedMemo));
                assertEquals(note.isEmpty(), shown(add));
                assertEquals(note, displayedMemo.getText());
                assertEquals(add.getParent(), sheet.getChildren().getLast());
            }
        }

        @Test
        void savedMemoDisplayTrimsWhitespaceWithoutChangingStoredNoteOrDraft() {
            List<String> notes = List.of(" \n\t\u2003", "\u2003hello there\n\nhow's it going\n  \u2003");
            List<String> displayed = List.of("", "hello there\n\nhow's it going");
            for (int i = 0; i < notes.size(); i++) {
                show("tx", notes.get(i));
                assertEquals(displayed.get(i), displayedMemo.getText());
                assertEquals(displayed.get(i).isEmpty(), shown(add));
                assertEquals(!displayed.get(i).isEmpty(), shown(displayedMemo));
                beginEdit();
                assertEquals(notes.get(i), memo.getText());
                cancel.fire();
                assertEquals(displayed.get(i), displayedMemo.getText());
                assertEquals(displayed.get(i).isEmpty(), shown(add));
                ((Overlay<?>) window).actionButton.fire();
                assertEquals(i + 1, closes);
            }
            assertTrue(background.isEmpty());
            verify(wallet, never()).setTxNote(anyString(), anyString());
            verifyNoInteractions(refresh);
        }

        @Test
        void unchangedPaddedMemoDoesNotWrite() {
            for (String note : List.of(" \n\t\u2003", "\u2003hello\nthere \n")) {
                show("tx", note);
                beginEdit();
                assertEquals(note, memo.getText());

                save.fire();

                assertFalse(shown(save));
                assertEquals(note.strip(), displayedMemo.getText());
            }
            assertTrue(background.isEmpty());
            verify(wallet, never()).setTxNote(anyString(), anyString());
            verifyNoInteractions(refresh);
        }

        @Test
        void editedPaddedMemoCanBeTrimmedOrCleared() {
            for (String note : List.of(" \n\t\u2003", "\u2003hello\nthere \n")) {
                show("tx", note);
                beginEdit();
                memo.setText(note.strip());

                save.fire();
                assertEquals(1, background.size());
                background.remove(0).run();

                verify(wallet).setTxNote("tx", note.strip());
                assertFalse(shown(save));
                assertEquals(note.strip(), displayedMemo.getText());
            }
            verify(refresh, times(2)).run();
        }

        @Test
        void openingAStaleRowUsesTheLatestCachedMemo() {
            for (String note : List.of("saved memo", "")) {
                when(wallet.getTx("tx")).thenReturn(new MoneroTxWallet().setNote(note));
                show("tx", "old memo");
                assertEquals(note, displayedMemo.getText());
                beginEdit();
                assertEquals(note, memo.getText());

                save.fire();

                assertFalse(shown(save));
            }
            assertTrue(background.isEmpty());
            verify(wallet, never()).setTxNote(anyString(), anyString());
            verifyNoInteractions(refresh);
        }

        @Test
        void savedNoteOnlyEditsUsingPencil() {
            show("tx", "saved note");
            for (MouseButton button : List.of(MouseButton.SECONDARY, MouseButton.PRIMARY)) {
                for (int clicks = 1; clicks <= 3; clicks++) {
                    displayedMemo.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0, button, clicks,
                            false, false, false, false, false, false, false, false, false, true, null));
                    assertFalse(shown(save));
                    assertTrue(shown(displayedMemo));
                }
            }
            edit.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0, MouseButton.PRIMARY, 1,
                    false, false, false, false, false, false, false, false, false, true, null));
            assertTrue(shown(save));
            assertEquals("saved note", memo.getText());
            assertTrue(background.isEmpty());
            verify(wallet, never()).setTxNote(anyString(), anyString());
            verifyNoInteractions(refresh);
        }

        @Test
        void cancelAndEscapeDiscardDraftWithoutSaving() {
            show("tx", "saved note");
            for (boolean escape : List.of(false, true)) {
                beginEdit();
                memo.setText("discard this");
                if (escape) key(KeyCode.ESCAPE, false);
                else {
                    press(cancel);
                    cancel.fire();
                }
                assertEquals("saved note", displayedMemo.getText());
                assertFalse(shown(save));
                assertTrue(shown(edit));
                assertEquals(0, closes);
            }
            beginEdit();
            assertEquals("saved note", memo.getText());
            assertTrue(background.isEmpty());
            verify(wallet, never()).setTxNote(anyString(), anyString());
            verifyNoInteractions(refresh);
        }

        @Test
        void enterLeavesEditorOpenWithoutSaving() {
            show("tx", "saved note");
            beginEdit();
            memo.setText("first\nsecond");
            memo.end();
            key(KeyCode.ENTER, false);
            assertTrue(shown(save));
            assertTrue(background.isEmpty());
            assertEquals(0, closes);
            verify(wallet, never()).setTxNote(anyString(), anyString());
            verifyNoInteractions(refresh);
        }

        @Test
        void clickingOutsideSavesAndUnchangedSaveDoesNotWrite() {
            show("tx", "saved note");
            beginEdit();
            memo.setText("\n  saved note \t");
            save.fire();
            assertFalse(shown(save));
            assertTrue(background.isEmpty());
            beginEdit();
            memo.setText("  updated\n");
            press(memo);
            assertTrue(background.isEmpty());
            press(((Overlay<?>) window).gridPane);
            assertEquals(1, background.size());
            background.remove(0).run();
            assertEquals("updated", displayedMemo.getText());
            verify(wallet).setTxNote("tx", "updated");
        }

        @Test
        void hidingAndReopeningDiscardsTheDraftWithoutSaving() {
            show("tx", "saved note");
            beginEdit();
            memo.setText("discard this");
            ((Overlay<?>) window).onHidden();
            show("tx", "saved note");
            assertEquals("saved note", displayedMemo.getText());
            assertFalse(shown(save));
            assertTrue(background.isEmpty());
            verify(wallet, never()).setTxNote(anyString(), anyString());
            verifyNoInteractions(refresh);
        }

        @Test
        void failedSaveRetainsInputAndDoneWaitsForSuccessfulRetry() {
            show("tx", "old");
            beginEdit();
            memo.setText("  new\n");
            doThrow(new IllegalStateException("disk full")).doNothing().when(wallet).setTxNote("tx", "new");
            Button done = ((Overlay<?>) window).actionButton;
            press(done);
            assertTrue(background.isEmpty());
            done.fire();
            assertEquals(0, closes);
            assertTrue(done.isDisabled());
            assertEquals(Res.get("txDetailsWindow.note.saving"), done.getText());
            assertTrue(shown(save));
            background.remove(0).run();
            assertFalse(done.isDisabled());
            assertEquals(Res.get("funds.withdrawal.sent.done"), done.getText());
            assertEquals("  new\n", memo.getText());
            assertTrue(shown(save));
            assertFalse(save.isDisabled());
            assertFalse(cancel.isDisabled());
            assertEquals("old", displayedMemo.getText());
            Label error = (Label) ((Overlay<?>) window).gridPane.lookup(".error-text");
            assertTrue(error.isVisible());
            assertEquals(0, closes);
            verifyNoInteractions(refresh);
            done.fire();
            background.remove(0).run();
            assertFalse(error.isVisible());
            assertFalse(shown(save));
            assertEquals("new", displayedMemo.getText());
            assertEquals(1, closes);
            verify(refresh).run();
            assertTrue(popups.constructed().isEmpty());
        }

        @Test
        void failedSaveCanBeCancelledWithoutRetrying() {
            show("tx", "old");
            beginEdit();
            memo.setText("new");
            doThrow(new IllegalStateException("disk full")).when(wallet).setTxNote("tx", "new");
            save.fire();
            ((Overlay<?>) window).actionButton.fire();
            assertEquals(0, closes);
            key(KeyCode.ESCAPE, false);
            assertEquals(0, closes);
            ((Overlay<?>) window).doClose();
            assertEquals(0, closes);
            assertEquals(1, background.size());
            background.remove(0).run();
            assertEquals("new", memo.getText());
            assertTrue(shown(save));
            assertFalse(save.isDisabled());
            assertTrue(((Overlay<?>) window).gridPane.lookup(".error-text").isVisible());
            assertTrue(popups.constructed().isEmpty());

            cancel.fire();

            assertEquals("old", displayedMemo.getText());
            assertFalse(shown(save));
            ((Overlay<?>) window).actionButton.fire();
            assertEquals(1, closes);
            assertTrue(background.isEmpty());
            verify(wallet).setTxNote("tx", "new");
            verifyNoInteractions(refresh);
        }

        @Test
        void pendingSaveDoesNotChangeOrCloseAReusedWindow() {
            show("first", "old");
            beginEdit();
            memo.setText("edited");
            ((Overlay<?>) window).actionButton.fire();
            show("second", "second memo");
            background.remove(0).run();
            verify(wallet).setTxNote("first", "edited");
            assertEquals("second memo", displayedMemo.getText());
            assertFalse(shown(save));
            assertEquals(0, closes);
        }

        @Test
        void pendingSaveCannotBeDismissedOrSubmittedAgain() {
            for (String dismissal : List.of("done", "escape", "close")) {
                show(dismissal, "old");
                beginEdit();
                memo.setText("edited");
                Button done = ((Overlay<?>) window).actionButton;
                save.fire();
                assertTrue(done.isDisabled());
                assertEquals(Res.get("txDetailsWindow.note.saving"), done.getText());
                assertTrue(save.isDisabled());
                save.fire();
                int previousCloses = closes;

                if (dismissal.equals("done")) done.fire();
                else if (dismissal.equals("escape")) key(KeyCode.ESCAPE, false);
                else ((Overlay<?>) window).doClose();

                assertEquals(previousCloses, closes);
                assertTrue(((Overlay<?>) window).isDisplayed);
                assertEquals(1, background.size());
                background.remove(0).run();
                verify(wallet).setTxNote(dismissal, "edited");
                assertEquals(previousCloses, closes);
                assertFalse(done.isDisabled());
                assertEquals(Res.get("funds.withdrawal.sent.done"), done.getText());
                done.fire();
                assertEquals(previousCloses + 1, closes);
            }
            verify(refresh, times(3)).run();
            assertTrue(popups.constructed().isEmpty());
        }

        @Test
        void saveCompletionDuringHideDoesNotCloseAgainOrLoseFailure() {
            deferHide = true;
            for (boolean fail : List.of(false, true)) {
                String txId = fail ? "failure" : "success";
                show(txId, "old");
                beginEdit();
                memo.setText("edited");
                if (fail) doThrow(new IllegalStateException("disk full")).when(wallet).setTxNote(txId, "edited");
                ((Overlay<?>) window).actionButton.fire();
                window.hide();
                int previousCloses = closes;

                background.remove(0).run();

                assertEquals(previousCloses, closes);
                ((Overlay<?>) window).onHidden();
            }
            assertEquals(1, popups.constructed().size());
            verify(popups.constructed().getFirst()).warning(Res.get("funds.tx.memo.saveFailedForTx", "failure"));
            verify(popups.constructed().getFirst()).show();
            verify(refresh).run();
        }

        @Test
        void saveFailureAfterReopeningLeavesTheNewDraftAlone() {
            show("first", "old");
            beginEdit();
            memo.setText("edited");
            doThrow(new IllegalStateException("disk full")).when(wallet).setTxNote("first", "edited");
            save.fire();
            window.hide();
            show("second", "second memo");
            beginEdit();
            memo.setText("second draft");

            background.remove(0).run();

            assertEquals("second draft", memo.getText());
            assertEquals("second memo", displayedMemo.getText());
            assertTrue(shown(save));
            assertFalse(save.isDisabled());
            assertFalse(((Overlay<?>) window).gridPane.lookup(".error-text").isVisible());
            assertEquals(1, closes);
            assertEquals(1, popups.constructed().size());
            verify(popups.constructed().getFirst()).warning(Res.get("funds.tx.memo.saveFailedForTx", "first"));
            verify(popups.constructed().getFirst()).show();
            verifyNoInteractions(refresh);
        }

        @Test
        void reopeningTheSameTransactionWaitsForThePendingSave() {
            for (boolean fail : List.of(false, true)) {
                String txId = fail ? "failure" : "success";
                show(txId, "old");
                beginEdit();
                memo.setText("edited");
                if (fail) doThrow(new IllegalStateException("disk full")).when(wallet).setTxNote(txId, "edited");
                ((Overlay<?>) window).actionButton.fire();
                window.hide();
                show(txId, "old");
                assertTrue(edit.isDisabled());
                assertTrue(save.isDisabled());
                assertTrue(((Overlay<?>) window).actionButton.isDisabled());
                int previousCloses = closes;

                background.remove(0).run();

                verify(wallet).setTxNote(txId, "edited");
                assertEquals(fail ? "old" : "edited", displayedMemo.getText());
                assertFalse(edit.isDisabled());
                assertEquals(previousCloses, closes);
                assertFalse(shown(save));
                assertTrue(background.isEmpty());
                beginEdit();
                assertEquals(fail ? "old" : "edited", memo.getText());
            }
            verify(refresh).run();
            assertEquals(1, popups.constructed().size());
            verify(popups.constructed().getFirst()).warning(Res.get("funds.tx.memo.saveFailedForTx", "failure"));
            verify(popups.constructed().getFirst()).show();
        }

        private void beginEdit() {
            if (shown(add)) add.fire();
            else edit.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, " ", " ", KeyCode.SPACE, false, false, false, false));
        }

        private void key(KeyCode code, boolean shift) {
            memo.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, shift, false, false, false));
        }

        private void press(Node node) {
            node.fireEvent(new MouseEvent(MouseEvent.MOUSE_PRESSED, 0, 0, 0, 0, MouseButton.PRIMARY, 1,
                    false, false, false, false, true, false, false, false, false, true, null));
        }

        private boolean shown(Node node) {
            while (node != null) {
                if (!node.isVisible()) return false;
                node = node.getParent();
            }
            return true;
        }

        private void show(String hash, String note) {
            TransactionsListItem item = mock(TransactionsListItem.class);
            when(item.getTx()).thenReturn(new MoneroTxWallet().setHash(hash).setNote(note).setIncomingTransfers(List.of()));
            window.show(item, refresh);
            GridPane pane = ((Overlay<?>) window).gridPane;
            memo = pane.lookupAll(".text-area").stream().map(node -> (TextArea) node)
                    .filter(TextArea::isEditable).findFirst().orElseThrow();
            displayedMemo = pane.lookupAll(".text-area").stream().map(node -> (TextArea) node)
                    .filter(area -> !area.isEditable() && area.getStyleClass().contains("confirm-send-row-value"))
                    .findFirst().orElseThrow();
            edit = pane.lookupAll(".confirm-send-copy").stream().map(node -> (Label) node)
                    .filter(label -> Res.get("shared.edit").equals(label.getAccessibleText())).findFirst().orElseThrow();
            assertEquals(1, ((Pane) edit.getParent()).getChildren().stream()
                    .filter(node -> node.getStyleClass().contains("confirm-send-copy")).count());
            add = (Button) pane.lookup(".tx-note-add");
            save = (Button) pane.lookup(".tx-note-save");
            cancel = pane.lookupAll(".button").stream().map(node -> (Button) node)
                    .filter(button -> Res.get("shared.cancel").equals(button.getText())).findFirst().orElseThrow();
        }
    }

    @Nested
    class NetworkSettings {
        private final XmrConnectionService connections = mock(XmrConnectionService.class);
        private final SimpleObjectProperty<Filter> filter = new SimpleObjectProperty<>();
        private final List<MoneroRpcConnection> live = new ArrayList<>();
        private final List<Runnable> background = new ArrayList<>();
        private final String customAddress = "custom.example:18081";
        private Executor originalExecutor;
        private MockedStatic<Application> application;
        private MockedStatic<GUIUtil> gui;
        private MockedStatic<ThreadUtils> tasks;
        private MockedStatic<UserThread> userThread;
        private MockedConstruction<haveno.desktop.main.overlays.popups.Popup> popups;
        private Preferences preferences;
        private XmrNodes nodes;
        private XmrLocalNode localNode;
        private NetworkSettingsView view;
        private Map<String, Object> controls;
        private Runnable refresh;

        @BeforeEach
        void setUp() throws IOException {
            Res.setup();
            originalExecutor = UserThread.getExecutor();
            UserThread.setExecutor(Runnable::run);
            application = mockStatic(Application.class);
            application.when(Application::getUserAgentStylesheet).thenReturn(Application.STYLESHEET_MODENA);
            gui = mockStatic(GUIUtil.class);
            tasks = mockStatic(ThreadUtils.class);
            tasks.when(() -> ThreadUtils.submitToPool(any(Runnable.class))).thenAnswer(invocation -> {
                background.add(invocation.getArgument(0));
                return CompletableFuture.completedFuture(null);
            });
            userThread = mockStatic(UserThread.class, CALLS_REAL_METHODS);
            userThread.when(() -> UserThread.runPeriodically(any(Runnable.class), anyLong())).thenAnswer(invocation -> {
                refresh = invocation.getArgument(0);
                return mock(Timer.class);
            });
            popups = mockConstruction(haveno.desktop.main.overlays.popups.Popup.class, withSettings().defaultAnswer(RETURNS_SELF));
            Config config = new Config();
            nodes = mock(XmrNodes.class);
            var provided = new XmrNodes.XmrNode(MoneroNodesOption.PROVIDED, null, null, "provided.example", 18081, 1, null);
            var publicNode = new XmrNodes.XmrNode(MoneroNodesOption.PUBLIC, null, null, "public.example", 18081, 2, null);
            when(nodes.getProvidedXmrNodes()).thenReturn(List.of(provided));
            when(nodes.getPublicXmrNodes()).thenReturn(List.of(publicNode));
            when(nodes.getAllXmrNodes()).thenReturn(List.of(provided, publicNode));
            preferences = new Preferences(mock(PersistenceManager.class), config, null, nodes);
            preferences.setUseTorForXmrOrdinal(UseTorForXmr.OFF.ordinal());
            preferences.applyNodeSettings(MoneroNodesOption.PUBLIC, customAddress);
            live.add(new MoneroRpcConnection(publicNode.getUri()));
            when(connections.getConnections()).thenAnswer(invocation -> new ArrayList<>(live));
            when(connections.getConnection()).thenAnswer(invocation -> live.isEmpty() ? null : live.get(0));
            when(connections.isConnected()).thenReturn(true);
            when(connections.chainHeightProperty()).thenReturn(new SimpleLongProperty(1000));
            doAnswer(invocation -> {
                preferences.applyNodeSettings(invocation.getArgument(0), invocation.getArgument(1));
                return null;
            }).when(connections).setNodeSettings(any(), any(), any());
            localNode = mock(XmrLocalNode.class);
            when(localNode.shouldBeIgnored()).thenReturn(true);
            FilterManager filters = mock(FilterManager.class);
            when(filters.filterProperty()).thenReturn(filter);
            when(filters.getFilter()).thenAnswer(invocation -> filter.get());
            P2PService p2p = mock(P2PService.class, RETURNS_DEEP_STUBS);
            when(p2p.getNetworkNode().getNodeAddress()).thenReturn(null);
            view = new NetworkSettingsView(config, p2p, connections, preferences, nodes, filters,
                    mock(TorNetworkSettingsWindow.class), mock(ClockWatcher.class), mock(XmrWalletService.class), localNode);
            FXMLLoader loader = new FXMLLoader(NetworkSettingsView.class.getResource("NetworkSettingsView.fxml"));
            loader.setControllerFactory(type -> view);
            loader.load();
            controls = loader.getNamespace();
            view.activate();
        }

        @AfterEach
        void tearDown() {
            if (view != null) view.deactivate();
            if (popups != null) popups.close();
            if (userThread != null) userThread.close();
            if (tasks != null) tasks.close();
            if (gui != null) gui.close();
            if (application != null) application.close();
            UserThread.setExecutor(originalExecutor);
        }

        @Test
        void tabsShowAListAndOnlyTheUseButtonSwitches() {
            assertTrue(inUse(MoneroNodesOption.PUBLIC));
            assertFalse(useButton().isVisible());
            tab(MoneroNodesOption.CUSTOM).fire();
            assertTrue(tab(MoneroNodesOption.CUSTOM).isSelected());
            assertTrue(inUse(MoneroNodesOption.PUBLIC));
            assertEquals(Res.get("settings.net.useCustom"), useButton().getText());
            assertEquals(MoneroNodesOption.PUBLIC, preferences.getMoneroNodesOption());
            assertTrue(nodeRow(new MoneroRpcConnection("http://" + customAddress)).isUnchecked());

            doAnswer(invocation -> {
                preferences.setCustomNodes(invocation.getArgument(0));
                return null;
            }).when(connections).setCustomNodes(anyString());
            TextField input = (TextField) controls.get("addInput");
            input.setText("another.example:18081");
            ((Button) controls.get("addButton")).fire();
            assertEquals("", input.getText());
            assertEquals(2, nodeTable().getItems().size());
            assertTrue(input.isDisabled());
            background.remove(0).run();
            assertEquals(customAddress + ",another.example:18081", preferences.getNetworkSettings().customNodes());
            assertEquals(MoneroNodesOption.PUBLIC, preferences.getMoneroNodesOption());
            assertFalse(input.isDisabled());
            verify(connections, never()).addCustomNode(anyString());
            verify(connections, never()).probeConnection(any());

            tab(MoneroNodesOption.PUBLIC).fire();
            assertFalse(useButton().isVisible());
            assertEquals(1, nodeTable().getItems().size());
            tab(MoneroNodesOption.CUSTOM).fire();
            assertEquals(2, nodeTable().getItems().size());
            useButton().fire();
            assertFalse(useButton().isVisible());
            assertTrue(inUse(MoneroNodesOption.CUSTOM));
            background.remove(0).run();
            verify(connections).setNodeSettings(MoneroNodesOption.CUSTOM, customAddress + ",another.example:18081", null);
            assertEquals(MoneroNodesOption.CUSTOM, preferences.getMoneroNodesOption());
            assertTrue(background.isEmpty());
        }

        @Test
        void rolledBackSwitchKeepsEditsOnTheRunningList() {
            MoneroRpcConnection custom = new MoneroRpcConnection("http://" + customAddress);
            preferences.applyNodeSettings(MoneroNodesOption.CUSTOM, customAddress);
            live.set(0, custom);
            refresh.run();
            doThrow(new IllegalStateException("Public nodes are blocked by filter")).when(connections).setNodeSettings(eq(MoneroNodesOption.PUBLIC), any(), any());
            tab(MoneroNodesOption.PUBLIC).fire();
            useButton().fire();
            tab(MoneroNodesOption.CUSTOM).fire();
            assertTrue(useButton().isVisible());
            background.remove(0).run();
            assertFalse(useButton().isVisible());
            assertTrue(inUse(MoneroNodesOption.CUSTOM));

            ((TextField) controls.get("addInput")).setText("another.example:18081");
            ((Button) controls.get("addButton")).fire();
            background.remove(0).run();
            verify(connections).addCustomNode("another.example:18081");
            verify(connections, never()).setCustomNodes(anyString());
        }

        @Test
        void queuedCustomSelectionKeepsTheSavedNodes() {
            preferences.applyNodeSettings(MoneroNodesOption.CUSTOM, customAddress);
            live.set(0, new MoneroRpcConnection("http://" + customAddress));
            refresh.run();
            tab(MoneroNodesOption.PUBLIC).fire();
            useButton().fire();
            tab(MoneroNodesOption.CUSTOM).fire();
            useButton().fire();
            assertEquals(1, nodeTable().getItems().size());
            ((TextField) controls.get("addInput")).setText("another.example:18081");
            ((Button) controls.get("addButton")).fire();
            assertEquals(2, nodeTable().getItems().size());
            background.remove(0).run();
            background.remove(0).run();
            verify(connections).setNodeSettings(MoneroNodesOption.CUSTOM, customAddress + ",another.example:18081", null);
        }

        @Test
        void useOfAnotherSourceKeepsAQueuedCustomNodeEdit() {
            tab(MoneroNodesOption.CUSTOM).fire();
            useButton().fire();
            ((TextField) controls.get("addInput")).setText("another.example:18081");
            ((Button) controls.get("addButton")).fire();
            tab(MoneroNodesOption.PROVIDED).fire();
            useButton().fire();
            background.remove(0).run();
            background.remove(0).run();
            var order = inOrder(connections);
            order.verify(connections).setNodeSettings(MoneroNodesOption.CUSTOM, customAddress, null);
            order.verify(connections).setNodeSettings(MoneroNodesOption.PROVIDED, customAddress + ",another.example:18081", null);
            assertEquals(customAddress + ",another.example:18081", preferences.getNetworkSettings().customNodes());
            assertTrue(background.isEmpty());
        }

        @Test
        void filterBlockingPublicNodesKeepsAQueuedCustomNodeEdit() {
            tab(MoneroNodesOption.CUSTOM).fire();
            useButton().fire();
            ((TextField) controls.get("addInput")).setText("another.example:18081");
            ((Button) controls.get("addButton")).fire();
            tab(MoneroNodesOption.PUBLIC).fire();
            useButton().fire();
            Filter restriction = mock(Filter.class);
            when(restriction.isPreventPublicXmrNetwork()).thenReturn(true);
            preferences.setPublicMoneroNodesBlocked(true);
            filter.set(restriction);
            background.remove(0).run();
            assertEquals(1, background.size());
            background.remove(0).run();
            verify(connections, never()).setNodeSettings(eq(MoneroNodesOption.PUBLIC), any(), any());
            verify(connections).setNodeSettings(MoneroNodesOption.CUSTOM, customAddress + ",another.example:18081", null);
            assertTrue(inUse(MoneroNodesOption.CUSTOM));
            assertTrue(background.isEmpty());
        }

        @Test
        void savedNodesAndArrowKeysFollowTheTabs() {
            tab(MoneroNodesOption.CUSTOM).fire();
            ((TextField) controls.get("addInput")).setText("another.example:18081");
            ((Button) controls.get("addButton")).fire();
            tab(MoneroNodesOption.PUBLIC).fire();
            assertEquals(1, nodeTable().getItems().size());
            tab(MoneroNodesOption.CUSTOM).fire();
            assertEquals(2, nodeTable().getItems().size());
            background.remove(0).run();

            tab(MoneroNodesOption.PUBLIC).getToggleGroup().selectToggle(tab(MoneroNodesOption.PUBLIC));
            assertEquals(1, nodeTable().getItems().size());
            assertFalse(useButton().isVisible());
            tab(MoneroNodesOption.CUSTOM).getToggleGroup().selectToggle(tab(MoneroNodesOption.CUSTOM));
            assertTrue(useButton().isVisible());
            refresh.run();
            assertTrue(tab(MoneroNodesOption.CUSTOM).isSelected());
            tab(MoneroNodesOption.CUSTOM).fire(); // clicking the selected tab keeps it selected
            assertTrue(tab(MoneroNodesOption.CUSTOM).isSelected());
            assertTrue(useButton().isVisible());
        }

        @Test
        void confirmedSourceAndAddedNodesAreListedBeforeTheServiceListsThem() {
            tab(MoneroNodesOption.CUSTOM).fire();
            useButton().fire();
            MoneroRpcConnection custom = new MoneroRpcConnection("http://" + customAddress);
            assertEquals(1, nodeTable().getItems().size());
            assertTrue(nodeRow(custom).isChecking());
            assertTrue(((Node) controls.get("addRow")).isVisible());

            TextField input = (TextField) controls.get("addInput");
            assertFalse(input.isDisabled());
            input.setText("another.example:18081");
            ((Button) controls.get("addButton")).fire();
            MoneroRpcConnection another = new MoneroRpcConnection("http://another.example:18081");
            assertTrue(nodeRow(another).isChecking());
            assertEquals(1, background.size());
            live.set(0, custom);
            background.remove(0).run();
            live.add(another);
            background.remove(0).run();
            var order = inOrder(connections);
            order.verify(connections).setNodeSettings(MoneroNodesOption.CUSTOM, customAddress, null);
            order.verify(connections).setNodeSettings(MoneroNodesOption.CUSTOM, customAddress + ",another.example:18081", null);
            assertFalse(nodeRow(another).isChecking());

            MoneroRpcConnection third = new MoneroRpcConnection("http://third.example:18081");
            when(connections.addCustomNode("third.example:18081")).thenAnswer(invocation -> {
                live.add(third);
                return third;
            });
            input.setText("third.example:18081");
            ((Button) controls.get("addButton")).fire();
            assertEquals("", input.getText());
            assertTrue(nodeRow(third).isUnchecked());
            verify(connections, never()).addCustomNode(anyString());
            background.remove(0).run();
            assertTrue(nodeRow(third).isUnchecked());
            assertTrue(background.isEmpty());
            verify(connections, never()).probeConnection(any());
        }

        @Test
        void addedNodeIsCheckedOnlyWhileDisconnected() {
            preferences.applyNodeSettings(MoneroNodesOption.CUSTOM, customAddress);
            when(connections.isConnected()).thenReturn(false);
            refresh.run();
            MoneroRpcConnection added = new MoneroRpcConnection("http://another.example:18081");
            when(connections.addCustomNode("another.example:18081")).thenAnswer(invocation -> {
                live.add(added);
                return added;
            });
            doThrow(new IllegalStateException("Connection service is not running")).when(connections).addCustomNode("failed.example:18081");

            ((TextField) controls.get("addInput")).setText("another.example:18081 failed.example:18081");
            ((Button) controls.get("addButton")).fire();
            assertTrue(nodeRow(added).isChecking());
            assertTrue(nodeRow(new MoneroRpcConnection("http://failed.example:18081")).isChecking());
            background.remove(0).run();
            assertEquals(2, nodeTable().getItems().size());
            assertTrue(nodeRow(added).isChecking());
            background.remove(0).run();

            verify(connections).probeConnection(added);
            verify(connections).connectToNodeIfDisconnected(eq(added), any());
            assertFalse(nodeRow(added).isChecking());
            assertTrue(background.isEmpty());
        }

        @Test
        void queuedSourceChangesApplyOnlyTheLatestSelection() {
            for (MoneroNodesOption option : List.of(MoneroNodesOption.CUSTOM, MoneroNodesOption.PROVIDED, MoneroNodesOption.PUBLIC)) {
                tab(option).fire();
                useButton().fire();
            }
            assertEquals(1, background.size());
            assertTrue(tab(MoneroNodesOption.PUBLIC).isSelected());

            background.remove(0).run();
            assertEquals(1, background.size());
            background.remove(0).run();

            var order = inOrder(connections);
            order.verify(connections).setNodeSettings(MoneroNodesOption.CUSTOM, customAddress, null);
            order.verify(connections).setNodeSettings(MoneroNodesOption.PUBLIC, customAddress, null);
            verify(connections, never()).setNodeSettings(eq(MoneroNodesOption.PROVIDED), any(), any());
            assertEquals(MoneroNodesOption.PUBLIC, preferences.getMoneroNodesOption());
            assertTrue(inUse(MoneroNodesOption.PUBLIC));
        }

        @Test
        void emptyCustomSelectionAndTorChangesDoNotChangeTheRunningSettings() {
            preferences.applyNodeSettings(MoneroNodesOption.PUBLIC, "");
            refresh.run();
            tab(MoneroNodesOption.CUSTOM).fire();
            assertEquals(MoneroNodesOption.PUBLIC, preferences.getMoneroNodesOption());
            assertTrue(nodeTable().getItems().isEmpty());
            assertTrue(useButton().isDisabled());
            tab(MoneroNodesOption.PUBLIC).fire();
            assertEquals(1, nodeTable().getItems().size());

            @SuppressWarnings("unchecked")
            ComboBox<UseTorForXmr> tor = (ComboBox<UseTorForXmr>) controls.get("tor");
            tor.setValue(UseTorForXmr.ON);
            assertEquals(UseTorForXmr.ON, preferences.getNetworkSettings().tor());
            assertEquals(UseTorForXmr.OFF, preferences.getUseTorForXmr());
            assertTrue(((Node) controls.get("torPending")).isVisible());
            tor.setValue(UseTorForXmr.OFF);
            assertFalse(((Node) controls.get("torPending")).isVisible());
            assertTrue(background.isEmpty());
        }

        @Test
        void filterNoticePersistsUntilTheRunningListIsAllowed() {
            Filter restriction = mock(Filter.class);
            when(restriction.isPreventPublicXmrNetwork()).thenReturn(true);
            preferences.setPublicMoneroNodesBlocked(true);
            filter.set(restriction);
            refresh.run();

            assertTrue(tab(MoneroNodesOption.PROVIDED).isSelected());
            assertTrue(inUse(MoneroNodesOption.PROVIDED));
            assertTrue(((Node) controls.get("statusNote")).isVisible());
            assertEquals(Res.get("settings.net.filterPending"), ((Label) controls.get("statusTitle")).getText());
            verify(connections, never()).setNodeSettings(any(), any(), any());

            live.clear();
            refresh.run();
            assertEquals(Res.get("settings.net.noUsableNodes"), ((Label) controls.get("statusTitle")).getText());
            live.add(new MoneroRpcConnection("http://provided.example:18081"));
            refresh.run();
            assertFalse(((Node) controls.get("statusNote")).isVisible());
            live.set(0, new MoneroRpcConnection("http://custom.example:18081"));
            preferences.applyNodeSettings(MoneroNodesOption.CUSTOM, customAddress);
            refresh.run();
            assertFalse(((Node) controls.get("statusNote")).isVisible());
        }

        @Test
        void rejectedNodeEditsShowLocalizedErrorsAndKeepTheInput() {
            preferences.applyNodeSettings(MoneroNodesOption.CUSTOM, customAddress);
            refresh.run();
            TextField input = (TextField) controls.get("addInput");
            input.setText("another.example:18081");
            doThrow(new IllegalStateException("Connection service is not running")).when(connections).addCustomNode(anyString());

            ((Button) controls.get("addButton")).fire();
            background.remove(0).run();

            assertEquals("another.example:18081", input.getText());
            assertEquals("another.example:18081: " + Res.get("settings.net.serviceNotRunning"), ((Label) controls.get("addHint")).getText());
            assertFalse(input.isDisabled());
            verify(connections, never()).probeConnection(any());
        }

        @Test
        void oldRemoteFailuresShowAsUncheckedWithoutRechecking() {
            long now = System.currentTimeMillis();
            live.get(0).setOnline(false);
            live.get(0).setAttribute("lastChecked", now - 900000);
            MoneroRpcConnection old = addNode("old.example", false, now - 900000);
            MoneroRpcConnection recent = addNode("recent.example", false, now - 540000);
            MoneroRpcConnection local = addNode("127.0.0.1", false, now - 900000);
            MoneroRpcConnection peerless = addNode("peerless.example", false, now - 900000);
            peerless.setAttribute("lastInfo", new MoneroDaemonInfo());
            MoneroRpcConnection login = addNode("login.example", true, now - 900000);
            login.setAuthenticated(false);
            when(connections.isConnected()).thenReturn(false);

            view.deactivate();
            view.activate();

            assertTrue(background.isEmpty());
            verify(connections, never()).probeConnection(any());
            assertTrue(nodeRow(old).isUnchecked());
            assertEquals(Res.get("settings.net.notChecked"), nodeRow(old).getStatus());
            assertFalse(nodeRow(recent).isUnchecked());
            assertEquals(Res.get("settings.net.notReachable"), nodeRow(recent).getStatus());
            assertEquals(Res.get("settings.net.notRunning"), nodeRow(local).getStatus());
            assertEquals(Res.get("settings.net.noNodePeers"), nodeRow(peerless).getStatus());
            assertEquals(Res.get("settings.net.requiresLogin"), nodeRow(login).getStatus());
            assertEquals(Res.get("settings.net.notResponding"), nodeRow(live.get(0)).getStatus());

            recent.setAttribute("lastChecked", now - 660000);
            refresh.run();
            assertTrue(nodeRow(recent).isUnchecked());
            assertEquals(Res.get("settings.net.notChecked"), nodeRow(recent).getStatus());
            assertTrue(background.isEmpty());
        }

        @Test
        void otherNodesShowNoResponseTimeFromAnOldCheck() {
            long now = System.currentTimeMillis();
            live.get(0).setOnline(true);
            live.get(0).setResponseTime(800L);
            live.get(0).setAttribute("lastChecked", now - 900000);
            MoneroRpcConnection old = addNode("old.example", true, now - 900000);
            old.setResponseTime(14000L);
            MoneroRpcConnection recent = addNode("recent.example", true, now - 540000);
            recent.setResponseTime(9000L);
            refresh.run();

            assertEquals(800L, nodeRow(live.get(0)).getResponseTime());
            assertNull(nodeRow(old).getResponseTime());
            assertEquals(Res.get("settings.net.online"), nodeRow(old).getStatus());
            assertEquals(9000L, nodeRow(recent).getResponseTime());

            recent.setAttribute("lastChecked", now - 660000);
            refresh.run();
            assertNull(nodeRow(recent).getResponseTime());
            assertEquals(Res.get("settings.net.online"), nodeRow(recent).getStatus());
        }

        @Test
        void publicNodesListTheLocalNodeOnlyWhileItRuns() {
            String localUri = "http://127.0.0.1:18081";
            MoneroRpcConnection localState = new MoneroRpcConnection(localUri);
            MoneroDaemonRpc daemon = mock(MoneroDaemonRpc.class);
            when(daemon.getRpcConnection()).thenReturn(localState);
            when(localNode.getDaemon()).thenReturn(daemon);
            when(localNode.equalsUri(anyString())).thenAnswer(invocation -> List.of(localUri, "http://localhost:18081").contains(invocation.getArgument(0)));
            List<XmrNodes.XmrNode> all = new ArrayList<>(nodes.getAllXmrNodes());
            all.add(new XmrNodes.XmrNode(MoneroNodesOption.PUBLIC, null, null, "127.0.0.1", 18081, 1, "@local"));
            when(nodes.getAllXmrNodes()).thenReturn(all);
            MoneroRpcConnection local = addNode("127.0.0.1", false, System.currentTimeMillis());
            refresh.run();
            assertFalse(nodeTable().getItems().stream().anyMatch(item -> item.getConnection() == local));
            assertEquals(1, nodeTable().getItems().size());

            localState.setOnline(true);
            refresh.run();
            assertTrue(nodeTable().getItems().stream().anyMatch(item -> item.getConnection() == local));
            assertEquals(2, nodeTable().getItems().size());

            localState.setOnline(false);
            live.set(0, new MoneroRpcConnection("http://" + customAddress));
            preferences.applyNodeSettings(MoneroNodesOption.CUSTOM, customAddress + ",127.0.0.1:18081");
            refresh.run();
            assertTrue(nodeTable().getItems().stream().anyMatch(item -> item.getConnection() == local));
            assertEquals(2, nodeTable().getItems().size());

            live.set(0, new MoneroRpcConnection("http://localhost:18081")); // a local current node is not polled by the local node poller
            tab(MoneroNodesOption.PUBLIC).fire();
            assertTrue(nodeTable().getItems().stream().anyMatch(item -> item.getConnection() == local));
            assertEquals(3, nodeTable().getItems().size());
        }

        @Test
        void connectingFromAnotherListSwitchesToItStartingWithThatNode() throws Exception {
            String customUri = "http://" + customAddress;
            tab(MoneroNodesOption.CUSTOM).fire();
            doThrow(new IllegalStateException("Node is unavailable or is not synchronized")).when(connections).setNodeSettings(any(), any(), anyString());

            connectNow(0);
            background.remove(0).run();

            verify(connections).setNodeSettings(MoneroNodesOption.CUSTOM, customAddress, customUri);
            verify(popups.constructed().getFirst()).warning(Res.get("settings.net.connectFailed", customAddress, Res.get("settings.net.nodeUnavailable")));
            assertTrue(inUse(MoneroNodesOption.PUBLIC));
            assertTrue(tab(MoneroNodesOption.PUBLIC).isSelected());

            doAnswer(invocation -> {
                preferences.applyNodeSettings(invocation.getArgument(0), invocation.getArgument(1));
                live.set(0, new MoneroRpcConnection((String) invocation.getArgument(2)));
                return null;
            }).when(connections).setNodeSettings(any(), any(), anyString());
            tab(MoneroNodesOption.CUSTOM).fire();
            connectNow(0);
            assertTrue(((TextField) controls.get("addInput")).isDisabled()); // an added node would queue a switch to the best node
            background.remove(0).run();

            assertFalse(((TextField) controls.get("addInput")).isDisabled());
            assertTrue(inUse(MoneroNodesOption.CUSTOM));
            assertTrue(nodeRow(live.get(0)).isConnected());
            Label note = (Label) controls.get("selectionNote");
            assertTrue(note.isVisible());
            assertEquals(Res.get("settings.net.manualNode"), note.getText());
            assertEquals(1, popups.constructed().size());
        }

        @Test
        void connectingFromAnotherListChecksOnlyTheChosenNode() throws Exception {
            preferences.applyNodeSettings(MoneroNodesOption.PUBLIC, customAddress + ",another.example:18081");
            tab(MoneroNodesOption.CUSTOM).fire();
            connectNow(0);

            assertTrue(inUse(MoneroNodesOption.CUSTOM));
            assertTrue(nodeRow(new MoneroRpcConnection("http://" + customAddress)).isChecking());
            assertTrue(nodeRow(new MoneroRpcConnection("http://another.example:18081")).isUnchecked());

            tab(MoneroNodesOption.PUBLIC).fire();
            useButton().fire(); // a queued switch checks every node of its list
            assertTrue(inUse(MoneroNodesOption.PUBLIC));
            assertTrue(nodeRow(live.get(0)).isChecking());
            background.remove(0).run();
            background.remove(0).run();
            verify(connections).setNodeSettings(MoneroNodesOption.PUBLIC, customAddress + ",another.example:18081", null);
        }

        // the node menu is a window, which needs the FX thread, so its connect action runs directly
        private void connectNow(int index) throws Exception {
            Method connect = NetworkSettingsView.class.getDeclaredMethod("connectNow", MoneroNetworkListItem.class);
            connect.setAccessible(true);
            connect.invoke(view, nodeTable().getItems().get(index));
        }

        private MoneroRpcConnection addNode(String host, Boolean online, Long checked) {
            MoneroRpcConnection connection = new MoneroRpcConnection("http://" + host + ":18081");
            connection.setOnline(online);
            connection.setAttribute("lastChecked", checked);
            live.add(connection);
            return connection;
        }

        private MoneroNetworkListItem nodeRow(MoneroRpcConnection connection) {
            return nodeTable().getItems().stream().filter(item -> item.getConnection().getUri().equals(connection.getUri())).findFirst().orElseThrow();
        }

        @SuppressWarnings("unchecked")
        private TableView<MoneroNetworkListItem> nodeTable() {
            return (TableView<MoneroNetworkListItem>) controls.get("moneroConnectionsTableView");
        }

        private ToggleButton tab(MoneroNodesOption option) {
            return ((HBox) controls.get("sourceTabs")).getChildren().stream().filter(node -> node.getUserData() == option)
                    .map(node -> (ToggleButton) node).findFirst().orElseThrow();
        }

        private boolean inUse(MoneroNodesOption option) {
            return tab(option).getGraphic() != null;
        }

        private Button useButton() {
            return (Button) controls.get("useSourceButton");
        }
    }

    @Nested
    class RedesignedPopups {
        @Test
        void tradeRemindersAndConfirmationsHaveDistinctQueueIdentities() {
            Trade first = mock(Trade.class);
            Trade second = mock(Trade.class);
            when(first.getId()).thenReturn("first-trade");
            when(second.getId()).thenReturn("second-trade");
            when(first.getMaxTradePeriodDate()).thenReturn(new Date(Long.MAX_VALUE));
            when(second.getMaxTradePeriodDate()).thenReturn(new Date(Long.MAX_VALUE));
            assertNotEquals(new PaymentConfirmationWindow(first, null).toString(), new PaymentConfirmationWindow(second, null).toString());
            assertNotEquals(new PaymentConfirmationWindow(first, null).toString(), new PaymentConfirmationWindow(first, null, null, false).toString());
            assertNotEquals(new PaymentInstructionsWindow(first, null, true, null, false).toString(),
                    new PaymentInstructionsWindow(second, null, true, null, false).toString());
            assertNotEquals(new TradePeriodWindow(first).toString(), new TradePeriodWindow(second).toString());
        }

        @Test
        void reviewAmountsPreserveMetalAndCryptoPrecision() throws ReflectiveOperationException {
            var formatter = Class.forName("haveno.desktop.main.overlays.windows.HeroWindowComponents")
                    .getDeclaredMethod("volume", Volume.class);
            formatter.setAccessible(true);
            assertEquals("0.1234", formatter.invoke(null, Volume.parse("0.1234", "XAU")));
            assertEquals("0.0001", formatter.invoke(null, Volume.parse("0.0001", "XAG")));
            assertEquals("0.01234567", formatter.invoke(null, Volume.parse("0.01234567", "BTC")));
            assertEquals("506.00", formatter.invoke(null, Volume.parse("506", "EUR")));
            assertEquals(Res.get("shared.na"), formatter.invoke(null, new Object[]{null}));
        }

        @Test
        void paymentActionsUseTheReviewedTradeAfterSelectionChanges() {
            TradeManager manager = mock(TradeManager.class);
            PendingTradesDataModel dataModel = spy(new PendingTradesDataModel(manager, null, null, null, null,
                    null, null, null, null, null, null, null, null, null, null));
            BuyerTrade buyer = mock(BuyerTrade.class);
            SellerTrade seller = mock(SellerTrade.class);
            BuyerProtocol buyerProtocol = mock(BuyerProtocol.class);
            SellerProtocol sellerProtocol = mock(SellerProtocol.class);
            when(manager.getTradeProtocol(buyer)).thenReturn(buyerProtocol);
            when(manager.getTradeProtocol(seller)).thenReturn(sellerProtocol);

            when(dataModel.getTrade()).thenReturn(seller);
            dataModel.onPaymentSent(buyer, () -> {}, error -> {});
            verify(buyerProtocol).onPaymentSent(any(), any());

            when(dataModel.getTrade()).thenReturn(buyer);
            dataModel.onPaymentReceived(seller, () -> {}, error -> {});
            verify(sellerProtocol).onPaymentReceived(any(), any());
        }

        @Test
        void methodSpecificConfirmationPreferencesArePreserved() {
            assertEquals("confirmPaperReceiptSent", PaymentConfirmationWindow.methodConfirmationKey(mock(CashDepositAccountPayload.class)));
            assertEquals("westernUnionMTCNSent", PaymentConfirmationWindow.methodConfirmationKey(mock(WesternUnionAccountPayload.class)));
            assertEquals("moneyGramMTCNSent", PaymentConfirmationWindow.methodConfirmationKey(mock(MoneyGramAccountPayload.class)));
            assertEquals("halCashCodeInfo", PaymentConfirmationWindow.methodConfirmationKey(mock(HalCashAccountPayload.class)));
            assertNull(PaymentConfirmationWindow.methodConfirmationKey(mock(SepaAccountPayload.class)));
        }

        @Test
        void referenceWarningsRemainMethodSpecific() {
            assertTrue(PaymentInstructionsWindow.shouldShowReferenceWarning(mock(SepaAccountPayload.class)));
            assertTrue(PaymentInstructionsWindow.shouldShowReferenceWarning(mock(CashDepositAccountPayload.class)));
            assertFalse(PaymentInstructionsWindow.shouldShowReferenceWarning(mock(AssetAccountPayload.class)));
            assertFalse(PaymentInstructionsWindow.shouldShowReferenceWarning(mock(BlikAccountPayload.class)));
            assertFalse(PaymentInstructionsWindow.shouldShowReferenceWarning(mock(WesternUnionAccountPayload.class)));
            assertFalse(PaymentInstructionsWindow.shouldShowReferenceWarning(mock(HalCashAccountPayload.class)));
        }
    }

    @Nested
    class SupportNavigation {
        private final Navigation navigation = mock(Navigation.class);
        private final CachingViewLoader viewLoader = mock(CachingViewLoader.class);
        private final SupportView support = new SupportView(viewLoader, navigation, null, null, null, null, null, null, null);
        private final VBox root = mock(VBox.class);
        private final ViewPath path = ViewPath.to(MainView.class, SupportView.class, ArbitrationClientView.class);

        @BeforeEach
        void setup() throws ReflectiveOperationException {
            var rootField = AbstractView.class.getDeclaredField("root");
            rootField.setAccessible(true);
            rootField.set(support, root);
            when(root.getScene()).thenReturn(mock(Scene.class));
            when(navigation.getCurrentPath()).thenReturn(path);
            when(viewLoader.load(ArbitrationClientView.class)).thenReturn(mock(View.class));
        }

        @Test
        void loadsTheSubviewBeforeReturningFromFxNavigation() throws ReflectiveOperationException {
            try (MockedStatic<Platform> platform = mockStatic(Platform.class);
                 MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
                platform.when(Platform::isFxApplicationThread).thenReturn(true);

                navigate();

                verify(viewLoader).load(ArbitrationClientView.class);
                userThread.verifyNoInteractions();
            }
        }

        @Test
        void backgroundNavigationWaitsForTheUserThread() throws ReflectiveOperationException {
            try (MockedStatic<Platform> platform = mockStatic(Platform.class);
                 MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
                platform.when(Platform::isFxApplicationThread).thenReturn(false);
                ArgumentCaptor<Runnable> queued = ArgumentCaptor.forClass(Runnable.class);

                navigate();

                verifyNoInteractions(viewLoader);
                userThread.verify(() -> UserThread.execute(queued.capture()));
                queued.getValue().run();
                verify(viewLoader).load(ArbitrationClientView.class);
            }
        }

        @Test
        void queuedNavigationIgnoresChangedPathsAndDetachedViews() throws ReflectiveOperationException {
            for (boolean detached : List.of(false, true)) {
                try (MockedStatic<Platform> platform = mockStatic(Platform.class);
                     MockedStatic<UserThread> userThread = mockStatic(UserThread.class)) {
                    platform.when(Platform::isFxApplicationThread).thenReturn(false);
                    when(navigation.getCurrentPath()).thenReturn(path);
                    ArgumentCaptor<Runnable> queued = ArgumentCaptor.forClass(Runnable.class);

                    navigate();

                    userThread.verify(() -> UserThread.execute(queued.capture()));
                    if (detached) when(root.getScene()).thenReturn(null);
                    else when(navigation.getCurrentPath()).thenReturn(ViewPath.to(MainView.class, PortfolioView.class));
                    queued.getValue().run();
                    verifyNoInteractions(viewLoader);
                }
            }
        }

        private void navigate() throws ReflectiveOperationException {
            var method = SupportView.class.getDeclaredMethod("onNavigationRequested", ViewPath.class, Object.class);
            method.setAccessible(true);
            method.invoke(support, path, null);
        }
    }

    @Nested
    class DisputeFilters {
        private final ObservableList<Dispute> disputes = FXCollections.observableArrayList();
        private final ArbitrationManager manager = mock(ArbitrationManager.class);
        private final TradeManager tradeManager = mock(TradeManager.class);
        private final KeyRing keyRing = mock(KeyRing.class);
        private final PubKeyRing agent = mock(PubKeyRing.class);
        private Executor originalExecutor;
        private MockedStatic<Application> application;
        private MockedStatic<GUIUtil> gui;
        private MockedConstruction<Tooltip> tooltips;
        private TicketView view;

        @BeforeEach
        void setUp() {
            Res.setup();
            originalExecutor = UserThread.getExecutor();
            UserThread.setExecutor(Runnable::run);
            // avoid starting the JavaFX toolkit; these tests exercise controls without rendering them
            application = mockStatic(Application.class);
            application.when(Application::getUserAgentStylesheet).thenReturn(Application.STYLESHEET_MODENA);
            gui = mockStatic(GUIUtil.class);
            tooltips = mockConstruction(Tooltip.class);
            when(keyRing.getPubKeyRing()).thenReturn(agent);
            when(manager.getDisputesAsObservableList()).thenReturn(disputes);
            when(manager.getValidationExceptions()).thenReturn(FXCollections.observableArrayList());
            view = new TicketView();
            view.initialize();
            view.activate();
        }

        @AfterEach
        void tearDown() {
            if (view != null && view.isActive()) view.deactivate();
            if (tooltips != null) tooltips.close();
            if (gui != null) gui.close();
            if (application != null) application.close();
            UserThread.setExecutor(originalExecutor);
        }

        @Test
        void agentDefaultsToOpenAndUnreadWithIndependentTextSearch() {
            Dispute open = addDispute("trade-open", false, agent);
            Dispute closed = addDispute("trade-closed", true, agent);
            reply(closed);
            addDispute("trade-read", true, agent);
            assertEquals(List.of(open, closed), view.items());
            assertEquals("Open or unread", view.filterName());
            assertEquals("", view.searchText());

            view.search("closed");
            assertEquals(List.of(closed), view.items());
            view.selectFilter("ALL");
            assertEquals(List.of(closed), view.items());
            view.search("trade-open");
            assertEquals(List.of(open), view.items());
        }

        @Test
        void traderDefaultsToAllAndHidesTicketsWhereItIsTheAgent() {
            addDispute("own-agent-ticket", false, agent);
            PubKeyRing otherAgent = mock(PubKeyRing.class);
            Dispute open = addDispute("trader-open", false, otherAgent);
            Dispute closed = addDispute("trader-closed", true, otherAgent);
            var client = new ArbitrationClientView(manager, keyRing, tradeManager, null, null, null,
                    null, null, null, null, null, false) {
                {
                    root = mock(VBox.class);
                    when(root.getChildren()).thenReturn(FXCollections.observableArrayList());
                }

                void checkDefaultView() {
                    initialize();
                    activate();
                    try {
                        assertEquals("All", ticketFilterComboBox.getValue().toString());
                        assertEquals(List.of(open, closed), new ArrayList<>(filteredList));
                    } finally {
                        deactivate();
                    }
                }
            };
            client.checkDefaultView();
        }

        @Test
        void closedAndUnreadViewsApplyTheirOwnPredicates() {
            Dispute open = addDispute("open", false, agent);
            Dispute closed = addDispute("closed", true, agent);
            Dispute unread = addDispute("unread", true, agent);
            reply(open);
            reply(unread);
            view.selectFilter("CLOSED");
            assertEquals(List.of(closed, unread), view.items());
            view.selectFilter("UNREAD");
            assertEquals(List.of(open, unread), view.items());
            view.selectFilter("ALL");
            assertEquals(List.of(open, closed, unread), view.items());
        }

        @Test
        void closingAndReadingRetainRowsUntilFilterAdjustmentOrRevisit() {
            Dispute closing = addDispute("closing", false, agent);
            Dispute unread = addDispute("unread", true, agent);
            reply(unread);
            closing.setIsClosed();
            unread.setChatMessagesSeen(true);
            assertEquals(List.of(closing, unread), view.items());
            assertTrue(closing.isClosed());
            assertEquals(0, unread.unreadMessageCount(true));

            view.search(" ");
            assertTrue(view.items().isEmpty());
            closing.reOpen();
            assertEquals(List.of(closing), view.items());
            closing.setIsClosed();
            view.deactivate();
            view.activate();
            assertTrue(view.items().isEmpty());
        }

        @Test
        void unreadViewRetainsReadTicketsUntilDropdownChanges() {
            Dispute dispute = addDispute("trade", true, agent);
            reply(dispute);
            view.selectFilter("UNREAD");
            dispute.setChatMessagesSeen(true);
            assertEquals(List.of(dispute), view.items());
            view.selectFilter("CLOSED");
            view.selectFilter("UNREAD");
            assertTrue(view.items().isEmpty());
        }

        @Test
        void inactiveViewDoesNotRetainRowsForTheNextVisit() {
            view.selectFilter("ALL");
            view.deactivate();
            view.selectFilter("OPEN");
            addDispute("closed-while-away", true, agent);
            view.activate();
            assertTrue(view.items().isEmpty());
            addDispute("closed-after-return", true, agent);
            assertTrue(view.items().isEmpty());
            Dispute open = addDispute("new-open", false, agent);
            assertEquals(List.of(open), view.items());
        }

        @Test
        void revisitingPreservesSelectionWhenTheTicketStillMatches() {
            addDispute("first", false, agent);
            Dispute selected = addDispute("selected", false, agent);
            view.selectDispute(selected);
            view.deactivate();
            view.activate();
            assertEquals(selected, view.getSelectedDispute());
        }

        @Test
        void retainedIdentityCannotAdmitAReplacementFromAnotherAgent() {
            Dispute visible = addDispute("trade", false, agent);
            Dispute foreign = createDispute("trade", false, mock(PubKeyRing.class));
            disputes.set(0, foreign);
            assertEquals(visible, foreign);
            assertTrue(view.items().isEmpty());
        }

        @Test
        void replacingATicketInPlaceKeepsItRetained() {
            Dispute dispute = addDispute("trade", false, agent);
            Dispute other = addDispute("other", false, agent);
            dispute.setIsClosed();
            Dispute replacement = createDispute("trade", true, agent);
            disputes.set(0, replacement);
            reply(other);
            assertEquals(List.of(replacement, other), view.items());
        }

        @Test
        void placeholderTracksTicketsHiddenByTheView() {
            view.selectFilter("CLOSED");
            gui.clearInvocations();
            Dispute open = addDispute("open", false, agent);
            gui.verify(() -> GUIUtil.updateFilterPlaceholder(any(TableView.class), eq(true)));
            disputes.remove(open);
            gui.verify(() -> GUIUtil.updateFilterPlaceholder(any(TableView.class), eq(false)));

            view.selectFilter("ALL");
            gui.clearInvocations();
            addDispute("foreign", false, mock(PubKeyRing.class));
            gui.verify(() -> GUIUtil.updateFilterPlaceholder(any(TableView.class), eq(false)));
            gui.clearInvocations();
            view.search("foreign");
            gui.verify(() -> GUIUtil.updateFilterPlaceholder(any(TableView.class), eq(true)));
            gui.clearInvocations();
            view.search(" ");
            gui.verify(() -> GUIUtil.updateFilterPlaceholder(any(TableView.class), eq(false)));
        }

        @Test
        void liveArrivalsRespectTextAndRoleFilters() {
            view.search("target");
            Dispute target = addDispute("target", true, agent);
            Dispute other = addDispute("other", true, agent);
            Dispute foreign = addDispute("target-foreign", true, mock(PubKeyRing.class));
            reply(other);
            reply(foreign);
            assertTrue(view.items().isEmpty());
            reply(target);
            assertEquals(List.of(target), view.items());
            target.setChatMessagesSeen(true);
            Dispute incoming = addDispute("target-new", false, agent);
            assertEquals(List.of(target, incoming), view.items());
        }

        @Test
        void removingTicketsClearsRetentionAndDetachesListeners() {
            Dispute dispute = addDispute("trade", false, agent);
            dispute.setIsClosed();
            disputes.remove(dispute);
            assertTrue(view.items().isEmpty());
            disputes.add(dispute);
            assertTrue(view.items().isEmpty());
            reply(dispute);
            assertEquals(List.of(dispute), view.items());
            disputes.remove(dispute);

            List<Runnable> updates = captureUpdates();
            reply(dispute);
            assertTrue(updates.isEmpty());
        }

        @Test
        void queuedRefreshDoesNotUndoAnExplicitFilterChangeOrRevisit() {
            Dispute dispute = addDispute("trade", false, agent);
            List<Runnable> updates = captureUpdates();
            reply(dispute);
            view.selectFilter("CLOSED");
            List.copyOf(updates).forEach(Runnable::run);
            assertTrue(view.items().isEmpty());
            updates.clear();
            reply(dispute);
            view.deactivate();
            List.copyOf(updates).forEach(Runnable::run);
            UserThread.setExecutor(Runnable::run);
            view.activate();
            assertTrue(view.items().isEmpty());
            dispute.setIsClosed();
            assertEquals(List.of(dispute), view.items());
        }

        @Test
        void navigationToHiddenTicketClearsBothFilters() {
            Dispute dispute = addDispute("target", true, agent);
            view.search("other");
            view.deactivate();
            view.setDisputeToSelect(dispute);
            view.activate();
            assertEquals(List.of(dispute), view.items());
            assertEquals("All", view.filterName());
            assertEquals("", view.searchText());
            assertEquals(dispute, view.getSelectedDispute());
        }

        @Test
        void closedRowBecomesGreyWhenItsLastUnreadMessageIsRead() throws ReflectiveOperationException {
            Dispute dispute = addDispute("trade", true, agent);
            reply(dispute);
            Trade trade = mock(Trade.class);
            SimpleObjectProperty<Trade.DisputeState> tradeState = new SimpleObjectProperty<>(Trade.DisputeState.DISPUTE_REQUESTED);
            when(tradeManager.getTrade(dispute.getTradeId())).thenReturn(trade);
            when(trade.disputeStateProperty()).thenReturn(tradeState);
            TableRow<Dispute> row = new TableRow<>();
            TableCell<Dispute, Dispute> cell = view.stateCell();
            cell.updateTableRow(row);
            var update = cell.getClass().getDeclaredMethod("updateItem", Dispute.class, boolean.class);
            update.setAccessible(true);
            update.invoke(cell, dispute, false);
            assertEquals(1, row.getOpacity());
            dispute.setChatMessagesSeen(true);
            assertEquals(0.4, row.getOpacity());
            assertEquals(List.of(dispute), view.items());
            update.invoke(cell, null, true);
            reply(dispute);
            tradeState.set(Trade.DisputeState.DISPUTE_CLOSED);
            assertEquals(0.4, row.getOpacity());
            assertEquals("", cell.getText());
        }

        private Dispute addDispute(String tradeId, boolean closed, PubKeyRing disputeAgent) {
            Dispute dispute = createDispute(tradeId, closed, disputeAgent);
            disputes.add(dispute);
            return dispute;
        }

        private Dispute createDispute(String tradeId, boolean closed, PubKeyRing disputeAgent) {
            Contract contract = mock(Contract.class);
            when(contract.getBuyerNodeAddress()).thenReturn(new NodeAddress("buyer:9999"));
            when(contract.getSellerNodeAddress()).thenReturn(new NodeAddress("seller:9999"));
            Dispute dispute = new Dispute(0L, tradeId, 1, true, true, true, null, 0L, 0L,
                    contract, null, null, null, "{}", null, null, null, null, disputeAgent, false, SupportType.ARBITRATION);
            dispute.setState(closed ? Dispute.State.CLOSED : Dispute.State.OPEN);
            dispute.refreshAlertLevel(true);
            return dispute;
        }

        private void reply(Dispute dispute) {
            dispute.getChatMessages().add(new ChatMessage(SupportType.ARBITRATION, dispute.getTradeId(), 1,
                    true, "Trader reply", new NodeAddress("trader:9999")));
            dispute.refreshAlertLevel(true);
        }

        private class TicketView extends DisputeAgentView {
            TicketView() {
                super(manager, DisputeFilters.this.keyRing, DisputeFilters.this.tradeManager, null, null, null,
                        null, null, null, null, null, false);
                root = mock(VBox.class);
                when(root.getChildren()).thenReturn(FXCollections.observableArrayList());
                when(root.getScene()).thenReturn(mock(Scene.class));
                chatPopup = mock(DisputeChatPopup.class);
            }

            @Override
            public void activate() {
                super.activate();
            }

            @Override
            public void deactivate() {
                super.deactivate();
            }

            @Override
            protected SupportType getType() {
                return SupportType.ARBITRATION;
            }

            @Override
            protected DisputeSession getConcreteDisputeChatSession(Dispute dispute) {
                return mock(DisputeSession.class);
            }

            @Override
            protected void onCloseDispute(Dispute dispute) {
            }

            void selectFilter(String filter) {
                ticketFilterComboBox.setValue(TicketFilter.valueOf(filter));
            }

            void search(String text) {
                filterTextField.setText(text);
            }

            void selectDispute(Dispute dispute) {
                tableView.getSelectionModel().select(dispute);
            }

            List<Dispute> items() {
                return new ArrayList<>(filteredList);
            }

            boolean isActive() {
                return filteredList != null;
            }

            String filterName() {
                return ticketFilterComboBox.getValue().toString();
            }

            String searchText() {
                return filterTextField.getText();
            }

            TableCell<Dispute, Dispute> stateCell() {
                return stateColumn.getCellFactory().call(stateColumn);
            }
        }
    }

    @Nested
    class BackgroundTransitions {
        @Test
        void linuxSceneReplacementKeepsTheWholePopupFading() {
            try (MockedStatic<Utilities> utilities = mockStatic(Utilities.class)) {
                utilities.when(Utilities::isLinux).thenReturn(true);
                A popup = new A();
                popup.stage = mock(Stage.class);
                SimpleDoubleProperty opacity = new SimpleDoubleProperty(0);
                when(popup.stage.opacityProperty()).thenReturn(opacity);
                Pane content = new Pane();
                content.opacityProperty().bind(opacity);
                Scene scene = mock(Scene.class);
                when(scene.getRoot()).thenReturn(content);
                StackPane shell = new StackPane(content);

                popup.setSceneRoot(scene, shell);

                assertEquals(1, content.getOpacity());
                assertFalse(content.opacityProperty().isBound());
                assertEquals(0, shell.getOpacity());
                opacity.set(0.5);
                assertEquals(0.5, shell.getOpacity());
                assertEquals(1, content.getOpacity());
                verify(scene).setRoot(shell);
            }
        }

        @Test
        void disabledAnimationsApplyAndRemoveBlurImmediately() {
            for (boolean linux : List.of(false, true)) {
                try (MockedStatic<Utilities> utilities = mockStatic(Utilities.class)) {
                    utilities.when(Utilities::isLinux).thenReturn(linux);
                    Transitions transitions = new Transitions(mock(Preferences.class));
                    Pane node = new Pane();

                    transitions.blur(node, 150, -0.6, false, 15);

                    ColorAdjust darken;
                    if (linux) {
                        BoxBlur blur = (BoxBlur) node.getEffect();
                        assertEquals(10, blur.getWidth());
                        assertEquals(10, blur.getHeight());
                        darken = (ColorAdjust) blur.getInput();
                    } else {
                        GaussianBlur blur = (GaussianBlur) node.getEffect();
                        assertEquals(15, blur.getRadius());
                        darken = (ColorAdjust) blur.getInput();
                    }
                    assertEquals(CssTheme.isDarkTheme() ? 0.078 : -0.6, darken.getBrightness(), 0.0001);
                    assertTrue(node.isMouseTransparent());

                    transitions.removeEffect(node);

                    assertNull(node.getEffect());
                    assertFalse(node.isMouseTransparent());
                }
            }
        }

        @Test
        void disabledAnimationsDarkenImmediatelyWithoutBlur() {
            for (boolean linux : List.of(false, true)) {
                try (MockedStatic<Utilities> utilities = mockStatic(Utilities.class)) {
                    utilities.when(Utilities::isLinux).thenReturn(linux);
                    Transitions transitions = new Transitions(mock(Preferences.class));
                    Pane node = new Pane();

                    transitions.darken(node, 150, false);

                    ColorAdjust darken;
                    if (linux) {
                        BoxBlur blur = (BoxBlur) node.getEffect();
                        assertEquals(0, blur.getWidth());
                        assertEquals(0, blur.getHeight());
                        darken = (ColorAdjust) blur.getInput();
                    } else {
                        GaussianBlur blur = (GaussianBlur) node.getEffect();
                        assertEquals(0, blur.getRadius());
                        darken = (ColorAdjust) blur.getInput();
                    }
                    assertEquals(CssTheme.isDarkTheme() ? 0.026 : -0.2, darken.getBrightness(), 0.0001);
                }
            }
        }
    }

    @Nested
    class OwnerInputFiltering {
        @Test
        void mouseExitClearsHoverWhilePopupIsOpen() {
            for (var exitType : List.of(MouseEvent.MOUSE_EXITED, MouseEvent.MOUSE_EXITED_TARGET)) {
                Pane target = new Pane();
                Pane content = new Pane(target);
                target.fireEvent(mouseEvent(MouseEvent.MOUSE_ENTERED_TARGET));
                assertTrue(target.isHover());
                installInputFilter(content);
                target.fireEvent(mouseEvent(exitType));
                assertFalse(target.isHover());
            }
        }

        @Test
        void ownerActionsRemainBlockedWhilePopupIsOpen() {
            Pane target = new Pane();
            Pane content = new Pane(target);
            List<InputEvent> delivered = new ArrayList<>();
            target.addEventHandler(InputEvent.ANY, delivered::add);
            A popup = installInputFilter(content);
            for (var type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED,
                    MouseEvent.MOUSE_CLICKED, MouseEvent.MOUSE_MOVED, MouseEvent.MOUSE_ENTERED_TARGET,
                    KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED, KeyEvent.KEY_TYPED,
                    ScrollEvent.SCROLL, TouchEvent.TOUCH_PRESSED, DragEvent.DRAG_DROPPED)) {
                target.fireEvent(new InputEvent(type));
            }
            assertTrue(delivered.isEmpty());
            verify(popup.stage).requestFocus();
        }

        private A installInputFilter(Pane content) {
            A popup = new A();
            popup.owner = mock(Pane.class);
            popup.stage = mock(Stage.class);
            Scene scene = mock(Scene.class);
            when(popup.owner.getScene()).thenReturn(scene);
            // route the scene's filter through a parent to exercise real node hover updates
            doAnswer(invocation -> {
                content.addEventFilter(InputEvent.ANY, invocation.getArgument(1));
                return null;
            }).when(scene).addEventFilter(eq(InputEvent.ANY), any());
            popup.setModality();
            return popup;
        }

        private MouseEvent mouseEvent(EventType<MouseEvent> type) {
            return new MouseEvent(type, 0, 0, 0, 0, MouseButton.NONE, 0,
                    false, false, false, false, false, false, false, false, false, false, null);
        }
    }

    @Nested
    class ManagedPopupQueue {
        private final List<Runnable> timeouts = new ArrayList<>();
        private MockedStatic<UserThread> scheduler;

        @BeforeEach
        void setUp() throws ReflectiveOperationException {
            resetQueue();
            scheduler = mockStatic(UserThread.class, CALLS_REAL_METHODS);
            scheduler.when(() -> UserThread.runAfter(any(Runnable.class), eq(100L), eq(TimeUnit.MILLISECONDS)))
                    .thenAnswer(invocation -> {
                        timeouts.add(invocation.getArgument(0));
                        return mock(Timer.class);
                    });
        }

        @AfterEach
        void tearDown() throws ReflectiveOperationException {
            resetQueue();
            scheduler.close();
        }

        @Test
        void ordinaryPopupsStayFifoAndDeferNotificationsThroughHandoff() {
            ManagedPopup first = new ManagedPopup("first");
            ManagedPopup second = new ManagedPopup("second");
            ManagedPopup third = new ManagedPopup("third");
            first.show();
            second.show();
            third.show();
            assertTrue(PopupManager.hasPendingPopupsProperty().get());
            assertEquals(0, second.displays);
            assertEquals(0, third.displays);
            first.hide();
            assertTrue(PopupManager.hasPendingPopupsProperty().get());
            assertEquals(0, second.displays);
            timeouts.remove(0).run();
            assertEquals(1, second.displays);
            assertEquals(0, third.displays);
            second.hide();
            timeouts.remove(0).run();
            assertEquals(1, third.displays);
            third.hide();
            assertTrue(PopupManager.hasPendingPopupsProperty().get());
            timeouts.remove(0).run();
            assertFalse(PopupManager.hasPendingPopupsProperty().get());
        }

        @Test
        void nestedPromptsTrackAllRemainingParentsAndWaitForHideCompletion() {
            ManagedPopup base = new ManagedPopup("base");
            ManagedPopup middle = new ManagedPopup("middle");
            ManagedPopup top = new ManagedPopup("top");
            ManagedPopup next = new ManagedPopup("next");
            base.show();
            next.show();
            middle.nested().show();
            top.nested().show();
            assertEquals(List.of(base), middle.parents);
            assertEquals(List.of(base, middle), top.parents);
            middle.hide();
            ManagedPopup prompt = new ManagedPopup("prompt");
            prompt.nested().show();
            assertEquals(List.of(base, top), prompt.parents);
            base.hide();
            top.hide();
            assertTrue(timeouts.isEmpty());
            assertTrue(PopupManager.hasPendingPopupsProperty().get());
            prompt.deferHide = true;
            prompt.hide();
            assertTrue(timeouts.isEmpty());
            assertEquals(0, next.displays);
            prompt.finishHide.run();
            assertEquals(0, next.displays);
            timeouts.remove(0).run();
            assertEquals(1, next.displays);
        }

        @Test
        void nestedWithoutAParentUsesTheNormalQueueAndCanOutliveAClosingParent() {
            ManagedPopup parent = new ManagedPopup("parent");
            parent.nested().show();
            assertTrue(parent.parents.isEmpty());
            parent.deferHide = true;
            parent.hide();
            ManagedPopup child = new ManagedPopup("child");
            child.nested().show();
            assertEquals(List.of(parent), child.parents);
            parent.finishHide.run();
            assertTrue(child.isDisplayed());
            assertTrue(timeouts.isEmpty());
            child.hide();
            timeouts.remove(0).run();
            assertFalse(PopupManager.hasPendingPopupsProperty().get());
        }

        @Test
        void cancellingAQueuedPopupDuringHandoffDoesNotDisplayIt() {
            ManagedPopup first = new ManagedPopup("first");
            ManagedPopup cancelled = new ManagedPopup("cancelled");
            ManagedPopup next = new ManagedPopup("next");
            first.show();
            cancelled.show();
            next.show();
            first.hide();
            cancelled.hide();
            PopupManager.onHidden(first);
            assertEquals(1, timeouts.size());
            assertEquals(0, next.displays);
            timeouts.remove(0).run();
            assertEquals(0, cancelled.displays);
            assertEquals(1, next.displays);
        }

        @Test
        void duplicatesAreSuppressedAcrossActiveAndQueuedPopups() {
            ManagedPopup base = new ManagedPopup("base");
            ManagedPopup child = new ManagedPopup("child");
            ManagedPopup queued = new ManagedPopup("queued");
            base.show();
            child.nested().show();
            queued.show();
            for (String message : List.of("base", "child", "queued")) {
                ManagedPopup duplicate = new ManagedPopup(message);
                duplicate.show();
                duplicate.nested().show();
                assertEquals(0, duplicate.displays);
                duplicate.hide();
            }
            child.hide();
            base.hide();
            timeouts.remove(0).run();
            assertEquals(1, queued.displays);
            queued.hide();
            timeouts.remove(0).run();
            assertFalse(PopupManager.hasPendingPopupsProperty().get());
        }

        @Test
        void nestingDoesNotUseTheBoundedQueueCapacity() {
            ManagedPopup base = new ManagedPopup("base");
            base.show();
            List<ManagedPopup> queued = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                ManagedPopup popup = new ManagedPopup("queued " + i);
                queued.add(popup);
                popup.show();
            }
            ManagedPopup child = new ManagedPopup("child");
            child.nested().show();
            assertEquals(1, child.displays);
            child.hide();
            base.hide();
            for (int i = 0; i < 5; i++) {
                timeouts.remove(0).run();
                assertEquals(1, queued.get(i).displays);
                queued.get(i).hide();
            }
            timeouts.remove(0).run();
            assertEquals(0, queued.get(5).displays);
            assertFalse(PopupManager.hasPendingPopupsProperty().get());
        }

        private void resetQueue() throws ReflectiveOperationException {
            for (String name : List.of("popups", "displayedPopups")) {
                var field = PopupManager.class.getDeclaredField(name);
                field.setAccessible(true);
                ((Collection<?>) field.get(null)).clear();
            }
            var pending = PopupManager.class.getDeclaredField("hasPendingPopups");
            pending.setAccessible(true);
            ((ReadOnlyBooleanWrapper) pending.get(null)).set(false);
        }
    }

    private static class ManagedPopup extends haveno.desktop.main.overlays.popups.Popup {
        private int displays;
        private List<Overlay<?>> parents = List.of();
        private boolean deferHide;
        private Runnable finishHide;

        private ManagedPopup(String message) {
            this.message = message;
        }

        @Override
        protected void createContent(boolean showAgainChecked) {
            gridPane = mock(GridPane.class);
        }

        @Override
        public void display() {
            displayAbove(List.of());
        }

        @Override
        public void displayAbove(List<Overlay<?>> parents) {
            this.parents = parents;
            displays++;
            startDisplay();
        }

        @Override
        protected void animateHide(Runnable onFinishedHandler) {
            if (deferHide) finishHide = onFinishedHandler;
            else onFinishedHandler.run();
        }
    }

    @Nested
    class NestedInputFiltering {
        @Test
        void closingTheMiddlePopupKeepsLowerInputBlockedUntilTheTopCloses() throws ReflectiveOperationException {
            Pane content = new Pane();
            Pane baseContent = new Pane();
            Pane middleContent = new Pane();
            Scene ownerScene = routedScene(content);
            Scene baseScene = routedScene(baseContent);
            Scene middleScene = routedScene(middleContent);
            List<InputEvent> delivered = new ArrayList<>();
            content.addEventHandler(InputEvent.ANY, delivered::add);
            baseContent.addEventHandler(InputEvent.ANY, delivered::add);
            A base = installFilter(ownerScene, List.of());
            A middle = installFilter(ownerScene, List.of(baseScene));
            A top = installFilter(ownerScene, List.of(baseScene, middleScene));
            middle.hide();
            content.fireEvent(new InputEvent(KeyEvent.KEY_PRESSED));
            baseContent.fireEvent(new InputEvent(MouseEvent.MOUSE_PRESSED));
            assertTrue(delivered.isEmpty());
            verify(top.stage).requestFocus();
            top.hide();
            baseContent.fireEvent(new InputEvent(KeyEvent.KEY_PRESSED));
            content.fireEvent(new InputEvent(KeyEvent.KEY_PRESSED));
            assertEquals(1, delivered.size());
            base.hide();
            content.fireEvent(new InputEvent(KeyEvent.KEY_PRESSED));
            assertEquals(2, delivered.size());
        }

        @Test
        void deferredDisplayResolvesParentsAndReuseDoesNotKeepTheirFilters() {
            List<Runnable> displays = new ArrayList<>();
            List<Runnable> showingChecks = new ArrayList<>();
            Pane parentContent = new Pane();
            Scene parentScene = routedScene(parentContent);
            List<InputEvent> delivered = new ArrayList<>();
            parentContent.addEventHandler(InputEvent.ANY, delivered::add);
            A parent = new A();
            A popup = new A();
            popup.gridPane = mock(GridPane.class);
            when(popup.gridPane.getStyleClass()).thenReturn(FXCollections.observableArrayList());
            when(popup.gridPane.opacityProperty()).thenReturn(new SimpleDoubleProperty(1));
            popup.owner = mock(Pane.class);
            Scene ownerScene = routedScene(new Pane());
            when(popup.owner.getScene()).thenReturn(ownerScene);
            try (MockedStatic<UserThread> scheduler = mockStatic(UserThread.class, CALLS_REAL_METHODS);
                 MockedConstruction<Stage> stages = mockConstruction(Stage.class, (stage, context) -> {
                when(stage.opacityProperty()).thenReturn(new SimpleDoubleProperty(1));
                doAnswer(invocation -> {
                    when(stage.getScene()).thenReturn(invocation.getArgument(0));
                    return null;
                }).when(stage).setScene(any(Scene.class));
                doAnswer(invocation -> {
                    showingChecks.remove(0).run();
                    return null;
                }).when(stage).show();
            }); MockedConstruction<Scene> scenes = mockConstruction(Scene.class, (scene, context) ->
                    when(scene.getStylesheets()).thenReturn(FXCollections.observableArrayList()))) {
                scheduler.when(() -> UserThread.execute(any(Runnable.class))).thenAnswer(invocation -> {
                    displays.add(invocation.getArgument(0));
                    return null;
                });
                popup.displayAbove(List.of(parent));
                parent.stage = mock(Stage.class);
                when(parent.stage.getScene()).thenReturn(parentScene);
                showingChecks.add(() -> {
                    popup.displayAbove(List.of());
                    parentContent.fireEvent(new InputEvent(KeyEvent.KEY_PRESSED));
                    assertTrue(delivered.isEmpty());
                });
                displays.remove(0).run();
                // the mocked stage does not show, exercising the normal failed-show teardown
                parentContent.fireEvent(new InputEvent(KeyEvent.KEY_PRESSED));
                assertEquals(1, delivered.size());
                showingChecks.add(() -> {
                    parentContent.fireEvent(new InputEvent(KeyEvent.KEY_PRESSED));
                    assertEquals(2, delivered.size());
                });
                popup.display();
                displays.remove(0).run();
                popup.displayAbove(List.of(parent));
                popup.hide();
                displays.remove(0).run();
                assertEquals(2, stages.constructed().size());
                assertEquals(2, scenes.constructed().size());
            }
        }

        @SuppressWarnings("unchecked")
        private A installFilter(Scene ownerScene, List<Scene> parents) throws ReflectiveOperationException {
            A popup = new A();
            popup.gridPane = mock(GridPane.class);
            popup.owner = mock(Pane.class);
            popup.stage = mock(Stage.class);
            when(popup.owner.getScene()).thenReturn(ownerScene);
            var field = Overlay.class.getDeclaredField("parentScenes");
            field.setAccessible(true);
            ((List<Scene>) field.get(popup)).addAll(parents);
            popup.setModality();
            return popup;
        }

        private Scene routedScene(Pane content) {
            Scene scene = mock(Scene.class);
            when(scene.getStylesheets()).thenReturn(FXCollections.observableArrayList());
            when(scene.getWindow()).thenReturn(mock(Stage.class));
            doAnswer(invocation -> {
                content.addEventFilter(InputEvent.ANY, invocation.getArgument(1));
                return null;
            }).when(scene).addEventFilter(eq(InputEvent.ANY), any());
            doAnswer(invocation -> {
                content.removeEventFilter(InputEvent.ANY, invocation.getArgument(1));
                return null;
            }).when(scene).removeEventFilter(eq(InputEvent.ANY), any());
            return scene;
        }
    }

    @Test
    void backgroundBlurLastsUntilBothOverlaysCloseInEitherOrder() {
        try (MockedStatic<MainView> mainView = mockStatic(MainView.class)) {
            for (boolean parentFirst : List.of(false, true)) {
                A parent = new A();
                A child = new A();
                for (A popup : List.of(parent, child)) {
                    popup.type = Overlay.Type.BackgroundInfo;
                    popup.gridPane = mock(GridPane.class);
                    popup.stage = mock(Stage.class);
                    when(popup.stage.isShowing()).thenReturn(true);
                    popup.addEffectToBackground();
                }
                mainView.verify(MainView::blurUltraLight, times(1));
                (parentFirst ? parent : child).hide();
                mainView.verify(MainView::removeEffect, never());
                (parentFirst ? child : parent).hide();
                parent.hide();
                child.hide();
                mainView.verify(MainView::removeEffect, times(1));
                mainView.clearInvocations();
            }
        }
    }

    @Nested
    class OpenTradeFiltering {
        private final Trade trade = mock(Trade.class, RETURNS_DEEP_STUBS);
        private final ObjectProperty<Trade.State> state = new SimpleObjectProperty<>(Trade.State.DEPOSIT_TXS_CONFIRMED_IN_BLOCKCHAIN);
        private final ObjectProperty<Trade.PayoutState> payout = new SimpleObjectProperty<>(Trade.PayoutState.PAYOUT_UNPUBLISHED);
        private final ObjectProperty<Trade.DisputeState> dispute = new SimpleObjectProperty<>(Trade.DisputeState.NO_DISPUTE);
        private final TradePeer peer = new TradePeer();
        private ObservableMap<String, Boolean> showPaymentDetailsEarly;
        private ObservableList<PendingTradesListItem> source;
        private PendingTradesListItem item;
        private Locale locale;

        @BeforeEach
        @SuppressWarnings("unchecked")
        void setUp() throws ReflectiveOperationException {
            locale = GlobalSettings.getLocale();
            GlobalSettings.setLocale(Locale.US);
            Res.setup();
            when(trade.getId()).thenReturn("trade-123");
            when(trade.isBuyer()).thenReturn(true);
            when(trade.hasValidDepositAmounts()).thenReturn(true);
            when(trade.getDepositTxsUpdateCounter()).thenReturn(new SimpleIntegerProperty());
            when(trade.stateProperty()).thenReturn(state);
            when(trade.getState()).thenAnswer(invocation -> state.get());
            when(trade.payoutStateProperty()).thenReturn(payout);
            when(trade.isPayoutPublished()).thenAnswer(invocation -> payout.get() != Trade.PayoutState.PAYOUT_UNPUBLISHED);
            when(trade.disputeStateProperty()).thenReturn(dispute);
            when(trade.getDisputeState()).thenAnswer(invocation -> dispute.get());
            when(trade.isDepositsPublished()).thenReturn(true);
            when(trade.getAmount()).thenReturn(BigInteger.valueOf(1_000_000_000_000L));
            when(trade.getPrice()).thenReturn(Price.valueOf("USD", 1_000_000));
            when(trade.getOffer().getCounterCurrencyCode()).thenReturn("USD");
            when(trade.getOffer().getPaymentMethodNameWithCountryCode()).thenReturn("SEPA");
            when(trade.getOffer().getCombinedExtraInfo()).thenReturn("account note");
            when(trade.getBuyer().getPaymentAccountPayload()).thenReturn(null);
            when(trade.getSeller().getPaymentAccountPayload()).thenReturn(null);
            when(trade.getTradePeer()).thenReturn(peer);
            PendingTradesDataModel dataModel = new PendingTradesDataModel(null, null, null, null, null,
                    null, null, null, null, null, null, null, null, null, null);
            var earlyPayment = PendingTradesDataModel.class.getDeclaredField("showPaymentDetailsEarly");
            earlyPayment.setAccessible(true);
            showPaymentDetailsEarly = (ObservableMap<String, Boolean>) earlyPayment.get(dataModel);
            var list = PendingTradesDataModel.class.getDeclaredField("list");
            list.setAccessible(true);
            source = (ObservableList<PendingTradesListItem>) list.get(dataModel);
            item = new PendingTradesListItem(trade, null, showPaymentDetailsEarly);
            source.add(item);
        }

        @AfterEach
        void tearDown() {
            GlobalSettings.setLocale(locale);
        }

        @Test
        void matchesRolesDirectionsAndExistingFields() {
            for (boolean maker : List.of(false, true)) {
                when(trade.isMaker()).thenReturn(maker);
                for (boolean buyer : List.of(false, true)) {
                    when(trade.isBuyer()).thenReturn(buyer);
                    when(trade.isSeller()).thenReturn(!buyer);
                    assertEquals(maker, item.match("MaKeR"));
                    assertEquals(!maker, item.match("TaKeR"));
                    assertEquals(buyer, item.match("buy"));
                    assertEquals(!buyer, item.match("sell"));
                }
            }
            assertTrue(item.match(""));
            assertTrue(item.match("trade-123"));
            assertTrue(item.match("sepa"));
            assertTrue(item.match("account note"));
            assertTrue(item.match("usd"));
            assertFalse(item.match("not a matching field"));
            when(trade.isArbitrator()).thenReturn(true);
            assertTrue(item.match("arbitrator"));
            assertFalse(item.match("maker"));
            assertFalse(item.match("taker"));
            assertFalse(item.match("buy"));
            assertFalse(item.match("sell"));
        }

        @Test
        void matchesDirectionWordsInStatusTextToo() {
            when(trade.isBuyer()).thenReturn(false);
            when(trade.isSeller()).thenReturn(true);
            when(trade.isDepositsUnlocked()).thenReturn(true);
            state.set(Trade.State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN);
            assertTrue(item.match("sell"));
            assertTrue(item.match("buy"));
            assertTrue(item.match("waiting for buyer"));
        }

        @Test
        void matchesLocalizedLabels() {
            GlobalSettings.setLocale(Locale.GERMAN);
            when(trade.isMaker()).thenReturn(true);
            assertTrue(item.match(Res.get("shared.maker")));
            assertTrue(item.match(Res.get("shared.buy")));
            assertTrue(item.match(Res.get("portfolio.pending.tradeView.confirming")));
            assertFalse(item.match("maker"));
        }

        @Test
        void refiltersOnRepeatedStateDisputePayoutAndEarlyPaymentChanges() {
            FilteredList<PendingTradesListItem> filtered = new FilteredList<>(source, row -> row.match("retry"));
            assertTrue(filtered.isEmpty());
            state.set(Trade.State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG);
            assertEquals(List.of(item), filtered);
            state.set(Trade.State.BUYER_SENT_PAYMENT_SENT_MSG);
            assertTrue(filtered.isEmpty());
            state.set(Trade.State.BUYER_SEND_FAILED_PAYMENT_SENT_MSG);
            assertEquals(List.of(item), filtered);
            filtered.setPredicate(row -> row.match("dispute"));
            assertTrue(filtered.isEmpty());
            dispute.set(Trade.DisputeState.DISPUTE_OPENED);
            assertEquals(List.of(item), filtered);
            dispute.set(Trade.DisputeState.NO_DISPUTE);
            assertTrue(filtered.isEmpty());
            filtered.setPredicate(row -> row.match("completed"));
            payout.set(Trade.PayoutState.PAYOUT_PUBLISHED);
            assertEquals(List.of(item), filtered);
            payout.set(Trade.PayoutState.PAYOUT_UNPUBLISHED);
            assertTrue(filtered.isEmpty());
            when(trade.isDepositsUnlocked()).thenReturn(true);
            state.set(Trade.State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN);
            filtered.setPredicate(row -> row.match("send payment"));
            assertTrue(filtered.isEmpty());
            showPaymentDetailsEarly.put(trade.getId(), true);
            assertEquals(List.of(item), filtered);
            showPaymentDetailsEarly.put(trade.getId(), false);
            assertTrue(filtered.isEmpty());
            source.clear();
            showPaymentDetailsEarly.put(trade.getId(), true);
            assertTrue(filtered.isEmpty());
        }

        @Test
        void waitsForVerifiedDepositsBeforePromptingPayment() {
            when(trade.hasValidDepositAmounts()).thenReturn(false);
            when(trade.isDepositsUnlocked()).thenReturn(true);
            when(trade.isDepositsFinalized()).thenReturn(true);
            state.set(Trade.State.DEPOSIT_TXS_FINALIZED_IN_BLOCKCHAIN);
            assertFalse(item.match("send payment"));
            when(trade.hasValidDepositAmounts()).thenReturn(true);
            trade.getDepositTxsUpdateCounter().set(1);
            assertTrue(item.match("send payment"));
        }

        @Test
        void refiltersOnCancelRequests() {
            FilteredList<PendingTradesListItem> filtered = new FilteredList<>(source, row -> row.match("cancel requested"));
            when(trade.isDepositsUnlocked()).thenReturn(true);
            when(trade.isCancelActionable()).thenAnswer(invocation -> peer.getCancelState() == TradePeer.CancelState.REQUESTED);
            assertTrue(filtered.isEmpty());
            peer.setCancelState(TradePeer.CancelState.REQUESTED);
            assertEquals(List.of(item), filtered);
            peer.setCancelState(TradePeer.CancelState.DECLINED);
            assertTrue(filtered.isEmpty());
            when(trade.isCancelAgreed()).thenReturn(true);
            filtered.setPredicate(row -> row.match("confirm cancel"));
            peer.setCancelState(TradePeer.CancelState.REQUESTED);
            assertEquals(List.of(item), filtered);
        }
    }

    @Nested
    class NotificationQueue {
        private final List<Runnable> timeouts = new ArrayList<>();
        private final List<Long> delays = new ArrayList<>();
        private MockedStatic<UserThread> scheduler;

        @BeforeEach
        void setUp() throws ReflectiveOperationException {
            resetQueue();
            scheduler = mockStatic(UserThread.class);
            scheduler.when(() -> UserThread.isUserThread(any())).thenReturn(true);
            scheduler.when(() -> UserThread.runAfter(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS))).thenAnswer(invocation -> {
                timeouts.add(invocation.getArgument(0));
                delays.add(invocation.getArgument(1));
                return mock(Timer.class);
            });
        }

        @AfterEach
        void tearDown() throws ReflectiveOperationException {
            for (Notification notification : new ArrayList<>(queue())) notification.hide();
            resetQueue();
            scheduler.close();
        }

        @Test
        void newestNotificationPreemptsAndThenRestoresOlderNotices() throws ReflectiveOperationException {
            TestNotification dispute = new TestNotification();
            TestNotification chat = new TestNotification();
            TestNotification last = new TestNotification();
            dispute.show();
            chat.autoClose().show();
            last.show();
            assertEquals(List.of(last, chat, dispute), queue());
            assertFalse(dispute.isDisplayed());
            assertFalse(chat.isDisplayed());
            assertTrue(last.isDisplayed());
            assertFalse(dispute.getIsHiddenProperty().get());
            assertFalse(chat.getIsHiddenProperty().get());
            timeouts.get(0).run();
            assertFalse(chat.getIsHiddenProperty().get());
            last.hide();
            assertTrue(chat.isDisplayed());
            assertFalse(dispute.isDisplayed());
            assertEquals(List.of(6000L, 6000L), delays);
            timeouts.get(1).run();
            assertEquals(List.of(dispute), queue());
            assertTrue(dispute.isDisplayed());
        }

        @Test
        void newMessagePromotesSuspendedChatAndInvalidatesItsOldTimeout() throws ReflectiveOperationException {
            TestNotification chat = new TestNotification();
            TestNotification dispute = new TestNotification();
            chat.autoClose().show();
            dispute.show();
            chat.message("Two unread messages");
            assertEquals(List.of(chat, dispute), queue());
            assertTrue(chat.isDisplayed());
            assertFalse(dispute.isDisplayed());
            assertEquals(2, chat.displays);
            assertEquals(List.of(6000L, 6000L), delays);
            timeouts.get(0).run();
            assertFalse(chat.getIsHiddenProperty().get());
            timeouts.get(1).run();
            assertTrue(dispute.isDisplayed());
        }

        @Test
        void newNotificationPausesCurrentTimeoutUntilItIsRestored() throws ReflectiveOperationException {
            TestNotification wallet = new TestNotification();
            TestNotification chat = new TestNotification();
            wallet.autoClose().show();
            chat.autoClose().show();
            assertEquals(List.of(6000L, 6000L), delays);
            timeouts.get(0).run();
            assertEquals(List.of(chat, wallet), queue());
            timeouts.get(1).run();
            assertEquals(List.of(wallet), queue());
            assertEquals(List.of(6000L, 6000L, 6000L), delays);
            timeouts.get(2).run();
            assertTrue(queue().isEmpty());
        }

        @Test
        void updatingVisibleChatInvalidatesAnAlreadyQueuedTimeout() {
            TestNotification chat = new TestNotification();
            chat.autoClose().show();
            chat.message("Two unread messages");
            assertEquals(List.of(6000L, 6000L), delays);
            timeouts.get(0).run();
            assertFalse(chat.getIsHiddenProperty().get());
            timeouts.get(1).run();
            assertTrue(chat.getIsHiddenProperty().get());
        }

        @Test
        void autoCloseWaitsWhileOwnerWindowIsUnfocused() {
            List<Runnable> displays = new ArrayList<>();
            scheduler.when(() -> UserThread.execute(any(Runnable.class))).thenAnswer(invocation -> {
                displays.add(invocation.getArgument(0));
                return null;
            });
            TestNotification chat = new TestNotification();
            chat.deferDisplay = true;
            chat.ownerFocused.set(false);
            try (MockedConstruction<StackPane> panes = mockConstruction(StackPane.class, (pane, context) -> {
                when(pane.getProperties()).thenReturn(FXCollections.observableHashMap());
                when(pane.getChildren()).thenReturn(FXCollections.observableArrayList());
            })) {
                chat.autoClose().show();
                displays.remove(0).run();
                assertTrue(timeouts.isEmpty());
                chat.ownerFocused.set(true);
                assertEquals(List.of(6000L), delays);
                chat.ownerFocused.set(false);
                timeouts.get(0).run();
                assertFalse(chat.getIsHiddenProperty().get());
                chat.ownerFocused.set(true);
                timeouts.get(1).run();
                assertTrue(chat.getIsHiddenProperty().get());
            }
        }

        @Test
        void builderMessageDoesNotDisplayOrStartATimer() throws ReflectiveOperationException {
            TestNotification chat = new TestNotification();
            chat.autoClose().message("Unread message");
            assertTrue(queue().isEmpty());
            assertTrue(timeouts.isEmpty());
            assertEquals(0, chat.displays);
        }

        @Test
        void closedNotificationCanBeShownAgainWithAFreshTimeout() throws ReflectiveOperationException {
            TestNotification chat = new TestNotification();
            chat.autoClose().show();
            chat.hide();
            assertTrue(chat.getIsHiddenProperty().get());
            chat.show();
            assertEquals(List.of(chat), queue());
            assertFalse(chat.getIsHiddenProperty().get());
            assertEquals(2, chat.displays);
            assertEquals(List.of(6000L, 6000L), delays);
            timeouts.get(0).run();
            assertFalse(chat.getIsHiddenProperty().get());
            timeouts.get(1).run();
            assertTrue(queue().isEmpty());
        }

        @Test
        void managerDoesNotInsertAnAlreadyClosedOrQueuedNotification() throws ReflectiveOperationException {
            TestNotification closed = new TestNotification();
            closed.show();
            closed.hide();
            TestNotification chat = new TestNotification();
            chat.autoClose().show();
            NotificationManager.show(closed);
            NotificationManager.show(chat);
            assertEquals(List.of(chat), queue());
            assertEquals(List.of(6000L), delays);
        }

        @Test
        void startsTimeoutOnlyWhenChatIsReadyToBeSeen() {
            TestNotification chat = new TestNotification();
            chat.deferDisplay = true;
            chat.autoClose().show();
            chat.message("New message before layout finishes");
            assertTrue(timeouts.isEmpty());
            chat.finishDisplay();
            assertEquals(List.of(6000L), delays);
        }

        @Test
        void dismissingSuspendedNoticeDoesNotDisturbCurrentTimer() throws ReflectiveOperationException {
            TestNotification obsoleteWallet = new TestNotification();
            TestNotification chat = new TestNotification();
            obsoleteWallet.autoClose().show();
            chat.autoClose().show();
            obsoleteWallet.hide();
            assertEquals(List.of(chat), queue());
            assertEquals(List.of(6000L, 6000L), delays);
            assertTrue(obsoleteWallet.getIsHiddenProperty().get());
            assertEquals(1, chat.displays);
            timeouts.get(1).run();
            assertTrue(queue().isEmpty());
        }

        @Test
        void skipsSuspendedNotificationsThatAreNoLongerRelevant() throws ReflectiveOperationException {
            TestNotification first = new TestNotification();
            first.show();
            SimpleBooleanProperty unread = new SimpleBooleanProperty(true);
            TestNotification stale = new TestNotification();
            stale.onlyShowIf(unread::get).autoClose().show();
            TestNotification last = new TestNotification();
            last.show();
            unread.set(false);
            last.hide();
            assertTrue(stale.getIsHiddenProperty().get());
            assertEquals(List.of(first), queue());
            assertEquals(1, stale.displays);
            assertTrue(first.isDisplayed());
            assertEquals(List.of(6000L), delays);
        }

        @Test
        void invalidFirstNoticeDoesNotBlockTheQueue() throws ReflectiveOperationException {
            TestNotification invalid = new TestNotification();
            invalid.onlyShowIf(() -> false).show();
            TestNotification valid = new TestNotification();
            valid.show();
            assertEquals(List.of(valid), queue());
            assertTrue(invalid.getIsHiddenProperty().get());
            assertEquals(0, invalid.displays);
            assertTrue(valid.isDisplayed());
        }

        @Test
        void waitsForCurrentHideAnimationBeforeDisplayingNextNotification() throws ReflectiveOperationException {
            TestNotification closing = new TestNotification();
            closing.deferHide = true;
            closing.show();
            closing.hide();
            TestNotification next = new TestNotification();
            next.autoClose().show();
            closing.message("Update during close");
            assertEquals(List.of(next, closing), queue());
            assertEquals(0, next.displays);
            closing.finishHide.run();
            assertEquals(List.of(next), queue());
            assertEquals(1, next.displays);
            assertEquals(List.of(6000L), delays);
        }

        @Test
        void burstWaitsForSuspensionThenShowsOnlyTheNewestNotification() throws ReflectiveOperationException {
            TestNotification dispute = new TestNotification();
            dispute.deferHide = true;
            dispute.show();
            TestNotification chat = new TestNotification();
            chat.autoClose().show();
            TestNotification latest = new TestNotification();
            latest.autoClose().show();
            assertTrue(dispute.isDisplayed());
            assertEquals(0, chat.displays);
            assertEquals(0, latest.displays);
            assertTrue(timeouts.isEmpty());
            dispute.finishHide.run();
            assertFalse(dispute.isDisplayed());
            assertFalse(dispute.getIsHiddenProperty().get());
            assertFalse(chat.isDisplayed());
            assertTrue(latest.isDisplayed());
            assertEquals(List.of(latest, chat, dispute), queue());
            assertEquals(List.of(6000L), delays);
        }

        @Test
        void closingDuringSuspensionDiscardsNoticeAfterAnimation() throws ReflectiveOperationException {
            TestNotification wallet = new TestNotification();
            wallet.deferHide = true;
            wallet.autoClose().show();
            TestNotification chat = new TestNotification();
            chat.autoClose().show();
            wallet.hide();
            assertFalse(wallet.getIsHiddenProperty().get());
            assertFalse(chat.isDisplayed());
            wallet.finishHide.run();
            assertTrue(wallet.getIsHiddenProperty().get());
            assertTrue(chat.isDisplayed());
            assertEquals(List.of(chat), queue());
            timeouts.get(0).run();
            assertFalse(chat.getIsHiddenProperty().get());
        }

        @Test
        void updateDuringSuspensionRestoresTheSameChatAfterHiding() throws ReflectiveOperationException {
            TestNotification chat = new TestNotification();
            chat.deferHide = true;
            chat.autoClose().show();
            TestNotification notice = new TestNotification();
            notice.show();
            chat.message("New message during handoff");
            assertEquals(List.of(chat, notice), queue());
            assertEquals(List.of(6000L), delays);
            chat.finishHide.run();
            assertTrue(chat.isDisplayed());
            assertEquals(2, chat.displays);
            assertEquals(0, notice.displays);
            assertEquals(List.of(6000L, 6000L), delays);
            timeouts.get(0).run();
            assertFalse(chat.getIsHiddenProperty().get());
        }

        @Test
        void cancellationDuringHandoffRestoresOlderNotice() throws ReflectiveOperationException {
            TestNotification dispute = new TestNotification();
            dispute.deferHide = true;
            dispute.show();
            TestNotification obsolete = new TestNotification();
            obsolete.autoClose().show();
            obsolete.hide();
            assertTrue(obsolete.getIsHiddenProperty().get());
            dispute.finishHide.run();
            assertTrue(dispute.isDisplayed());
            assertEquals(2, dispute.displays);
            assertEquals(0, obsolete.displays);
            assertEquals(List.of(dispute), queue());
            assertTrue(timeouts.isEmpty());
        }

        @Test
        void suspendedNotificationIgnoresDisplayQueuedBeforeItsCardWasCreated() {
            List<Runnable> displays = new ArrayList<>();
            scheduler.when(() -> UserThread.execute(any(Runnable.class))).thenAnswer(invocation -> {
                displays.add(invocation.getArgument(0));
                return null;
            });
            TestNotification chat = new TestNotification();
            chat.deferDisplay = true;
            chat.autoClose().show();
            TestNotification notice = new TestNotification();
            notice.show();
            displays.get(0).run();
            assertNull(chat.pane());
            assertFalse(chat.isDisplayed());
            assertTrue(notice.isDisplayed());
            notice.hide();
            displays.get(0).run();
            assertNull(chat.pane());
            assertTrue(timeouts.isEmpty());
            chat.finishDisplay();
            assertEquals(List.of(6000L), delays);
        }

        @Test
        void showingAndReplacingNotificationsNeverCreatesOrFocusesAWindow() {
            TestNotification first = new TestNotification();
            TestNotification next = new TestNotification();
            try (MockedConstruction<Stage> stages = mockConstruction(Stage.class);
                 MockedConstruction<Popup> popups = mockConstruction(Popup.class)) {
                first.show();
                StackPane original = first.pane();
                next.show();
                assertFalse(first.owner.getChildren().contains(original));
                next.hide();
                assertTrue(first.owner.getChildren().contains(first.pane()));
                assertTrue(first.isDisplayed());
                assertTrue(stages.constructed().isEmpty());
                assertTrue(popups.constructed().isEmpty());
                verify(first.ownerWindow, never()).toFront();
                verify(first.ownerWindow, never()).requestFocus();
                verify(next.ownerWindow, never()).requestFocus();
            }
        }

        @Test
        void embeddedNotificationWaitsForDialogsAndCleansUpWhenOwnerHides() {
            List<Runnable> displays = new ArrayList<>();
            scheduler.when(() -> UserThread.execute(any(Runnable.class))).thenAnswer(invocation -> {
                displays.add(invocation.getArgument(0));
                return null;
            });
            TestNotification notification = new TestNotification();
            notification.deferDisplay = true;
            notification.ownerBlocked.set(true);
            try (MockedConstruction<Stage> stages = mockConstruction(Stage.class);
                 MockedConstruction<Popup> popups = mockConstruction(Popup.class);
                 MockedConstruction<StackPane> panes = mockConstruction(StackPane.class, (pane, context) -> {
                     when(pane.getProperties()).thenReturn(FXCollections.observableHashMap());
                     when(pane.hasProperties()).thenReturn(true);
                     when(pane.getChildren()).thenReturn(FXCollections.observableArrayList());
                 })) {
                notification.autoClose().show();
                displays.remove(0).run();
                StackPane pane = notification.pane();
                assertTrue(notification.owner.getChildren().contains(pane));
                assertEquals(Boolean.TRUE, pane.getProperties().get(Notification.class));
                assertEquals(Pos.TOP_RIGHT, StackPane.getAlignment(pane));
                assertNull(notification.stage);
                assertTrue(stages.constructed().isEmpty());
                assertTrue(popups.constructed().isEmpty());
                verify(pane).setVisible(false);
                assertTrue(timeouts.isEmpty());
                notification.ownerBlocked.set(false);
                verify(pane).setVisible(true);
                assertEquals(List.of(6000L), delays);
                notification.ownerBlocked.set(true);
                timeouts.get(0).run();
                assertFalse(notification.getIsHiddenProperty().get());
                notification.ownerBlocked.set(false);
                assertEquals(List.of(6000L, 6000L), delays);
                notification.ownerShowing.set(false);
                assertTrue(notification.getIsHiddenProperty().get());
                assertFalse(notification.owner.getChildren().contains(pane));
                assertNull(notification.pane());
                verify(notification.ownerWindow, never()).toFront();
                verify(notification.ownerWindow, never()).requestFocus();
            }
        }

        @Test
        void ownerClosingBeforeQueuedDisplayDoesNotLeaveAnInvisibleNotice() throws ReflectiveOperationException {
            List<Runnable> displays = new ArrayList<>();
            scheduler.when(() -> UserThread.execute(any(Runnable.class))).thenAnswer(invocation -> {
                displays.add(invocation.getArgument(0));
                return null;
            });
            TestNotification notification = new TestNotification();
            notification.deferDisplay = true;
            notification.show();
            notification.ownerShowing.set(false);
            displays.remove(0).run();
            assertTrue(notification.getIsHiddenProperty().get());
            assertTrue(queue().isEmpty());
            assertNull(notification.pane());
        }

        @Test
        void onlyAnExplicitNotificationActionRaisesTheMainWindow() {
            TestNotification notification = new TestNotification();
            Runnable action = mock(Runnable.class);
            notification.onAction(action).show();
            verify(notification.ownerWindow, never()).requestFocus();
            notification.runAction();
            var order = inOrder(notification.ownerWindow, action);
            order.verify(notification.ownerWindow).toFront();
            order.verify(notification.ownerWindow).requestFocus();
            order.verify(action).run();
        }

        @Test
        void enterInsideNotificationIsConsumedBeforeItReachesMainContent() {
            TestNotification notification = new TestNotification();
            notification.show();
            ArgumentCaptor<EventHandler<KeyEvent>> handler = ArgumentCaptor.forClass(EventHandler.class);
            verify(notification.pane()).setOnKeyPressed(handler.capture());
            KeyEvent enter = new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false);
            handler.getValue().handle(enter);
            assertTrue(enter.isConsumed());
            assertTrue(notification.getIsHiddenProperty().get());
            verify(notification.ownerWindow, never()).requestFocus();
        }

        @Test
        void retainsEveryNotificationThroughABurst() throws ReflectiveOperationException {
            List<TestNotification> shown = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                TestNotification notification = new TestNotification();
                notification.show();
                shown.add(notification);
            }
            Collections.reverse(shown);
            assertEquals(shown, queue());
            for (TestNotification notification : shown) {
                assertFalse(notification.getIsHiddenProperty().get());
                assertTrue(notification.isDisplayed());
                notification.hide();
            }
            assertTrue(queue().isEmpty());
        }

        @Test
        void expiryRemovesOnlyTheNotificationCard() {
            TestNotification notification = new TestNotification();
            Node content = mock(Pane.class);
            notification.owner.getChildren().add(content);
            notification.autoClose().show();
            StackPane pane = notification.pane();
            timeouts.get(0).run();
            assertTrue(notification.getIsHiddenProperty().get());
            assertFalse(notification.owner.getChildren().contains(pane));
            assertEquals(List.of(content), notification.owner.getChildren());
            verify(notification.ownerWindow, never()).toFront();
            verify(notification.ownerWindow, never()).requestFocus();
        }

        @Test
        void notificationAlignmentKeepsTheCardAtTheVisualRightEdge() {
            TestNotification notification = new TestNotification();
            notification.show();
            notification.layoutNotification();
            assertEquals(Pos.TOP_RIGHT, StackPane.getAlignment(notification.pane()));
            when(notification.owner.getEffectiveNodeOrientation()).thenReturn(NodeOrientation.RIGHT_TO_LEFT);
            notification.layoutNotification();
            assertEquals(Pos.TOP_LEFT, StackPane.getAlignment(notification.pane()));
        }

        @Test
        void notificationInsetsFollowTheDisplayedDirectionAfterLanguageChanges() {
            TestNotification notification = new TestNotification();
            notification.show();
            Locale locale = GlobalSettings.getLocale();
            try {
                when(notification.gridPane.getEffectiveNodeOrientation()).thenReturn(NodeOrientation.LEFT_TO_RIGHT);
                GlobalSettings.setLocale(Locale.forLanguageTag("ar"));
                assertEquals(new Insets(10, 10, 44, 44), notification.cardInsets());
                when(notification.gridPane.getEffectiveNodeOrientation()).thenReturn(NodeOrientation.RIGHT_TO_LEFT);
                GlobalSettings.setLocale(Locale.US);
                assertEquals(new Insets(10, 44, 44, 10), notification.cardInsets());
            } finally {
                GlobalSettings.setLocale(locale);
            }
        }

        private void resetQueue() throws ReflectiveOperationException {
            queue().clear();
            var field = NotificationManager.class.getDeclaredField("displayedNotification");
            field.setAccessible(true);
            field.set(null, null);
        }

        @SuppressWarnings("unchecked")
        private List<Notification> queue() throws ReflectiveOperationException {
            var field = NotificationManager.class.getDeclaredField("notifications");
            field.setAccessible(true);
            return (List<Notification>) field.get(null);
        }
    }

    private static class TestNotification extends Notification {
        private final Stage ownerWindow = mock(Stage.class);
        private int displays;
        private boolean deferDisplay;
        private boolean deferHide;
        private Runnable finishHide;
        private final SimpleBooleanProperty ownerShowing = new SimpleBooleanProperty(true);
        private final SimpleBooleanProperty ownerBlocked = new SimpleBooleanProperty();
        private final SimpleBooleanProperty ownerFocused = new SimpleBooleanProperty(true);

        private TestNotification() {
            owner = mock(Pane.class);
            when(owner.getScene()).thenReturn(mock(Scene.class));
            when(owner.getScene().getWindow()).thenReturn(ownerWindow);
            when(owner.getScene().getY()).thenReturn(20.0);
            when(owner.getScene().getWidth()).thenReturn(1000.0);
            when(owner.getScene().getHeight()).thenReturn(600.0);
            when(owner.getScene().widthProperty()).thenReturn(new SimpleDoubleProperty(1000));
            when(owner.getScene().heightProperty()).thenReturn(new SimpleDoubleProperty(600));
            when(owner.getChildren()).thenReturn(FXCollections.observableArrayList());
            when(owner.getEffectiveNodeOrientation()).thenReturn(NodeOrientation.LEFT_TO_RIGHT);
            when(owner.mouseTransparentProperty()).thenReturn(ownerBlocked);
            when(owner.isMouseTransparent()).thenAnswer(invocation -> ownerBlocked.get());
            when(ownerWindow.isShowing()).thenAnswer(invocation -> ownerShowing.get());
            when(ownerWindow.showingProperty()).thenReturn(ownerShowing);
            when(ownerWindow.isFocused()).thenAnswer(invocation -> ownerFocused.get());
            when(ownerWindow.focusedProperty()).thenReturn(ownerFocused);
        }

        private void finishDisplay() {
            createPane();
            finishLayout();
        }

        private void finishLayout() {
            animateDisplay();
        }

        private void createPane() {
            notificationPane = mock(StackPane.class);
            when(notificationPane.getProperties()).thenReturn(FXCollections.observableHashMap());
            when(notificationPane.hasProperties()).thenReturn(true);
            owner.getChildren().add(notificationPane);
            setupKeyHandler(owner.getScene());
        }

        private StackPane pane() {
            return notificationPane;
        }

        private void runAction() {
            actionHandlerOptional.orElseThrow().run();
        }

        @Override
        protected void constrainToScreen(Scene scene) {
        }

        @Override
        protected void refitToContent() {
            layout();
        }

        private void layoutNotification() {
            layout();
        }

        private Insets cardInsets() {
            return getCardInsets();
        }

        @Override
        public void show(boolean showAgainChecked) {
            createContent(showAgainChecked);
            onShow();
        }

        @Override
        protected void createContent(boolean showAgainChecked) {
            gridPane = mock(GridPane.class);
            when(gridPane.needsLayoutProperty()).thenReturn(new SimpleBooleanProperty());
            when(gridPane.getStyleClass()).thenReturn(FXCollections.observableArrayList());
        }

        @Override
        public void display() {
            displays++;
            super.display();
            if (!deferDisplay) finishDisplay();
        }

        @Override
        protected double getDuration(double duration) {
            return 1;
        }

        @Override
        protected void animateHide(Runnable onFinishedHandler) {
            if (deferHide) finishHide = () -> super.animateHide(onFinishedHandler);
            else super.animateHide(onFinishedHandler);
        }
    }

    @Nested
    class ChatDeliveryState {
        private final ObservableList<ChatMessage> messages = FXCollections.observableArrayList();
        private final SupportManager manager = mock(SupportManager.class);
        private final SupportSession session = mock(SupportSession.class);
        private Executor originalExecutor;
        private MockedStatic<Application> application;
        private MockedStatic<GUIUtil> gui;
        private MockedStatic<UserThread> scheduler;
        private MockedConstruction<Tooltip> tooltips;
        private ChatView view;
        private ListCell<ChatMessage> cell;
        private Runnable timeout;

        @BeforeEach
        void setUp() throws ReflectiveOperationException {
            Res.setup();
            // initialize the message version for protobuf round trips
            Version.setBaseCryptoNetworkId(Version.getBaseCurrencyNetwork());
            originalExecutor = UserThread.getExecutor();
            UserThread.setExecutor(Runnable::run);
            // exercise the real cell and its listeners without starting the JavaFX toolkit
            application = mockStatic(Application.class);
            application.when(Application::getUserAgentStylesheet).thenReturn(Application.STYLESHEET_MODENA);
            gui = mockStatic(GUIUtil.class);
            tooltips = mockConstruction(Tooltip.class);
            scheduler = mockStatic(UserThread.class, CALLS_REAL_METHODS);
            scheduler.when(() -> UserThread.runAfter(any(Runnable.class), eq(5L), eq(TimeUnit.MINUTES)))
                    .thenAnswer(invocation -> {
                        timeout = invocation.getArgument(0);
                        return mock(Timer.class);
                    });
            scheduler.when(() -> UserThread.runAfter(any(Runnable.class), eq(60L), eq(TimeUnit.SECONDS)))
                    .thenAnswer(invocation -> {
                        timeout = invocation.getArgument(0);
                        return mock(Timer.class);
                    });
            when(session.isClient()).thenReturn(true);
            when(session.getTradeId()).thenReturn("trade-id");
            when(session.getObservableChatMessageList()).thenReturn(messages);
            when(manager.getSupportType()).thenReturn(SupportType.TRADE);
            when(manager.getMyAddress()).thenReturn(new NodeAddress("sender:9999"));
            when(manager.sendChatMessage(any())).thenAnswer(invocation -> invocation.getArgument(0));
            doAnswer(invocation -> messages.add(invocation.getArgument(0)))
                    .when(manager).addAndPersistChatMessage(any());
            view = new ChatView(manager, "Peer");
            view.initialize();
            display();
        }

        @AfterEach
        void tearDown() {
            messages.forEach(message -> message.setAcknowledged(true));
            if (view != null) view.deactivate();
            if (scheduler != null) scheduler.close();
            if (tooltips != null) tooltips.close();
            if (gui != null) gui.close();
            if (application != null) application.close();
            UserThread.setExecutor(originalExecutor);
        }

        @Test
        void lateMailboxAndAcknowledgementReplaceTimeout() throws ReflectiveOperationException {
            ChatMessage message = send();
            assertStatus(Res.get("support.sendingMessage"), false);
            timeout.run();
            assertStatus(Res.get("support.errorTimeout"), true);
            assertNull(message.ackErrorProperty().get());
            message.setStoredInMailbox(true);
            assertStatus(Res.get("support.savedInMailbox"), false);
            message.setAcknowledged(true);
            assertStatus(Res.get("support.acknowledged"), false);
        }

        @Test
        void lateReceiverRejectionOutranksMailboxStorage() throws ReflectiveOperationException {
            ChatMessage message = send();
            timeout.run();
            message.setAckError(TraderChatManager.TRADE_COMPLETED_ERROR);
            message.setStoredInMailbox(true);
            assertStatus(Res.get("support.errorTradeCompleted"), true);
        }

        @Test
        void lateTransportFailureReplacesTimeout() throws ReflectiveOperationException {
            ChatMessage message = send();
            timeout.run();
            message.setSendMessageError("transport failed");
            assertStatus(Res.get("support.sendMessageError", "transport failed"), true);
        }

        @Test
        void mailboxStorageBeforeTimerPreventsTimeout() throws ReflectiveOperationException {
            ChatMessage message = send();
            message.setStoredInMailbox(true);
            timeout.run();
            assertFalse(message.ackTimedOutProperty().get());
            assertStatus(Res.get("support.savedInMailbox"), false);
        }

        @Test
        void arrivalRestartsTimeoutForAcknowledgement() throws ReflectiveOperationException {
            ChatMessage message = send();
            Runnable transportTimeout = timeout;
            scheduler.verify(() -> UserThread.runAfter(any(Runnable.class), eq(60L), eq(TimeUnit.SECONDS)), never());
            message.setArrived(true);
            transportTimeout.run(); // the callback may already be queued on the user thread
            assertStatus(Res.get("support.transient"), false);
            timeout.run();
            assertStatus(Res.get("support.errorTimeout"), true);
        }

        @Test
        void lateArrivalClearsTimeoutWhileWaitingForAcknowledgement() throws ReflectiveOperationException {
            ChatMessage message = send();
            timeout.run();
            assertStatus(Res.get("support.errorTimeout"), true);
            message.setArrived(true);
            assertStatus(Res.get("support.deliveryUnconfirmed"), false);
            timeout.run();
            assertStatus(Res.get("support.errorTimeout"), true);
        }

        @Test
        void reopeningAnActiveSendKeepsItsStatus() throws ReflectiveOperationException {
            ChatMessage message = send();
            message.setArrived(true);
            display();
            show(message);
            assertStatus(Res.get("support.transient"), false);
            timeout.run();
            assertStatus(Res.get("support.errorTimeout"), true);
        }

        @Test
        void restoredUnresolvedMessagesRemainUnconfirmed() throws ReflectiveOperationException {
            for (boolean arrived : List.of(false, true)) {
                ChatMessage message = send();
                message.setArrived(arrived);
                timeout.run();
                ChatMessage restored = restore(message);
                assertFalse(restored.ackTimedOutProperty().get());
                assertEquals(arrived, restored.arrivedProperty().get());
                show(restored);
                assertStatus(Res.get("support.deliveryUnconfirmed"), false);
                restored.setAcknowledged(true);
                assertStatus(Res.get("support.acknowledged"), false);
            }
        }

        @Test
        void restoredMailboxAndReceiverErrorKeepTheirStatus() throws ReflectiveOperationException {
            ChatMessage message = send();
            timeout.run();
            message.setStoredInMailbox(true);
            show(restore(message));
            assertStatus(Res.get("support.savedInMailbox"), false);
            message.setAckError(TraderChatManager.TRADE_COMPLETED_ERROR);
            show(restore(message));
            assertStatus(Res.get("support.errorTradeCompleted"), true);
        }

        @Test
        void incomingAndSystemMessagesDoNotGainUnconfirmedStatus() throws ReflectiveOperationException {
            ChatMessage outgoing = restore(send());
            show(outgoing);
            assertStatus(Res.get("support.deliveryUnconfirmed"), false);
            ChatMessage incoming = new ChatMessage(SupportType.TRADE, "trade-id", 0, false,
                    "incoming", new NodeAddress("peer:9999"));
            show(incoming);
            assertFalse(statusRow().isVisible());
            outgoing.setSystemMessage(true);
            show(outgoing);
            assertFalse(statusRow().isVisible());
        }

        private ChatMessage send() throws ReflectiveOperationException {
            var method = ChatView.class.getDeclaredMethod("onSendMessage", String.class);
            method.setAccessible(true);
            method.invoke(view, "message");
            ChatMessage message = messages.get(messages.size() - 1);
            show(message);
            return message;
        }

        private void display() throws ReflectiveOperationException {
            if (cell != null) show(null);
            view.display(session, new SimpleDoubleProperty(600));
            var field = ChatView.class.getDeclaredField("messageListView");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            ListView<ChatMessage> list = (ListView<ChatMessage>) field.get(view);
            cell = list.getCellFactory().call(list);
        }

        private void show(ChatMessage message) throws ReflectiveOperationException {
            var method = cell.getClass().getDeclaredMethod("updateItem", ChatMessage.class, boolean.class);
            method.setAccessible(true);
            method.invoke(cell, message, message == null);
        }

        private ChatMessage restore(ChatMessage message) {
            return ChatMessage.fromPayloadProto(message.toProtoNetworkEnvelope().getChatMessage());
        }

        private HBox statusRow() throws ReflectiveOperationException {
            var field = cell.getClass().getDeclaredField("statusHBox");
            field.setAccessible(true);
            return (HBox) field.get(cell);
        }

        private void assertStatus(String text, boolean error) throws ReflectiveOperationException {
            HBox row = statusRow();
            assertTrue(row.isVisible());
            assertEquals(text, ((Label) row.getChildren().get(1)).getText());
            row.getChildren().forEach(node -> assertEquals(error, node.getStyleClass().contains("error-text")));
        }
    }

    @Nested
    class TraderChatAccess {
        private final Trade trade = mock(Trade.class);
        private final TradeManager tradeManager = mock(TradeManager.class);
        private final P2PService p2PService = mock(P2PService.class);
        private final MailboxMessageService mailboxMessageService = mock(MailboxMessageService.class);
        private final PubKeyRingProvider pubKeyRingProvider = mock(PubKeyRingProvider.class);
        private final ChatMessage message = mock(ChatMessage.class);
        private TraderChatManager traderChatManager;

        @BeforeEach
        void setUp() {
            when(message.getTradeId()).thenReturn("trade-id");
            when(tradeManager.getOpenTrade("trade-id")).thenReturn(Optional.of(trade));
            when(p2PService.getMailboxMessageService()).thenReturn(mailboxMessageService);
            traderChatManager = new TraderChatManager(p2PService, null, null, null, tradeManager, pubKeyRingProvider);
        }

        @Test
        void openChatSurvivesPayoutAndClosesWithTradeWhileViewIsInactive() throws ReflectiveOperationException {
            Res.setup();
            when(trade.getId()).thenReturn("trade-id");
            when(trade.getShortId()).thenReturn("trade-id");
            when(trade.getChatMessages()).thenReturn(FXCollections.observableArrayList(message));
            SimpleObjectProperty<Trade.State> state = new SimpleObjectProperty<>(Trade.State.PREPARATION);
            SimpleObjectProperty<Trade.PayoutState> payout = new SimpleObjectProperty<>(Trade.PayoutState.PAYOUT_UNPUBLISHED);
            when(trade.stateProperty()).thenReturn(state);
            when(trade.payoutStateProperty()).thenReturn(payout);
            when(trade.disputeStateProperty()).thenReturn(new SimpleObjectProperty<>());
            when(trade.mediationResultStateProperty()).thenReturn(new SimpleObjectProperty<>());
            when(trade.isPayoutPublished()).thenAnswer(invocation -> payout.get() != Trade.PayoutState.PAYOUT_UNPUBLISHED);
            PendingTradesDataModel dataModel = mock(PendingTradesDataModel.class);
            when(dataModel.getTraderChatManager()).thenReturn(traderChatManager);
            when(dataModel.getTradeManager()).thenReturn(tradeManager);
            ObservableList<Trade> openTrades = FXCollections.observableArrayList(trade);
            when(tradeManager.getObservableList()).thenReturn(openTrades);
            PendingTradesViewModel viewModel = mock(PendingTradesViewModel.class);
            when(viewModel.getChatOpen()).thenReturn(new SimpleBooleanProperty());
            var delegate = WithDataModel.class.getField("dataModel");
            delegate.setAccessible(true);
            delegate.set(viewModel, dataModel);
            PendingTradesView view = new PendingTradesView(viewModel, null, null, mock(NotificationCenter.class),
                    null, null, null, null, false, false);
            StackPane root = mock(StackPane.class);
            when(root.getScene()).thenReturn(mock(Scene.class));
            try (MockedConstruction<ChatView> chats = mockConstruction(ChatView.class, (chat, context) ->
                         when(chat.getProperties()).thenReturn(FXCollections.observableMap(new HashMap<>())));
                 MockedConstruction<AnchorPane> panes = mockConstruction(AnchorPane.class, (pane, context) ->
                         when(pane.widthProperty()).thenReturn(new SimpleDoubleProperty()));
                 MockedConstruction<Scene> scenes = mockConstruction(Scene.class);
                 MockedConstruction<Stage> stages = mockConstruction(Stage.class, (stage, context) -> {
                     when(stage.focusedProperty()).thenReturn(new SimpleBooleanProperty());
                     when(stage.showingProperty()).thenReturn(new SimpleBooleanProperty());
                 });
                 MockedStatic<UserThread> scheduler = mockStatic(UserThread.class);
                 MockedStatic<MainView> main = mockStatic(MainView.class);
                 MockedStatic<GUIUtil> gui = mockStatic(GUIUtil.class)) {
                scheduler.when(() -> UserThread.execute(any(Runnable.class))).thenAnswer(invocation -> {
                    invocation.<Runnable>getArgument(0).run();
                    return null;
                });
                main.when(MainView::getRootContainer).thenReturn(root);
                var openChat = PendingTradesView.class.getDeclaredMethod("openChat", Trade.class);
                openChat.setAccessible(true);
                openChat.invoke(view, trade);
                ChatView chat = chats.constructed().get(0);
                state.set(Trade.State.DEPOSIT_TXS_SEEN_IN_NETWORK);
                payout.set(Trade.PayoutState.PAYOUT_PUBLISHED);
                verify(chat, never()).setInputBoxVisible(false);
                Stage stage = stages.constructed().get(0);
                openTrades.add(mock(Trade.class));
                verify(stage, never()).hide();
                openTrades.remove(trade);
                verify(stage).hide();
                ArgumentCaptor<EventHandler<WindowEvent>> hiding = ArgumentCaptor.forClass(EventHandler.class);
                verify(stage).setOnHiding(hiding.capture());
                hiding.getValue().handle(null);
                verify(chat).deactivate();
                openTrades.clear();
                verify(stage, times(1)).hide();
            }
        }

        @Test
        void arbitratorCannotStoreOrSendTraderChat() {
            when(trade.isArbitrator()).thenReturn(true);
            Contract contract = mock(Contract.class);
            when(trade.getContract()).thenReturn(contract);
            assertThrows(IllegalArgumentException.class, () -> traderChatManager.addAndPersistChatMessage(message));
            assertThrows(IllegalArgumentException.class, () -> traderChatManager.addSystemMsg(trade));
            assertThrows(IllegalArgumentException.class, () -> traderChatManager.sendChatMessage(message));
            assertThrows(IllegalArgumentException.class, () -> traderChatManager.getPeerPubKeyRing(message));
            verify(trade, never()).getChatMessages();
            verify(trade, never()).addAndPersistChatMessage(any());
            verify(tradeManager, never()).requestPersistence();
            verifyNoInteractions(contract);
            verify(mailboxMessageService, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());
        }

        @Test
        void arbitratorDiscardsMisroutedTraderChatAfterVerifyingSender() {
            DecryptedMessageWithPubKey decryptedMessage = mock(DecryptedMessageWithPubKey.class);
            when(tradeManager.getTrade("trade-id")).thenReturn(trade);
            when(trade.isArbitrator()).thenReturn(true);
            when(message.getSupportType()).thenReturn(SupportType.TRADE);
            when(trade.getVerifiedTradePeer(decryptedMessage)).thenReturn(mock(TradePeer.class));
            traderChatManager.onSupportMessage(decryptedMessage, message);
            verify(trade).getVerifiedTradePeer(decryptedMessage);
            verify(mailboxMessageService).removeMailboxMsg(message);
            verify(trade, never()).addAndPersistChatMessage(any());
            verify(tradeManager, never()).requestPersistence();
            verify(mailboxMessageService, never()).sendEncryptedMailboxMessage(any(), any(), any(), any());
        }

        @Test
        void arbitratorRejectsUnverifiedSenderBeforeDiscardingTraderChat() {
            DecryptedMessageWithPubKey decryptedMessage = mock(DecryptedMessageWithPubKey.class);
            when(tradeManager.getTrade("trade-id")).thenReturn(trade);
            when(trade.isArbitrator()).thenReturn(true);
            when(message.getSupportType()).thenReturn(SupportType.TRADE);
            traderChatManager.onSupportMessage(decryptedMessage, message);
            verify(trade).getVerifiedTradePeer(decryptedMessage);
            verify(mailboxMessageService, never()).removeMailboxMsg(any());
            verify(trade, never()).addAndPersistChatMessage(any());
        }

        @Test
        void traderCanStoreChat() {
            ChatMessage rules = mock(ChatMessage.class);
            when(rules.getUid()).thenReturn("rules");
            when(message.getUid()).thenReturn("message");
            when(trade.getChatMessages()).thenReturn(FXCollections.observableArrayList(rules));
            traderChatManager.addAndPersistChatMessage(message);
            verify(trade).addAndPersistChatMessage(message);
            verify(tradeManager).requestPersistence();
        }

        @Test
        void traderCanSendChatToTheirPeer() {
            Contract contract = mock(Contract.class);
            PubKeyRing myPubKeyRing = mock(PubKeyRing.class);
            PubKeyRing peerPubKeyRing = mock(PubKeyRing.class);
            NodeAddress peerAddress = new NodeAddress("peer.onion:9999");
            when(trade.getContract()).thenReturn(contract);
            when(pubKeyRingProvider.get()).thenReturn(myPubKeyRing);
            when(contract.getPeersNodeAddress(myPubKeyRing)).thenReturn(peerAddress);
            when(contract.getPeersPubKeyRing(myPubKeyRing)).thenReturn(peerPubKeyRing);
            when(message.copy()).thenReturn(message);
            traderChatManager.sendChatMessage(message);
            verify(mailboxMessageService).sendEncryptedMailboxMessage(eq(peerAddress), eq(peerPubKeyRing), eq(message), any());
        }

        @Test
        void historyChatIsReadOnlyAndCleansUpOnClose() throws ReflectiveOperationException {
            Res.setup();
            when(trade.getShortId()).thenReturn("trade-id");
            when(trade.isCompleted()).thenReturn(true);
            when(trade.getChatMessages()).thenReturn(FXCollections.observableArrayList(message));
            NotificationCenter center = mock(NotificationCenter.class);
            ClosedTradesView view = new ClosedTradesView(mock(ClosedTradesViewModel.class), null, null, null, null, null, null,
                    traderChatManager, tradeManager, center, false, false);
            VBox root = mock(VBox.class);
            when(root.getScene()).thenReturn(mock(Scene.class));
            var rootField = AbstractView.class.getDeclaredField("root");
            rootField.setAccessible(true);
            rootField.set(view, root);
            SimpleBooleanProperty focused = new SimpleBooleanProperty();
            try (MockedConstruction<ChatView> chats = mockConstruction(ChatView.class, (chat, context) ->
                         when(chat.getProperties()).thenReturn(FXCollections.observableMap(new HashMap<>())));
                 MockedConstruction<AnchorPane> panes = mockConstruction(AnchorPane.class, (pane, context) ->
                         when(pane.widthProperty()).thenReturn(new SimpleDoubleProperty()));
                 MockedConstruction<Scene> scenes = mockConstruction(Scene.class);
                 MockedConstruction<Stage> stages = mockConstruction(Stage.class, (stage, context) ->
                         when(stage.focusedProperty()).thenReturn(focused));
                 MockedStatic<GUIUtil> gui = mockStatic(GUIUtil.class)) {
                var openChat = ClosedTradesView.class.getDeclaredMethod("openChat", Trade.class);
                openChat.setAccessible(true);
                openChat.invoke(view, trade);
                ChatView chat = chats.constructed().get(0);
                ArgumentCaptor<SupportSession> session = ArgumentCaptor.forClass(SupportSession.class);
                verify(chat).display(session.capture(), any());
                assertFalse(session.getValue().chatIsOpen());
                assertEquals(trade.getChatMessages(), session.getValue().getObservableChatMessageList());
                focused.set(true);
                verify(center).onChatFocusChanged(eq(trade.getChatMessages()), eq(true), any());
                ArgumentCaptor<EventHandler<WindowEvent>> onHiding = ArgumentCaptor.forClass(EventHandler.class);
                verify(stages.constructed().get(0)).setOnHiding(onHiding.capture());
                onHiding.getValue().handle(null);
                verify(chat).deactivate();
                verify(center).onChatFocusChanged(eq(trade.getChatMessages()), eq(false), any());
            }
        }

        @Test
        void arbitratorCannotOpenTraderChat() throws ReflectiveOperationException {
            when(trade.isArbitrator()).thenReturn(true);
            PendingTradesView view = mock(PendingTradesView.class, CALLS_REAL_METHODS);
            var openChat = PendingTradesView.class.getDeclaredMethod("openChat", Trade.class);
            openChat.setAccessible(true);
            InvocationTargetException exception = assertThrows(InvocationTargetException.class, () -> openChat.invoke(view, trade));
            assertTrue(exception.getCause() instanceof IllegalArgumentException);
            assertEquals("Arbitrators cannot use trader chat", exception.getCause().getMessage());
            verify(trade, never()).getChatMessages();
        }
    }

    @Nested
    class UnreadTradeChat {
        private final ObservableList<Trade> trades = FXCollections.observableArrayList();
        private final ObservableList<Dispute> disputes = FXCollections.observableArrayList();
        private final TradeManager tradeManager = mock(TradeManager.class);
        private final CoreNotificationService notificationService = new CoreNotificationService();
        private final Navigation navigation = mock(Navigation.class);
        private final ArbitrationManager arbitrationManager = mock(ArbitrationManager.class);
        private final Preferences preferences = mock(Preferences.class);
        private final ObservableMap<String, Boolean> seenUpdates = FXCollections.observableHashMap();
        private NotificationCenter notificationCenter;
        private Executor originalExecutor;
        private MockedStatic<ThreadUtils> backgroundTasks;
        private MockedStatic<MainView> mainView;
        private final SimpleBooleanProperty mainWindowFocused = new SimpleBooleanProperty(true);
        private EventHandler<MouseEvent> mousePressedHandler;
        private EventHandler<KeyEvent> keyPressedHandler;
        private int nextTradeId;

        @BeforeEach
        void setUp() {
            Res.setup();
            originalExecutor = UserThread.getExecutor();
            UserThread.setExecutor(Runnable::run);
            // run subscription callbacks on the test thread so they cannot race mock setup
            backgroundTasks = mockStatic(ThreadUtils.class);
            backgroundTasks.when(() -> ThreadUtils.submitToPool(any(Runnable.class))).thenAnswer(invocation -> {
                ((Runnable) invocation.getArgument(0)).run();
                return CompletableFuture.completedFuture(null);
            });
            Window mainWindow = mock(Window.class);
            when(mainWindow.focusedProperty()).thenReturn(mainWindowFocused);
            when(mainWindow.isFocused()).thenAnswer(invocation -> mainWindowFocused.get());
            Scene scene = mock(Scene.class);
            when(scene.getWindow()).thenReturn(mainWindow);
            doAnswer(invocation -> {
                mousePressedHandler = invocation.getArgument(1);
                return null;
            }).when(scene).addEventFilter(eq(MouseEvent.MOUSE_PRESSED), any());
            doAnswer(invocation -> {
                keyPressedHandler = invocation.getArgument(1);
                return null;
            }).when(scene).addEventFilter(eq(KeyEvent.KEY_PRESSED), any());
            StackPane root = mock(StackPane.class);
            when(root.getScene()).thenReturn(scene);
            mainView = mockStatic(MainView.class);
            mainView.when(MainView::getRootContainer).thenReturn(root);
            MediationManager mediationManager = mock(MediationManager.class);
            RefundManager refundManager = mock(RefundManager.class);
            when(preferences.getUseAnimationsProperty()).thenReturn(new SimpleBooleanProperty());
            when(preferences.getRepeatNotificationSoundSecondsProperty()).thenReturn(new SimpleIntegerProperty());
            when(preferences.getDontShowAgainMapAsObservable()).thenReturn(seenUpdates);
            when(preferences.showAgain(anyString())).thenAnswer(invocation -> !Boolean.TRUE.equals(seenUpdates.get(invocation.getArgument(0))));
            doAnswer(invocation -> {
                seenUpdates.put(invocation.getArgument(0), invocation.getArgument(1));
                return null;
            }).when(preferences).dontShowAgain(anyString(), anyBoolean());
            when(tradeManager.getObservableList()).thenReturn(trades);
            when(tradeManager.getNotificationService()).thenReturn(notificationService);
            when(arbitrationManager.getDisputesAsObservableList()).thenReturn(disputes);
            when(mediationManager.getDisputesAsObservableList()).thenReturn(FXCollections.observableArrayList());
            when(refundManager.getDisputesAsObservableList()).thenReturn(FXCollections.observableArrayList());
            notificationCenter = new NotificationCenter(tradeManager, arbitrationManager, mediationManager,
                    refundManager, preferences, navigation);
        }

        @AfterEach
        void tearDown() {
            if (backgroundTasks != null) backgroundTasks.close();
            if (mainView != null) mainView.close();
            UserThread.setExecutor(originalExecutor);
        }

        @Test
        void repeatSoundTimerFollowsPreferenceChanges() {
            try (MockedStatic<UserThread> scheduler = mockStatic(UserThread.class)) {
                scheduler.when(() -> UserThread.execute(any(Runnable.class))).thenCallRealMethod();
                notificationCenter.onAllServicesAndViewsInitialized();
                scheduler.verify(() -> UserThread.runPeriodically(any(Runnable.class), anyLong()), never());
                Timer previous = null;
                for (int seconds : List.of(900, 3600, 10800, 43200)) {
                    Timer timer = mock(Timer.class);
                    scheduler.when(() -> UserThread.runPeriodically(any(Runnable.class), eq((long) seconds))).thenReturn(timer);
                    preferences.getRepeatNotificationSoundSecondsProperty().set(seconds);
                    scheduler.verify(() -> UserThread.runPeriodically(any(Runnable.class), eq((long) seconds)));
                    if (previous != null) verify(previous).stop();
                    verify(timer, never()).stop();
                    previous = timer;
                }
                preferences.getRepeatNotificationSoundSecondsProperty().set(0);
                verify(previous).stop();
                scheduler.verify(() -> UserThread.runPeriodically(any(Runnable.class), anyLong()), times(4));
            }
        }

        @Test
        void repeatSoundRequiresUnseenActivityInAnOpenTraderTrade() {
            preferences.getRepeatNotificationSoundSecondsProperty().set(900);
            when(preferences.getRepeatNotificationSoundSeconds()).thenAnswer(invocation ->
                    preferences.getRepeatNotificationSoundSecondsProperty().get());
            Trade maker = addTrade(true);
            Trade taker = addTrade(false);
            Trade arbitrator = addTrade(true);
            when(arbitrator.isArbitrator()).thenReturn(true);
            arbitrator.getChatMessages().add(message(arbitrator, true));
            setPhase(maker, Trade.Phase.DEPOSITS_PUBLISHED);
            try (MockedStatic<UserThread> scheduler = mockStatic(UserThread.class);
                 MockedStatic<HavenoUtils> sounds = mockStatic(HavenoUtils.class)) {
                scheduler.when(() -> UserThread.execute(any(Runnable.class))).thenCallRealMethod();
                scheduler.when(() -> UserThread.runPeriodically(any(Runnable.class), eq(900L))).thenReturn(mock(Timer.class));
                notificationCenter.onAllServicesAndViewsInitialized();
                ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
                scheduler.verify(() -> UserThread.runPeriodically(callback.capture(), eq(900L)));
                Runnable tick = callback.getValue();
                sounds.verifyNoInteractions();
                tick.run();
                tick.run();
                sounds.verify(HavenoUtils::playChimeSound, times(2));
                sounds.clearInvocations();

                viewTrade(maker);
                tick.run();
                sounds.verifyNoInteractions();
                for (Trade trade : List.of(maker, taker)) {
                    ChatMessage system = message(trade, true);
                    system.setSystemMessage(true);
                    trade.getChatMessages().addAll(message(trade, false), system);
                    tick.run();
                    sounds.verifyNoInteractions();
                    trade.getChatMessages().add(message(trade, true));
                    tick.run();
                    sounds.verify(HavenoUtils::playChimeSound);
                    sounds.clearInvocations();
                    notificationCenter.onChatFocusChanged(trade.getChatMessages(), true, tradeManager::requestPersistence);
                    tick.run();
                    notificationCenter.onChatFocusChanged(trade.getChatMessages(), false, tradeManager::requestPersistence);
                    tick.run();
                    sounds.verifyNoInteractions();
                }

                maker.getChatMessages().add(message(maker, true));
                when(maker.isPayoutPublished()).thenReturn(true);
                tick.run();
                sounds.verifyNoInteractions();
                taker.getChatMessages().add(message(taker, true));
                trades.remove(taker);
                tick.run();
                sounds.verifyNoInteractions();
                when(maker.isPayoutPublished()).thenReturn(false);
                tick.run();
                sounds.verify(HavenoUtils::playChimeSound);
                sounds.clearInvocations();
                preferences.getRepeatNotificationSoundSecondsProperty().set(0);
                tick.run();
                sounds.verifyNoInteractions();
            }
        }

        @Test
        void openTradeCountRestoresTradesAndSurvivesAcknowledgment() {
            Trade maker = addTrade(true);
            Trade taker = addTrade(false);
            addTrade(true);
            setPhase(maker, Trade.Phase.DEPOSITS_PUBLISHED);
            setPhase(taker, Trade.Phase.DEPOSITS_CONFIRMED);
            notificationCenter.onAllServicesAndViewsInitialized();
            assertEquals(3, notificationCenter.openTradeCountProperty().get());
            assertTrue(notificationCenter.unreadPortfolioProperty().get());

            viewTrade(maker);
            viewTrade(taker);
            assertFalse(notificationCenter.unreadPortfolioProperty().get());
            assertEquals(3, notificationCenter.openTradeCountProperty().get());

            trades.remove(maker);
            assertEquals(2, notificationCenter.openTradeCountProperty().get());
            trades.remove(taker);
            assertEquals(1, notificationCenter.openTradeCountProperty().get());
        }

        @Test
        void openTradeCountTracksTakeRemovalAndRestoration() {
            notificationCenter.onAllServicesAndViewsInitialized();
            Trade trade = addTrade(true);
            assertEquals(1, notificationCenter.openTradeCountProperty().get());
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
                assertEquals(1, notificationCenter.openTradeCountProperty().get());
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertEquals(1, notifications.constructed().size());
                trades.remove(trade);
                assertEquals(0, notificationCenter.openTradeCountProperty().get());
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
                setPhase(trade, Trade.Phase.DEPOSITS_CONFIRMED);
                assertEquals(0, notificationCenter.openTradeCountProperty().get());
                trades.add(trade);
                assertEquals(1, notificationCenter.openTradeCountProperty().get());
                assertEquals(1, notifications.constructed().size());
            }
        }

        @Test
        void openTradeCountIncludesArbitratorTradesBeforePayout() {
            Trade trade = addTrade(false);
            when(trade.isArbitrator()).thenReturn(true);
            notificationCenter.onAllServicesAndViewsInitialized();
            assertEquals(1, notificationCenter.openTradeCountProperty().get());
            setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
            assertEquals(1, notificationCenter.openTradeCountProperty().get());
            assertFalse(notificationCenter.unreadPortfolioProperty().get());
            trades.clear();
            assertEquals(0, notificationCenter.openTradeCountProperty().get());
            setPhase(trade, Trade.Phase.DEPOSITS_CONFIRMED);
            assertEquals(0, notificationCenter.openTradeCountProperty().get());
        }

        @Test
        void queuedOpenTradeCountUsesCurrentList() {
            notificationCenter.onAllServicesAndViewsInitialized();
            List<Runnable> updates = captureUpdates();
            Trade removed = addTrade(true);
            Trade retained = addTrade(false);
            setPhase(removed, Trade.Phase.DEPOSITS_PUBLISHED);
            setPhase(retained, Trade.Phase.DEPOSITS_PUBLISHED);
            trades.remove(removed);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                assertEquals(0, notificationCenter.openTradeCountProperty().get());
                drainUpdates(updates);
                assertEquals(1, notificationCenter.openTradeCountProperty().get());
                trades.clear();
                drainUpdates(updates);
                assertEquals(0, notificationCenter.openTradeCountProperty().get());
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
                assertTrue(notifications.constructed().isEmpty());
            }
        }

        @Test
        void restoresUnreadMessagesForMakerAndTakerUntilBothChatsAreRead() {
            Trade maker = addTrade(true);
            Trade taker = addTrade(false);
            maker.getChatMessages().add(message(maker, true));
            taker.getChatMessages().add(message(taker, true));
            notificationCenter.onAllServicesAndViewsInitialized();
            assertTrue(hasUnreadChat());
            assertTrue(notificationCenter.unreadPortfolioProperty().get());
            assertEquals(2, notificationCenter.openTradeCountProperty().get());

            markRead(maker);
            assertTrue(hasUnreadChat());
            markRead(taker);
            assertFalse(hasUnreadChat());
        }

        @Test
        void countsEachTradeWithAnUnseenUpdateOrUnreadChatOnce() {
            Trade maker = addTrade(true);
            Trade taker = addTrade(false);
            addTrade(true);
            setPhase(maker, Trade.Phase.DEPOSITS_PUBLISHED);
            taker.getChatMessages().add(message(taker, true));
            notificationCenter.onAllServicesAndViewsInitialized();
            assertEquals(2, notificationCenter.unreadTradeCountProperty().get());

            maker.getChatMessages().add(message(maker, true));
            assertEquals(2, notificationCenter.unreadTradeCountProperty().get());
            viewTrade(maker);
            assertEquals(2, notificationCenter.unreadTradeCountProperty().get());
            markRead(maker);
            assertEquals(1, notificationCenter.unreadTradeCountProperty().get());
            markRead(taker);
            assertEquals(0, notificationCenter.unreadTradeCountProperty().get());
        }

        @Test
        void ignoresOutgoingDisplayedSystemAndArbitratorMessages() {
            for (boolean maker : List.of(true, false)) {
                Trade trade = addTrade(maker);
                ChatMessage displayed = message(trade, true);
                displayed.setWasDisplayed(true);
                ChatMessage system = message(trade, true);
                system.setSystemMessage(true);
                trade.getChatMessages().addAll(message(trade, false), displayed, system);
            }
            Trade arbitrator = addTrade(true);
            when(arbitrator.isArbitrator()).thenReturn(true);
            arbitrator.getChatMessages().add(message(arbitrator, true));
            notificationCenter.onAllServicesAndViewsInitialized();
            assertFalse(hasUnreadChat());
        }

        @Test
        void observesNewTradesAndClearsWhenUnreadTradeIsRemoved() {
            notificationCenter.onAllServicesAndViewsInitialized();
            assertFalse(hasUnreadChat());
            Trade trade = addTrade(true);
            trade.getChatMessages().add(message(trade, true));
            assertTrue(hasUnreadChat());
            trades.remove(trade);
            assertFalse(hasUnreadChat());
            trades.add(trade);
            assertTrue(hasUnreadChat());
            trade.getChatMessages().clear();
            assertFalse(hasUnreadChat());
        }

        @Test
        void keepsSupportAndTradeStatusNotificationsSeparate() {
            Trade trade = addTrade(true);
            Dispute dispute = mock(Dispute.class);
            ChatMessage supportMessage = new ChatMessage(SupportType.ARBITRATION, trade.getId(), 0,
                    false, "Support message", new NodeAddress("peer:9999"));
            when(dispute.getChatMessages()).thenReturn(FXCollections.observableArrayList(supportMessage));
            disputes.add(dispute);
            notificationCenter.onAllServicesAndViewsInitialized();
            notificationService.sendNotification(NotificationMessage.newBuilder()
                    .setType(NotificationMessage.NotificationType.TRADE_UPDATE).build());
            assertFalse(hasUnreadChat());
            verify(dispute).refreshAlertLevel(false);
        }

        @Test
        void doesNotMarkMessagesReadWhenTradeIsOnlySelected() {
            Trade trade = addTrade(true);
            ChatMessage message = message(trade, true);
            trade.getChatMessages().add(message);
            notificationCenter.onAllServicesAndViewsInitialized();
            notificationCenter.setViewedTradeId(trade.getId());
            assertTrue(hasUnreadChat());
            assertFalse(message.isWasDisplayed());
        }

        @Test
        void suppressesMessagesInFocusedChatAndPersistsTheirReadState() {
            Trade trade = addTrade(false);
            notificationCenter.onAllServicesAndViewsInitialized();
            notificationCenter.onChatFocusChanged(trade.getChatMessages(), true, tradeManager::requestPersistence);
            ChatMessage message = message(trade, true);
            trade.getChatMessages().add(message);
            assertFalse(hasUnreadChat());
            notificationService.sendNotification(NotificationMessage.newBuilder()
                    .setType(NotificationMessage.NotificationType.CHAT_MESSAGE)
                    .setChatMessage(protobuf.ChatMessage.newBuilder().setType(protobuf.SupportType.TRADE)
                            .setTradeId(trade.getId()).setUid(message.getUid())).build());
            assertTrue(message.isWasDisplayed());
            verify(tradeManager).requestPersistence();
            notificationCenter.onChatFocusChanged(trade.getChatMessages(), false, tradeManager::requestPersistence);
            assertFalse(hasUnreadChat());
            trade.getChatMessages().add(message(trade, true));
            assertTrue(hasUnreadChat());
        }

        @Test
        void linuxChatAlertsWhileUnfocusedWithoutExposingMessageText() throws IOException {
            Trade trade = addTrade(true);
            notificationCenter.onAllServicesAndViewsInitialized();
            mainWindowFocused.set(false);
            Process process = mock(Process.class);
            when(process.onExit()).thenReturn(CompletableFuture.completedFuture(process));
            List<List<String>> commands = new ArrayList<>();
            try (MockedStatic<Utilities> utilities = mockStatic(Utilities.class, CALLS_REAL_METHODS);
                 MockedConstruction<ProcessBuilder> processes = mockConstruction(ProcessBuilder.class,
                         withSettings().defaultAnswer(RETURNS_SELF), (builder, context) -> {
                             commands.add(new ArrayList<>((List<String>) context.arguments().get(0)));
                             when(builder.start()).thenReturn(process);
                         });
                 MockedConstruction<Notification> notifications = mockNotifications()) {
                utilities.when(Utilities::isLinux).thenReturn(true);
                ChatMessage first = message(trade, true);
                trade.getChatMessages().add(first);
                sendMessage(first);
                sendMessage(first); // duplicate delivery must not repeat the desktop alert
                when(preferences.isUseSoundForNotifications()).thenReturn(true);
                ChatMessage second = message(trade, true);
                trade.getChatMessages().add(second);
                sendMessage(second);
                assertEquals(2, commands.size());
                assertEquals(List.of("notify-send", "--app-name=Haveno", "--hint=int:suppress-sound:1", "--",
                        Res.get("notification.chat.trade", Utilities.getShortId(trade.getId())),
                        Res.get("notification.chat.message")), commands.get(0));
                assertEquals(List.of("notify-send", "--app-name=Haveno", "--",
                        Res.get("notification.chat.trade", Utilities.getShortId(trade.getId())),
                        Res.get("notification.chat.messages", 2L)), commands.get(1));
                assertEquals(1, notifications.constructed().size());

                mainWindowFocused.set(true);
                ChatMessage third = message(trade, true);
                trade.getChatMessages().add(third);
                sendMessage(third);
                assertEquals(2, processes.constructed().size());
            }
        }

        @Test
        void missingNotifySendKeepsTheInAppNotification() throws IOException {
            Trade trade = addTrade(true);
            notificationCenter.onAllServicesAndViewsInitialized();
            mainWindowFocused.set(false);
            try (MockedStatic<Utilities> utilities = mockStatic(Utilities.class, CALLS_REAL_METHODS);
                 MockedConstruction<ProcessBuilder> processes = mockConstruction(ProcessBuilder.class,
                         withSettings().defaultAnswer(RETURNS_SELF), (builder, context) ->
                                 when(builder.start()).thenThrow(new IOException("notify-send unavailable")));
                 MockedConstruction<Notification> notifications = mockNotifications()) {
                utilities.when(Utilities::isLinux).thenReturn(true);
                ChatMessage message = message(trade, true);
                trade.getChatMessages().add(message);
                sendMessage(message);
                assertEquals(1, processes.constructed().size());
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).show();
                assertTrue(hasUnreadChat());
            }
        }

        @Test
        void linuxDisputeAlertsWhileUnfocused() throws IOException {
            Trade trade = addTrade(true);
            when(trade.getShortId()).thenReturn("trade");
            when(arbitrationManager.findDispute(trade.getId())).thenReturn(Optional.of(mock(Dispute.class)));
            notificationCenter.onAllServicesAndViewsInitialized();
            mainWindowFocused.set(false);
            Process process = mock(Process.class);
            when(process.onExit()).thenReturn(CompletableFuture.completedFuture(process));
            List<List<String>> commands = new ArrayList<>();
            try (MockedStatic<Utilities> utilities = mockStatic(Utilities.class, CALLS_REAL_METHODS);
                 MockedConstruction<ProcessBuilder> processes = mockConstruction(ProcessBuilder.class,
                         withSettings().defaultAnswer(RETURNS_SELF), (builder, context) -> {
                             commands.add(new ArrayList<>((List<String>) context.arguments().get(0)));
                             when(builder.start()).thenReturn(process);
                         });
                 MockedConstruction<Notification> notifications = mockNotifications()) {
                utilities.when(Utilities::isLinux).thenReturn(true);
                ((ObjectProperty<Trade.DisputeState>) trade.disputeStateProperty()).set(Trade.DisputeState.DISPUTE_OPENED);
                assertEquals(List.of(List.of("notify-send", "--app-name=Haveno", "--hint=int:suppress-sound:1", "--",
                        Res.get("notification.ticket.headline", "trade"),
                        Res.get("notification.trade.peerOpenedDispute", Res.get("shared.dispute")))), commands);
                verify(notifications.constructed().get(0)).show();
            }
        }

        @Test
        void unfocusedTradeChatNotifiesUntilFocusReturns() {
            Trade trade = addTrade(true);
            notificationCenter.onAllServicesAndViewsInitialized();
            notificationCenter.onChatFocusChanged(trade.getChatMessages(), true, tradeManager::requestPersistence);
            notificationCenter.onChatFocusChanged(trade.getChatMessages(), false, tradeManager::requestPersistence);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                ChatMessage message = message(trade, true);
                trade.getChatMessages().add(message);
                sendMessage(message);
                assertEquals(1, notifications.constructed().size());
                assertTrue(hasUnreadChat());
                assertFalse(message.isWasDisplayed());

                // closing a background chat must not acknowledge unseen messages
                notificationCenter.onChatFocusChanged(trade.getChatMessages(), false, tradeManager::requestPersistence);
                assertFalse(message.isWasDisplayed());
                verify(tradeManager, never()).requestPersistence();
                notificationCenter.onChatFocusChanged(trade.getChatMessages(), true, tradeManager::requestPersistence);
                assertTrue(message.isWasDisplayed());
                assertFalse(hasUnreadChat());
                verify(tradeManager).requestPersistence();
                verify(notifications.constructed().get(0)).hide();
            }
        }

        @Test
        void unfocusedSupportChatNotifiesUntilFocusReturns() {
            notificationCenter.onAllServicesAndViewsInitialized();
            for (boolean agent : List.of(false, true)) {
                Dispute dispute = addDispute(addTrade(true), agent);
                notificationCenter.onChatFocusChanged(dispute.getChatMessages(), true, arbitrationManager::requestPersistence);
                notificationCenter.onChatFocusChanged(dispute.getChatMessages(), false, arbitrationManager::requestPersistence);
                try (MockedConstruction<Notification> notifications = mockNotifications()) {
                    ChatMessage message = supportMessage(dispute, agent);
                    dispute.getChatMessages().add(message);
                    sendMessage(message);
                    assertEquals(1, notifications.constructed().size());
                    assertFalse(message.isWasDisplayed());
                    assertEquals(1, dispute.unreadMessageCount(agent, false));
                    notificationCenter.onChatFocusChanged(dispute.getChatMessages(), true, arbitrationManager::requestPersistence);
                    assertTrue(message.isWasDisplayed());
                    assertEquals(0, dispute.unreadMessageCount(agent, false));
                    verify(notifications.constructed().get(0)).hide();
                }
            }
            verify(arbitrationManager, times(2)).requestPersistence();
        }

        @Test
        void suppressesOnlyTheFocusedConversation() {
            Trade openTrade = addTrade(true);
            Trade otherTrade = addTrade(false);
            Dispute dispute = addDispute(openTrade, false);
            notificationCenter.onAllServicesAndViewsInitialized();
            notificationCenter.onChatFocusChanged(openTrade.getChatMessages(), true, tradeManager::requestPersistence);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                ChatMessage openMessage = message(openTrade, true);
                openTrade.getChatMessages().add(openMessage);
                sendMessage(openMessage);
                assertTrue(openMessage.isWasDisplayed());
                assertTrue(notifications.constructed().isEmpty());

                ChatMessage otherMessage = message(otherTrade, true);
                otherTrade.getChatMessages().add(otherMessage);
                sendMessage(otherMessage);
                ChatMessage supportMessage = supportMessage(dispute, false);
                dispute.getChatMessages().add(supportMessage);
                sendMessage(supportMessage);
                assertEquals(2, notifications.constructed().size());
                assertFalse(otherMessage.isWasDisplayed());
                assertFalse(supportMessage.isWasDisplayed());

                notificationCenter.onChatFocusChanged(openTrade.getChatMessages(), false, tradeManager::requestPersistence);
                notificationCenter.onChatFocusChanged(dispute.getChatMessages(), true, tradeManager::requestPersistence);
                ChatMessage openSupportMessage = supportMessage(dispute, false);
                dispute.getChatMessages().add(openSupportMessage);
                sendMessage(openSupportMessage);
                assertTrue(openSupportMessage.isWasDisplayed());
                assertEquals(2, notifications.constructed().size());

                ChatMessage tradeMessage = message(openTrade, true);
                openTrade.getChatMessages().add(tradeMessage);
                sendMessage(tradeMessage);
                assertFalse(tradeMessage.isWasDisplayed());
                assertEquals(3, notifications.constructed().size());
            }
        }

        @Test
        void dispatchesUnreadUpdatesThroughUserThread() {
            Trade trade = addTrade(true);
            notificationCenter.onAllServicesAndViewsInitialized();
            List<Runnable> updates = captureUpdates();
            trade.getChatMessages().add(message(trade, true));
            assertFalse(hasUnreadChat());
            assertFalse(updates.isEmpty());
            updates.forEach(Runnable::run);
            assertTrue(hasUnreadChat());
        }

        @Test
        void coalescesUniqueMessagesAndRetainsUnreadStateWhenDismissed() {
            Trade trade = addTrade(true);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                ChatMessage first = message(trade, true);
                trade.getChatMessages().add(first);
                sendMessage(first);
                Notification notification = notifications.constructed().get(0);
                verify(notification).autoClose();
                verify(notification).message(Res.get("notification.chat.message"));
                ChatMessage second = message(trade, true);
                trade.getChatMessages().add(second);
                sendMessage(second);
                sendMessage(second);
                assertEquals(1, notifications.constructed().size());
                verify(notification, times(1)).message(Res.get("notification.chat.messages", 2));
                notification.getIsHiddenProperty().set(true);
                assertTrue(hasUnreadChat());
                assertFalse(first.isWasDisplayed());
                assertFalse(second.isWasDisplayed());
                ChatMessage third = message(trade, true);
                trade.getChatMessages().add(third);
                sendMessage(third);
                assertEquals(2, notifications.constructed().size());
                verify(notifications.constructed().get(1)).message(Res.get("notification.chat.messages", 3));
            }
        }

        @Test
        void messageArrivingDuringDismissalGetsAFreshNotification() throws ReflectiveOperationException {
            Trade trade = addTrade(true);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                ChatMessage first = message(trade, true);
                trade.getChatMessages().add(first);
                sendMessage(first);
                Notification closing = notifications.constructed().get(0);
                var isClosing = Notification.class.getDeclaredMethod("isClosing");
                isClosing.setAccessible(true);
                when((Boolean) isClosing.invoke(closing)).thenReturn(true);

                ChatMessage second = message(trade, true);
                trade.getChatMessages().add(second);
                sendMessage(second);
                assertEquals(2, notifications.constructed().size());
                Notification replacement = notifications.constructed().get(1);
                verify(replacement).message(Res.get("notification.chat.messages", 2));
                verify(replacement).autoClose();
                verify(replacement).show();

                closing.getIsHiddenProperty().set(true);
                ChatMessage third = message(trade, true);
                trade.getChatMessages().add(third);
                sendMessage(third);
                assertEquals(2, notifications.constructed().size());
                verify(replacement).message(Res.get("notification.chat.messages", 3));
                assertTrue(hasUnreadChat());
            }
        }

        @Test
        void keepsToastsSeparateAndNavigatesDirectlyToRequestedChat() {
            Trade first = addTrade(true);
            Trade second = addTrade(false);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                for (Trade trade : List.of(first, second)) {
                    ChatMessage message = message(trade, true);
                    trade.getChatMessages().add(message);
                    sendMessage(message);
                }
                assertEquals(2, notifications.constructed().size());
                Notification notification = notifications.constructed().get(1);
                verify(notification).actionButtonText(Res.get("notification.chat.openChat"));
                ArgumentCaptor<Runnable> action = ArgumentCaptor.forClass(Runnable.class);
                verify(notification).onAction(action.capture());
                action.getValue().run();
                verify(navigation).navigateToWithData(new PendingTradesView.OpenChatRequest(second),
                        MainView.class, PortfolioView.class, PendingTradesView.class);
                assertTrue(hasUnreadChat());
                assertFalse(second.getChatMessages().get(0).isWasDisplayed());
            }
        }

        @Test
        void invalidatesQueuedToastEvenIfNewMessagesArriveAfterChatLosesFocus() {
            Trade trade = addTrade(true);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                ChatMessage first = message(trade, true);
                trade.getChatMessages().add(first);
                sendMessage(first);
                Notification queued = notifications.constructed().get(0);
                when(queued.isDisplayed()).thenReturn(false);
                ArgumentCaptor<BooleanSupplier> guard = ArgumentCaptor.forClass(BooleanSupplier.class);
                verify(queued).onlyShowIf(guard.capture());
                assertTrue(guard.getValue().getAsBoolean());
                first.setWasDisplayed(true);
                notificationCenter.onChatFocusChanged(trade.getChatMessages(), true, tradeManager::requestPersistence);
                verify(queued).hide();
                notificationCenter.onChatFocusChanged(trade.getChatMessages(), false, tradeManager::requestPersistence);
                ChatMessage second = message(trade, true);
                trade.getChatMessages().add(second);
                sendMessage(second);
                assertFalse(guard.getValue().getAsBoolean());
                Notification current = notifications.constructed().get(1);
                ArgumentCaptor<BooleanSupplier> currentGuard = ArgumentCaptor.forClass(BooleanSupplier.class);
                verify(current).onlyShowIf(currentGuard.capture());
                queued.getIsHiddenProperty().set(true);
                assertTrue(currentGuard.getValue().getAsBoolean());
                notificationCenter.onChatFocusChanged(trade.getChatMessages(), true, tradeManager::requestPersistence);
                verify(current).hide();
                assertFalse(currentGuard.getValue().getAsBoolean());
            }
        }

        @Test
        void removingTradeDismissesItsToastWithoutMarkingItRead() {
            Trade trade = addTrade(true);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                ChatMessage message = message(trade, true);
                trade.getChatMessages().add(message);
                sendMessage(message);
                Notification notification = notifications.constructed().get(0);
                ArgumentCaptor<BooleanSupplier> guard = ArgumentCaptor.forClass(BooleanSupplier.class);
                verify(notification).onlyShowIf(guard.capture());
                trades.remove(trade);
                verify(notification).hide();
                assertFalse(guard.getValue().getAsBoolean());
                assertFalse(message.isWasDisplayed());
            }
        }

        @Test
        void countsExistingUnreadMessagesButIgnoresOutgoingAndSystemMessages() {
            Trade trade = addTrade(true);
            ChatMessage first = message(trade, true);
            ChatMessage second = message(trade, true);
            ChatMessage outgoing = message(trade, false);
            ChatMessage system = message(trade, true);
            system.setSystemMessage(true);
            trade.getChatMessages().addAll(first, second, outgoing, system);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                sendMessage(outgoing);
                sendMessage(system);
                assertTrue(notifications.constructed().isEmpty());
                sendMessage(second);
                verify(notifications.constructed().get(0)).message(Res.get("notification.chat.messages", 2));
            }
        }

        @Test
        void restoredTradeBadgeMatchesNotificationAfterNewMessages() throws ReflectiveOperationException {
            List<Trade> restoredTrades = List.of(addTrade(true), addTrade(false));
            for (Trade trade : restoredTrades) {
                ChatMessage outgoing = message(trade, false);
                ChatMessage displayed = message(trade, true);
                displayed.setWasDisplayed(true);
                ChatMessage system = message(trade, true);
                system.setSystemMessage(true);
                trade.getChatMessages().addAll(message(trade, true), outgoing, displayed, system);
            }
            notificationCenter.onAllServicesAndViewsInitialized();

            for (Trade trade : restoredTrades) {
                ChatMessage outgoing = trade.getChatMessages().get(1);
                PendingTradesDataModel dataModel = mock(PendingTradesDataModel.class);
                var list = PendingTradesDataModel.class.getDeclaredField("list");
                list.setAccessible(true);
                PendingTradesListItem item = mock(PendingTradesListItem.class);
                when(item.getTrade()).thenReturn(trade);
                list.set(dataModel, FXCollections.observableArrayList(item));
                PendingTradesViewModel viewModel = mock(PendingTradesViewModel.class);
                var delegate = WithDataModel.class.getField("dataModel");
                delegate.setAccessible(true);
                delegate.set(viewModel, dataModel);
                PendingTradesView view = new PendingTradesView(viewModel, null, navigation, notificationCenter,
                        null, null, null, preferences, false, false);
                var updateCounts = PendingTradesView.class.getDeclaredMethod("updateNewChatMessagesByTradeMap");
                updateCounts.setAccessible(true);
                var counts = PendingTradesView.class.getDeclaredField("newChatMessagesByTradeMap");
                counts.setAccessible(true);
                updateCounts.invoke(view);
                assertEquals(Map.of(trade.getId(), 1L), counts.get(view));

                try (MockedConstruction<Notification> notifications = mockNotifications()) {
                    for (long unread = 2; unread <= 3; unread++) {
                        ChatMessage incoming = message(trade, true);
                        trade.getChatMessages().add(incoming);
                        sendMessage(incoming);
                        updateCounts.invoke(view);
                        assertEquals(Map.of(trade.getId(), unread), counts.get(view));
                        assertEquals(1, notifications.constructed().size());
                        verify(notifications.constructed().get(0)).message(Res.get("notification.chat.messages", unread));
                    }
                }

                trade.getChatMessages().stream().filter(chatMessage -> chatMessage != outgoing)
                        .forEach(chatMessage -> chatMessage.setWasDisplayed(true));
                updateCounts.invoke(view);
                assertEquals(Map.of(trade.getId(), 0L), counts.get(view));
                assertFalse(outgoing.isWasDisplayed());
            }
        }

        @Test
        void arbitratorStatusPersistsWhileIncomingChatAutoCloses() {
            Trade trade = addTrade(true);
            when(trade.isArbitrator()).thenReturn(true);
            Dispute dispute = mock(Dispute.class);
            ObservableList<ChatMessage> messages = FXCollections.observableArrayList();
            when(dispute.getChatMessages()).thenReturn(messages);
            when(arbitrationManager.isAgent(dispute)).thenReturn(true);
            when(arbitrationManager.findDispute(trade.getId())).thenReturn(Optional.of(dispute));
            when(arbitrationManager.findDispute(trade.getId(), 7)).thenReturn(Optional.of(dispute));
            disputes.add(dispute);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                ((ObjectProperty<Trade.DisputeState>) trade.disputeStateProperty()).set(Trade.DisputeState.DISPUTE_OPENED);
                Notification status = notifications.constructed().get(0);
                verify(status).show();
                verify(status, never()).autoClose();
                ChatMessage message = new ChatMessage(SupportType.ARBITRATION, trade.getId(), 7,
                        true, "Message to arbitrator", new NodeAddress("peer:9999"));
                messages.add(message);
                sendMessage(message);
                Notification chat = notifications.constructed().get(1);
                verify(chat).autoClose();
                verify(chat).show();
                assertFalse(message.isWasDisplayed());
            }
        }

        @Test
        void coalescesSupportMessagesWithoutChangingTicketNavigation() {
            notificationCenter.onAllServicesAndViewsInitialized();
            for (boolean agent : List.of(false, true)) {
                Dispute dispute = addDispute(addTrade(true), agent);
                ObservableList<ChatMessage> messages = dispute.getChatMessages();
                ChatMessage system = supportMessage(dispute, agent);
                system.setSystemMessage(true);
                ChatMessage outgoing = supportMessage(dispute, !agent);
                ChatMessage displayed = supportMessage(dispute, agent);
                displayed.setWasDisplayed(true);
                messages.addAll(system, outgoing, displayed);
                try (MockedConstruction<Notification> notifications = mockNotifications()) {
                    sendMessage(system);
                    sendMessage(outgoing);
                    sendMessage(displayed);
                    assertTrue(notifications.constructed().isEmpty());
                    assertEquals(0, dispute.unreadMessageCount(agent, false));
                    for (int i = 0; i < 2; i++) {
                        ChatMessage message = supportMessage(dispute, agent);
                        messages.add(message);
                        sendMessage(message);
                        assertEquals(i + 1, dispute.unreadMessageCount(agent, false));
                        assertEquals(i + 2, dispute.unreadMessageCount(agent));
                    }
                    assertEquals(1, notifications.constructed().size());
                    Notification notification = notifications.constructed().get(0);
                    verify(notification).message(Res.get("notification.chat.message"));
                    verify(notification).message(Res.get("notification.chat.messages", 2));
                    verify(notification).actionButtonText(Res.get("notification.chat.goToTicket"));
                    assertFalse(hasUnreadChat());
                }
            }
        }

        @Test
        void newDisputesAndUnreadSystemUpdatesAlertWithoutCountingAsChat() {
            notificationCenter.onAllServicesAndViewsInitialized();
            for (boolean agent : List.of(false, true)) {
                Dispute dispute = addDispute(addTrade(true), agent);
                assertEquals(0, dispute.unreadMessageCount(agent, false));
                assertEquals(1, dispute.getBadgeCountProperty().get());
                dispute.setDisputeSeen(agent);
                assertEquals(0, dispute.getBadgeCountProperty().get());

                ChatMessage system = supportMessage(dispute, !agent);
                system.setSystemMessage(true);
                dispute.getChatMessages().add(system);
                assertEquals(0, dispute.unreadMessageCount(agent, false));
                assertEquals(1, dispute.unreadMessageCount(agent));
                assertEquals(1, dispute.getBadgeCountProperty().get());
                dispute.setDisputeSeen(agent);
                assertEquals(1, dispute.getBadgeCountProperty().get());

                dispute.setChatMessagesSeen(agent);
                assertTrue(system.isWasDisplayed());
                assertEquals(0, dispute.unreadMessageCount(agent));
                assertEquals(0, dispute.unreadMessageCount(agent, false));
                assertEquals(0, dispute.getBadgeCountProperty().get());
            }
        }

        @Test
        void closedDisputesAlertOnlyForUnreadChat() {
            notificationCenter.onAllServicesAndViewsInitialized();
            for (boolean agent : List.of(false, true)) {
                Dispute dispute = addDispute(addTrade(true), agent);
                ChatMessage system = supportMessage(dispute, !agent);
                system.setSystemMessage(true);
                dispute.getChatMessages().addAll(system, supportMessage(dispute, !agent));
                assertEquals(1, dispute.getBadgeCountProperty().get());

                dispute.setIsClosed();
                assertEquals(0, dispute.unreadMessageCount(agent));
                assertEquals(0, dispute.getBadgeCountProperty().get());
                dispute.reOpen();
                assertEquals(1, dispute.getBadgeCountProperty().get());

                dispute.getChatMessages().add(supportMessage(dispute, agent));
                dispute.setIsClosed();
                assertEquals(1, dispute.unreadMessageCount(agent));
                assertEquals(1, dispute.getBadgeCountProperty().get());
                dispute.setChatMessagesSeen(agent);
                assertEquals(0, dispute.getBadgeCountProperty().get());

                dispute.getChatMessages().add(supportMessage(dispute, agent));
                assertEquals(1, dispute.getBadgeCountProperty().get());
            }
        }

        @Test
        void newTradeLightsPortfolioWithoutChatAndDoesNotRepeatAtConfirmation() {
            notificationCenter.onAllServicesAndViewsInitialized();
            Trade trade = addTrade(true);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertFalse(hasUnreadChat());
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("notification.trade.accepted", Res.get("shared.seller")));
                setPhase(trade, Trade.Phase.DEPOSITS_CONFIRMED);
                assertEquals(1, notifications.constructed().size());
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
            }
        }

        @Test
        void takerKeepsUnreadActivityWithoutADuplicateTradeStartedToast() {
            notificationCenter.onAllServicesAndViewsInitialized();
            Trade trade = addTrade(false);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
                setPhase(trade, Trade.Phase.DEPOSITS_CONFIRMED);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertTrue(notifications.constructed().isEmpty());
                setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("notification.trade.unlocked"));
            }
        }

        @Test
        void doesNotPromptPaymentForInvalidDeposits() {
            notificationCenter.onAllServicesAndViewsInitialized();
            Trade trade = addTrade(false);
            when(trade.hasValidDepositAmounts()).thenReturn(false);
            seenUpdates.put("NotificationCenter_DEPOSITS_PUBLISHED" + trade.getId(), true);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
                assertTrue(notifications.constructed().isEmpty());
                seenUpdates.put("NotificationCenter_DEPOSITS_FINALIZED" + trade.getId(), true);
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
            }
        }

        @Test
        void retainsLatestMilestoneAfterRestartWithoutReplayingAnOlderToast() {
            Trade buyer = addTrade(true);
            Trade seller = addTrade(true);
            when(seller.isBuyer()).thenReturn(false);
            when(seller.isSeller()).thenReturn(true);
            setPhase(buyer, Trade.Phase.DEPOSITS_FINALIZED);
            setPhase(seller, Trade.Phase.PAYMENT_SENT);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(buyer, Trade.Phase.PAYMENT_SENT);
                setPhase(seller, Trade.Phase.PAYMENT_RECEIVED);
                assertTrue(notifications.constructed().isEmpty());
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                seenUpdates.put("NotificationCenter_DEPOSITS_FINALIZED" + buyer.getId(), true);
                seenUpdates.put("NotificationCenter_PAYMENT_SENT" + seller.getId(), true);
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
            }
        }

        @Test
        void advancingPastMilestoneKeepsItsCurrentNotificationUntilAcknowledged() {
            notificationCenter.onAllServicesAndViewsInitialized();
            Trade trade = addTrade(false);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
                Notification notification = notifications.constructed().get(0);
                ArgumentCaptor<BooleanSupplier> guard = ArgumentCaptor.forClass(BooleanSupplier.class);
                verify(notification).onlyShowIf(guard.capture());
                setPhase(trade, Trade.Phase.PAYMENT_SENT);
                verify(notification, never()).hide();
                assertTrue(guard.getValue().getAsBoolean());
                assertEquals(1, notifications.constructed().size());
            }
        }

        @Test
        void sendingPaymentBeforeFinalizationDoesNotInventAConfirmationNotice() {
            Trade trade = addTrade(true);
            when(trade.getNumDepositConfirmations()).thenReturn(10L);
            setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.PAYMENT_SENT);
                assertTrue(notifications.constructed().isEmpty());
                seenUpdates.put("NotificationCenter_DEPOSITS_UNLOCKED" + trade.getId(), true);
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
            }
        }

        @Test
        void laterConfirmationCountDoesNotAnnouncePaymentReadinessAfterPayment() {
            Trade trade = addTrade(false);
            when(trade.getNumDepositConfirmations()).thenReturn(10L);
            setPhase(trade, Trade.Phase.PAYMENT_SENT);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                when(trade.getNumDepositConfirmations()).thenReturn((long) Trade.NUM_BLOCKS_DEPOSITS_FINALIZED);
                setPhase(trade, Trade.Phase.PAYMENT_RECEIVED);
                assertTrue(notifications.constructed().isEmpty());
                setPayout(trade, Trade.PayoutState.PAYOUT_PUBLISHED);
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("notification.trade.completed"));
            }
        }

        @Test
        void unknownConfirmationsAtStartupDoNotInventAFinalizedMilestone() {
            Trade trade = addTrade(true);
            setPhase(trade, Trade.Phase.PAYMENT_SENT);
            when(trade.getNumDepositConfirmations()).thenReturn(null);
            seenUpdates.put("NotificationCenter_DEPOSITS_UNLOCKED" + trade.getId(), true);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                notificationCenter.onAllServicesAndViewsInitialized();
                setPhase(trade, Trade.Phase.PAYMENT_RECEIVED);
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
                assertTrue(notifications.constructed().isEmpty());
                verify(trade, never()).isDepositsFinalized();
            }
        }

        @Test
        void signingCancelDismissesPaymentReminder() {
            Trade trade = addTrade(false);
            when(trade.isCancelPermitted()).thenReturn(true);
            when(trade.isDepositsUnlocked()).thenReturn(true);
            when(trade.isCancelSigned()).thenAnswer(invocation -> trade.getSelf().getCancelPayoutTxHex() != null);
            trade.getTradePeer().setCancelState(TradePeer.CancelState.REQUESTED);
            seenUpdates.put("NotificationCenter_portfolio.pending.cancel.peerRequested" + trade.getId(), true);
            setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
                Notification reminder = notifications.constructed().get(0);
                verify(reminder).message(Res.get("notification.trade.finalized", Trade.NUM_BLOCKS_DEPOSITS_FINALIZED));
                trade.getSelf().setCancelPayoutTxHex("signed-cancel");
                verify(reminder).hide();
                assertEquals(1, notifications.constructed().size());
            }
        }

        @Test
        void peerCancelRequestNotifiesOnceUntilSeen() {
            Trade trade = addTrade(false);
            when(trade.isCancelPermitted()).thenReturn(true);
            when(trade.isDepositsUnlocked()).thenReturn(true);
            when(trade.getReservedAmount()).thenReturn(BigInteger.ZERO);
            setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                trade.getTradePeer().setCancelState(TradePeer.CancelState.REQUESTED);
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("portfolio.pending.cancel.peerRequested",
                        HavenoUtils.formatXmr(BigInteger.ZERO, true)));
                assertTrue(notificationCenter.unseenTradeUpdateProperty(trade.getId()).get());
                viewTrade(trade);
                assertFalse(notificationCenter.unseenTradeUpdateProperty(trade.getId()).get());

                // a request which was seen does not notify again
                when(navigation.getCurrentPath()).thenReturn(ViewPath.to(MainView.class));
                trade.getTradePeer().setCancelState(TradePeer.CancelState.DECLINED);
                trade.getTradePeer().setCancelState(TradePeer.CancelState.REQUESTED);
                assertEquals(1, notifications.constructed().size());
                assertFalse(notificationCenter.unseenTradeUpdateProperty(trade.getId()).get());
            }
        }

        @Test
        void tradeActionLabelReflectsWhetherOpenTradesIsAlreadyVisible() {
            notificationCenter.onAllServicesAndViewsInitialized();
            when(navigation.getCurrentPath()).thenReturn(ViewPath.to(MainView.class));
            Trade first = addTrade(true);
            Trade second = addTrade(true);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(first, Trade.Phase.DEPOSITS_PUBLISHED);
                Notification outside = notifications.constructed().get(0);
                verify(outside).actionButtonTextWithGoTo("portfolio.tab.pendingTrades");
                ArgumentCaptor<Runnable> action = ArgumentCaptor.forClass(Runnable.class);
                verify(outside).onAction(action.capture());
                action.getValue().run();
                verify(navigation).navigateToWithData(first, MainView.class, PortfolioView.class, PendingTradesView.class);
                viewTrade(first);
                setPhase(second, Trade.Phase.DEPOSITS_PUBLISHED);
                Notification inside = notifications.constructed().get(1);
                verify(inside).actionButtonText(Res.get("notification.trade.selectTrade"));
            }
        }

        @Test
        void restoresUnseenTradeActivityWithoutReplayingStartupToasts() {
            Trade trade = addTrade(true);
            setPhase(trade, Trade.Phase.DEPOSITS_CONFIRMED);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                notificationCenter.onAllServicesAndViewsInitialized();
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertTrue(notifications.constructed().isEmpty());
            }
        }

        @Test
        void recognizesPreviouslyAcknowledgedPhaseAndLegacyCompletion() {
            Trade trade = addTrade(true);
            Trade completed = addTrade(false);
            setPhase(trade, Trade.Phase.DEPOSITS_CONFIRMED);
            setPhase(completed, Trade.Phase.PAYMENT_RECEIVED);
            setPayout(completed, Trade.PayoutState.PAYOUT_PUBLISHED);
            seenUpdates.put("NotificationCenter_DEPOSITS_PUBLISHED" + trade.getId(), true);
            seenUpdates.put("NotificationCenter_PAYMENT_RECEIVED" + completed.getId(), true);
            notificationCenter.onAllServicesAndViewsInitialized();
            assertFalse(notificationCenter.unreadPortfolioProperty().get());
        }

        @Test
        void viewingAcknowledgesOnlyThatTradeAndLeavesChatUnread() {
            Trade first = addTrade(true);
            Trade second = addTrade(false);
            setPhase(first, Trade.Phase.DEPOSITS_PUBLISHED);
            setPhase(second, Trade.Phase.DEPOSITS_PUBLISHED);
            first.getChatMessages().add(message(first, true));
            notificationCenter.onAllServicesAndViewsInitialized();
            BooleanBinding firstUnseen = notificationCenter.unseenTradeUpdateProperty(first.getId());
            BooleanBinding secondUnseen = notificationCenter.unseenTradeUpdateProperty(second.getId());
            try {
                assertTrue(firstUnseen.get());
                assertTrue(secondUnseen.get());
                viewTrade(first);
                assertFalse(firstUnseen.get());
                assertTrue(secondUnseen.get());
                viewTrade(second);
                assertFalse(secondUnseen.get());
                assertTrue(hasUnreadChat());
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                markRead(first);
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
                verify(preferences, times(1)).dontShowAgain("NotificationCenter_DEPOSITS_PUBLISHED" + first.getId(), true);
            } finally {
                firstUnseen.dispose();
                secondUnseen.dispose();
            }
        }

        @Test
        void dismissalLeavesTradeUnseenAndActionAcknowledgesTheTrade() {
            notificationCenter.onAllServicesAndViewsInitialized();
            Trade trade = addTrade(true);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
                Notification notification = notifications.constructed().get(0);
                verify(notification, never()).autoClose();
                notification.getIsHiddenProperty().set(true);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertTrue(seenUpdates.isEmpty());
                ArgumentCaptor<Runnable> action = ArgumentCaptor.forClass(Runnable.class);
                verify(notification).onAction(action.capture());
                action.getValue().run();
                verify(navigation).navigateToWithData(trade, MainView.class, PortfolioView.class, PendingTradesView.class);
                assertTrue(seenUpdates.get("NotificationCenter_DEPOSITS_PUBLISHED" + trade.getId()));
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
            }
        }

        @Test
        void payoutAloneNotifiesAfterPaymentNotificationWasSeen() {
            Trade trade = addTrade(true);
            when(trade.isBuyer()).thenReturn(false);
            when(trade.isSeller()).thenReturn(true);
            setPhase(trade, Trade.Phase.PAYMENT_SENT);
            seenUpdates.put("NotificationCenter_PAYMENT_SENT" + trade.getId(), true);
            notificationCenter.onAllServicesAndViewsInitialized();
            assertFalse(notificationCenter.unreadPortfolioProperty().get());
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPayout(trade, Trade.PayoutState.PAYOUT_PUBLISHED);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("notification.trade.completed"));
                setPayout(trade, Trade.PayoutState.PAYOUT_CONFIRMED);
                assertEquals(1, notifications.constructed().size());
                viewTrade(trade);
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
                assertTrue(seenUpdates.get("NotificationCenter_PAYOUT_PUBLISHED" + trade.getId()));
            }
        }

        @Test
        void viewedTradeAcknowledgesNewMilestonesWithoutToast() {
            Trade trade = addTrade(false);
            setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
            notificationCenter.onAllServicesAndViewsInitialized();
            viewTrade(trade);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
                setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
                assertTrue(notifications.constructed().isEmpty());
                assertTrue(seenUpdates.get("NotificationCenter_DEPOSITS_FINALIZED" + trade.getId()));
            }
        }

        @Test
        void paymentSentNotifiesWhileSelectedTradesChatHasFocus() {
            Trade trade = addTrade(false);
            when(trade.isBuyer()).thenReturn(false);
            when(trade.isSeller()).thenReturn(true);
            setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
            notificationCenter.onAllServicesAndViewsInitialized();
            viewTrade(trade);
            mainWindowFocused.set(false);
            notificationCenter.onChatFocusChanged(trade.getChatMessages(), true, tradeManager::requestPersistence);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.PAYMENT_SENT);
                assertEquals(1, notifications.constructed().size());
                Notification notification = notifications.constructed().get(0);
                verify(notification).message(Res.get("notification.trade.paymentSent"));
                ArgumentCaptor<BooleanSupplier> guard = ArgumentCaptor.forClass(BooleanSupplier.class);
                verify(notification).onlyShowIf(guard.capture());
                assertTrue(guard.getValue().getAsBoolean());
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertFalse(seenUpdates.containsKey("NotificationCenter_PAYMENT_SENT" + trade.getId()));

                notificationCenter.onChatFocusChanged(trade.getChatMessages(), false, tradeManager::requestPersistence);
                mainWindowFocused.set(true);
                verify(notification, never()).hide();
                assertTrue(guard.getValue().getAsBoolean());
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                // content input keeps the open notification, selecting its trade acknowledges it
                mousePressedHandler.handle(mock(MouseEvent.class));
                keyPressedHandler.handle(mock(KeyEvent.class));
                verify(notification, never()).hide();
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                viewTrade(trade);
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
                assertTrue(seenUpdates.get("NotificationCenter_PAYMENT_SENT" + trade.getId()));
                verify(notification).hide();
                assertFalse(guard.getValue().getAsBoolean());
            }
        }

        @Test
        void notificationInputDoesNotAcknowledgeTheTradeBehindIt() {
            Trade trade = addTrade(false);
            when(trade.isBuyer()).thenReturn(false);
            when(trade.isSeller()).thenReturn(true);
            setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
            notificationCenter.onAllServicesAndViewsInitialized();
            viewTrade(trade);
            mainWindowFocused.set(false);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.PAYMENT_SENT);
                notifications.constructed().get(0).getIsHiddenProperty().set(true); // closing leaves the trade unseen
                mainWindowFocused.set(true);
                StackPane card = mock(StackPane.class);
                ObservableMap<Object, Object> properties = FXCollections.observableHashMap();
                properties.put(Notification.class, true);
                when(card.getProperties()).thenReturn(properties);
                when(card.hasProperties()).thenReturn(true);
                Node button = mock(Pane.class);
                when(button.getParent()).thenReturn(card);
                MouseEvent click = mock(MouseEvent.class);
                when(click.getTarget()).thenReturn(button);
                KeyEvent key = mock(KeyEvent.class);
                when(key.getTarget()).thenReturn(button);
                mousePressedHandler.handle(click);
                keyPressedHandler.handle(key);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertFalse(seenUpdates.containsKey("NotificationCenter_PAYMENT_SENT" + trade.getId()));
                mousePressedHandler.handle(mock(MouseEvent.class));
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
            }
        }

        @Test
        void regainingWindowFocusKeepsPaymentNotificationsOpen() {
            Trade trade = addTrade(false);
            when(trade.isBuyer()).thenReturn(false);
            when(trade.isSeller()).thenReturn(true);
            setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
            notificationCenter.onAllServicesAndViewsInitialized();
            viewTrade(trade);
            mainWindowFocused.set(false);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.PAYMENT_SENT);
                Notification paymentSent = notifications.constructed().get(0);
                mainWindowFocused.set(true);
                verify(paymentSent, never()).hide();
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertFalse(seenUpdates.containsKey("NotificationCenter_PAYMENT_SENT" + trade.getId()));

                mainWindowFocused.set(false);
                setPayout(trade, Trade.PayoutState.PAYOUT_PUBLISHED);
                Notification paymentReceived = notifications.constructed().get(1);
                mainWindowFocused.set(true);
                verify(paymentReceived, never()).hide();
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertFalse(seenUpdates.containsKey("NotificationCenter_PAYOUT_PUBLISHED" + trade.getId()));
            }
        }

        @Test
        void notificationActionAcknowledgesAnAlreadySelectedTradeWithoutWindowFocus() {
            Trade trade = addTrade(false);
            when(trade.isBuyer()).thenReturn(false);
            when(trade.isSeller()).thenReturn(true);
            setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
            notificationCenter.onAllServicesAndViewsInitialized();
            viewTrade(trade);
            mainWindowFocused.set(false);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.PAYMENT_SENT);
                Notification notification = notifications.constructed().get(0);
                ArgumentCaptor<Runnable> action = ArgumentCaptor.forClass(Runnable.class);
                verify(notification).onAction(action.capture());
                action.getValue().run();
                verify(navigation).navigateToWithData(trade, MainView.class, PortfolioView.class, PendingTradesView.class);
                verify(notification).hide();
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
                assertTrue(seenUpdates.get("NotificationCenter_PAYMENT_SENT" + trade.getId()));
            }
        }

        @Test
        void queuedContentInputRechecksWindowFocusBeforeAcknowledging() {
            Trade trade = addTrade(true);
            setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
            mainWindowFocused.set(false);
            notificationCenter.onAllServicesAndViewsInitialized();
            viewTrade(trade);
            assertTrue(notificationCenter.unreadPortfolioProperty().get());
            assertTrue(seenUpdates.isEmpty());
            List<Runnable> updates = captureUpdates();
            mainWindowFocused.set(true);
            keyPressedHandler.handle(mock(KeyEvent.class));
            mainWindowFocused.set(false);
            UserThread.setExecutor(Runnable::run);
            updates.forEach(Runnable::run);
            assertTrue(notificationCenter.unreadPortfolioProperty().get());
            assertTrue(seenUpdates.isEmpty());
            mainWindowFocused.set(true);
            assertTrue(notificationCenter.unreadPortfolioProperty().get());
            keyPressedHandler.handle(mock(KeyEvent.class));
            assertFalse(notificationCenter.unreadPortfolioProperty().get());
        }

        @Test
        void cachedSelectionOutsidePendingTradesDoesNotAcknowledge() {
            Trade trade = addTrade(true);
            setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
            notificationCenter.onAllServicesAndViewsInitialized();
            notificationCenter.setViewedTradeId(trade.getId());
            assertTrue(notificationCenter.unreadPortfolioProperty().get());
            assertTrue(seenUpdates.isEmpty());
            viewTrade(trade);
            notificationCenter.setViewedTradeId(null);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertEquals(1, notifications.constructed().size());
            }
        }

        @Test
        void removingTradeDiscardsItsToastDotAndSubscriptions() {
            notificationCenter.onAllServicesAndViewsInitialized();
            Trade trade = addTrade(true);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
                Notification notification = notifications.constructed().get(0);
                ArgumentCaptor<BooleanSupplier> guard = ArgumentCaptor.forClass(BooleanSupplier.class);
                verify(notification).onlyShowIf(guard.capture());
                assertTrue(guard.getValue().getAsBoolean());
                trades.remove(trade);
                verify(notification).hide();
                assertFalse(guard.getValue().getAsBoolean());
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
                setPayout(trade, Trade.PayoutState.PAYOUT_PUBLISHED);
                assertEquals(1, notifications.constructed().size());
            }
        }

        @Test
        void newerMilestoneAndViewingInvalidateQueuedToasts() {
            notificationCenter.onAllServicesAndViewsInitialized();
            Trade trade = addTrade(true);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
                Notification first = notifications.constructed().get(0);
                ArgumentCaptor<BooleanSupplier> firstGuard = ArgumentCaptor.forClass(BooleanSupplier.class);
                verify(first).onlyShowIf(firstGuard.capture());
                setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
                verify(first).hide();
                assertFalse(firstGuard.getValue().getAsBoolean());
                Notification second = notifications.constructed().get(1);
                verify(second).message(Res.get("notification.trade.finalized", Trade.NUM_BLOCKS_DEPOSITS_FINALIZED));
                ArgumentCaptor<BooleanSupplier> secondGuard = ArgumentCaptor.forClass(BooleanSupplier.class);
                verify(second).onlyShowIf(secondGuard.capture());
                assertTrue(secondGuard.getValue().getAsBoolean());
                viewTrade(trade);
                assertFalse(secondGuard.getValue().getAsBoolean());
                verify(second).hide();
            }
        }

        @Test
        void ignoresCompletedAndUnpublishedTradesAndArbitratorPaymentMilestones() {
            Trade arbitrator = addTrade(true);
            when(arbitrator.isArbitrator()).thenReturn(true);
            setPhase(arbitrator, Trade.Phase.DEPOSITS_FINALIZED);
            Trade completed = addTrade(true);
            when(completed.isCompleted()).thenReturn(true);
            setPhase(completed, Trade.Phase.PAYMENT_RECEIVED);
            setPayout(completed, Trade.PayoutState.PAYOUT_PUBLISHED);
            addTrade(true);
            notificationCenter.onAllServicesAndViewsInitialized();
            assertFalse(notificationCenter.unreadPortfolioProperty().get());
        }

        @Test
        void arbitratorCompletionFollowsPhaseChangesAndSurvivesAutomaticRemoval() {
            Trade trade = addTrade(false);
            when(trade.isArbitrator()).thenReturn(true);
            when(trade.isBuyer()).thenReturn(false);
            when(navigation.getCurrentPath()).thenReturn(ViewPath.to(MainView.class));
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
                setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
                setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
                setPhase(trade, Trade.Phase.PAYMENT_SENT);
                setPayout(trade, Trade.PayoutState.PAYOUT_PUBLISHED);
                assertTrue(notifications.constructed().isEmpty());
                setPhase(trade, Trade.Phase.PAYMENT_RECEIVED);
                assertEquals(1, notifications.constructed().size());
                Notification notification = notifications.constructed().get(0);
                verify(notification).message(Res.get("notification.trade.completed"));
                verify(notification).show();
                verify(notification, never()).autoClose();
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
                when(trade.isCompleted()).thenReturn(true);
                trades.remove(trade);
                verify(notification, never()).hide();
                ArgumentCaptor<Runnable> close = ArgumentCaptor.forClass(Runnable.class);
                verify(notification).onClose(close.capture());
                close.getValue().run();
                assertTrue(seenUpdates.get("NotificationCenter_PAYMENT_RECEIVED" + trade.getId()));
            }
        }

        @Test
        void arbitratorAlreadyCompletedBeforePhaseChangeDoesNotGainANewAlert() {
            Trade trade = addTrade(false);
            when(trade.isArbitrator()).thenReturn(true);
            when(navigation.getCurrentPath()).thenReturn(ViewPath.to(MainView.class));
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPayout(trade, Trade.PayoutState.PAYOUT_PUBLISHED);
                when(trade.isCompleted()).thenReturn(true);
                setPhase(trade, Trade.Phase.PAYMENT_RECEIVED);
                trades.remove(trade);
                assertTrue(notifications.constructed().isEmpty());
            }
        }

        @Test
        void arbitratorCompletionKeepsInitialPhaseAndSeenPreferenceBehavior() {
            Trade trade = addTrade(false);
            when(trade.isArbitrator()).thenReturn(true);
            when(navigation.getCurrentPath()).thenReturn(ViewPath.to(MainView.class));
            setPhase(trade, Trade.Phase.PAYMENT_RECEIVED);
            setPayout(trade, Trade.PayoutState.PAYOUT_PUBLISHED);
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                notificationCenter.onAllServicesAndViewsInitialized();
                assertEquals(1, notifications.constructed().size());
                Notification notification = notifications.constructed().get(0);
                verify(notification).actionButtonTextWithGoTo("portfolio.tab.pendingTrades");
                ArgumentCaptor<Runnable> action = ArgumentCaptor.forClass(Runnable.class);
                verify(notification).onAction(action.capture());
                action.getValue().run();
                verify(navigation).navigateToWithData(trade, MainView.class, PortfolioView.class, PendingTradesView.class);
                assertTrue(seenUpdates.get("NotificationCenter_PAYMENT_RECEIVED" + trade.getId()));
                trades.remove(trade);
                trades.add(trade);
                assertEquals(1, notifications.constructed().size());
            }
        }

        @Test
        void preferenceResetRestoresDotsWithoutReplayingToasts() {
            Trade trade = addTrade(true);
            when(trade.isBuyer()).thenReturn(false);
            when(trade.isSeller()).thenReturn(true);
            setPhase(trade, Trade.Phase.DEPOSITS_CONFIRMED);
            seenUpdates.put("NotificationCenter_DEPOSITS_PUBLISHED" + trade.getId(), true);
            notificationCenter.onAllServicesAndViewsInitialized();
            assertFalse(notificationCenter.unreadPortfolioProperty().get());
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                seenUpdates.clear();
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertTrue(notifications.constructed().isEmpty());
                setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
                setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
                assertTrue(notifications.constructed().isEmpty());
                setPhase(trade, Trade.Phase.PAYMENT_SENT);
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("notification.trade.paymentSent"));
            }
        }

        @Test
        void queuedPreferenceResetDoesNotSuppressANewerMilestone() {
            Trade trade = addTrade(true);
            setPhase(trade, Trade.Phase.DEPOSITS_CONFIRMED);
            seenUpdates.put("NotificationCenter_DEPOSITS_PUBLISHED" + trade.getId(), true);
            notificationCenter.onAllServicesAndViewsInitialized();
            List<Runnable> updates = captureUpdates();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                seenUpdates.clear();
                setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
                drainUpdates(updates);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("notification.trade.unlocked"));
            }
        }

        @Test
        void queuedTradeUpdatesUseLatestStateAndIgnoreRemovedTrades() {
            notificationCenter.onAllServicesAndViewsInitialized();
            Trade trade = addTrade(false);
            List<Runnable> updates = captureUpdates();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
                setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
                drainUpdates(updates);
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("notification.trade.finalized", Trade.NUM_BLOCKS_DEPOSITS_FINALIZED));
                setPayout(trade, Trade.PayoutState.PAYOUT_PUBLISHED);
                trades.remove(trade);
                drainUpdates(updates);
                assertEquals(1, notifications.constructed().size());
                assertFalse(notificationCenter.unreadPortfolioProperty().get());
            }
        }

        @Test
        void startupSuppressionSurvivesQueuedCallbacksAndNextConfirmation() {
            Trade trade = addTrade(true);
            setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
            List<Runnable> updates = captureUpdates();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                notificationCenter.onAllServicesAndViewsInitialized();
                drainUpdates(updates);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                setPhase(trade, Trade.Phase.DEPOSITS_CONFIRMED);
                drainUpdates(updates);
                assertTrue(notifications.constructed().isEmpty());
                setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
                drainUpdates(updates);
                assertEquals(1, notifications.constructed().size());
            }
        }

        @Test
        void sellerReceivesPaymentMilestoneWhileChatRemainsSeparate() {
            Trade trade = addTrade(false);
            when(trade.isBuyer()).thenReturn(false);
            when(trade.isSeller()).thenReturn(true);
            setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
            seenUpdates.put("NotificationCenter_DEPOSITS_PUBLISHED" + trade.getId(), true);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.PAYMENT_SENT);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertFalse(hasUnreadChat());
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("notification.trade.paymentSent"));
            }
        }

        @Test
        void restoringAnExistingTradeKeepsItsDotWithoutReplayingTheOldMilestone() {
            Trade trade = addTrade(true);
            trades.remove(trade);
            setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
            notificationCenter.onAllServicesAndViewsInitialized();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                trades.add(trade);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                setPhase(trade, Trade.Phase.DEPOSITS_CONFIRMED);
                assertTrue(notifications.constructed().isEmpty());
                setPhase(trade, Trade.Phase.DEPOSITS_FINALIZED);
                assertEquals(1, notifications.constructed().size());
            }
        }

        @Test
        void tradeActivityDuringStartupNotifiesWhileRestoredActivityKeepsItsDot() {
            Trade restored = addTrade(false);
            Trade active = addTrade(false);
            Trade disputed = addTrade(true);
            when(disputed.isBuyer()).thenReturn(false);
            for (Trade trade : List.of(restored, active, disputed)) {
                when(trade.isCancelPermitted()).thenReturn(true);
                when(trade.isDepositsUnlocked()).thenReturn(true);
                when(trade.getReservedAmount()).thenReturn(BigInteger.ZERO);
                setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
            }
            restored.getTradePeer().setCancelState(TradePeer.CancelState.REQUESTED);
            disputed.getTradePeer().setCancelState(TradePeer.CancelState.REQUESTED);
            notificationCenter.onTradesRestored();
            assertFalse(notificationCenter.unreadPortfolioProperty().get());
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                active.getTradePeer().setCancelState(TradePeer.CancelState.REQUESTED);
                when(disputed.isCancelPermitted()).thenReturn(false); // its older milestone does not notify instead
                Trade moved = addTrade(true); // a trade moved to the open trades is not new activity
                setPhase(moved, Trade.Phase.DEPOSITS_PUBLISHED);
                notificationCenter.onAllServicesAndViewsInitialized();
                assertEquals(1, notifications.constructed().size());
                ArgumentCaptor<Runnable> action = ArgumentCaptor.forClass(Runnable.class);
                verify(notifications.constructed().get(0)).onAction(action.capture());
                action.getValue().run();
                verify(navigation).navigateToWithData(active, MainView.class, PortfolioView.class, PendingTradesView.class);
                for (Trade trade : List.of(restored, disputed, moved)) assertTrue(notificationCenter.unseenTradeUpdateProperty(trade.getId()).get());

                // later activity of a restored trade still notifies
                setPayout(restored, Trade.PayoutState.PAYOUT_PUBLISHED);
                assertEquals(2, notifications.constructed().size());
            }
        }

        @Test
        void makerAcceptanceSurvivesDepositsConfirmingBeforeQueuedUpdatesRun() {
            notificationCenter.onAllServicesAndViewsInitialized();
            Trade trade = addTrade(true);
            List<Runnable> updates = captureUpdates();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
                setPhase(trade, Trade.Phase.DEPOSITS_CONFIRMED);
                drainUpdates(updates);
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("notification.trade.accepted", Res.get("shared.seller")));
            }
        }

        @Test
        void newTradeStillNotifiesIfItAdvancesBeforeSubscriptionsAttach() {
            notificationCenter.onAllServicesAndViewsInitialized();
            List<Runnable> updates = captureUpdates();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                Trade trade = addTrade(true);
                setPhase(trade, Trade.Phase.DEPOSITS_PUBLISHED);
                drainUpdates(updates);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("notification.trade.accepted", Res.get("shared.seller")));
            }
        }

        @Test
        void startupRestoreDoesNotSuppressAMilestoneReachedBeforeItRuns() {
            Trade trade = addTrade(true);
            setPhase(trade, Trade.Phase.DEPOSITS_CONFIRMED);
            List<Runnable> updates = captureUpdates();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                notificationCenter.onAllServicesAndViewsInitialized();
                // the trade state advances before its queued phase update and the restore refresh run
                when(trade.getPhase()).thenReturn(Trade.Phase.DEPOSITS_UNLOCKED);
                drainUpdates(updates);
                assertTrue(notifications.constructed().isEmpty());
                setPhase(trade, Trade.Phase.DEPOSITS_UNLOCKED);
                drainUpdates(updates);
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("notification.trade.unlocked"));
            }
        }

        @Test
        void startupRestoreDoesNotReplayPublishedPayoutAfterPhaseAdvances() {
            Trade trade = addTrade(true);
            setPhase(trade, Trade.Phase.PAYMENT_SENT);
            setPayout(trade, Trade.PayoutState.PAYOUT_PUBLISHED);
            List<Runnable> updates = captureUpdates();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                notificationCenter.onAllServicesAndViewsInitialized();
                // the phase advances before its property update, but the payout was already published
                when(trade.getPhase()).thenReturn(Trade.Phase.PAYMENT_RECEIVED);
                drainUpdates(updates);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertTrue(notifications.constructed().isEmpty());
                setPhase(trade, Trade.Phase.PAYMENT_RECEIVED);
                drainUpdates(updates);
                assertTrue(notifications.constructed().isEmpty());
                setPayout(trade, Trade.PayoutState.PAYOUT_CONFIRMED);
                drainUpdates(updates);
                assertTrue(notificationCenter.unreadPortfolioProperty().get());
                assertTrue(notifications.constructed().isEmpty());
            }
        }

        @Test
        void startupRestoreDoesNotSuppressAPayoutPublishedBeforeItRuns() {
            Trade trade = addTrade(true);
            setPhase(trade, Trade.Phase.PAYMENT_SENT);
            List<Runnable> updates = captureUpdates();
            try (MockedConstruction<Notification> notifications = mockNotifications()) {
                notificationCenter.onAllServicesAndViewsInitialized();
                // the payout advances before its queued property update and the restore refresh run
                when(trade.isPayoutPublished()).thenReturn(true);
                drainUpdates(updates);
                assertTrue(notifications.constructed().isEmpty());
                setPayout(trade, Trade.PayoutState.PAYOUT_PUBLISHED);
                drainUpdates(updates);
                assertEquals(1, notifications.constructed().size());
                verify(notifications.constructed().get(0)).message(Res.get("notification.trade.completed"));
                setPayout(trade, Trade.PayoutState.PAYOUT_CONFIRMED);
                drainUpdates(updates);
                assertEquals(1, notifications.constructed().size());
            }
        }

        private void drainUpdates(List<Runnable> updates) {
            while (!updates.isEmpty()) updates.remove(0).run();
        }

        private void setPhase(Trade trade, Trade.Phase phase) {
            ((ObjectProperty<Trade.Phase>) trade.statePhaseProperty()).set(phase);
        }

        private void setPayout(Trade trade, Trade.PayoutState payout) {
            ((ObjectProperty<Trade.PayoutState>) trade.payoutStateProperty()).set(payout);
        }

        private void viewTrade(Trade trade) {
            when(navigation.getCurrentPath()).thenReturn(ViewPath.to(MainView.class, PortfolioView.class, PendingTradesView.class));
            notificationCenter.setViewedTradeId(trade.getId());
        }

        private MockedConstruction<Notification> mockNotifications() {
            return mockConstruction(Notification.class, withSettings().defaultAnswer(RETURNS_SELF), (notification, context) -> {
                when(notification.getIsHiddenProperty()).thenReturn(new SimpleBooleanProperty());
                when(notification.isHasBeenDisplayed()).thenReturn(true);
                when(notification.isDisplayed()).thenReturn(true);
            });
        }

        private void sendMessage(ChatMessage message) {
            notificationService.sendNotification(NotificationMessage.newBuilder()
                    .setType(NotificationMessage.NotificationType.CHAT_MESSAGE)
                    .setChatMessage(protobuf.ChatMessage.newBuilder().setType(protobuf.SupportType.valueOf(message.getSupportType().name()))
                            .setTradeId(message.getTradeId()).setTraderId(message.getTraderId()).setUid(message.getUid())).build());
        }

        private Trade addTrade(boolean maker) {
            Trade trade = mock(Trade.class);
            when(trade.hasValidDepositAmounts()).thenReturn(true);
            when(trade.getId()).thenReturn("trade-" + nextTradeId++);
            when(trade.isMaker()).thenReturn(maker);
            when(trade.getChatMessages()).thenReturn(FXCollections.observableArrayList());
            SimpleObjectProperty<Trade.Phase> phase = new SimpleObjectProperty<>(Trade.Phase.INIT);
            SimpleObjectProperty<Trade.PayoutState> payout = new SimpleObjectProperty<>(Trade.PayoutState.PAYOUT_UNPUBLISHED);
            when(trade.statePhaseProperty()).thenReturn(phase);
            when(trade.payoutStateProperty()).thenReturn(payout);
            when(trade.getPhase()).thenAnswer(invocation -> phase.get());
            when(trade.isDepositsPublished()).thenAnswer(invocation -> phase.get().ordinal() >= Trade.Phase.DEPOSITS_PUBLISHED.ordinal());
            when(trade.getNumDepositConfirmations()).thenAnswer(invocation ->
                    phase.get().ordinal() >= Trade.Phase.DEPOSITS_FINALIZED.ordinal() ? (long) Trade.NUM_BLOCKS_DEPOSITS_FINALIZED : 0L);
            when(trade.isPayoutPublished()).thenAnswer(invocation -> payout.get().ordinal() >= Trade.PayoutState.PAYOUT_PUBLISHED.ordinal());
            when(trade.isBuyer()).thenReturn(true);
            when(trade.disputeStateProperty()).thenReturn(new SimpleObjectProperty<>(Trade.DisputeState.NO_DISPUTE));
            when(trade.getSelf()).thenReturn(new TradePeer());
            when(trade.getTradePeer()).thenReturn(new TradePeer());
            when(tradeManager.getOpenTrade(trade.getId())).thenReturn(Optional.of(trade));
            trades.add(trade);
            return trade;
        }

        private ChatMessage message(Trade trade, boolean incoming) {
            return new ChatMessage(SupportType.TRADE, trade.getId(), 0,
                    incoming ? trade.isMaker() : !trade.isMaker(), "Peer message", new NodeAddress("peer:9999"));
        }

        private Dispute addDispute(Trade trade, boolean agent) {
            Dispute dispute = new Dispute(0L, trade.getId(), 0, true, true, true, null, 0L, 0L,
                    null, null, null, null, "", null, null, null, null, null, false, SupportType.ARBITRATION);
            when(arbitrationManager.isAgent(dispute)).thenReturn(agent);
            when(arbitrationManager.findDispute(trade.getId(), 0)).thenReturn(Optional.of(dispute));
            disputes.add(dispute);
            return dispute;
        }

        private ChatMessage supportMessage(Dispute dispute, boolean senderIsTrader) {
            return new ChatMessage(SupportType.ARBITRATION, dispute.getTradeId(), dispute.getTraderId(),
                    senderIsTrader, "Private support message", new NodeAddress("peer:9999"));
        }

        private void markRead(Trade trade) {
            trade.getChatMessages().forEach(message -> message.setWasDisplayed(true));
            notificationCenter.onChatFocusChanged(trade.getChatMessages(), true, tradeManager::requestPersistence);
            notificationCenter.onChatFocusChanged(trade.getChatMessages(), false, tradeManager::requestPersistence);
        }

        private boolean hasUnreadChat() {
            return notificationCenter.unreadTradeChatProperty().get();
        }
    }

    // capture dispatches from the test thread only; timer threads keep running theirs directly
    private static List<Runnable> captureUpdates() {
        Thread testThread = Thread.currentThread();
        List<Runnable> updates = new ArrayList<>();
        UserThread.setExecutor(update -> {
            if (Thread.currentThread() == testThread) updates.add(update);
            else update.run();
        });
        return updates;
    }

    private static class A extends Overlay<A> {
    }

    private static class B extends Overlay<A> {
    }

    private static class C extends TabbedOverlay<C> {
    }

    private static class D<T> extends Overlay<D<T>> {
    }
}
