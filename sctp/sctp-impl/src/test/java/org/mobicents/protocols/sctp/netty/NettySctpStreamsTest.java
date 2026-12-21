package org.mobicents.protocols.sctp.netty;

import static org.junit.Assert.assertEquals;
import static org.mobicents.protocols.sctp.netty.SctpTestSupport.await;
import static org.mobicents.protocols.sctp.netty.SctpTestSupport.freePort;

import java.net.InetSocketAddress;

import org.junit.Assume;
import org.junit.Test;
import org.mobicents.protocols.api.Association;
import org.mobicents.protocols.api.AssociationListener;
import org.mobicents.protocols.api.IpChannelType;
import org.mobicents.protocols.api.PayloadData;

import com.sun.nio.sctp.SctpChannel;
import com.sun.nio.sctp.SctpServerChannel;
import com.sun.nio.sctp.SctpStandardSocketOptions;
import com.sun.nio.sctp.SctpStandardSocketOptions.InitMaxStreams;

/**
 * INIT_MAXSTREAMS on a real kernel association: each side ends with min(own OS, peer's MIS) outbound streams
 * (RFC 9260 5.1.1), so our 32 is used against a peer offering more and shrinks against one offering less.
 */
public class NettySctpStreamsTest {

    private static final String HOST = "127.0.0.1";

    @Test
    public void serverOffersItsOutboundStreams() throws Exception {
        assertServer(64, 32); // peer accepts 64 inbound: our 32 apply (kernel default would be 10)
        assertServer(5, 5); // peer accepts only 5: we must shrink
    }

    @Test
    public void clientOffersItsOutboundStreams() throws Exception {
        assertClient(64, 32);
        assertClient(5, 5);
    }

    private void assertServer(int peerStreams, int expectedOut) throws Exception {
        Assume.assumeTrue("kernel SCTP needed", NettySctpTransferTest.checkSctpEnabled());
        NettySctpManagementImpl management = start("streams-server");
        Up up = new Up();
        int serverPort = freePort(), peerPort = freePort();
        try {
            management.addServer("srv", HOST, serverPort, IpChannelType.SCTP, false, 0, null);
            management.addServerAssociation(HOST, peerPort, "srv", "assoc").setAssociationListener(up);
            management.startServer("srv");
            management.startAssociation("assoc");

            try (SctpChannel peer = SctpChannel.open()) {
                peer.setOption(SctpStandardSocketOptions.SCTP_INIT_MAXSTREAMS,
                        InitMaxStreams.create(peerStreams, peerStreams));
                peer.bind(new InetSocketAddress(HOST, peerPort));
                peer.connect(new InetSocketAddress(HOST, serverPort));
                await(() -> up.out > 0, 3000);
                assertEquals("server outbound streams", expectedOut, up.out);
                assertEquals("peer inbound streams", expectedOut, peer.association().maxInboundStreams());
            }
        } finally {
            management.removeAllResourses();
            management.stop();
        }
    }

    private void assertClient(int peerStreams, int expectedOut) throws Exception {
        Assume.assumeTrue("kernel SCTP needed", NettySctpTransferTest.checkSctpEnabled());
        NettySctpManagementImpl management = start("streams-client");
        Up up = new Up();
        int serverPort = freePort(), localPort = freePort();
        try (SctpServerChannel peer = SctpServerChannel.open()) {
            peer.setOption(SctpStandardSocketOptions.SCTP_INIT_MAXSTREAMS,
                    InitMaxStreams.create(peerStreams, peerStreams));
            peer.bind(new InetSocketAddress(HOST, serverPort));
            management.addAssociation(HOST, localPort, HOST, serverPort, "assoc", IpChannelType.SCTP, null)
                    .setAssociationListener(up);
            management.startAssociation("assoc");

            try (SctpChannel accepted = peer.accept()) {
                await(() -> up.out > 0, 3000);
                assertEquals("client outbound streams", expectedOut, up.out);
                assertEquals("peer inbound streams", expectedOut, accepted.association().maxInboundStreams());
            }
        } finally {
            management.removeAllResourses();
            management.stop();
        }
    }

    private static NettySctpManagementImpl start(String name) throws Exception {
        NettySctpManagementImpl management = new NettySctpManagementImpl(name, 1, 2, 1);
        management.setPersistDir("target");
        management.start();
        management.removeAllResourses();
        assertEquals("kernel default unless the product sets it", 0, management.getInitMaxOutStreams());
        assertEquals(0, management.getInitMaxInStreams());
        management.setInitMaxOutStreams(32);
        return management;
    }

    private static class Up implements AssociationListener {
        volatile int out;

        public void onCommunicationUp(Association a, int in, int out) {
            this.out = out;
        }

        public void onCommunicationShutdown(Association a) {
        }

        public void onCommunicationLost(Association a) {
        }

        public void onCommunicationRestart(Association a) {
        }

        public void onPayload(Association a, PayloadData p) {
        }

        public void inValidStreamId(PayloadData p) {
        }
    }
}
