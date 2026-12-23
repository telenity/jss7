package org.mobicents.protocols.ss7.tcap;

import static org.junit.Assert.assertEquals;

import java.util.function.LongSupplier;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.sccp.SccpListener;
import org.mobicents.protocols.ss7.sccp.impl.SccpHarness;
import org.mobicents.protocols.ss7.sccp.message.SccpDataMessage;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;
import org.mobicents.protocols.ss7.tcap.api.tc.component.InvokeClass;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.TRPseudoState;
import org.mobicents.protocols.ss7.tcap.asn.InvokeImpl;
import org.mobicents.protocols.ss7.tcap.asn.comp.PAbortCauseType;

/** TCAP counters: a raw SCCP user (stack1 SSN 10) talks to a TCAP stack (stack2 SSN 8). */
public class TcapCountersTest extends SccpHarness {

    // TC-BEGIN, OTID 0000002A, one Invoke (invokeId 1, opcode 45), no dialogue portion
    private static final byte[] RAW_BEGIN = new byte[] { 0x62, 0x10, 0x48, 0x04, 0x00, 0x00, 0x00, 0x2A, 0x6C, 0x08,
            (byte) 0xA1, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x2D };
    // TC-CONTINUE, OTID 0000002B, DTID 7F7F7F7F that no dialog has
    private static final byte[] RAW_CONTINUE_UNKNOWN = new byte[] { 0x65, 0x0C, 0x48, 0x04, 0x00, 0x00, 0x00, 0x2B,
            0x49, 0x04, 0x7F, 0x7F, 0x7F, 0x7F };

    private SccpAddress tcapAddress;
    private SccpAddress rawAddress;
    private TCAPStackImpl tcapStack;

    @Before
    public void setUp() throws Exception {
        this.sccpStack1Name = "TcapCountersTestSccpStack1";
        this.sccpStack2Name = "TcapCountersTestSccpStack2";
        super.setUp();
        resource2.addRemoteSsn(2, getStack1PC(), 10, 0, false);

        tcapAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 2, null, 8);
        rawAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 1, null, 10);

        tcapStack = new TCAPStackImpl(sccpProvider2, 8);
        tcapStack.start();
        tcapStack.setInvokeTimeout(0);
        sccpProvider1.registerSccpListener(10, new SccpListener() {
            public void onMessage(SccpDataMessage message) {
            }
        });
    }

    @After
    public void tearDown() {
        sccpProvider1.deregisterSccpListener(10);
        tcapStack.stop();
        super.tearDown();
    }

    private static void waitFor(long expected, LongSupplier value) throws InterruptedException {
        long end = System.currentTimeMillis() + 5000;
        while (value.getAsLong() < expected && System.currentTimeMillis() < end)
            Thread.sleep(10);
        assertEquals(expected, value.getAsLong());
    }

    private void sendRaw(byte[] data) throws Exception {
        sccpProvider1.send(sccpProvider1.getMessageFactory().createDataMessageClass1(tcapAddress, rawAddress, data, 5, 10,
                false, null, null));
    }

    @Test
    public void idleDialogsCountAsDialogTimeouts() throws Exception {
        tcapStack.setDialogIdleTimeout(200);
        TcapCounters c = tcapStack.getCounters();
        for (int i = 0; i < 3; i++)
            sendRaw(RAW_BEGIN);

        waitFor(3, c::getDialogTimeouts);
        assertEquals(3, c.getReceived(0x62));
        assertEquals(0, c.getSent(0x62));
        waitFor(3, () -> c.getSent(0x67));
        assertEquals(0, c.getUserAbortsSent());
        for (PAbortCauseType cause : PAbortCauseType.values())
            assertEquals(0, c.getPAbortsSent(cause)); // the peer gets an ABORT with a dialogue portion instead
    }

    @Test
    public void continueForUnknownTransactionCountsPAbortSent() throws Exception {
        sendRaw(RAW_CONTINUE_UNKNOWN);

        waitFor(1, () -> tcapStack.getCounters().getPAbortsSent(PAbortCauseType.UnrecognizedTxID));
    }

    @Test
    public void abortsFromPeerCountByCause() throws Exception {
        TcapCounters c = tcapStack.getCounters();
        // P-Abort cause unrecognizedTransactionID (1)
        sendRaw(abort(openDialog(), 0x4A, 0x01, 0x01));
        waitFor(1, () -> c.getPAbortsReceived(PAbortCauseType.UnrecognizedTxID));
        // no P-Abort cause, dialogue portion ABRT with abort source dialogue-service-provider
        sendRaw(abort(openDialog(), 0x6B, 0x12, 0x28, 0x10, 0x06, 0x07, 0x00, 0x11, 0x86, 0x05, 0x01, 0x01, 0x01, 0xA0, 0x05,
                0x64, 0x03, 0x80, 0x01, 0x01));
        waitFor(1, () -> c.getPAbortsReceived(PAbortCauseType.AbnormalDialogue));
        assertEquals(0, c.getUserAbortsReceived());
        sendRaw(abort(openDialog())); // neither cause nor dialogue portion: the user of the peer
        waitFor(1, c::getUserAbortsReceived);
        assertEquals(3, c.getReceived(0x67));
    }

    @Test
    public void localUserAbortCountsWithAndWithoutMessage() throws Exception {
        TcapCounters c = tcapStack.getCounters();
        DialogImpl dialog = openDialog(); // no answer from the peer yet: released without an ABORT
        dialog.send(tcapStack.getProvider().getDialogPrimitiveFactory().createBegin(dialog));
        dialog.send(tcapStack.getProvider().getDialogPrimitiveFactory().createUAbort(dialog));
        assertEquals(1, c.getSent(0x62));
        assertEquals(1, c.getUserAbortsSent());
        assertEquals(0, c.getSent(0x67));

        dialog = openDialog();
        dialog.setRemoteTransactionId(new byte[] { 0, 0, 0, 0x2A });
        dialog.setState(TRPseudoState.Active);
        dialog.send(tcapStack.getProvider().getDialogPrimitiveFactory().createUAbort(dialog));
        assertEquals(2, c.getUserAbortsSent());
        assertEquals(1, c.getSent(0x67));
    }

    @Test
    public void onlyClass1InvokeTimeoutsCount() throws Exception {
        DialogImpl dialog = openDialog();
        for (InvokeClass invokeClass : new InvokeClass[] { InvokeClass.Class4, InvokeClass.Class1 }) {
            InvokeImpl invoke = (InvokeImpl) tcapStack.getProvider().getComponentPrimitiveFactory()
                    .createTCInvokeRequest(invokeClass);
            tcapStack.tcapProvider.operationTimedOut(invoke);
        }
        assertEquals(1, tcapStack.getCounters().getInvokeTimeouts());
        dialog.release();
    }

    private DialogImpl openDialog() throws Exception {
        return (DialogImpl) tcapStack.getProvider().getNewDialog(tcapAddress, rawAddress);
    }

    private static byte[] abort(DialogImpl dialog, int... rest) {
        byte[] b = new byte[8 + rest.length];
        b[0] = 0x67;
        b[1] = (byte) (6 + rest.length);
        b[2] = 0x49;
        b[3] = 4;
        java.nio.ByteBuffer.wrap(b).putInt(4, dialog.getLocalDialogId().intValue());
        for (int i = 0; i < rest.length; i++)
            b[8 + i] = (byte) rest[i];
        return b;
    }
}
