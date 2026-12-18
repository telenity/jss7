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

import java.util.concurrent.BlockingQueue;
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
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;
import org.mobicents.protocols.ss7.tcap.asn.TcapFactory;
import org.mobicents.protocols.ss7.tcap.asn.comp.PAbortCauseType;
import org.mobicents.protocols.ss7.tcap.asn.comp.TCAbortMessage;

/**
 * {@link TCAPStackImpl#setAcceptingIncomingDialogs}: a raw SCCP user (stack1 SSN 10) sends a TC-BEGIN to a TCAP
 * stack (stack2 SSN 8) and reads the answer.
 */
public class TCAPAdmissionTest extends SccpHarness {

    // TC-BEGIN, OTID 0000002A, one Invoke (invokeId 1, opcode 45), no dialogue portion
    private static final byte[] RAW_BEGIN = new byte[] { 0x62, 0x10, 0x48, 0x04, 0x00, 0x00, 0x00, 0x2A, 0x6C, 0x08,
            (byte) 0xA1, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x2D };

    private SccpAddress tcapAddress;
    private SccpAddress rawAddress;
    private TCAPStackImpl tcapStack;
    private final BlockingQueue<SccpDataMessage> received = new LinkedBlockingQueue<>();

    @Before
    public void setUp() throws Exception {
        this.sccpStack1Name = "TCAPAdmissionTestSccpStack1";
        this.sccpStack2Name = "TCAPAdmissionTestSccpStack2";
        super.setUp();
        resource2.addRemoteSsn(2, getStack1PC(), 10, 0, false);

        tcapAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 2, null, 8);
        rawAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 1, null, 10);

        tcapStack = new TCAPStackImpl(sccpProvider2, 8);
        tcapStack.start();
        tcapStack.setInvokeTimeout(0);
        sccpProvider1.registerSccpListener(10, new RawListener());
    }

    @After
    public void tearDown() {
        sccpProvider1.deregisterSccpListener(10);
        tcapStack.stop();
        super.tearDown();
    }

    @Test
    public void acceptingByDefault() throws Exception {
        assertTrue(tcapStack.getAcceptingIncomingDialogs());
        sendBegin();
        EventTestHarness.waitFor(300);
        assertEquals(1, tcapStack.getProvider().getCurrentDialogsCount());
        assertNull(received.poll());
    }

    @Test
    public void notAcceptingAbortsBeforeADialogIsCreated() throws Exception {
        tcapStack.setAcceptingIncomingDialogs(false);
        sendBegin();

        SccpDataMessage answer = received.poll(5, TimeUnit.SECONDS);
        assertNotNull("no answer to the TC-BEGIN", answer);
        AsnInputStream ais = new AsnInputStream(answer.getData());
        assertEquals(TCAbortMessage._TAG, ais.readTag());
        TCAbortMessage abort = TcapFactory.createTCAbortMessage(ais);
        assertEquals(PAbortCauseType.ResourceLimitation, abort.getPAbortCause());
        assertNull(abort.getDialogPortion());
        assertArrayEquals(new byte[] { 0x00, 0x00, 0x00, 0x2A }, abort.getDestinationTransactionId());
        assertEquals(0, tcapStack.getProvider().getCurrentDialogsCount());
    }

    @Test
    public void acceptingAgainAfterReopen() throws Exception {
        tcapStack.setAcceptingIncomingDialogs(false);
        tcapStack.setAcceptingIncomingDialogs(true);
        sendBegin();
        EventTestHarness.waitFor(300);
        assertEquals(1, tcapStack.getProvider().getCurrentDialogsCount());
        assertNull(received.poll());
    }

    private void sendBegin() throws Exception {
        sccpProvider1.send(sccpProvider1.getMessageFactory().createDataMessageClass1(tcapAddress, rawAddress,
                RAW_BEGIN, 5, 10, false, null, null));
    }

    private class RawListener implements SccpListener {
        @Override
        public void onMessage(SccpDataMessage message) {
            received.add(message);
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
