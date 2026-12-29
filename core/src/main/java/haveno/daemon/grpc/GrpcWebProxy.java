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

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import haveno.common.util.Utilities;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import lombok.extern.slf4j.Slf4j;

/**
 * Serves gRPC-Web over HTTP/1.1, which the mobile apps speak, on a free loopback port by passing each call on
 * to a gRPC channel. The server behind the channel checks the password, the only header which is passed on.
 */
@Slf4j
public class GrpcWebProxy {

    private static final String CONTENT_TYPE = "application/grpc-web";
    private static final String PASSWORD = "password";
    private static final int FRAME_HEADER_BYTES = 5; // a flag and the length of the message
    private static final int TRAILER_FLAG = 0x80;
    private static final int MAX_REQUEST_BYTES = 4 * 1024 * 1024; // gRPC's default limit for a message
    private static final int NUM_THREADS = 8;
    private static final int MAX_QUEUED_REQUESTS = 100;
    static final int MAX_OPEN_CALLS = 100;
    private static final MethodDescriptor.Marshaller<byte[]> BYTES = new MethodDescriptor.Marshaller<>() {
        @Override
        public InputStream stream(byte[] value) {
            return new ByteArrayInputStream(value);
        }

        @Override
        public byte[] parse(InputStream stream) {
            try {
                return stream.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    };

    private final Channel channel;
    private final Set<ClientCall<?, ?>> openCalls = new LinkedHashSet<>(); // oldest first
    private HttpServer server;
    private ExecutorService executor;

    public GrpcWebProxy(Channel channel) {
        this.channel = channel;
    }

    public int start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); // where tor forwards the onion port to
        executor = Utilities.getThreadPoolExecutor("GrpcWebProxy", NUM_THREADS, NUM_THREADS, MAX_QUEUED_REQUESTS, 60);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
        return server.getAddress().getPort();
    }

    public void stop() {
        if (server == null) return; // not started
        server.stop(0);
        executor.shutdownNow();
    }

    private void handle(HttpExchange exchange) {
        Reply reply = new Reply(exchange);
        try {

            // binary gRPC-Web only; a call from a web page needs a preflight, which is refused here
            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            if (!"POST".equals(exchange.getRequestMethod()) || contentType == null || !contentType.matches(CONTENT_TYPE + "(\\+proto)?")) {
                exchange.sendResponseHeaders(415, -1);
                exchange.close();
                return;
            }

            // read the request, which is one message in every call of the api
            InputStream body = exchange.getRequestBody();
            ByteBuffer header = ByteBuffer.wrap(body.readNBytes(FRAME_HEADER_BYTES));
            if (header.remaining() < FRAME_HEADER_BYTES || header.get() != 0) {
                reply.close(Status.UNIMPLEMENTED.withDescription("Expected one uncompressed message"));
                return;
            }
            int length = header.getInt();
            if (length < 0 || length > MAX_REQUEST_BYTES) {
                reply.close(Status.RESOURCE_EXHAUSTED.withDescription("Request is too large"));
                return;
            }
            byte[] request = body.readNBytes(length);
            if (request.length < length) {
                reply.close(Status.INTERNAL.withDescription("Request ended early"));
                return;
            }

            // pass the call on, replies are written as they arrive
            MethodDescriptor<byte[], byte[]> method = MethodDescriptor.newBuilder(BYTES, BYTES)
                    .setType(MethodDescriptor.MethodType.SERVER_STREAMING) // one request and any number of replies
                    .setFullMethodName(exchange.getRequestURI().getPath().substring(1))
                    .build();
            Metadata headers = new Metadata();
            String password = exchange.getRequestHeaders().getFirst(PASSWORD);
            if (password != null) headers.put(Metadata.Key.of(PASSWORD, Metadata.ASCII_STRING_MARSHALLER), password);
            ClientCall<byte[], byte[]> call = channel.newCall(method, CallOptions.DEFAULT);
            track(call);
            call.start(new ClientCall.Listener<>() {
                @Override
                public void onMessage(byte[] message) {
                    try {
                        reply.write(0, message);
                        call.request(1);
                    } catch (IOException e) {
                        call.cancel("Client is gone", e);
                    }
                }

                @Override
                public void onClose(Status status, Metadata trailers) {
                    synchronized (openCalls) {
                        openCalls.remove(call);
                    }
                    reply.close(status);
                }
            }, headers);
            call.sendMessage(request);
            call.halfClose();
            call.request(1);
        } catch (IOException | RuntimeException e) {
            log.warn("Error handling gRPC-Web call: {}", e.toString());
            reply.close(Status.INTERNAL);
        }
    }

    // a client which is gone is noticed only when a reply is written to it, so the oldest call gives way to a new one
    private void track(ClientCall<?, ?> call) {
        synchronized (openCalls) {
            openCalls.add(call);
            if (openCalls.size() <= MAX_OPEN_CALLS) return;
            Iterator<ClientCall<?, ?>> oldest = openCalls.iterator();
            oldest.next().cancel("Too many open calls", null);
            oldest.remove();
        }
    }

    // writes the frames of one reply: each message, then the status as the trailer frame
    private static class Reply {
        private final HttpExchange exchange;
        private OutputStream body;

        private Reply(HttpExchange exchange) {
            this.exchange = exchange;
        }

        private synchronized void write(int flag, byte[] payload) throws IOException {
            if (body == null) {
                exchange.getResponseHeaders().set("Content-Type", exchange.getRequestHeaders().getFirst("Content-Type"));
                exchange.sendResponseHeaders(200, 0);
                body = exchange.getResponseBody();
            }
            body.write(ByteBuffer.allocate(FRAME_HEADER_BYTES + payload.length).put((byte) flag).putInt(payload.length).put(payload).array());
            body.flush();
        }

        private synchronized void close(Status status) {
            try {
                String trailers = "grpc-status: " + status.getCode().value() + "\r\n";
                if (status.getDescription() != null) trailers += "grpc-message: " + percentEncode(status.getDescription()) + "\r\n";
                write(TRAILER_FLAG, trailers.getBytes(US_ASCII));
            } catch (IOException | RuntimeException e) {
                // the client is gone
            }
            exchange.close();
        }

        // as gRPC encodes a status message
        private static String percentEncode(String text) {
            StringBuilder sb = new StringBuilder();
            for (byte b : text.getBytes(UTF_8)) {
                if (b >= 0x20 && b <= 0x7e && b != '%') sb.append((char) b);
                else sb.append(String.format("%%%02X", b));
            }
            return sb.toString();
        }
    }
}
