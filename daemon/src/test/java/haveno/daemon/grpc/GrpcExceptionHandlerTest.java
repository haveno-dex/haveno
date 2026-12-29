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

package haveno.daemon.grpc;

import haveno.common.UserThread;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class GrpcExceptionHandlerTest {

    private static final Logger log = LoggerFactory.getLogger(GrpcExceptionHandlerTest.class);

    private final List<Throwable> errors = new ArrayList<>();
    private final StreamObserver<Object> responseObserver = new StreamObserver<>() {
        @Override
        public void onNext(Object reply) {
        }

        @Override
        public void onError(Throwable t) {
            errors.add(t);
        }

        @Override
        public void onCompleted() {
        }
    };
    private final GrpcExceptionHandler handler = new GrpcExceptionHandler();

    @Test
    public void testErrorIsRethrownOffTheUserThreadOnly() throws InterruptedException {
        ExecutorService userExecutor = Executors.newSingleThreadExecutor();
        Executor previousExecutor = UserThread.getExecutor();
        UserThread.setExecutor(userExecutor);
        try {
            // bind the user thread identity to the executor, apart from the test thread
            CountDownLatch bound = new CountDownLatch(1);
            UserThread.execute(bound::countDown);
            bound.await();

            // on the user thread the client is answered and nothing is thrown
            UserThread.await(() -> handler.handleException(log, new IllegalStateException("not ready"), responseObserver));
            assertEquals(1, errors.size());

            // off the user thread the client is answered and the error is rethrown
            assertThrows(StatusRuntimeException.class, () -> handler.handleException(log, new IllegalStateException("not ready"), responseObserver));
            assertEquals(2, errors.size());
        } finally {
            UserThread.setExecutor(previousExecutor);
            userExecutor.shutdownNow();
        }
    }
}
