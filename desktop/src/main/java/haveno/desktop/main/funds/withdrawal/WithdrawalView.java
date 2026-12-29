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

package haveno.desktop.main.funds.withdrawal;

import com.google.inject.Inject;
import de.jensd.fx.glyphs.materialdesignicons.MaterialDesignIcon;
import de.jensd.fx.glyphs.materialdesignicons.MaterialDesignIconView;
import haveno.common.UserThread;
import haveno.core.locale.CurrencyUtil;
import haveno.core.locale.Res;
import haveno.core.locale.TradeCurrency;
import haveno.core.provider.price.MarketPrice;
import haveno.core.provider.price.PriceFeedService;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.protocol.TradeProtocol;
import haveno.core.user.Preferences;
import haveno.core.xmr.listeners.XmrBalanceListener;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.desktop.common.view.ActivatableView;
import haveno.desktop.common.view.FxmlView;
import haveno.desktop.components.AutoTooltipButton;
import haveno.desktop.components.AutoTooltipLabel;
import haveno.desktop.components.BusyAnimation;
import haveno.desktop.components.HavenoTextArea;
import haveno.desktop.components.InputTextField;
import haveno.desktop.main.overlays.popups.Popup;
import haveno.desktop.main.overlays.windows.TxWithdrawWindow;
import haveno.desktop.main.overlays.windows.WalletPasswordWindow;
import haveno.desktop.main.overlays.windows.WithdrawConfirmationWindow;
import haveno.desktop.main.presentation.MarketPricePresentation;
import haveno.desktop.util.DisplayUtils;
import static haveno.desktop.util.FormBuilder.setButtonBusyContent;
import haveno.desktop.util.GUIUtil;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextFormatter;
import javafx.scene.input.InputMethodEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import monero.common.MoneroRpcConnection;
import monero.common.MoneroUtils;
import monero.wallet.model.MoneroTxConfig;
import monero.wallet.model.MoneroTxWallet;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@FxmlView
public class WithdrawalView extends ActivatableView<StackPane, Void> {

    private static final double HERO_TOP_BIAS = 0.3; // seat the card's top in the upper third of the free space
    private static final double HERO_TOP_MAX = 130; // cap the top gap so the card anchors high on tall windows
    private static final double NOMINAL_CARD_HEIGHT = 490; // anchor against this fixed height so errors grow the card downward without shifting it

    private BusyAnimation spinningWheel;
    private VBox form;

    private Label balanceAmountLabel, balanceFiatLabel, amountFeedbackLabel, addressErrorLabel, currencyToggle;
    private HavenoTextArea addressField, noteArea;
    private InputTextField amountField;
    private MaterialDesignIconView addressCheck;
    private Button sendButton;
    private boolean amountInFiat = false;

    private final XmrWalletService xmrWalletService;
    private final WalletPasswordWindow walletPasswordWindow;
    private final Preferences preferences;
    private final PriceFeedService priceFeedService;
    private final MarketPricePresentation marketPricePresentation;

    private XmrBalanceListener balanceListener;
    private ChangeListener<MarketPrice> priceChangeListener;
    private ChangeListener<String> addressListener, amountListener;
    private ChangeListener<Boolean> addressFocusListener, amountFocusListener;
    private boolean sendMax = false;
    private boolean sending = false;
    private boolean composing = false;
    private boolean amountErrorFlagged = false;

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Constructor, lifecycle
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Inject
    private WithdrawalView(XmrWalletService xmrWalletService,
                           WalletPasswordWindow walletPasswordWindow,
                           Preferences preferences,
                           PriceFeedService priceFeedService,
                           MarketPricePresentation marketPricePresentation) {
        this.xmrWalletService = xmrWalletService;
        this.walletPasswordWindow = walletPasswordWindow;
        this.preferences = preferences;
        this.priceFeedService = priceFeedService;
        this.marketPricePresentation = marketPricePresentation;
    }

    @Override
    public void initialize() {

        Label heading = new AutoTooltipLabel(Res.get("funds.withdrawal.sendFunds"));
        heading.getStyleClass().add("send-hero-title");

        // available balance with a fiat approximation
        Label availableLabel = new AutoTooltipLabel(Res.get("funds.withdrawal.availableToSend"));
        availableLabel.getStyleClass().add("send-balance-label");
        balanceAmountLabel = new AutoTooltipLabel();
        balanceAmountLabel.getStyleClass().add("send-balance-amount");
        balanceFiatLabel = new AutoTooltipLabel();
        balanceFiatLabel.getStyleClass().add("send-balance-fiat");
        VBox balanceBox = new VBox(1, availableLabel, balanceAmountLabel, balanceFiatLabel);
        balanceBox.setAlignment(Pos.CENTER);
        VBox.setMargin(balanceBox, new Insets(2, 0, 6, 0));

        // destination address: one line that grows to show a whole address, monospace, with a green check once it validates
        Label addressLabel = fieldLabel(Res.get("funds.withdrawal.destinationAddress"));
        addressField = new HavenoTextArea();
        addressField.setLabelFloat(false);
        addressField.setWrapText(true);
        GUIUtil.fitRows(addressField, 1, 4); // grows from one line to fit the address
        addressField.getStyleClass().add("send-address-field");
        addressField.addEventFilter(InputMethodEvent.INPUT_METHOD_TEXT_CHANGED, e -> {
            composing = e.getComposed().stream().anyMatch(run -> !run.getText().isEmpty());
            String committed = e.getCommitted().replaceAll("\\s", "");
            if (!committed.equals(e.getCommitted())) { // normalize committed text without changing the active composition
                e.consume();
                addressField.fireEvent(new InputMethodEvent(e.getEventType(), e.getComposed(), committed, e.getCaretPosition()));
            }
        });
        addressField.setTextFormatter(new TextFormatter<>(change -> { // addresses never contain whitespace, so drop it as entered, except while an input method composes
            String text = change.getText().replaceAll("\\s", "");
            if (!composing && text.length() != change.getText().length()) {
                change.setText(text);
                int end = change.getRangeStart() + text.length();
                change.selectRange(end, end); // setText leaves the caret where the unstripped text would have ended
            }
            return change;
        }));
        addressField.addEventFilter(KeyEvent.KEY_PRESSED, e -> { // plain enter sends and plain tab moves on, as in a single line field
            boolean modified = e.isShiftDown() || e.isControlDown() || e.isAltDown() || e.isMetaDown();
            if (e.getCode() == KeyCode.ENTER) {
                if (!modified) sendButton.fire();
            } else if (e.getCode() == KeyCode.TAB && !modified) amountField.requestFocus();
            else return;
            e.consume();
        });
        addressCheck = new MaterialDesignIconView(MaterialDesignIcon.CHECK, "1.25em");
        addressCheck.getStyleClass().add("send-valid-check");
        addressCheck.setMouseTransparent(true);
        addressCheck.setVisible(false);
        StackPane addressStack = new StackPane(addressField, addressCheck);
        StackPane.setAlignment(addressCheck, Pos.CENTER_RIGHT);
        StackPane.setMargin(addressCheck, new Insets(0, 12, 0, 0));
        addressErrorLabel = new AutoTooltipLabel();
        addressErrorLabel.getStyleClass().addAll("send-feedback", "send-feedback-error");
        addressErrorLabel.setVisible(false);
        addressErrorLabel.setManaged(false);
        VBox addressGroup = new VBox(5, addressLabel, addressStack, addressErrorLabel);

        // amount with a max shortcut and a fiat approximation
        Label amountLabel = fieldLabel(Res.get("funds.withdrawal.amount"));
        amountField = new InputTextField();
        amountField.setLabelFloat(false);
        HBox.setHgrow(amountField, Priority.ALWAYS);
        currencyToggle = new AutoTooltipLabel("XMR");
        currencyToggle.getStyleClass().add("send-currency-toggle");
        currencyToggle.setCursor(Cursor.HAND);
        currencyToggle.setOnMouseClicked(e -> toggleCurrency());
        Label maxLink = new AutoTooltipLabel(Res.get("funds.withdrawal.max"));
        maxLink.getStyleClass().add("send-max-link");
        maxLink.setCursor(Cursor.HAND);
        maxLink.setOnMouseClicked(e -> {
            onMax();
            if (amountField.isFocused()) maxLink.requestFocus(); // leave the amount field, which selects the max when focused
        });
        HBox amountRow = new HBox(10, amountField, currencyToggle, maxLink);
        amountRow.setAlignment(Pos.CENTER_LEFT);
        amountFeedbackLabel = new AutoTooltipLabel();
        amountFeedbackLabel.getStyleClass().add("send-feedback");
        amountFeedbackLabel.setVisible(false);
        amountFeedbackLabel.setManaged(false);
        VBox amountGroup = new VBox(5, amountLabel, amountRow, amountFeedbackLabel);

        // optional private note
        Label noteLabel = fieldLabel(Res.get("funds.withdrawal.note"));
        noteArea = new HavenoTextArea();
        noteArea.setLabelFloat(false);
        noteArea.setWrapText(true);
        GUIUtil.fitRows(noteArea, 2);
        VBox noteGroup = new VBox(5, noteLabel, noteArea);

        // send action, showing a busy spinner inside the button while a send is building
        sendButton = new AutoTooltipButton(Res.get("funds.withdrawal.send"));
        sendButton.getStyleClass().add("action-button");
        sendButton.setDefaultButton(true);
        sendButton.setMaxWidth(Double.MAX_VALUE);
        sendButton.setDisable(true);
        sendButton.setOnAction(event -> onSend());
        VBox.setMargin(sendButton, new Insets(10, 0, 0, 0));
        spinningWheel = new BusyAnimation(false);
        setButtonBusyContent(sendButton, spinningWheel).setText(Res.get("funds.withdrawal.preparing"));

        form = new VBox(16, addressGroup, amountGroup, noteGroup);
        VBox card = new VBox(16, heading, balanceBox, form, sendButton);
        card.getStyleClass().add("send-card");
        card.setAlignment(Pos.TOP_CENTER);
        card.setFillWidth(true);
        card.setMaxWidth(520);
        card.setMaxHeight(Region.USE_PREF_SIZE);

        // root the card at a window-height-based top offset, like the receive tab
        Region topSpacer = new Region();
        Region bottomSpacer = new Region();
        topSpacer.setMinHeight(14);
        VBox.setVgrow(bottomSpacer, Priority.ALWAYS);
        VBox layoutBox = new VBox(topSpacer, card, bottomSpacer);
        layoutBox.setAlignment(Pos.TOP_CENTER);
        layoutBox.setFillWidth(true);
        topSpacer.prefHeightProperty().bind(Bindings.createDoubleBinding(() ->
                Math.min(HERO_TOP_MAX, Math.max(0, (layoutBox.getHeight() - NOMINAL_CARD_HEIGHT) * HERO_TOP_BIAS)),
                layoutBox.heightProperty()));

        root.getChildren().add(layoutBox);

        balanceListener = new XmrBalanceListener() {
            @Override
            public void onBalanceChanged(BigInteger balance) {
                UserThread.execute(() -> {
                    updateBalanceDisplay();
                    updateAmountFeedback(false);
                    updateSendButtonState();
                });
            }
        };
        priceChangeListener = (observable, oldValue, newValue) -> {
            updateBalanceDisplay();
            updateAmountFeedback(false);
            updateSendButtonState();
        };
        addressListener = (observable, oldValue, newValue) -> {
            updateAddressFeedback(false);
            updateSendButtonState();
        };
        addressFocusListener = (observable, oldValue, newValue) -> {
            if (oldValue && !newValue) updateAddressFeedback(true); // flag an invalid address only on focus out
        };
        amountListener = (observable, oldValue, newValue) -> {
            if (amountField.isFocused()) {
                sendMax = false; // disable max if amount changed while focused
            }
            updateAmountFeedback(false);
            updateSendButtonState();
        };
        amountFocusListener = (observable, oldValue, newValue) -> {
            if (newValue && sendMax) UserThread.execute(amountField::selectAll); // typing an amount replaces the max
            // on focus out reformat a valid amount, or flag an invalid one (leaving the input visible), unless sending max
            if (oldValue && !newValue && !sendMax) {
                BigInteger parsed = amountOrNull();
                if (parsed == null) updateAmountFeedback(true);
                else amountField.setText(parsed.signum() > 0 ? (amountInFiat ? formatXmrToFiat(parsed) : HavenoUtils.formatXmr(parsed)) : "");
            }
        };
    }

    @Override
    protected void activate() {
        if (sending) showLoadingIndicator(); // still building the last send, keep indicating it
        updateBalanceDisplay();
        updateAmountFeedback(false);
        updateSendButtonState();

        addressField.textProperty().addListener(addressListener);
        addressField.focusedProperty().addListener(addressFocusListener);
        amountField.textProperty().addListener(amountListener);
        amountField.focusedProperty().addListener(amountFocusListener);
        xmrWalletService.addBalanceListener(balanceListener);
        marketPricePresentation.balancePriceProperty().addListener(priceChangeListener);

        UserThread.execute(() -> {
            addressField.requestFocus();
            addressField.selectAll();
        });
    }

    @Override
    protected void deactivate() {
        spinningWheel.stop();
        addressField.textProperty().removeListener(addressListener);
        addressField.focusedProperty().removeListener(addressFocusListener);
        amountField.textProperty().removeListener(amountListener);
        amountField.focusedProperty().removeListener(amountFocusListener);
        xmrWalletService.removeBalanceListener(balanceListener);
        marketPricePresentation.balancePriceProperty().removeListener(priceChangeListener);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // UI handlers
    ///////////////////////////////////////////////////////////////////////////////////////////

    private void onMax() {
        amountField.setText(Res.get("funds.withdrawal.max")); // the amount is known once the wallet creates the txs
        sendMax = true; // after setText, so the text listener can't clear it while the field has focus
        updateAmountFeedback(false);
        updateSendButtonState();
    }

    private void toggleCurrency() {
        setAmountCurrency(!amountInFiat);
        amountField.requestFocus();
    }

    // switch the amount input unit; clears the field so the user re-enters in the new currency
    private void setAmountCurrency(boolean inFiat) {
        amountInFiat = inFiat;
        TradeCurrency currency = preferences.getPreferredTradeCurrency();
        currencyToggle.setText(inFiat && currency != null ? CurrencyUtil.getCurrencyCodeBase(currency.getCode()) : "XMR");
        updateCurrencyToggle();
        sendMax = false;
        amountField.setText("");
        updateAmountFeedback(false);
        updateSendButtonState();
    }

    private void onSend() {
        String withdrawToAddress = strippedAddress();
        boolean sendMax = this.sendMax;
        BigInteger amount;
        try {
            amount = sendMax ? null : parsedAmount(); // lock the conversion at click time
        } catch (IllegalArgumentException e) {
            new Popup().warning(e instanceof NumberFormatException ? Res.get("validation.NaN") : e.getMessage()).show();
            return;
        }
        String note = noteArea.getText().strip(); // capture now; the form may reset before the tx is relayed
        showLoadingIndicator();
        new Thread(() -> {
            onWithdraw(withdrawToAddress, amount, sendMax, note);
            Platform.runLater(this::hideLoadingIndicator);
        }).start();
    }

    private void onWithdraw(String withdrawToAddress, BigInteger amount, boolean sendMax, String note) {
        if (GUIUtil.isReadyForTxBroadcastOrShowPopup(xmrWalletService)) {
            try {

                // validate address
                if (!MoneroUtils.isValidAddress(withdrawToAddress, XmrWalletService.getMoneroNetworkType())) {
                    throw new IllegalArgumentException(Res.get("validation.xmr.invalidAddress"));
                }

                // check sufficient available balance
                if ((sendMax ? xmrWalletService.getAvailableBalance() : amount).compareTo(BigInteger.ZERO) <= 0) throw new RuntimeException(Res.get("portfolio.pending.step5_buyer.amountTooLow"));

                // create txs, which can be several, where max sweeps every output worth its fee
                List<MoneroTxWallet> txs = null;
                for (int i = 0; i < TradeProtocol.MAX_ATTEMPTS; i++) {
                    MoneroRpcConnection sourceConnection = xmrWalletService.getXmrConnectionService().getConnection();
                    synchronized (xmrWalletService.getWalletLock()) { // hold through recovery so it cannot interrupt another wallet operation
                        try {
                            log.info("Creating withdraw tx");
                            long startTime = System.currentTimeMillis();
                            txs = sendMax ? xmrWalletService.createSweepTxs(withdrawToAddress) : xmrWalletService.createTxs(new MoneroTxConfig()
                                    .setAccountIndex(0)
                                    .setAmount(amount)
                                    .setAddress(withdrawToAddress));
                            log.info("Done creating withdraw tx in {} ms", System.currentTimeMillis() - startTime);
                            break;
                        } catch (Exception e) {
                            if (HavenoUtils.isInvalidTx(e)) throw e;
                            log.warn("Error creating withdraw tx, attempt={}/{}, error={}", i + 1, TradeProtocol.MAX_ATTEMPTS, e.getMessage());
                            xmrWalletService.handleMainWalletError(e, sourceConnection, i + 1);
                            if (i == TradeProtocol.MAX_ATTEMPTS - 1) throw e;
                        }
                    }
                    HavenoUtils.waitFor(TradeProtocol.REPROCESS_DELAY_MS); // wait before retrying
                }

                // popup confirmation message
                popupConfirmationMessage(txs, note);
            } catch (Throwable e) {
                log.warn("Error creating withdraw tx", e);
                if (HavenoUtils.isNotEnoughMoney(e)) new Popup().warning(Res.get("funds.withdrawal.notEnoughFunds")).show();
                else new Popup().warning(HavenoUtils.capitalizeFirstLetter(e.getMessage())).show();
            }
        }
    }


    private void popupConfirmationMessage(List<MoneroTxWallet> txs, String note) {
        String withdrawToAddress = txs.get(0).getOutgoingTransfer().getDestinations().get(0).getAddress();
        new WithdrawConfirmationWindow(getReceiverAmount(txs), getFee(txs), withdrawToAddress, txs.size(), this::getFiatText)
                .onAction(() -> {
                    if (xmrWalletService.isWalletEncrypted()) {
                        walletPasswordWindow.headLine(Res.get("walletPasswordWindow.headline")).onSuccess(() -> {
                            relayTxs(txs, withdrawToAddress, note);
                        }).hideForgotPasswordButton().show();
                    } else {
                        relayTxs(txs, withdrawToAddress, note);
                    }
                })
                .show();
    }

    private void relayTxs(List<MoneroTxWallet> txs, String withdrawToAddress, String note) {
        showLoadingIndicator();
        new Thread(() -> { // the wallet calls would otherwise block the user thread
            List<MoneroTxWallet> relayedTxs = new ArrayList<>(); // a tx can fail to relay after others were relayed
            try {
                synchronized (xmrWalletService.getWalletLock()) {
                    try {
                        for (MoneroTxWallet tx : txs) {
                            xmrWalletService.getWallet().relayTx(tx);
                            relayedTxs.add(tx);
                            try {
                                xmrWalletService.getWallet().setTxNote(tx.getHash(), note); // TODO (monero-java): tx note does not persist when tx created then relayed
                            } catch (Exception e) {
                                log.warn("Error setting note after relaying withdraw tx: {}", e.getMessage());
                            }
                        }
                    } finally {
                        try {
                            if (!relayedTxs.isEmpty()) xmrWalletService.saveWallet(); // a force close would otherwise discard the tx key, destination and note
                        } catch (Exception e) {
                            log.warn("Error saving wallet after relaying withdraw tx: {}", e.getMessage());
                        }
                    }
                }
                UserThread.execute(() -> showSentWindow(txs, withdrawToAddress, note));
            } catch (Exception e) {
                e.printStackTrace();
                UserThread.execute(() -> {
                    if (!relayedTxs.isEmpty()) showSentWindow(relayedTxs, withdrawToAddress, note); // the warning opens above it
                    new Popup().warning(e.getMessage()).show();
                });
            } finally {
                UserThread.execute(this::hideLoadingIndicator);
            }
        }).start();
    }

    private void showSentWindow(List<MoneroTxWallet> txs, String withdrawToAddress, String note) {
        List<String> txIds = txs.stream().map(MoneroTxWallet::getHash).collect(Collectors.toList());
        new TxWithdrawWindow(txIds, withdrawToAddress, getReceiverAmount(txs), getFee(txs), note, this::getFiatText, xmrWalletService, preferences).show();
        log.debug("onWithdraw onSuccess tx IDs:{}", txIds);
        reset(); // the draft is kept across navigation, so clear it once txs are sent
    }

    private static BigInteger getReceiverAmount(List<MoneroTxWallet> txs) {
        return txs.stream().map(tx -> tx.getOutgoingTransfer().getDestinations().get(0).getAmount()).reduce(BigInteger.ZERO, BigInteger::add);
    }

    private static BigInteger getFee(List<MoneroTxWallet> txs) {
        return txs.stream().map(MoneroTxWallet::getFee).reduce(BigInteger.ZERO, BigInteger::add);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Private
    ///////////////////////////////////////////////////////////////////////////////////////////

    private void showLoadingIndicator() {
        sending = true;
        spinningWheel.play();
        form.setDisable(true); // lock the fields, leaving the heading and balance crisp
        sendButton.setDisable(true);
    }

    private void hideLoadingIndicator() {
        sending = false;
        spinningWheel.stop();
        form.setDisable(false);
        updateSendButtonState();
    }

    private void updateBalanceDisplay() {
        updateBalanceEstimate();

        // clear fiat input if the preferred currency changed while away
        TradeCurrency currency = preferences.getPreferredTradeCurrency();
        if (amountInFiat && (currency == null || !CurrencyUtil.getCurrencyCodeBase(currency.getCode()).equals(currencyToggle.getText()))) {
            setAmountCurrency(false);
        }
        updateCurrencyToggle();
    }

    // switching to fiat input needs a market price; a fiat draft is kept to convert at the next price
    private void updateCurrencyToggle() {
        boolean visible = amountInFiat || marketPrice() != null;
        currencyToggle.setVisible(visible);
        currencyToggle.setManaged(visible);
    }

    private void updateBalanceEstimate() {
        BigInteger available = xmrWalletService.getAvailableBalance();
        balanceAmountLabel.setText(HavenoUtils.formatXmr(available, true));
        String fiat = available.signum() == 0 ? null
                : DisplayUtils.formatBalanceEstimate(available, marketPricePresentation.balancePriceProperty().get());
        balanceFiatLabel.setText(fiat == null ? "" : fiat);
        balanceFiatLabel.setVisible(fiat != null);
        balanceFiatLabel.setManaged(fiat != null);
    }

    // show the amount in the other currency, or an invalid-input / over-balance error below the field
    private void updateAmountFeedback(boolean flagInvalid) {
        BigInteger available = xmrWalletService.getAvailableBalance();
        BigInteger parsed = sendMax ? available : amountOrNull();
        boolean invalid = parsed == null; // non-blank input that cannot be converted
        boolean overBalance = !invalid && parsed.compareTo(available) > 0;
        boolean priceUnavailable = amountInFiat && marketPrice() == null;

        // surface the invalid error once flagged on focus out or without a price, and keep it until the input parses (mirrors the address field)
        amountErrorFlagged = invalid && (flagInvalid || amountErrorFlagged || priceUnavailable);
        boolean error = amountErrorFlagged || overBalance;
        String content = amountErrorFlagged ? Res.get(priceUnavailable ? "funds.withdrawal.priceUnavailable" : "validation.NaN")
                : invalid || sendMax ? null
                : overBalance ? Res.get("funds.withdrawal.notEnoughFunds")
                : (amountInFiat ? getXmrText(parsed) : getFiatText(parsed));

        amountFeedbackLabel.getStyleClass().remove("send-feedback-error");
        if (error) amountFeedbackLabel.getStyleClass().add("send-feedback-error");
        amountFeedbackLabel.setText(content == null ? "" : content);
        amountFeedbackLabel.setVisible(content != null);
        amountFeedbackLabel.setManaged(content != null);
    }

    private void updateSendButtonState() {
        BigInteger available = xmrWalletService.getAvailableBalance();
        BigInteger parsed = amountOrNull();
        boolean amountValid = sendMax
                ? available.signum() > 0
                : parsed != null && parsed.signum() > 0 && parsed.compareTo(available) <= 0;
        sendButton.setDisable(sending || !(isAddressValid() && amountValid)); // balance updates during a send must not re-enable it
    }

    // sync the green check and the error label; the error appears when flagged (focus out) and stays until valid
    private void updateAddressFeedback(boolean flagInvalid) {
        boolean valid = isAddressValid();
        addressCheck.setVisible(valid);
        boolean showError = !valid && !strippedAddress().isEmpty() && (flagInvalid || addressErrorLabel.isVisible());
        addressErrorLabel.setText(showError ? Res.get("validation.xmr.invalidAddress") : "");
        addressErrorLabel.setVisible(showError);
        addressErrorLabel.setManaged(showError);
    }

    private boolean isAddressValid() {
        String address = strippedAddress();
        return !address.isEmpty() && MoneroUtils.isValidAddress(address, XmrWalletService.getMoneroNetworkType());
    }

    private String strippedAddress() {
        String text = addressField.getText();
        return text == null ? "" : text.replaceAll("\\s", "");
    }

    private static Label fieldLabel(String text) {
        Label label = new AutoTooltipLabel(text);
        label.getStyleClass().add("send-field-label");
        return label;
    }

    // the amount approximated in the user's preferred currency, or null while no price is available
    private String getFiatText(BigInteger atomicAmount) {
        if (atomicAmount == null || atomicAmount.signum() <= 0) return null;
        return DisplayUtils.formatBalanceEstimate(atomicAmount, marketPrice());
    }

    // crypto and precious-metal prices need up to 8 decimals; fiat uses 2 (trailing zeros trimmed)
    private int fiatMaxDecimals() {
        TradeCurrency currency = preferences.getPreferredTradeCurrency();
        return currency != null && CurrencyUtil.isPricePrecise(currency.getCode()) ? 8 : 2;
    }

    // the field's value as atomic XMR (from fiat when that's the input unit); ZERO when blank, throws if conversion fails
    private BigInteger parsedAmount() {
        String text = amountField.getText();
        if (text == null || text.trim().isEmpty()) return BigInteger.ZERO;
        BigInteger amount = amountInFiat ? DisplayUtils.parseFiatToXmr(text, marketPrice()) : HavenoUtils.parseXmr(text.trim());
        if (amount.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) throw new NumberFormatException("Amount out of range: " + text); // formatted as a long
        return amount;
    }

    // parsed amount, ZERO when blank, or null when the input cannot be converted
    private BigInteger amountOrNull() {
        try {
            return parsedAmount();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private String formatXmrToFiat(BigInteger atomicXmr) {
        return DisplayUtils.formatXmrToFiat(atomicXmr, marketPrice(), fiatMaxDecimals());
    }

    private String getXmrText(BigInteger atomicAmount) {
        if (atomicAmount == null || atomicAmount.signum() <= 0) return null;
        return "≈ " + HavenoUtils.formatXmr(atomicAmount, true);
    }

    // the market price for the user's preferred currency, or null while unavailable
    private MarketPrice marketPrice() {
        TradeCurrency currency = preferences.getPreferredTradeCurrency();
        if (currency == null) return null;
        MarketPrice price = priceFeedService.getMarketPrice(currency.getCode());
        return DisplayUtils.isValidEstimatePrice(price) ? price : null;
    }

    private void reset() {
        addressField.setText("");
        noteArea.setText("");
        setAmountCurrency(false); // also clears the amount, max and feedback state
        updateAddressFeedback(false);
    }
}
