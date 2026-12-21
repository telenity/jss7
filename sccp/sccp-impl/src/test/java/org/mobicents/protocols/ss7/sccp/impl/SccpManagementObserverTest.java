package org.mobicents.protocols.ss7.sccp.impl;

import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.sccp.message.SccpDataMessage;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;

public class SccpManagementObserverTest {

    private SccpStackImpl stack;
    private RemoteSubSystemImpl rss;
    private final List<String> observed = new CopyOnWriteArrayList<>();

    @Before
    public void setUp() throws Exception {
        stack = new SccpStackImpl("management-observer-test");
        stack.setPersistDir(Files.createTempDirectory("ssa").toString());
        stack.start();
        stack.getSccpResource().addRemoteSpc(1, 7631, 0, 0);
        stack.getSccpResource().addRemoteSsn(1, 7631, 6, 0, false);
        rss = (RemoteSubSystemImpl) stack.getSccpResource().getRemoteSsn(7631, 6);
        rss.setRemoteSsnProhibited(true);
        stack.setManagementObserver(new SccpManagementObserver() {
            @Override
            public void onSsa(int affectedPc, int affectedSsn) {
                observed.add(affectedPc + "/" + affectedSsn);
            }
        });
    }

    @After
    public void tearDown() {
        stack.stop();
    }

    @Test
    public void receivedSsaAllowsAndIsObserved() {
        stack.getSccpManagement().onManagementMessage(ssa());

        Assert.assertFalse(rss.isRemoteSsnProhibited());
        Assert.assertEquals(Collections.singletonList("7631/6"), observed);
    }

    @Test
    public void throwingObserverDoesNotStopTheSsa() {
        stack.setManagementObserver(new SccpManagementObserver() {
            @Override
            public void onSsa(int affectedPc, int affectedSsn) {
                throw new IllegalStateException("test");
            }
        });
        stack.getSccpManagement().onManagementMessage(ssa());

        Assert.assertFalse(rss.isRemoteSsnProhibited());
    }

    @Test
    public void allowRemoteSsnAllowsButIsNotObserved() {
        stack.getSccpManagement().allowRemoteSsn(7631, 6);

        Assert.assertFalse(rss.isRemoteSsnProhibited());
        Assert.assertTrue(observed.isEmpty());
    }

    private SccpDataMessage ssa() {
        byte[] ssa = {1, 6, (byte) 7631, (byte) (7631 >> 8), 0};
        SccpAddress scmg = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 7631, null, 1);
        return stack.getSccpProvider().getMessageFactory().createDataMessageClass0(scmg, scmg, ssa, -1, false, null, null);
    }
}
