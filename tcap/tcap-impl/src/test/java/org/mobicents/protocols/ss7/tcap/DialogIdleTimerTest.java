package org.mobicents.protocols.ss7.tcap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;
import org.mobicents.protocols.ss7.tcap.api.DialogPrimitiveFactory;
import org.mobicents.protocols.ss7.tcap.api.TCListener;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.Dialog;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.TRPseudoState;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCBeginIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCEndRequest;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TerminationType;

/** The dialog idle timer: what the TC user does in onDialogTimeout, and a timer that is late. */
public class DialogIdleTimerTest extends DialogHarness {

    // TC-BEGIN, OTID 0000002A, one Invoke (invokeId 1, opcode 45), no dialogue portion
    private static final byte[] RAW_BEGIN = new byte[] { 0x62, 0x10, 0x48, 0x04, 0x00, 0x00, 0x00, 0x2A, 0x6C, 0x08,
            (byte) 0xA1, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x2D };

    /** The TC user ends the dialog in onDialogTimeout: the peer hears it once, and the dead dialog times out no more. */
    @Test
    public void dialogEndedInTimeoutCallbackGetsNoSecondAbort() throws Exception {
        tcapStack.setDialogIdleTimeout(200);
        TcapCounters c = tcapStack.getCounters();
        DialogPrimitiveFactory factory = tcapStack.getProvider().getDialogPrimitiveFactory();

        assertEquals(1, timeoutCallbacks(d -> d.send(factory.createUAbort(d))));
        assertEquals(1, c.getSent(0x67));
        assertEquals(1, c.getUserAbortsSent());

        assertEquals(1, timeoutCallbacks(d -> {
            TCEndRequest end = factory.createEnd(d);
            end.setTermination(TerminationType.Basic);
            d.send(end);
        }));
        assertEquals(1, c.getSent(0x64));
        assertEquals(1, c.getSent(0x67));
        assertEquals(0, c.getDialogTimeouts());

        assertEquals(2, timeoutCallbacks(d -> {
            if (d.getState() == TRPseudoState.InitialReceived)
                d.send(factory.createContinue(d)); // goes on, and times out for good the second time
        }));
        assertEquals(1, c.getDialogTimeouts());
        assertEquals(2, c.getSent(0x67));
    }

    /** As above, for a dialog the TC user has answered before, and for one passed on to another destination. */
    @Test
    public void answeredOrForwardedDialogEndedInTimeoutCallbackGetsNoAbort() throws Exception {
        tcapStack.setDialogIdleTimeout(200);
        tcapStack.setForwardEnabled(true);
        TcapCounters c = tcapStack.getCounters();
        DialogPrimitiveFactory factory = tcapStack.getProvider().getDialogPrimitiveFactory();

        for (TerminationType type : new TerminationType[] { TerminationType.Basic, TerminationType.PreArranged }) {
            assertEquals(2, timeoutCallbacks(d -> {
                if (d.getState() == TRPseudoState.InitialReceived) {
                    d.send(factory.createContinue(d));
                } else {
                    TCEndRequest end = factory.createEnd(d);
                    end.setTermination(type);
                    d.send(end);
                }
            }));
        }
        assertEquals(1, c.getSent(0x64)); // none for the prearranged end

        assertEquals(1, timeoutCallbacks(d -> d.forward(rawAddress, null)));
        assertEquals(0, c.getSent(0x67));
        assertEquals(0, c.getDialogTimeouts());
    }

    /** The TC user's TC-END or TC-U-ABORT in onDialogTimeout does not leave: the peer still hears that the dialog is gone. */
    @Test
    public void failedEndOrUserAbortInTimeoutCallbackIsFollowedByProviderAbort() throws Exception {
        tcapStack.setDialogIdleTimeout(200);
        TcapCounters c = tcapStack.getCounters();
        TimeoutAction end = d -> sendEnd((DialogImpl) d);
        TimeoutAction userAbort = d -> d.send(requests().createUAbort(d));

        for (TimeoutAction action : new TimeoutAction[] { end, userAbort }) {
            for (boolean active : new boolean[] { false, true }) {
                wire.clear();
                assertEquals(active ? 2 : 1, timeoutCallbacks(d -> {
                    if (active && d.getState() == TRPseudoState.InitialReceived) {
                        sendContinue((DialogImpl) d); // goes on, and is ended the second time
                        return;
                    }
                    linkDown = true;
                    try {
                        action.run(d);
                    } finally {
                        linkDown = false;
                    }
                }));
                assertEquals(active ? "CONTINUE/0 ABORT" : "ABORT", String.join(" ", wire));
            }
        }
        assertEquals(4, c.getDialogTimeouts());
        assertEquals(0, c.getUserAbortsSent());
    }

    /** onDialogTimeout takes longer than the idle timeout: the time starts again after it, not inside it. */
    @Test
    public void slowTimeoutCallbackIsNotFollowedByAnotherTimeout() throws Exception {
        tcapStack.setDialogIdleTimeout(150);
        TcapCounters c = tcapStack.getCounters();
        DialogPrimitiveFactory factory = tcapStack.getProvider().getDialogPrimitiveFactory();
        TimeoutAction keepAlive = Dialog::keepAlive;
        TimeoutAction sendContinue = d -> d.send(factory.createContinue(d));

        for (TimeoutAction extend : new TimeoutAction[] { keepAlive, sendContinue }) {
            long aborts = c.getSent(0x67);
            assertEquals(1, timeoutCallbacks(d -> {
                extend.run(d);
                Thread.sleep(300);
                d.send(factory.createUAbort(d));
            }));
            assertEquals(aborts + 1, c.getSent(0x67));
        }
        assertEquals(0, c.getDialogTimeouts());
    }

    @Test
    public void slowKeepAliveRestartsTimeoutAfterCallback() throws Exception {
        timeoutRestartsAfterSlowCallback(Dialog::keepAlive);
    }

    @Test
    public void slowContinueRestartsTimeoutAfterCallback() throws Exception {
        timeoutRestartsAfterSlowCallback(d -> d.send(tcapStack.getProvider().getDialogPrimitiveFactory().createContinue(d)));
    }

    private void timeoutRestartsAfterSlowCallback(TimeoutAction extend) throws Exception {
        tcapStack.setDialogIdleTimeout(150);
        AtomicLong callbackEnd = new AtomicLong();
        AtomicLong secondTimeout = new AtomicLong();
        assertEquals(2, timeoutCallbacks(d -> {
            if (callbackEnd.get() == 0) {
                extend.run(d);
                Thread.sleep(300);
                callbackEnd.set(System.nanoTime());
            } else {
                secondTimeout.set(System.nanoTime());
            }
        }));
        assertIdleTime(150, callbackEnd, secondTimeout);
        assertEquals(1, tcapStack.getCounters().getDialogTimeouts());
        assertEquals(1, tcapStack.getCounters().getSent(0x67));
    }

    /** The idle timer runs out while the dialog is busy with a message, and must not act on what it finds afterwards. */
    @Test
    public void timerWaitingForLockAfterContinueIsIgnored() throws Exception {
        tcapStack.setDialogIdleTimeout(200);
        AtomicLong answered = new AtomicLong();
        AtomicLong timedOut = new AtomicLong();
        runDialog(() -> sendRaw(RAW_BEGIN), (method, arg) -> {
            if (method.equals("onTCBegin")) {
                Dialog d = ((TCBeginIndication) arg).getDialog();
                Thread.sleep(350);
                d.send(tcapStack.getProvider().getDialogPrimitiveFactory().createContinue(d));
                answered.set(System.nanoTime());
            } else if (method.equals("onDialogTimeout")) {
                timedOut.compareAndSet(0, System.nanoTime());
            }
        });
        assertIdleTime(200, answered, timedOut);
        assertEquals(1, tcapStack.getCounters().getDialogTimeouts());
        assertEquals(1, tcapStack.getCounters().getSent(0x67));
    }

    @Test
    public void timerWaitingForLockAfterEndIsIgnored() throws Exception {
        tcapStack.setDialogIdleTimeout(200);
        TcapCounters c = tcapStack.getCounters();
        AtomicInteger timeouts = new AtomicInteger();
        runDialog(() -> sendRaw(RAW_BEGIN), (method, arg) -> {
            if (method.equals("onTCBegin")) {
                Dialog d = ((TCBeginIndication) arg).getDialog();
                Thread.sleep(350);
                TCEndRequest end = tcapStack.getProvider().getDialogPrimitiveFactory().createEnd(d);
                end.setTermination(TerminationType.Basic);
                d.send(end);
            } else if (method.equals("onDialogTimeout")) {
                timeouts.incrementAndGet();
            }
        });
        assertEquals(0, timeouts.get());
        assertEquals(1, c.getSent(0x64));
        assertEquals(0, c.getSent(0x67));
        assertEquals(0, c.getDialogTimeouts());
    }

    @Test
    public void exceptionInTimeoutCallbackTriggersProviderAbort() throws Exception {
        tcapStack.setDialogIdleTimeout(200);
        assertEquals(1, timeoutCallbacks(d -> {
            throw new IllegalStateException("thrown by the test");
        }));
        assertEquals(1, tcapStack.getCounters().getSent(0x67));
        assertEquals(1, tcapStack.getCounters().getDialogTimeouts());
    }

    /** The peer has not answered the TC-BEGIN, so there is no transaction to abort. */
    @Test
    public void initialSentUserAbortOnTimeout() throws Exception {
        tcapStack.setDialogIdleTimeout(200);
        TcapCounters c = tcapStack.getCounters();
        DialogPrimitiveFactory factory = tcapStack.getProvider().getDialogPrimitiveFactory();
        AtomicInteger timeouts = new AtomicInteger();
        runDialog(() -> {
            DialogImpl d = newDialog();
            d.send(factory.createBegin(d));
        }, (method, arg) -> {
            if (method.equals("onDialogTimeout")) {
                timeouts.incrementAndGet();
                ((Dialog) arg).send(factory.createUAbort((Dialog) arg));
            }
        });
        assertEquals(1, timeouts.get());
        assertEquals(1, c.getUserAbortsSent());
        assertEquals(0, c.getSent(0x67));
        assertEquals(0, c.getDialogTimeouts());
    }

    /** 10 ms less than the timeout is accepted, the two times are not taken at the same points as the timer's. */
    private static void assertIdleTime(long expectedMs, AtomicLong from, AtomicLong to) {
        long ms = (to.get() - from.get()) / 1000000;
        assertTrue("timed out after " + ms + " ms", ms >= expectedMs - 10);
    }

    private interface TimeoutAction {
        void run(Dialog dialog) throws Exception;
    }

    /** One incoming dialog; how often onDialogTimeout was called for it. */
    private int timeoutCallbacks(TimeoutAction action) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        runDialog(() -> sendRaw(RAW_BEGIN), (method, arg) -> {
            if (method.equals("onDialogTimeout")) {
                calls.incrementAndGet();
                action.run((Dialog) arg);
            }
        });
        return calls.get();
    }

    private interface Start {
        void run() throws Exception;
    }

    /** Runs one dialog until it is released, then gives a leftover idle timer the time to show itself. */
    private void runDialog(Start start, Callback callback) throws Exception {
        AtomicInteger releases = new AtomicInteger();
        TCListener listener = listener((method, arg) -> {
            if (method.equals("onDialogReleased"))
                releases.incrementAndGet();
            callback.called(method, arg);
        });
        tcapStack.getProvider().addTCListener(listener);
        try {
            start.run();
            waitUntil("release", () -> releases.get() > 0);
            Thread.sleep(300);
        } finally {
            tcapStack.getProvider().removeTCListener(listener);
        }
        assertEquals(1, releases.get());
        assertEquals(0, tcapStack.getProvider().getCurrentDialogsCount());
    }

    private interface Callback {
        void called(String method, Object arg) throws Exception;
    }

    private static TCListener listener(Callback callback) {
        return (TCListener) Proxy.newProxyInstance(DialogIdleTimerTest.class.getClassLoader(), new Class[] { TCListener.class },
                (proxy, method, args) -> {
                    if (method.getName().equals("equals"))
                        return proxy == args[0];
                    if (method.getName().equals("hashCode"))
                        return 1;
                    callback.called(method.getName(), args == null ? null : args[0]);
                    return null;
                });
    }
}
