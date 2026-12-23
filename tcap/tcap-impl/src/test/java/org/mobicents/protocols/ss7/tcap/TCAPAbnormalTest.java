/*
 * TeleStax, Open Source Cloud Communications
 * Copyright 2012, Telestax Inc and individual contributors
 * by the @authors tag. See the copyright.txt in the distribution for a
 * full listing of individual contributors.
 *
 * This is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation; either version 2.1 of
 * the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this software; if not, write to the Free
 * Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
 * 02110-1301 USA, or see the FSF site: http://www.fsf.org.
 */

package org.mobicents.protocols.ss7.tcap;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.sccp.impl.SccpHarness;
import org.mobicents.protocols.ss7.sccp.message.SccpDataMessage;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;
import org.mobicents.protocols.ss7.tcap.api.TCAPSendException;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.TRPseudoState;
import org.mobicents.protocols.asn.AsnOutputStream;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCUserAbortIndication;
import org.mobicents.protocols.ss7.tcap.asn.AbortSourceType;
import org.mobicents.protocols.ss7.tcap.asn.DialogPortion;
import org.mobicents.protocols.ss7.tcap.asn.DialogServiceUserType;
import org.mobicents.protocols.ss7.tcap.asn.DialogRequestAPDU;
import org.mobicents.protocols.ss7.tcap.asn.Encodable;
import org.mobicents.protocols.ss7.tcap.asn.TcapFactory;
import org.mobicents.protocols.ss7.tcap.asn.comp.TCContinueMessage;
import org.mobicents.protocols.ss7.tcap.asn.comp.TCEndMessage;
import org.mobicents.protocols.ss7.tcap.asn.comp.TCAbortMessage;
import org.mobicents.protocols.ss7.tcap.asn.DialogResponseAPDU;
import org.mobicents.protocols.ss7.tcap.asn.Result;
import org.mobicents.protocols.ss7.tcap.asn.ResultSourceDiagnostic;
import org.mobicents.protocols.ss7.tcap.asn.ResultType;
import org.mobicents.protocols.ss7.tcap.asn.UserInformation;
import org.mobicents.protocols.ss7.tcap.asn.Utils;
import org.mobicents.protocols.ss7.tcap.asn.comp.Invoke;
import org.mobicents.protocols.ss7.tcap.asn.comp.PAbortCauseType;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Test for abnormal situation processing
 *
 * @author sergey vetyutnev
 *
 */
public class TCAPAbnormalTest extends SccpHarness {

    public static final long WAIT_TIME = 200;
    public static final long INVOKE_WAIT_TIME = 200;
    private static final int _DIALOG_TIMEOUT = 500;
    private static final int _LATCH_TIMEOUT = 15000;

    private TCAPStackImpl tcapStack1;
    private TCAPStackImpl tcapStack2;
    private SccpAddress peer1Address;
    private SccpAddress peer2Address;
    private Client client;
    private Server server;

    public TCAPAbnormalTest() {

    }

    @Before
    public void setUpClass() {
        this.sccpStack1Name = "TCAPFunctionalTestSccpStack1";
        this.sccpStack2Name = "TCAPFunctionalTestSccpStack2";
        System.out.println("setUpClass");
    }

    @After
    public void tearDownClass() throws Exception {
        System.out.println("tearDownClass");
    }

    /*
     * (non-Javadoc)
     *
     * @see junit.framework.TestCase#setUp()
     */
    @Before
    public void setUp() throws Exception {
        System.out.println("setUp");
        super.setUp();

        peer1Address = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 1, null, 8);
        peer2Address = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 2, null, 8);

        this.tcapStack1 = new TCAPStackImpl(this.sccpProvider1, 8);
        this.tcapStack2 = new TCAPStackImpl(this.sccpProvider2, 8);

        this.tcapStack1.setInvokeTimeout(0);
        this.tcapStack2.setInvokeTimeout(0);
        this.tcapStack1.setDialogIdleTimeout(_DIALOG_TIMEOUT);
        this.tcapStack2.setDialogIdleTimeout(_DIALOG_TIMEOUT);


        this.tcapStack1.start();
        this.tcapStack2.start();
        //create test classes
        this.client = new Client(this.tcapStack1, peer1Address, peer2Address);
        this.server = new Server(this.tcapStack2, peer2Address, peer1Address);

    }

    /*
     * (non-Javadoc)
     *
     * @see junit.framework.TestCase#tearDown()
     */
    @After
    public void tearDown() {
        this.tcapStack1.stop();
        this.tcapStack2.stop();
        super.tearDown();

    }

    /**
     * A case of receiving TC-Begin + AARQ apdu + unsupported protocol version (supported only V2) TC-BEGIN + AARQ apdu
     * (unsupported protocol version) TC-ABORT + PAbortCauseType.NoCommonDialogPortion
     */
    @Test
    public void badDialogProtocolVersionTest() throws Exception {

        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createReceivedEvent(EventType.PAbort, null, 0, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 1, stamp);
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();

        CountDownLatch latch = new CountDownLatch(1);
        client.setDoneLatch(latch);

        client.startClientDialog();
        SccpDataMessage message = this.sccpProvider1.getMessageFactory().createDataMessageClass1(peer2Address, peer1Address,
                getMessageWithUnsupportedProtocolVersion(), 0, 0, false, null, null);
        this.sccpProvider1.send(message);
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);

        assertEquals(client.pAbortCauseType, PAbortCauseType.NoCommonDialoguePortion);
    }

    /**
     * TC-ABORT with a P-AbortCause not defined in Q.773 (34, seen from a peer in the field): the TC-user still gets the
     * P-Abort (as NoReasonGiven) and the dialog is released.
     */
    @Test
    public void nonStandardPAbortCauseTest() throws Exception {

        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        clientExpectedEvents.add(TestEvent.createReceivedEvent(EventType.PAbort, null, 0, stamp));
        clientExpectedEvents.add(TestEvent.createReceivedEvent(EventType.DialogRelease, null, 1, stamp));

        CountDownLatch latch = new CountDownLatch(1);
        client.setDoneLatch(latch);

        client.startClientDialog();
        byte[] dtid = Utils.encodeTransactionId(client.dialog.getLocalDialogId());
        byte[] abort = new byte[]{103, 9, 73, 4, dtid[0], dtid[1], dtid[2], dtid[3], 74, 1, 34};
        SccpDataMessage message = this.sccpProvider2.getMessageFactory().createDataMessageClass1(peer1Address, peer2Address,
                abort, 0, 0, false, null, null);
        this.sccpProvider2.send(message);
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(new ArrayList<TestEvent>());
        assertEquals(PAbortCauseType.NoReasonGiven, client.pAbortCauseType);
        assertEquals(0, ((TCAPProviderImpl) this.tcapStack1.getProvider()).getCurrentDialogsCount());
    }

    /**
     * Case when receiving a dialog the dialog count exceeds the MaxDialogs count we setMaxDialogs for Server ==1 TC-BEGIN
     * TC-BEGIN TC-ABORT + PAbortCauseType.ResourceLimitation
     */
    @Test
    public void dialogCountExceedTest() throws Exception {

        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createSentEvent(EventType.Begin, null, 0, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 1, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createSentEvent(EventType.Begin, null, 2, stamp + WAIT_TIME);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.PAbort, null, 3, stamp + WAIT_TIME);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 4, stamp + WAIT_TIME);
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();
        te = TestEvent.createReceivedEvent(EventType.Begin, null, 0, stamp);
        serverExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogTimeout, null, 1, stamp + _DIALOG_TIMEOUT);
        serverExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.PAbort, null, 2, stamp + _DIALOG_TIMEOUT);
        serverExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 3, stamp + _DIALOG_TIMEOUT);
        serverExpectedEvents.add(te);

        this.tcapStack2.setMaxDialogs(1);
        client.startClientDialog();
        client.sendBegin();
        client.releaseDialog();
        Thread.sleep(WAIT_TIME);

        CountDownLatch latch = new CountDownLatch(1);
        server.setDoneLatch(latch);

        client.startClientDialog();
        client.sendBegin();
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);

        assertEquals(client.pAbortCauseType, PAbortCauseType.ResourceLimitation);
    }

    /**
     * Case of receiving TC-Begin that has a bad structure TC-BEGIN (bad formatted) TC-ABORT +
     * PAbortCauseType.IncorrectTxPortion
     */
    @Test
    public void badSyntaxMessageTest() throws Exception {

        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createReceivedEvent(EventType.PAbort, null, 0, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 1, stamp);
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();

        CountDownLatch latch = new CountDownLatch(1);
        client.setDoneLatch(latch);

        client.startClientDialog();
        SccpDataMessage message = this.sccpProvider1.getMessageFactory().createDataMessageClass1(peer2Address, peer1Address,
                getMessageBadSyntax(), 0, 0, false, null, null);
        this.sccpProvider1.send(message);
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);

        assertEquals(client.pAbortCauseType, PAbortCauseType.IncorrectTxPortion);
    }

    @Test
    /**
     * Case of receiving a reply for TC-Begin the message with a bad TAG
     * TC-BEGIN (bad message Tag - not Begin, Continue, ...)
     *   TC-ABORT + PAbortCauseType.UnrecognizedMessageType
     */
    public void badMessageTagTest() throws Exception {

        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createSentEvent(EventType.Begin, null, 0, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.Continue, null, 1, stamp + WAIT_TIME);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogTimeout, null, 2, stamp + _DIALOG_TIMEOUT);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.PAbort, null, 3, stamp + _DIALOG_TIMEOUT);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 4, stamp + _DIALOG_TIMEOUT);
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();
        te = TestEvent.createReceivedEvent(EventType.Begin, null, 0, stamp);
        serverExpectedEvents.add(te);
        te = TestEvent.createSentEvent(EventType.Continue, null, 1, stamp + WAIT_TIME);
        serverExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.PAbort, null, 2, stamp + WAIT_TIME * 2);
        serverExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 3, stamp + WAIT_TIME * 2);
        serverExpectedEvents.add(te);

        client.startClientDialog(0);
        client.sendBegin();
        Thread.sleep(WAIT_TIME);

        server.sendContinue();
        Thread.sleep(WAIT_TIME);

        CountDownLatch latch = new CountDownLatch(2);
        client.setDoneLatch(latch);
        server.setDoneLatch(latch);

        SccpDataMessage message = this.sccpProvider1.getMessageFactory().createDataMessageClass1(peer1Address, peer2Address,
                getMessageBadTag(), 0, 0, false, null, null);
        this.sccpProvider2.send(message);
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);

        // assertEquals(client.pAbortCauseType, PAbortCauseType.UnrecognizedMessageType);
        assertEquals(server.pAbortCauseType, PAbortCauseType.UnrecognizedMessageType);
    }

    @Test
    /**
     * Case of receiving a message TC-Continue when a local Dialog has been released
     * TC-BEGIN
     *   TC-CONTINUE
     * we are destroying a Dialog at a client side
     *   TC-CONTINUE
     * TC-ABORT + PAbortCauseType.UnrecognizedTxID
     */
    public void noDialogTest() throws Exception {

        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createSentEvent(EventType.Begin, null, 0, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.Continue, null, 1, stamp + WAIT_TIME);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 2, stamp + WAIT_TIME * 2);
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();
        te = TestEvent.createReceivedEvent(EventType.Begin, null, 0, stamp);
        serverExpectedEvents.add(te);
        te = TestEvent.createSentEvent(EventType.Continue, null, 1, stamp + WAIT_TIME);
        serverExpectedEvents.add(te);
        te = TestEvent.createSentEvent(EventType.Continue, null, 2, stamp + WAIT_TIME * 2);
        serverExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.PAbort, null, 3, stamp + WAIT_TIME * 2);
        serverExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 4, stamp + WAIT_TIME * 2);
        serverExpectedEvents.add(te);

        client.startClientDialog(0);
        client.sendBegin();
        Thread.sleep(WAIT_TIME);

        server.sendContinue();
        Thread.sleep(WAIT_TIME);

        client.releaseDialog();

        CountDownLatch latch = new CountDownLatch(1);
        server.setDoneLatch(latch);

        server.sendContinue();
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);

        assertEquals(server.pAbortCauseType, PAbortCauseType.UnrecognizedTxID);
    }

    /**
     * Case of receiving a message TC-Continue without AARE apdu at the InitialSent state of a Dialog. This will cause an error
     * TC-BEGIN TC-CONTINUE we are setting a State of a Client Dialog to TRPseudoState.InitialSent like it has just been sent a
     * TC-BEGIN message TC-CONTINUE TC-ABORT + PAbortCauseType.AbnormalDialogue
     */
    @Test
    public void abnormalDialogTest() throws Exception {

        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createSentEvent(EventType.Begin, null, 0, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.Continue, null, 1, stamp + WAIT_TIME);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.PAbort, null, 2, stamp + WAIT_TIME * 2);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 3, stamp + WAIT_TIME * 2);
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();
        te = TestEvent.createReceivedEvent(EventType.Begin, null, 0, stamp);
        serverExpectedEvents.add(te);
        te = TestEvent.createSentEvent(EventType.Continue, null, 1, stamp + WAIT_TIME);
        serverExpectedEvents.add(te);
        te = TestEvent.createSentEvent(EventType.Continue, null, 2, stamp + WAIT_TIME * 2);
        serverExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.PAbort, null, 3, stamp + WAIT_TIME * 2);
        serverExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 4, stamp + WAIT_TIME * 2);
        serverExpectedEvents.add(te);

        CountDownLatch latch = new CountDownLatch(2);
        client.setDoneLatch(latch);
        server.setDoneLatch(latch);

        client.startClientDialog(0);
        client.sendBegin();
        Thread.sleep(WAIT_TIME);

        server.sendContinue();
        Thread.sleep(WAIT_TIME);

        client.getCurDialog().setState(TRPseudoState.InitialSent);
        server.sendContinue();
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);

        // first backward TC-CONTINUE without AARE after an AARQ: abnormal dialogue, not congestion
        assertEquals(client.pAbortCauseType, PAbortCauseType.AbnormalDialogue);
        assertEquals(server.pAbortCauseType, PAbortCauseType.AbnormalDialogue);
    }

    /**
     * TC-U-Abort as a response to TC-Begin
     * <p>
     * TC-BEGIN TC-ABORT + UserAbort by TCAP user
     */
    @Test
    public void userAbortTest() throws Exception {

        //
        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createSentEvent(EventType.Begin, null, 0, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.UAbort, null, 1, stamp + WAIT_TIME);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 2, stamp + WAIT_TIME);
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();
        te = TestEvent.createReceivedEvent(EventType.Begin, null, 0, stamp);
        serverExpectedEvents.add(te);
        te = TestEvent.createSentEvent(EventType.UAbort, null, 1, stamp + WAIT_TIME);
        serverExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 2, stamp + WAIT_TIME);
        serverExpectedEvents.add(te);

        CountDownLatch latch = new CountDownLatch(2);
        client.setDoneLatch(latch);
        server.setDoneLatch(latch);

        client.startClientDialog();
        client.sendBegin();
        Thread.sleep(WAIT_TIME);

        UserInformation userInformation = TcapFactory.createUserInformation();
        userInformation.setOid(true);
        userInformation.setOidValue(new long[]{1, 2, 3});
        userInformation.setAsn(true);
        userInformation.setEncodeType(new byte[]{11, 22, 33});
        server.sendAbort(null, userInformation, null);
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);
    }

    @Test
    public void userAbortInInitialSentReleasesDialog() throws Exception {
        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createSentEvent(EventType.Begin, null, 0, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createSentEvent(EventType.UAbort, null, 1, stamp + WAIT_TIME);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 2, stamp + WAIT_TIME);
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();
        te = TestEvent.createReceivedEvent(EventType.Begin, null, 0, stamp);
        serverExpectedEvents.add(te);

        CountDownLatch latch = new CountDownLatch(1);
        client.setDoneLatch(latch);

        client.startClientDialog();
        client.sendBegin();
        Thread.sleep(WAIT_TIME);

        client.sendAbort(null, null, null);
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        assertEquals(TRPseudoState.Expunged, client.getCurDialog().getState());
        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);
    }

    /**
     * TC-BEGIN, then a TC-END carrying an AARQ instead of an AARE: the local user gets a
     * TC-P-ABORT (abnormal dialogue) before the dialog is released.
     */
    @Test
    public void endWithNonResponseApduReportsPAbort() throws Exception {
        assertClientPAbortOn(dtid -> {
            TCEndMessage end = TcapFactory.createTCEndMessage();
            end.setDestinationTransactionId(dtid);
            DialogPortion dp = TcapFactory.createDialogPortion();
            dp.setUnidirectional(false);
            DialogRequestAPDU aarq = TcapFactory.createDialogAPDURequest();
            aarq.setApplicationContextName(TcapFactory.createApplicationContextName(new long[] { 0, 4, 0, 0, 1, 0, 25, 3 }));
            dp.setDialogAPDU(aarq);
            end.setDialogPortion(dp);
            return end;
        });
    }

    /**
     * TC-BEGIN, then the peer sends the message built for the client's DTID: the client gets
     * TC-P-ABORT (abnormal dialogue) and the dialog is released.
     */
    private void assertClientPAbortOn(java.util.function.Function<byte[], Encodable> message) throws Exception {
        assertClientPAbortOn(message, PAbortCauseType.AbnormalDialogue);
    }

    private void assertClientPAbortOn(java.util.function.Function<byte[], Encodable> message, PAbortCauseType cause) throws Exception {
        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        clientExpectedEvents.add(TestEvent.createSentEvent(EventType.Begin, null, 0, stamp));
        clientExpectedEvents.add(TestEvent.createReceivedEvent(EventType.PAbort, null, 1, stamp + WAIT_TIME));
        clientExpectedEvents.add(TestEvent.createReceivedEvent(EventType.DialogRelease, null, 2, stamp + WAIT_TIME));

        CountDownLatch latch = new CountDownLatch(1);
        client.setDoneLatch(latch);

        client.startClientDialog();
        client.sendBegin();
        Thread.sleep(WAIT_TIME);

        Encodable msg = message.apply(Utils.encodeTransactionId(client.getCurDialog().getLocalDialogId()));
        AsnOutputStream aos = new AsnOutputStream();
        msg.encode(aos);
        this.sccpProvider2.send(this.sccpProvider2.getMessageFactory().createDataMessageClass1(peer1Address, peer2Address,
                aos.toByteArray(), 0, 0, false, null, null));
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        assertEquals(cause, client.pAbortCauseType);
        assertEquals(TRPseudoState.Expunged, client.getCurDialog().getState());
    }

    private TCUserAbortIndication receivedUAbort(EventTestHarness h) {
        for (TestEvent e : h.observedEvents) {
            if (!e.isSent() && e.getEventType() == EventType.UAbort)
                return (TCUserAbortIndication) e.getEvent();
        }
        fail("no TC-U-ABORT indication");
        return null;
    }

    private TCUserAbortIndication abortAfterBegin(boolean continueFirst, DialogServiceUserType type) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        client.setDoneLatch(latch);
        client.startClientDialog();
        client.sendBegin();
        Thread.sleep(WAIT_TIME);
        if (continueFirst) {
            server.sendContinue();
            Thread.sleep(WAIT_TIME);
        }
        server.sendAbort(null, null, type);
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);
        return receivedUAbort(client);
    }

    /**
     * Q.774 3.2.2.1: a TC-U-ABORT on a dialogue begun with an AARQ carries an ABRT even without
     * a reason or user information.
     */
    @Test
    public void userAbortAfterAarqCarriesAbrt() throws Exception {
        TCUserAbortIndication ind = abortAfterBegin(false, null);
        assertTrue(ind.IsAbrtApdu());
        assertEquals(AbortSourceType.User, ind.getAbortSource().getAbortSourceType());
    }

    /**
     * Q.774 Table 3 note 3: no rejected AARE once the dialogue is established; the reason is dropped
     * and an ABRT is sent.
     */
    @Test
    public void userAbortReasonInActiveStateCarriesAbrt() throws Exception {
        TCUserAbortIndication ind = abortAfterBegin(true, DialogServiceUserType.NoReasonGive);
        assertTrue(ind.IsAbrtApdu());
        assertFalse(ind.IsAareApdu());
    }

    /**
     * Q.774 3.2.1: dialogue-refused may carry diagnostic dialogue-service-user (null); it is still a rejected AARE.
     */
    @Test
    public void refusalWithNullDiagnosticIsRejectedAare() throws Exception {
        TCUserAbortIndication ind = abortAfterBegin(false, DialogServiceUserType.Null);
        assertTrue(ind.IsAareApdu());
        assertEquals(DialogServiceUserType.Null, ind.getResultSourceDiagnostic().getDialogServiceUserType());
    }

    /**
     * A TC-ABORT with a readable DTID but a malformed dialogue portion (rejected AARE with an empty
     * ACN OID, seen in the field) releases the dialog with TC-P-ABORT instead of waiting for the timeout.
     */
    @Test
    public void malformedAbortReleasesDialog() throws Exception {
        assertClientPAbortOn(dtid -> {
            TCAbortMessage abort = TcapFactory.createTCAbortMessage();
            abort.setDestinationTransactionId(dtid);
            abort.setDialogPortion(rejectedAareWithEmptyAcn());
            return abort;
        });
        // the AbnormalDialogue cause is ours, not a provider abort from the peer
        assertEquals(0, tcapStack1.getCounters().getPAbortsReceived(PAbortCauseType.AbnormalDialogue));
    }

    /**
     * Our OTIDs are always 4 octets: a malformed TC-ABORT whose DTID is shorter (leading zeros dropped) is not for
     * this dialog and leaves it alone.
     */
    @Test
    public void malformedAbortWithShortDtidIsIgnored() throws Exception {
        client.startClientDialog();
        client.sendBegin();
        Thread.sleep(WAIT_TIME);

        byte[] dtid = Utils.encodeTransactionId(client.getCurDialog().getLocalDialogId());
        int from = 0;
        while (from < dtid.length - 1 && dtid[from] == 0)
            from++;
        assertTrue("test needs an id with a leading zero octet", from > 0);

        TCAbortMessage abort = TcapFactory.createTCAbortMessage();
        abort.setDestinationTransactionId(Arrays.copyOfRange(dtid, from, dtid.length));
        abort.setDialogPortion(rejectedAareWithEmptyAcn());
        AsnOutputStream aos = new AsnOutputStream();
        abort.encode(aos);
        this.sccpProvider2.send(this.sccpProvider2.getMessageFactory().createDataMessageClass1(peer1Address, peer2Address,
                aos.toByteArray(), 0, 0, false, null, null));
        Thread.sleep(WAIT_TIME);

        assertEquals(TRPseudoState.InitialSent, client.getCurDialog().getState());
    }

    /**
     * Q.774 3.3.4 / Table 7 (END, DTID assigned): a TC-END that cannot be decoded is discarded and the
     * transaction returns to idle with TC-P-ABORT to the user; nothing is sent to the peer.
     */
    @Test
    public void malformedEndReleasesDialog() throws Exception {
        assertClientPAbortOn(dtid -> {
            TCEndMessage end = TcapFactory.createTCEndMessage();
            end.setDestinationTransactionId(dtid);
            end.setDialogPortion(rejectedAareWithEmptyAcn());
            return end;
        }, PAbortCauseType.BadlyFormattedTxPortion);
    }

    /**
     * Q.774 3.3.4 / Table 7 (CONTINUE, OTID derivable, DTID assigned): besides the Abort sent to the
     * peer, the local transaction returns to idle with TC-P-ABORT to the user.
     */
    @Test
    public void malformedContinueReleasesDialog() throws Exception {
        assertClientPAbortOn(dtid -> {
            TCContinueMessage tcm = TcapFactory.createTCContinueMessage();
            tcm.setOriginatingTransactionId(new byte[] { 0x11, 0x22, 0x33, 0x44 });
            tcm.setDestinationTransactionId(dtid);
            tcm.setDialogPortion(rejectedAareWithEmptyAcn());
            return tcm;
        }, PAbortCauseType.BadlyFormattedTxPortion);
    }

    private DialogPortion rejectedAareWithEmptyAcn() {
        DialogPortion dp = TcapFactory.createDialogPortion();
        dp.setUnidirectional(false);
        DialogResponseAPDU aare = TcapFactory.createDialogAPDUResponse();
        aare.setApplicationContextName(TcapFactory.createApplicationContextName(new long[0]));
        Result res = TcapFactory.createResult();
        res.setResultType(ResultType.RejectedPermanent);
        aare.setResult(res);
        ResultSourceDiagnostic rsd = TcapFactory.createResultSourceDiagnostic();
        rsd.setDialogServiceUserType(DialogServiceUserType.NoReasonGive);
        aare.setResultSourceDiagnostic(rsd);
        dp.setDialogAPDU(aare);
        return dp;
    }

    /**
     * A refusal before the dialogue is established is a rejected AARE; without an ACN in the
     * request it names the proposed one.
     */
    @Test
    public void refusalInInitialReceivedIsRejectedAare() throws Exception {
        TCUserAbortIndication ind = abortAfterBegin(false, DialogServiceUserType.AcnNotSupported);
        assertTrue(ind.IsAareApdu());
        assertEquals(DialogServiceUserType.AcnNotSupported, ind.getResultSourceDiagnostic().getDialogServiceUserType());
        assertArrayEquals(EventTestHarness._ACN_, ind.getApplicationContextName().getOid());
    }

    /**
     * Sending a message with unreachable CalledPartyAddress TC-BEGIN
     */
    @Test
    public void badAddressMessage1Test() throws Exception {

        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createSentEvent(EventType.Begin, null, 0, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogTimeout, null, 1, stamp + _DIALOG_TIMEOUT);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.PAbort, null, 2, stamp + _DIALOG_TIMEOUT);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 3, stamp + _DIALOG_TIMEOUT);
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();

        CountDownLatch latch = new CountDownLatch(1);
        client.setDoneLatch(latch);

        client.startClientDialog();
        client.sendBeginUnreachableAddress(false);
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);
    }

    /**
     * Sending a message with unreachable CalledPartyAddress + returnMessageOnError -> TC-Notice TC-BEGIN + returnMessageOnError
     * TC-NOTICE
     */
    @Test
    public void badAddressMessage2Test() throws Exception {

        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createSentEvent(EventType.Begin, null, 0, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.Notice, null, 1, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 2, stamp);
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();

        CountDownLatch latch = new CountDownLatch(1);
        client.setDoneLatch(latch);

        client.startClientDialog();
        client.sendBeginUnreachableAddress(true);
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);
    }

    /**
     * Invoke timeouts before dialog timeout TC-BEGIN InvokeTimeout DialogTimeout
     */
    @Test
    public void invokeTimeoutTest1() throws Exception {

        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createSentEvent(EventType.Begin, null, 0, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.InvokeTimeout, null, 1, stamp + INVOKE_WAIT_TIME);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogTimeout, null, 2, stamp + _DIALOG_TIMEOUT);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.PAbort, null, 3, stamp + _DIALOG_TIMEOUT);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 4, stamp + _DIALOG_TIMEOUT);
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();

        CountDownLatch latch = new CountDownLatch(1);
        client.setDoneLatch(latch);

        client.startClientDialog();

        DialogImpl tcapDialog = client.getCurDialog();
        Invoke invoke = client.createNewInvoke();
        invoke.setTimeout(INVOKE_WAIT_TIME);
        tcapDialog.sendComponent(invoke);

        client.sendBeginUnreachableAddress(false);
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);
    }

    /**
     * Invoke timeouts after dialog timeout TC-BEGIN DialogTimeout
     */
    @Test
    public void invokeTimeoutTest2() throws Exception {

        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createSentEvent(EventType.Begin, null, 0, stamp);
        clientExpectedEvents.add(te);

        te = TestEvent.createReceivedEvent(EventType.DialogTimeout, null, 1, stamp + (_DIALOG_TIMEOUT));
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.PAbort, null, 2, stamp + (_DIALOG_TIMEOUT));
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 3, stamp + (_DIALOG_TIMEOUT));
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();

        CountDownLatch latch = new CountDownLatch(1);
        client.setDoneLatch(latch);

        client.startClientDialog();

        DialogImpl tcapDialog = client.getCurDialog();
        Invoke invoke = client.createNewInvoke();
        invoke.setTimeout(_DIALOG_TIMEOUT * 2);
        tcapDialog.sendComponent(invoke);

        client.sendBeginUnreachableAddress(false);
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);
    }

    public static byte[] getMessageWithUnsupportedProtocolVersion() {
        return new byte[]{98, 117, 72, 1, 1, 107, 69, 40, 67, 6, 7, 0, 17, (byte) 134, 5, 1, 1, 1, (byte) 160, 56, 96, 54,
                (byte) 128, 2, 6, 64, (byte) 161, 9, 6, 7, 4, 0, 0, 1, 0, 19, 2, (byte) 190, 37, 40, 35, 6, 7, 4, 0, 0, 1, 1,
                1, 1, (byte) 160, 24, (byte) 160, (byte) 128, (byte) 128, 9, (byte) 150, 2, 36, (byte) 128, 3, 0, (byte) 128,
                0, (byte) 242, (byte) 129, 7, (byte) 145, 19, 38, (byte) 152, (byte) 134, 3, (byte) 240, 0, 0, 108, 41,
                (byte) 161, 39, 2, 1, (byte) 128, 2, 2, 2, 79, 36, 30, 4, 1, 15, 4, 16, (byte) 170, (byte) 152, (byte) 172,
                (byte) 166, 90, (byte) 205, 98, 54, 25, 14, 55, (byte) 203, (byte) 229, 114, (byte) 185, 17, (byte) 128, 7,
                (byte) 145, 19, 38, (byte) 136, (byte) 131, 0, (byte) 242};
    }

    public static byte[] getMessageBadSyntax() {
        return new byte[]{98, 6, 72, 1, 1, 1, 2, 3};
    }

    public static byte[] getMessageBadTag() {
        return new byte[]{106, 6, 72, 1, 1, 73, 1, 1};
    }

    @Test
    public void UnrecognizedMessageTypeTest() throws Exception {

        // case of receiving TC-Begin + AARQ apdu + unsupported protocol version (supported only V2)
        long stamp = System.currentTimeMillis();
        List<TestEvent> clientExpectedEvents = new ArrayList<>();
        TestEvent te = TestEvent.createReceivedEvent(EventType.PAbort, null, 0, stamp);
        clientExpectedEvents.add(te);
        te = TestEvent.createReceivedEvent(EventType.DialogRelease, null, 1, stamp);
        clientExpectedEvents.add(te);

        List<TestEvent> serverExpectedEvents = new ArrayList<>();

        CountDownLatch latch = new CountDownLatch(1);
        client.setDoneLatch(latch);

        client.startClientDialog();
        SccpDataMessage message = this.sccpProvider1.getMessageFactory().createDataMessageClass1(peer2Address, peer1Address,
                getUnrecognizedMessageTypeMessage(), 0, 0, false, null, null);
        this.sccpProvider1.send(message);
        latch.await(_LATCH_TIMEOUT, TimeUnit.MILLISECONDS);

        client.compareEvents(clientExpectedEvents);
        server.compareEvents(serverExpectedEvents);

        assertEquals(client.pAbortCauseType, PAbortCauseType.UnrecognizedMessageType);
    }

    public static byte[] getUnrecognizedMessageTypeMessage() {
        return new byte[]{105, 6, 72, 4, 0, 0, 0, 1};
    }

    /**
     * Calling send(TCBeginRequest) twice on the same dialog must throw
     * TCAPSendException for the second call. The state check must be done
     * under dialogLock to be safe against concurrent setState calls.
     */
    @Test
    public void sendBeginTwiceTest() throws Exception {
        client.startClientDialog();
        client.sendBegin();
        Thread.sleep(WAIT_TIME);

        try {
            client.sendBegin();
            fail("Expected TCAPSendException for second Begin");
        } catch (TCAPSendException e) {
            assertTrue("Unexpected message: " + e.getMessage(),
                    e.getMessage().contains("Can not send Begin in this state"));
        }
    }
}
