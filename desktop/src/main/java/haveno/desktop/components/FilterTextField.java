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

package haveno.desktop.components;

import de.jensd.fx.glyphs.materialdesignicons.MaterialDesignIcon;
import haveno.core.locale.Res;
import haveno.desktop.util.Accessibility;
import haveno.desktop.util.FormBuilder;
import javafx.scene.control.Button;
import javafx.scene.control.Skin;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.Region;
import javafx.scene.text.Text;

/**
 * Pill shaped text field for filtering a list, with a leading search icon and a trailing clear button.
 */
public class FilterTextField extends InputTextField {

    private static final double ICON_GAP = 6; // space between the icon and the text

    private final Text icon = FormBuilder.getIcon(MaterialDesignIcon.MAGNIFY, "1.231em");
    private final Region clearButton = createClearButton(this);

    public FilterTextField() {
        getStyleClass().add("filter-pill");
        icon.getStyleClass().add("filter-icon");
        icon.setManaged(false);
        icon.setMouseTransparent(true); // clicks reach the field beneath
        Accessibility.mute(icon);
        clearButton.setManaged(false);
        clearButton.visibleProperty().addListener(observable -> requestLayout());
    }

    // show a clear button while the field has text; Escape clears from the field
    public static Region createClearButton(TextField field) {
        Text icon = FormBuilder.getIcon(MaterialDesignIcon.CLOSE);
        Accessibility.mute(icon);
        Button button = new Button("", icon);
        button.getStyleClass().add("search-clear-button");
        Accessibility.setName(button, Res.get("shared.clearSearch"));
        button.setFocusTraversable(false); // the field is the tab stop for this search control
        button.setMaxWidth(Region.USE_PREF_SIZE);
        button.setMaxHeight(Double.MAX_VALUE);
        button.visibleProperty().bind(field.textProperty().isNotEmpty());
        button.setOnAction(event -> {
            field.clear();
            field.requestFocus();
        });
        field.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() != KeyCode.ESCAPE || field.getLength() == 0) return;
            field.clear();
            event.consume();
        });
        return button;
    }

    // the skin looks up its own nodes by position, so the icon and clear button join after them
    @Override
    protected Skin<?> createDefaultSkin() {
        Skin<?> skin = new JFXTextFieldSkinHavenoStyle<>(this, 0) {
            // the text ends where the clear button starts while it shows
            @Override
            protected void layoutChildren(double x, double y, double w, double h) {
                super.layoutChildren(x, y, clearButton.isVisible() ? clearButton.getLayoutX() - x : w, h);
            }
        };
        if (icon.getParent() == null) getChildren().addAll(icon, clearButton);
        return skin;
    }

    // the clear button takes the right end, the icon the end of the left padding the stylesheet reserves for it
    @Override
    protected void layoutChildren() {
        double clearWidth = clearButton.prefWidth(-1);
        clearButton.resizeRelocate(getWidth() - clearWidth, 0, clearWidth, getHeight());
        super.layoutChildren();
        icon.relocate(snapPositionX(snappedLeftInset() - ICON_GAP - icon.getLayoutBounds().getWidth()),
                snapPositionY((getHeight() - icon.getLayoutBounds().getHeight()) / 2));
    }
}
