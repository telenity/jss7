package org.mobicents.protocols.ss7.sccp.impl;

import java.util.concurrent.atomic.LongAdder;

import org.mobicents.protocols.ss7.sccp.parameter.ReturnCauseValue;

/**
 * A small set of SCCP counters to tell why traffic fails. Every value only grows from stack creation on: a reader keeps
 * its last reading and takes the difference, so there can be several readers. Increments take no lock.
 */
public class SccpCounters {

    private final LongAdder[] routingFailures = adders(ReturnCauseValue.values().length);
    private final LongAdder[] sent = adders(256);
    private final LongAdder[] received = adders(256);
    private final LongAdder reassemblyFailures = new LongAdder();
    private final LongAdder syntaxErrors = new LongAdder();

    private static LongAdder[] adders(int n) {
        LongAdder[] a = new LongAdder[n];
        for (int i = 0; i < n; i++)
            a[i] = new LongAdder();
        return a;
    }

    /**
     * Messages that could not be routed or delivered, by return cause, whether or not they asked for their return. An
     * SSN without a listener is SUBSYSTEM_FAILURE.
     */
    public long getRoutingFailures(ReturnCauseValue cause) {
        return routingFailures[cause.ordinal()].sum();
    }

    /** Messages sent to MTP by type (SccpMessage.MESSAGE_TYPE_*), e.g. UDT and UDTS; each segment counts. */
    public long getSent(int messageType) {
        return sent[messageType & 0xFF].sum();
    }

    /** Messages received from MTP by type; see {@link #getSent(int)}. */
    public long getReceived(int messageType) {
        return received[messageType & 0xFF].sum();
    }

    /**
     * Reassembly timer expiries, and segments that are out of sequence, a repeated first segment, or without a
     * reassembly in progress. One lost segment can count more than once: the segments after it have no reassembly.
     */
    public long getReassemblyFailures() {
        return reassemblyFailures.sum();
    }

    /** Received messages that could not be decoded, unknown message types included. */
    public long getSyntaxErrors() {
        return syntaxErrors.sum();
    }

    void routingFailure(ReturnCauseValue cause) {
        routingFailures[cause.ordinal()].increment();
    }

    void sent(int messageType) {
        sent[messageType & 0xFF].increment();
    }

    void received(int messageType) {
        received[messageType & 0xFF].increment();
    }

    void reassemblyFailure() {
        reassemblyFailures.increment();
    }

    void syntaxError() {
        syntaxErrors.increment();
    }
}
