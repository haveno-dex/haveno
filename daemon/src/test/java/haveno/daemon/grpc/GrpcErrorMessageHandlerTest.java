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

package haveno.daemon.grpc;

import haveno.proto.grpc.TakeOfferReply;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import protobuf.AvailabilityResult;

import java.util.ArrayList;
import java.util.List;

import static haveno.proto.grpc.TradesGrpc.getTakeOfferMethod;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class GrpcErrorMessageHandlerTest {

    private final List<TakeOfferReply> replies = new ArrayList<>();
    private final List<Throwable> errors = new ArrayList<>();
    private final StreamObserver<TakeOfferReply> responseObserver = new StreamObserver<>() {
        @Override
        public void onNext(TakeOfferReply reply) {
            replies.add(reply);
        }

        @Override
        public void onError(Throwable t) {
            errors.add(t);
        }

        @Override
        public void onCompleted() {
        }
    };
    private final GrpcErrorMessageHandler handler = new GrpcErrorMessageHandler(getTakeOfferMethod().getFullMethodName(),
            responseObserver, new GrpcExceptionHandler(), LoggerFactory.getLogger(GrpcErrorMessageHandlerTest.class));

    @Test
    public void testFailedTakeIsAnsweredOnceWithoutThrowingToItsCaller() {
        handler.handleErrorMessage("Deposit tx is invalid");
        handler.handleErrorMessage("Trade protocol timed out");

        assertEquals(1, errors.size());
        assertTrue(errors.get(0).getMessage().contains("Deposit tx is invalid"));
        assertTrue(replies.isEmpty());
    }

    @Test
    public void testFailedTakeWithoutMessageIsAnswered() {
        handler.handleErrorMessage(null);

        assertEquals(1, errors.size());
    }

    @Test
    public void testUnavailableOfferIsAnsweredWithItsReason() {
        handler.handleErrorMessage("Offer is not available: OFFER_TAKEN");

        assertEquals(AvailabilityResult.OFFER_TAKEN, replies.get(0).getFailureReason().getAvailabilityResult());
        assertTrue(errors.isEmpty());
    }
}
