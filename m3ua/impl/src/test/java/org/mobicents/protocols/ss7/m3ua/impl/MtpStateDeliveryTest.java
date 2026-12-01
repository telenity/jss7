package org.mobicents.protocols.ss7.m3ua.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.mobicents.protocols.ss7.mtp.Mtp3PausePrimitive;
import org.mobicents.protocols.ss7.mtp.Mtp3ResumePrimitive;
import org.mobicents.protocols.ss7.mtp.Mtp3StatusCause;
import org.mobicents.protocols.ss7.mtp.Mtp3StatusPrimitive;

/**
 * PAUSE, RESUME and STATUS reach an overriding send*MessageToLocalUser in order, on another thread: a slow override
 * does not hold up the caller, which may be inside a state transition or the route lock.
 */
public class MtpStateDeliveryTest {

    @Test
    public void deliveredInOrderOffTheCallingThread() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(4);
        List<String> seen = new CopyOnWriteArrayList<>();
        List<Thread> threads = new CopyOnWriteArrayList<>();
        M3UAManagementImpl m3ua = new M3UAManagementImpl("delivery") {
            private void record(String what) {
                threads.add(Thread.currentThread());
                seen.add(what);
                done.countDown();
            }

            @Override
            public void sendPauseMessageToLocalUser(Mtp3PausePrimitive msg) {
                try {
                    release.await(5, TimeUnit.SECONDS); // a slow user
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                record("PAUSE " + msg.getAffectedDpc());
            }

            @Override
            public void sendResumeMessageToLocalUser(Mtp3ResumePrimitive msg) {
                record("RESUME " + msg.getAffectedDpc());
            }

            @Override
            public void sendStatusMessageToLocalUser(Mtp3StatusPrimitive msg) {
                record("STATUS " + msg.getAffectedDpc());
            }
        };

        m3ua.deliverToLocalUser(new Mtp3PausePrimitive(1));
        m3ua.deliverToLocalUser(new Mtp3ResumePrimitive(1));
        m3ua.deliverToLocalUser(new Mtp3StatusPrimitive(2, Mtp3StatusCause.SignallingNetworkCongested, 1));
        m3ua.deliverToLocalUser(new Mtp3PausePrimitive(1));
        assertTrue("the caller returned while the user is still busy", seen.isEmpty());

        release.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals("[PAUSE 1, RESUME 1, STATUS 2, PAUSE 1]", seen.toString());
        assertNotSame(Thread.currentThread(), threads.get(0));
    }
}
