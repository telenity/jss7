package org.mobicents.protocols.ss7.tcap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.mobicents.protocols.asn.AsnInputStream;
import org.mobicents.protocols.ss7.mtp.Mtp3TransferPrimitive;
import org.mobicents.protocols.ss7.sccp.SccpListener;
import org.mobicents.protocols.ss7.sccp.impl.Mtp3UserPartImpl;
import org.mobicents.protocols.ss7.sccp.message.SccpDataMessage;
import org.mobicents.protocols.ss7.tcap.api.DialogPrimitiveFactory;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.Dialog;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCBeginRequest;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCContinueRequest;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCEndRequest;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCUserAbortRequest;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TerminationType;
import org.mobicents.protocols.ss7.tcap.asn.ApplicationContextName;
import org.mobicents.protocols.ss7.tcap.asn.DialogAPDU;
import org.mobicents.protocols.ss7.tcap.asn.DialogRequestAPDU;
import org.mobicents.protocols.ss7.tcap.asn.DialogResponseAPDU;
import org.mobicents.protocols.ss7.tcap.asn.DialogServiceUserType;
import org.mobicents.protocols.ss7.tcap.asn.TcapFactory;

/** What the settings of the stack change in the messages of a dialog. */
public class DialogSettingsTest extends DialogHarness {

    private static final long[] ACN = { 0, 4, 0, 0, 1, 0, 25, 3 };

    private final List<Integer> sentSls = Collections.synchronizedList(new ArrayList<>());

    public DialogSettingsTest() {
        this.mtp3UserPart2 = new Mtp3UserPartImpl() {
            @Override
            public void sendMessage(Mtp3TransferPrimitive msg) throws IOException {
                sentSls.add(msg.getSls());
                super.sendMessage(msg);
            }
        };
        this.mtp3UserPart1.setOtherPart(this.mtp3UserPart2);
        this.mtp3UserPart2.setOtherPart(this.mtp3UserPart1);
    }

    @Test
    public void protocolVersionIsSentUnlessSwitchedOff() throws Exception {
        BlockingQueue<byte[]> peer = new LinkedBlockingQueue<>();
        sccpProvider1.deregisterSccpListener(10);
        sccpProvider1.registerSccpListener(10, new SccpListener() {
            public void onMessage(SccpDataMessage message) {
                peer.add(message.getData());
            }
        });
        DialogPrimitiveFactory requests = tcapStack.getProvider().getDialogPrimitiveFactory();
        ApplicationContextName acn = requests.createApplicationContextName(ACN);

        for (boolean off : new boolean[] { false, true }) {
            tcapStack.setDoNotSendProtocolVersion(off);

            Dialog dialog = tcapStack.getProvider().getNewDialog(tcapAddress, rawAddress);
            TCBeginRequest begin = requests.createBegin(dialog);
            begin.setApplicationContextName(acn);
            dialog.send(begin);
            byte[] beginBytes = peer.poll(5, TimeUnit.SECONDS);
            assertVersion("AARQ", !off, beginBytes);
            dialog.release();

            Dialog continued = received(beginBytes);
            TCContinueRequest answer = requests.createContinue(continued);
            answer.setApplicationContextName(acn);
            continued.send(answer);
            assertVersion("AARE in CONTINUE", !off, peer.poll(5, TimeUnit.SECONDS));
            continued.release();

            Dialog ended = received(beginBytes);
            TCEndRequest end = requests.createEnd(ended);
            end.setApplicationContextName(acn);
            end.setTermination(TerminationType.Basic);
            ended.send(end);
            assertVersion("AARE in END", !off, peer.poll(5, TimeUnit.SECONDS));

            Dialog refused = received(beginBytes);
            TCUserAbortRequest abort = requests.createUAbort(refused);
            abort.setApplicationContextName(acn);
            abort.setDialogServiceUserType(DialogServiceUserType.AcnNotSupported);
            refused.send(abort);
            assertVersion("AARE in ABORT", !off, peer.poll(5, TimeUnit.SECONDS));
        }
    }

    /** maxSeqControl is a bit mask. */
    @Test
    public void newDialogsTakeTheNextSls() throws Exception {
        tcapStack.setMaxSeqControl(255);
        for (int i = 0; i < 258; i++)
            begin().release();
        assertEquals(258, sentSls.size());
        for (int i = 0; i < 258; i++)
            assertEquals(i % 256, sentSls.get(i).intValue());

        sentSls.clear();
        tcapStack.setMaxSeqControl(15);
        for (int i = 0; i < 17; i++)
            begin().release();
        for (int i = 0; i < 17; i++)
            assertEquals((i + 2) % 16, sentSls.get(i).intValue());
    }

    /** The messages of a dialog must stay in sequence. */
    @Test
    public void dialogKeepsItsSls() throws Exception {
        DialogPrimitiveFactory requests = tcapStack.getProvider().getDialogPrimitiveFactory();
        begin();
        DialogImpl own = begin();
        sendRaw(message(0x65, own));
        waitUntil("answer", () -> events.contains("CONTINUE"));
        own.send(requests.createContinue(own));
        assertEquals(Arrays.asList(0, 1, 1), sentSls);

        sentSls.clear();
        Dialog incoming = received(new byte[] { 0x62, 6, 0x48, 4, 0, 0, 0, 0x2A });
        incoming.send(requests.createContinue(incoming));
        assertEquals("sls of the peer", Collections.singletonList(5), sentSls);
    }

    private DialogImpl begin() throws Exception {
        DialogImpl dialog = (DialogImpl) tcapStack.getProvider().getNewDialog(tcapAddress, rawAddress);
        dialog.send(tcapStack.getProvider().getDialogPrimitiveFactory().createBegin(dialog));
        return dialog;
    }

    /** The dialog opened by this TC-BEGIN of the peer. */
    private Dialog received(byte[] begin) throws Exception {
        begun.clear();
        sendRaw(begin);
        Dialog dialog = begun.poll(5, TimeUnit.SECONDS);
        assertNotNull("TC-BEGIN", dialog);
        return dialog;
    }

    private static void assertVersion(String what, boolean expected, byte[] message) throws Exception {
        assertNotNull(what, message);
        AsnInputStream ais = new AsnInputStream(message);
        DialogAPDU apdu;
        switch (ais.readTag()) {
            case 2:
                apdu = TcapFactory.createTCBeginMessage(ais).getDialogPortion().getDialogAPDU();
                break;
            case 4:
                apdu = TcapFactory.createTCEndMessage(ais).getDialogPortion().getDialogAPDU();
                break;
            case 5:
                apdu = TcapFactory.createTCContinueMessage(ais).getDialogPortion().getDialogAPDU();
                break;
            default:
                apdu = TcapFactory.createTCAbortMessage(ais).getDialogPortion().getDialogAPDU();
        }
        Object version = apdu instanceof DialogRequestAPDU ? ((DialogRequestAPDU) apdu).getProtocolVersion()
                : ((DialogResponseAPDU) apdu).getProtocolVersion();
        assertEquals(what, expected, version != null);
    }
}
