package org.mobicents.protocols.ss7.tcap;

import java.util.concurrent.atomic.LongAdder;

import org.mobicents.protocols.ss7.tcap.asn.comp.PAbortCauseType;

/**
 * A small set of TCAP counters: dialog traffic, and why dialogs fail. Every value only grows from stack creation on: a reader keeps
 * its last reading and takes the difference, so there can be several readers. Increments take no lock.
 */
public class TcapCounters {

    private final LongAdder[] sent = adders(256);
    private final LongAdder[] received = adders(256);
    private final LongAdder userAbortsSent = new LongAdder();
    private final LongAdder userAbortsReceived = new LongAdder();
    private final LongAdder[] pAbortsSent = adders(PAbortCauseType.values().length);
    private final LongAdder[] pAbortsReceived = adders(PAbortCauseType.values().length);
    private final LongAdder invokeTimeouts = new LongAdder();
    private final LongAdder dialogTimeouts = new LongAdder();

    private static LongAdder[] adders(int n) {
        LongAdder[] a = new LongAdder[n];
        for (int i = 0; i < n; i++)
            a[i] = new LongAdder();
        return a;
    }

    /**
     * TCAP messages sent by type, the first octet (0x61 UNI, 0x62 BEGIN, 0x64 END, 0x65 CONTINUE, 0x67 ABORT). BEGIN
     * gives the outgoing dialogs.
     */
    public long getSent(int messageTypeOctet) {
        return sent[messageTypeOctet & 0xFF].sum();
    }

    /** TCAP messages received by type, malformed ones included; see {@link #getSent(int)}. BEGIN gives the incoming dialogs. */
    public long getReceived(int messageTypeOctet) {
        return received[messageTypeOctet & 0xFF].sum();
    }

    /**
     * Dialogs aborted by the local TC user. Includes local termination before the peer answers, when no ABORT
     * is required. Excludes attempts to send an ABORT that fail.
     */
    public long getUserAbortsSent() {
        return userAbortsSent.sum();
    }

    /** Dialogs aborted by the TC user of the peer. */
    public long getUserAbortsReceived() {
        return userAbortsReceived.sum();
    }

    /** ABORT messages sent to the peer with a P-Abort cause. The one that ends a timed out dialog has none. */
    public long getPAbortsSent(PAbortCauseType cause) {
        return pAbortsSent[cause.ordinal()].sum();
    }

    /**
     * Provider aborts received for an open dialog, by the cause the TC user gets: the P-Abort cause, or the one derived
     * from the dialogue portion (AbnormalDialogue, NoCommonDialoguePortion, NoReasonGiven).
     */
    public long getPAbortsReceived(PAbortCauseType cause) {
        return pAbortsReceived[cause.ordinal()].sum();
    }

    /** Class 1 invokes that got no answer in time. For the other classes no answer is a normal outcome: not counted. */
    public long getInvokeTimeouts() {
        return invokeTimeouts.sum();
    }

    /** Dialogs ended by the dialog idle timer; not those the TC user keeps alive, ends or aborts in onDialogTimeout. */
    public long getDialogTimeouts() {
        return dialogTimeouts.sum();
    }

    void sent(byte messageTypeOctet) {
        sent[messageTypeOctet & 0xFF].increment();
    }

    void received(byte messageTypeOctet) {
        received[messageTypeOctet & 0xFF].increment();
    }

    void userAbortSent() {
        userAbortsSent.increment();
    }

    void userAbortReceived() {
        userAbortsReceived.increment();
    }

    void pAbortSent(PAbortCauseType cause) {
        pAbortsSent[cause.ordinal()].increment();
    }

    void pAbortReceived(PAbortCauseType cause) {
        pAbortsReceived[cause.ordinal()].increment();
    }

    void invokeTimeout() {
        invokeTimeouts.increment();
    }

    void dialogTimeout() {
        dialogTimeouts.increment();
    }
}
