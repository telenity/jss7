package org.mobicents.protocols.ss7.m3ua.impl;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.apache.log4j.Logger;
import org.mobicents.protocols.api.Association;
import org.mobicents.protocols.api.IpChannelType;
import org.mobicents.protocols.api.Management;
import org.mobicents.protocols.sctp.netty.NettySctpManagementImpl;
import org.mobicents.protocols.ss7.m3ua.*;
import org.mobicents.protocols.ss7.m3ua.impl.message.MessageFactoryImpl;
import org.mobicents.protocols.ss7.m3ua.impl.message.ssnm.DestinationAvailableImpl;
import org.mobicents.protocols.ss7.m3ua.impl.message.ssnm.DestinationUPUnavailableImpl;
import org.mobicents.protocols.ss7.m3ua.impl.message.ssnm.DestinationUnavailableImpl;
import org.mobicents.protocols.ss7.m3ua.impl.message.ssnm.SignallingCongestionImpl;
import org.mobicents.protocols.ss7.m3ua.impl.parameter.CongestedIndicationImpl;
import org.mobicents.protocols.ss7.m3ua.impl.parameter.ParameterFactoryImpl;
import org.mobicents.protocols.ss7.m3ua.impl.parameter.UserCauseImpl;
import org.mobicents.protocols.ss7.m3ua.message.MessageClass;
import org.mobicents.protocols.ss7.m3ua.message.MessageType;
import org.mobicents.protocols.ss7.m3ua.message.ssnm.SignallingCongestion;
import org.mobicents.protocols.ss7.m3ua.parameter.*;
import org.mobicents.protocols.ss7.m3ua.parameter.CongestedIndication.CongestionLevel;
import org.mobicents.protocols.ss7.mtp.*;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class MultipleAspTest {
    private static final Logger logger = Logger.getLogger(MultipleAspTest.class);

    private static final int OPC = 4615;
    private static final int DPC1 = 5010;
    private static final int DPC2 = 5011;
    private static final int DPC3 = 5033;

    private static final String SERVER_HOST = "127.0.0.1";

    private static final String SERVER_NAME_STP1 = "stp1";
    private static final int SERVER_PORT_STP1 = 10001;
    private static final String SERVER_ASSOCIATION_NAME_STP1 = "stp1_server_assoc";
    private static final String SERVER_NAME_STP2 = "stp2";
    private static final int SERVER_PORT_STP2 = 10002;
    private static final String SERVER_ASSOCIATION_NAME_STP2 = "stp2_server_assoc";
    private static final String SERVER_NAME_STP3 = "stp3";
    private static final int SERVER_PORT_STP3 = 10003;
    private static final String SERVER_ASSOCIATION_NAME_STP3 = "stp3_server_assoc";

    private static final String CLIENT_HOST = "127.0.0.1";

    private static final int CLIENT_PORT_STP1 = 5001;
    private static final String CLIENT_ASSOCIATION_NAME_STP1 = "stp1_client_assoc";
    private static final int CLIENT_PORT_STP2 = 5002;
    private static final String CLIENT_ASSOCIATION_NAME_STP2 = "stp2_client_assoc";
    private static final int CLIENT_PORT_STP3 = 5003;
    private static final String CLIENT_ASSOCIATION_NAME_STP3 = "stp3_client_assoc";

    private Management sctpManagement = null;
    private M3UAManagementImpl m3uaMgmt = null;
    private ParameterFactoryImpl factory = new ParameterFactoryImpl();

    private Mtp3UserPartListenerImpl mtp3UserPartListener = null;

    private Client client;

    private Server serverStp1;
    private Server serverStp2;
    private Server serverStp3;

    public static String getSystemTempDirectory() {
        String tmpDir = System.getProperty("java.io.tmpdir");
        if (tmpDir != null && !tmpDir.isEmpty()) {
            return tmpDir;
        } else {
            // Fallback (very rare case)
            String os = System.getProperty("os.name").toLowerCase();
            if (os.contains("mac")) {
                return "/tmp"; // macOS default
            } else if (os.contains("nux")) {
                return "/tmp"; // Linux default
            } else {
                throw new IllegalStateException("Unsupported OS or no tmp directory found.");
            }
        }
    }

    @Before
    public void setup() throws Exception {
        mtp3UserPartListener = new Mtp3UserPartListenerImpl();

        client = new Client();

        serverStp1 = new Server(SERVER_NAME_STP1, SERVER_PORT_STP1, SERVER_ASSOCIATION_NAME_STP1,
                CLIENT_PORT_STP1, CLIENT_ASSOCIATION_NAME_STP1, DPC1);
        serverStp2 = new Server(SERVER_NAME_STP2, SERVER_PORT_STP2, SERVER_ASSOCIATION_NAME_STP2,
                CLIENT_PORT_STP2, CLIENT_ASSOCIATION_NAME_STP2, DPC2);
        serverStp3 = new Server(SERVER_NAME_STP3, SERVER_PORT_STP3, SERVER_ASSOCIATION_NAME_STP3,
                CLIENT_PORT_STP3, CLIENT_ASSOCIATION_NAME_STP3, DPC3);

        this.sctpManagement = new NettySctpManagementImpl("MultipleAspTest");
        this.sctpManagement.setPersistDir(getSystemTempDirectory());
        this.sctpManagement.setSingleThread(true);
        this.sctpManagement.start();
        this.sctpManagement.removeAllResourses();

        this.m3uaMgmt = new M3UAManagementImpl("MultipleAspTest");
        this.m3uaMgmt.setPersistDir(getSystemTempDirectory());
        this.m3uaMgmt.setTransportManagement(this.sctpManagement);
        this.m3uaMgmt.addMtp3UserPartListener(mtp3UserPartListener);
        this.m3uaMgmt.setMaxAsForRoute(3);
        this.m3uaMgmt.start();
        this.m3uaMgmt.removeAllResourses();
    }

    @After
    public void teardown() throws Exception {
        serverStp1.stop();
        serverStp2.stop();
        serverStp3.stop();
        client.stop();
        if (this.m3uaMgmt.isStarted()) {
            this.m3uaMgmt.stop();
        }
        if (this.m3uaMgmt.isStarted()) {
            this.m3uaMgmt.removeAllResourses();
        }
        if (this.sctpManagement.isStarted()) {
            this.sctpManagement.removeAllResourses();
        }
        if (this.sctpManagement.isStarted()) {
            this.sctpManagement.stop();
        }
    }

    @Test
    public void testStp1LinkGoesDown() throws Exception {
        serverStp1.start();
        serverStp2.start();
        serverStp3.start();

        client.start();
        waitFor("client ASes active", () -> isActive(client.localAsStp1) && isActive(client.localAsStp2)
                && isActive(client.localAsStp3));

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);
        waitForReceived(3);

        mtp3UserPartListener.reset();

        // stp1 link goes down
        serverStp1.stop();
        waitFor("STP1 AS out of service", () -> !isActive(client.localAsStp1));

        // send test messages
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);

        waitForReceived(5);
        assertEquals(mtp3UserPartListener.getReceivedData().size(), 5);
    }

    @Test
    public void testDunaFromUnrelatedPc() throws Exception {
        serverStp1.start();
        serverStp2.start();
        serverStp3.start();

        client.start();
        waitFor("client ASes active", () -> isActive(client.localAsStp1) && isActive(client.localAsStp2)
                && isActive(client.localAsStp3));

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);
        waitForReceived(3);

        mtp3UserPartListener.reset();

        client.sendDunaFromStp1(4060);

        // send test messages
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);

        waitForReceived(5);
        assertEquals(mtp3UserPartListener.getReceivedData().size(), 5);
        assertNull(mtp3UserPartListener.getMtp3PausePrimitive());
    }

    @Test
    public void testStp1SendsDunaItself() throws Exception {
        serverStp1.start();
        serverStp2.start();
        serverStp3.start();

        client.start();
        waitFor("client ASes active", () -> isActive(client.localAsStp1) && isActive(client.localAsStp2)
                && isActive(client.localAsStp3));

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);
        waitForReceived(3);

        mtp3UserPartListener.reset();

        // stp1 sends DUNA itself, link is UP
        client.sendDunaFromStp1(DPC1);
        waitFor("PAUSE", () -> mtp3UserPartListener.getMtp3PausePrimitive() != null);

        // send test messages
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);

        waitForReceived(5);
        assertEquals(mtp3UserPartListener.getReceivedData().size(), 5);
        assertNotNull(mtp3UserPartListener.getMtp3PausePrimitive());
        assertEquals(mtp3UserPartListener.getMtp3PausePrimitive().getAffectedDpc(), DPC1);
    }

    @Test
    public void testStp1SendsSconItself() throws Exception {
        serverStp1.start();
        serverStp2.start();
        serverStp3.start();

        client.start();
        waitFor("client ASes active", () -> isActive(client.localAsStp1) && isActive(client.localAsStp2)
                && isActive(client.localAsStp3));

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);
        waitForReceived(3);

        mtp3UserPartListener.reset();

        // stp1 sends SCON itself, link is UP
        client.sendSconFromStp1(DPC1);
        waitFor("STATUS", () -> mtp3UserPartListener.getMtp3StatusPrimitive() != null);

        // send test messages
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);

        waitForReceived(5);
        assertEquals(mtp3UserPartListener.getReceivedData().size(), 5);
        assertNotNull(mtp3UserPartListener.getMtp3StatusPrimitive());
        assertEquals(mtp3UserPartListener.getMtp3StatusPrimitive().getAffectedDpc(), DPC1);
        // RFC 4666 3.4.4: SCON without Congestion Indications is the ITU international method, i.e. congested
        assertEquals(mtp3UserPartListener.getMtp3StatusPrimitive().getCongestionLevel(), 1);

        // SCON(level 0), as STPs send in answer to DAUD, keeps level 0
        mtp3UserPartListener.reset();
        client.sendSconFromStp1(DPC1, CongestionLevel.UNDEFINED);
        waitFor("STATUS", () -> mtp3UserPartListener.getMtp3StatusPrimitive() != null);
        assertEquals(mtp3UserPartListener.getMtp3StatusPrimitive().getCongestionLevel(), 0);
    }

    @Test
    public void testStp1SendsDupuItself() throws Exception {
        serverStp1.start();
        serverStp2.start();
        serverStp3.start();

        client.start();
        waitFor("client ASes active", () -> isActive(client.localAsStp1) && isActive(client.localAsStp2)
                && isActive(client.localAsStp3));

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);
        waitForReceived(3);

        mtp3UserPartListener.reset();

        // stp1 sends DUPU itself, link is UP
        client.sendDupuFromStp1(DPC1);
        waitFor("STATUS", () -> mtp3UserPartListener.getMtp3StatusPrimitive() != null);

        // send test messages
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);

        waitForReceived(5);
        assertEquals(mtp3UserPartListener.getReceivedData().size(), 5);
        assertNotNull(mtp3UserPartListener.getMtp3StatusPrimitive());
        assertEquals(mtp3UserPartListener.getMtp3StatusPrimitive().getAffectedDpc(), DPC1);
        // RFC 4666 3.4.5: cause 0 is Unknown, not congestion
        assertEquals(Mtp3StatusCause.UserPartUnavailability_Unknown, mtp3UserPartListener.getMtp3StatusPrimitive().getCause());

        // the user part (5 ISUP) is passed up as is; the MTP3 user decides whether it is concerned
        mtp3UserPartListener.reset();
        client.sendDupuFromStp1(DPC1, 5, 1);
        waitFor("STATUS", () -> mtp3UserPartListener.getMtp3StatusPrimitive() != null);
        assertEquals(Mtp3StatusCause.UserPartUnavailability_UnequippedRemoteUser,
                mtp3UserPartListener.getMtp3StatusPrimitive().getCause());
        assertEquals(5, mtp3UserPartListener.getMtp3StatusPrimitive().getUserPart());

        mtp3UserPartListener.reset();
        client.sendDupuFromStp1(DPC1, 3, 2);
        waitFor("STATUS", () -> mtp3UserPartListener.getMtp3StatusPrimitive() != null);
        assertEquals(Mtp3StatusCause.UserPartUnavailability_InaccessibleRemoteUser,
                mtp3UserPartListener.getMtp3StatusPrimitive().getCause());
        assertEquals(3, mtp3UserPartListener.getMtp3StatusPrimitive().getUserPart());

        // a cause beyond RFC 4666 is reported as Unknown, not as a null cause
        mtp3UserPartListener.reset();
        client.sendDupuFromStp1(DPC1, 3, 7);
        waitFor("STATUS", () -> mtp3UserPartListener.getMtp3StatusPrimitive() != null);
        assertEquals(Mtp3StatusCause.UserPartUnavailability_Unknown, mtp3UserPartListener.getMtp3StatusPrimitive().getCause());
    }

    @Test
    public void testStp1SendsDunaForStp2() throws Exception {
        serverStp1.start();
        serverStp2.start();
        serverStp3.start();

        client.start();
        waitFor("client ASes active", () -> isActive(client.localAsStp1) && isActive(client.localAsStp2)
                && isActive(client.localAsStp3));

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);
        waitForReceived(3);

        mtp3UserPartListener.reset();

        // stp1 sends DUNA for stp2, link is UP
        client.sendDunaFromStp1(DPC2);

        // send test messages
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);

        waitForReceived(5);
        assertEquals(mtp3UserPartListener.getReceivedData().size(), 5);
        assertNull(mtp3UserPartListener.getMtp3PausePrimitive());
    }

    @Test
    public void testStp1IsDownStp2SendsDavaForStp1() throws Exception {
        serverStp1.start();
        serverStp2.start();
        serverStp3.start();

        client.start();
        waitFor("client ASes active", () -> isActive(client.localAsStp1) && isActive(client.localAsStp2)
                && isActive(client.localAsStp3));

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);
        waitForReceived(3);

        mtp3UserPartListener.reset();

        // stp1 link goes down
        serverStp1.stop();
        waitFor("STP1 AS out of service", () -> !isActive(client.localAsStp1));

        client.sendDavaFromStp2(DPC1);

        // send test messages
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);

        waitForReceived(5);
        assertEquals(mtp3UserPartListener.getReceivedData().size(), 5);
        assertNull(mtp3UserPartListener.getMtp3ResumePrimitive());
    }

    @Test
    public void testStp1IsDownStp2SendsDunaForStp1() throws Exception {
        serverStp1.start();
        serverStp2.start();
        serverStp3.start();

        client.start();
        waitFor("client ASes active", () -> isActive(client.localAsStp1) && isActive(client.localAsStp2)
                && isActive(client.localAsStp3));

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);
        waitForReceived(3);

        mtp3UserPartListener.reset();

        // stp1 link goes down
        serverStp1.stop();
        waitFor("lost association pauses DPC1", () -> mtp3UserPartListener.getMtp3PausePrimitive() != null);
        mtp3UserPartListener.reset();

        // DPC1 is not routed via STP2: its DUNA adds no PAUSE
        client.sendDunaFromStp2(DPC1);

        // send test messages
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);

        waitForReceived(5);
        assertEquals(mtp3UserPartListener.getReceivedData().size(), 5);
        assertNull(mtp3UserPartListener.getMtp3PausePrimitive());
    }

    @Test
    public void testStp1IsDownStp2SendsSconForStp1() throws Exception {
        serverStp1.start();
        serverStp2.start();
        serverStp3.start();

        client.start();
        waitFor("client ASes active", () -> isActive(client.localAsStp1) && isActive(client.localAsStp2)
                && isActive(client.localAsStp3));

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);
        waitForReceived(3);

        mtp3UserPartListener.reset();

        // stp1 link goes down
        serverStp1.stop();
        waitFor("STP1 AS out of service", () -> !isActive(client.localAsStp1));

        client.sendSconFromStp2(DPC1);

        // send test messages
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);

        waitForReceived(5);
        assertEquals(mtp3UserPartListener.getReceivedData().size(), 5);
        assertNull(mtp3UserPartListener.getMtp3StatusPrimitive());
    }

    @Test
    public void testStp1IsDownAndUp() throws Exception {
        serverStp1.start();
        serverStp2.start();
        serverStp3.start();

        client.start();
        waitFor("client ASes active", () -> isActive(client.localAsStp1) && isActive(client.localAsStp2)
                && isActive(client.localAsStp3));

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);
        waitForReceived(3);

        mtp3UserPartListener.reset();

        // stp1 link goes down
        serverStp1.stop();
        waitFor("lost association pauses DPC1", () -> mtp3UserPartListener.getMtp3PausePrimitive() != null);

        // stp1 link goes up
        serverStp1.start();
        waitFor("STP1 back", () -> isActive(client.localAsStp1)
                && mtp3UserPartListener.getMtp3ResumePrimitive() != null);

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);

        waitForReceived(6);
        assertEquals(mtp3UserPartListener.getReceivedData().size(), 6);
        // not null, because internal DUNA was sent
        assertNotNull(mtp3UserPartListener.getMtp3PausePrimitive());
        // not null, because internal DAVA was sent
        assertNotNull(mtp3UserPartListener.getMtp3ResumePrimitive());
    }

    @Test
    public void testMultipleRoutes() throws Exception {
        serverStp1.start();
        serverStp2.start();
        serverStp3.start();

        client.start();
        waitFor("client ASes active", () -> isActive(client.localAsStp1) && isActive(client.localAsStp2)
                && isActive(client.localAsStp3));

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);
        waitForReceived(3);

        mtp3UserPartListener.reset();

        // add second routes
        m3uaMgmt.addRoute(DPC1, -1, -1, "localAsStp2");
        m3uaMgmt.addRoute(DPC2, -1, -1, "localAsStp1");
        m3uaMgmt.addRoute(DPC3, -1, -1, "localAsStp2");

        // stp1 link goes down
        serverStp1.stop();
        waitFor("STP1 AS out of service", () -> !isActive(client.localAsStp1));

        // DPC1 -> STP1 + STP2
        // DPC2 -> STP2 + STP1
        // DPC3 -> STP3 + STP2
        // stp2 sends DUNA for DPC3: unreachable via STP2 only (RFC 4666 3.4.1)
        // DPC1 -> STP2
        // DPC2 -> STP2
        // DPC3 -> STP3
        client.sendDunaFromStp2(DPC3);
        waitFor("STP1's T(r) expired", () -> AsState.getState(client.localAsStp1.getPeerFSM().getState().getName())
                != AsState.PENDING);

        // send test messages
        client.sendPayload(DPC1);
        client.sendPayload(DPC2);
        client.sendPayload(DPC3);

        waitForReceived(6);
        assertEquals(mtp3UserPartListener.getReceivedData().size(), 6);
        assertNull("DPC3 is still reachable via STP3", mtp3UserPartListener.getMtp3PausePrimitive());
    }

    private boolean isActive(AsImpl as) {
        return m3uaMgmt.getRouteManagement().isAsActive(as);
    }

    private void waitForReceived(int n) throws InterruptedException {
        waitFor(n + " messages received", () -> mtp3UserPartListener.getReceivedData().size() >= n);
    }

    /** Polls instead of fixed sleeps; fails after 20 s. */
    private static void waitFor(String what, java.util.function.BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + 20000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > end) {
                fail("Timed out waiting for " + what);
            }
            Thread.sleep(20);
        }
    }

    private class Client {

        private AsImpl localAsStp1;
        private AspImpl localAspStp1;
        private AspFactoryImpl localAspFactoryStp1;

        private AsImpl localAsStp2;
        private AspImpl localAspStp2;
        private AspFactoryImpl localAspFactoryStp2;

        private AsImpl localAsStp3;
        private AspImpl localAspStp3;
        private AspFactoryImpl localAspFactoryStp3;

        public Client() {
        }

        public void start() throws Exception {
            IpChannelType ipChannelType = IpChannelType.TCP;

            sctpManagement.addAssociation(CLIENT_HOST, CLIENT_PORT_STP1, SERVER_HOST, SERVER_PORT_STP1,
                    CLIENT_ASSOCIATION_NAME_STP1, ipChannelType, null);
            sctpManagement.addAssociation(CLIENT_HOST, CLIENT_PORT_STP2, SERVER_HOST, SERVER_PORT_STP2,
                    CLIENT_ASSOCIATION_NAME_STP2, ipChannelType, null);
            sctpManagement.addAssociation(CLIENT_HOST, CLIENT_PORT_STP3, SERVER_HOST, SERVER_PORT_STP3,
                    CLIENT_ASSOCIATION_NAME_STP3, ipChannelType, null);

            TrafficModeType trafficModeType = factory.createTrafficModeType(TrafficModeType.Loadshare);
            localAsStp1 = (AsImpl) m3uaMgmt.createAs("localAsStp1", Functionality.AS, ExchangeType.SE,
                    IPSPType.CLIENT, null, trafficModeType, 1, null);
            localAsStp2 = (AsImpl) m3uaMgmt.createAs("localAsStp2", Functionality.AS, ExchangeType.SE,
                    IPSPType.CLIENT, null, trafficModeType, 1, null);
            localAsStp3 = (AsImpl) m3uaMgmt.createAs("localAsStp3", Functionality.AS, ExchangeType.SE,
                    IPSPType.CLIENT, null, trafficModeType, 1, null);

            localAspFactoryStp1 = (AspFactoryImpl) m3uaMgmt.createAspFactory("localAspStp1",
                    CLIENT_ASSOCIATION_NAME_STP1, false);
            localAspFactoryStp2 = (AspFactoryImpl) m3uaMgmt.createAspFactory("localAspStp2",
                    CLIENT_ASSOCIATION_NAME_STP2, false);
            localAspFactoryStp3 = (AspFactoryImpl) m3uaMgmt.createAspFactory("localAspStp3",
                    CLIENT_ASSOCIATION_NAME_STP3, false);

            localAspStp1 = m3uaMgmt.assignAspToAs("localAsStp1", "localAspStp1");
            localAspStp2 = m3uaMgmt.assignAspToAs("localAsStp2", "localAspStp2");
            localAspStp3 = m3uaMgmt.assignAspToAs("localAsStp3", "localAspStp3");

            m3uaMgmt.addRoute(DPC1, -1, -1, "localAsStp1");
            m3uaMgmt.addRoute(DPC2, -1, -1, "localAsStp2");
            m3uaMgmt.addRoute(DPC3, -1, -1, "localAsStp3");

            m3uaMgmt.startAsp("localAspStp1");
            m3uaMgmt.startAsp("localAspStp2");
            m3uaMgmt.startAsp("localAspStp3");
        }

        public void stop() throws Exception {
            m3uaMgmt.stopAsp("localAspStp1");
            m3uaMgmt.stopAsp("localAspStp2");
            m3uaMgmt.stopAsp("localAspStp3");
        }

        public void stopClient() throws Exception {
            m3uaMgmt.removeRoute(DPC1, -1, -1, "localAspStp1");
            m3uaMgmt.removeRoute(DPC2, -1, -1, "localAspStp2");
            m3uaMgmt.removeRoute(DPC3, -1, -1, "localAspStp3");

            m3uaMgmt.unassignAspFromAs("localAsStp1", "localAspStp1");
            m3uaMgmt.unassignAspFromAs("localAsStp2", "localAspStp2");
            m3uaMgmt.unassignAspFromAs("localAsStp3", "localAspStp3");

            m3uaMgmt.destroyAspFactory("localAspStp1");
            m3uaMgmt.destroyAspFactory("localAspStp2");
            m3uaMgmt.destroyAspFactory("localAspStp3");

            m3uaMgmt.destroyAs("localAsStp1");
            m3uaMgmt.destroyAs("localAsStp2");
            m3uaMgmt.destroyAs("localAsStp3");

            sctpManagement.removeAssociation(CLIENT_ASSOCIATION_NAME_STP1);
            sctpManagement.removeAssociation(CLIENT_ASSOCIATION_NAME_STP2);
            sctpManagement.removeAssociation(CLIENT_ASSOCIATION_NAME_STP3);
        }

        public void sendPayload(int dpc) throws Exception {
            Mtp3TransferPrimitiveFactory factory = m3uaMgmt.getMtp3TransferPrimitiveFactory();
            Mtp3TransferPrimitive mtp3TransferPrimitive = factory.createMtp3TransferPrimitive(3, 1, 0, OPC, dpc, 1, new byte[]{1, 2, 3, 4});
            m3uaMgmt.sendMessage(mtp3TransferPrimitive);
        }

        public void sendDunaFromStp1(int dpc) {
            MessageFactoryImpl messageFactory = new MessageFactoryImpl();
            ByteBuf byteBuf = Unpooled.buffer();

            DestinationUnavailableImpl msg = (DestinationUnavailableImpl) messageFactory.createMessage(
                    MessageClass.SIGNALING_NETWORK_MANAGEMENT, MessageType.DESTINATION_UNAVAILABLE);
            AffectedPointCode afpc = factory.createAffectedPointCode(new int[]{dpc}, new short[]{0});
            msg.setAffectedPointCodes(afpc);
            msg.encode(byteBuf);

            localAspFactoryStp1.processPayload(IpChannelType.TCP, byteBuf);
        }

        public void sendDavaFromStp2(int dpc) {
            MessageFactoryImpl messageFactory = new MessageFactoryImpl();
            ByteBuf byteBuf = Unpooled.buffer();

            DestinationAvailableImpl msg = (DestinationAvailableImpl) messageFactory.createMessage(
                    MessageClass.SIGNALING_NETWORK_MANAGEMENT, MessageType.DESTINATION_AVAILABLE);
            AffectedPointCode afpc = factory.createAffectedPointCode(new int[]{dpc}, new short[]{0});
            msg.setAffectedPointCodes(afpc);
            msg.encode(byteBuf);

            localAspFactoryStp2.processPayload(IpChannelType.TCP, byteBuf);
        }

        public void sendDunaFromStp2(int dpc) {
            MessageFactoryImpl messageFactory = new MessageFactoryImpl();
            ByteBuf byteBuf = Unpooled.buffer();

            DestinationUnavailableImpl msg = (DestinationUnavailableImpl) messageFactory.createMessage(
                    MessageClass.SIGNALING_NETWORK_MANAGEMENT, MessageType.DESTINATION_UNAVAILABLE);
            AffectedPointCode afpc = factory.createAffectedPointCode(new int[]{dpc}, new short[]{0});
            msg.setAffectedPointCodes(afpc);
            msg.encode(byteBuf);

            localAspFactoryStp2.processPayload(IpChannelType.TCP, byteBuf);
        }

        public void sendSconFromStp1(int dpc) {
            sendSconFromStp1(dpc, null);
        }

        public void sendSconFromStp1(int dpc, CongestionLevel level) {
            MessageFactoryImpl messageFactory = new MessageFactoryImpl();
            ByteBuf byteBuf = Unpooled.buffer();

            SignallingCongestionImpl msg = (SignallingCongestionImpl) messageFactory.createMessage(
                    MessageClass.SIGNALING_NETWORK_MANAGEMENT, MessageType.SIGNALING_CONGESTION);
            AffectedPointCode afpc = factory.createAffectedPointCode(new int[]{dpc}, new short[]{0});
            msg.setAffectedPointCodes(afpc);
            if (level != null) {
                msg.setCongestedIndication(factory.createCongestedIndication(level));
            }
            msg.encode(byteBuf);

            localAspFactoryStp1.processPayload(IpChannelType.TCP, byteBuf);
        }

        public void sendSconFromStp2(int dpc) {
            MessageFactoryImpl messageFactory = new MessageFactoryImpl();
            ByteBuf byteBuf = Unpooled.buffer();

            SignallingCongestionImpl msg = (SignallingCongestionImpl) messageFactory.createMessage(
                    MessageClass.SIGNALING_NETWORK_MANAGEMENT, MessageType.SIGNALING_CONGESTION);
            AffectedPointCode afpc = factory.createAffectedPointCode(new int[]{dpc}, new short[]{0});
            msg.setAffectedPointCodes(afpc);
            msg.encode(byteBuf);

            localAspFactoryStp2.processPayload(IpChannelType.TCP, byteBuf);
        }

        public void sendDupuFromStp1(int dpc) {
            sendDupuFromStp1(dpc, 3, 0);
        }

        public void sendDupuFromStp1(int dpc, int user, int cause) {
            MessageFactoryImpl messageFactory = new MessageFactoryImpl();
            ByteBuf byteBuf = Unpooled.buffer();

            DestinationUPUnavailableImpl msg = (DestinationUPUnavailableImpl) messageFactory.createMessage(
                    MessageClass.SIGNALING_NETWORK_MANAGEMENT, MessageType.DESTINATION_USER_PART_UNAVAILABLE);
            AffectedPointCode afpc = factory.createAffectedPointCode(new int[]{dpc}, new short[]{0});
            msg.setAffectedPointCode(afpc);
            UserCauseImpl usrCa = (UserCauseImpl) factory.createUserCause(user, cause);
            msg.setUserCause(usrCa);
            msg.encode(byteBuf);

            localAspFactoryStp1.processPayload(IpChannelType.TCP, byteBuf);
        }

        public void sendDupuFromStp2(int dpc) {
            MessageFactoryImpl messageFactory = new MessageFactoryImpl();
            ByteBuf byteBuf = Unpooled.buffer();

            DestinationUPUnavailableImpl msg = (DestinationUPUnavailableImpl) messageFactory.createMessage(
                    MessageClass.SIGNALING_NETWORK_MANAGEMENT, MessageType.DESTINATION_USER_PART_UNAVAILABLE);
            AffectedPointCode afpc = factory.createAffectedPointCode(new int[]{dpc}, new short[]{0});
            msg.setAffectedPointCode(afpc);
            UserCauseImpl usrCa = (UserCauseImpl) factory.createUserCause(5, 0);
            msg.setUserCause(usrCa);
            msg.encode(byteBuf);

            localAspFactoryStp2.processPayload(IpChannelType.TCP, byteBuf);
        }
    }

    private class Server {
        private final String SERVER_NAME;
        private final int SERVER_PORT;
        private final String SERVER_ASSOCIATION_NAME;
        private final int CLIENT_PORT;
        private final String CLIENT_ASSOCIATION_NAME;

        private AsImpl remAs;
        private AspImpl remAsp;
        private AspFactoryImpl remAspFactory;

        private final int pc;

        public Server(String serverName, int serverPort, String serverAssociationName,
                      int clientPort, String clientAssociationName, int pc) {
            this.SERVER_NAME = serverName;
            this.SERVER_PORT = serverPort;
            this.SERVER_ASSOCIATION_NAME = serverAssociationName;
            this.CLIENT_PORT = clientPort;
            this.CLIENT_ASSOCIATION_NAME = clientAssociationName;
            this.pc = pc;
        }

        private void start() throws Exception {
            IpChannelType ipChannelType = IpChannelType.TCP;

            sctpManagement.addServer(SERVER_NAME, SERVER_HOST, SERVER_PORT, ipChannelType, null);
            sctpManagement.addServerAssociation(CLIENT_HOST, CLIENT_PORT, SERVER_NAME, SERVER_ASSOCIATION_NAME,
                    ipChannelType);
            sctpManagement.startServer(SERVER_NAME);

            TrafficModeType trafficModeType = factory.createTrafficModeType(TrafficModeType.Loadshare);
            remAs = (AsImpl) m3uaMgmt.createAs(SERVER_NAME + "_as", Functionality.SGW, ExchangeType.SE,
                    IPSPType.CLIENT, null, trafficModeType, 1, null);
            remAspFactory = (AspFactoryImpl) m3uaMgmt.createAspFactory(SERVER_NAME + "_asp",
                    SERVER_ASSOCIATION_NAME, false);
            remAsp = m3uaMgmt.assignAspToAs(SERVER_NAME + "_as", SERVER_NAME + "_asp");
            m3uaMgmt.addRoute(OPC, -1, -1, SERVER_NAME + "_as");
            m3uaMgmt.startAsp(SERVER_NAME + "_asp");
        }

        public void stop() throws Exception {
            if (m3uaMgmt.getAs(SERVER_NAME + "_as") != null) {
                m3uaMgmt.stopAsp(SERVER_NAME + "_asp");
                // the peer FSM goes DOWN when the association closes, after stopAsp returns
                waitFor(SERVER_NAME + " ASP peer FSM down",
                        () -> AspState.getState(remAsp.getPeerFSM().getState().getName()) == AspState.DOWN);
                m3uaMgmt.removeRoute(OPC, -1, -1, SERVER_NAME + "_as");
                m3uaMgmt.unassignAspFromAs(SERVER_NAME + "_as", SERVER_NAME + "_asp");
                m3uaMgmt.destroyAspFactory(SERVER_NAME + "_asp");
                m3uaMgmt.destroyAs(SERVER_NAME + "_as");
                sctpManagement.removeAssociation(SERVER_ASSOCIATION_NAME);
                sctpManagement.stopServer(SERVER_NAME);
                sctpManagement.removeServer(SERVER_NAME);
            }
        }

        public void sendPayload(int dpc) throws Exception {
            Mtp3TransferPrimitiveFactory factory = m3uaMgmt.getMtp3TransferPrimitiveFactory();
            Mtp3TransferPrimitive mtp3TransferPrimitive = factory.createMtp3TransferPrimitive(3, 1, 0, pc, OPC, 1, new byte[]{1, 2, 3, 4});
            m3uaMgmt.sendMessage(mtp3TransferPrimitive);
        }

        public AsImpl getRemAs() {
            return remAs;
        }

        public AspImpl getRemAsp() {
            return remAsp;
        }

        public AspFactoryImpl getRemAspFactory() {
            return remAspFactory;
        }
    }

    private class Mtp3UserPartListenerImpl implements Mtp3UserPartListener {
        private final List<Mtp3TransferPrimitive> receivedData = new CopyOnWriteArrayList<>();
        private volatile Mtp3ResumePrimitive mtp3ResumePrimitive;
        private volatile Mtp3PausePrimitive mtp3PausePrimitive;
        private volatile Mtp3StatusPrimitive mtp3StatusPrimitive;

        public List<Mtp3TransferPrimitive> getReceivedData() {
            return receivedData;
        }

        public Mtp3ResumePrimitive getMtp3ResumePrimitive() {
            return mtp3ResumePrimitive;
        }

        public Mtp3PausePrimitive getMtp3PausePrimitive() {
            return mtp3PausePrimitive;
        }

        public Mtp3StatusPrimitive getMtp3StatusPrimitive() {
            return mtp3StatusPrimitive;
        }

        public void reset() {
            mtp3ResumePrimitive = null;
            mtp3PausePrimitive = null;
            mtp3StatusPrimitive = null;
        }

        @Override
        public void onMtp3PauseMessage(Mtp3PausePrimitive pause) {
            logger.info("Received Mtp3PausePrimitive: " + pause);
            mtp3PausePrimitive = pause;
        }

        @Override
        public void onMtp3ResumeMessage(Mtp3ResumePrimitive resume) {
            logger.info("Received Mtp3ResumePrimitive:" + resume);
            mtp3ResumePrimitive = resume;
        }

        @Override
        public void onMtp3StatusMessage(Mtp3StatusPrimitive status) {
            logger.info("Received Mtp3StatusPrimitive:" + status);
            mtp3StatusPrimitive = status;
        }

        @Override
        public void onMtp3TransferMessage(Mtp3TransferPrimitive value) {
            receivedData.add(value);
        }
    }
}
