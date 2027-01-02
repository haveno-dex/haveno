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

import com.google.inject.Inject;
import haveno.core.api.CoreContext;
import haveno.proto.grpc.AccountGrpc;
import haveno.proto.grpc.ShutdownServerGrpc;
import haveno.proto.grpc.WalletsGrpc;
import haveno.proto.grpc.XmrConnectionsGrpc;
import haveno.proto.grpc.XmrNodeGrpc;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import static io.grpc.Status.FAILED_PRECONDITION;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Refuses the calls which change state owned by the desktop application, and the read of the wallet seed, while it serves the api.
 */
public class DesktopCallInterceptor implements ServerInterceptor {

    // the account, its passwords and seed, the monero node and the lifetime of the application
    private static final Set<String> REFUSED_METHODS = Stream.of(
            AccountGrpc.getCreateAccountMethod(),
            AccountGrpc.getCreateAccountFromSeedMethod(),
            AccountGrpc.getOpenAccountMethod(),
            AccountGrpc.getChangePasswordMethod(),
            AccountGrpc.getCloseAccountMethod(),
            AccountGrpc.getDeleteAccountMethod(),
            AccountGrpc.getBackupAccountMethod(),
            AccountGrpc.getRestoreAccountMethod(),
            AccountGrpc.getRestoreXmrWalletFromSeedMethod(),
            WalletsGrpc.getSetWalletPasswordMethod(),
            WalletsGrpc.getRemoveWalletPasswordMethod(),
            WalletsGrpc.getLockWalletMethod(),
            WalletsGrpc.getUnlockWalletMethod(),
            WalletsGrpc.getGetXmrSeedMethod(), // a copy of the seed cannot be taken back
            XmrConnectionsGrpc.getAddConnectionMethod(),
            XmrConnectionsGrpc.getRemoveConnectionMethod(),
            XmrConnectionsGrpc.getSetConnectionMethod(),
            XmrConnectionsGrpc.getCheckConnectionMethod(), // probes the node
            XmrConnectionsGrpc.getGetBestConnectionMethod(), // probes the nodes
            XmrConnectionsGrpc.getSetAutoSwitchMethod(),
            XmrNodeGrpc.getStartXmrNodeMethod(),
            XmrNodeGrpc.getStopXmrNodeMethod(),
            ShutdownServerGrpc.getStopMethod())
            .map(MethodDescriptor::getFullMethodName)
            .collect(Collectors.toUnmodifiableSet());

    private final CoreContext coreContext;

    @Inject
    public DesktopCallInterceptor(CoreContext coreContext) {
        this.coreContext = coreContext;
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> serverCall,
                                                                 Metadata headers,
                                                                 ServerCallHandler<ReqT, RespT> serverCallHandler) {
        if (!coreContext.isApiUser() && REFUSED_METHODS.contains(serverCall.getMethodDescriptor().getFullMethodName())) {
            // a closed call must not reach the handler, so hand back a listener that ignores the request
            serverCall.close(FAILED_PRECONDITION.withDescription("Not available while the desktop application is running"), new Metadata());
            return new ServerCall.Listener<>() {};
        }
        return serverCallHandler.startCall(serverCall, headers);
    }
}
