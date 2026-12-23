package org.mobicents.protocols.ss7.sccp.impl;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.function.LongSupplier;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mobicents.protocols.ss7.indicator.NatureOfAddress;
import org.mobicents.protocols.ss7.indicator.NumberingPlan;
import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.sccp.LoadSharingAlgorithm;
import org.mobicents.protocols.ss7.sccp.OriginationType;
import org.mobicents.protocols.ss7.sccp.RemoteSignalingPointCode;
import org.mobicents.protocols.ss7.sccp.RuleType;
import org.mobicents.protocols.ss7.sccp.SccpListener;
import org.mobicents.protocols.ss7.sccp.impl.oam.SccpExecutor;
import org.mobicents.protocols.ss7.sccp.impl.oam.SccpOAMMessage;
import org.mobicents.protocols.ss7.sccp.message.SccpDataMessage;
import org.mobicents.protocols.ss7.sccp.message.SccpMessage;
import org.mobicents.protocols.ss7.sccp.parameter.GT0100;
import org.mobicents.protocols.ss7.sccp.parameter.ReturnCauseValue;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;
import org.mobicents.protocols.ss7.sccp.impl.message.MessageSegmentationTest;

/** SCCP counters at the points where the stack counts them. */
public class SccpCountersTest extends SccpHarness {

    @Before
    public void setUp() throws Exception {
        this.sccpStack1Name = "SccpCountersTestStack1";
        this.sccpStack2Name = "SccpCountersTestStack2";
        super.setUp();
    }

    @After
    public void tearDown() {
        super.tearDown();
    }

    private static void waitFor(long expected, LongSupplier value) throws InterruptedException {
        long end = System.currentTimeMillis() + 5000;
        while (value.getAsLong() < expected && System.currentTimeMillis() < end)
            Thread.sleep(10);
        assertEquals(expected, value.getAsLong());
    }

    @Test
    public void messagesCountByType() throws Exception {
        sccpProvider2.registerSccpListener(getSSN(), new SccpListener() {
            public void onMessage(SccpDataMessage message) {
            }
        });
        SccpAddress called = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, getStack2PC(), null, getSSN());
        SccpAddress calling = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, getStack1PC(), null, getSSN());
        sccpProvider1.send(sccpProvider1.getMessageFactory().createDataMessageClass0(called, calling, new byte[10], getSSN(), false, null, null));

        SccpCounters c1 = sccpStack1.getCounters();
        SccpCounters c2 = sccpStack2.getCounters();
        waitFor(1, () -> c2.getReceived(SccpMessage.MESSAGE_TYPE_UDT));
        assertEquals(1, c1.getSent(SccpMessage.MESSAGE_TYPE_UDT));
    }

    @Test
    public void noTranslationCountedWithoutReturnOption() throws Exception {
        SccpAddress called = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0,
                new GT0100(0, NumberingPlan.ISDN_TELEPHONY, NatureOfAddress.INTERNATIONAL, "123"), getSSN());
        SccpAddress calling = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, getStack1PC(), null, getSSN());
        sccpProvider1.send(sccpProvider1.getMessageFactory().createDataMessageClass1(called, calling, new byte[10], 0, getSSN(), false, null, null));

        SccpCounters c1 = sccpStack1.getCounters();
        assertEquals(1, c1.getRoutingFailures(ReturnCauseValue.NO_TRANSLATION_FOR_ADDRESS));
        assertEquals(0, c1.getSent(SccpMessage.MESSAGE_TYPE_UDTS));
    }

    @Test
    public void ssnWithoutListenerIsSubsystemFailure() throws Exception {
        SccpAddress called = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, getStack2PC(), null, getSSN());
        SccpAddress calling = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, getStack1PC(), null, getSSN());
        sccpProvider1.send(sccpProvider1.getMessageFactory().createDataMessageClass1(called, calling, new byte[10], 0, getSSN(), false, null, null));

        SccpCounters c2 = sccpStack2.getCounters();
        waitFor(1, () -> c2.getRoutingFailures(ReturnCauseValue.SUBSYSTEM_FAILURE));
    }

    @Test
    public void receiveErrors() throws Exception {
        SccpCounters c2 = sccpStack2.getCounters();
        // a middle segment with no reassembly in progress
        mtp3UserPart2.sendTransferMessageToLocalUser(getStack1PC(), getStack2PC(), MessageSegmentationTest.getDataSegm2());
        waitFor(1, c2::getReassemblyFailures);
        assertEquals(1, c2.getReceived(SccpMessage.MESSAGE_TYPE_XUDT));
        // the same first segment twice
        mtp3UserPart2.sendTransferMessageToLocalUser(getStack1PC(), getStack2PC(), MessageSegmentationTest.getDataSegm1());
        mtp3UserPart2.sendTransferMessageToLocalUser(getStack1PC(), getStack2PC(), MessageSegmentationTest.getDataSegm1());
        waitFor(2, c2::getReassemblyFailures);

        // an empty payload and an unknown message type
        mtp3UserPart2.sendTransferMessageToLocalUser(getStack1PC(), getStack2PC(), new byte[0]);
        mtp3UserPart2.sendTransferMessageToLocalUser(getStack1PC(), getStack2PC(), new byte[]{0x7F, 0});
        waitFor(2, c2::getSyntaxErrors);
    }

    private void send(SccpAddress called, boolean returnOnError) throws Exception {
        SccpAddress calling = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, getStack1PC(), null, getSSN());
        sccpProvider1.send(sccpProvider1.getMessageFactory().createDataMessageClass1(called, calling, new byte[10], 0, getSSN(), returnOnError, null, null));
    }

    private static void assertRsp(RemoteSignalingPointCode rsp, long sent, long failed) {
        assertEquals("sent", sent, rsp.getMessagesSent());
        assertEquals("failed", failed, rsp.getMessagesFailed());
    }

    @Test
    public void remotePointCodeCounters() throws Exception {
        SccpAddress called = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, getStack2PC(), null, getSSN());
        RemoteSignalingPointCode rsp = resource1.getRemoteSpc(1);
        sccpProvider1.registerSccpListener(getSSN(), new SccpListener() {
            public void onMessage(SccpDataMessage message) {
            }
        });
        send(called, true); // no listener at the peer: it answers with UDTS
        assertRsp(rsp, 1, 0);
        waitFor(1, rsp::getNoticesReceived);

        mtp3UserPart1.sendPauseMessageToLocalUser(getStack2PC());
        waitFor(1, () -> rsp.isRemoteSpcProhibited() ? 1 : 0);
        send(called, false);
        assertRsp(rsp, 1, 1);

        SccpExecutor shell = new SccpExecutor();
        shell.setSccpStack(sccpStack1);
        String line = "key=1  rsp=" + getStack2PC() + " rsp-prohibited=true sent=1 failed=1 notices-received=1\n";
        assertEquals(line, shell.execute("sccp rsp stats".split(" ")));
        assertEquals(line, shell.execute("sccp rsp stats 1".split(" ")));
        assertEquals(SccpOAMMessage.RSPC_DOESNT_EXIST, shell.execute("sccp rsp stats 9".split(" ")));
        // the peer also sends an SSP (UDT) for the subsystem: wait for it, the output is compared as a whole
        waitFor(1, () -> sccpStack1.getCounters().getReceived(SccpMessage.MESSAGE_TYPE_UDT));
        assertEquals("routing-failures MTP_FAILURE=1\nsent UDT=1\nreceived UDT=1 UDTS=1\nreassembly-failures=0\nsyntax-errors=0\n",
                shell.execute("sccp stats".split(" ")));
    }

    @Test
    public void remotePointCodeCountersOfARuleWithTwoAddresses() throws Exception {
        int backupPc = 77;
        resource1.addRemoteSpc(2, backupPc, 0, 0);
        RemoteSignalingPointCode primary = resource1.getRemoteSpc(1);
        RemoteSignalingPointCode backup = resource1.getRemoteSpc(2);
        GT0100 any = new GT0100(0, NumberingPlan.ISDN_TELEPHONY, NatureOfAddress.INTERNATIONAL, "*");
        GT0100 keep = new GT0100(0, NumberingPlan.ISDN_TELEPHONY, NatureOfAddress.INTERNATIONAL, "-");
        router1.addPrimaryAddress(1, new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, getStack2PC(), keep, 0));
        router1.addBackupAddress(1, new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, backupPc, keep, 0));
        router1.addRule(1, RuleType.Dominant, LoadSharingAlgorithm.Undefined, OriginationType.ALL,
                new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, any, 0), "K", 1, 1);
        SccpAddress called = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0,
                new GT0100(0, NumberingPlan.ISDN_TELEPHONY, NatureOfAddress.INTERNATIONAL, "123"), getSSN());

        send(called, false);
        assertRsp(primary, 1, 0);
        assertRsp(backup, 0, 0);

        // the primary is lost: the message takes the backup, which no SAP covers yet
        mtp3UserPart1.sendPauseMessageToLocalUser(getStack2PC());
        waitFor(1, () -> primary.isRemoteSpcProhibited() ? 1 : 0);
        send(called, false);
        assertRsp(primary, 1, 0);
        assertRsp(backup, 0, 1);
        router1.addMtp3Destination(1, 2, backupPc, backupPc, 0, 255, 255);
        send(called, false);
        assertRsp(primary, 1, 0);
        assertRsp(backup, 1, 1);

        // both are lost
        mtp3UserPart1.sendPauseMessageToLocalUser(backupPc);
        waitFor(1, () -> backup.isRemoteSpcProhibited() ? 1 : 0);
        send(called, false);
        assertRsp(primary, 1, 1);
        assertRsp(backup, 1, 2);
    }

    /** Addresses of one rule that differ only in the global title: a lost message is one failure of the point code. */
    @Test
    public void addressesWithTheSamePointCodeCountOnce() throws Exception {
        RemoteSignalingPointCode rsp = resource1.getRemoteSpc(1);
        router1.addPrimaryAddress(1, gtAddress(getStack2PC(), "111"));
        for (int id = 1; id <= 3; id++)
            router1.addBackupAddress(id, gtAddress(getStack2PC(), "22" + id));
        mtp3UserPart1.sendPauseMessageToLocalUser(getStack2PC());
        waitFor(1, () -> rsp.isRemoteSpcProhibited() ? 1 : 0);

        router1.addRule(1, RuleType.Dominant, LoadSharingAlgorithm.Undefined, OriginationType.ALL, gtAddress(0, "*"), "K", 1, 1);
        send(gtAddress(0, "123"), false);
        assertRsp(rsp, 0, 1);

        router1.removeRule(1);
        router1.addRule(1, RuleType.Sgls, LoadSharingAlgorithm.Undefined, OriginationType.ALL, gtAddress(0, "*"), "K", 1, 1,
                Arrays.asList(2, 3));
        send(gtAddress(0, "123"), false);
        assertRsp(rsp, 0, 2);
    }

    private static SccpAddress gtAddress(int pc, String digits) {
        return new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, pc,
                new GT0100(0, NumberingPlan.ISDN_TELEPHONY, NatureOfAddress.INTERNATIONAL, digits), 0);
    }
}
