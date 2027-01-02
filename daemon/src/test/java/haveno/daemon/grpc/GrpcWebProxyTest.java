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

import haveno.daemon.grpc.interceptor.PasswordAuthInterceptor;
import haveno.proto.grpc.GetVersionGrpc;
import haveno.proto.grpc.GetVersionReply;
import haveno.proto.grpc.GetVersionRequest;
import haveno.proto.grpc.NotificationMessage;
import haveno.proto.grpc.NotificationsGrpc;
import haveno.proto.grpc.RegisterNotificationListenerRequest;
import haveno.proto.grpc.SendNotificationReply;
import haveno.proto.grpc.SendNotificationRequest;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class GrpcWebProxyTest {

    private static final String NAME = "GrpcWebProxyTest";
    private static final String CONTENT_TYPE = "application/grpc-web+proto";

    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private Server server;
    private ManagedChannel channel;
    private GrpcWebProxy proxy;
    private int port;
    private volatile boolean keepOpen;

    @BeforeEach
    public void setUp() throws Exception {
        server = InProcessServerBuilder.forName(NAME)
                .intercept(new PasswordAuthInterceptor("secret"))
                .addService(new GetVersionGrpc.GetVersionImplBase() {
                    @Override
                    public void getVersion(GetVersionRequest request, StreamObserver<GetVersionReply> observer) {
                        observer.onNext(GetVersionReply.newBuilder().setVersion("1.2.3").build());
                        observer.onCompleted();
                    }
                })
                .addService(new NotificationsGrpc.NotificationsImplBase() {
                    @Override
                    public void registerNotificationListener(RegisterNotificationListenerRequest request, StreamObserver<NotificationMessage> observer) {
                        if (keepOpen) return;
                        for (int i = 0; i < 3; i++) observer.onNext(NotificationMessage.newBuilder().setTitle("n" + i).build());
                        observer.onCompleted();
                    }

                    @Override
                    public void sendNotification(SendNotificationRequest request, StreamObserver<SendNotificationReply> observer) {
                        observer.onError(Status.FAILED_PRECONDITION.withDescription("100% wrong\nsecond line ü").asRuntimeException());
                    }
                })
                .build().start();
        channel = InProcessChannelBuilder.forName(NAME).build();
        proxy = new GrpcWebProxy(channel);
        port = proxy.start();
    }

    @AfterEach
    public void tearDown() {
        proxy.stop();
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    public void testUnaryCall() throws Exception {
        HttpResponse<byte[]> response = post(GetVersionGrpc.getGetVersionMethod().getFullMethodName(), "secret", CONTENT_TYPE, frame(0, new byte[0]));
        List<byte[]> frames = frames(response.body());

        assertEquals(200, response.statusCode());
        assertEquals(CONTENT_TYPE, response.headers().firstValue("Content-Type").orElse(null));
        assertEquals(2, frames.size());
        assertEquals("1.2.3", GetVersionReply.parseFrom(payload(frames.get(0))).getVersion());
        assertEquals("grpc-status: 0\r\n", trailers(frames.get(1)));
    }

    @Test
    public void testServerStreamingCall() throws Exception {
        List<byte[]> frames = frames(post(NotificationsGrpc.getRegisterNotificationListenerMethod().getFullMethodName(), "secret", "application/grpc-web", frame(0, new byte[0])).body());

        assertEquals(4, frames.size());
        for (int i = 0; i < 3; i++) assertEquals("n" + i, NotificationMessage.parseFrom(payload(frames.get(i))).getTitle());
        assertEquals("grpc-status: 0\r\n", trailers(frames.get(3)));
    }

    @Test
    public void testOldestCallGivesWayToANewOne() throws Exception {
        keepOpen = true;
        HttpRequest request = request(NotificationsGrpc.getRegisterNotificationListenerMethod().getFullMethodName(), "secret", CONTENT_TYPE, frame(0, new byte[0]));
        CompletableFuture<HttpResponse<byte[]>> closed = new CompletableFuture<>();
        for (int i = 0; i <= GrpcWebProxy.MAX_OPEN_CALLS; i++) client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).thenAccept(closed::complete);

        assertEquals("grpc-status: 1\r\ngrpc-message: Too many open calls\r\n", onlyTrailers(closed.get(30, TimeUnit.SECONDS)));
    }

    @Test
    public void testPasswordIsCheckedByTheServer() throws Exception {
        String method = GetVersionGrpc.getGetVersionMethod().getFullMethodName();

        assertEquals("grpc-status: 16\r\ngrpc-message: incorrect 'password' rpc header value\r\n", onlyTrailers(post(method, "wrong", CONTENT_TYPE, frame(0, new byte[0]))));
        assertEquals("grpc-status: 16\r\ngrpc-message: missing 'password' rpc header value\r\n", onlyTrailers(post(method, null, CONTENT_TYPE, frame(0, new byte[0]))));
    }

    @Test
    public void testStatusMessageIsPercentEncoded() throws Exception {
        String method = NotificationsGrpc.getSendNotificationMethod().getFullMethodName();

        assertEquals("grpc-status: 9\r\ngrpc-message: 100%25 wrong%0Asecond line %C3%BC\r\n", onlyTrailers(post(method, "secret", CONTENT_TYPE, frame(0, new byte[0]))));
    }

    @Test
    public void testUnknownMethod() throws Exception {
        assertEquals("grpc-status: 12", onlyTrailers(post("io.haveno.protobuffer.Nothing/Nothing", "secret", CONTENT_TYPE, frame(0, new byte[0]))).split("\r\n")[0]);
    }

    @Test
    public void testMalformedRequests() throws Exception {
        String method = GetVersionGrpc.getGetVersionMethod().getFullMethodName();

        assertEquals("grpc-status: 12", onlyTrailers(post(method, "secret", CONTENT_TYPE, frame(1, new byte[0]))).split("\r\n")[0]); // compressed
        assertEquals("grpc-status: 12", onlyTrailers(post(method, "secret", CONTENT_TYPE, new byte[2])).split("\r\n")[0]); // no frame
        assertEquals("grpc-status: 8", onlyTrailers(post(method, "secret", CONTENT_TYPE, ByteBuffer.allocate(5).put((byte) 0).putInt(Integer.MAX_VALUE).array())).split("\r\n")[0]);
        assertEquals("grpc-status: 13", onlyTrailers(post(method, "secret", CONTENT_TYPE, ByteBuffer.allocate(5).put((byte) 0).putInt(10).array())).split("\r\n")[0]); // ends early
    }

    @Test
    public void testOtherRequestsAreRefused() throws Exception {
        String method = GetVersionGrpc.getGetVersionMethod().getFullMethodName();

        assertEquals(415, post(method, "secret", "application/grpc-web-text", frame(0, new byte[0])).statusCode());
        assertEquals(415, post(method, "secret", "application/json", frame(0, new byte[0])).statusCode());
        assertEquals(415, client.send(HttpRequest.newBuilder(uri(method)).method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofByteArray()).statusCode());
        assertEquals(415, client.send(HttpRequest.newBuilder(uri(method)).GET().build(), HttpResponse.BodyHandlers.ofByteArray()).statusCode());
    }

    private URI uri(String method) {
        return URI.create("http://127.0.0.1:" + port + "/" + method);
    }

    private HttpResponse<byte[]> post(String method, String password, String contentType, byte[] body) throws Exception {
        return client.send(request(method, password, contentType, body), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpRequest request(String method, String password, String contentType, byte[] body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(method))
                .header("Content-Type", contentType)
                .header("x-grpc-web", "1")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (password != null) request.header("password", password);
        return request.build();
    }

    private static byte[] frame(int flag, byte[] payload) {
        return ByteBuffer.allocate(5 + payload.length).put((byte) flag).putInt(payload.length).put(payload).array();
    }

    private static List<byte[]> frames(byte[] body) {
        List<byte[]> frames = new ArrayList<>();
        ByteBuffer buffer = ByteBuffer.wrap(body);
        while (buffer.hasRemaining()) {
            byte[] frame = new byte[5 + buffer.getInt(buffer.position() + 1)];
            buffer.get(frame);
            frames.add(frame);
        }
        return frames;
    }

    private static byte[] payload(byte[] frame) {
        assertEquals(0, frame[0]);
        return Arrays.copyOfRange(frame, 5, frame.length);
    }

    private static String trailers(byte[] frame) {
        assertEquals((byte) 0x80, frame[0]);
        return new String(frame, 5, frame.length - 5, US_ASCII);
    }

    // the trailers of a reply which holds no message
    private static String onlyTrailers(HttpResponse<byte[]> response) {
        List<byte[]> frames = frames(response.body());
        assertEquals(200, response.statusCode());
        assertEquals(1, frames.size());
        return trailers(frames.get(0));
    }
}
