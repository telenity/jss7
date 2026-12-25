package org.mobicents.protocols.ss7.sccp.impl;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mobicents.protocols.ss7.indicator.NatureOfAddress;
import org.mobicents.protocols.ss7.indicator.NumberingPlan;
import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.sccp.LoadSharingAlgorithm;
import org.mobicents.protocols.ss7.sccp.OriginationType;
import org.mobicents.protocols.ss7.sccp.RuleType;
import org.mobicents.protocols.ss7.sccp.SccpListener;
import org.mobicents.protocols.ss7.sccp.message.SccpDataMessage;
import org.mobicents.protocols.ss7.sccp.message.SccpNoticeMessage;
import org.mobicents.protocols.ss7.sccp.parameter.GT0100;
import org.mobicents.protocols.ss7.sccp.parameter.ReturnCauseValue;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;

/** Where a message goes for each called address or rule, or what the SCCP user gets back when it can't be routed. */
public class SccpRoutingControlTest extends SccpHarness {

    private static final int PAUSED_PC = 77;
    private static final int UNKNOWN_PC = 99;
    private static final int PROHIBITED_SSN = 20;
    private static final int UNKNOWN_SSN = 30;

    private final List<String> received = new CopyOnWriteArrayList<>();

    @Before
    public void setUp() throws Exception {
        this.sccpStack1Name = "SccpRoutingControlTestStack1";
        this.sccpStack2Name = "SccpRoutingControlTestStack2";
        super.setUp();
        mtp3UserPart1.setOtherPart(null);   // keeps the sent messages
        sccpProvider1.registerSccpListener(getSSN(), new SccpListener() {
            @Override
            public void onMessage(SccpDataMessage message) {
                received.add("DATA");
            }

            @Override
            public void onNotice(SccpNoticeMessage message) {
                received.add(message.getReturnCause().getValue().toString());
            }
        });
        resource1.addRemoteSpc(2, PAUSED_PC, 0, 0);
        resource1.addRemoteSsn(2, getStack2PC(), PROHIBITED_SSN, 0, false);
        mtp3UserPart1.sendPauseMessageToLocalUser(PAUSED_PC);
        long end = System.currentTimeMillis() + 5000;
        while (!resource1.getRemoteSpc(2).isRemoteSpcProhibited() && System.currentTimeMillis() < end)
            Thread.sleep(10);
        ((RemoteSubSystemImpl) resource1.getRemoteSsn(getStack2PC(), PROHIBITED_SSN)).setRemoteSsnProhibited(true);
    }

    @After
    public void tearDown() {
        super.tearDown();
    }

    @Test
    public void calledAddresses() throws Exception {
        assertEquals("" + ReturnCauseValue.NO_TRANSLATION_FOR_NATURE, send(ssn(0, getSSN())));
        assertEquals("" + ReturnCauseValue.NO_TRANSLATION_FOR_ADDRESS, send(gt(0, "123")));

        assertEquals("DATA", send(ssn(getStack1PC(), getSSN())));
        assertEquals("" + ReturnCauseValue.SUBSYSTEM_FAILURE, send(ssn(getStack1PC(), UNKNOWN_SSN)));
        assertEquals("" + ReturnCauseValue.NO_TRANSLATION_FOR_NATURE, send(ssn(getStack1PC(), 0)));

        assertEquals("" + ReturnCauseValue.SCCP_FAILURE, send(ssn(UNKNOWN_PC, getSSN())));
        assertEquals("" + ReturnCauseValue.MTP_FAILURE, send(ssn(PAUSED_PC, getSSN())));
        assertEquals("" + ReturnCauseValue.SCCP_FAILURE, send(ssn(getStack2PC(), UNKNOWN_SSN)));
        assertEquals("" + ReturnCauseValue.SUBSYSTEM_FAILURE, send(ssn(getStack2PC(), PROHIBITED_SSN)));
        assertEquals("" + ReturnCauseValue.NO_TRANSLATION_FOR_NATURE, send(ssn(getStack2PC(), 0)));
    }

    @Test
    public void rules() throws Exception {
        SccpAddress paused = gt(PAUSED_PC, "1");
        SccpAddress prohibited = ssnWithGt(getStack2PC(), PROHIBITED_SSN);
        SccpAddress unknown = gt(UNKNOWN_PC, "1");
        SccpAddress local = ssnWithGt(getStack1PC(), getSSN());
        String mtp = "" + ReturnCauseValue.MTP_FAILURE;
        String subsystem = "" + ReturnCauseValue.SUBSYSTEM_FAILURE;
        String sccp = "" + ReturnCauseValue.SCCP_FAILURE;
        String noTranslation = "" + ReturnCauseValue.NO_TRANSLATION_FOR_ADDRESS;

        assertEquals(mtp, sendByRule(RuleType.Solitary, paused, local));    // the backup is not used
        assertEquals(subsystem, sendByRule(RuleType.Solitary, prohibited, local));
        assertEquals(noTranslation, sendByRule(RuleType.Solitary, unknown, local));
        assertEquals("DATA", sendByRule(RuleType.Solitary, local, unknown));
        for (RuleType type : Arrays.asList(RuleType.Dominant, RuleType.Loadshared)) {
            assertEquals(mtp, sendByRule(type, paused, prohibited));
            assertEquals(subsystem, sendByRule(type, prohibited, paused));
        }
        assertEquals(sccp, sendByRule(RuleType.Sgls, paused, prohibited, unknown));
        assertEquals("DATA", sendByRule(RuleType.Sgls, paused, prohibited, local));
        for (RuleType type : Arrays.asList(RuleType.Dominant, RuleType.Loadshared, RuleType.Sgls)) {
            assertEquals("DATA", sendByRule(type, paused, local));
            assertEquals("DATA", sendByRule(type, local, paused));
            assertEquals(noTranslation, sendByRule(type, unknown, local));
            assertEquals(noTranslation, sendByRule(type, local, unknown));
        }

        assertEquals("a local target needs an SSN", subsystem, sendByRule(RuleType.Solitary, gt(getStack1PC(), "1"), local));
    }

    /** A target whose SCCP is reported unavailable (MTP-STATUS) is taken when the others can't be reached at all. */
    @Test
    public void rulesWithUnavailableSccp() throws Exception {
        ((RemoteSignalingPointCodeImpl) resource1.getRemoteSpc(1)).setRemoteSccpProhibited(true);
        SccpAddress noSccp = gt(getStack2PC(), "1");
        SccpAddress paused = gt(PAUSED_PC, "1");
        SccpAddress prohibited = ssnWithGt(getStack2PC(), PROHIBITED_SSN);
        SccpAddress local = ssnWithGt(getStack1PC(), getSSN());
        String sent = "sent to " + getStack2PC();

        assertEquals(sent, sendByRule(RuleType.Solitary, noSccp, local));
        for (RuleType type : Arrays.asList(RuleType.Dominant, RuleType.Loadshared, RuleType.Sgls)) {
            for (SccpAddress unreachable : Arrays.asList(paused, prohibited)) {
                assertEquals("" + type, sent, sendByRule(type, noSccp, unreachable));
                assertEquals("" + type, sent, sendByRule(type, unreachable, noSccp));
            }
        }
        assertEquals(sent, sendByRule(RuleType.Sgls, paused, paused, noSccp));
        assertEquals("DATA", sendByRule(RuleType.Sgls, noSccp, paused, local));
    }

    /** The third and later targets go to the load share table. */
    private String sendByRule(RuleType type, SccpAddress... targets) throws Exception {
        router1.addPrimaryAddress(1, targets[0]);
        for (int i = 1; i < targets.length; i++)
            router1.addBackupAddress(i, targets[i]);
        router1.addRule(1, type, LoadSharingAlgorithm.Bit0, OriginationType.ALL, gt(0, "*"), "K", 1, 1,
                targets.length > 2 ? Arrays.asList(2) : Arrays.<Integer>asList());
        String result = send(gt(0, "123"));
        router1.removeRule(1);
        router1.removePrimaryAddress(1);
        for (int i = 1; i < targets.length; i++)
            router1.removeBackupAddress(i);
        return result;
    }

    private String send(SccpAddress called) throws Exception {
        received.clear();
        mtp3UserPart1.getMessages().clear();
        sccpProvider1.send(sccpProvider1.getMessageFactory().createDataMessageClass1(called, ssn(getStack1PC(), getSSN()), new byte[10], 0,
                getSSN(), true, null, null));
        if (!mtp3UserPart1.getMessages().isEmpty())
            return "sent to " + mtp3UserPart1.getMessages().get(0).getDpc();
        long end = System.currentTimeMillis() + 2000;
        while (received.isEmpty() && System.currentTimeMillis() < end)
            Thread.sleep(5);
        return String.join(",", received);
    }

    private static SccpAddress ssn(int pc, int ssn) {
        return new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, pc, null, ssn);
    }

    private static SccpAddress ssnWithGt(int pc, int ssn) {
        return new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, pc, gt(pc, "1").getGlobalTitle(), ssn);
    }

    private static SccpAddress gt(int pc, String digits) {
        return new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, pc,
                new GT0100(0, NumberingPlan.ISDN_TELEPHONY, NatureOfAddress.INTERNATIONAL, digits), 0);
    }
}
