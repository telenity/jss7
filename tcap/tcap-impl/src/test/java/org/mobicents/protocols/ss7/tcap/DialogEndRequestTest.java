package org.mobicents.protocols.ss7.tcap;

import static org.junit.Assert.assertEquals;

import org.junit.Test;
import org.mobicents.protocols.ss7.tcap.api.TCAPSendException;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.TRPseudoState;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCEndRequest;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TerminationType;

/** TC-END requests: the prearranged end, and one without a termination type. */
public class DialogEndRequestTest extends DialogHarness {

    @Test
    public void prearrangedEndReleasesDialogWithoutMessage() throws Exception {
        for (TRPseudoState state : new TRPseudoState[] { TRPseudoState.InitialSent, TRPseudoState.InitialReceived,
                TRPseudoState.Active }) {
            DialogImpl dialog = newDialog();
            sendBegin(dialog);
            if (state != TRPseudoState.InitialSent) {
                dialog.setRemoteTransactionId(new byte[] { 0, 0, 0, 0x2A });
                dialog.setState(state);
            }
            sendPrearrangedEnd(dialog);
            settle();
            assertOutcome(state.toString(), "RELEASED |");

            expectFailure(() -> sendPrearrangedEnd(dialog)); // it is over
            events.clear();
        }
        DialogImpl idle = newDialog();
        expectFailure(() -> sendPrearrangedEnd(idle)); // nothing was sent yet
    }

    @Test
    public void endWithoutTerminationTypeIsRefused() throws Exception {
        DialogImpl unanswered = newDialog();
        sendBegin(unanswered);
        expectFailure(() -> unanswered.send(requests().createEnd(unanswered)));
        assertEquals(TRPseudoState.InitialSent, unanswered.getState());
        unanswered.release();
        events.clear();

        DialogImpl dialog = activeDialog();
        expectFailure(() -> dialog.send(requests().createEnd(dialog)));
        settle();
        assertOutcome("no termination type", "|");
    }

    private void sendPrearrangedEnd(DialogImpl dialog) throws TCAPSendException {
        TCEndRequest end = requests().createEnd(dialog);
        end.setTermination(TerminationType.PreArranged);
        dialog.send(end);
    }
}
