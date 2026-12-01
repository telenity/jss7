package org.mobicents.protocols.sctp.netty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;
import static org.mobicents.protocols.sctp.netty.SctpTestSupport.await;
import static org.mobicents.protocols.sctp.netty.SctpTestSupport.freePort;

import java.io.File;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Logger;
import org.apache.log4j.spi.LoggingEvent;
import org.junit.After;
import org.junit.Test;
import org.mobicents.protocols.api.Association;
import org.mobicents.protocols.api.AssociationListener;
import org.mobicents.protocols.api.IpChannelType;
import org.mobicents.protocols.api.PayloadData;

import com.sun.nio.sctp.SctpChannel;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

/**
 * Recovery of a client association that reconnects from a fixed local port after its peer stops answering. The SCTP
 * cases need Linux SCTP (libsctp); the silent-peer cases also need iptables with CAP_NET_ADMIN. Both are skipped without.
 */
public class NettyAssociationRecoveryTest {

    private NettySctpManagementImpl management;
    private int serverPort;
    private int clientPort;
    private final AtomicInteger clientUps = new AtomicInteger();
    private final ConnectErrors connectErrors = new ConnectErrors();
    private String dropRule;

    private void setUp(IpChannelType type, String[] clientExtraAddresses) throws Exception {
        serverPort = freePort();
        clientPort = freePort();
        management = new NettySctpManagementImpl("recovery-test");
        management.setPersistDir(Files.createTempDirectory("recovery-test").toString());
        management.start();
        management.setConnectDelay(300);
        management.removeAllResourses();

        management.addServer("server", "127.0.0.1", serverPort, type, false, 0, null);
        management.addServerAssociation("127.0.0.1", clientPort, "server", "serverAssoc", type);
        management.addAssociation("127.0.0.1", clientPort, "127.0.0.1", serverPort, "clientAssoc", type,
                clientExtraAddresses);
        management.getAssociation("serverAssoc").setAssociationListener(new Listener(null));
        management.getAssociation("clientAssoc").setAssociationListener(new Listener(clientUps));
        Logger.getLogger(NettyAssociationImpl.class).addAppender(connectErrors);
    }

    private void connect() throws Exception {
        management.startServer("server");
        management.startAssociation("serverAssoc");
        management.startAssociation("clientAssoc");
        await(() -> clientUps.get() == 1, 5000);
        assertEquals("first connect", 1, clientUps.get());
    }

    @After
    public void tearDown() throws Exception {
        if (dropRule != null)
            iptables("-D " + dropRule);
        Logger.getLogger(NettyAssociationImpl.class).removeAppender(connectErrors);
        if (management != null) {
            management.abortAssociation("clientAssoc"); // a graceful close would leave the port in TIME_WAIT (TCP)
            management.removeAllResourses();
            management.stop();
        }
    }

    // Aborted, the old connection frees the fixed local port at once, so the restart binds it straight away. Stopped
    // gracefully, a TCP client port would sit in TIME_WAIT (an SCTP one in SHUTDOWN, see below).
    @Test
    public void tcpAbortedRestartReconnectsAtOnce() throws Exception {
        setUp(IpChannelType.TCP, null);
        connect();

        management.abortAssociation("clientAssoc");
        management.startAssociation("clientAssoc");

        await(() -> clientUps.get() == 2, 3000);
        assertEquals("reconnected from the same local port", 2, clientUps.get());
    }

    // M3UA aborts and restarts an association once heartbeats go unanswered. Nothing is left holding the port, only one
    // reconnect attempt binds it, and the association comes back once the peer answers again.
    @Test
    public void sctpAbortedRestartLeavesNoShutdownBehind() throws Exception {
        assumeSilentPeerPossible();
        setUp(IpChannelType.SCTP, null);
        connect();

        silencePeer();
        management.abortAssociation("clientAssoc");
        management.startAssociation("clientAssoc");
        Thread.sleep(1000);

        assertEquals(0, associationsShuttingDown(clientPort));
        assertEquals("no second attempt failing with EADDRINUSE", 0, connectErrors.bindFailures.get());

        unsilencePeer();
        await(() -> clientUps.get() == 2, 20000);
        assertEquals("reconnects once the peer answers", 2, clientUps.get());
    }

    // Control for the test above, pinning the kernel behaviour the abort works around: a graceful stop to a silent peer
    // leaves the old association in SHUTDOWN, holding the port.
    @Test
    public void sctpGracefulRestartLeavesAShutdownHoldingThePort() throws Exception {
        assumeSilentPeerPossible();
        setUp(IpChannelType.SCTP, null);
        connect();

        silencePeer();
        management.stopAssociation("clientAssoc");
        management.startAssociation("clientAssoc");
        Thread.sleep(1000);

        assertEquals(1, associationsShuttingDown(clientPort));
    }

    // Stopped while its INIT is still unanswered, an attempt has no channel handler yet: stop must close it anyway,
    // or it holds the local port until the INIT retransmissions run out.
    @Test
    public void stopClosesAnAttemptStillConnecting() throws Exception {
        assumeSilentPeerPossible();
        setUp(IpChannelType.SCTP, null);
        management.startServer("server");
        management.startAssociation("serverAssoc");

        silencePeer();
        management.startAssociation("clientAssoc");
        Thread.sleep(500);
        management.stopAssociation("clientAssoc");
        Thread.sleep(500);

        assertPortFree(clientPort);
    }

    // The secondary local address is not on this host: bindAddress fails after the primary bind. The channel must be
    // closed (port released) and the association must keep retrying.
    @Test
    public void failedSecondaryBindReleasesThePortAndRetries() throws Exception {
        assumeTrue("needs Linux SCTP", NettySctpTransferTest.checkSctpEnabled());
        setUp(IpChannelType.SCTP, new String[] { "192.0.2.1" }); // TEST-NET-1, never local

        management.startAssociation("clientAssoc");
        await(() -> connectErrors.all.get() >= 3, 5000);
        assertTrue("retries after a failed secondary bind", connectErrors.all.get() >= 3);

        management.stopAssociation("clientAssoc");
        Thread.sleep(500);
        assertPortFree(clientPort);
    }

    // A dead association fails every send, and users log each failure: the exception carries no stack trace.
    @Test
    public void sendOnADownAssociationThrowsWithoutStackTrace() throws Exception {
        Association client = new NettyAssociationImpl("127.0.0.1", 1, "127.0.0.1", 2, "never-started", IpChannelType.SCTP,
                null, null);
        ByteBuf data = Unpooled.buffer(1).writeByte(1);
        try {
            client.send(new PayloadData(1, data, true, false, 3, 0));
            throw new AssertionError("send on a stopped association must throw");
        } catch (NettyAssociationImpl.ChannelDownException e) {
            assertEquals(0, e.getStackTrace().length);
        } finally {
            data.release();
        }
    }

    private static void assumeSilentPeerPossible() {
        assumeTrue("needs Linux SCTP", NettySctpTransferTest.checkSctpEnabled());
        assumeTrue("needs iptables with CAP_NET_ADMIN", iptables("-L INPUT -n") == 0);
    }

    // nothing reaches the server port any more: the peer neither answers INIT nor SHUTDOWN
    private void silencePeer() {
        dropRule = "INPUT -p sctp --dport " + serverPort + " -j DROP";
        assertEquals(0, iptables("-I " + dropRule));
    }

    private void unsilencePeer() {
        assertEquals("drop rule removed", 0, iptables("-D " + dropRule));
        dropRule = null; // kept until removed, so tearDown retries a failed removal
    }

    private static void assertPortFree(int port) throws Exception {
        try (SctpChannel probe = SctpChannel.open()) {
            probe.bind(new InetSocketAddress("127.0.0.1", port)); // BindException if a channel still holds it
        }
    }

    // /proc/net/sctp/assocs: field 5 is the state (4..7 = SHUTDOWN_*), field 12 the local port
    private static int associationsShuttingDown(int localPort) throws Exception {
        int n = 0;
        for (String line : Files.readAllLines(Paths.get("/proc/net/sctp/assocs"))) {
            String[] f = line.trim().split("\\s+");
            if (f.length > 12 && f[11].equals(String.valueOf(localPort))) {
                int state = Integer.parseInt(f[4]);
                if (state >= 4 && state <= 7)
                    n++;
            }
        }
        return n;
    }

    // output discarded: surefire reads the forked JVM's stdout as its own channel
    private static int iptables(String args) {
        try {
            File devNull = new File("/dev/null");
            return new ProcessBuilder("sh", "-c", "iptables " + args).redirectOutput(devNull).redirectError(devNull)
                    .start().waitFor();
        } catch (Exception e) {
            return -1;
        }
    }

    /** Counts the "Exception while finishing connection" errors, and those that are EADDRINUSE. */
    private static class ConnectErrors extends AppenderSkeleton {
        final AtomicInteger all = new AtomicInteger();
        final AtomicInteger bindFailures = new AtomicInteger();

        @Override
        protected void append(LoggingEvent event) {
            if (!String.valueOf(event.getMessage()).startsWith("Exception while finishing connection"))
                return;
            all.incrementAndGet();
            if (event.getThrowableInformation() != null
                    && event.getThrowableInformation().getThrowable() instanceof BindException)
                bindFailures.incrementAndGet();
        }

        @Override
        public void close() {
        }

        @Override
        public boolean requiresLayout() {
            return false;
        }
    }

    private static class Listener implements AssociationListener {
        private final AtomicInteger ups;

        Listener(AtomicInteger ups) {
            this.ups = ups;
        }

        @Override
        public void onCommunicationUp(Association association, int maxInboundStreams, int maxOutboundStreams) {
            if (ups != null)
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
