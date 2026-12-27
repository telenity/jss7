package org.mobicents.protocols.sctp.netty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;
import static org.mobicents.protocols.sctp.netty.SctpTestSupport.await;
import static org.mobicents.protocols.sctp.netty.SctpTestSupport.freePort;

import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mobicents.protocols.api.Association;
import org.mobicents.protocols.api.AssociationListener;
import org.mobicents.protocols.api.IpChannelType;
import org.mobicents.protocols.api.PayloadData;

/**
 * A peer with two addresses is recognised, and its second address learned, whichever address the channel reports first.
 * That order comes from a hash of address and port: with these two addresses, 16 consecutive ports give both orders.
 * Needs Linux SCTP, skipped without.
 */
public class NettySctpMultiHomeAddressTest {

    private static final String PRIMARY = "127.0.0.1";
    private static final String SECONDARY = "127.0.0.2";
    private static final int PORTS = 16;

    private NettySctpManagementImpl management;

    @Before
    public void setUp() throws Exception {
        assumeTrue("needs Linux SCTP", NettySctpTransferTest.checkSctpEnabled());
        management = new NettySctpManagementImpl("multihome-address-test");
        management.setPersistDir(Files.createTempDirectory("multihome-address-test").toString());
        management.start();
        management.setConnectDelay(200);
        management.removeAllResourses();
    }

    @After
    public void tearDown() throws Exception {
        if (management != null) {
            management.removeAllResourses();
            management.stop();
        }
    }

    @Test
    public void serverAcceptsPeerProvisionedByItsPrimaryAddress() throws Exception {
        assertServerAccepts(PRIMARY);
    }

    @Test
    public void serverAcceptsPeerProvisionedByItsSecondaryAddress() throws Exception {
        assertServerAccepts(SECONDARY);
    }

    @Test
    public void serverRejectsPeerWithNoProvisionedAddress() throws Exception {
        for (NettyAssociationImpl[] pair : connectAll("127.0.0.5", null)) {
            // the kernel sets the association up before the server sees it: the client goes up, then down on the close
            await(() -> pair[1].getDownCount() > 0, 3000);
            assertTrue(pair[1].toString(), pair[1].getDownCount() > 0);
            assertEquals(pair[0].toString(), 0, ups(pair[0]));
        }
    }

    @Test
    public void clientLearnsTheSecondaryPeerAddress() throws Exception {
        assertClientLearns(null);
    }

    // earlier versions could learn, and save, the primary address as the secondary one
    @Test
    public void clientReplacesASecondaryPeerAddressEqualToThePrimary() throws Exception {
        assertClientLearns(PRIMARY);
    }

    private void assertServerAccepts(String provisionedPeer) throws Exception {
        for (NettyAssociationImpl[] pair : connectAll(provisionedPeer, null)) {
            await(pair[0]::isUp, 3000);
            assertTrue(pair[0].toString(), pair[0].isUp());
        }
    }

    private void assertClientLearns(String configuredSecondary) throws Exception {
        for (NettyAssociationImpl[] pair : connectAll(PRIMARY, configuredSecondary)) {
            await(() -> SECONDARY.equals(pair[1].getSecondaryPeerAddress()), 3000);
            assertEquals(pair[1].toString(), SECONDARY, pair[1].getSecondaryPeerAddress());
        }
    }

    private NettyAssociationImpl[][] connectAll(String provisionedPeer, String configuredSecondary) throws Exception {
        int port = freePort();
        NettyAssociationImpl[][] pairs = new NettyAssociationImpl[PORTS][];
        for (int i = 0; i < PORTS; i++)
            pairs[i] = connect("" + i, port + i, port + PORTS + i, provisionedPeer, configuredSecondary);
        return pairs;
    }

    // both ends bind both addresses; returns the server and the client association
    private NettyAssociationImpl[] connect(String id, int serverPort, int clientPort, String provisionedPeer,
                                           String configuredSecondary) throws Exception {
        String[] extra = { SECONDARY };
        management.addServer("server" + id, PRIMARY, serverPort, IpChannelType.SCTP, false, 0, extra);
        Association server = management.addServerAssociation(provisionedPeer, clientPort, "server" + id, "serverAssoc" + id,
                IpChannelType.SCTP);
        Association client = management.addAssociation(PRIMARY, clientPort, PRIMARY, serverPort, "clientAssoc" + id,
                IpChannelType.SCTP, extra, configuredSecondary);
        server.setAssociationListener(new Listener());
        client.setAssociationListener(new Listener());
        management.startServer("server" + id);
        management.startAssociation("serverAssoc" + id);
        management.startAssociation("clientAssoc" + id);
        return new NettyAssociationImpl[] { (NettyAssociationImpl) server, (NettyAssociationImpl) client };
    }

    private static int ups(NettyAssociationImpl association) {
        return ((Listener) association.getAssociationListener()).ups.get();
    }

    private static class Listener implements AssociationListener {
        private final AtomicInteger ups = new AtomicInteger();

        @Override
        public void onCommunicationUp(Association association, int maxInboundStreams, int maxOutboundStreams) {
            ups.incrementAndGet();
        }

        @Override
        public void onCommunicationShutdown(Association association) {
        }

        @Override
        public void onCommunicationLost(Association association) {
        }

        @Override
        public void onCommunicationRestart(Association association) {
        }

        @Override
        public void onPayload(Association association, PayloadData payloadData) {
        }

        @Override
        public void inValidStreamId(PayloadData payloadData) {
        }
    }
}
