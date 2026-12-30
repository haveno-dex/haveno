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

package haveno.daemon.grpc.interceptor;

import haveno.core.api.CoreContext;
import haveno.proto.grpc.AccountGrpc;
import haveno.proto.grpc.ShutdownServerGrpc;
import haveno.proto.grpc.TradesGrpc;
import haveno.proto.grpc.WalletsGrpc;
import haveno.proto.grpc.XmrConnectionsGrpc;
import haveno.proto.grpc.XmrNodeGrpc;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.Status;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class DesktopCallInterceptorTest {

    private final CoreContext coreContext = new CoreContext();
    private final DesktopCallInterceptor interceptor = new DesktopCallInterceptor(coreContext);

    @Test
    public void testDesktopRefusesCallsWhichChangeItsState() {
        assertEquals(Status.Code.FAILED_PRECONDITION, call(AccountGrpc.getOpenAccountMethod()).getCode());
        assertEquals(Status.Code.FAILED_PRECONDITION, call(AccountGrpc.getBackupAccountMethod()).getCode());
        assertEquals(Status.Code.FAILED_PRECONDITION, call(WalletsGrpc.getUnlockWalletMethod()).getCode());
        assertEquals(Status.Code.FAILED_PRECONDITION, call(XmrConnectionsGrpc.getSetConnectionMethod()).getCode());
        assertEquals(Status.Code.FAILED_PRECONDITION, call(XmrConnectionsGrpc.getGetBestConnectionMethod()).getCode());
        assertEquals(Status.Code.FAILED_PRECONDITION, call(XmrNodeGrpc.getStopXmrNodeMethod()).getCode());
        assertEquals(Status.Code.FAILED_PRECONDITION, call(ShutdownServerGrpc.getStopMethod()).getCode());
    }

    @Test
    public void testDesktopRefusesTheWalletSeed() {
        assertEquals(Status.Code.FAILED_PRECONDITION, call(WalletsGrpc.getGetXmrSeedMethod()).getCode());
    }

    @Test
    public void testDesktopServesOtherCalls() {
        assertNull(call(AccountGrpc.getIsAccountOpenMethod()));
        assertNull(call(WalletsGrpc.getGetBalancesMethod()));
        assertNull(call(XmrConnectionsGrpc.getGetConnectionMethod()));
        assertNull(call(TradesGrpc.getTakeOfferMethod()));
    }

    @Test
    public void testDaemonServesEveryCall() {
        coreContext.setApiUser(true);

        assertNull(call(AccountGrpc.getOpenAccountMethod()));
        assertNull(call(WalletsGrpc.getGetXmrSeedMethod()));
        assertNull(call(ShutdownServerGrpc.getStopMethod()));
    }

    // returns the status which closed the call, or null if the call reached its handler
    private <ReqT, RespT> Status call(MethodDescriptor<ReqT, RespT> method) {
        AtomicReference<Status> closed = new AtomicReference<>();
        AtomicBoolean handled = new AtomicBoolean();
        ServerCall<ReqT, RespT> serverCall = new ServerCall<>() {
            @Override public void request(int numMessages) { }
            @Override public void sendHeaders(Metadata headers) { }
            @Override public void sendMessage(RespT message) { }
            @Override public void close(Status status, Metadata trailers) { closed.set(status); }
            @Override public boolean isCancelled() { return false; }
            @Override public MethodDescriptor<ReqT, RespT> getMethodDescriptor() { return method; }
        };
        interceptor.interceptCall(serverCall, new Metadata(), (call, headers) -> {
            handled.set(true);
            return new ServerCall.Listener<>() {};
        });
        assertEquals(closed.get() == null, handled.get());
        return closed.get();
    }
}
