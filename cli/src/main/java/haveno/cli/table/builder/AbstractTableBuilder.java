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

package haveno.cli.table.builder;

import haveno.cli.table.Table;
import haveno.proto.grpc.OfferInfo;

import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Abstract superclass for TableBuilder implementations.
 */
abstract class AbstractTableBuilder {

    protected final Predicate<OfferInfo> isTraditionalOffer = (o) -> o.getBaseCurrencyCode().equals("XMR");

    // a custom name is shown after the method, as "Custom: Orange Money"
    protected final Function<OfferInfo, String> toPaymentMethod = (o) -> o.getCustomPaymentMethodName().isEmpty()
            ? o.getPaymentMethodShortName()
            : o.getPaymentMethodShortName() + ": " + o.getCustomPaymentMethodName();

    protected final TableType tableType;
    protected final List<?> protos;

    AbstractTableBuilder(TableType tableType, List<?> protos) {
        this.tableType = tableType;
        this.protos = protos;
        if (protos.isEmpty())
            throw new IllegalArgumentException("cannot build a table without rows");
    }

    public abstract Table build();
}
