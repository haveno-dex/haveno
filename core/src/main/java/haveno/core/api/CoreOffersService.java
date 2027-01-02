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

package haveno.core.api;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import haveno.common.app.Version;
import haveno.common.crypto.KeyRing;
import haveno.common.handlers.ErrorMessageHandler;
import haveno.common.handlers.ResultHandler;
import static haveno.common.util.MathUtils.roundDoubleToLong;
import static haveno.common.util.MathUtils.scaleUpByPowerOf10;
import haveno.common.util.Utilities;
import haveno.core.locale.CurrencyUtil;
import haveno.core.monetary.CryptoMoney;
import haveno.core.monetary.Price;
import haveno.core.monetary.TraditionalMoney;
import haveno.core.offer.CreateOfferService;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferBookService;
import haveno.core.offer.OfferDirection;
import static haveno.core.offer.OfferDirection.BUY;
import haveno.core.offer.OfferFilterService;
import haveno.core.offer.OfferFilterService.Result;
import haveno.core.offer.OfferPayload;
import haveno.core.offer.OfferRestrictions;
import haveno.core.offer.OfferUtil;
import haveno.core.offer.OpenOffer;
import haveno.core.offer.OpenOfferManager;
import haveno.core.offer.placeoffer.tasks.ValidateOffer;
import haveno.core.payment.PaymentAccount;
import haveno.core.proto.persistable.CorePersistenceProtoResolver;
import haveno.core.provider.price.PriceFeedService;
import haveno.core.trade.HavenoUtils;

import static haveno.core.payment.PaymentAccountUtil.isPaymentAccountValidForNewOffer;
import haveno.core.user.User;
import haveno.core.util.PriceUtil;
import haveno.core.xmr.wallet.Restrictions;
import static java.lang.String.format;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.bitcoinj.core.Transaction;

@Singleton
@Slf4j
public class CoreOffersService {

    private static final long WAIT_FOR_EDIT_REMOVAL_MS = 5000;

    private final Supplier<Comparator<Offer>> priceComparator =
        () -> Comparator.comparing(
                Offer::getPrice,
                Comparator.nullsLast(Comparator.naturalOrder())
        );
    private final Supplier<Comparator<OpenOffer>> openOfferPriceComparator =
        () -> Comparator.comparing(
                openOffer -> openOffer.getOffer().getPrice(),
                Comparator.nullsLast(Comparator.naturalOrder())
        );
    private final Supplier<Comparator<Offer>> reversePriceComparator =
        () -> Comparator.comparing(
                Offer::getPrice,
                Comparator.nullsLast(Comparator.naturalOrder())
        ).reversed();

    private final CoreContext coreContext;
    private final KeyRing keyRing;
    // Dependencies on core api services in this package must be kept to an absolute
    // minimum, but some trading functions require an unlocked wallet's key, so an
    // exception is made in this case.
    private final CoreWalletsService coreWalletsService;
    private final CreateOfferService createOfferService;
    private final OfferBookService offerBookService;
    private final OfferFilterService offerFilter;
    private final OpenOfferManager openOfferManager;
    private final User user;
    private final PriceFeedService priceFeedService;
    private final CorePersistenceProtoResolver corePersistenceProtoResolver;

    @Inject
    public CoreOffersService(CoreContext coreContext,
                             KeyRing keyRing,
                             CoreWalletsService coreWalletsService,
                             CreateOfferService createOfferService,
                             OfferBookService offerBookService,
                             OfferFilterService offerFilter,
                             OpenOfferManager openOfferManager,
                             OfferUtil offerUtil,
                             User user,
                             PriceFeedService priceFeedService,
                             CorePersistenceProtoResolver corePersistenceProtoResolver) {
        this.coreContext = coreContext;
        this.keyRing = keyRing;
        this.coreWalletsService = coreWalletsService;
        this.createOfferService = createOfferService;
        this.offerBookService = offerBookService;
        this.offerFilter = offerFilter;
        this.openOfferManager = openOfferManager;
        this.user = user;
        this.priceFeedService = priceFeedService;
        this.corePersistenceProtoResolver = corePersistenceProtoResolver;
    }

    // excludes my offers
    List<Offer> getOffers() {
        List<Offer> offers = new ArrayList<>(offerBookService.getOffers()).stream()
                .filter(o -> !o.isMyOffer(keyRing))
                .filter(o -> {
                    Result result = offerFilter.canTakeOffer(o, true); // taken through the api
                    return result.isValid() || result == Result.HAS_NO_PAYMENT_ACCOUNT_VALID_FOR_OFFER ||
                            result == Result.HAS_NO_SIGNED_PAYMENT_ACCOUNT;
                })
                .collect(Collectors.toList());
        return offers;
    }

    List<Offer> getOffers(String direction, String currencyCode) {
        return getOffers().stream()
                .filter(o -> offerMatchesDirectionAndCurrency(o, direction, currencyCode))
                .sorted(priceComparator(direction))
                .collect(Collectors.toList());
    }

    Offer getOffer(String id) {
        return getOffers().stream()
                .filter(o -> o.getId().equals(id))
                .findAny().orElseThrow(() ->
                        new IllegalStateException(format("offer with id '%s' not found", id)));
    }

    // an edit keeps the id of an offer, so a payload hash names the offer as it was listed
    Offer getOffer(String id, String payloadHash) {
        if (payloadHash.isEmpty()) throw new IllegalArgumentException("offer payload hash is required");
        Offer offer = getOffer(id);
        if (!payloadHash.equalsIgnoreCase(Utilities.encodeToHex(offer.getOfferPayloadHash()))) {
            throw new IllegalStateException(format("offer with id '%s' and payload hash '%s' not found", id, payloadHash));
        }

        // next to the desktop a take gets its own instance, since the desktop cancels the availability check of a listed offer
        if (!coreContext.isApiUser()) {
            offer = new Offer(offer.getOfferPayload());
            offer.setPriceFeedService(priceFeedService);
        }
        return offer;
    }

    List<OpenOffer> getMyOffers() {
        return openOfferManager.getOpenOffers().stream()
                .filter(o -> o.getOffer().isMyOffer(keyRing))
                .collect(Collectors.toList());
    };

    List<OpenOffer> getMyOffers(String direction, String currencyCode) {
        return getMyOffers().stream()
                .filter(o -> offerMatchesDirectionAndCurrency(o.getOffer(), direction, currencyCode))
                .sorted(openOfferPriceComparator(direction))
                .collect(Collectors.toList());
    }

    OpenOffer getMyOffer(String id) {
        return openOfferManager.getOpenOffer(id)
                .filter(open -> open.getOffer().isMyOffer(keyRing))
                .orElseThrow(() ->
                        new IllegalStateException(format("openoffer with id '%s' not found", id)));
    }

    void postOffer(String currencyCode,
                             String directionAsString,
                             String priceAsString,
                             boolean useMarketBasedPrice,
                             double marketPriceMarginPct,
                             long amountAsLong,
                             long minAmountAsLong,
                             double securityDepositPct,
                             String triggerPriceAsString,
                             boolean reserveExactAmount,
                             String paymentAccountId,
                             boolean isPrivateOffer,
                             boolean buyerAsTakerWithoutDeposit,
                             boolean requireSignedTaker,
                             String extraInfo,
                             String sourceOfferId,
                             Consumer<Offer> resultHandler,
                             ErrorMessageHandler errorMessageHandler) {
        coreWalletsService.verifyWalletsAreAvailable();
        coreWalletsService.verifyEncryptedWalletIsUnlocked();

        // clone offer if sourceOfferId given
        if (!sourceOfferId.isEmpty()) {
            cloneOffer(sourceOfferId,
                    currencyCode,
                    priceAsString,
                    useMarketBasedPrice,
                    marketPriceMarginPct,
                    triggerPriceAsString,
                    paymentAccountId,
                    extraInfo,
                    resultHandler,
                    errorMessageHandler);
            return;
        }

        // get payment account
        PaymentAccount paymentAccount = user.getPaymentAccount(paymentAccountId);
        if (paymentAccount == null) throw new IllegalArgumentException(format("Payment account with id %s not found", paymentAccountId));

        // get trade currency (default to payment account's single trade currency)
        if (currencyCode.isEmpty() && paymentAccount.getSingleTradeCurrency() != null) {
            currencyCode = paymentAccount.getSingleTradeCurrency().getCode();
        }

        // create new offer
        String upperCaseCurrencyCode = currencyCode.toUpperCase(Locale.ROOT);
        String offerId = createOfferService.getRandomOfferId();
        OfferDirection direction = OfferDirection.valueOf(directionAsString.toUpperCase());
        Price price = priceAsString.isEmpty() ? null : Price.valueOf(upperCaseCurrencyCode, priceStringToLong(priceAsString, upperCaseCurrencyCode));
        BigInteger amount = BigInteger.valueOf(amountAsLong);
        BigInteger minAmount = BigInteger.valueOf(minAmountAsLong);
        Offer offer = createOfferService.createAndGetOffer(offerId,
                direction,
                upperCaseCurrencyCode,
                amount,
                minAmount,
                price,
                useMarketBasedPrice,
                marketPriceMarginPct,
                securityDepositPct,
                paymentAccount,
                isPrivateOffer,
                buyerAsTakerWithoutDeposit,
                requireSignedTaker,
                extraInfo);

        verifyPaymentAccountIsValidForNewOffer(offer, paymentAccount);

        placeOffer(offer,
                triggerPriceAsString,
                true,
                reserveExactAmount,
                null,
                transaction -> resultHandler.accept(offer),
                errorMessageHandler);
    }

    private void cloneOffer(String sourceOfferId,
                    String currencyCode,
                    String priceAsString,
                    boolean useMarketBasedPrice,
                    double marketPriceMarginPct,
                    String triggerPriceAsString,
                    String paymentAccountId,
                    String extraInfo,
                    Consumer<Offer> resultHandler,
                    ErrorMessageHandler errorMessageHandler) {

        // get source offer
        OpenOffer sourceOpenOffer = getMyOffer(sourceOfferId);
        Offer sourceOffer = sourceOpenOffer.getOffer();

        // get payment account
        if (paymentAccountId.isEmpty()) paymentAccountId = sourceOffer.getOfferPayload().getMakerPaymentAccountId();
        PaymentAccount paymentAccount = user.getPaymentAccount(paymentAccountId);
        if (paymentAccount == null) throw new IllegalArgumentException(format("Payment account with id %s not found", paymentAccountId));

        // get trade currency
        if (currencyCode.isEmpty()) {
            if (paymentAccountId.equals(sourceOffer.getOfferPayload().getMakerPaymentAccountId())) {
                currencyCode = sourceOffer.getOfferPayload().getCurrencyCode();
            } else if (paymentAccount.getSingleTradeCurrency() != null) {
                currencyCode = paymentAccount.getSingleTradeCurrency().getCode();
            }
        }
        if (currencyCode.isEmpty()) throw new IllegalArgumentException("Must provide currency code");
        String upperCaseCurrencyCode = currencyCode.toUpperCase(Locale.ROOT);

        // get price (default to source price)
        Price price = useMarketBasedPrice ? null : priceAsString.isEmpty() ? sourceOffer.isUseMarketBasedPrice() ? null : sourceOffer.getPrice() : Price.parse(upperCaseCurrencyCode, priceAsString);
        if (price == null) useMarketBasedPrice = true;

        // get extra info
        if (extraInfo.isEmpty()) extraInfo = sourceOffer.getOfferPayload().getExtraInfo();

        // create cloned offer
        Offer offer = createOfferService.createClonedOffer(sourceOffer,
                upperCaseCurrencyCode,
                price,
                useMarketBasedPrice,
                marketPriceMarginPct,
                paymentAccount,
                extraInfo);
        
        // verify cloned offer
        verifyPaymentAccountIsValidForNewOffer(offer, paymentAccount);

        // place offer
        placeOffer(offer,
                triggerPriceAsString,
                true,
                false, // ignored when cloning
                sourceOfferId,
                transaction -> resultHandler.accept(offer),
                errorMessageHandler);
    }

    void editOffer(String offerId,
                          String currencyCode,
                          String priceAsString,
                          boolean useMarketBasedPrice,
                          double marketPriceMarginPct,
                          String triggerPriceAsString,
                          String paymentAccountId,
                          String extraInfo,
                          Consumer<Offer> resultHandler, 
                          ErrorMessageHandler errorMessageHandler) {

        try {

            // check extra info length, which an edit can change without a new arbitrator signature
            if (extraInfo.length() > Restrictions.getMaxExtraInfoLength()) {
                throw new IllegalArgumentException("Extra info is too long. Max length is " + Restrictions.getMaxExtraInfoLength() + " but got " + extraInfo.length());
            }

            // collect offer info
            final OpenOffer openOffer = getMyOffer(offerId); 
            final Offer offer = openOffer.getOffer();
            final OfferPayload offerPayload = openOffer.getOffer().getOfferPayload();

            // cannot edit reserved offer
            if (openOffer.isReserved()) {
                throw new IllegalStateException("Cannot edit offer " + offer.getId() + " because it's reserved");
            }

            // cannot edit offer in edit mode, since the edit which ends last would replace the other
            if (openOfferManager.isInEditMode(openOffer)) {
                throw new IllegalStateException("Cannot edit offer " + offer.getId() + " because it's being edited");
            }
            // get payment account
            if (paymentAccountId.isEmpty()) paymentAccountId = offer.getOfferPayload().getMakerPaymentAccountId();
            PaymentAccount paymentAccount = user.getPaymentAccount(paymentAccountId);
            if (paymentAccount == null) throw new IllegalArgumentException(format("payment account with id %s not found", paymentAccountId)); // TODO: invoke error handler for this and other offer methods

            // get trade currency
            if (currencyCode.isEmpty()) {
                if (paymentAccountId.equals(offer.getOfferPayload().getMakerPaymentAccountId())) {
                    currencyCode = offer.getOfferPayload().getCurrencyCode();
                } else if (paymentAccount.getSingleTradeCurrency() != null) {
                    currencyCode = paymentAccount.getSingleTradeCurrency().getCode();
                }
            }
            if (currencyCode.isEmpty()) throw new IllegalArgumentException("Must provide currency code");
            String upperCaseCurrencyCode = currencyCode.toUpperCase(Locale.ROOT);

            // create edited offer
            Price price = priceAsString.isEmpty() ? null : Price.valueOf(upperCaseCurrencyCode, priceStringToLong(priceAsString, upperCaseCurrencyCode));
            final OfferPayload newOfferPayload = createOfferService.createAndGetOffer(offerId,
                    offer.getDirection(),
                    upperCaseCurrencyCode,
                    offer.getAmount(),
                    offer.getMinAmount(),
                    price,
                    useMarketBasedPrice,
                    marketPriceMarginPct,
                    offerPayload.getSellerSecurityDepositPct(),
                    paymentAccount,
                    offerPayload.isPrivateOffer(),
                    offer.hasBuyerAsTakerWithoutDeposit(),
                    offer.requiresSignedTaker() && OfferRestrictions.canRequireSignedTaker(offer.getDirection(), paymentAccount.getPaymentMethod(), upperCaseCurrencyCode),
                    extraInfo).getOfferPayload();
            Offer editedOffer = getEditedOffer(openOffer, newOfferPayload);

            // check the price terms before the offer is touched, since an offer which is found invalid later is canceled
            ValidateOffer.validateMarketPriceMargin(editedOffer);
            if (!OfferRestrictions.hasValidAmounts(editedOffer.getOfferPayload())) throw new IllegalArgumentException("Amounts are out of range or give no volume at the fixed price");

            // check the trigger price before the offer is touched, since a refused edit leaves the offer deactivated
            long triggerPriceAsLong = PriceUtil.getMarketPriceAsLong(triggerPriceAsString, upperCaseCurrencyCode);
            if (triggerPriceAsLong != 0 && editedOffer.getOfferPayload().getPrice() != 0) throw new IllegalArgumentException("Cannot set trigger price for fixed price offers.");

            // start edit offer
            OpenOffer.State initialState = openOffer.getState();
            openOfferManager.editOpenOfferStart(openOffer, () -> {
                try {

                    // wait for remove offer to propagate
                    // TODO: if offer edit is published too quickly, the remove message can be received after the add message, in which case the offer will be offline until the next offer refresh
                    HavenoUtils.waitFor(WAIT_FOR_EDIT_REMOVAL_MS);

                    // publish edited offer
                    openOfferManager.editOpenOfferPublish(editedOffer, triggerPriceAsLong, initialState, () -> {
                        Offer updatedEditedOffer = openOfferManager.getOpenOffer(offerId).get().getOffer(); // get latest offer
                        resultHandler.accept(updatedEditedOffer);
                    }, (errorMsg) -> {
                        errorMessageHandler.handleErrorMessage(errorMsg);
                    });
                } catch (Exception e) {
                    errorMessageHandler.handleErrorMessage(format("Error editing offer %s after start: %s", offerId, e.getMessage()));
                    return;
                }
            }, errorMessageHandler);
        } catch (Exception e) {
            errorMessageHandler.handleErrorMessage(format("Error editing offer %s: %s", offerId, e.getMessage()));
            return;
        }
    }

    public Offer getEditedOffer(OpenOffer openOffer, OfferPayload newOfferPayload) {
        // editedPayload is a merge of the original offerPayload and newOfferPayload
        // fields which are editable are merged in from newOfferPayload (such as payment account details)
        // fields which cannot change (most importantly XMR amount) are sourced from the original offerPayload
        final OfferPayload offerPayload = openOffer.getOffer().getOfferPayload();

        // maker fee cannot change
        double newMakerFee = HavenoUtils.getMakerFeePct(newOfferPayload.getCurrencyCode(), newOfferPayload.isBuyerAsTakerWithoutDeposit());
        if (openOffer.getOffer().getOfferPayload().getMakerFeePct() != newMakerFee) {
            throw new IllegalArgumentException("Cannot edit offer with different maker fee, original maker fee: " + openOffer.getOffer().getOfferPayload().getMakerFeePct() + ", new maker fee: " + newMakerFee);
        }

        final OfferPayload editedPayload = new OfferPayload(offerPayload.getId(),
                offerPayload.getDate(),
                offerPayload.getOwnerNodeAddress(),
                offerPayload.getPubKeyRing(),
                offerPayload.getDirection(),
                newOfferPayload.getPrice(),
                newOfferPayload.getMarketPriceMarginPct(),
                newOfferPayload.isUseMarketBasedPrice(),
                offerPayload.getAmount(),
                offerPayload.getMinAmount(),
                offerPayload.getMakerFeePct(),
                HavenoUtils.getTakerFeePct(newOfferPayload.getCurrencyCode(), newOfferPayload.isBuyerAsTakerWithoutDeposit()),
                offerPayload.getPenaltyFeePct(),
                offerPayload.getBuyerSecurityDepositPct(),
                offerPayload.getSellerSecurityDepositPct(),
                newOfferPayload.getBaseCurrencyCode(),
                newOfferPayload.getCounterCurrencyCode(),
                newOfferPayload.getPaymentMethodId(),
                newOfferPayload.getMakerPaymentAccountId(),
                newOfferPayload.getCountryCode(),
                newOfferPayload.getAcceptedCountryCodes(),
                newOfferPayload.getBankId(),
                newOfferPayload.getAcceptedBankIds(),
                Version.VERSION, // refresh version so outdated offers are re-signed
                offerPayload.getBlockHeightAtOfferCreation(),
                offerPayload.getMaxTradeLimit(),
                offerPayload.getMaxTradePeriod(),
                offerPayload.isUseAutoClose(),
                offerPayload.isUseReOpenAfterAutoClose(),
                offerPayload.getLowerClosePrice(),
                offerPayload.getUpperClosePrice(),
                offerPayload.isPrivateOffer(),
                offerPayload.getChallengeHash(),
                newOfferPayload.getExtraDataMap(),
                offerPayload.getProtocolVersion(),
                offerPayload.getArbitratorSigner(),
                offerPayload.getArbitratorSignature(),
                offerPayload.getReserveTxKeyImages(),
                newOfferPayload.getExtraInfo());

        Offer editedOffer = new Offer(editedPayload);
        editedOffer.setPriceFeedService(priceFeedService);
        editedOffer.setState(Offer.State.AVAILABLE);
        return editedOffer;
    }

    void deactivateOffer(String offerId, ResultHandler resultHandler, ErrorMessageHandler errorMessageHandler) {
        OpenOffer openOffer = getMyOffer(offerId);

        // an offer in edit mode returns to its state when the edit ends
        if (openOfferManager.isInEditMode(openOffer)) {
            errorMessageHandler.handleErrorMessage("Cannot deactivate offer " + offerId + " because it's being edited");
            return;
        }
        openOfferManager.deactivateOpenOffer(openOffer, false, () -> {

            // an offer which is still pending, reserved or available was not deactivated and would be posted all the same
            OpenOffer.State state = openOffer.getState();
            if (state == OpenOffer.State.PENDING || state == OpenOffer.State.RESERVED || state == OpenOffer.State.AVAILABLE) errorMessageHandler.handleErrorMessage("Cannot deactivate offer " + offerId + " because it was not available");
            else resultHandler.handleResult();
        }, errorMessageHandler);
    }

    void activateOffer(String offerId, ResultHandler resultHandler, ErrorMessageHandler errorMessageHandler) {
        openOfferManager.activateOpenOffer(getMyOffer(offerId), resultHandler, errorMessageHandler);
    }

    void cancelOffer(String id, ResultHandler resultHandler, ErrorMessageHandler errorMessageHandler) {
        Offer offer = getMyOffer(id).getOffer();
        openOfferManager.removeOffer(offer, resultHandler, errorMessageHandler);
    }

    // -------------------------- PRIVATE HELPERS -----------------------------

    private void verifyPaymentAccountIsValidForNewOffer(Offer offer, PaymentAccount paymentAccount) {
        if (!isPaymentAccountValidForNewOffer(offer, paymentAccount)) {
            String error = format("cannot create %s offer with payment account %s",
                    offer.getOfferPayload().getCounterCurrencyCode(),
                    paymentAccount.getId());
            throw new IllegalStateException(error);
        }
    }

    private void placeOffer(Offer offer,
                            String triggerPriceAsString,
                            boolean useSavingsWallet,
                            boolean reserveExactAmount,
                            String sourceOfferId,
                            Consumer<Transaction> resultHandler,
                            ErrorMessageHandler errorMessageHandler) {
        long triggerPriceAsLong = PriceUtil.getMarketPriceAsLong(triggerPriceAsString, offer.getCounterCurrencyCode());
        openOfferManager.placeOffer(offer,
                useSavingsWallet,
                triggerPriceAsLong,
                reserveExactAmount,
                true,
                sourceOfferId,
                resultHandler::accept,
                errorMessageHandler);
    }

    private boolean offerMatchesDirectionAndCurrency(Offer offer,
                                                     String direction,
                                                     String currencyCode) {
        if ("".equals(direction)) direction = null;
        if ("".equals(currencyCode)) currencyCode = null;
        var offerOfWantedDirection = direction == null || offer.getDirection().name().equalsIgnoreCase(direction);
        var offerInWantedCurrency = currencyCode == null || offer.getCounterCurrencyCode().equalsIgnoreCase(currencyCode);
        return offerOfWantedDirection && offerInWantedCurrency;
    }

    private Comparator<Offer> priceComparator(String direction) {
        // A buyer probably wants to see sell orders in price ascending order.
        // A seller probably wants to see buy orders in price descending order.
        return direction.equalsIgnoreCase(BUY.name())
                ? reversePriceComparator.get()
                : priceComparator.get();
    }

    private Comparator<OpenOffer> openOfferPriceComparator(String direction) {
        // A buyer probably wants to see sell orders in price ascending order.
        // A seller probably wants to see buy orders in price descending order.
        return direction.equalsIgnoreCase(OfferDirection.BUY.name())
                ? openOfferPriceComparator.get().reversed()
                : openOfferPriceComparator.get();
    }

    private long priceStringToLong(String priceAsString, String currencyCode) {
        int precision = CurrencyUtil.isTraditionalCurrency(currencyCode) ? TraditionalMoney.SMALLEST_UNIT_EXPONENT : CryptoMoney.SMALLEST_UNIT_EXPONENT;
        double priceAsDouble = new BigDecimal(priceAsString).doubleValue();
        double scaled = scaleUpByPowerOf10(priceAsDouble, precision);
        return roundDoubleToLong(scaled);
    }
}
