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

import static org.junit.Assert.*;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mobicents.protocols.asn.AsnInputStream;
import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.sccp.RemoteSccpStatus;
import org.mobicents.protocols.ss7.sccp.SccpListener;
import org.mobicents.protocols.ss7.sccp.SignallingPointStatus;
import org.mobicents.protocols.ss7.sccp.impl.SccpHarness;
import org.mobicents.protocols.ss7.sccp.message.SccpDataMessage;
import org.mobicents.protocols.ss7.sccp.message.SccpNoticeMessage;
import org.mobicents.protocols.ss7.sccp.parameter.ReturnCauseValue;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;
import org.mobicents.protocols.ss7.tcap.api.TCListener;
import org.mobicents.protocols.ss7.tcap.api.tc.component.InvokeClass;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.Dialog;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCBeginIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCContinueIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCEndIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCNoticeIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCPAbortIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCUniIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCUserAbortIndication;
import org.mobicents.protocols.ss7.tcap.asn.AbortSourceType;
import org.mobicents.protocols.ss7.tcap.asn.DialogResponseAPDU;
import org.mobicents.protocols.ss7.tcap.asn.TcapFactory;
import org.mobicents.protocols.ss7.tcap.asn.Utils;
import org.mobicents.protocols.ss7.tcap.asn.comp.Component;
import org.mobicents.protocols.ss7.tcap.asn.comp.Invoke;
import org.mobicents.protocols.ss7.tcap.asn.comp.OperationCode;
import org.mobicents.protocols.ss7.tcap.asn.comp.PAbortCauseType;
import org.mobicents.protocols.ss7.tcap.asn.comp.Reject;
import org.mobicents.protocols.ss7.tcap.asn.comp.ReturnError;
import org.mobicents.protocols.ss7.tcap.asn.comp.ReturnResult;
import org.mobicents.protocols.ss7.tcap.asn.comp.ReturnResultLast;
import org.mobicents.protocols.ss7.tcap.asn.comp.ReturnResultProblemType;
import org.mobicents.protocols.ss7.tcap.asn.comp.TCContinueMessage;
import org.mobicents.protocols.ss7.tcap.asn.comp.TCEndMessage;

/**
 * A Reject from the peer for our Invoke ends that invocation, for an invoke problem and for a general problem (ITU-T
 * Q.787 2.1.3.1.1-2): a later Return Result-Last for it is rejected locally (unrecognized Invoke ID). The TCAP stack on
 * stack2 SSN 8 is under test; the peer is a raw SCCP listener on stack1 SSN 8 that sends hand-built TCAP messages.
 */
public class RemoteRejectTest extends SccpHarness {

    private static final byte[] PEER_TID = { 0x00, 0x00, 0x00, 0x33 };
    /** shortMsgMT-RelayContext v3 */
    private static final long[] MT_ACN = { 0, 4, 0, 0, 1, 0, 25, 3 };
    /** Dialogue portion: AARE without protocol-version, accepted, for {@link #MT_ACN}. */
    private static final String AARE_ACCEPTED = "6b262824060700118605010101a0196117a109060704000001001903a203020100a305a103020100";

    private SccpAddress localAddress;
    private SccpAddress peerAddress;
    private TCAPStackImpl stack;
    private final BlockingQueue<SccpDataMessage> peer = new LinkedBlockingQueue<>();
    private final List<Component> received = new CopyOnWriteArrayList<>();
    private final BlockingQueue<Dialog> begun = new LinkedBlockingQueue<>();
    private final BlockingQueue<TCUserAbortIndication> userAborts = new LinkedBlockingQueue<>();
    private final BlockingQueue<TCPAbortIndication> providerAborts = new LinkedBlockingQueue<>();
    private final BlockingQueue<Dialog> released = new LinkedBlockingQueue<>();
    private final BlockingQueue<TCContinueIndication> continues = new LinkedBlockingQueue<>();
    private final BlockingQueue<TCEndIndication> ends = new LinkedBlockingQueue<>();
    private final BlockingQueue<TCNoticeIndication> notices = new LinkedBlockingQueue<>();

    @Before
    public void setUp() throws Exception {
        this.sccpStack1Name = "RemoteRejectTestSccpStack1";
        this.sccpStack2Name = "RemoteRejectTestSccpStack2";
        super.setUp();
        localAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 2, null, 8);
        peerAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 1, null, 8);
        stack = new TCAPStackImpl(sccpProvider2, 8);
        stack.setInvokeTimeout(0);
        stack.start();
        stack.getProvider().addTCListener(new Recorder());
        sccpProvider1.registerSccpListener(8, new PeerListener());
    }

    @After
    public void tearDown() {
        sccpProvider1.deregisterSccpListener(8);
        stack.stop();
        super.tearDown();
    }

    @Test
    public void generalProblemRejectEndsTheInvocation() throws Exception {
        assertRejectEndsTheInvocation(0x80); // general problem: mistyped component
    }

    @Test
    public void invokeProblemRejectEndsTheInvocation() throws Exception {
        assertRejectEndsTheInvocation(0x81); // invoke problem: unrecognized operation
    }

    /** Our OTID is always 4 octets; a peer that drops its leading zeros in the DTID still reaches the dialog. */
    @Test
    public void shortDtidReachesTheDialog() throws Exception {
        Dialog d = stack.getProvider().getNewDialog(localAddress, peerAddress);
        d.send(stack.getProvider().getDialogPrimitiveFactory().createBegin(d));
        SccpDataMessage begin = peer.poll(5, TimeUnit.SECONDS);
        assertNotNull("no Begin to the peer", begin);
        assertEquals("OTID length on the wire", 4, begin.getData()[3]);

        byte[] otid = Utils.encodeTransactionId(d.getLocalDialogId());
        assertEquals("test needs an id with a leading zero octet", 0, otid[0]);
        sendContinue(java.util.Arrays.copyOfRange(otid, 1, 4),
                new byte[] { (byte) 0xA1, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x2D }); // Invoke (1, op 45)
        waitFor(Invoke.class);
    }

    /**
     * Q.773 DTID SIZE(1..4); Q.774 3.3.4: with the OTID derivable, a CONTINUE whose DTID is out of range is answered
     * with an Abort (badly formatted transaction portion) to its originator.
     */
    @Test
    public void continueWithDtidOutOfRangeIsAborted() throws Exception {
        for (byte[] dtid : new byte[][] { new byte[5], new byte[0] }) {
            sendContinue(dtid, new byte[] { (byte) 0xA1, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x2D });
            SccpDataMessage abort = peer.poll(5, TimeUnit.SECONDS);
            assertNotNull("no Abort for a DTID of " + dtid.length + " octets", abort);
            byte[] d = abort.getData();
            assertArrayEquals(new byte[] { 0x67, 0x09, 0x49, 0x04, PEER_TID[0], PEER_TID[1], PEER_TID[2], PEER_TID[3], 0x4A, 0x01, 0x02 }, d);
        }
    }

    /**
     * Field capture: a peer BEGIN with a 1-octet OTID (SRI-SM, ACN shortMsgGateway v2; numbers replaced). Q.773 allows
     * SIZE(1..4): our basic END echoes the DTID byte for byte; with the user's ACN it carries an AARE (Q.774 3.2.1.2).
     */
    @Test
    public void oneOctetOtidFromPeerIsEchoedInEnd() throws Exception {
        byte[] begin = { 0x62, 0x55, 0x48, 0x01, 0x06,
                0x6B, 0x2F, 0x28, 0x2D, 0x06, 0x07, 0x00, 0x11, (byte) 0x86, 0x05, 0x01, 0x01, 0x01, (byte) 0xA0, 0x22, 0x60,
                0x20, (byte) 0x80, 0x02, 0x07, (byte) 0x80, (byte) 0xA1, 0x09, 0x06, 0x07, 0x04, 0x00, 0x00, 0x01, 0x00, 0x14,
                0x02, (byte) 0xBE, 0x0F, 0x28, 0x0D, 0x06, 0x07, 0x04, 0x00, 0x00, 0x01, 0x01, 0x01, 0x01, (byte) 0xA0, 0x02,
                (byte) 0xA0, 0x00,
                0x6C, 0x1F, (byte) 0xA1, 0x1D, 0x02, 0x01, 0x01, 0x02, 0x01, 0x2D, 0x30, 0x15, (byte) 0x80, 0x07, (byte) 0x91,
                0x11, 0x11, 0x11, 0x11, 0x11, 0x11, (byte) 0x81, 0x01, (byte) 0xFF, (byte) 0x82, 0x07, (byte) 0x91, 0x22, 0x22,
                0x22, 0x22, 0x22, 0x22 };
        sendRaw(begin);
        Dialog d = begun.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-BEGIN indication", d);

        org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCEndRequest er = stack.getProvider()
                .getDialogPrimitiveFactory().createEnd(d);
        er.setTermination(org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TerminationType.Basic);
        er.setApplicationContextName(d.getApplicationContextName());
        d.send(er);
        SccpDataMessage end = peer.poll(5, TimeUnit.SECONDS);
        assertNotNull("no End to the peer", end);
        byte[] m = end.getData();
        assertEquals(0x64, m[0] & 0xFF);
        assertArrayEquals("DTID echoed as received", new byte[] { 0x49, 0x01, 0x06 }, java.util.Arrays.copyOfRange(m, 2, 5));
        assertEquals("dialogue portion (AARE)", 0x6B, m[5] & 0xFF);
    }

    /**
     * Field capture: the peer refuses our dialogue with a TC-ABORT carrying an AARE (reject-permanent,
     * dialogue-service-user acn-not-supported) for the ACN we proposed. The user gets TC-U-ABORT with that AARE and the
     * dialog is released.
     */
    @Test
    public void peerRefusalWithAcnNotSupportedReachesTheUser() throws Exception {
        long[] acn = { 1, 2, 826, 0, 1249, 58, 1, 1, 3, 1 };
        Dialog d = stack.getProvider().getNewDialog(localAddress, peerAddress);
        org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCBeginRequest br = stack.getProvider()
                .getDialogPrimitiveFactory().createBegin(d);
        br.setApplicationContextName(stack.getProvider().getDialogPrimitiveFactory().createApplicationContextName(acn));
        d.send(br);
        assertNotNull("no Begin to the peer", peer.poll(5, TimeUnit.SECONDS));

        byte[] dialogue = { 0x6B, 0x2A, 0x28, 0x28, 0x06, 0x07, 0x00, 0x11, (byte) 0x86, 0x05, 0x01, 0x01, 0x01, (byte) 0xA0,
                0x1D, 0x61, 0x1B, (byte) 0xA1, 0x0D, 0x06, 0x0B, 0x2A, (byte) 0x86, 0x3A, 0x00, (byte) 0x89, 0x61, 0x3A, 0x01,
                0x01, 0x03, 0x01, (byte) 0xA2, 0x03, 0x02, 0x01, 0x01, (byte) 0xA3, 0x05, (byte) 0xA1, 0x03, 0x02, 0x01, 0x02 };
        sendAbort(Utils.encodeTransactionId(d.getLocalDialogId()), dialogue);

        TCUserAbortIndication ind = userAborts.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-U-ABORT", ind);
        assertTrue(ind.IsAareApdu());
        assertEquals(org.mobicents.protocols.ss7.tcap.asn.DialogServiceUserType.AcnNotSupported,
                ind.getResultSourceDiagnostic().getDialogServiceUserType());
        assertArrayEquals(acn, ind.getApplicationContextName().getOid());
        assertEquals(d, released.poll(5, TimeUnit.SECONDS));
    }

    /** Field capture: a bare TC-ABORT (DTID only, no cause, no dialogue portion) is a TC-U-ABORT and releases the dialog. */
    @Test
    public void bareAbortFromPeerIsUserAbort() throws Exception {
        Dialog d = stack.getProvider().getNewDialog(localAddress, peerAddress);
        d.send(stack.getProvider().getDialogPrimitiveFactory().createBegin(d));
        assertNotNull("no Begin to the peer", peer.poll(5, TimeUnit.SECONDS));

        sendAbort(Utils.encodeTransactionId(d.getLocalDialogId()), new byte[0]);

        TCUserAbortIndication ind = userAborts.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-U-ABORT", ind);
        assertEquals(d, released.poll(5, TimeUnit.SECONDS));
    }

    /**
     * Field capture: BEGIN whose AARQ has no protocol-version (DEFAULT version1, Q.773) but has user-information, with a
     * negative invoke id (USSD, ACN networkUnstructuredSs v2; numbers replaced). The answer carries an accepting AARE.
     */
    @Test
    public void beginWithoutProtocolVersionIsAccepted() throws Exception {
        sendRaw(hex("62644804023174236b3d283b060700118605010101a030602ea109060704000001001302be21281f060704000001010101"
                + "a014a0128007911111111111118107912222222222226c1da11b0201b702013b301304010f0405aa986c36028007911111"
                + "11111111"));
        Dialog d = begun.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-BEGIN indication", d);
        assertArrayEquals(new long[] { 0, 4, 0, 0, 1, 0, 19, 2 }, d.getApplicationContextName().getOid());
        assertArrayEquals(new long[] { 0, 4, 0, 0, 1, 1, 1, 1 }, d.getUserInformation().getOidValue());
        assertEquals(1, received.size());
        Invoke invoke = (Invoke) received.get(0);
        assertEquals(-73, invoke.getInvokeId().intValue());
        assertEquals(59L, invoke.getOperationCode().getLocalOperationCode().longValue());

        org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCEndRequest er = stack.getProvider()
                .getDialogPrimitiveFactory().createEnd(d);
        er.setTermination(org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TerminationType.Basic);
        er.setApplicationContextName(d.getApplicationContextName());
        d.send(er);
        TCEndMessage end = TcapFactory.createTCEndMessage(body(pollPeer(), 0x64));
        assertArrayEquals(hex("02317423"), end.getDestinationTransactionId());
        DialogResponseAPDU aare = (DialogResponseAPDU) end.getDialogPortion().getDialogAPDU();
        assertArrayEquals(new long[] { 0, 4, 0, 0, 1, 0, 19, 2 }, aare.getApplicationContextName().getOid());
        assertEquals(org.mobicents.protocols.ss7.tcap.asn.ResultType.Accepted, aare.getResult().getResultType());
    }

    /**
     * Field capture: a long MT-ForwardSM. BEGIN without components, first CONTINUE with only an AARE, then Invoke /
     * ReturnResultLast pairs, the last one in the END. The dialogue portion appears only in the first message each way.
     */
    @Test
    public void emptyBeginThenSegmentsInContinues() throws Exception {
        Dialog d = begin(MT_ACN);
        assertNull("BEGIN has a component portion", TcapFactory.createTCBeginMessage(body(pollPeer(), 0x62)).getComponent());

        sendRaw(message(0x65, "480400000033", d, AARE_ACCEPTED));
        TCContinueIndication first = continues.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-CONTINUE for the AARE", first);
        assertArrayEquals(MT_ACN, first.getApplicationContextName().getOid());
        assertNull(first.getComponents());

        for (int segment = 1; segment <= 3; segment++) {
            Invoke inv = invoke(d);
            d.sendComponent(inv);
            d.send(stack.getProvider().getDialogPrimitiveFactory().createContinue(d));
            TCContinueMessage sent = TcapFactory.createTCContinueMessage(body(pollPeer(), 0x65));
            assertArrayEquals(PEER_TID, sent.getDestinationTransactionId());
            assertNull("dialogue portion after the first response", sent.getDialogPortion());
            assertEquals(1, sent.getComponent().size());

            String result = String.format("6c05a2030201%02x", inv.getInvokeId() & 0xFF);
            List<Component> answer;
            if (segment < 3) {
                sendRaw(message(0x65, "480400000033", d, result));
                TCContinueIndication ind = continues.poll(5, TimeUnit.SECONDS);
                assertNotNull("no TC-CONTINUE for segment " + segment, ind);
                answer = ind.getComponents();
            } else {
                sendRaw(message(0x64, "", d, result));
                answer = pollEnd().getComponents();
            }
            assertEquals(1, answer.size());
            assertTrue("segment " + segment + ": " + answer, answer.get(0) instanceof ReturnResultLast);
            assertEquals(inv.getInvokeId(), answer.get(0).getInvokeId());
        }
        assertEquals(d, released.poll(5, TimeUnit.SECONDS));
    }

    /**
     * Field capture: a result in two parts, ReturnResult (not last) in the first CONTINUE and ReturnResultLast in an END that
     * follows at once, without a message of ours in between. The invocation stays open until the last part.
     */
    @Test
    public void resultInContinueThenLastInEnd() throws Exception {
        Dialog d = stack.getProvider().getNewDialog(localAddress, peerAddress);
        Invoke sent = invoke(d);
        begin(d, MT_ACN, sent);
        pollPeer();

        String part = String.format("0b0201%02x300602012c0401", sent.getInvokeId() & 0xFF);
        sendRaw(message(0x65, "480400000033", d, AARE_ACCEPTED + "6c0da7" + part + "01"));
        sendRaw(message(0x64, "", d, "6c0da2" + part + "02"));

        TCContinueIndication first = continues.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-CONTINUE", first);
        assertEquals(1, first.getComponents().size());
        ReturnResult result = (ReturnResult) first.getComponents().get(0);
        assertEquals(sent.getInvokeId(), result.getInvokeId());
        assertArrayEquals(new byte[] { 1 }, result.getParameter().getData());

        TCEndIndication end = pollEnd();
        assertEquals(1, end.getComponents().size());
        ReturnResultLast last = (ReturnResultLast) end.getComponents().get(0);
        assertEquals(sent.getInvokeId(), last.getInvokeId());
        assertArrayEquals(new byte[] { 2 }, last.getParameter().getData());

        assertEquals(d, released.poll(5, TimeUnit.SECONDS));
        assertTrue("sent to the peer", peer.isEmpty());
    }

    /** Field capture: END with a ReturnError (absentSubscriberSM) for our Invoke and the peer's own Invoke (informServiceCentre). */
    @Test
    public void endWithReturnErrorAndInvokeDeliversBoth() throws Exception {
        long[] acn = { 0, 4, 0, 0, 1, 0, 20, 2 };
        Dialog d = stack.getProvider().getNewDialog(localAddress, peerAddress);
        Invoke sent = invoke(d);
        begin(d, acn, sent);
        pollPeer();

        sendRaw(message(0x64, "", d, "6b262824060700118605010101a0196117a109060704000001001402a203020100a305a103020100"
                + String.format("6c16a3060201%02x02011b", sent.getInvokeId() & 0xFF) + "a10c02010502013f300403020240"));
        TCEndIndication end = pollEnd();
        assertArrayEquals(acn, end.getApplicationContextName().getOid());
        assertEquals(2, end.getComponents().size());
        ReturnError error = (ReturnError) end.getComponents().get(0);
        assertEquals(sent.getInvokeId(), error.getInvokeId());
        assertEquals(27L, error.getErrorCode().getLocalErrorCode().longValue());
        Invoke inform = (Invoke) end.getComponents().get(1);
        assertEquals(5, inform.getInvokeId().intValue());
        assertEquals(63L, inform.getOperationCode().getLocalOperationCode().longValue());
        assertEquals(d, released.poll(5, TimeUnit.SECONDS));
    }

    /** Field capture: END whose AARE has only the ACN. Q.773 makes result and diagnostic mandatory; the END is still used. */
    @Test
    public void endWithAareWithoutResultIsAccepted() throws Exception {
        Dialog d = stack.getProvider().getNewDialog(localAddress, peerAddress);
        Invoke sent = invoke(d);
        begin(d, MT_ACN, sent);
        pollPeer();

        sendRaw(message(0x64, "", d, "6b1a2818060700118605010101a00d610ba109060704000001001903"
                + String.format("6c05a2030201%02x", sent.getInvokeId() & 0xFF)));
        TCEndIndication end = pollEnd();
        assertArrayEquals(MT_ACN, end.getApplicationContextName().getOid());
        assertEquals(1, end.getComponents().size());
        assertTrue(end.getComponents().get(0) instanceof ReturnResultLast);
        assertEquals(d, released.poll(5, TimeUnit.SECONDS));
    }

    /**
     * Field capture: END whose AARE accepts the dialogue but has an empty ACN OID, plus a ReturnError (unknownSubscriber). The
     * END cannot be decoded: the user gets only a TC-P-ABORT (Q.774 Table 7), the dialog is released and the peer gets nothing.
     */
    @Test
    public void endWithEmptyAcnAndReturnErrorIsProviderAbort() throws Exception {
        Dialog d = stack.getProvider().getNewDialog(localAddress, peerAddress);
        Invoke sent = invoke(d);
        begin(d, MT_ACN, sent);
        pollPeer();

        sendRaw(message(0x64, "", d, "6b1f281d060700118605010101a0126110a1020600a203020100a305a103020100"
                + String.format("6c08a3060201%02x020101", sent.getInvokeId() & 0xFF)));
        TCPAbortIndication ind = providerAborts.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-P-ABORT", ind);
        assertEquals(PAbortCauseType.BadlyFormattedTxPortion, ind.getPAbortCause());
        assertEquals(d, released.poll(5, TimeUnit.SECONDS));
        assertTrue(ends.isEmpty());
        assertTrue(received.isEmpty());
        assertTrue(peer.isEmpty());
    }

    /** Field capture: ABORT with an ABRT (dialogue-service-user) and MAP-UserAbortInfo as user-information. */
    @Test
    public void userAbortDeliversItsUserInformation() throws Exception {
        Dialog d = begin(MT_ACN);
        pollPeer();

        sendRaw(message(0x67, "", d, "6b242822060700118605010101a0176415800100be10280e060704000001010101a003a40180"));
        TCUserAbortIndication ind = userAborts.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-U-ABORT", ind);
        assertTrue(ind.IsAbrtApdu());
        assertEquals(AbortSourceType.User, ind.getAbortSource().getAbortSourceType());
        assertArrayEquals(new long[] { 0, 4, 0, 0, 1, 1, 1, 1 }, ind.getUserInformation().getOidValue());
        assertArrayEquals(hex("a40180"), ind.getUserInformation().getEncodeType());
        assertEquals(d, released.poll(5, TimeUnit.SECONDS));
    }

    /** Field captures: our BEGIN comes back in a UDTS (network congestion): TC-NOTICE, and the dialog is released. */
    @Test
    public void returnedBeginReleasesTheDialog() throws Exception {
        Dialog d = begin(MT_ACN);
        returnFromNetwork("0a06", "03070b", pollPeer());

        TCNoticeIndication notice = notices.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-NOTICE", notice);
        assertEquals(d, notice.getDialog());
        assertEquals(ReturnCauseValue.NETWORK_CONGESTION, notice.getReportCause());
        assertEquals(d, released.poll(5, TimeUnit.SECONDS));
    }

    /** Field captures: a CONTINUE comes back in an XUDTS: TC-NOTICE, and the established dialog goes on. */
    @Test
    public void returnedContinueKeepsTheDialog() throws Exception {
        Dialog d = begin(MT_ACN);
        pollPeer();
        sendRaw(message(0x65, "480400000033", d, AARE_ACCEPTED));
        assertNotNull("no TC-CONTINUE for the AARE", continues.poll(5, TimeUnit.SECONDS));
        Invoke sent = invoke(d);
        d.sendComponent(sent);
        d.send(stack.getProvider().getDialogPrimitiveFactory().createContinue(d));
        returnFromNetwork("12010d", "04080c00", pollPeer());

        TCNoticeIndication notice = notices.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-NOTICE", notice);
        assertEquals(d, notice.getDialog());
        assertEquals(ReturnCauseValue.NO_TRANSLATION_FOR_ADDRESS, notice.getReportCause());

        sendRaw(message(0x64, "", d, String.format("6c05a2030201%02x", sent.getInvokeId() & 0xFF)));
        assertEquals(1, pollEnd().getComponents().size());
    }

    /** Field captures: our END comes back in a UDTS (unqualified). It has no OTID and its dialog is gone: TC-NOTICE without a dialog. */
    @Test
    public void returnedEndIsReportedWithoutADialog() throws Exception {
        sendRaw(hex("62104804000000336c08a10602010102012d"));
        Dialog d = begun.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-BEGIN indication", d);
        org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCEndRequest er = stack.getProvider()
                .getDialogPrimitiveFactory().createEnd(d);
        er.setTermination(org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TerminationType.Basic);
        d.send(er);
        assertEquals(d, released.poll(5, TimeUnit.SECONDS));
        returnFromNetwork("0a07", "03070b", pollPeer());

        TCNoticeIndication notice = notices.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-NOTICE", notice);
        assertNull(notice.getDialog());
        assertEquals(ReturnCauseValue.UNQUALIFIED, notice.getReportCause());
    }

    /** Sends the TCAP message of ours back to stack2 from the network in a UDTS / XUDTS: header, pointers, SSN-routed addresses. */
    private void returnFromNetwork(String header, String pointers, byte[] tcap) {
        byte[] head = hex(header + pointers + "0443020008" + "0443010008" + String.format("%02x", tcap.length));
        byte[] m = java.util.Arrays.copyOf(head, head.length + tcap.length);
        System.arraycopy(tcap, 0, m, head.length, tcap.length);
        mtp3UserPart2.sendTransferMessageToLocalUser(getStack1PC(), getStack2PC(), m);
    }

    private Dialog begin(long[] acn) throws Exception {
        return begin(stack.getProvider().getNewDialog(localAddress, peerAddress), acn, null);
    }

    private Dialog begin(Dialog d, long[] acn, Invoke invoke) throws Exception {
        if (invoke != null) {
            d.sendComponent(invoke);
        }
        org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCBeginRequest br = stack.getProvider()
                .getDialogPrimitiveFactory().createBegin(d);
        br.setApplicationContextName(stack.getProvider().getDialogPrimitiveFactory().createApplicationContextName(acn));
        d.send(br);
        return d;
    }

    private Invoke invoke(Dialog d) throws Exception {
        Invoke inv = stack.getProvider().getComponentPrimitiveFactory().createTCInvokeRequest(InvokeClass.Class1);
        inv.setInvokeId(d.getNewInvokeId());
        OperationCode oc = stack.getProvider().getComponentPrimitiveFactory().createOperationCode();
        oc.setLocalOperationCode(44L);
        inv.setOperationCode(oc);
        inv.setTimeout(30000);
        return inv;
    }

    private byte[] pollPeer() throws InterruptedException {
        SccpDataMessage m = peer.poll(5, TimeUnit.SECONDS);
        assertNotNull("nothing sent to the peer", m);
        return m.getData();
    }

    private TCEndIndication pollEnd() throws InterruptedException {
        TCEndIndication ind = ends.poll(5, TimeUnit.SECONDS);
        assertNotNull("no TC-END indication", ind);
        return ind;
    }

    /** The message after its tag, as TcapFactory expects it. */
    private static AsnInputStream body(byte[] m, int tag) throws Exception {
        assertEquals(tag, m[0] & 0xFF);
        AsnInputStream ais = new AsnInputStream(m);
        ais.readTag();
        return ais;
    }

    /** A peer message to our dialog: tag, OTID field (may be empty), DTID, the rest. */
    private static byte[] message(int tag, String otid, Dialog d, String rest) {
        String content = otid + String.format("4904%08x", d.getLocalDialogId()) + rest;
        return hex(String.format("%02x%02x", tag, content.length() / 2) + content);
    }

    private static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        }
        return b;
    }

    private void sendAbort(byte[] dtid, byte[] tail) throws Exception {
        byte[] m = new byte[4 + dtid.length + tail.length];
        m[0] = 0x67;
        m[1] = (byte) (2 + dtid.length + tail.length);
        m[2] = 0x49;
        m[3] = (byte) dtid.length;
        System.arraycopy(dtid, 0, m, 4, dtid.length);
        System.arraycopy(tail, 0, m, 4 + dtid.length, tail.length);
        sendRaw(m);
    }

    private void sendRaw(byte[] m) throws Exception {
        sccpProvider1.send(sccpProvider1.getMessageFactory().createDataMessageClass1(localAddress, peerAddress, m, 0, 8,
                false, null, null));
    }

    private void assertRejectEndsTheInvocation(int problemTag) throws Exception {
        Dialog d = stack.getProvider().getNewDialog(localAddress, peerAddress);
        int id = d.getNewInvokeId();
        Invoke inv = stack.getProvider().getComponentPrimitiveFactory().createTCInvokeRequest(InvokeClass.Class1);
        inv.setInvokeId(id);
        OperationCode oc = stack.getProvider().getComponentPrimitiveFactory().createOperationCode();
        oc.setLocalOperationCode(45L);
        inv.setOperationCode(oc);
        inv.setTimeout(30000);
        d.sendComponent(inv);
        d.send(stack.getProvider().getDialogPrimitiveFactory().createBegin(d));
        assertNotNull("no Begin to the peer", peer.poll(5, TimeUnit.SECONDS));

        // Reject (id, problem) in the first Continue
        sendContinue(d, new byte[] { (byte) 0xA4, 0x06, 0x02, 0x01, (byte) id, (byte) problemTag, 0x01, 0x01 });
        Reject remote = (Reject) waitFor(Reject.class);
        assertFalse(remote.isLocalOriginated());

        // Return Result-Last (id): rejected locally if the invocation has ended
        received.clear();
        sendContinue(d, new byte[] { (byte) 0xA2, 0x03, 0x02, 0x01, (byte) id });
        Reject local = (Reject) waitFor(Reject.class);
        assertTrue(local.isLocalOriginated());
        assertEquals(ReturnResultProblemType.UnrecognizedInvokeID, local.getProblem().getReturnResultProblemType());
    }

    /** Continue from the peer: OTID, DTID, component portion with this component. */
    private void sendContinue(Dialog d, byte[] component) throws Exception {
        sendContinue(Utils.encodeTransactionId(d.getLocalDialogId()), component);
    }

    private void sendContinue(byte[] dtid, byte[] component) throws Exception {
        int len = 6 + 2 + dtid.length + 2 + component.length;
        byte[] m = new byte[2 + len];
        int i = 0;
        m[i++] = 0x65;
        m[i++] = (byte) len;
        m[i++] = 0x48;
        m[i++] = 0x04;
        System.arraycopy(PEER_TID, 0, m, i, 4);
        i += 4;
        m[i++] = 0x49;
        m[i++] = (byte) dtid.length;
        System.arraycopy(dtid, 0, m, i, dtid.length);
        i += dtid.length;
        m[i++] = 0x6C;
        m[i++] = (byte) component.length;
        System.arraycopy(component, 0, m, i, component.length);
        sccpProvider1.send(sccpProvider1.getMessageFactory().createDataMessageClass1(localAddress, peerAddress, m, 0, 8,
                false, null, null));
    }

    private Component waitFor(Class<?> type) throws InterruptedException {
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            for (Component c : received) {
                if (type.isInstance(c)) {
                    return c;
                }
            }
            Thread.sleep(10);
        }
        fail("no " + type.getSimpleName() + " in " + received);
        return null;
    }

    private class Recorder implements TCListener {
        @Override
        public void onTCContinue(TCContinueIndication ind) {
            continues.add(ind);
            if (ind.getComponents() != null) {
                received.addAll(ind.getComponents());
            }
        }

        @Override
        public void onTCUni(TCUniIndication ind) {
        }

        @Override
        public void onTCBegin(TCBeginIndication ind) {
            if (ind.getComponents() != null) {
                received.addAll(ind.getComponents());
            }
            begun.add(ind.getDialog());
        }

        @Override
        public void onTCEnd(TCEndIndication ind) {
            ends.add(ind);
        }

        @Override
        public void onTCUserAbort(TCUserAbortIndication ind) {
            userAborts.add(ind);
        }

        @Override
        public void onTCPAbort(TCPAbortIndication ind) {
            providerAborts.add(ind);
        }

        @Override
        public void onTCNotice(TCNoticeIndication ind) {
            notices.add(ind);
        }

        @Override
        public void onDialogReleased(Dialog d) {
            released.add(d);
        }

        @Override
        public void onInvokeTimeout(Invoke tcInvokeRequest) {
        }

        @Override
        public void onDialogTimeout(Dialog d) {
        }
    }

    private class PeerListener implements SccpListener {
        @Override
        public void onMessage(SccpDataMessage message) {
            peer.add(message);
        }

        @Override
        public void onNotice(SccpNoticeMessage message) {
        }

        @Override
        public void onCoordRequest(int dpc, int ssn, int multiplicityIndicator) {
        }

        @Override
        public void onCoordResponse(int dpc, int ssn, int multiplicityIndicator) {
        }

        @Override
        public void onState(int dpc, int ssn, boolean inService, int multiplicityIndicator) {
        }

        @Override
        public void onPcState(int dpc, SignallingPointStatus status, int restrictedImportanceLevel,
                RemoteSccpStatus remoteSccpStatus) {
        }
    }
}
