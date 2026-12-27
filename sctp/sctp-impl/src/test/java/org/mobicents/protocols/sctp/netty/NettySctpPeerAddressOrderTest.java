package org.mobicents.protocols.sctp.netty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mobicents.protocols.api.Association;
import org.mobicents.protocols.api.AssociationListener;
import org.mobicents.protocols.api.IpChannelType;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.sctp.SctpChannel;

/**
 * The handlers with a stub channel that reports the two addresses of a multi-homed peer in a chosen order: no kernel
 * SCTP needed. {@link NettySctpMultiHomeAddressTest} does the same over real SCTP.
 */
public class NettySctpPeerAddressOrderTest {

    private static final String PRIMARY = "10.1.1.20";
    private static final String SECONDARY = "10.2.1.20";
    private static final int PEER_PORT = 2905;

    private NettySctpManagementImpl management;
    private NettySctpChannelInboundHandlerAdapter handler;
    private ChannelHandlerContext ctx;

    @Before
    public void setUp() throws Exception {
        management = new NettySctpManagementImpl("peer-address-order-test");
        management.setPersistDir(Files.createTempDirectory("peer-address-order-test").toString());
        management.start();
        management.setConnectDelay(60000); // the client never connects by itself
        management.removeAllResourses();
        management.addServer("server", "127.0.0.1", 2905, IpChannelType.SCTP, false, 0, null); // never started
    }

    @After
    public void tearDown() throws Exception {
        if (handler != null)
            handler.channelUnregistered(ctx); // the stub channel cannot be closed
        for (Association association : management.getAssociations().values()) {
            if (association.isStarted())
                management.stopAssociation(association.getName());
        }
        management.stop();
    }

    @Test
    public void serverMatchesTheAddressReportedFirst() throws Exception {
        Association association = serverAssociation("a", PRIMARY, true);
        assertSame(association, accept(PRIMARY, SECONDARY));
    }

    @Test
    public void serverMatchesTheAddressReportedLast() throws Exception {
        Association association = serverAssociation("a", PRIMARY, true);
        assertSame(association, accept(SECONDARY, PRIMARY));
    }

    @Test
    public void serverRejectsOtherAddressesAndPorts() throws Exception {
        serverAssociation("a", "10.3.1.20", true);
        management.addServerAssociation(PRIMARY, PEER_PORT + 1, "server", "b", IpChannelType.SCTP);
        assertNull(accept(PRIMARY, SECONDARY));
    }

    // one association per address of the same peer: the one of the address reported first is taken, the other one,
    // stopped, does not get the connection dropped
    @Test
    public void addressReportedFirstWinsOverAStoppedAssociation() throws Exception {
        serverAssociation("a", PRIMARY, false);
        Association started = serverAssociation("b", SECONDARY, true);
        assertSame(started, accept(SECONDARY, PRIMARY));
    }

    @Test
    public void addressReportedFirstWinsOverAStoppedAssociationInTheOtherMapOrder() throws Exception {
        Association started = serverAssociation("a", PRIMARY, true);
        serverAssociation("b", SECONDARY, false);
        assertSame(started, accept(PRIMARY, SECONDARY));
    }

    @Test
    public void clientLearnsTheAddressReportedFirst() throws Exception {
        assertEquals(SECONDARY, learn(SECONDARY, PRIMARY));
    }

    @Test
    public void clientLearnsTheAddressReportedLast() throws Exception {
        assertEquals(SECONDARY, learn(PRIMARY, SECONDARY));
    }

    private Association serverAssociation(String name, String peer, boolean started) throws Exception {
        Association association = management.addServerAssociation(peer, PEER_PORT, "server", name, IpChannelType.SCTP);
        association.setAssociationListener(stub(AssociationListener.class, null));
        if (started)
            management.startAssociation(name);
        return association;
    }

    private Association accept(String... peerAddresses) throws Exception {
        handler = new NettySctpServerHandler((NettyServerImpl) management.getServers().get(0), management);
        ctx = context(peerAddresses);
        handler.channelRegistered(ctx);
        return handler.association;
    }

    private String learn(String... peerAddresses) throws Exception {
        NettyAssociationImpl association = (NettyAssociationImpl) management.addAssociation("127.0.0.1", 2906, PRIMARY,
                PEER_PORT, "client", IpChannelType.SCTP, null);
        association.setAssociationListener(stub(AssociationListener.class, null));
        management.startAssociation("client");
        handler = new NettySctpClientHandler(association);
        ctx = context(peerAddresses);
        handler.channelActive(ctx);
        return association.getSecondaryPeerAddress();
    }

    // like Netty's channel: remoteAddress() is the first of allRemoteAddresses()
    private static ChannelHandlerContext context(String... peerAddresses) {
        Set<InetSocketAddress> addresses = new LinkedHashSet<>();
        Arrays.stream(peerAddresses).forEach(a -> addresses.add(new InetSocketAddress(a, PEER_PORT)));
        return stub(ChannelHandlerContext.class, stub(SctpChannel.class, addresses));
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, Object value) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (proxy, method, args) -> {
            switch (method.getName()) {
                case "channel":
                case "allRemoteAddresses":
                    return value;
                case "remoteAddress":
                    return ((Set<?>) value).iterator().next();
                default:
                    return null;
            }
        });
    }
}
