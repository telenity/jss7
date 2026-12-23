/*
 * TeleStax, Open Source Cloud Communications  Copyright 2012.
 * and individual contributors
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

package org.mobicents.protocols.ss7.sccp.impl;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import io.netty.util.concurrent.DefaultThreadFactory;

import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.mtp.Mtp3;
import org.mobicents.protocols.ss7.mtp.Mtp3PausePrimitive;
import org.mobicents.protocols.ss7.mtp.Mtp3ResumePrimitive;
import org.mobicents.protocols.ss7.mtp.Mtp3StatusCause;
import org.mobicents.protocols.ss7.mtp.Mtp3StatusPrimitive;
import org.mobicents.protocols.ss7.mtp.Mtp3TransferPrimitive;
import org.mobicents.protocols.ss7.mtp.Mtp3UserPart;
import org.mobicents.protocols.ss7.mtp.Mtp3UserPartListener;
import org.mobicents.protocols.ss7.sccp.LongMessageRule;
import org.mobicents.protocols.ss7.sccp.LongMessageRuleType;
import org.mobicents.protocols.ss7.sccp.Mtp3ServiceAccessPoint;
import org.mobicents.protocols.ss7.sccp.RemoteSignalingPointCode;
import org.mobicents.protocols.ss7.sccp.Router;
import org.mobicents.protocols.ss7.sccp.Rule;
import org.mobicents.protocols.ss7.sccp.SccpProvider;
import org.mobicents.protocols.ss7.sccp.SccpResource;
import org.mobicents.protocols.ss7.sccp.SccpStack;
import org.mobicents.protocols.ss7.sccp.impl.message.MessageFactoryImpl;
import org.mobicents.protocols.ss7.sccp.impl.message.SccpAddressedMessageImpl;
import org.mobicents.protocols.ss7.sccp.impl.message.SccpDataMessageImpl;
import org.mobicents.protocols.ss7.sccp.impl.message.SccpMessageImpl;
import org.mobicents.protocols.ss7.sccp.impl.message.SccpNoticeMessageImpl;
import org.mobicents.protocols.ss7.sccp.impl.message.SccpSegmentableMessageImpl;
import org.mobicents.protocols.ss7.sccp.impl.parameter.SccpAddressCodec;
import org.mobicents.protocols.ss7.sccp.impl.parameter.SegmentationImpl;
import org.mobicents.protocols.ss7.sccp.impl.router.RouterImpl;
import org.mobicents.protocols.ss7.sccp.parameter.GlobalTitle;
import org.mobicents.protocols.ss7.sccp.parameter.ReturnCauseValue;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;

/**
 *
 * @author amit bhayani
 * @author baranowb
 * @author sergey vetyutnev
 *
 */
public class SccpStackImpl implements SccpStack, Mtp3UserPartListener {
    private final Logger logger;

    // If the XUDT message data length greater this value, segmentation is needed
    // TODO: make it configurable
    protected int zMarginXudtMessage = 240;
    // sccp segmented message reassembling timeout
    // TODO: make it configurable
    protected int reassemblyTimerDelay = 15000;
    // Max available Sccp message data for all messages
    // TODO: make it configurable
    protected int maxDataMessage = 2560;
    // remove PC from calledPartyAddress when sending to MTP3
    // TODO: make it configurable
    private boolean removeSpc = true;
    // min (starting) SST sending interval (millisec)
    // TODO: make it configurable
    protected int sstTimerDuration_Min = 10000;
    // max (after increasing) SST sending interval (millisec)
    // TODO: make it configurable
    protected int sstTimerDuration_Max = 600000;
    // multiplicator of SST sending interval (next interval will be greater the current by sstTimerDuration_IncreaseFactor)
    // TODO: make it configurable
    protected double sstTimerDuration_IncreaseFactor = 1.5;

    // The count of threads that will be used for message delivering to
    // SccpListener's for SCCP user -> SCCP -> SCCP user transit (without MTP part)
    protected int deliveryTransferMessageThreadCount = 4;

    protected volatile State state = State.IDLE;

    // provider ref, this can be real provider or pipe, for tests.
    protected SccpProviderImpl sccpProvider;

    protected RouterImpl router;
    protected SccpResourceImpl sccpResource;

    protected MessageFactoryImpl messageFactory;

    protected SccpManagement sccpManagement;
    final SccpCounters counters = new SccpCounters();
    private volatile SccpManagementObserver managementObserver;
    protected SccpRoutingControl sccpRoutingControl;

    protected Map<Integer, Mtp3UserPart> mtp3UserParts = new ConcurrentHashMap<>();
    protected ScheduledExecutorService timerExecutors;
    protected Map<MessageReassemblyProcess, SccpSegmentableMessageImpl> reassemblyCache = new HashMap<>();

    // executors for delivering messages SCCP user -> SCCP -> SCCP user (for messages that are not from or to MTP part)
    protected ExecutorService[] msgDeliveryExecutors;
    protected int slsFilter = 0x0f;
    protected int[] slsTable = null;

    private final String name;

    private String persistDir = null;

    private AtomicInteger segmentationLocalRef = new AtomicInteger();
    private AtomicInteger slsCounter = new AtomicInteger();
    private AtomicInteger selectorCounter = new AtomicInteger();

    private boolean rspProhibitedByDefault;

    // MTP-STATUS is logged at most once per interval and DPC: congestion can come once per 8 MSUs
    // to a DPC (Q.704 11.2.3.1), user part unavailable once per MSU to an unavailable SCCP
    private final LogThrottle congLog = new LogThrottle(10000);
    private final LogThrottle unavailLog = new LogThrottle(100);

    public SccpStackImpl(String name) {
        this.name = name;
        this.logger = Logger.getLogger(SccpStackImpl.class.getCanonicalName() + "-" + this.name);

        this.state = State.CONFIGURED;
    }

    public String getName() {
        return this.name;
    }

    public String getPersistDir() {
        return persistDir;
    }

    public void setPersistDir(String persistDir) {
        this.persistDir = persistDir;
    }

    /*
     * (non-Javadoc)
     *
     * @see org.mobicents.protocols.ss7.sccp.SccpStack#getSccpProvider()
     */
    public SccpProvider getSccpProvider() {
        return sccpProvider;
    }

    public SccpManagement getSccpManagement() {
        return sccpManagement;
    }

    public SccpCounters getCounters() {
        return counters;
    }

    /** One observer at a time; null removes it. See {@link SccpManagementObserver}. */
    public void setManagementObserver(SccpManagementObserver managementObserver) {
        this.managementObserver = managementObserver;
    }

    SccpManagementObserver getManagementObserver() {
        return managementObserver;
    }

    public Map<Integer, Mtp3UserPart> getMtp3UserParts() {
        return mtp3UserParts;
    }

    public void setMtp3UserParts(Map<Integer, Mtp3UserPart> mtp3UserPartsTemp) {
        if (mtp3UserPartsTemp != null) {
            this.mtp3UserParts = new ConcurrentHashMap<>(mtp3UserPartsTemp);
        }
    }

    public Mtp3UserPart getMtp3UserPart(int id) {
        return mtp3UserParts.get(id);
    }

    public void setMtp3UserPart(int id, Mtp3UserPart mtp3UserPart) {
        if (mtp3UserPart == null) {
            this.removeMtp3UserPart(id);
        } else {
            this.mtp3UserParts.put(id, mtp3UserPart);
        }
    }

    public void removeMtp3UserPart(int id) {
        this.mtp3UserParts.remove(id);
    }

    public void setRemoveSpc(boolean removeSpc) {
        this.removeSpc = removeSpc;
    }

    public int getDeliveryMessageThreadCount() {
        return this.deliveryTransferMessageThreadCount;
    }

    public void setDeliveryMessageThreadCount(int deliveryMessageThreadCount) throws Exception {
        if (this.isStarted())
            throw new Exception("DeliveryMessageThreadCount parameter can be updated only when SCCP stack is NOT running");

        if (deliveryMessageThreadCount > 0 && deliveryMessageThreadCount <= 100)
            this.deliveryTransferMessageThreadCount = deliveryMessageThreadCount;
    }

    public void setSstTimerDuration_Min(int sstTimerDuration_Min) {
        // 5-10 seconds
        if (sstTimerDuration_Min < 5000)
            sstTimerDuration_Min = 5000;
        if (sstTimerDuration_Min > 10000)
            sstTimerDuration_Min = 10000;
        this.sstTimerDuration_Min = sstTimerDuration_Min;
    }

    public void setSstTimerDuration_Max(int sstTimerDuration_Max) {
        // 10-20 minutes
        if (sstTimerDuration_Max < 600000)
            sstTimerDuration_Max = 600000;
        if (sstTimerDuration_Max > 1200000)
            sstTimerDuration_Max = 1200000;
        this.sstTimerDuration_Max = sstTimerDuration_Max;
    }

    public void setSstTimerDuration_IncreaseFactor(double sstTimerDuration_IncreaseFactor) {
        // acceptable factor from 1 to 4
        if (sstTimerDuration_IncreaseFactor < 1)
            sstTimerDuration_IncreaseFactor = 1;
        if (sstTimerDuration_IncreaseFactor > 4)
            sstTimerDuration_IncreaseFactor = 4;
        this.sstTimerDuration_IncreaseFactor = sstTimerDuration_IncreaseFactor;
    }

    public boolean isRemoveSpc() {
        return this.removeSpc;
    }

    public int getSstTimerDuration_Min() {
        return this.sstTimerDuration_Min;
    }

    public int getSstTimerDuration_Max() {
        return this.sstTimerDuration_Max;
    }

    public double getSstTimerDuration_IncreaseFactor() {
        return this.sstTimerDuration_IncreaseFactor;
    }

    public int getZMarginXudtMessage() {
        return zMarginXudtMessage;
    }

    public void setZMarginXudtMessage(int zMarginXudtMessage) {
        // value from 160 to 255 bytes
        if (zMarginXudtMessage < 160)
            zMarginXudtMessage = 160;
        if (zMarginXudtMessage > 255)
            zMarginXudtMessage = 255;
        this.zMarginXudtMessage = zMarginXudtMessage;
    }

    public int getMaxDataMessage() {
        return maxDataMessage;
    }

    public void setMaxDataMessage(int maxDataMessage) {
        // from 2560 to 3952 bytes
        if (maxDataMessage < 2560)
            maxDataMessage = 2560;
        if (maxDataMessage > 3952)
            maxDataMessage = 3952;
        this.maxDataMessage = maxDataMessage;
    }

    public int getReassemblyTimerDelay() {
        return this.reassemblyTimerDelay;
    }

    public void setReassemblyTimerDelay(int reassemblyTimerDelay) {
        // from 10 to 20 seconds
        if (reassemblyTimerDelay < 10000)
            reassemblyTimerDelay = 10000;
        if (reassemblyTimerDelay > 20000)
            reassemblyTimerDelay = 20000;
        this.reassemblyTimerDelay = reassemblyTimerDelay;
    }

    public int newSegmentationLocalRef() {
        return segmentationLocalRef.incrementAndGet();
    }

    public int newSls() {
        int res = slsCounter.getAndIncrement();
        return res & slsFilter; // sls (0-15) - ITU standard
    }

    public boolean newSelector() {
        return selectorCounter.getAndIncrement() % 2 == 0;
    }

    public boolean isRspProhibitedByDefault() {
        return rspProhibitedByDefault;
    }

    public void setRspProhibitedByDefault(boolean rspProhibitedByDefault) {
        this.rspProhibitedByDefault = rspProhibitedByDefault;
    }

    protected void createSLSTable(int maxSls, int minimumBoundThread) {
        int stream = 0;
        for (int i = 0; i < maxSls; i++) {
            if (stream >= minimumBoundThread) {
                stream = 0;
            }
            slsTable[i] = stream++;
        }
    }

    /*
     * (non-Javadoc)
     *
     * @see org.mobicents.protocols.ss7.sccp.SccpStack#start()
     */
    public void start() throws IllegalStateException {
        logger.info("Starting ...");

        this.messageFactory = new MessageFactoryImpl(this);

        this.sccpProvider = new SccpProviderImpl(this);
        // FIXME: make this configurable
        this.sccpManagement = new SccpManagement(name, sccpProvider, this);
        this.sccpRoutingControl = new SccpRoutingControl(sccpProvider, this);

        this.sccpManagement.setSccpRoutingControl(sccpRoutingControl);
        this.sccpRoutingControl.setSccpManagement(sccpManagement);

        this.router = new RouterImpl(this.name, this);
        this.router.setPersistDir(this.persistDir);
        this.router.start();

        this.sccpResource = new SccpResourceImpl(this.name, this.rspProhibitedByDefault);
        this.sccpResource.setPersistDir(this.persistDir);
        this.sccpResource.start();

        logger.info("Starting routing engine...");
        this.sccpRoutingControl.start();
        logger.info("Starting management ...");
        this.sccpManagement.start();
        logger.info("Starting MSU handler...");

        this.timerExecutors = Executors.newScheduledThreadPool(1);

        // initiating of SCCP delivery executors
        // TODO: we do it for ITU standard, may be we may configure it for other standard's (different SLS count) maxSls and
        // slsFilter values initiating
        int maxSls = 16;
        slsFilter = 0x0f;
        this.slsTable = new int[maxSls];
        this.createSLSTable(maxSls, this.deliveryTransferMessageThreadCount);
        this.msgDeliveryExecutors = new ExecutorService[this.deliveryTransferMessageThreadCount];
        for (int i = 0; i < this.deliveryTransferMessageThreadCount; i++) {
            this.msgDeliveryExecutors[i] = Executors.newFixedThreadPool(1, new DefaultThreadFactory(
                    "SccpTransit-DeliveryExecutor-" + i));
        }

        Iterator<Mtp3UserPart> mtp3Iterator = this.mtp3UserParts.values().iterator();
        while (mtp3Iterator.hasNext()) {
            Mtp3UserPart mup = mtp3Iterator.next();
            mup.addMtp3UserPartListener(this);
        }

        this.state = State.RUNNING;
    }

    /*
     * (non-Javadoc)
     *
     * @see org.mobicents.protocols.ss7.sccp.SccpStack#stop()
     */
    public void stop() {
        if (!isStarted()) {
            logger.warn(String.format("Stack=%s is already stopped", this.name));
            return;
        }

        logger.info("Stopping ...");

        this.state = State.IDLE;

        if (this.msgDeliveryExecutors != null) {
            for (ExecutorService es : this.msgDeliveryExecutors) {
                es.shutdown();
            }
            this.msgDeliveryExecutors = null;
        }

        Iterator<Mtp3UserPart> mtp3Iterator = this.mtp3UserParts.values().iterator();
        while (mtp3Iterator.hasNext()) {
            Mtp3UserPart mup = mtp3Iterator.next();
            mup.removeMtp3UserPartListener(this);
        }

        logger.info("Stopping management...");
        this.sccpManagement.stop();
        logger.info("Stopping routing engine...");
        this.sccpRoutingControl.stop();
        logger.info("Stopping MSU handler...");

        this.sccpResource.stop();

        this.router.stop();

        synchronized (reassemblyCache) {
            this.timerExecutors.shutdownNow();
            reassemblyCache.clear();
        }

    }

    public boolean isStarted() {
        return this.state == State.RUNNING;
    }

    public Router getRouter() {
        return this.router;
    }

    public SccpResource getSccpResource() {
        return sccpResource;
    }

    protected enum State {
        IDLE, CONFIGURED, RUNNING;
    }

    public int calculateUdtFieldsLengthWithoutData(int calledPartyLen, int callingPartyLen) {
        // 8 = 2 (fixed fields length) + 3 (variable fields pointers) + 3 (variable fields lengths)
        return 8 + calledPartyLen + callingPartyLen;
    }

    public int calculateXudtFieldsLengthWithoutData(int calledPartyLen, int callingPartyLen, boolean segmented, boolean importancePresense) {
        // 10 = 3 (fixed fields length) + 4 (variable fields pointers) + 3 (variable fields lengths)
        int res = 10 + calledPartyLen + callingPartyLen;
        if (segmented || importancePresense)
            res++; // optional part present - adding End of optional parameters
        if (segmented)
            res += 6;
        if (importancePresense)
            res += 3;

        return res;
    }

    public int calculateXudtFieldsLengthWithoutData2(int calledPartyLen, int callingPartyLen) {
        int res = 254 - (3 + calledPartyLen + callingPartyLen);
        return res;
    }

    public int calculateLudtFieldsLengthWithoutData(int calledPartyLen, int callingPartyLen, boolean segmented, boolean importancePresense) {
        // 15 = 3 (fixed fields length) + 8 (variable fields pointers) + 4 (variable fields lengths)
        int res = 15 + calledPartyLen + callingPartyLen;
        if (segmented || importancePresense)
            res++; // optional part present - adding End of optional parameters
        if (segmented)
            res += 6;
        if (importancePresense)
            res += 3;

        return res;
    }

    protected void send(SccpDataMessageImpl message) throws IOException {

        if (this.state != State.RUNNING) {
            logger.error("Trying to send SCCP message from SCCP user but SCCP stack is not RUNNING");
            return;
        }

        if (message.getCalledPartyAddress() == null || message.getCallingPartyAddress() == null || message.getData() == null || message.getData().length == 0) {
            throw new IOException("Message to send must has filled CalledPartyAddress, CallingPartyAddress and data fields");
        }

        try {
            this.sccpRoutingControl.routeMssgFromSccpUser(message);
        } catch (IOException e) {
            if (logger.isDebugEnabled()) {
                // log here Exceptions from MTP3 level
                logger.debug("IOException when sending the message to MTP3 level:", e);
            }
            throw e;
        }
    }

    protected int getMaxUserDataLength(SccpAddress calledPartyAddress, SccpAddress callingPartyAddress) {

        GlobalTitle gt = calledPartyAddress.getGlobalTitle();
        int dpc = calledPartyAddress.getSignalingPointCode();
        int ssn = calledPartyAddress.getSubsystemNumber();

        if (calledPartyAddress.getAddressIndicator().pcPresent()) {
            if (this.router.spcIsLocal(dpc)) {
                if (ssn > 0) {
                    // local destination - unlimited length
                    return this.getMaxDataMessage();
                } else if (gt != null) {
                    return getMaxUserDataLengthForGT(calledPartyAddress, callingPartyAddress);
                } else {
                    return 0;
                }
            } else {
                return getMaxUserDataLengthForDpc(dpc, calledPartyAddress, callingPartyAddress);
            }
        } else {
            if (gt != null) {
                return getMaxUserDataLengthForGT(calledPartyAddress, callingPartyAddress);
            } else {
                return 0;
            }
        }
    }

    private int getMaxUserDataLengthForDpc(int dpc, SccpAddress calledPartyAddress, SccpAddress callingPartyAddress) {

        LongMessageRule lmr = this.router.findLongMessageRule(dpc);
        LongMessageRuleType lmrt = LongMessageRuleType.LongMessagesForbidden;
        if (lmr != null)
            lmrt = lmr.getLongMessageRuleType();
        Mtp3ServiceAccessPoint sap = this.router.findMtp3ServiceAccessPoint(dpc, 0);
        if (sap == null) {
            return 0;
        }
        Mtp3UserPart mup = this.getMtp3UserPart(sap.getMtp3Id());
        if (mup == null) {
            return 0;
        }

        try {
            int fieldsLen = 0;
            byte[] cdp = SccpAddressCodec.encode(calledPartyAddress, this.isRemoveSpc());
            byte[] cnp = SccpAddressCodec.encode(callingPartyAddress, this.isRemoveSpc());
            switch (lmrt) {
                case LongMessagesForbidden:
                    fieldsLen = this.calculateUdtFieldsLengthWithoutData(cdp.length, cnp.length);
                    break;
                case LudtEnabled:
                case LudtEnabled_WithSegmentationField:
                    fieldsLen = this.calculateLudtFieldsLengthWithoutData(cdp.length, cnp.length, true, true);
                    break;
                case XudtEnabled:
                    fieldsLen = this.calculateXudtFieldsLengthWithoutData(cdp.length, cnp.length, true, true);
                    int fieldsLen2 = this.calculateXudtFieldsLengthWithoutData2(cdp.length, cnp.length);
                    if (fieldsLen > fieldsLen2)
                        fieldsLen = fieldsLen2;
                    break;
            }

            int availLen = mup.getMaxUserDataLength(dpc) - fieldsLen;
            if ((lmrt == LongMessageRuleType.LongMessagesForbidden || lmrt == LongMessageRuleType.XudtEnabled) && availLen > 255)
                availLen = 255;
            if (lmrt == LongMessageRuleType.XudtEnabled)
                availLen *= 16;
            if (availLen > this.getMaxDataMessage())
                availLen = this.getMaxDataMessage();
            return availLen;

        } catch (IOException e) {
            // this can not occur
            return 0;
        }
    }

    private int getMaxUserDataLengthForGT(SccpAddress calledPartyAddress, SccpAddress callingPartyAddress) {

        Rule rule = this.router.findRule(calledPartyAddress, false);
        if (rule == null) {
            return 0;
        }
        SccpAddress translationAddressPri = this.router.getPrimaryAddress(rule.getPrimaryAddressId());
        if (translationAddressPri == null) {
            return 0;
        }

        return getMaxUserDataLengthForDpc(translationAddressPri.getSignalingPointCode(), calledPartyAddress, callingPartyAddress);
    }

    protected void broadcastChangedSsnState(int affectedSsn, boolean inService) {
        this.sccpManagement.broadcastChangedSsnState(affectedSsn, inService);
    }

    public void removeAllResourses() {

        if (this.state != State.RUNNING) {
            return;
        }

        this.router.removeAllResourses();
        this.sccpResource.removeAllResourses();
    }

    public void onMtp3PauseMessage(Mtp3PausePrimitive msg) {

        logger.warn(String.format("Rx : %s", msg));

        if (this.state != State.RUNNING) {
            logger.error("Cannot consume MTP3 PAUSE message as SCCP stack is not RUNNING");
            return;
        }

        sccpManagement.handleMtp3Pause(msg.getAffectedDpc());
    }

    public void onMtp3ResumeMessage(Mtp3ResumePrimitive msg) {
        logger.warn(String.format("Rx : %s", msg));

        if (this.state != State.RUNNING) {
            logger.error("Cannot consume MTP3 RESUME message as SCCP stack is not RUNNING");
            return;
        }

        sccpManagement.handleMtp3Resume(msg.getAffectedDpc());
    }

    public void onMtp3StatusMessage(Mtp3StatusPrimitive msg) {
        // user part unavailable for another user part (e.g. ISUP): not about the SCCP (Q.714 5.2.2)
        if (msg.getUserPart() >= 0 && msg.getUserPart() != Mtp3._SI_SERVICE_SCCP) {
            if (logger.isDebugEnabled()) {
                logger.debug(String.format("Rx : %s, not for SCCP, ignored", msg));
            }
            return;
        }
        LogThrottle throttle = unavailLog;
        if (msg.getCause() == Mtp3StatusCause.SignallingNetworkCongested) {
            throttle = congLog;
        }
        if (throttle.allow(msg.getAffectedDpc())) {
            logger.warn(String.format("Rx : %s", msg));
        }
        if (this.state != State.RUNNING) {
            logger.error("Cannot consume MTP3 STATUS message as SCCP stack is not RUNNING");
            return;
        }

        sccpManagement.handleMtp3Status(msg.getCause(), msg.getAffectedDpc(), msg.getCongestionLevel());
    }

    public void onMtp3TransferMessage(Mtp3TransferPrimitive mtp3Msg) {

        if (this.state != State.RUNNING) {
            logger.error("Received MTP3TransferPrimitive from lower layer but SCCP stack is not RUNNING");
            return;
        }

        SccpMessageImpl msg = null;
        try {
            // checking if incoming dpc is local
            if (!this.router.spcIsLocal(mtp3Msg.getDpc())) {

                // incoming dpc is not local - trying to find the target SAP and send a message to MTP3 (MTP transit function)
                int dpc = mtp3Msg.getDpc();
                int sls = mtp3Msg.getSls();

                RemoteSignalingPointCode remoteSpc = this.getSccpResource().getRemoteSpcByPC(dpc);
                if (remoteSpc == null) {
                    if (logger.isEnabledFor(Level.WARN)) {
                        logger.warn(String.format("Incoming Mtp3 Message for non-local dpc=%d. But RemoteSpc is not found", dpc));
                    }
                    return;
                }
                if (remoteSpc.isRemoteSpcProhibited()) {
                    if (logger.isEnabledFor(Level.WARN)) {
                        logger.warn(String.format(
                                "Incoming Mtp3 Message for non-local dpc=%d. But RemoteSpc is Prohibited", dpc));
                    }
                    return;
                }
                Mtp3ServiceAccessPoint sap = this.router.findMtp3ServiceAccessPoint(dpc, sls);
                if (sap == null) {
                    if (logger.isEnabledFor(Level.WARN)) {
                        logger.warn(String.format("Incoming Mtp3 Message for non-local dpc=%d / sls=%d. But SAP is not found", dpc, sls));
                    }
                    return;
                }
                Mtp3UserPart mup = this.getMtp3UserPart(sap.getMtp3Id());
                if (mup == null) {
                    if (logger.isEnabledFor(Level.WARN)) {
                        logger.warn(String.format("Incoming Mtp3 Message for non-local dpc=%d / sls=%d. no matching Mtp3UserPart found", dpc, sls));
                    }
                    return;
                }

                mup.sendMessage(mtp3Msg);
                return;
            }

            // process only SCCP messages
            if (mtp3Msg.getSi() != Mtp3._SI_SERVICE_SCCP) {
                logger.warn(String.format("Received Mtp3TransferPrimitive from lower layer with Service Indicator=%d which is not SCCP. Dropping this message", mtp3Msg.getSi()));
                return;
            }

            ByteArrayInputStream bais = new ByteArrayInputStream(mtp3Msg.getData());
            int mt = bais.read();
            if (mt < 0) {
                // same as the former DataInputStream.readUnsignedByte() on an empty payload
                throw new EOFException();
            }
            this.counters.received(mt);
            msg = ((MessageFactoryImpl) sccpProvider.getMessageFactory()).createMessage(mt, mtp3Msg.getOpc(), mtp3Msg.getDpc(), mtp3Msg.getSls(), bais);
            if (msg instanceof SccpNoticeMessageImpl) {
                RemoteSignalingPointCode remoteSpc = this.sccpResource.getRemoteSpcByPC(mtp3Msg.getOpc());
                if (remoteSpc != null)
                    ((RemoteSignalingPointCodeImpl) remoteSpc).noticesReceived.increment();
            }

            if (logger.isDebugEnabled()) {
                logger.debug(String.format("Rx : SCCP message from MTP %s", msg));
            }

            // when segmented messages - make a reassembly operation
            if (msg instanceof SccpSegmentableMessageImpl) {
                SccpSegmentableMessageImpl sgmMsg = (SccpSegmentableMessageImpl) msg;
                SegmentationImpl segm = (SegmentationImpl) sgmMsg.getSegmentation();
                if (segm != null) {
                    // segmentation info is present - segmentation is possible
                    if (segm.isFirstSegIndication() && segm.getRemainingSegments() == 0) {

                        // the single segment - no reassembly is needed
                        sgmMsg.setReceivedSingleSegment();
                    } else {

                        // multiple segments - reassembly is needed
                        if (segm.isFirstSegIndication()) {

                            // first segment
                            sgmMsg.setReceivedFirstSegment();
                            MessageReassemblyProcess msp = new MessageReassemblyProcess(segm.getSegmentationLocalRef(), sgmMsg.getCallingPartyAddress());
                            synchronized (this.reassemblyCache) {
                                if (this.reassemblyCache.put(msp, sgmMsg) != null)
                                    this.counters.reassemblyFailure(); // a repeated first segment
                            }
                            sgmMsg.setMessageReassemblyProcess(msp);
                            msp.startTimer();
                            return;
                        } else {

                            // nonfirst segment
                            MessageReassemblyProcess msp = new MessageReassemblyProcess(segm.getSegmentationLocalRef(), sgmMsg.getCallingPartyAddress());
                            SccpSegmentableMessageImpl sgmMsgFst = null;
                            synchronized (this.reassemblyCache) {
                                sgmMsgFst = this.reassemblyCache.get(msp);
                            }
                            if (sgmMsgFst == null) {
                                // previous segments cache is not found - discard a segment
                                this.counters.reassemblyFailure();
                                if (logger.isEnabledFor(Level.WARN)) {
                                    logger.warn(String.format("Reassembly failed: non-first segment received before first segment. SccpMessageSegment=%s", msg));
                                }
                                return;
                            }
                            if (sgmMsgFst.getRemainingSegments() - 1 != segm.getRemainingSegments()) {
                                // segments bad order
                                this.counters.reassemblyFailure();
                                synchronized (this.reassemblyCache) {
                                    this.reassemblyCache.remove(msp);
                                    MessageReassemblyProcess mspMain = sgmMsgFst.getMessageReassemblyProcess();
                                    if (mspMain != null)
                                        mspMain.stopTimer();
                                }
                                if (logger.isEnabledFor(Level.WARN)) {
                                    logger.warn(String.format("Reassembly failed: next segment order is missing. SccpMessageSegment=%s", msg));
                                }
                                // Q.714 4.1.1.2.3.2: mis-sequencing is an error in message transport
                                this.sccpRoutingControl.sendSccpError(sgmMsgFst, ReturnCauseValue.ERR_IN_MSG_TRANSPORT);
                                return;
                            }

                            if (sgmMsgFst.getRemainingSegments() == 1) {
                                // last segment
                                synchronized (this.reassemblyCache) {
                                    MessageReassemblyProcess mspMain = sgmMsgFst.getMessageReassemblyProcess();
                                    if (mspMain != null)
                                        mspMain.stopTimer();
                                    this.reassemblyCache.remove(msp);
                                }
                                if (sgmMsgFst.getRemainingSegments() != 1)
                                    return;

                                sgmMsgFst.setReceivedNextSegment(sgmMsg);
                                msg = sgmMsgFst;
                            } else {
                                // not last segment
                                sgmMsgFst.setReceivedNextSegment(sgmMsg);
                                return;
                            }
                        }
                    }
                }
            }

            if (msg instanceof SccpAddressedMessageImpl) {
                // CR or connectionless messages
                SccpAddressedMessageImpl msgAddr = (SccpAddressedMessageImpl) msg;

                // adding OPC into CallingPartyAddress if it is absent there and "RouteOnSsn"
                SccpAddress addr = msgAddr.getCallingPartyAddress();
                if (addr != null && addr.getAddressIndicator().getRoutingIndicator() == RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN) {
                    if (!addr.getAddressIndicator().pcPresent()) {
                        // fix: don't remove remote GT if present
                        msgAddr.setCallingPartyAddress(new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, msgAddr.getIncomingOpc(), addr.getGlobalTitle(),
                                addr.getSubsystemNumber()));
                    }
                }

                sccpRoutingControl.routeMssgFromMtp(msgAddr);
            } else {
                // TODO: implement non-addresses message processing (these are
                // connected-oriented messages in the connected phase)
                if (msg == null)
                    this.counters.syntaxError(); // unknown message type
                logger.warn(String
                        .format("Rx SCCP message which is not instance of SccpAddressedMessage or SccpSegmentableMessage. Will be dropped. Message=%s",
                                msg));
            }
        } catch (IOException e) {
            if (msg == null)
                this.counters.syntaxError(); // not decoded; an IOException after decoding is a sending error
            // Malformed input from the network: one line per message, no stack trace, so it cannot flood the log.
            logger.warn(String.format("Dropped malformed SCCP message from opc=%d: %s", mtp3Msg.getOpc(), e));
        } catch (RuntimeException e) {
            // Not a decode error (decoders report those as IOException): keep the stack trace for diagnosis.
            logger.error(String.format("Error while processing SCCP message from opc=%d", mtp3Msg.getOpc()), e);
        }
    }

    public class MessageReassemblyProcess implements Runnable {
        private int segmentationLocalRef;
        private SccpAddress callingPartyAddress;

        private Future timer;

        public MessageReassemblyProcess(int segmentationLocalRef, SccpAddress callingPartyAddress) {
            this.segmentationLocalRef = segmentationLocalRef;
            this.callingPartyAddress = callingPartyAddress;
        }

        @Override
        public boolean equals(Object obj) {
            if (obj == null)
                return false;
            if (!(obj instanceof MessageReassemblyProcess))
                return false;
            MessageReassemblyProcess x = (MessageReassemblyProcess) obj;
            if (this.segmentationLocalRef != x.segmentationLocalRef)
                return false;

            if (this.callingPartyAddress == null || x.callingPartyAddress == null)
                return false;

            return this.callingPartyAddress.equals(x.callingPartyAddress);
        }

        @Override
        public int hashCode() {
            return this.segmentationLocalRef;
        }

        public void startTimer() {
            this.timer = timerExecutors.schedule(this, reassemblyTimerDelay, TimeUnit.MILLISECONDS);
        }

        public void stopTimer() {
            if (this.timer != null) {
                this.timer.cancel(false);
                this.timer = null;
            }
        }

        public void run() {
            SccpSegmentableMessageImpl msg = null;
            synchronized (reassemblyCache) {
                msg = reassemblyCache.remove(this);
                if (msg == null)
                    return;

                msg.cancelSegmentation();
            }
            counters.reassemblyFailure();

            try {
                // Q.714 4.1.1.2.3.2: T(reass) expiry is an error in message transport
                sccpRoutingControl.sendSccpError(msg, ReturnCauseValue.ERR_IN_MSG_TRANSPORT);
            } catch (IOException e) {
                logger.warn("IOException when sending an error message", e);
            }
        }
    }
}
