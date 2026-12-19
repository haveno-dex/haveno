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

package haveno.core.trade.messages;

import com.google.common.primitives.Bytes;
import com.google.protobuf.ByteString;
import haveno.common.app.Version;
import haveno.common.crypto.Hash;
import haveno.common.proto.ProtoUtil;
import haveno.common.util.JsonExclude;
import haveno.core.account.sign.SignedWitness;
import haveno.core.account.witness.AccountAgeWitness;
import haveno.core.util.JsonUtil;
import haveno.network.p2p.NodeAddress;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;

import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Slf4j
@EqualsAndHashCode(callSuper = true)
@Getter
public final class PaymentReceivedMessage extends TradeMailboxMessage {
    private final NodeAddress senderNodeAddress;
    @Nullable
    private final String unsignedPayoutTxHex;
    @Nullable
    private final String signedPayoutTxHex;
    private final String updatedMultisigHex;
    private final boolean deferPublishPayout;
    @Nullable
    private final AccountAgeWitness buyerAccountAgeWitness;
    @Nullable
    private final SignedWitness buyerSignedWitness;
    @Nullable
    private final PaymentSentMessage paymentSentMessage;
    @Setter
    @Nullable
    private byte[] sellerSignature;
    @Setter
    @Nullable
    private String payoutTxId;
    // Signer chain proving the seller is a valid signer, so the receiver can validate locally (#2182).
    // Excluded from JSON so it's outside the seller signature (backward compatible); validated on receipt.
    @JsonExclude
    @EqualsAndHashCode.Exclude
    @Setter
    @Nullable
    private List<SignedWitness> signerChain;
    // Separate authorization for the arbitrator, excluded from the original receipt signature.
    @JsonExclude
    @Setter
    @Nullable
    private byte[] arbitratorPayoutSignature;

    public PaymentReceivedMessage(String tradeId,
                                    NodeAddress senderNodeAddress,
                                    String uid,
                                    String unsignedPayoutTxHex,
                                    String signedPayoutTxHex,
                                    String updatedMultisigHex,
                                    boolean deferPublishPayout,
                                    AccountAgeWitness buyerAccountAgeWitness,
                                    @Nullable SignedWitness buyerSignedWitness,
                                    @Nullable PaymentSentMessage paymentSentMessage,
                                    @Nullable String payoutTxId) {
        this(tradeId,
                senderNodeAddress,
                uid,
                Version.getP2PMessageVersion(),
                unsignedPayoutTxHex,
                signedPayoutTxHex,
                updatedMultisigHex,
                deferPublishPayout,
                buyerAccountAgeWitness,
                buyerSignedWitness,
                paymentSentMessage,
                payoutTxId);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // PROTO BUFFER
    ///////////////////////////////////////////////////////////////////////////////////////////

    private PaymentReceivedMessage(String tradeId,
                                     NodeAddress senderNodeAddress,
                                     String uid,
                                     String messageVersion,
                                     String unsignedPayoutTxHex,
                                     String signedPayoutTxHex,
                                     String updatedMultisigHex,
                                     boolean deferPublishPayout,
                                     AccountAgeWitness buyerAccountAgeWitness,
                                     @Nullable SignedWitness buyerSignedWitness,
                                     PaymentSentMessage paymentSentMessage,
                                     @Nullable String payoutTxId) {
        super(messageVersion, tradeId, uid);
        this.senderNodeAddress = senderNodeAddress;
        this.unsignedPayoutTxHex = unsignedPayoutTxHex;
        this.signedPayoutTxHex = signedPayoutTxHex;
        this.updatedMultisigHex = updatedMultisigHex;
        this.deferPublishPayout = deferPublishPayout;
        this.paymentSentMessage = paymentSentMessage;
        this.buyerAccountAgeWitness = buyerAccountAgeWitness;
        this.buyerSignedWitness = buyerSignedWitness;
        this.payoutTxId = payoutTxId;
    }

    @Override
    public protobuf.NetworkEnvelope toProtoNetworkEnvelope() {
        protobuf.PaymentReceivedMessage.Builder builder = protobuf.PaymentReceivedMessage.newBuilder()
                .setTradeId(offerId)
                .setSenderNodeAddress(senderNodeAddress.toProtoMessage())
                .setUid(uid)
                .setDeferPublishPayout(deferPublishPayout);
        Optional.ofNullable(updatedMultisigHex).ifPresent(e -> builder.setUpdatedMultisigHex(updatedMultisigHex));
        Optional.ofNullable(unsignedPayoutTxHex).ifPresent(e -> builder.setUnsignedPayoutTxHex(unsignedPayoutTxHex));
        Optional.ofNullable(signedPayoutTxHex).ifPresent(e -> builder.setSignedPayoutTxHex(signedPayoutTxHex));
        Optional.ofNullable(buyerAccountAgeWitness).ifPresent(buyerAccountAgeWitness -> builder.setBuyerAccountAgeWitness(buyerAccountAgeWitness.toProtoAccountAgeWitness()));
        Optional.ofNullable(buyerSignedWitness).ifPresent(buyerSignedWitness -> builder.setBuyerSignedWitness(buyerSignedWitness.toProtoSignedWitness()));
        Optional.ofNullable(paymentSentMessage).ifPresent(e -> builder.setPaymentSentMessage(paymentSentMessage.toProtoNetworkEnvelope().getPaymentSentMessage()));
        Optional.ofNullable(sellerSignature).ifPresent(e -> builder.setSellerSignature(ByteString.copyFrom(e)));
        Optional.ofNullable(payoutTxId).ifPresent(builder::setPayoutTxId);
        Optional.ofNullable(signerChain).ifPresent(chain -> chain.forEach(signedWitness -> builder.addSignerChain(signedWitness.toProtoSignedWitness())));
        Optional.ofNullable(arbitratorPayoutSignature).ifPresent(e -> builder.setArbitratorPayoutSignature(ByteString.copyFrom(e)));
        return getNetworkEnvelopeBuilder().setPaymentReceivedMessage(builder).build();
    }

    public static PaymentReceivedMessage fromProto(protobuf.PaymentReceivedMessage proto, String messageVersion) {
        // There is no method to check for a nullable non-primitive data type object but we know that all fields
        // are empty/null, so we check for the signature to see if we got a valid buyerSignedWitness.
        protobuf.AccountAgeWitness protoAccountAgeWitness = proto.getBuyerAccountAgeWitness();
        AccountAgeWitness buyerAccountAgeWitness = protoAccountAgeWitness.getHash().isEmpty() ? null : AccountAgeWitness.fromProto(protoAccountAgeWitness);
        protobuf.SignedWitness protoSignedWitness = proto.getBuyerSignedWitness();
        SignedWitness buyerSignedWitness = !protoSignedWitness.getSignature().isEmpty() ?
                SignedWitness.fromProto(protoSignedWitness) :
                null;
        PaymentReceivedMessage message = new PaymentReceivedMessage(proto.getTradeId(),
                NodeAddress.fromProto(proto.getSenderNodeAddress()),
                proto.getUid(),
                messageVersion,
                ProtoUtil.stringOrNullFromProto(proto.getUnsignedPayoutTxHex()),
                ProtoUtil.stringOrNullFromProto(proto.getSignedPayoutTxHex()),
                ProtoUtil.stringOrNullFromProto(proto.getUpdatedMultisigHex()),
                proto.getDeferPublishPayout(),
                buyerAccountAgeWitness,
                buyerSignedWitness,
                proto.hasPaymentSentMessage() ? PaymentSentMessage.fromProto(proto.getPaymentSentMessage(), messageVersion) : null,
                ProtoUtil.stringOrNullFromProto(proto.getPayoutTxId()));
        message.setSellerSignature(ProtoUtil.byteArrayOrNullFromProto(proto.getSellerSignature()));
        message.setArbitratorPayoutSignature(ProtoUtil.byteArrayOrNullFromProto(proto.getArbitratorPayoutSignature()));
        message.setSignerChain(proto.getSignerChainList().isEmpty() ? null :
                proto.getSignerChainList().stream().map(SignedWitness::fromProto).collect(Collectors.toList()));
        return message;
    }

    public byte[] getArbitratorPayoutSignaturePayload(byte[] contractHash) {
        // bind the signed receipt to the contract, with a prefix impossible in a UTF-8 offer id
        return Bytes.concat(new byte[]{(byte) 0xff}, "Haveno:ArbitratorPayout:v1".getBytes(StandardCharsets.US_ASCII),
                contractHash, Hash.getSha256Hash(JsonUtil.objectToJson(this)));
    }

    @Override
    public String toString() {
        return "PaymentReceivedMessage{" +
                "\n     senderNodeAddress=" + senderNodeAddress +
                ",\n     buyerSignedWitness=" + buyerSignedWitness +
                ",\n     unsignedPayoutTxHex=" + unsignedPayoutTxHex +
                ",\n     signedPayoutTxHex=" + signedPayoutTxHex +
                ",\n     updatedMultisigHex=" + (updatedMultisigHex == null ? null : updatedMultisigHex.substring(0, Math.max(updatedMultisigHex.length(), 1000))) +
                ",\n     deferPublishPayout=" + deferPublishPayout +
                ",\n     paymentSentMessage=" + paymentSentMessage +
                ",\n     sellerSignature=" + sellerSignature +
                ",\n     payoutTxId=" + payoutTxId +
                ",\n     signerChain.size=" + (signerChain == null ? 0 : signerChain.size()) +
                "\n} " + super.toString();
    }
}
