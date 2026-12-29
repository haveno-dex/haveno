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

package haveno.desktop.main;

import com.google.inject.Inject;
import com.jfoenix.controls.JFXBadge;
import com.jfoenix.controls.JFXComboBox;
import haveno.common.HavenoException;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.common.util.Tuple2;
import haveno.common.util.Utilities;
import haveno.core.api.model.XmrBalanceInfo;
import haveno.core.app.WalletAppSetup.XmrSplashStatus;
import haveno.core.locale.GlobalSettings;
import haveno.core.locale.LanguageUtil;
import haveno.core.locale.Res;
import haveno.core.provider.price.MarketPrice;
import haveno.core.user.Preferences;
import haveno.desktop.Navigation;
import haveno.desktop.app.HavenoApp;
import haveno.desktop.common.view.CachingViewLoader;
import haveno.desktop.common.view.FxmlView;
import haveno.desktop.common.view.InitializableView;
import haveno.desktop.common.view.View;
import haveno.desktop.common.view.ViewLoader;
import haveno.desktop.components.AutoTooltipButton;
import haveno.desktop.components.AutoTooltipLabel;
import haveno.desktop.components.AutoTooltipToggleButton;
import haveno.desktop.components.BusyAnimation;
import haveno.desktop.components.TooltipUtil;
import haveno.desktop.main.account.AccountView;
import haveno.desktop.main.funds.FundsView;
import haveno.desktop.main.funds.deposit.DepositView;
import haveno.desktop.main.funds.transactions.TransactionsView;
import haveno.desktop.main.market.MarketView;
import haveno.desktop.main.market.offerbook.OfferBookChartView;
import haveno.desktop.main.offer.BuyOfferView;
import haveno.desktop.main.offer.SellOfferView;
import haveno.desktop.main.overlays.popups.Popup;
import haveno.desktop.main.overlays.windows.TorNetworkSettingsWindow;
import haveno.desktop.main.portfolio.PortfolioView;
import haveno.desktop.main.portfolio.openoffer.OpenOffersView;
import haveno.desktop.main.portfolio.pendingtrades.PendingTradesView;
import haveno.desktop.main.settings.SettingsView;
import haveno.desktop.main.shared.PriceFeedComboBoxItem;
import haveno.desktop.main.support.SupportView;
import haveno.desktop.util.Accessibility;
import haveno.desktop.util.DisplayUtils;
import haveno.desktop.util.GUIUtil;
import haveno.desktop.util.Transitions;
import java.awt.Taskbar;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyLongProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.beans.value.ChangeListener;
import javafx.collections.ListChangeListener;
import javafx.css.PseudoClass;
import javafx.event.EventTarget;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.geometry.NodeOrientation;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Separator;
import javafx.scene.control.SkinBase;
import javafx.scene.control.TabPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.control.skin.ComboBoxListViewSkin;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.AnchorPane;
import static javafx.scene.layout.AnchorPane.setBottomAnchor;
import static javafx.scene.layout.AnchorPane.setLeftAnchor;
import static javafx.scene.layout.AnchorPane.setRightAnchor;
import static javafx.scene.layout.AnchorPane.setTopAnchor;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.scene.text.TextAlignment;
import javafx.stage.PopupWindow;
import javafx.util.Duration;
import javax.annotation.Nullable;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.NotNull;

@FxmlView
@Slf4j
public class MainView extends InitializableView<StackPane, MainViewModel>  {
    // If after 30 sec we have not got connected we show "open network settings" button
    private final static int SHOW_TOR_SETTINGS_DELAY_SEC = 90;
    @Setter
    private Runnable onApplicationStartedHandler;
    private static Transitions transitions;
    private static StackPane rootContainer;
    private final ViewLoader viewLoader;
    private final Navigation navigation;
    private final ToggleGroup navButtons = new ToggleGroup();
    private ChangeListener<String> walletServiceErrorMsgListener;
    private ChangeListener<XmrSplashStatus> xmrSplashStatusListener;
    private ChangeListener<String> splashP2PNetworkErrorMsgListener;
    private ChangeListener<String> splashP2PNetworkIconIdListener;
    private ChangeListener<Boolean> splashP2PNetworkVisibleListener;
    private BusyAnimation splashP2PNetworkBusyAnimation;
    private Label splashP2PNetworkLabel;
    private Popup p2PNetworkWarnMsgPopup;
    private String lastP2PNetworkWarnMsg;
    private long lastP2PNetworkWarnMsgPopupTime;
    private static final long P2P_NETWORK_WARN_MSG_POPUP_THROTTLE_MS = 10 * 60 * 1000;
    private final TorNetworkSettingsWindow torNetworkSettingsWindow;
    private final Preferences preferences;
    private static final int networkIconSize = 20;
    private static final double STARTUP_STATUS_WIDTH = 340; // as wide as the login field
    @Getter
    private Region startupStatusContent;
    @Setter
    private Consumer<Runnable> startupOverlayFader;

    public static StackPane getRootContainer() {
        return MainView.rootContainer;
    }

    public static void blurLight() {
        transitions.blur(MainView.rootContainer, Transitions.DEFAULT_DURATION, -0.6, false, 15);
    }

    public static void blurUltraLight() {
        transitions.blur(MainView.rootContainer, Transitions.DEFAULT_DURATION, -0.6, false, 15);
    }

    public static void darken() {
        transitions.darken(MainView.rootContainer, Transitions.DEFAULT_DURATION, false);
    }

    public static void removeEffect() {
        transitions.removeEffect(MainView.rootContainer);
    }

    @Inject
    public MainView(MainViewModel model,
                    CachingViewLoader viewLoader,
                    Navigation navigation,
                    Transitions transitions,
                    TorNetworkSettingsWindow torNetworkSettingsWindow,
                    Preferences preferences) {
        super(model);
        this.viewLoader = viewLoader;
        this.navigation = navigation;
        MainView.transitions = transitions;
        this.torNetworkSettingsWindow = torNetworkSettingsWindow;
        this.preferences = preferences;
    }

    @Override
    protected void initialize() {
        MainView.rootContainer = root;
        if (LanguageUtil.isDefaultLanguageRTL())
            MainView.rootContainer.setNodeOrientation(NodeOrientation.RIGHT_TO_LEFT);

        ToggleButton marketButton = new NavButton(MarketView.class, Res.get("mainView.menu.market"));
        ToggleButton buyButton = new NavButton(BuyOfferView.class, Res.get("mainView.menu.buyXmr"));
        ToggleButton sellButton = new NavButton(SellOfferView.class, Res.get("mainView.menu.sellXmr"));
        ToggleButton portfolioButton = new NavButton(PortfolioView.class, Res.get("mainView.menu.portfolio"));
        ToggleButton fundsButton = new NavButton(FundsView.class, Res.get("mainView.menu.funds"));

        ToggleButton supportButton = new SecondaryNavButton(SupportView.class, Res.get("mainView.menu.support"), "image-support");
        ToggleButton accountButton = new SecondaryNavButton(AccountView.class, Res.get("mainView.menu.account"), "image-account");
        ToggleButton settingsButton = new SecondaryNavButton(SettingsView.class, Res.get("mainView.menu.settings"), "image-settings");

        StackPane portfolioButtonWithBadge = createNotificationButton(portfolioButton, model.getUnreadPortfolio(),
                Res.get("notification.trade.unreadUpdates"), model.getOpenTradeCount());
        StackPane supportButtonWithDot = createNotificationButton(supportButton, model.getShowOpenSupportTicketsNotification(),
                Res.get("notification.chat.unreadSupportTickets"), null);
        JFXBadge settingsButtonWithBadge = new JFXBadge(settingsButton);
        model.getUnreadTradeCount().addListener((observable, oldValue, newValue) -> updateDockBadge());
        model.getNumOpenSupportTickets().addListener((observable, oldValue, newValue) -> updateDockBadge());

        root.sceneProperty().addListener((observable, oldValue, newValue) -> {
            if (newValue != null) {
                newValue.addEventHandler(KeyEvent.KEY_RELEASED, keyEvent -> {
                    if (Utilities.isAltOrCtrlPressed(KeyCode.DIGIT1, keyEvent)) {
                        marketButton.fire();
                    } else if (Utilities.isAltOrCtrlPressed(KeyCode.DIGIT2, keyEvent)) {
                        buyButton.fire();
                    } else if (Utilities.isAltOrCtrlPressed(KeyCode.DIGIT3, keyEvent)) {
                        sellButton.fire();
                    } else if (Utilities.isAltOrCtrlPressed(KeyCode.DIGIT4, keyEvent)) {
                        portfolioButton.fire();
                    } else if (Utilities.isAltOrCtrlPressed(KeyCode.DIGIT5, keyEvent)) {
                        fundsButton.fire();
                    } else if (Utilities.isAltOrCtrlPressed(KeyCode.DIGIT6, keyEvent)) {
                        supportButton.fire();
                    } else if (Utilities.isAltOrCtrlPressed(KeyCode.DIGIT8, keyEvent)) {
                        accountButton.fire();
                    } else if (Utilities.isAltOrCtrlPressed(KeyCode.DIGIT7, keyEvent)) {
                        settingsButton.fire();
                    }
                });
            }
        });


        Tuple2<ComboBox<PriceFeedComboBoxItem>, VBox> marketPriceBox = getMarketPriceBox();

        Tuple2<Label, VBox> availableBalanceBox = getBalanceBox(Res.get("mainView.balance.available"),
                model.getAvailableBalance(),
                () -> navigation.navigateTo(MainView.class, FundsView.class, DepositView.class));
        availableBalanceBox.first.setTooltip(getBalanceTooltip(Res.get("mainView.balance.available"),
                model.getAvailableBalance(), XmrBalanceInfo::getAvailableBalance));

        // reserved funds are held by open offers or open trades, so go to their holder
        Tuple2<Label, VBox> reservedBalanceBox = getBalanceBox(Res.get("mainView.balance.reserved.short"),
                model.getReservedBalance(),
                () -> navigation.navigateTo(MainView.class, PortfolioView.class,
                        model.hasOpenOffers() ? OpenOffersView.class : PendingTradesView.class));
        reservedBalanceBox.first.setTooltip(getBalanceTooltip(Res.get("mainView.balance.reserved"),
                model.getReservedBalance(), XmrBalanceInfo::getReservedBalance));

        Tuple2<Label, VBox> pendingBalanceBox = getBalanceBox(Res.get("mainView.balance.pending.short"),
                model.getPendingBalance(),
                () -> navigation.navigateTo(MainView.class, FundsView.class, TransactionsView.class));
        pendingBalanceBox.first.setTooltip(getBalanceTooltip(Res.get("mainView.balance.pending"),
                model.getPendingBalance(), XmrBalanceInfo::getPendingBalance));

        // add spacer to center the nav buttons when window is small
        Region rightSpacer = new Region();
        HBox.setHgrow(rightSpacer, Priority.SOMETIMES);

        HBox primaryNav = new HBox(getLogoPane(), marketButton, getNavigationSpacer(), buyButton, getNavigationSpacer(),
                sellButton, getNavigationSpacer(), portfolioButtonWithBadge, getNavigationSpacer(), fundsButton, rightSpacer);

        primaryNav.setAlignment(Pos.CENTER_LEFT);
        primaryNav.getStyleClass().add("nav-primary");
        HBox.setHgrow(primaryNav, Priority.SOMETIMES);

        // spare width goes to the tabs before the logo and the spacer
        for (Node tab : List.of(marketButton, buyButton, sellButton, portfolioButtonWithBadge, fundsButton)) {
            HBox.setHgrow(tab, Priority.ALWAYS);
        }

        HBox priceAndBalance = new HBox(marketPriceBox.second, getNavigationSeparator(), availableBalanceBox.second,
                getNavigationSeparator(), pendingBalanceBox.second, getNavigationSeparator(), reservedBalanceBox.second) {
            // spare width adds up to 6 px of left padding
            @Override
            protected double computeMaxWidth(double height) {
                return prefWidth(height) + 6;
            }
        };

        priceAndBalance.setAlignment(Pos.CENTER_RIGHT);
        priceAndBalance.setSpacing(12);
        priceAndBalance.getStyleClass().add("nav-price-balance");
        HBox.setHgrow(priceAndBalance, Priority.ALWAYS);

        HBox navPane = new HBox(primaryNav, priceAndBalance) {{
            setLeftAnchor(this, 15d);
            setRightAnchor(this, 15d);
            setTopAnchor(this, 12d);
            setMinHeight(56);
            setPrefHeight(56);
            getStyleClass().add("top-navigation");
        }};
        navPane.setAlignment(Pos.CENTER);

        HBox secondaryNav = new HBox(supportButtonWithDot, accountButton, settingsButtonWithBadge);
        secondaryNav.getStyleClass().add("nav-secondary");
        secondaryNav.setAlignment(Pos.CENTER_RIGHT);
        secondaryNav.setPickOnBounds(false);
        AnchorPane.setRightAnchor(secondaryNav, 0.0);
        AnchorPane.setTopAnchor(secondaryNav, 0.0);

        AnchorPane secondaryNavContainer = new AnchorPane() {{
            setId("nav-secondary-container");
            setLeftAnchor(this, 0d);
            setRightAnchor(this, 0d);
            setTopAnchor(this, 84d); // nav height + content-pane top gap; underline must meet the subtab divider
        }};
        secondaryNavContainer.setPickOnBounds(false);
        secondaryNavContainer.getChildren().add(secondaryNav);

        AnchorPane contentContainer = new AnchorPane() {
            {
                getStyleClass().add("content-pane");
                setLeftAnchor(this, 0d);
                setRightAnchor(this, 0d);
                setTopAnchor(this, 68d);
                setBottomAnchor(this, 0d);

                // a tab label that is cut short shows its full text on hover
                addEventFilter(MouseEvent.MOUSE_ENTERED_TARGET, e -> {
                    if (e.getTarget() instanceof Label label && label.getStyleClass().contains("tab-label") && label.getSkin() instanceof SkinBase<?> skin) TooltipUtil.showTooltipIfTruncated(skin, label);
                });
            }

            // a view's tab row ends where the secondary navigation begins
            @Override
            protected void layoutChildren() {
                if (!getChildren().isEmpty() && getChildren().get(0) instanceof TabPane tabPane) fitTabs(tabPane, getWidth() - secondaryNav.prefWidth(-1));
                super.layoutChildren();
            }
        };

        AnchorPane applicationContainer = new AnchorPane(contentContainer, navPane, secondaryNavContainer) {{
            setId("application-container");
        }};

        BorderPane baseApplicationContainer = new BorderPane(applicationContainer) {{
            setId("base-content-container");
        }};
        baseApplicationContainer.setBottom(createFooter());

        setupBadge(settingsButtonWithBadge, new SimpleStringProperty(Res.get("shared.new")), new SimpleBooleanProperty(false));
        settingsButtonWithBadge.getStyleClass().add("new");

        navigation.addListener((viewPath, data) -> {
            UserThread.await(() -> { // TODO: this uses `await` to fix nagivation link from market view to offer book, but await can cause hanging, so execute should be used
                if (viewPath.size() != 2 || viewPath.indexOf(MainView.class) != 0) return;

                Class<? extends View> viewClass = viewPath.tip();
                View view = viewLoader.load(viewClass);
                if (view instanceof PortfolioView portfolioView)
                    portfolioView.reserveNavigationWidth(secondaryNav.widthProperty());
                else if (view instanceof FundsView fundsView)
                    fundsView.reserveNavigationWidth(secondaryNav.widthProperty());
                else if (view instanceof SupportView supportView)
                    supportView.reserveNavigationWidth(secondaryNav.widthProperty());
                contentContainer.getChildren().setAll(view.getRoot());

                try {
                    navButtons.getToggles().stream()
                            .filter(toggle -> toggle instanceof NavButton)
                            .filter(button -> viewClass == ((NavButton) button).viewClass)
                            .findFirst()
                            .orElseThrow(() -> new HavenoException("No button matching %s found", viewClass))
                            .setSelected(true);
                } catch (HavenoException e) {
                    navigation.navigateTo(MainView.class, MarketView.class, OfferBookChartView.class);
                }
            });
        });

        root.getChildren().add(baseApplicationContainer);

        // build the loading/connection status hosted by the startup shell (registers its model listeners)
        startupStatusContent = createStartupStatusContent();

        model.getShowAppScreen().addListener((ov, oldValue, newValue) -> {
            if (newValue) {
                // queue welcome before restoring a view that may also show a popup
                model.maybeShowWelcomeWindow();
                navigation.navigateToPreviousVisitedView();

                // fade the shell's branding overlay out to reveal the app, then dispose the status listeners
                if (startupOverlayFader != null) startupOverlayFader.accept(this::disposeSplashScreen);
                else disposeSplashScreen();
            }
        });

        // Delay a bit to give time for rendering the splash screen
        UserThread.execute(() -> onApplicationStartedHandler.run());
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Helpers
    ///////////////////////////////////////////////////////////////////////////////////////////

    @NotNull
    private Separator getNavigationSeparator() {
        final Separator separator = new Separator(Orientation.VERTICAL);
        HBox.setHgrow(separator, Priority.ALWAYS);
        separator.setMaxWidth(Double.MAX_VALUE);
        separator.getStyleClass().add("nav-separator");
        return separator;
    }

    @NotNull
    private Pane getLogoPane() {
        ImageView logo = new ImageView();
        logo.setId("image-logo-landscape");
        logo.setPreserveRatio(true);
        logo.setFitHeight(40);
        logo.setSmooth(true);

        // decode the landscape logo at device-pixel size for crisp HiDPI rendering; keeps the CSS id as fallback
        GUIUtil.setBrandingLogo(logo, preferences, "/images/logo_landscape_light_mode.png", "/images/logo_landscape_dark_mode.png", 0, 40);
        Accessibility.mute(logo);

        final HBox pane = new HBox(logo);
        pane.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(pane, Priority.SOMETIMES);
        pane.getStyleClass().add("nav-logo");
        return pane;
    }

    @NotNull
    private Region getNavigationSpacer() {
        final Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        spacer.getStyleClass().add("nav-spacer");
        return spacer;
    }

    private Tooltip getBalanceTooltip(String title, StringProperty balance, Function<XmrBalanceInfo, BigInteger> amount) {
        Tooltip tooltip = new Tooltip();
        tooltip.textProperty().bind(Bindings.createStringBinding(() -> {
            XmrBalanceInfo info = model.balanceInfoProperty().get();
            String estimate = DisplayUtils.formatBalanceEstimate(info == null ? null : amount.apply(info),
                    model.balancePriceProperty().get());
            String tooltipText = title;
            if (balance.get() != null && !balance.get().isEmpty()) tooltipText += "\n" + balance.get();
            return estimate == null ? tooltipText : tooltipText + "\n" + estimate;
        }, balance, model.balanceInfoProperty(), model.balancePriceProperty(), GlobalSettings.localeProperty()));
        return tooltip;
    }

    private Tuple2<Label, VBox> getBalanceBox(String text, StringProperty balance, Runnable onClick) {
        Label balanceDisplay = new Label();
        balanceDisplay.getStyleClass().add("nav-balance-display");
        balanceDisplay.textProperty().bind(Bindings.createStringBinding(
                () -> DisplayUtils.formatCompactXmr(balance.get()), balance));

        Label label = new Label(text);
        label.getStyleClass().add("nav-balance-label");
        label.setPadding(new Insets(0, 0, 0, 0));
        VBox vBox = new VBox();
        vBox.getStyleClass().addAll("nav-balance-box", "nav-balance-box-clickable");
        vBox.setAlignment(Pos.CENTER_LEFT);
        vBox.getChildren().addAll(balanceDisplay, label);
        vBox.setPickOnBounds(true);
        vBox.setOnMouseClicked(e -> onClick.run());
        Accessibility.asButton(vBox, text);
        vBox.accessibleHelpProperty().bind(balance);
        // show the tooltip over the entire box, including its padding and caption
        balanceDisplay.tooltipProperty().addListener((observable, oldValue, newValue) -> {
            Tooltip.uninstall(vBox, oldValue);
            Tooltip.uninstall(balanceDisplay, newValue);
            if (newValue != null) Tooltip.install(vBox, newValue);
        });
        return new Tuple2<>(balanceDisplay, vBox);
    }

    private static boolean isDescendantOf(EventTarget target, Node ancestor) {
        Node node = target instanceof Node ? (Node) target : null;
        while (node != null && node != ancestor) node = node.getParent();
        return node != null;
    }

    private ListCell<PriceFeedComboBoxItem> getPriceFeedComboBoxListCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(PriceFeedComboBoxItem item, boolean empty) {
                super.updateItem(item, empty);
                if (!empty && item != null) {
                    textProperty().bind(item.displayStringProperty);
                } else {
                    textProperty().unbind();
                    setText(null);
                }
            }
        };
    }

    private Tuple2<ComboBox<PriceFeedComboBoxItem>, VBox> getMarketPriceBox() {

        VBox marketPriceBox = new VBox();
        marketPriceBox.getStyleClass().addAll("nav-balance-box", "nav-balance-box-clickable");
        marketPriceBox.setAlignment(Pos.CENTER_LEFT);

        ComboBox<PriceFeedComboBoxItem> priceComboBox = new JFXComboBox<>();
        priceComboBox.setVisibleRowCount(12);
        priceComboBox.setId("price-feed-combo");
        priceComboBox.setCellFactory(p -> getPriceFeedComboBoxListCell());
        ListCell<PriceFeedComboBoxItem> buttonCell = getPriceFeedComboBoxListCell();
        buttonCell.setId("price-feed-combo");
        priceComboBox.setButtonCell(buttonCell);

        // list mutations can change the combo selection; only forward selections made outside synchronization
        boolean[] updatingPriceComboBox = new boolean[1];
        Runnable synchronizePriceComboBox = () -> {
            updatingPriceComboBox[0] = true;
            try {
                if (!priceComboBox.getItems().equals(model.getPriceFeedComboBoxItems())) {
                    // clear the value so the skin rebinds the button cell after replacing rows
                    priceComboBox.setValue(null);
                    priceComboBox.getItems().setAll(model.getPriceFeedComboBoxItems());
                }
                PriceFeedComboBoxItem selectedItem = model.getSelectedPriceFeedComboBoxItemProperty().get();
                priceComboBox.getSelectionModel().select(selectedItem);
                priceComboBox.setValue(selectedItem);
            } finally {
                updatingPriceComboBox[0] = false;
            }
        };
        model.getPriceFeedComboBoxItems().addListener((ListChangeListener<PriceFeedComboBoxItem>) c -> synchronizePriceComboBox.run());
        model.getSelectedPriceFeedComboBoxItemProperty().addListener((observable, oldValue, newValue) -> synchronizePriceComboBox.run());

        priceComboBox.valueProperty().addListener((observable, oldValue, newValue) -> {
            if (!updatingPriceComboBox[0]) model.setPriceFeedComboBoxItem(newValue);
        });
        synchronizePriceComboBox.run();

        Label marketPriceLabel = new Label();

        updateMarketPriceLabel(marketPriceLabel);

        marketPriceLabel.getStyleClass().add("nav-balance-label");
        Accessibility.setLabel(marketPriceLabel, priceComboBox);

        marketPriceBox.getChildren().addAll(priceComboBox, marketPriceLabel);

        // match balance boxes: clicks anywhere in the box open the currency selector
        marketPriceBox.setPickOnBounds(true);
        boolean[] popupShowingOnPress = new boolean[1];
        marketPriceBox.setOnMousePressed(e -> popupShowingOnPress[0] = priceComboBox.isShowing());
        marketPriceBox.setOnMouseClicked(e -> {
            if (!isDescendantOf(e.getTarget(), priceComboBox) && !popupShowingOnPress[0]) priceComboBox.show();
        });

        // pin the popup left-aligned with the selector, tucked under the provider label; the skin
        // re-anchors it to the combo button on every combo re-layout, so re-apply when the anchors move
        boolean[] pinned = new boolean[1];
        boolean[] positioning = new boolean[1];
        double[] cardOffset = {Double.NaN, Double.NaN};
        priceComboBox.setOnShown(e -> {
            Node card = ((ComboBoxListViewSkin<?>) priceComboBox.getSkin()).getPopupContent();
            PopupWindow popup = (PopupWindow) card.getScene().getWindow();
            Runnable position = () -> {
                if (positioning[0]) return;
                positioning[0] = true;
                try {
                    // card offset from the popup anchor; stable, so keep the last clean measurement
                    Bounds onScreen = card.localToScreen(card.getLayoutBounds());
                    if (onScreen != null && !Double.isNaN(onScreen.getMinX()) && !Double.isNaN(onScreen.getMinY())) {
                        cardOffset[0] = onScreen.getMinX() - popup.getAnchorX();
                        cardOffset[1] = onScreen.getMinY() - popup.getAnchorY();
                    }
                    Bounds selectorBounds = priceComboBox.localToScreen(priceComboBox.getBoundsInLocal());
                    Bounds labelBounds = marketPriceLabel.localToScreen(marketPriceLabel.getBoundsInLocal());
                    if (selectorBounds == null || labelBounds == null || Double.isNaN(cardOffset[0])) return;
                    popup.setAnchorX(selectorBounds.getMinX() - cardOffset[0]);
                    popup.setAnchorY(labelBounds.getMaxY() + 4 - cardOffset[1]);
                } finally {
                    positioning[0] = false;
                }
            };
            position.run();
            if (!pinned[0]) {
                pinned[0] = true;
                popup.anchorXProperty().addListener(o -> position.run());
                popup.anchorYProperty().addListener(o -> position.run());
            }
        });

        model.getMarketPriceUpdated().addListener((observable, oldValue, newValue) ->
                updateMarketPriceLabel(marketPriceLabel));

        return new Tuple2<>(priceComboBox, marketPriceBox);
    }

    @NotNull
    private String getPriceProvider() {
        return model.getIsFiatCurrencyPriceFeedSelected().get() ? "BitcoinAverage" : "Poloniex";
    }

    private void updateMarketPriceLabel(Label label) {
        if (model.getIsPriceAvailable().get()) {
            if (model.getIsExternallyProvidedPrice().get()) {
                label.setText(Res.get("mainView.marketPriceWithProvider.label", "Haveno Price Index"));
                label.setTooltip(new Tooltip(getPriceProviderTooltipString()));
            } else {
                label.setText(Res.get("mainView.marketPrice.havenoInternalPrice"));
                final Tooltip tooltip = new Tooltip(Res.get("mainView.marketPrice.tooltip.havenoInternalPrice"));
                label.setTooltip(tooltip);
            }
        } else {
            label.setText("");
            label.setTooltip(null);
        }
    }

    @NotNull
    private String getPriceProviderTooltipString() {

        String selectedCurrencyCode = model.getPriceFeedService().getCurrencyCode();
        MarketPrice selectedMarketPrice = model.getPriceFeedService().getMarketPrice(selectedCurrencyCode);

        return Res.get("mainView.marketPrice.tooltip",
                "Haveno Price Index for " + selectedCurrencyCode,
                "",
                selectedMarketPrice != null ? DisplayUtils.formatTime(new Date(selectedMarketPrice.getTimestampMs())) : Res.get("shared.na"),
                model.getPriceFeedService().getProviderNodeAddress());
    }

    private Region createStartupStatusContent() {
        VBox vBox = new VBox();
        vBox.setAlignment(Pos.TOP_CENTER);
        vBox.setSpacing(10);

        // XMR
        Label xmrSplashInfo = new AutoTooltipLabel();
        xmrSplashInfo.getStyleClass().add("splash-title");
        Label xmrSplashProgress = new Label();
        Label xmrSplashDetail = new AutoTooltipLabel();
        xmrSplashDetail.getStyleClass().add("sub-info");
        walletServiceErrorMsgListener = (ov, oldValue, newValue) -> {
            UserThread.execute(() -> {
                if (newValue != null && !newValue.isEmpty()) {
                    xmrSplashInfo.setId("splash-error-state-msg");
                    if (!xmrSplashInfo.getStyleClass().contains("error-text")) xmrSplashInfo.getStyleClass().add("error-text");
                } else {
                    xmrSplashInfo.setId("");
                    xmrSplashInfo.getStyleClass().remove("error-text");
                }
            });
        };
        model.getConnectionServiceErrorMsg().addListener(walletServiceErrorMsgListener);

        ProgressBar xmrSyncIndicator = new ProgressBar();
        xmrSyncIndicator.setMaxWidth(STARTUP_STATUS_WIDTH);
        xmrSyncIndicator.getStyleClass().add("splash-progress");

        ImageView xmrSyncIcon = new ImageView();
        xmrSyncIcon.setId("image-connection-synced");
        xmrSyncIcon.managedProperty().bind(xmrSyncIcon.visibleProperty());

        xmrSplashStatusListener = (ov, oldValue, newValue) -> {
            xmrSplashInfo.setText(newValue.title());
            xmrSplashProgress.setText(newValue.percent());
            xmrSplashDetail.setText(newValue.detail());
            xmrSyncIndicator.setProgress(newValue.progress());
            xmrSyncIndicator.setVisible(true); // a P2P warning hides the status until its next update
            xmrSyncIcon.setVisible(newValue.progress() >= 1);
        };
        model.getXmrSplashStatus().addListener(xmrSplashStatusListener);
        xmrSplashStatusListener.changed(null, null, model.getXmrSplashStatus().get());

        // title with the synced icon or the progress, centered above the bar
        xmrSplashProgress.managedProperty().bind(xmrSplashProgress.textProperty().isNotEmpty());
        HBox blockchainSyncBox = new HBox();
        blockchainSyncBox.setSpacing(10);
        blockchainSyncBox.setAlignment(Pos.CENTER);
        blockchainSyncBox.setMaxWidth(STARTUP_STATUS_WIDTH);
        blockchainSyncBox.getChildren().addAll(xmrSplashInfo, xmrSyncIcon, xmrSplashProgress);

        // title and detail are shown with the bar
        blockchainSyncBox.visibleProperty().bind(xmrSyncIndicator.visibleProperty());
        xmrSplashDetail.visibleProperty().bind(xmrSyncIndicator.visibleProperty());


        // create P2PNetworkBox
        splashP2PNetworkLabel = new AutoTooltipLabel();
        splashP2PNetworkLabel.setWrapText(true);
        splashP2PNetworkLabel.setMaxWidth(700);
        splashP2PNetworkLabel.setTextAlignment(TextAlignment.CENTER);
        splashP2PNetworkLabel.getStyleClass().add("sub-info");
        splashP2PNetworkLabel.textProperty().bind(model.getP2PNetworkInfo());

        Button showTorNetworkSettingsButton = new AutoTooltipButton(Res.get("settings.net.openTorSettingsButton"));
        showTorNetworkSettingsButton.setVisible(false);
        showTorNetworkSettingsButton.setManaged(false);
        showTorNetworkSettingsButton.setOnAction(e -> model.getTorNetworkSettingsWindow().show());

        splashP2PNetworkBusyAnimation = new BusyAnimation(false);

        splashP2PNetworkErrorMsgListener = (ov, oldValue, newValue) -> UserThread.execute(() -> {
            if (newValue != null) {
                splashP2PNetworkLabel.setId("splash-error-state-msg");
                splashP2PNetworkLabel.getStyleClass().remove("sub-info");
                splashP2PNetworkLabel.getStyleClass().add("error-text");
                splashP2PNetworkBusyAnimation.setDisable(true);
                splashP2PNetworkBusyAnimation.stop();
                showTorNetworkSettingsButton.setVisible(true);
                showTorNetworkSettingsButton.setManaged(true);
                if (model.getUseTorForXmr().get().isUseTorForXmr()) {
                    // If using tor for XMR, hide the XMR status since tor is not working
                    xmrSyncIndicator.setVisible(false);
                }
            } else if (model.getSplashP2PNetworkAnimationVisible().get()) {
                splashP2PNetworkBusyAnimation.setDisable(false);
                splashP2PNetworkBusyAnimation.play();
            }
        });
        model.getP2pNetworkWarnMsg().addListener(splashP2PNetworkErrorMsgListener);

        ImageView splashP2PNetworkIcon = new ImageView();
        splashP2PNetworkIcon.setId("image-connection-tor");
        splashP2PNetworkIcon.setFitWidth(networkIconSize);
        splashP2PNetworkIcon.setFitHeight(networkIconSize);
        splashP2PNetworkIcon.setVisible(false);
        splashP2PNetworkIcon.setManaged(false);
        splashP2PNetworkIcon.setPickOnBounds(true);
        splashP2PNetworkIcon.setCursor(Cursor.HAND);
        HBox.setMargin(splashP2PNetworkIcon, new Insets(0, 0, 0, 0));
        splashP2PNetworkIcon.setOnMouseClicked(e -> {
            torNetworkSettingsWindow.show();
        });
        Accessibility.asButton(splashP2PNetworkIcon, Res.get("settings.net.openTorSettingsButton"));

        Timer showTorNetworkSettingsTimer = UserThread.runAfter(() -> {
            showTorNetworkSettingsButton.setVisible(true);
            showTorNetworkSettingsButton.setManaged(true);
        }, SHOW_TOR_SETTINGS_DELAY_SEC);

        splashP2PNetworkIconIdListener = (ov, oldValue, newValue) -> {
            splashP2PNetworkIcon.setId(newValue);
            splashP2PNetworkIcon.setVisible(true);
            splashP2PNetworkIcon.setManaged(true);
            splashP2PNetworkIcon.setFitWidth(networkIconSize);
            splashP2PNetworkIcon.setFitHeight(networkIconSize);

            // if we can connect in 10 sec. we know that tor is working
            showTorNetworkSettingsTimer.stop();
        };
        model.getP2PNetworkIconId().addListener(splashP2PNetworkIconIdListener);

        splashP2PNetworkVisibleListener = (ov, oldValue, newValue) -> UserThread.execute(() -> {
            splashP2PNetworkBusyAnimation.setDisable(!newValue);
            if (newValue) splashP2PNetworkBusyAnimation.play();
        });

        model.getSplashP2PNetworkAnimationVisible().addListener(splashP2PNetworkVisibleListener);

        HBox splashP2PNetworkBox = new HBox();
        splashP2PNetworkBox.setSpacing(10);
        splashP2PNetworkBox.setAlignment(Pos.CENTER);
        splashP2PNetworkBox.setPrefHeight(30);
        splashP2PNetworkBox.getChildren().addAll(splashP2PNetworkLabel, splashP2PNetworkBusyAnimation, splashP2PNetworkIcon, showTorNetworkSettingsButton);
        VBox.setMargin(splashP2PNetworkBox, new Insets(10, 0, 0, 0));

        Hyperlink recovery = new Hyperlink(Res.get("password.recovery.link"));
        recovery.setWrapText(true);
        recovery.visibleProperty().bind(model.getPasswordRecoveryRequired());
        recovery.managedProperty().bind(recovery.visibleProperty());
        recovery.setOnAction(event -> HavenoApp.getPasswordRecoveryHandler().run());
        vBox.getChildren().addAll(blockchainSyncBox, xmrSyncIndicator, xmrSplashDetail, splashP2PNetworkBox, recovery);
        return vBox;
    }

    private void disposeSplashScreen() {
        model.getConnectionServiceErrorMsg().removeListener(walletServiceErrorMsgListener);
        model.getXmrSplashStatus().removeListener(xmrSplashStatusListener);

        model.getP2pNetworkWarnMsg().removeListener(splashP2PNetworkErrorMsgListener);
        model.getP2PNetworkIconId().removeListener(splashP2PNetworkIconIdListener);
        model.getSplashP2PNetworkAnimationVisible().removeListener(splashP2PNetworkVisibleListener);

        splashP2PNetworkLabel.textProperty().unbind();

        model.onSplashScreenRemoved();
    }


    private AnchorPane createFooter() {
        // line
        Separator separator = new Separator();
        separator.setId("footer-pane-line");
        separator.setPrefHeight(1);
        setLeftAnchor(separator, 0d);
        setRightAnchor(separator, 0d);
        setTopAnchor(separator, 0d);

        // XMR
        Label xmrInfoLabel = new AutoTooltipLabel();
        xmrInfoLabel.setId("footer-pane");
        xmrInfoLabel.textProperty().bind(model.getXmrInfo());
        setLeftAnchor(xmrInfoLabel, 10d);
        setBottomAnchor(xmrInfoLabel, 7d);

        model.getConnectionServiceErrorMsg().addListener((ov, oldValue, newValue) -> {
            UserThread.execute(() -> {
                if (newValue != null && !newValue.isEmpty()) {
                    xmrInfoLabel.setId("splash-error-state-msg");
                    if (!xmrInfoLabel.getStyleClass().contains("error-text")) xmrInfoLabel.getStyleClass().add("error-text");
                } else {
                    xmrInfoLabel.setId("footer-pane");
                    xmrInfoLabel.getStyleClass().remove("error-text");
                }
            });
        });

        model.getTopErrorMsg().addListener((ov, oldValue, newValue) -> {
            log.warn("Top level warning: " + newValue);
            if (newValue != null) {
                new Popup().warning(newValue).show();
            }
        });

        // version
        Label versionLabel = new AutoTooltipLabel();
        versionLabel.setId("footer-pane");
        versionLabel.setTextAlignment(TextAlignment.CENTER);
        versionLabel.setAlignment(Pos.BASELINE_CENTER);
        versionLabel.textProperty().bind(model.getCombinedFooterInfo());
        root.widthProperty().addListener((ov, oldValue, newValue) ->
                versionLabel.setLayoutX(((double) newValue - versionLabel.getWidth()) / 2));
        model.getNewVersionAvailableProperty().addListener((observable, oldValue, newValue) -> {
            versionLabel.getStyleClass().removeAll("version-new", "version");
            if (newValue) {
                versionLabel.getStyleClass().add("version-new");
                versionLabel.setOnMouseClicked(e -> model.onOpenDownloadWindow());
                Accessibility.asButton(versionLabel, null); // announced by its bound text
            } else {
                versionLabel.getStyleClass().add("version");
                versionLabel.setOnMouseClicked(null);
                Accessibility.asText(versionLabel, null); // announced by its bound text
            }
        });
        HBox versionBox = new HBox();
        versionBox.setSpacing(10);
        versionBox.setAlignment(Pos.CENTER);
        versionBox.setAlignment(Pos.BASELINE_CENTER);
        versionBox.getChildren().addAll(versionLabel); //blockchainSyncIndicator removed per issue #4649
        setLeftAnchor(versionBox, 10d);
        setRightAnchor(versionBox, 10d);
        setBottomAnchor(versionBox, 7d);

        // Dark mode toggle
        ImageView useDarkModeIcon = new ImageView();
        useDarkModeIcon.setId(preferences.getCssTheme() == 1 ? "image-dark-mode-toggle" : "image-light-mode-toggle");
        useDarkModeIcon.setFitHeight(networkIconSize);
        useDarkModeIcon.setPreserveRatio(true);
        useDarkModeIcon.setPickOnBounds(true);
        useDarkModeIcon.setCursor(Cursor.HAND);
        setRightAnchor(useDarkModeIcon, 8d);
        setBottomAnchor(useDarkModeIcon, 6d);
        Tooltip modeToolTip = new Tooltip();
        Tooltip.install(useDarkModeIcon, modeToolTip);
        useDarkModeIcon.setOnMouseEntered(e -> modeToolTip.setText(Res.get(preferences.getCssTheme() == 1 ? "setting.preferences.useLightMode" : "setting.preferences.useDarkMode")));
        useDarkModeIcon.setOnMouseClicked(e -> {
            preferences.setCssTheme(preferences.getCssTheme() != 1);
        });
        Accessibility.asButton(useDarkModeIcon, Res.get(preferences.getCssTheme() == 1 ? "setting.preferences.useLightMode" : "setting.preferences.useDarkMode"));
        preferences.getCssThemeProperty().addListener((observable, oldValue, newValue) -> {
            useDarkModeIcon.setId(preferences.getCssTheme() == 1 ? "image-dark-mode-toggle" : "image-light-mode-toggle");
            Accessibility.setName(useDarkModeIcon, Res.get(preferences.getCssTheme() == 1 ? "setting.preferences.useLightMode" : "setting.preferences.useDarkMode"));
        });

        // P2P Network
        Label p2PNetworkLabel = new AutoTooltipLabel();
        p2PNetworkLabel.setId("footer-pane");
        p2PNetworkLabel.textProperty().bind(model.getP2PNetworkInfo());

        double networkIconRightAnchor = 54d;
        ImageView p2PNetworkIcon = new ImageView();
        setRightAnchor(p2PNetworkIcon, networkIconRightAnchor);
        setBottomAnchor(p2PNetworkIcon, 6d);
        p2PNetworkIcon.setPickOnBounds(true);
        p2PNetworkIcon.setCursor(Cursor.HAND);
        p2PNetworkIcon.setOpacity(0.4);
        p2PNetworkIcon.setFitWidth(networkIconSize);
        p2PNetworkIcon.setFitHeight(networkIconSize);
        p2PNetworkIcon.idProperty().bind(model.getP2PNetworkIconId());
        p2PNetworkLabel.idProperty().bind(model.getP2pNetworkLabelId());
        model.getP2pNetworkWarnMsg().addListener((ov, oldValue, newValue) -> {
            if (newValue != null) {
                // throttle repeats of the same warning to avoid repeatedly stealing focus while connectivity flaps
                if (newValue.equals(lastP2PNetworkWarnMsg)) {
                    if (p2PNetworkWarnMsgPopup != null && p2PNetworkWarnMsgPopup.isDisplayed()) return;
                    if (System.currentTimeMillis() - lastP2PNetworkWarnMsgPopupTime < P2P_NETWORK_WARN_MSG_POPUP_THROTTLE_MS) return;
                }
                lastP2PNetworkWarnMsg = newValue;
                lastP2PNetworkWarnMsgPopupTime = System.currentTimeMillis();
                if (p2PNetworkWarnMsgPopup != null && p2PNetworkWarnMsgPopup.isDisplayed()) p2PNetworkWarnMsgPopup.hide();
                p2PNetworkWarnMsgPopup = new Popup().warning(newValue);
                p2PNetworkWarnMsgPopup.show();
            } else if (p2PNetworkWarnMsgPopup != null) {
                p2PNetworkWarnMsgPopup.hide();
            }
        });
        p2PNetworkIcon.setOnMouseClicked(e -> {
            torNetworkSettingsWindow.show();
        });
        Accessibility.asButton(p2PNetworkIcon, Res.get("settings.net.openTorSettingsButton"));

        ImageView p2PNetworkStatusIcon = new ImageView();
        p2PNetworkStatusIcon.setPickOnBounds(true);
        p2PNetworkStatusIcon.setCursor(Cursor.HAND);
        p2PNetworkStatusIcon.setFitWidth(networkIconSize);
        p2PNetworkStatusIcon.setFitHeight(networkIconSize);
        p2PNetworkStatusIcon.setId(model.getP2PNetworkStatusIconId().get());
        setRightAnchor(p2PNetworkStatusIcon, networkIconRightAnchor + 22);
        setBottomAnchor(p2PNetworkStatusIcon, 6d);
        Tooltip p2pNetworkStatusToolTip = new Tooltip();
        Tooltip.install(p2PNetworkStatusIcon, p2pNetworkStatusToolTip);
        p2PNetworkStatusIcon.setOnMouseEntered(e -> p2pNetworkStatusToolTip.setText(model.getP2pConnectionSummary()));
        Timeline flasher = new Timeline(
                new KeyFrame(Duration.seconds(0.5), e -> p2PNetworkStatusIcon.setOpacity(0.2)),
                new KeyFrame(Duration.seconds(1.0), e -> p2PNetworkStatusIcon.setOpacity(1))
        );
        flasher.setCycleCount(Animation.INDEFINITE);
        model.getP2PNetworkStatusIconId().addListener((ov, oldValue, newValue) -> {
            if (newValue.equalsIgnoreCase("flashing:image-yellow_circle")) {
                p2PNetworkStatusIcon.setId("image-yellow_circle");
                flasher.play();
            } else {
                p2PNetworkStatusIcon.setId(newValue);
                flasher.stop();
                p2PNetworkStatusIcon.setOpacity(1);
            }
        });
        Accessibility.asButton(p2PNetworkStatusIcon, Res.get("mainView.networkStatus"));
        p2PNetworkStatusIcon.setOnMouseClicked(e -> {
            String statusIconId = p2PNetworkStatusIcon.getId();
            if (statusIconId == null) return; // no status yet (keyboard-activatable before the first update)
            if (statusIconId.equalsIgnoreCase("image-alert-round")) {
                new Popup().warning(Res.get("popup.info.p2pStatusIndicator.red", model.getP2pConnectionSummary())).show();
            } else if (statusIconId.equalsIgnoreCase("image-yellow_circle")) {
                new Popup().information(Res.get("popup.info.p2pStatusIndicator.yellow", model.getP2pConnectionSummary())).show();
            } else {
                new Popup().information(Res.get("popup.info.p2pStatusIndicator.green", model.getP2pConnectionSummary())).show();
            }
        });

        model.getUpdatedDataReceived().addListener((observable, oldValue, newValue) -> UserThread.execute(() -> {
            p2PNetworkIcon.setOpacity(1);
        }));

        VBox vBox = new VBox();
        vBox.setAlignment(Pos.CENTER_RIGHT);
        vBox.getChildren().addAll(p2PNetworkLabel);
        setRightAnchor(vBox, networkIconRightAnchor + 45);
        setBottomAnchor(vBox, 7d);

        return new AnchorPane(separator, xmrInfoLabel, versionBox, vBox, p2PNetworkStatusIcon, p2PNetworkIcon, useDarkModeIcon) {{
            setId("footer-pane");
            setMinHeight(30);
            setMaxHeight(30);
        }};
    }

    private static StackPane createNotificationButton(ToggleButton button, ReadOnlyBooleanProperty showNotification,
                                                       String helpText, @Nullable ReadOnlyLongProperty count) {
        Circle dot = new Circle(4);
        dot.getStyleClass().add("nav-unread-dot");
        // show unread activity without open trades, such as dispute chat
        dot.visibleProperty().bind(count == null ? showNotification : showNotification.and(count.isEqualTo(0)));
        // keep the indicators outside layout so the pill and label never shift
        dot.setManaged(false);
        dot.setMouseTransparent(true);

        Label badge = count == null ? null : new Label();
        if (badge != null) {
            badge.getStyleClass().add("nav-count-badge");
            badge.textProperty().bind(Bindings.createStringBinding(() -> DisplayUtils.formatBadgeCount(count.get()), count));
            badge.visibleProperty().bind(count.greaterThan(0));
            badge.setManaged(false);
            badge.setMouseTransparent(true);
            Accessibility.mute(badge);
        }
        StackPane container = new StackPane(button, dot) {
            @Override
            protected double computeMaxWidth(double height) {
                return button.maxWidth(height);
            }

            @Override
            protected void layoutChildren() {
                super.layoutChildren();
                button.layout();
                Node label = button.lookup(".text");
                if (label != null) {
                    Bounds bounds = sceneToLocal(label.localToScene(label.getLayoutBounds()));
                    dot.setCenterX(bounds.getMaxX() + 8);
                    dot.setCenterY(bounds.getMinY());
                    if (badge != null) {
                        badge.autosize();
                        // the badge keeps its distance to the tab's edge whatever padding the tab has
                        double sparePadding = (getWidth() - prefWidth(-1)) / 2;
                        badge.relocate(Math.round(bounds.getMaxX() + sparePadding), Math.round(bounds.getMinY() - badge.getHeight() / 2 - 2));
                    }
                }
            }
        };
        if (badge != null) container.getChildren().add(badge);
        container.getStyleClass().add("nav-notification");
        container.setMinHeight(34);
        container.setMaxHeight(34);

        Tooltip tooltip = new Tooltip(helpText);
        Runnable updateHelp = () -> {
            boolean unread = showNotification.get();
            String help = count != null && count.get() > 0 ? Res.get("portfolio.tab.pendingTrades") + ": " + count.get() : null;
            if (unread) help = help == null ? tooltip.getText() : help + ". " + tooltip.getText();
            button.setAccessibleHelp(help);
            if (badge != null) badge.pseudoClassStateChanged(PseudoClass.getPseudoClass("unread"), unread);
            if (unread) Tooltip.install(container, tooltip);
            else Tooltip.uninstall(container, tooltip);
        };
        showNotification.addListener((observable, oldValue, newValue) -> updateHelp.run());
        if (count != null) count.addListener((observable, oldValue, newValue) -> {
            container.requestLayout();
            updateHelp.run();
        });
        updateHelp.run();
        return container;
    }

    // shows the number of trades and support tickets with unread activity on the macOS dock icon
    private void updateDockBadge() {
        if (!Utilities.isOSX() || !Taskbar.isTaskbarSupported()) return;
        long unread = model.getUnreadTradeCount().get() + model.getNumOpenSupportTickets().get();
        Taskbar.getTaskbar().setIconBadge(unread > 0 ? DisplayUtils.formatBadgeCount(unread) : null);
    }

    private void setupBadge(JFXBadge buttonWithBadge, StringProperty badgeNumber, BooleanProperty badgeEnabled) {
        buttonWithBadge.textProperty().bind(badgeNumber);
        // mirror the badge count for screen readers while the badge shows
        Runnable updateBadgeHelp = () -> buttonWithBadge.getControl().setAccessibleHelp(badgeEnabled.get() ? badgeNumber.get() : null);
        updateBadgeHelp.run();
        badgeNumber.addListener((observable, oldValue, newValue) -> updateBadgeHelp.run());
        buttonWithBadge.setEnabled(badgeEnabled.get());
        badgeEnabled.addListener((observable, oldValue, newValue) -> UserThread.execute(() -> {
            buttonWithBadge.setEnabled(newValue);
            updateBadgeHelp.run();
            buttonWithBadge.refreshBadge();
        }));

        buttonWithBadge.setPosition(Pos.TOP_RIGHT);
        buttonWithBadge.setMinHeight(34);
        buttonWithBadge.setMaxHeight(34);
    }

    // caps the tab width so that the tab row fits the given width, which cuts the longest labels first
    private static void fitTabs(TabPane tabPane, double width) {
        List<Node> parts = tabPane.getChildrenUnmodifiable(); // the skin adds its header last
        if (parts.isEmpty() || !(parts.get(parts.size() - 1).lookup(".headers-region") instanceof Region headers)) return;
        tabPane.setTabMaxWidth(Double.MAX_VALUE); // the tabs are measured in full
        double[] widths = headers.lookupAll(".tab").stream().map(Region.class::cast)
                .mapToDouble(tab -> tab.prefWidth(-1) - tab.snappedLeftInset() - tab.snappedRightInset()).sorted().toArray();
        double room = width - headers.getTranslateX() - headers.prefWidth(-1) + Arrays.stream(widths).sum(); // what the tabs' contents share
        for (int i = 0; i < widths.length; i++) {
            if (widths[i] * (widths.length - i) > room) {
                tabPane.setTabMaxWidth(Math.floor(room / (widths.length - i)) - 1); // the skin rounds the cap up to a whole pixel
                return;
            }
            room -= widths[i];
        }
    }

    private class NavButton extends AutoTooltipToggleButton {

        private final Class<? extends View> viewClass;

        NavButton(Class<? extends View> viewClass, String title) {
            super(title);

            this.viewClass = viewClass;

            this.setToggleGroup(navButtons);
            this.setAccessibleRole(AccessibleRole.TAB_ITEM); // announced as a tab, not a checkbox
            this.getStyleClass().add("nav-button");
            this.setMinWidth(Region.USE_PREF_SIZE); // prevent squashing content
            this.setPrefWidth(Region.USE_COMPUTED_SIZE);

            // Japanese fonts are dense, increase top nav button text size
            if (model.getPreferences() != null && "ja".equals(model.getPreferences().getUserLanguage())) {
                this.getStyleClass().add("nav-button-japanese");
            }

            this.selectedProperty().addListener((ov, oldValue, newValue) -> this.setMouseTransparent(newValue));

            this.setOnAction(e -> navigation.navigateTo(MainView.class, viewClass));
        }

        // spare width in the top bar adds up to 3 px of padding on each side
        @Override
        protected double computeMaxWidth(double height) {
            return prefWidth(height) + 6;
        }

    }

    private class SecondaryNavButton extends NavButton {

        SecondaryNavButton(Class<? extends View> viewClass, String title, String iconId) {
            super(viewClass, title);
            this.getStyleClass().setAll("nav-secondary-button");

            // Japanese fonts are dense, increase top nav button text size
            if (model.getPreferences() != null && "ja".equals(model.getPreferences().getUserLanguage())) {
                this.getStyleClass().add("nav-secondary-button-japanese");
            }

            // add icon
            ImageView imageView = new ImageView();
            imageView.setId(iconId);
            imageView.setFitWidth(15);
            imageView.setPreserveRatio(true);
            setGraphicTextGap(10);
            setGraphic(imageView);

            // show cursor hand on any hover
            this.setPickOnBounds(true);
        }

    }
}
