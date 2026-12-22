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

package haveno.network.p2p.network;

import com.google.common.util.concurrent.Uninterruptibles;
import com.google.protobuf.ByteString;
import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.UnknownFieldSet;
import haveno.common.app.Version;
import haveno.common.config.Config;
import haveno.common.proto.ProtobufferException;
import haveno.common.proto.network.NetworkEnvelope;
import haveno.common.proto.network.NetworkProtoResolver;
import haveno.network.p2p.ExtendedDataSizePermission;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.SendersNodeAddressMessage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static haveno.network.p2p.network.OnionAddressAuthenticationTest.RECEIVER;
import static haveno.network.p2p.network.OnionAddressAuthenticationTest.SENDER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

public class ConnectionTest {

    private static final int TIMEOUT_MS = 10_000;
    private static final int LARGE = Connection.getPermittedMessageSize() + 1;
    private static final int CLAIM = 7; // the nonce of the ping frames which stand for a message stating the sender's address

    private final MessageListener messageListener = mock(MessageListener.class);
    private final ConnectionListener connectionListener = mock(ConnectionListener.class);
    private final NetworkProtoResolver resolver = mock(NetworkProtoResolver.class);
    private final NetworkEnvelope envelope = mock(NetworkEnvelope.class, withSettings().extraInterfaces(ExtendedDataSizePermission.class));
    private final NetworkEnvelope claim = mock(NetworkEnvelope.class, withSettings().extraInterfaces(SendersNodeAddressMessage.class));
    private final OnionAddressAuthentication dialer = OnionAddressAuthenticationTest.dialer(Instant.now());
    private final OnionAddressAuthentication listener = OnionAddressAuthenticationTest.listener(Instant.now());
    private final CountDownLatch endOfTest = new CountDownLatch(1);

    @BeforeEach
    public void setUp() throws Exception {
        Version.setBaseCryptoNetworkId(1);

        // the connection throttlers read a config which the app injects statically
        Field config = Connection.class.getDeclaredField("config");
        config.setAccessible(true);
        if (config.get(null) == null) config.set(null, new Config());

        when(resolver.fromProto(any(protobuf.NetworkEnvelope.class))).thenReturn(envelope);
        when(resolver.fromProto(argThat((protobuf.NetworkEnvelope proto) -> proto.getPing().getNonce() == CLAIM))).thenReturn(claim);
        when(envelope.toProtoNetworkEnvelope()).thenReturn(ping(1));
        when(claim.toProtoNetworkEnvelope()).thenReturn(ping(CLAIM));
        when(((SendersNodeAddressMessage) claim).getSenderNodeAddress()).thenReturn(SENDER);
    }

    @AfterEach
    public void tearDown() {
        endOfTest.countDown();
    }

    @Test
    public void testDeliversFramesWithoutUnknownFields() throws Exception {
        Connection connection = openConnection(frame(1, 10), frame(2, 0));

        verify(messageListener, timeout(TIMEOUT_MS).times(2)).onMessage(same(envelope), same(connection));
        verify(resolver).fromProto(ping(1));
        verify(resolver).fromProto(ping(2));
        assertNull(connection.getRuleViolation());
    }

    @Test
    public void testEndOfStreamInsideFrameIsDisconnect() throws Exception {
        Connection connection = connection(new ByteArrayInputStream(concat(varint(100), new byte[10])));

        verify(connectionListener, timeout(TIMEOUT_MS)).onDisconnect(eq(CloseConnectionReason.NO_PROTO_BUFFER_ENV), same(connection));
        assertNull(connection.getRuleViolation());
        verify(resolver, never()).fromProto(any(protobuf.NetworkEnvelope.class));
    }

    @Test
    public void testMalformedFrameClosesConnection() throws Exception {
        Connection connection = openConnection(varint(10), new byte[10], frame(1, 0));

        verify(connectionListener, timeout(TIMEOUT_MS)).onDisconnect(eq(CloseConnectionReason.RULE_VIOLATION), same(connection));
        assertEquals(RuleViolation.INVALID_DATA_TYPE, connection.getRuleViolation());
        verify(resolver, never()).fromProto(any(protobuf.NetworkEnvelope.class));
    }

    @Test
    public void testLargeFramesAreDeliveredAfterFailedOnes() throws Exception {
        when(resolver.fromProto(ping(2))).thenThrow(new ProtobufferException("invalid"));

        // a large frame which cannot be parsed
        Connection malformed = openConnection(varint(LARGE), new byte[LARGE]);
        verify(connectionListener, timeout(TIMEOUT_MS)).onDisconnect(eq(CloseConnectionReason.RULE_VIOLATION), same(malformed));

        // a large frame which cannot be converted, then valid ones on this and on another connection
        Connection first = openConnection(frame(2, LARGE), frame(1, LARGE));
        Connection second = openConnection(frame(1, LARGE));
        verify(messageListener, timeout(TIMEOUT_MS)).onMessage(same(envelope), same(first));
        verify(messageListener, timeout(TIMEOUT_MS)).onMessage(same(envelope), same(second));
    }

    @Test
    public void testDialedConnectionProvesAddressWithFirstMessageStatingIt() throws Exception {
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        Connection dialed = connection(open(), sent, RECEIVER, dialer);
        dialed.sendMessage(envelope);
        dialed.sendMessage(claim);
        dialed.sendMessage(claim);
        InputStream frames = new ByteArrayInputStream(sent.toByteArray());
        assertFalse(protobuf.NetworkEnvelope.parseDelimitedFrom(frames).hasOnionAddressProof());
        protobuf.NetworkEnvelope proven = protobuf.NetworkEnvelope.parseDelimitedFrom(frames);
        assertTrue(proven.hasOnionAddressProof());
        assertFalse(protobuf.NetworkEnvelope.parseDelimitedFrom(frames).hasOnionAddressProof());

        // the peer takes the address with the proof, and later messages which state it need none
        Connection accepted = openConnection(listener, frame(proven), frame(ping(CLAIM)));
        verify(messageListener, timeout(TIMEOUT_MS).times(2)).onMessage(same(claim), same(accepted));
        assertEquals(Optional.of(SENDER), accepted.getPeersNodeAddressOptional());
        assertNull(accepted.getRuleViolation());

        // a localhost node asks for no proof
        Connection localhost = openConnection(frame(ping(CLAIM)));
        verify(messageListener, timeout(TIMEOUT_MS)).onMessage(same(claim), same(localhost));
        assertEquals(Optional.of(SENDER), localhost.getPeersNodeAddressOptional());

        // a node which cannot load its key does not state its address
        ByteArrayOutputStream unsent = new ByteArrayOutputStream();
        Connection keyless = connection(open(), unsent, RECEIVER, OnionAddressAuthentication.create(SENDER, new File("missing")));
        assertThrows(RuntimeException.class, () -> keyless.sendMessage(claim));
        assertEquals(0, unsent.size());
    }

    @Test
    public void testAddressWithoutValidProofClosesConnection() throws Exception {
        Instant skewed = Instant.now().plusMillis(OnionAddressAuthentication.TOLERANCE_MS + TimeUnit.MINUTES.toMillis(1));
        protobuf.OnionAddressProof used = dialer.sign(RECEIVER);
        Connection first = openConnection(listener, claim(used));
        verify(messageListener, timeout(TIMEOUT_MS)).onMessage(same(claim), same(first));
        byte[][][] refused = {
                {frame(ping(CLAIM))}, // no proof
                {claim(used)}, // used before
                {claim(dialer.sign(SENDER))}, // made for another node
                {claim(OnionAddressAuthenticationTest.dialer(skewed).sign(RECEIVER))}, // signed more than a day from our time
                {frame(ping(1).toBuilder().setOnionAddressProof(dialer.sign(RECEIVER)).build())}, // on a message which states no address
                {claim(dialer.sign(RECEIVER)), claim(dialer.sign(RECEIVER))} // after the address was proven
        };
        for (byte[][] frames : refused) {
            Connection connection = openConnection(listener, frames);
            verify(connectionListener, timeout(TIMEOUT_MS)).onDisconnect(eq(CloseConnectionReason.RULE_VIOLATION), same(connection));
            assertEquals(RuleViolation.INVALID_ADDRESS_PROOF, connection.getRuleViolation());
            assertEquals(frames.length > 1, connection.hasPeersNodeAddress()); // only the last case proved its address first
        }
        verify(messageListener, never()).onMessage(same(envelope), any(Connection.class));
        verify(messageListener, times(2)).onMessage(same(claim), any(Connection.class));

        // a connection which we dialed has the address already
        Connection dialed = connection(new SequenceInputStream(new ByteArrayInputStream(claim(dialer.sign(RECEIVER))), open()), new ByteArrayOutputStream(), SENDER, listener);
        verify(connectionListener, timeout(TIMEOUT_MS)).onDisconnect(eq(CloseConnectionReason.RULE_VIOLATION), same(dialed));
        assertEquals(RuleViolation.INVALID_ADDRESS_PROOF, dialed.getRuleViolation());
    }

    @Test
    public void testOnionAddressInUpperCaseIsNotDialed() throws Exception {
        // a contract of an earlier version can spell a peer's address in upper case, which Tor takes as the same address
        NodeAddress upperCase = new NodeAddress(RECEIVER.getHostName().substring(0, 56).toUpperCase(Locale.ROOT) + ".onion", RECEIVER.getPort());
        Map<String, Integer> ports = new ConcurrentHashMap<>();
        TestNode node = new TestNode(RECEIVER, listener, resolver, ports);
        TestNode peer = new TestNode(SENDER, dialer, resolver, ports);
        MessageListener atNode = mock(MessageListener.class);
        node.addMessageListener(atNode);
        try {
            // the node would refuse the proof for that spelling after the write, so the send fails as to a peer which is offline
            assertThrows(ExecutionException.class, () -> peer.sendMessage(upperCase, claim).get(TIMEOUT_MS, TimeUnit.MILLISECONDS));
            assertTrue(peer.getAllConnections().isEmpty());
            peer.sendMessage(RECEIVER, claim).get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            verify(atNode, timeout(TIMEOUT_MS)).onMessage(same(claim), any(Connection.class));
            assertEquals(1, node.getAllConnections().size());
        } finally {
            node.shutDown(null);
            peer.shutDown(null);
        }
    }

    // a node which listens on a local port and reaches an onion address in any case, as Tor does
    private static class TestNode extends NetworkNode {
        private final Map<String, Integer> ports;

        TestNode(NodeAddress address, OnionAddressAuthentication authentication, NetworkProtoResolver resolver, Map<String, Integer> ports) throws IOException {
            super(address.getPort(), resolver, null, 12);
            this.ports = ports;
            onionAuthentication = authentication;
            nodeAddressProperty.set(address);
            ServerSocket serverSocket = new ServerSocket(0);
            ports.put(address.getHostName(), serverSocket.getLocalPort());
            startServer(serverSocket);
        }

        @Override
        public void start(SetupListener setupListener) {
        }

        @Override
        protected Socket createSocket(NodeAddress peersNodeAddress) throws IOException {
            return new Socket("localhost", ports.get(peersNodeAddress.getHostName().toLowerCase(Locale.ROOT)));
        }
    }

    private Connection openConnection(byte[]... frames) throws IOException {
        return openConnection(null, frames);
    }

    private Connection openConnection(OnionAddressAuthentication onionAuthentication, byte[]... frames) throws IOException {
        return connection(new SequenceInputStream(new ByteArrayInputStream(concat(frames)), open()), new ByteArrayOutputStream(), null, onionAuthentication);
    }

    // stays open until the test ends, since a closing connection can drop a delivery
    private InputStream open() {
        return new InputStream() {
            @Override
            public int read() {
                Uninterruptibles.awaitUninterruptibly(endOfTest);
                return -1;
            }
        };
    }

    private Connection connection(InputStream inputStream) throws IOException {
        return connection(inputStream, new ByteArrayOutputStream(), null, null);
    }

    private Connection connection(InputStream inputStream, OutputStream outputStream, NodeAddress peersNodeAddress, OnionAddressAuthentication onionAuthentication) throws IOException {
        Socket socket = mock(Socket.class);
        when(socket.getInputStream()).thenReturn(inputStream);
        when(socket.getOutputStream()).thenReturn(outputStream);
        return new Connection(socket, messageListener, connectionListener, peersNodeAddress, resolver, null, onionAuthentication);
    }

    // a message which states the sender's address with the given proof
    private static byte[] claim(protobuf.OnionAddressProof proof) throws IOException {
        return frame(ping(CLAIM).toBuilder().setOnionAddressProof(proof).build());
    }

    private static byte[] frame(protobuf.NetworkEnvelope proto) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        proto.writeDelimitedTo(out);
        return out.toByteArray();
    }

    private static protobuf.NetworkEnvelope ping(int nonce) {
        return protobuf.NetworkEnvelope.newBuilder()
                .setMessageVersion(Version.getP2PMessageVersion())
                .setPing(protobuf.Ping.newBuilder().setNonce(nonce))
                .build();
    }

    // a ping with unknown fields of the given size in the envelope and in the ping
    private static byte[] frame(int nonce, int unknownBytes) throws IOException {
        UnknownFieldSet unknownFields = UnknownFieldSet.newBuilder()
                .addField(999, UnknownFieldSet.Field.newBuilder().addLengthDelimited(ByteString.copyFrom(new byte[unknownBytes])).build())
                .build();
        protobuf.NetworkEnvelope proto = ping(nonce);
        if (unknownBytes > 0) proto = proto.toBuilder()
                .setPing(proto.getPing().toBuilder().setUnknownFields(unknownFields))
                .setUnknownFields(unknownFields)
                .build();
        return frame(proto);
    }

    private static byte[] varint(int value) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CodedOutputStream codedOut = CodedOutputStream.newInstance(out);
        codedOut.writeUInt32NoTag(value);
        codedOut.flush();
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... arrays) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] array : arrays) out.writeBytes(array);
        return out.toByteArray();
    }
}
