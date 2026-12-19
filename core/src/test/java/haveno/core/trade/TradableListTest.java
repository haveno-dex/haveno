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

package haveno.core.trade;

import haveno.common.crypto.Encryption;
import haveno.common.crypto.PubKeyRing;
import haveno.common.crypto.Sig;
import haveno.core.offer.Offer;
import haveno.core.offer.OfferPayload;
import haveno.core.offer.OpenOffer;
import haveno.core.trade.protocol.ProcessModel;
import haveno.core.xmr.wallet.XmrWalletService;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static protobuf.PersistableEnvelope.MessageCase.TRADABLE_LIST;

public class TradableListTest {

    @Test
    public void testPendingTradeKeepsLegacyTurkishOfferIdAndWallet() {
        PubKeyRing keys = new PubKeyRing(Sig.generateKeyPair().getPublic(), Encryption.generateKeyPair().getPublic());
        XmrWalletService wallets = mock(XmrWalletService.class);
        for (String prefix : List.of("VYQ\u0130IADR", "pbsn\u0131f5")) {
            String id = prefix + "-297f350e-9409-454c-9c84-c2c893e1bc4d-1140";
            Offer offer = new Offer(OfferPayload.fromProto(protobuf.OfferPayload.newBuilder()
                    .setId(id).setPubKeyRing(keys.toProtoMessage()).setDirection(protobuf.OfferDirection.SELL)
                    .setBaseCurrencyCode("XMR").setCounterCurrencyCode("USD").setPaymentMethodId("ZELLE").build()));
            Trade trade = new SellerAsMakerTrade(offer, BigInteger.ONE, 100, wallets,
                    new ProcessModel(id, "account", keys), "uid", null, null, null, null);
            trade.getMaker().setDepositTxHash("maker");
            trade.getTaker().setDepositTxHash("taker");
            trade.setState(Trade.State.DEPOSIT_TXS_UNLOCKED_IN_BLOCKCHAIN);
            TradableList<Trade> pending = new TradableList<>(List.of(trade));
            protobuf.PersistableEnvelope message = (protobuf.PersistableEnvelope) pending.toProtoMessage();
            Trade restored = (Trade) TradableList.fromProto(message.getTradableList(), null, wallets).getList().get(0);
            assertTrue(restored.isDepositsUnlocked());
            assertEquals(id, restored.getId());
            assertEquals(id, restored.getProcessModel().getOfferId());
            assertEquals("xmr_trade_" + prefix + "_uid", restored.getWalletName());
        }
    }

    @Test
    public void protoTesting() {
        OfferPayload offerPayload = mock(OfferPayload.class, RETURNS_DEEP_STUBS);
        TradableList<OpenOffer> openOfferTradableList = new TradableList<>();
        protobuf.PersistableEnvelope message = (protobuf.PersistableEnvelope) openOfferTradableList.toProtoMessage();
        assertEquals(message.getMessageCase(), TRADABLE_LIST);

        // test adding an OpenOffer and convert toProto
        Offer offer = new Offer(offerPayload);
        OpenOffer openOffer = new OpenOffer(offer, 0, false);
        openOfferTradableList.add(openOffer);
        message = (protobuf.PersistableEnvelope) openOfferTradableList.toProtoMessage();
        assertEquals(message.getMessageCase(), TRADABLE_LIST);
        assertEquals(1, message.getTradableList().getTradableList().size());
    }
}
