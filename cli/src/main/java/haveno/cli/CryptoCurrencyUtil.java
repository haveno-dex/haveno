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

package haveno.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class CryptoCurrencyUtil {

    public static boolean apiDoesSupportCryptoCurrency(String currencyCode) {
        return getSupportedCryptoCurrencies().contains(currencyCode.toUpperCase(Locale.ROOT));
    }

    // Keep in sync with haveno.core.locale.CurrencyUtil.getMainCryptoCurrencies().
    public static List<String> getSupportedCryptoCurrencies() {
        final List<String> result = new ArrayList<>();
        result.add("BTC");
        result.add("BCH");
        result.add("ETH");
        result.add("LTC");
        result.add("DAI-ERC20");
        result.add("USDT-ERC20");
        result.add("USDT-TRC20");
        result.add("USDC-ERC20");
        result.sort(String::compareTo);
        return result;
    }
}
