package org.mobicents.protocols.ss7.tcap;

import static org.junit.Assert.assertEquals;

import java.lang.reflect.Proxy;

import org.junit.Test;
import org.mobicents.protocols.ss7.tcap.api.TCListener;

/** How a dialog ends when a message comes back, an invoke times out or the TC user throws an exception. */
public class DialogScenarioTest extends DialogHarness {

    private static final int TIMER_MS = 200;

    @Test
    public void noticeForBeginEndsDialogWithoutAbort() throws Exception {
        sccpProvider1.deregisterSccpListener(10);
        DialogImpl dialog = newDialog();
        sendBegin(dialog);
        waitUntil("notice", () -> events.contains("NOTICE"));
        settle();
        assertOutcome("begin came back", "NOTICE RELEASED |");
        assertEquals(0, tcapStack.getCounters().getSent(0x67));
    }

    @Test
    public void noticeForContinueAbortsDialogOnce() throws Exception {
        DialogImpl dialog = activeDialog();
        sccpProvider1.deregisterSccpListener(10);
        sendContinue(dialog);
        waitUntil("notice", () -> events.contains("NOTICE"));
        settle();
        assertOutcome("continue came back", "NOTICE RELEASED |");
        assertEquals(1, tcapStack.getCounters().getSent(0x67)); // to a closed SSN, so the peer does not see it
    }

    @Test
    public void invokeTimeoutBeforeAnswerSendsNothing() throws Exception {
        DialogImpl dialog = newDialog();
        dialog.sendComponent(invoke(1, TIMER_MS));
        sendBegin(dialog);
        waitUntil("release", () -> events.contains("RELEASED"));
        settle();
        assertOutcome("invoke timeout", "LCANCEL RELEASED |");
    }

    @Test
    public void invokeTimeoutInActiveDialogAbortsOnce() throws Exception {
        DialogImpl dialog = activeDialog();
        dialog.sendComponent(invoke(1, TIMER_MS));
        sendContinue(dialog);
        waitUntil("release", () -> events.contains("RELEASED"));
        settle();
        assertOutcome("invoke timeout", "LCANCEL RELEASED | CONTINUE/1 ABORT");
    }

    /** The abort on the first timeout ends the other invokes too, even one that runs out at the same moment. */
    @Test
    public void onlyTheFirstOfSeveralInvokesTimesOut() throws Exception {
        DialogImpl dialog = activeDialog();
        dialog.sendComponent(invoke(1, TIMER_MS));
        dialog.sendComponent(invoke(2, TIMER_MS));
        dialog.sendComponent(invoke(3, TIMER_MS + 50));
        sendContinue(dialog);
        waitUntil("release", () -> events.contains("RELEASED"));
        settle();
        assertOutcome("three invokes", "LCANCEL RELEASED | CONTINUE/3 ABORT");
    }

    /** The end of a dialog does not depend on the TC user; one that fails in onTCBegin or onTCContinue leaves it open. */
    @Test
    public void exceptionOfTheUserDoesNotLeakTheDialog() throws Exception {
        tcapStack.getProvider().addTCListener((TCListener) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class[] { TCListener.class }, (proxy, method, args) -> {
                    if (method.getName().startsWith("onTC"))
                        throw new IllegalStateException("thrown by the test");
                    return method.getName().equals("equals") ? (Object) (proxy == args[0])
                            : method.getName().equals("hashCode") ? (Object) 2 : null;
                }));
        for (int tag : new int[] { 0x64, 0x67 }) {
            DialogImpl dialog = activeDialog();
            sendRaw(message(tag, dialog));
            waitUntil("release", () -> events.contains("RELEASED"));
            assertOutcome("end of the peer", (tag == 0x64 ? "END" : "UABORT") + " RELEASED |");
            events.clear();
        }

        tcapStack.setDialogIdleTimeout(TIMER_MS);
        activeDialog();
        waitUntil("abort", () -> events.contains("RELEASED") && !wire.isEmpty());
        assertOutcome("continue of the peer", "TIMEOUT PABORT RELEASED | ABORT");

        events.clear();
        wire.clear();
        sendRaw(new byte[] { 0x62, 6, 0x48, 4, 0, 0, 0, 0x2A });
        waitUntil("abort", () -> events.contains("RELEASED") && !wire.isEmpty());
        assertOutcome("begin of the peer", "BEGIN TIMEOUT PABORT RELEASED | ABORT");
    }
}
