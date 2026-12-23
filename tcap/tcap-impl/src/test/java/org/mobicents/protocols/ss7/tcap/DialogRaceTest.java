package org.mobicents.protocols.ss7.tcap;

import static org.junit.Assert.assertEquals;

import java.lang.reflect.Proxy;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.Test;
import org.mobicents.protocols.ss7.sccp.impl.parameter.ReturnCauseImpl;
import org.mobicents.protocols.ss7.sccp.message.SccpNoticeMessage;
import org.mobicents.protocols.ss7.sccp.parameter.ReturnCause;
import org.mobicents.protocols.ss7.sccp.parameter.ReturnCauseValue;
import org.mobicents.protocols.ss7.tcap.api.TCAPSendException;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.TRPseudoState;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCEndRequest;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TerminationType;

/**
 * Two things happen to one dialog at the same time: a request of the TC user, a message of the peer, a timer. The test
 * holds the dialog lock until both wait for it, so the first one goes first (the lock
 * is not fair, but nobody else competes for it), and every pair runs in both orders.
 */
public class DialogRaceTest extends DialogHarness {

    private static final int TIMER_MS = 300;

    private enum Step {
        USER_CONTINUE, USER_END, USER_ABORT, PEER_CONTINUE, PEER_RESULT, PEER_END, PEER_END_RESULT, PEER_ABORT, NOTICE, IDLE_TIMER, INVOKE_TIMER
    }

    @Test
    public void userEndAndPeerAbort() throws Exception {
        for (TRPseudoState state : new TRPseudoState[] { TRPseudoState.Active, TRPseudoState.InitialReceived }) {
            race(state, Step.USER_END, Step.PEER_ABORT, "RELEASED | END");
            race(state, Step.PEER_ABORT, Step.USER_END, "UABORT RELEASED SEND-FAILED |");
        }
    }

    @Test
    public void userEndAndPeerEnd() throws Exception {
        race(TRPseudoState.Active, Step.USER_END, Step.PEER_END, "RELEASED | END");
        race(TRPseudoState.Active, Step.PEER_END, Step.USER_END, "END RELEASED SEND-FAILED |");
    }

    @Test
    public void userAbortAndPeerEndOrAbort() throws Exception {
        race(TRPseudoState.Active, Step.USER_ABORT, Step.PEER_END, "RELEASED | ABORT");
        race(TRPseudoState.Active, Step.USER_ABORT, Step.PEER_ABORT, "RELEASED | ABORT");
        race(TRPseudoState.Active, Step.PEER_END, Step.USER_ABORT, "END RELEASED |");
        race(TRPseudoState.Active, Step.PEER_ABORT, Step.USER_ABORT, "UABORT RELEASED |");
    }

    /** The peer has a dialog that only its answer names: it must be told that ours is gone. */
    @Test
    public void unansweredDialogEndsAndPeerContinues() throws Exception {
        race(TRPseudoState.InitialSent, Step.USER_ABORT, Step.PEER_CONTINUE, "RELEASED | P-ABORT-1");
        race(TRPseudoState.InitialSent, Step.IDLE_TIMER, Step.PEER_CONTINUE, "TIMEOUT PABORT RELEASED | P-ABORT-1");
        race(TRPseudoState.InitialSent, Step.INVOKE_TIMER, Step.PEER_CONTINUE, "LCANCEL RELEASED | P-ABORT-1");

        race(TRPseudoState.InitialSent, Step.PEER_CONTINUE, Step.USER_ABORT, "CONTINUE RELEASED | ABORT");
        race(TRPseudoState.InitialSent, Step.PEER_CONTINUE, Step.IDLE_TIMER, "CONTINUE |");
        race(TRPseudoState.InitialSent, Step.PEER_CONTINUE, Step.INVOKE_TIMER, "CONTINUE LCANCEL RELEASED | ABORT");
    }

    @Test
    public void unansweredDialogEndsAndPeerEndsOrAborts() throws Exception {
        for (Step peer : new Step[] { Step.PEER_END, Step.PEER_ABORT }) {
            String seen = peer == Step.PEER_END ? "END" : "UABORT";
            race(TRPseudoState.InitialSent, Step.USER_ABORT, peer, "RELEASED |");
            race(TRPseudoState.InitialSent, Step.IDLE_TIMER, peer, "TIMEOUT PABORT RELEASED |");
            race(TRPseudoState.InitialSent, Step.INVOKE_TIMER, peer, "LCANCEL RELEASED |");

            race(TRPseudoState.InitialSent, peer, Step.USER_ABORT, seen + " RELEASED |");
            race(TRPseudoState.InitialSent, peer, Step.IDLE_TIMER, seen + " RELEASED |");
            race(TRPseudoState.InitialSent, peer, Step.INVOKE_TIMER, seen + " RELEASED |");
        }
    }

    @Test
    public void idleTimerAndPeer() throws Exception {
        for (Step peer : new Step[] { Step.PEER_CONTINUE, Step.PEER_END, Step.PEER_ABORT })
            race(TRPseudoState.Active, Step.IDLE_TIMER, peer, "TIMEOUT PABORT RELEASED | ABORT");
        race(TRPseudoState.Active, Step.PEER_CONTINUE, Step.IDLE_TIMER, "CONTINUE |");
        race(TRPseudoState.Active, Step.PEER_END, Step.IDLE_TIMER, "END RELEASED |");
        race(TRPseudoState.Active, Step.PEER_ABORT, Step.IDLE_TIMER, "UABORT RELEASED |");
    }

    @Test
    public void idleTimerAndUserAbort() throws Exception {
        race(TRPseudoState.Active, Step.IDLE_TIMER, Step.USER_ABORT, "TIMEOUT PABORT RELEASED | ABORT");
        race(TRPseudoState.Active, Step.USER_ABORT, Step.IDLE_TIMER, "RELEASED | ABORT");
    }

    /** The TC user gets the result or the cancel of its invoke, never both. */
    @Test
    public void invokeTimerAndResult() throws Exception {
        race(TRPseudoState.Active, Step.INVOKE_TIMER, Step.PEER_RESULT, "LCANCEL RELEASED | ABORT");
        race(TRPseudoState.Active, Step.INVOKE_TIMER, Step.PEER_END_RESULT, "LCANCEL RELEASED | ABORT");
        race(TRPseudoState.InitialSent, Step.INVOKE_TIMER, Step.PEER_END_RESULT, "LCANCEL RELEASED |");

        race(TRPseudoState.Active, Step.PEER_RESULT, Step.INVOKE_TIMER, "CONTINUE+RESULT |");
        race(TRPseudoState.Active, Step.PEER_END_RESULT, Step.INVOKE_TIMER, "END+RESULT RELEASED |");
        race(TRPseudoState.InitialSent, Step.PEER_END_RESULT, Step.INVOKE_TIMER, "END+RESULT RELEASED |");
    }

    @Test
    public void invokeTimerAndIdleTimer() throws Exception {
        race(TRPseudoState.InitialSent, Step.IDLE_TIMER, Step.INVOKE_TIMER, "TIMEOUT PABORT RELEASED |");
        race(TRPseudoState.InitialSent, Step.INVOKE_TIMER, Step.IDLE_TIMER, "LCANCEL RELEASED |");
        race(TRPseudoState.Active, Step.IDLE_TIMER, Step.INVOKE_TIMER, "TIMEOUT PABORT RELEASED | ABORT");
        race(TRPseudoState.Active, Step.INVOKE_TIMER, Step.IDLE_TIMER, "LCANCEL RELEASED | ABORT");
    }

    @Test
    public void userContinueAndPeerContinue() throws Exception {
        race(TRPseudoState.Active, Step.USER_CONTINUE, Step.PEER_CONTINUE, "CONTINUE | CONTINUE/0");
        race(TRPseudoState.Active, Step.PEER_CONTINUE, Step.USER_CONTINUE, "CONTINUE | CONTINUE/0");
    }

    @Test
    public void userContinueAndPeerEndOrAbort() throws Exception {
        race(TRPseudoState.Active, Step.USER_CONTINUE, Step.PEER_END, "END RELEASED | CONTINUE/0");
        race(TRPseudoState.Active, Step.PEER_END, Step.USER_CONTINUE, "END RELEASED SEND-FAILED |");
        for (TRPseudoState state : new TRPseudoState[] { TRPseudoState.Active, TRPseudoState.InitialReceived }) {
            race(state, Step.USER_CONTINUE, Step.PEER_ABORT, "UABORT RELEASED | CONTINUE/0");
            race(state, Step.PEER_ABORT, Step.USER_CONTINUE, "UABORT RELEASED SEND-FAILED |");
        }
    }

    @Test
    public void noticeThenAnythingElse() throws Exception {
        race(TRPseudoState.InitialSent, Step.NOTICE, Step.PEER_CONTINUE, "NOTICE RELEASED | P-ABORT-1");
        race(TRPseudoState.InitialSent, Step.NOTICE, Step.PEER_END, "NOTICE RELEASED |");
        race(TRPseudoState.InitialSent, Step.NOTICE, Step.IDLE_TIMER, "NOTICE RELEASED |");
        race(TRPseudoState.InitialSent, Step.NOTICE, Step.INVOKE_TIMER, "NOTICE RELEASED |");
        race(TRPseudoState.Active, Step.NOTICE, Step.USER_CONTINUE, "NOTICE RELEASED SEND-FAILED | ABORT");
        race(TRPseudoState.Active, Step.NOTICE, Step.USER_END, "NOTICE RELEASED SEND-FAILED | ABORT");
        race(TRPseudoState.Active, Step.NOTICE, Step.PEER_END, "NOTICE RELEASED | ABORT");
    }

    /** A dialog that is over gets no notice. */
    @Test
    public void noticeAfterTheEnd() throws Exception {
        race(TRPseudoState.InitialSent, Step.PEER_END, Step.NOTICE, "END RELEASED |");
        race(TRPseudoState.InitialSent, Step.USER_ABORT, Step.NOTICE, "RELEASED |");
        race(TRPseudoState.InitialSent, Step.IDLE_TIMER, Step.NOTICE, "TIMEOUT PABORT RELEASED |");
        race(TRPseudoState.InitialSent, Step.INVOKE_TIMER, Step.NOTICE, "LCANCEL RELEASED |");
        race(TRPseudoState.Active, Step.USER_END, Step.NOTICE, "RELEASED | END");
        race(TRPseudoState.Active, Step.PEER_ABORT, Step.NOTICE, "UABORT RELEASED |");
    }

    /** The id of a dialog is in use again while a message of the peer still waits for the old dialog. */
    @Test
    public void waitingMessageDoesNotReachTheNextDialogWithTheSameId() throws Exception {
        tcapStack.stop();
        tcapStack.setMaxDialogs(1);
        tcapStack.setDialogIdRangeStart(1);
        tcapStack.setDialogIdRangeEnd(3);
        tcapStack.start();
        TCAPProviderImpl provider = (TCAPProviderImpl) tcapStack.getProvider();
        for (Step peer : new Step[] { Step.PEER_CONTINUE, Step.PEER_END, Step.PEER_ABORT, Step.NOTICE }) {
            DialogImpl old = (DialogImpl) provider.getNewDialog(tcapAddress, rawAddress);
            old.send(provider.getDialogPrimitiveFactory().createBegin(old));
            ReentrantLock lock = old.getDialogLock();
            DialogImpl next;
            lock.lock();
            try {
                start(old, peer);
                waitUntil(peer + " waits", () -> lock.getQueueLength() == 1);
                old.release();
                next = (DialogImpl) provider.getNewDialog(tcapAddress, rawAddress);
                while (!next.getLocalDialogId().equals(old.getLocalDialogId())) { // the other ids come first
                    next.release();
                    next = (DialogImpl) provider.getNewDialog(tcapAddress, rawAddress);
                }
                next.send(provider.getDialogPrimitiveFactory().createBegin(next));
                events.clear();
            } finally {
                lock.unlock();
            }
            Thread.sleep(100);
            assertEquals(old.getLocalDialogId(), next.getLocalDialogId());
            assertEquals(peer.toString(), TRPseudoState.InitialSent, next.getState());
            assertEquals(peer.toString(), "", String.join(" ", events));
            next.release();
        }
    }

    private void race(TRPseudoState state, Step first, Step second, String expected) throws Exception {
        String name = state + ": " + first + ", " + second;
        events.clear();
        wire.clear();
        tcapStack.setDialogIdleTimeout(timerDelay(Step.IDLE_TIMER, first, second));
        DialogImpl dialog = (DialogImpl) tcapStack.getProvider().getNewDialog(tcapAddress, rawAddress);
        ReentrantLock lock = dialog.getDialogLock();
        lock.lock();
        try {
            if (state != TRPseudoState.InitialReceived) {
                dialog.sendComponent(invoke(1, timerDelay(Step.INVOKE_TIMER, first, second)));
                dialog.send(tcapStack.getProvider().getDialogPrimitiveFactory().createBegin(dialog));
            }
            if (state != TRPseudoState.InitialSent) {
                dialog.setRemoteTransactionId(new byte[] { 0, 0, 0, 0x2A });
                dialog.setState(state);
            }
            start(dialog, first);
            waitUntil(name + ": first waits", () -> lock.getQueueLength() == 1);
            start(dialog, second);
            waitUntil(name + ": second waits", () -> lock.getQueueLength() == 2);
        } finally {
            lock.unlock();
        }
        waitUntil(name + ": both done", () -> !lock.isLocked() && !lock.hasQueuedThreads());
        Thread.sleep(100); // for the peer to receive, and for anything that should not follow
        assertOutcome(name, expected);
        dialog.release();
    }

    /** The BEGIN of the dialog comes back as undeliverable. */
    private void notice(DialogImpl dialog) {
        byte[] begin = message(0x62, dialog);
        begin[2] = 0x48; // our id is the originating one here
        ReturnCause cause = new ReturnCauseImpl(ReturnCauseValue.MTP_FAILURE);
        SccpNoticeMessage notice = (SccpNoticeMessage) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class[] { SccpNoticeMessage.class }, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getData":
                            return begin;
                        case "getReturnCause":
                            return cause;
                        case "getCalledPartyAddress":
                            return tcapAddress;
                        case "getCallingPartyAddress":
                            return rawAddress;
                        default:
                            return null;
                    }
                });
        ((TCAPProviderImpl) tcapStack.getProvider()).onNotice(notice);
    }

    /** The timer of the first step runs out before the one of the second; one that takes no part stays away. */
    private static long timerDelay(Step timer, Step first, Step second) {
        return timer == first ? TIMER_MS : timer == second ? 2 * TIMER_MS : 60000;
    }

    private void start(DialogImpl dialog, Step step) {
        if (step == Step.IDLE_TIMER || step == Step.INVOKE_TIMER)
            return; // already running
        new Thread(() -> {
            try {
                run(dialog, step);
            } catch (TCAPSendException e) {
                events.add("SEND-FAILED");
            } catch (Exception e) {
                events.add(e.toString());
            }
        }, step.toString()).start();
    }

    private void run(DialogImpl dialog, Step step) throws Exception {
        byte[] result = { 0x6C, 0x05, (byte) 0xA2, 0x03, 0x02, 0x01, 0x01 }; // invoke id 1
        switch (step) {
            case USER_END:
                dialog.getDialogLock().lock();
                try {
                    TCEndRequest end = tcapStack.getProvider().getDialogPrimitiveFactory().createEnd(dialog);
                    end.setTermination(TerminationType.Basic);
                    dialog.send(end);
                } finally {
                    dialog.getDialogLock().unlock();
                }
                break;
            case USER_CONTINUE:
                dialog.send(tcapStack.getProvider().getDialogPrimitiveFactory().createContinue(dialog));
                break;
            case USER_ABORT:
                userAbort(dialog);
                break;
            case PEER_CONTINUE:
                sendRaw(message(0x65, dialog));
                break;
            case PEER_RESULT:
                sendRaw(message(0x65, dialog, result));
                break;
            case PEER_END:
                sendRaw(message(0x64, dialog));
                break;
            case PEER_END_RESULT:
                sendRaw(message(0x64, dialog, result));
                break;
            case NOTICE:
                notice(dialog);
                break;
            default:
                sendRaw(message(0x67, dialog)); // no cause, no dialogue portion: an abort of the user
        }
    }
}
