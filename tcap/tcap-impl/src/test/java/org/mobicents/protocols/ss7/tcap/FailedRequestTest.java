package org.mobicents.protocols.ss7.tcap;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** What is left of a dialog, its components and its invokes when a request fails. */
public class FailedRequestTest extends DialogHarness {

    private static final int TIMER_MS = 200;

    @Test
    public void requestsBeforeAnswerFailAndDialogGoesOn() throws Exception {
        DialogImpl dialog = newDialog();
        sendBegin(dialog);
        expectFailure(() -> sendContinue(dialog));
        expectFailure(() -> sendEnd(dialog));
        settle();
        assertOutcome("no answer yet", "|");

        sendRaw(message(0x65, dialog));
        waitUntil("answer", () -> events.contains("CONTINUE"));
        sendEnd(dialog);
        settle();
        assertOutcome("answered", "CONTINUE RELEASED | END");
    }

    @Test
    public void failedBeginReleasesDialogAndItsInvokes() throws Exception {
        DialogImpl dialog = newDialog();
        dialog.sendComponent(invoke(1, TIMER_MS));
        linkDown = true;
        expectFailure(() -> sendBegin(dialog));
        Thread.sleep(TIMER_MS); // the invoke must not time out any more
        settle();
        assertOutcome("begin failed", "RELEASED |");
    }

    @Test
    public void failedContinueKeepsDialogOpen() throws Exception {
        DialogImpl dialog = activeDialog();
        linkDown = true;
        expectFailure(() -> sendContinue(dialog));
        linkDown = false;
        settle();
        assertOutcome("continue failed", "|");

        sendContinue(dialog);
        sendRaw(message(0x64, dialog));
        waitUntil("end", () -> events.contains("RELEASED"));
        settle();
        assertOutcome("link is back", "END RELEASED | CONTINUE/0");
    }

    @Test
    public void failedEndOrAbortReleasesDialog() throws Exception {
        DialogImpl ended = activeDialog();
        linkDown = true;
        expectFailure(() -> sendEnd(ended));
        settle();
        assertOutcome("end failed", "RELEASED |");

        events.clear();
        linkDown = false;
        DialogImpl aborted = activeDialog();
        linkDown = true;
        expectFailure(() -> userAbort(aborted));
        settle();
        assertOutcome("abort failed", "RELEASED |");
    }

    /** The peer must not get the components of a failed request with the next one. */
    @Test
    public void componentsOfFailedRequestAreNotSentLater() throws Exception {
        DialogImpl dialog = activeDialog();
        dialog.sendComponent(invoke(1, 60000));
        linkDown = true;
        expectFailure(() -> sendContinue(dialog));
        linkDown = false;
        dialog.sendComponent(invoke(2, 60000));
        sendContinue(dialog);
        settle();
        assertOutcome("continue after a failed one", "| CONTINUE/1");
    }

    @Test
    public void componentsRefusedBeforeAnswerAreNotSentLater() throws Exception {
        DialogImpl dialog = newDialog();
        sendBegin(dialog);
        dialog.sendComponent(invoke(1, 60000));
        expectFailure(() -> sendContinue(dialog));
        dialog.sendComponent(invoke(1, 60000));
        expectFailure(() -> sendEnd(dialog));
        sendRaw(message(0x65, dialog));
        waitUntil("answer", () -> events.contains("CONTINUE"));
        dialog.sendComponent(invoke(2, 60000));
        sendContinue(dialog);
        settle();
        assertOutcome("continue after a refused one", "CONTINUE | CONTINUE/1");
    }

    /** The TC user learns from its invoke that the request was lost, as if the network had lost it. */
    @Test
    public void invokeOfFailedContinueTimesOut() throws Exception {
        DialogImpl dialog = activeDialog();
        dialog.sendComponent(invoke(1, TIMER_MS));
        linkDown = true;
        expectFailure(() -> sendContinue(dialog));
        linkDown = false;
        waitUntil("release", () -> events.contains("RELEASED"));
        settle();
        assertOutcome("continue failed", "LCANCEL RELEASED | ABORT");
    }

    @Test
    public void invokeRefusedBeforeAnswerDoesNotTimeOut() throws Exception {
        DialogImpl dialog = newDialog();
        sendBegin(dialog);
        dialog.sendComponent(invoke(1, TIMER_MS));
        expectFailure(() -> sendContinue(dialog));
        Thread.sleep(TIMER_MS);
        settle();
        assertOutcome("continue refused", "|");
    }

    /** More often than there are invoke ids. */
    @Test
    public void invokeThatWasNotSentGivesItsIdBack() throws Exception {
        DialogImpl dialog = newDialog();
        sendBegin(dialog);
        for (int i = 0; i < 300; i++) {
            dialog.sendComponent(invoke(dialog.getNewInvokeId(), 0));
            expectFailure(() -> sendContinue(dialog));

            Integer id = dialog.getNewInvokeId();
            dialog.sendComponent(invoke(id, 0));
            assertTrue(dialog.cancelInvocation(id));
        }
    }

    /** A TC user that ends the dialog when a request fails hears nothing more of its invokes. */
    @Test
    public void abortAfterFailedContinueEndsItsInvokes() throws Exception {
        DialogImpl dialog = activeDialog();
        dialog.sendComponent(invoke(1, TIMER_MS));
        linkDown = true;
        expectFailure(() -> sendContinue(dialog));
        linkDown = false;
        userAbort(dialog);
        Thread.sleep(TIMER_MS);
        settle();
        assertOutcome("abort after a failed continue", "RELEASED | ABORT");
    }
}
