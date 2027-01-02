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

package haveno.desktop.main.account.content.pairing;

import com.google.inject.Inject;
import haveno.common.UserThread;
import haveno.common.util.Tuple2;
import haveno.core.locale.Res;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.daemon.grpc.PairingService;
import haveno.desktop.common.view.ActivatableView;
import haveno.desktop.common.view.FxmlView;
import haveno.desktop.components.AutoTooltipButton;
import haveno.desktop.components.AutoTooltipLabel;
import haveno.desktop.components.BusyAnimation;
import haveno.desktop.components.TextFieldWithCopyIcon;
import haveno.desktop.main.overlays.popups.Popup;
import haveno.desktop.main.overlays.windows.WalletPasswordWindow;
import static haveno.desktop.util.FormBuilder.getTopLabelWithVBox;
import haveno.desktop.util.GUIUtil;
import java.io.ByteArrayInputStream;
import java.util.List;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.effect.GaussianBlur;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.text.TextAlignment;

@FxmlView
public class PairingView extends ActivatableView<VBox, Void> {

    private static final double TOP_SPACER_MAX = 130; // cap on the top spacer, as in the receive view
    private static final int QR_CODE_SIZE = 220; // as in the receive view
    private static final double TEXT_WIDTH = 460;
    private static final double FIELDS_WIDTH = 860;
    private static final String HIDDEN_CODE = "haveno".repeat(16); // stands in for the code, blurred, until it is shown

    private final PairingService pairingService;
    private final XmrWalletService xmrWalletService;
    private final WalletPasswordWindow walletPasswordWindow;
    private final ChangeListener<String> stateListener = (observable, oldValue, newValue) -> updateState();

    private Label infoLabel, stepsLabel, warningLabel;
    private BusyAnimation busyAnimation;
    private Button enableButton, showCodeButton;
    private StackPane codePane;
    private ImageView qrCodeImageView;
    private TextFieldWithCopyIcon addressTextField, passwordTextField, clientKeyTextField;
    private Hyperlink clientKeyLink;
    private HBox fieldsBox, linksBox;
    private VBox clientKeyBox;
    private boolean codeShown;

    @Inject
    private PairingView(PairingService pairingService,
                        XmrWalletService xmrWalletService,
                        WalletPasswordWindow walletPasswordWindow) {
        this.pairingService = pairingService;
        this.xmrWalletService = xmrWalletService;
        this.walletPasswordWindow = walletPasswordWindow;
    }

    @Override
    protected void initialize() {
        Label titleLabel = new AutoTooltipLabel(Res.get("account.pairing.title"));
        titleLabel.getStyleClass().add("deposit-hero-title");

        infoLabel = new AutoTooltipLabel();
        infoLabel.setWrapText(true);
        infoLabel.setAlignment(Pos.CENTER);
        infoLabel.setTextAlignment(TextAlignment.CENTER);
        infoLabel.setMaxWidth(TEXT_WIDTH);

        busyAnimation = new BusyAnimation(false);

        enableButton = new AutoTooltipButton(Res.get("account.pairing.enable"));
        enableButton.getStyleClass().add("action-button");
        enableButton.setOnAction(e -> unlock(() -> {
            pairingService.enable(false);
            showCode();
        }));
        VBox.setMargin(enableButton, new Insets(12, 0, 0, 0)); // a paragraph's gap between the text and the button

        Tuple2<StackPane, ImageView> qrCodeTuple = GUIUtil.getBigQrCodePane(QR_CODE_SIZE);
        qrCodeImageView = qrCodeTuple.second;
        showCodeButton = new AutoTooltipButton(Res.get("account.pairing.showCode"));
        showCodeButton.getStyleClass().add("action-button");
        showCodeButton.setOnAction(e -> unlock(this::showCode));
        codePane = new StackPane(qrCodeTuple.first, showCodeButton);

        stepsLabel = new AutoTooltipLabel(Res.get("account.pairing.steps"));

        addressTextField = new TextFieldWithCopyIcon();
        passwordTextField = new TextFieldWithCopyIcon();
        clientKeyTextField = new TextFieldWithCopyIcon();
        VBox addressBox = getTopLabelWithVBox(Res.get("account.pairing.address"), addressTextField).second;
        VBox passwordBox = getTopLabelWithVBox(Res.get("account.pairing.password"), passwordTextField).second;
        clientKeyBox = getTopLabelWithVBox(Res.get("account.pairing.key"), clientKeyTextField).second;
        HBox.setHgrow(addressBox, Priority.ALWAYS);
        passwordBox.setPrefWidth(340);
        fieldsBox = new HBox(20, addressBox, passwordBox);
        fieldsBox.setMaxWidth(FIELDS_WIDTH);
        clientKeyBox.setMaxWidth(FIELDS_WIDTH);

        warningLabel = new AutoTooltipLabel(Res.get("account.pairing.warning"));

        Hyperlink newCodeLink = new Hyperlink(Res.get("account.pairing.newCode"));
        newCodeLink.setOnAction(e -> {
            newCodeLink.setVisited(false);
            confirm(Res.get("account.pairing.newCode.confirm"), () -> newCode(!pairingService.getClientKey().isEmpty()));
        });
        clientKeyLink = new Hyperlink();
        clientKeyLink.setOnAction(e -> {
            clientKeyLink.setVisited(false);
            boolean add = pairingService.getClientKey().isEmpty();
            confirm(Res.get(add ? "account.pairing.addKey.confirm" : "account.pairing.removeKey.confirm"), () -> newCode(add));
        });
        Hyperlink disableLink = new Hyperlink(Res.get("account.pairing.disable"));
        disableLink.setOnAction(e -> {
            disableLink.setVisited(false);
            confirm(Res.get("account.pairing.disable.confirm"), () -> {
                pairingService.disable();
                codeShown = false;
                updateState();
            });
        });
        linksBox = new HBox(30, newCodeLink, clientKeyLink, disableLink);
        linksBox.setAlignment(Pos.CENTER);

        VBox content = new VBox(12, titleLabel, infoLabel, busyAnimation, enableButton, codePane, stepsLabel, fieldsBox, clientKeyBox, warningLabel, linksBox);
        content.setAlignment(Pos.TOP_CENTER);
        content.setMinHeight(Region.USE_PREF_SIZE); // the tab scrolls instead

        // spacers seat the content in the upper third, as in the receive view, by the height
        // of its tallest state, the shown code with a key, so the title keeps its place in every state
        List<Node> tallest = List.of(titleLabel, codePane, stepsLabel, fieldsBox, clientKeyBox, warningLabel, linksBox);
        Region topSpacer = new Region();
        Region bottomSpacer = new Region();
        VBox.setVgrow(bottomSpacer, Priority.ALWAYS);
        topSpacer.prefHeightProperty().bind(Bindings.createDoubleBinding(() -> {
            double available = root.getHeight() - root.getInsets().getTop() - root.getInsets().getBottom();
            double tallestHeight = tallest.stream().mapToDouble(node -> node.prefHeight(-1)).sum() + content.getSpacing() * (tallest.size() - 1);
            return Math.min(Math.max(0, (available - tallestHeight) * 0.3), TOP_SPACER_MAX);
        }, root.heightProperty(), content.heightProperty()));
        root.getChildren().addAll(topSpacer, content, bottomSpacer);
    }

    @Override
    protected void activate() {
        pairingService.addressProperty().addListener(stateListener);
        pairingService.errorMessageProperty().addListener(stateListener);
        updateState();
    }

    @Override
    protected void deactivate() {
        pairingService.addressProperty().removeListener(stateListener);
        pairingService.errorMessageProperty().removeListener(stateListener);
        codeShown = false; // hidden again whenever the tab is left
        updateState();
        busyAnimation.stop();
    }

    // asks for the account password first, if there is one
    private void unlock(Runnable action) {
        if (xmrWalletService.isWalletEncrypted()) {
            walletPasswordWindow.headLine(Res.get("account.pairing.enterPw")).onSuccess(action::run).hideForgotPasswordButton().show();
        } else {
            action.run();
        }
    }

    private void confirm(String message, Runnable action) {
        new Popup().warning(message)
                .actionButtonText(Res.get("shared.yes"))
                .onAction(action::run)
                .closeButtonText(Res.get("shared.no"))
                .show();
    }

    private void showCode() {
        codeShown = true;
        updateState();
    }

    // a new address and new secrets, with a client key if one is required
    private void newCode(boolean clientKeyRequired) {
        try {
            pairingService.disable();
            pairingService.enable(clientKeyRequired);
        } finally {
            UserThread.execute(this::updateState); // once the service has cleared the address of the replaced code
        }
    }

    private void updateState() {
        String address = pairingService.addressProperty().get();
        String error = pairingService.errorMessageProperty().get();
        boolean available = pairingService.isAvailable();
        boolean enabled = available && pairingService.isEnabled();
        boolean ready = enabled && address != null;
        boolean shown = ready && codeShown;
        String clientKey = pairingService.getClientKey();

        if (!available) infoLabel.setText(Res.get("account.pairing.unavailable"));
        else if (!enabled) infoLabel.setText(Res.get("account.pairing.info"));
        else if (error != null) infoLabel.setText(Res.get("account.pairing.error", error));
        else infoLabel.setText(Res.get("account.pairing.preparing"));
        if (enabled && !ready && error == null) busyAnimation.play();
        else busyAnimation.stop();

        show(infoLabel, !ready);
        show(enableButton, available && !enabled);
        show(codePane, ready);
        show(stepsLabel, ready);
        show(fieldsBox, shown);
        show(clientKeyBox, shown && !clientKey.isEmpty());
        show(warningLabel, shown);
        show(linksBox, enabled);
        showCodeButton.setVisible(!shown);
        clientKeyLink.setText(Res.get(clientKey.isEmpty() ? "account.pairing.addKey" : "account.pairing.removeKey"));

        String password = pairingService.getPassword();
        String code = address + ";" + password + (clientKey.isEmpty() ? "" : ";" + clientKey);
        qrCodeImageView.setImage(ready ? new Image(new ByteArrayInputStream(GUIUtil.generateQrCodePng(shown ? code : HIDDEN_CODE, 300, 300))) : null);
        qrCodeImageView.setEffect(shown ? null : new GaussianBlur(20));
        addressTextField.setText(shown ? address : "");
        passwordTextField.setText(shown ? password : "");
        clientKeyTextField.setText(shown ? clientKey : "");
    }

    private static void show(Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }
}
