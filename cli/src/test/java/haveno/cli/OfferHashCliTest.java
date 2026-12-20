package haveno.cli;

import haveno.cli.table.builder.TableBuilder;
import haveno.proto.grpc.GetOfferReply;
import haveno.proto.grpc.GetOfferRequest;
import haveno.proto.grpc.OfferInfo;
import haveno.proto.grpc.OffersGrpc;
import haveno.proto.grpc.TakeOfferReply;
import haveno.proto.grpc.TakeOfferRequest;
import haveno.proto.grpc.TradeInfo;
import haveno.proto.grpc.TradesGrpc;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.concurrent.atomic.AtomicReference;

import static haveno.cli.table.builder.TableType.OFFER_TBL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An edit keeps the id of an offer, so the CLI lists the payload hash of an offer and takes the offer by it.
 */
public class OfferHashCliTest {

    private static final String OFFER_HASH = "ab".repeat(32);

    @Test
    public void testOfferTableShowsTheHashOfAPeersOffer() {
        OfferInfo.Builder offer = OfferInfo.newBuilder().setId("offer").setDirection("BUY").setPrice("150")
                .setBaseCurrencyCode("XMR").setCounterCurrencyCode("USD").setOfferPayloadHash(OFFER_HASH);

        String peersOffer = print(offer.build());
        assertTrue(peersOffer.contains("Offer Hash"));
        assertTrue(peersOffer.contains(OFFER_HASH));

        // an own offer is not taken and carries no hash
        assertFalse(print(offer.setIsMyOffer(true).clearOfferPayloadHash().build()).contains("Offer Hash"));
    }

    @Test
    public void testTakeOfferSendsTheHashOfTheListedOffer() throws Exception {
        assertEquals(OFFER_HASH, takeOffer(OFFER_HASH, OFFER_HASH).getOfferPayloadHash());
    }

    @Test
    public void testTakeOfferIsNotSentUnlessTheDaemonListsTheHash() throws Exception {

        // a daemon which lists no hash takes by the id alone, and another hash is an edited offer
        for (String listedHash : new String[]{"", "cd".repeat(32)}) {
            IllegalStateException error = assertThrows(IllegalStateException.class, () -> takeOffer(OFFER_HASH, listedHash));
            assertEquals("offer with id 'offer' is not listed with the given hash", error.getMessage());
        }
    }

    // takes the offer by a hash through the CLI and returns the request which the daemon receives
    private static TakeOfferRequest takeOffer(String offerHash, String listedHash) throws Exception {
        AtomicReference<TakeOfferRequest> received = new AtomicReference<>();
        Server server = ServerBuilder.forPort(0).addService(new OffersGrpc.OffersImplBase() {
            @Override
            public void getOffer(GetOfferRequest request, StreamObserver<GetOfferReply> responseObserver) {
                responseObserver.onNext(GetOfferReply.newBuilder().setOffer(OfferInfo.newBuilder().setId(request.getId()).setOfferPayloadHash(listedHash)).build());
                responseObserver.onCompleted();
            }
        }).addService(new TradesGrpc.TradesImplBase() {
            @Override
            public void takeOffer(TakeOfferRequest request, StreamObserver<TakeOfferReply> responseObserver) {
                received.set(request);
                responseObserver.onNext(TakeOfferReply.newBuilder().setTrade(TradeInfo.newBuilder().setTradeId("offer")).build());
                responseObserver.onCompleted();
            }
        }).build().start();
        try {
            CliMain.run(new String[]{"--password=xyz", "--port=" + server.getPort(), "takeoffer",
                    "--offer-id=offer", "--offer-hash=" + offerHash, "--payment-account-id=account"});
            assertEquals("offer", received.get().getOfferId());
            assertEquals("account", received.get().getPaymentAccountId());
            return received.get();
        } catch (RuntimeException e) {
            assertNull(received.get());
            throw e;
        } finally {
            server.shutdownNow();
        }
    }

    private static String print(OfferInfo offer) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new TableBuilder(OFFER_TBL, offer).build().print(new PrintStream(out));
        return out.toString();
    }
}
