package org.mobicents.protocols.ss7.tcap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.BooleanSupplier;

import org.junit.After;
import org.junit.Before;
import org.mobicents.protocols.asn.AsnInputStream;
import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.mtp.Mtp3TransferPrimitive;
import org.mobicents.protocols.ss7.sccp.SccpListener;
import org.mobicents.protocols.ss7.sccp.impl.Mtp3UserPartImpl;
import org.mobicents.protocols.ss7.sccp.impl.SccpHarness;
import org.mobicents.protocols.ss7.sccp.message.SccpDataMessage;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;
import org.mobicents.protocols.ss7.tcap.api.DialogPrimitiveFactory;
import org.mobicents.protocols.ss7.tcap.api.TCAPSendException;
import org.mobicents.protocols.ss7.tcap.api.TCListener;
import org.mobicents.protocols.ss7.tcap.api.tc.component.InvokeClass;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.Dialog;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.TRPseudoState;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCBeginIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCBeginRequest;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCContinueIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCContinueRequest;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCEndIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCEndRequest;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCNoticeIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TerminationType;
import org.mobicents.protocols.ss7.tcap.asn.InvokeImpl;
import org.mobicents.protocols.ss7.tcap.asn.TcapFactory;
import org.mobicents.protocols.ss7.tcap.asn.comp.OperationCode;

/**
 * A TCAP stack whose peer is a plain SCCP user, so a test writes the messages of the peer itself.
 * <p>
 * The TC user aborts the dialog on an invoke timeout and on a notice; one the peer has not answered it ends with
 * release().
 * <p>
 * An outcome is what the TC user sees, in order, then what the peer receives: "LCANCEL RELEASED | ABORT".
 */
public abstract class DialogHarness extends SccpHarness {

    protected SccpAddress tcapAddress;
    protected SccpAddress rawAddress;
    protected TCAPStackImpl tcapStack;
    protected final List<String> events = Collections.synchronizedList(new ArrayList<>());
    protected final List<String> wire = Collections.synchronizedList(new ArrayList<>());
    protected final BlockingQueue<Dialog> begun = new LinkedBlockingQueue<>();
    protected volatile boolean linkDown;

    protected DialogHarness() {
        this.mtp3UserPart2 = new Mtp3UserPartImpl() {
            @Override
            public void sendMessage(Mtp3TransferPrimitive msg) throws IOException {
                if (linkDown)
                    throw new IOException("link down");
                super.sendMessage(msg);
            }
        };
        this.mtp3UserPart1.setOtherPart(this.mtp3UserPart2);
        this.mtp3UserPart2.setOtherPart(this.mtp3UserPart1);
    }

    @Before
    public void setUp() throws Exception {
        this.sccpStack1Name = "DialogHarnessSccpStack1";
        this.sccpStack2Name = "DialogHarnessSccpStack2";
        super.setUp();
        resource2.addRemoteSsn(2, getStack1PC(), 10, 0, false);

        tcapAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 2, null, 8);
        rawAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 1, null, 10);

        tcapStack = new TCAPStackImpl(sccpProvider2, 8);
        tcapStack.start();
        tcapStack.setInvokeTimeout(0);
        tcapStack.getProvider().addTCListener(tcUser());
        sccpProvider1.registerSccpListener(10, new SccpListener() {
            public void onMessage(SccpDataMessage message) {
                byte[] data = message.getData();
                if (data[0] == 0x64)
                    wire.add("END");
                else if (data[0] == 0x65)
                    wire.add("CONTINUE/" + components(data));
                else if (data[0] == 0x67) // a P-Abort cause follows the 4 octet DTID
                    wire.add(data.length > 8 && data[8] == 0x4A ? "P-ABORT-" + data[10] : "ABORT");
            }
        });
    }

    @After
    public void tearDown() {
        sccpProvider1.deregisterSccpListener(10);
        tcapStack.stop();
        super.tearDown();
    }

    private static int components(byte[] message) {
        try {
            AsnInputStream ais = new AsnInputStream(message);
            ais.readTag();
            List<?> components = TcapFactory.createTCContinueMessage(ais).getComponent();
            return components == null ? 0 : components.size();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    protected void assertOutcome(String what, String expected) {
        assertEquals(what, expected, (String.join(" ", events) + " | " + String.join(" ", wire)).trim());
        assertEquals(what + ": open dialogs", events.contains("RELEASED") ? 0 : 1,
                tcapStack.getProvider().getCurrentDialogsCount());
    }

    protected void userAbort(DialogImpl dialog) throws TCAPSendException {
        dialog.getDialogLock().lock();
        try {
            DialogPrimitiveFactory factory = tcapStack.getProvider().getDialogPrimitiveFactory();
            if (dialog.getRemoteDialogId() == null)
                dialog.release();
            else
                dialog.send(factory.createUAbort(dialog));
        } finally {
            dialog.getDialogLock().unlock();
        }
    }

    private TCListener tcUser() {
        return (TCListener) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[] { TCListener.class },
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "equals":
                            return proxy == args[0];
                        case "hashCode":
                            return 1;
                        case "onTCBegin":
                            events.add("BEGIN");
                            begun.add(((TCBeginIndication) args[0]).getDialog());
                            break;
                        case "onTCContinue":
                            events.add("CONTINUE" + result(((TCContinueIndication) args[0]).getComponents()));
                            break;
                        case "onTCEnd":
                            events.add("END" + result(((TCEndIndication) args[0]).getComponents()));
                            break;
                        case "onTCUserAbort":
                            events.add("UABORT");
                            break;
                        case "onTCPAbort":
                            events.add("PABORT");
                            break;
                        case "onDialogReleased":
                            events.add("RELEASED");
                            break;
                        case "onDialogTimeout":
                            events.add("TIMEOUT");
                            break;
                        case "onTCNotice":
                            events.add("NOTICE");
                            userAbort((DialogImpl) ((TCNoticeIndication) args[0]).getDialog());
                            break;
                        case "onInvokeTimeout":
                            events.add("LCANCEL");
                            userAbort((DialogImpl) ((InvokeImpl) args[0]).getDialog());
                            break;
                        default:
                            events.add(method.getName());
                    }
                    return null;
                });
    }

    private static String result(List<?> components) {
        return components == null || components.isEmpty() ? "" : "+RESULT";
    }

    protected InvokeImpl invoke(int invokeId, long timeout) {
        InvokeImpl invoke = (InvokeImpl) tcapStack.getProvider().getComponentPrimitiveFactory()
                .createTCInvokeRequest(InvokeClass.Class1);
        OperationCode code = tcapStack.getProvider().getComponentPrimitiveFactory().createOperationCode();
        code.setLocalOperationCode(12L);
        invoke.setOperationCode(code);
        invoke.setInvokeId(invokeId);
        invoke.setTimeout(timeout);
        return invoke;
    }

    /** A message of the peer; its transaction id 0000002A only goes into a TC-CONTINUE. */
    protected static byte[] message(int tag, DialogImpl dialog, byte... components) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        if (tag == 0x65)
            body.write(new byte[] { 0x48, 4, 0, 0, 0, 0x2A }, 0, 6);
        int id = dialog.getLocalDialogId().intValue();
        body.write(new byte[] { 0x49, 4, (byte) (id >> 24), (byte) (id >> 16), (byte) (id >> 8), (byte) id }, 0, 6);
        body.write(components, 0, components.length);
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        message.write(tag);
        message.write(body.size());
        message.write(body.toByteArray(), 0, body.size());
        return message.toByteArray();
    }

    protected void sendRaw(byte[] data) throws Exception {
        sccpProvider1.send(sccpProvider1.getMessageFactory().createDataMessageClass1(tcapAddress, rawAddress, data, 5, 10,
                false, null, null));
    }

    protected static void waitUntil(String what, BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + 5000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < end)
            Thread.sleep(5);
        assertTrue(what, condition.getAsBoolean());
    }

    protected interface Request {
        void send() throws TCAPSendException;
    }

    protected static void expectFailure(Request request) {
        try {
            request.send();
        } catch (TCAPSendException expected) {
            return;
        }
        throw new AssertionError("the request must fail");
    }

    protected DialogImpl newDialog() throws Exception {
        return (DialogImpl) tcapStack.getProvider().getNewDialog(tcapAddress, rawAddress);
    }

    protected DialogImpl activeDialog() throws Exception {
        DialogImpl dialog = newDialog();
        sendBegin(dialog);
        sendRaw(message(0x65, dialog));
        waitUntil("active", () -> dialog.getState() == TRPseudoState.Active);
        waitUntil("answer", () -> events.contains("CONTINUE"));
        events.clear();
        return dialog;
    }

    protected DialogPrimitiveFactory requests() {
        return tcapStack.getProvider().getDialogPrimitiveFactory();
    }

    protected void sendBegin(DialogImpl dialog) throws TCAPSendException {
        TCBeginRequest begin = requests().createBegin(dialog);
        begin.setReturnMessageOnError(true);
        dialog.send(begin);
    }

    protected void sendContinue(DialogImpl dialog) throws TCAPSendException {
        TCContinueRequest request = requests().createContinue(dialog);
        request.setReturnMessageOnError(true);
        dialog.send(request);
    }

    protected void sendEnd(DialogImpl dialog) throws TCAPSendException {
        TCEndRequest end = requests().createEnd(dialog);
        end.setTermination(TerminationType.Basic);
        dialog.send(end);
    }

    /** For the peer to receive, and for anything that should not follow. */
    protected static void settle() throws InterruptedException {
        Thread.sleep(150);
    }
}
