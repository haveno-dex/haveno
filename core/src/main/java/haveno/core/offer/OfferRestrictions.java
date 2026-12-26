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

package haveno.core.offer;

import com.google.common.primitives.Bytes;
import haveno.common.app.Capabilities;
import haveno.common.app.Capability;
import haveno.common.config.Config;
import haveno.common.crypto.Hash;
import haveno.common.crypto.PubKeyRing;
import haveno.common.util.Utilities;
import haveno.core.monetary.Price;
import haveno.core.monetary.Volume;
import haveno.core.payment.payload.PaymentMethod;
import haveno.core.trade.HavenoUtils;
import haveno.core.util.VolumeUtil;
import haveno.core.xmr.wallet.Restrictions;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.Map;
import java.util.regex.Pattern;

public class OfferRestrictions {
    private static final Pattern OFFER_ID = Pattern.compile("[a-zA-Z0-9]{5,8}-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}-[0-9]{1,10}");

    // The date when traders who have not upgraded to a Tor v3 Node Address cannot take offers and their offers become
    // invisible.
    private static final Date REQUIRE_TOR_NODE_ADDRESS_V3_DATE = Utilities.getUTCDate(2021, GregorianCalendar.AUGUST, 15);

    public static boolean requiresNodeAddressUpdate() {
        return new Date().after(REQUIRE_TOR_NODE_ADDRESS_V3_DATE) && Config.baseCurrencyNetwork().isMainnet();
    }

    public static boolean isValidOfferId(String id) {
        return id != null && OFFER_ID.matcher(id).matches();
    }

    // an id whose uuid is not random (version 4) must name its maker
    public static boolean isValidOfferId(String id, PubKeyRing maker) {
        if (!isValidOfferId(id)) return false;
        int hashIndex = id.indexOf('-') + 9;
        return id.charAt(hashIndex + 6) == '4' || id.startsWith(getOfferIdHash(id.substring(0, hashIndex), maker), hashIndex);
    }

    // the uuid of an offer id ends with a hash of the id's start and its maker's keys, as uuid version 8
    public static String getOfferIdHash(String idStart, PubKeyRing maker) {
        String hash = Utilities.encodeToHex(Hash.getSha256Hash(Bytes.concat(idStart.getBytes(StandardCharsets.UTF_8), maker.toProtoMessage().toByteArray())));
        return "-" + hash.substring(0, 4) + "-8" + hash.substring(4, 7) + "-" + hash.substring(7, 11) + "-" + hash.substring(11, 23);
    }

    public static boolean isValidMarketPriceMargin(OfferDirection direction, double margin) {
        if (direction == OfferDirection.BUY) return margin >= -1 && margin < 1;
        if (direction == OfferDirection.SELL) return margin > -1 && margin <= 1;
        return false;
    }

    // amounts must be in range, and at a fixed price they must give a positive trade volume
    public static boolean hasValidAmounts(OfferPayload offerPayload) {
        if (offerPayload.getMinAmount() < Restrictions.getMinTradeAmount().longValueExact() || offerPayload.getMinAmount() > offerPayload.getAmount()) return false;
        if (offerPayload.isUseMarketBasedPrice()) return true;
        try {
            Offer offer = new Offer(offerPayload);
            Price price = offer.getPrice();
            Volume minVolume = VolumeUtil.getAdjustedVolume(price.getVolumeByAmount(offer.getMinAmount()), offerPayload.getPaymentMethodId());
            Volume volume = VolumeUtil.getAdjustedVolume(price.getVolumeByAmount(offer.getAmount()), offerPayload.getPaymentMethodId());
            return minVolume.getValue() > 0 && volume.getValue() > 0;
        } catch (IllegalArgumentException | ArithmeticException e) {
            return false;
        }
    }

    // signed accounts only protect against chargebacks, so takers can only be required to have one on sell offers with chargeback risk
    public static boolean canRequireSignedTaker(OfferDirection direction, PaymentMethod paymentMethod, String currencyCode) {
        return direction == OfferDirection.SELL && PaymentMethod.hasChargebackRisk(paymentMethod, currencyCode);
    }

    public static BigInteger TOLERATED_SMALL_TRADE_AMOUNT = HavenoUtils.xmrToAtomicUnits(3);

    static boolean hasOfferMandatoryCapability(Offer offer, Capability mandatoryCapability) {
        Map<String, String> extraDataMap = offer.getExtraDataMap();
        if (extraDataMap != null && extraDataMap.containsKey(OfferPayload.CAPABILITIES)) {
            String commaSeparatedOrdinals = extraDataMap.get(OfferPayload.CAPABILITIES);
            Capabilities capabilities = Capabilities.fromStringList(commaSeparatedOrdinals);
            return Capabilities.hasMandatoryCapability(capabilities, mandatoryCapability);
        }
        return false;
    }
}
