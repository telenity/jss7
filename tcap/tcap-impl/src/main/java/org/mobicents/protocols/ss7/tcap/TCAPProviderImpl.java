/*
 * TeleStax, Open Source Cloud Communications
 * Copyright 2012, Telestax Inc and individual contributors
 * by the @authors tag. See the copyright.txt in the distribution for a
 * full listing of individual contributors.
 *
 * This is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation; either version 2.1 of
 * the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this software; if not, write to the Free
 * Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
 * 02110-1301 USA, or see the FSF site: http://www.fsf.org.
 */

package org.mobicents.protocols.ss7.tcap;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.netty.util.concurrent.DefaultThreadFactory;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.mobicents.protocols.asn.AsnInputStream;
import org.mobicents.protocols.asn.AsnOutputStream;
import org.mobicents.protocols.asn.Tag;
import org.mobicents.protocols.ss7.sccp.RemoteSccpStatus;
import org.mobicents.protocols.ss7.sccp.SccpListener;
import org.mobicents.protocols.ss7.sccp.SccpProvider;
import org.mobicents.protocols.ss7.sccp.SignallingPointStatus;
import org.mobicents.protocols.ss7.sccp.message.MessageFactory;
import org.mobicents.protocols.ss7.sccp.message.SccpDataMessage;
import org.mobicents.protocols.ss7.sccp.message.SccpNoticeMessage;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;
import org.mobicents.protocols.ss7.tcap.api.ComponentPrimitiveFactory;
import org.mobicents.protocols.ss7.tcap.api.DialogPrimitiveFactory;
import org.mobicents.protocols.ss7.tcap.api.TCAPException;
import org.mobicents.protocols.ss7.tcap.api.TCAPProvider;
import org.mobicents.protocols.ss7.tcap.api.TCListener;
import org.mobicents.protocols.ss7.tcap.api.tc.component.InvokeClass;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.Dialog;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.TRPseudoState;
import org.mobicents.protocols.ss7.tcap.asn.ApplicationContextName;
import org.mobicents.protocols.ss7.tcap.asn.DialogPortion;
import org.mobicents.protocols.ss7.tcap.asn.DialogRequestAPDUImpl;
import org.mobicents.protocols.ss7.tcap.asn.DialogResponseAPDU;
import org.mobicents.protocols.ss7.tcap.asn.DialogServiceProviderType;
import org.mobicents.protocols.ss7.tcap.asn.InvokeImpl;
import org.mobicents.protocols.ss7.tcap.asn.ParseException;
import org.mobicents.protocols.ss7.tcap.asn.Result;
import org.mobicents.protocols.ss7.tcap.asn.ResultSourceDiagnostic;
import org.mobicents.protocols.ss7.tcap.asn.ResultType;
import org.mobicents.protocols.ss7.tcap.asn.TCAbortMessageImpl;
import org.mobicents.protocols.ss7.tcap.asn.TCNoticeIndicationImpl;
import org.mobicents.protocols.ss7.tcap.asn.TCUnidentifiedMessage;
import org.mobicents.protocols.ss7.tcap.asn.TcapFactory;
import org.mobicents.protocols.ss7.tcap.asn.comp.PAbortCauseType;
import org.mobicents.protocols.ss7.tcap.asn.comp.TCAbortMessage;
import org.mobicents.protocols.ss7.tcap.asn.comp.TCBeginMessage;
import org.mobicents.protocols.ss7.tcap.asn.comp.TCContinueMessage;
import org.mobicents.protocols.ss7.tcap.asn.comp.TCEndMessage;
import org.mobicents.protocols.ss7.tcap.asn.comp.TCUniMessage;
import org.mobicents.protocols.ss7.tcap.tc.component.ComponentPrimitiveFactoryImpl;
import org.mobicents.protocols.ss7.tcap.tc.dialog.events.DialogPrimitiveFactoryImpl;
import org.mobicents.protocols.ss7.tcap.tc.dialog.events.TCBeginIndicationImpl;
import org.mobicents.protocols.ss7.tcap.tc.dialog.events.TCContinueIndicationImpl;
import org.mobicents.protocols.ss7.tcap.tc.dialog.events.TCEndIndicationImpl;
import org.mobicents.protocols.ss7.tcap.tc.dialog.events.TCPAbortIndicationImpl;
import org.mobicents.protocols.ss7.tcap.tc.dialog.events.TCUniIndicationImpl;
import org.mobicents.protocols.ss7.tcap.tc.dialog.events.TCUserAbortIndicationImpl;
import org.mobicents.protocols.ss7.tcap.asn.Utils;

/**
 * @author amit bhayani
 * @author baranowb
 * @author sergey vetyutnev
 *
 */
public class TCAPProviderImpl implements TCAPProvider, SccpListener {

    private static final Logger logger = Logger.getLogger(TCAPProviderImpl.class);

    private transient List<TCListener> tcListeners = new CopyOnWriteArrayList<>();
    protected transient ScheduledExecutorService _EXECUTOR;

    private transient ComponentPrimitiveFactory componentPrimitiveFactory;
    private transient DialogPrimitiveFactory dialogPrimitiveFactory;
    private transient SccpProvider sccpProvider;

    private transient MessageFactory messageFactory;

    private transient TCAPStackImpl stack;
    final TcapCounters counters = new TcapCounters();

    private transient ConcurrentMap<Long, DialogImpl> dialogs = new ConcurrentHashMap<>();
    // free dialog ids, FIFO (a released id is reused last): a primitive ring, not ~1M boxed Longs in the old generation;
    // int: ids are at most Integer.MAX_VALUE (TCAPStackImpl.checkDialogIdRangeValues)
    private transient int[] freeDialogs = new int[0];
    private transient int freeHead;
    private transient int freeCount;

    private transient final Object dialogsLock = new Object();

    private AtomicInteger seqControl = new AtomicInteger();
    private int ssn;

    protected TCAPProviderImpl(SccpProvider sccpProvider, TCAPStackImpl stack, int ssn) {
        super();
        this.sccpProvider = sccpProvider;
        this.ssn = ssn;
        messageFactory = sccpProvider.getMessageFactory();
        this.stack = stack;

        this.componentPrimitiveFactory = new ComponentPrimitiveFactoryImpl(this);
        this.dialogPrimitiveFactory = new DialogPrimitiveFactoryImpl(this.componentPrimitiveFactory);
    }

    public boolean getPreviewMode() {
        return false;
    }

    /*
     * (non-Javadoc)
     *
     * @see
     * org.mobicents.protocols.ss7.tcap.api.TCAPStack#addTCListener(org.mobicents
     * .protocols.ss7.tcap.api.TCListener)
     */
    public void addTCListener(TCListener lst) {
        if (!this.tcListeners.contains(lst)) {
            this.tcListeners.add(lst);
        }

    }

    /*
     * (non-Javadoc)
     *
     * @see org.mobicents.protocols.ss7.tcap.api.TCAPStack#removeTCListener(org.mobicents .protocols.ss7.tcap.api.TCListener)
     */
    public void removeTCListener(TCListener lst) {
        this.tcListeners.remove(lst);

    }

    // get next Seq Control value available
    private int getNextSeqControl() {
        int res = seqControl.getAndIncrement();
        return res & stack.getMaxSeqControl();
    }

    /*
     * (non-Javadoc)
     *
     * @see org.mobicents.protocols.ss7.tcap.api.TCAPProvider#
     * getComopnentPrimitiveFactory()
     */
    public ComponentPrimitiveFactory getComponentPrimitiveFactory() {

        return this.componentPrimitiveFactory;
    }

    /*
     * (non-Javadoc)
     *
     * @see
     * org.mobicents.protocols.ss7.tcap.api.TCAPProvider#getDialogPrimitiveFactory
     * ()
     */
    public DialogPrimitiveFactory getDialogPrimitiveFactory() {

        return this.dialogPrimitiveFactory;
    }

    /*
     * (non-Javadoc)
     *
     * @see org.mobicents.protocols.ss7.tcap.api.TCAPProvider#getNewDialog(org.mobicents
     * .protocols.ss7.sccp.parameter.SccpAddress, org.mobicents.protocols.ss7.sccp.parameter.SccpAddress)
     */
    public Dialog getNewDialog(SccpAddress localAddress, SccpAddress remoteAddress) throws TCAPException {
        return getNewDialog(localAddress, remoteAddress, getNextSeqControl(), null, 1);
    }

    /*
     * (non-Javadoc)
     *
     * @see org.mobicents.protocols.ss7.tcap.api.TCAPProvider#getNewDialog(org.mobicents
     * .protocols.ss7.sccp.parameter.SccpAddress, org.mobicents.protocols.ss7.sccp.parameter.SccpAddress)
     */
    public Dialog getNewDialog(SccpAddress localAddress, SccpAddress remoteAddress, int protocolClass) throws TCAPException {
        return getNewDialog(localAddress, remoteAddress, protocolClass == 1 ? getNextSeqControl() : 0, null, protocolClass);
    }

    /*
     * (non-Javadoc)
     *
     * @see org.mobicents.protocols.ss7.tcap.api.TCAPProvider#getNewUnstructuredDialog
     * (org.mobicents.protocols.ss7.sccp.parameter.SccpAddress, org.mobicents.protocols.ss7.sccp.parameter.SccpAddress)
     */
    public Dialog getNewUnstructuredDialog(SccpAddress localAddress, SccpAddress remoteAddress) throws TCAPException {
        return _getDialog(localAddress, remoteAddress, false, getNextSeqControl(), null, 1);
    }

    private Dialog getNewDialog(SccpAddress localAddress, SccpAddress remoteAddress, int seqControl, Long id, int protocolClass)
            throws TCAPException {

        return _getDialog(localAddress, remoteAddress, true, seqControl, id, protocolClass);
    }

    private Dialog _getDialog(SccpAddress localAddress, SccpAddress remoteAddress, boolean structured,
                              int seqControl, Long id, int protocolClass) throws TCAPException {

        if (localAddress == null) {
            throw new NullPointerException("LocalAddress must not be null");
        }

        if (!structured) {
            return new DialogImpl(localAddress, remoteAddress, -1L, false,
                    this._EXECUTOR, this, seqControl, false, protocolClass);
        }

        if (id != null) {
            throw new TCAPException("Suggested dialog id is no longer supported");
        }

        DialogImpl di;
        synchronized (dialogsLock) {
            if (this.dialogs.size() >= this.stack.getMaxDialogs()) {
                throw new TCAPException("Current dialog count exceeds its maximum value");
            }

            if (freeCount == 0) {
                throw new TCAPException("No free dialog id available");
            }

            id = (long) freeDialogs[freeHead];
            freeHead = (freeHead + 1) % freeDialogs.length;
            freeCount--;

            di = new DialogImpl(localAddress, remoteAddress, id, structured, this._EXECUTOR, this,
                    seqControl, false, protocolClass);

            this.dialogs.put(id, di);
        }
        di.startIdleTimer();
        return di;
    }

    public int getCurrentDialogsCount() {
        return this.dialogs.size();
    }

    public void send(byte[] data, boolean returnMessageOnError, SccpAddress destinationAddress, SccpAddress originatingAddress,
                     int seqControl, int protocolClass) throws IOException {

        SccpDataMessage msg;
        if (protocolClass == 1) {
            msg = messageFactory.createDataMessageClass1(destinationAddress, originatingAddress, data, seqControl,
                    this.ssn, returnMessageOnError, null, null);
        } else {
            msg = messageFactory.createDataMessageClass0(destinationAddress, originatingAddress, data,
                    this.ssn, returnMessageOnError, null, null);
        }
        sccpProvider.send(msg);
        this.counters.sent(data[0]);
    }

    /** An IOException is a link or a route that is down and fails every message: no stack trace per message. */
    static void logSendFailure(Logger logger, Throwable e) {
        if (e instanceof IOException)
            logger.error("Failed to send message: " + e);
        else
            logger.error("Failed to send message: ", e);
    }

    public int getMaxUserDataLength(SccpAddress calledPartyAddress, SccpAddress callingPartyAddress) {
        return this.sccpProvider.getMaxUserDataLength(calledPartyAddress, callingPartyAddress);
    }

    public void deliver(DialogImpl dialogImpl, TCBeginIndicationImpl msg) {

        try {
            for (TCListener lst : this.tcListeners) {
                lst.onTCBegin(msg);
            }
        } catch (Exception e) {
            if (logger.isEnabledFor(Level.ERROR)) {
                logger.error("Received exception while delivering TC-BEGIN.", e);
            }
        }

    }

    public void deliver(DialogImpl dialogImpl, TCContinueIndicationImpl tcContinueIndication) {
        try {
            for (TCListener lst : this.tcListeners) {
                lst.onTCContinue(tcContinueIndication);
            }
        } catch (Exception e) {
            if (logger.isEnabledFor(Level.ERROR)) {
                logger.error("Received exception while delivering TC-CONTINUE.", e);
            }
        }

    }

    public void deliver(DialogImpl dialogImpl, TCEndIndicationImpl tcEndIndication) {
        try {
            for (TCListener lst : this.tcListeners) {
                lst.onTCEnd(tcEndIndication);
            }
        } catch (Exception e) {
            if (logger.isEnabledFor(Level.ERROR)) {
                logger.error("Received exception while delivering TC-END.", e);
            }
        }
    }

    public void deliver(DialogImpl dialogImpl, TCPAbortIndicationImpl tcAbortIndication) {
        try {
            for (TCListener lst : this.tcListeners) {
                lst.onTCPAbort(tcAbortIndication);
            }
        } catch (Exception e) {
            if (logger.isEnabledFor(Level.ERROR)) {
                logger.error("Received exception while delivering TC-PABORT.", e);
            }
        }

    }

    public void deliver(DialogImpl dialogImpl, TCUserAbortIndicationImpl tcAbortIndication) {
        try {
            for (TCListener lst : this.tcListeners) {
                lst.onTCUserAbort(tcAbortIndication);
            }
        } catch (Exception e) {
            if (logger.isEnabledFor(Level.ERROR)) {
                logger.error("Received exception while delivering TC-UABORT.", e);
            }
        }

    }

    public void deliver(DialogImpl dialogImpl, TCUniIndicationImpl tcUniIndication) {
        try {
            for (TCListener lst : this.tcListeners) {
                lst.onTCUni(tcUniIndication);
            }
        } catch (Exception e) {
            if (logger.isEnabledFor(Level.ERROR)) {
                logger.error("Received exception while delivering data TC-UNI.", e);
            }
        }
    }

    public void deliver(DialogImpl dialogImpl, TCNoticeIndicationImpl tcNoticeIndication) {
        try {
            for (TCListener lst : this.tcListeners) {
                lst.onTCNotice(tcNoticeIndication);
            }
        } catch (Exception e) {
            if (logger.isEnabledFor(Level.ERROR)) {
                logger.error("Received exception while delivering TC-NOTICE.", e);
            }
        }
    }

    public void release(DialogImpl d) {
        Long did = d.getLocalDialogId();

        this.doRelease(d);

        synchronized (dialogsLock) {
            // Identity-based remove: release() always runs under the dialog's dialogLock (via
            // DialogImpl.setState(Expunged)), so a concurrent inbound handler is either blocked on
            // that lock or holds this same DialogImpl reference and no-ops once it sees Expunged.
            // The two-arg remove also guards against an already-recycled id being reassigned.
            if (this.dialogs.remove(did, d)) {
                addFreeDialog(did);
            }
        }
    }

    private void doRelease(DialogImpl d) {
        try {
            for (TCListener lst : this.tcListeners) {
                lst.onDialogReleased(d);
            }
        } catch (Exception e) {
            if (logger.isEnabledFor(Level.ERROR)) {
                logger.error("Received exception while delivering dialog release.", e);
            }
        }
    }

    /**
     * @param d
     */
    public void timeout(DialogImpl d) {
        try {
            for (TCListener lst : this.tcListeners) {
                lst.onDialogTimeout(d);
            }
        } catch (Exception e) {
            if (logger.isEnabledFor(Level.ERROR)) {
                logger.error("Received exception while delivering dialog timeout.", e);
            }
        }
    }

    public TCAPStackImpl getStack() {
        return this.stack;
    }

    // ///////////////////////////////////////////
    // Some methods invoked by operation FSM //
    // //////////////////////////////////////////
    public Future createOperationTimer(Runnable operationTimerTask, long invokeTimeout) {

        return this._EXECUTOR.schedule(operationTimerTask, invokeTimeout, TimeUnit.MILLISECONDS);
    }

    public void operationTimedOut(InvokeImpl tcInvokeRequestImpl) {
        if (tcInvokeRequestImpl.getInvokeClass() == InvokeClass.Class1)
            this.counters.invokeTimeout();
        try {
            for (TCListener lst : this.tcListeners) {
                lst.onInvokeTimeout(tcInvokeRequestImpl);
            }
        } catch (Exception e) {
            if (logger.isEnabledFor(Level.ERROR)) {
                logger.error("Received exception while delivering invoke timeout.", e);
            }
        }
    }

    void start() {
        logger.info("Starting TCAP Provider");

        ScheduledThreadPoolExecutor executor = (ScheduledThreadPoolExecutor) Executors.newScheduledThreadPool(
                stack.getCorePoolSize(), new DefaultThreadFactory("Tcap-Thread"));
        executor.setRemoveOnCancelPolicy(true);
        this._EXECUTOR = executor;

        long start = this.stack.getDialogIdRangeStart();
        long end = this.stack.getDialogIdRangeEnd();

        synchronized (dialogsLock) {
            dialogs.clear();
            freeDialogs = new int[(int) (end - start + 1)];
            freeHead = 0;
            freeCount = 0;
            for (long id = start; id <= end; id++) {
                addFreeDialog(id);
            }
        }

        logger.info("Initialized " + this.freeCount + " dialog ids for TCAP Provider");

        this.sccpProvider.registerSccpListener(ssn, this);
        logger.info("Registered SCCP listener with address " + ssn);
    }

    void stop() {
        // stop taking messages first: SCCP then answers the SSN with UDTS/SSP instead of handing it to a stack
        // whose executor is already shut down
        this.sccpProvider.deregisterSccpListener(ssn);
        this._EXECUTOR.shutdown();

        synchronized (dialogsLock) {
            this.dialogs.clear();
            this.freeDialogs = new int[0];
            this.freeHead = 0;
            this.freeCount = 0;
        }
    }

    // under dialogsLock; an id only comes back after it was taken, so the ring never overflows
    private void addFreeDialog(long id) {
        // long sum: head + count can pass Integer.MAX_VALUE for a range above 2^30 ids
        freeDialogs[(int) (((long) freeHead + freeCount) % freeDialogs.length)] = (int) id;
        freeCount++;
    }

    protected void sendProviderAbort(PAbortCauseType pAbortCause, byte[] remoteTransactionId, SccpAddress remoteAddress, SccpAddress localAddress,
                                     int seqControl, int protocolClass) {

        TCAbortMessageImpl msg = (TCAbortMessageImpl) TcapFactory.createTCAbortMessage();
        msg.setDestinationTransactionId(remoteTransactionId);
        msg.setPAbortCause(pAbortCause);

        AsnOutputStream aos = new AsnOutputStream();
        try {
            msg.encode(aos);
            this.send(aos.toByteArray(), false, remoteAddress, localAddress, seqControl, protocolClass);
            this.counters.pAbortSent(pAbortCause);
        } catch (Exception e) {
            logSendFailure(logger, e);
        }
    }

    protected void sendProviderAbort(DialogServiceProviderType pt, byte[] remoteTransactionId, SccpAddress remoteAddress, SccpAddress localAddress,
                                     int seqControl, int protocolClass, ApplicationContextName acn) {

        DialogPortion dp = TcapFactory.createDialogPortion();
        dp.setUnidirectional(false);

        DialogResponseAPDU apdu = TcapFactory.createDialogAPDUResponse();
        apdu.setDoNotSendProtocolVersion(this.getStack().getDoNotSendProtocolVersion());

        Result res = TcapFactory.createResult();
        res.setResultType(ResultType.RejectedPermanent);
        ResultSourceDiagnostic rsd = TcapFactory.createResultSourceDiagnostic();
        rsd.setDialogServiceProviderType(pt);
        apdu.setResultSourceDiagnostic(rsd);
        apdu.setResult(res);
        apdu.setApplicationContextName(acn);
        dp.setDialogAPDU(apdu);

        TCAbortMessageImpl msg = (TCAbortMessageImpl) TcapFactory.createTCAbortMessage();
        msg.setDestinationTransactionId(remoteTransactionId);
        msg.setDialogPortion(dp);

        AsnOutputStream aos = new AsnOutputStream();
        try {
            msg.encode(aos);
            this.send(aos.toByteArray(), false, remoteAddress, localAddress, seqControl, protocolClass);
        } catch (Exception e) {
            logSendFailure(logger, e);
        }
    }

    public void onCoordRequest(int arg0, int arg1, int arg2) {
        // TODO Auto-generated method stub

    }

    public void onCoordResponse(int arg0, int arg1, int arg2) {
        // TODO Auto-generated method stub

    }

    public void onMessage(SccpDataMessage message) {

        try {
            byte[] data = message.getData();
            SccpAddress localAddress = message.getCalledPartyAddress();
            SccpAddress remoteAddress = message.getCallingPartyAddress();

            // FIXME: Qs state that OtxID and DtxID constitute to dialog id.....

            // asnData - it should pass
            AsnInputStream ais = new AsnInputStream(data);

            // this should have TC message tag :)
            int tag = ais.readTag();
            this.counters.received(data[0]);

            if (ais.getTagClass() != Tag.CLASS_APPLICATION) {
                unrecognizedPackageType(message, localAddress, remoteAddress, ais, tag);
                return;
            }

            switch (tag) {
                // continue first, usually we will get more of those. small perf
                // boost
                case TCContinueMessage._TAG:
                    TCContinueMessage tcm = null;
                    try {
                        tcm = TcapFactory.createTCContinueMessage(ais);
                    } catch (ParseException e) {
                        logger.error("ParseException when parsing TCContinueMessage from " + remoteAddress + ": " + e.getMessage());

                        // parsing OriginatingTransactionId
                        ais = new AsnInputStream(data);
                        tag = ais.readTag();
                        TCUnidentifiedMessage tcUnidentified = new TCUnidentifiedMessage();
                        tcUnidentified.decode(ais);
                        if (tcUnidentified.getOriginatingTransactionId() != null) {
                            PAbortCauseType cause = e.getPAbortCauseType();
                            if (cause == null)
                                cause = PAbortCauseType.BadlyFormattedTxPortion;
                            this.sendProviderAbort(cause, tcUnidentified.getOriginatingTransactionId(), remoteAddress, localAddress,
                                    message.getSls(), message.getProtocolClass().getProtocolClass());
                            // Q.774 3.3.4 / Table 7 (CONTINUE, OTID derivable, DTID assigned): our end returns to idle too
                            this.abortMalformed(tcUnidentified.getDestinationTransactionId(), cause, localAddress, remoteAddress);
                        }
                        return;
                    }

                    byte[] continueDtid = tcm.getDestinationTransactionId();
                    if (continueDtid.length == 0 || continueDtid.length > 4) {
                        // Q.773 SIZE(1..4); Q.774 3.3.4: OTID derivable, so Abort the originator
                        logger.warn("TC-CONTINUE: DTID of " + continueDtid.length + " octets");
                        this.sendProviderAbort(PAbortCauseType.BadlyFormattedTxPortion, tcm.getOriginatingTransactionId(), remoteAddress,
                                localAddress, message.getSls(), message.getProtocolClass().getProtocolClass());
                        return;
                    }
                    long dialogId = Utils.decodeTransactionId(continueDtid);
                    DialogImpl di = this.dialogs.get(dialogId);
                    if (di == null) {
                        logger.warn("TC-CONTINUE: No dialog/transaction for id: " + dialogId);
                        this.sendProviderAbort(PAbortCauseType.UnrecognizedTxID, tcm.getOriginatingTransactionId(), remoteAddress, localAddress,
                                message.getSls(), message.getProtocolClass().getProtocolClass());
                    } else {
                        di.processContinue(tcm, localAddress, remoteAddress);
                    }

                    break;

                case TCBeginMessage._TAG:
                    TCBeginMessage tcb = null;
                    try {
                        tcb = TcapFactory.createTCBeginMessage(ais);
                    } catch (ParseException e) {
                        logger.error("ParseException when parsing TCBeginMessage from " + remoteAddress + ": " + e.getMessage());

                        // parsing OriginatingTransactionId
                        ais = new AsnInputStream(data);
                        ais.readTag();
                        TCUnidentifiedMessage tcUnidentified = new TCUnidentifiedMessage();
                        tcUnidentified.decode(ais);
                        if (tcUnidentified.getOriginatingTransactionId() != null) {
                            if (e.getPAbortCauseType() != null) {
                                this.sendProviderAbort(e.getPAbortCauseType(), tcUnidentified.getOriginatingTransactionId(), remoteAddress, localAddress,
                                        message.getSls(), message.getProtocolClass().getProtocolClass());
                            } else {
                                this.sendProviderAbort(PAbortCauseType.BadlyFormattedTxPortion, tcUnidentified.getOriginatingTransactionId(), remoteAddress,
                                        localAddress, message.getSls(), message.getProtocolClass().getProtocolClass());
                            }
                        }
                        return;
                    }
                    if (tcb.getDialogPortion() != null && tcb.getDialogPortion().getDialogAPDU() != null
                            && tcb.getDialogPortion().getDialogAPDU() instanceof DialogRequestAPDUImpl) {
                        DialogRequestAPDUImpl dlg = (DialogRequestAPDUImpl) tcb.getDialogPortion().getDialogAPDU();
                        if (dlg.getProtocolVersion() != null && !dlg.getProtocolVersion().isSupportedVersion()) {
                            logger.error("Unsupported protocol version of has been received when parsing TCBeginMessage");
                            this.sendProviderAbort(DialogServiceProviderType.NoCommonDialogPortion, tcb.getOriginatingTransactionId(), remoteAddress, localAddress,
                                    message.getSls(), message.getProtocolClass().getProtocolClass(), dlg.getApplicationContextName());
                            return;
                        }
                    }

                    if (!this.stack.getAcceptingIncomingDialogs()) {
                        this.sendProviderAbort(PAbortCauseType.ResourceLimitation, tcb.getOriginatingTransactionId(), remoteAddress, localAddress,
                                message.getSls(), message.getProtocolClass().getProtocolClass());
                        if (logger.isDebugEnabled())
                            logger.debug("Not accepting incoming dialogs, TCBeginMessage aborted: resourceLimitation");
                        return;
                    }

                    di = null;
                    try {
                        di = (DialogImpl) this.getNewDialog(localAddress, remoteAddress, message.getSls(), null,
                                message.getProtocolClass().getProtocolClass());
                    } catch (TCAPException e) {
                        this.sendProviderAbort(PAbortCauseType.ResourceLimitation, tcb.getOriginatingTransactionId(), remoteAddress, localAddress,
                                message.getSls(), message.getProtocolClass().getProtocolClass());
                        logger.error("Can not add a new dialog when receiving TCBeginMessage: " + e.getMessage());
                        return;
                    }
                    di.processBegin(tcb, data, localAddress, remoteAddress);
                    break;

                case TCEndMessage._TAG:
                    TCEndMessage teb = TcapFactory.createTCEndMessage();
                    try {
                        teb.decode(ais);
                    } catch (ParseException e) {
                        logger.error("ParseException when parsing TCEndMessage from " + remoteAddress + ": " + e.getMessage());
                        // Q.774 3.3.4 / Table 7 (END, DTID assigned): discard, return to idle, advise the user; nothing to the peer.
                        // The DTID is read before the bad part
                        PAbortCauseType cause = e.getPAbortCauseType();
                        if (cause == null)
                            cause = PAbortCauseType.BadlyFormattedTxPortion;
                        this.abortMalformed(teb.getDestinationTransactionId(), cause, localAddress, remoteAddress);
                        return;
                    }

                    dialogId = Utils.decodeTransactionId(teb.getDestinationTransactionId());
                    di = this.dialogs.get(dialogId);
                    if (di == null) {
                        logger.warn("TC-END: No dialog/transaction for id: " + dialogId);
                    } else {
                        di.processEnd(teb, localAddress, remoteAddress);
                    }
                    break;

                case TCAbortMessage._TAG:
                    TCAbortMessage tub = TcapFactory.createTCAbortMessage();
                    boolean malformedAbort = false;
                    try {
                        tub.decode(ais);
                    } catch (ParseException e) {
                        logger.error("ParseException when parsing TCAbortMessage from " + remoteAddress + ": " + e.getMessage());
                        // Q.774 Table 7 (ABORT, DTID assigned): discard, return to idle, advise the user; cause per 3.2.2.1. Drops the bad dialogue portion
                        // only a full 4-octet DTID (our OTID length) is trusted after a parse error; any other is ignored as
                        // before. A parsable ABORT, like END and CONTINUE, still looks up a shorter DTID zero-padded
                        byte[] dtid = tub.getDestinationTransactionId();
                        if (dtid == null || dtid.length != 4)
                            return;
                        tub.setPAbortCause(PAbortCauseType.AbnormalDialogue);
                        malformedAbort = true;
                    }

                    dialogId = Utils.decodeTransactionId(tub.getDestinationTransactionId());
                    di = this.dialogs.get(dialogId);
                    if (di == null) {
                        logger.warn("TC-ABORT: No dialog/transaction for id: " + dialogId);
                    } else {
                        di.processAbort(tub, localAddress, remoteAddress, !malformedAbort);
                    }
                    break;

                case TCUniMessage._TAG:
                    TCUniMessage tcuni;
                    try {
                        tcuni = TcapFactory.createTCUniMessage(ais);
                    } catch (ParseException e) {
                        logger.error("ParseException when parsing TCUniMessage from " + remoteAddress + ": " + e.getMessage());
                        return;
                    }

                    DialogImpl uniDialog = (DialogImpl) this.getNewUnstructuredDialog(localAddress, remoteAddress);
                    uniDialog.processUni(tcuni, localAddress, remoteAddress);
                    break;

                default:
                    unrecognizedPackageType(message, localAddress, remoteAddress, ais, tag);
                    break;
            }
        } catch (Exception e) {
            logger.error(String.format("Error while decoding Rx SccpMessage=%s", message), e);
        }
    }

    /**
     * Ends the dialogue named by the DTID of a message that could not be decoded: TC-P-ABORT to the user and release.
     * A DTID outside Q.773 SIZE(1..4) or one with no dialogue is ignored.
     */
    private void abortMalformed(byte[] dtid, PAbortCauseType cause, SccpAddress localAddress, SccpAddress remoteAddress) {
        if (dtid == null || dtid.length == 0 || dtid.length > 4)
            return;
        DialogImpl di = this.dialogs.get(Utils.decodeTransactionId(dtid));
        if (di == null)
            return;
        TCAbortMessage abort = TcapFactory.createTCAbortMessage();
        abort.setDestinationTransactionId(dtid);
        abort.setPAbortCause(cause);
        di.processAbort(abort, localAddress, remoteAddress, false);
    }

    private void unrecognizedPackageType(SccpDataMessage message, SccpAddress localAddress, SccpAddress remoteAddress, AsnInputStream ais, int tag)
            throws ParseException {

        logger.error(String.format("Rx unidentified tag=%s, tagClass=%s. SccpMessage=%s", tag, ais.getTagClass(), message));
        TCUnidentifiedMessage tcUnidentified = new TCUnidentifiedMessage();
        tcUnidentified.decode(ais);

        // ITU-T Q.774 Table 7: if the originating transaction ID cannot be derived,
        // the message is discarded and no Abort is sent.
        byte[] otid = tcUnidentified.getOriginatingTransactionId();
        if (otid != null) {
            this.sendProviderAbort(PAbortCauseType.UnrecognizedMessageType, otid, remoteAddress, localAddress,
                    message.getSls(), message.getProtocolClass().getProtocolClass());
        }
    }

    public void onNotice(SccpNoticeMessage msg) {

        DialogImpl dialog = null;

        try {
            byte[] data = msg.getData();
            AsnInputStream ais = new AsnInputStream(data);

            // this should have TC message tag :)
            ais.readTag();

            TCUnidentifiedMessage tcUnidentified = new TCUnidentifiedMessage();
            tcUnidentified.decode(ais);

            if (tcUnidentified.getOriginatingTransactionId() != null) {
                long otid = Utils.decodeTransactionId(tcUnidentified.getOriginatingTransactionId());
                dialog = this.dialogs.get(otid);
            }
        } catch (Exception e) {
            logger.error(String.format("Error while decoding Rx SccpNoticeMessage=%s", msg), e);
            return;
        }

        TCNoticeIndicationImpl ind = new TCNoticeIndicationImpl();
        ind.setRemoteAddress(msg.getCallingPartyAddress());
        ind.setLocalAddress(msg.getCalledPartyAddress());
        ind.setDialog(dialog);
        ind.setReportCause(msg.getReturnCause().getValue());

        if (dialog != null) {
            try {
                dialog.dialogLock.lock();

                if (dialog.getState() == TRPseudoState.Expunged) {
                    logger.warn("Received a notice for already closed dialog: " + dialog);
                    return; // it ended while the notice waited for the lock
                }

                this.deliver(dialog, ind);

                if (dialog.getState() != TRPseudoState.Active) {
                    dialog.release();
                }
            } finally {
                dialog.dialogLock.unlock();
            }
        } else {
            this.deliver(dialog, ind);
        }
    }

    @Override
    public void onPcState(int dpc, SignallingPointStatus status, int restrictedImportanceLevel,
                          RemoteSccpStatus remoteSccpStatus) {
        // TODO: SCCP PC state change
    }

    public void onState(int dpc, int ssn, boolean inService, int multiplicityIndicator) {
        // TODO: SCCP SSN state change
    }

}
