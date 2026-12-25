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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.mtp.Mtp3;
import org.mobicents.protocols.ss7.mtp.Mtp3UserPart;
import org.mobicents.protocols.ss7.sccp.LoadSharingAlgorithm;
import org.mobicents.protocols.ss7.sccp.LongMessageRule;
import org.mobicents.protocols.ss7.sccp.LongMessageRuleType;
import org.mobicents.protocols.ss7.sccp.Mtp3ServiceAccessPoint;
import org.mobicents.protocols.ss7.sccp.RemoteSignalingPointCode;
import org.mobicents.protocols.ss7.sccp.RemoteSubSystem;
import org.mobicents.protocols.ss7.sccp.Rule;
import org.mobicents.protocols.ss7.sccp.RuleType;
import org.mobicents.protocols.ss7.sccp.SccpListener;
import org.mobicents.protocols.ss7.sccp.impl.message.EncodingResultData;
import org.mobicents.protocols.ss7.sccp.impl.message.MessageFactoryImpl;
import org.mobicents.protocols.ss7.sccp.impl.message.SccpAddressedMessageImpl;
import org.mobicents.protocols.ss7.sccp.impl.message.SccpDataMessageImpl;
import org.mobicents.protocols.ss7.sccp.impl.message.SccpMessageImpl;
import org.mobicents.protocols.ss7.sccp.impl.message.SccpNoticeMessageImpl;
import org.mobicents.protocols.ss7.sccp.impl.parameter.HopCounterImpl;
import org.mobicents.protocols.ss7.sccp.impl.parameter.ParameterFactoryImpl;
import org.mobicents.protocols.ss7.sccp.message.SccpDataMessage;
import org.mobicents.protocols.ss7.sccp.message.SccpNoticeMessage;
import org.mobicents.protocols.ss7.sccp.parameter.HopCounter;
import org.mobicents.protocols.ss7.sccp.parameter.ReturnCause;
import org.mobicents.protocols.ss7.sccp.parameter.ReturnCauseValue;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;

/**
 *
 * @author amit bhayani
 * @author sergey vetyutnev
 *
 */
public class SccpRoutingControl {
    private static final Logger logger = Logger.getLogger(SccpRoutingControl.class);

    private SccpStackImpl sccpStackImpl = null;
    private SccpProviderImpl sccpProviderImpl = null;

    private SccpManagement sccpManagement = null;

    private MessageFactoryImpl messageFactory;

    // GTT to a prohibited remote SPC is logged once per minute and SPC
    private final LogThrottle prohibitedSpcLog = new LogThrottle(60000);

    public SccpRoutingControl(SccpProviderImpl sccpProviderImpl, SccpStackImpl sccpStackImpl) {
        this.messageFactory = sccpStackImpl.messageFactory;
        this.sccpProviderImpl = sccpProviderImpl;
        this.sccpStackImpl = sccpStackImpl;
    }

    public SccpManagement getSccpManagement() {
        return sccpManagement;
    }

    public void setSccpManagement(SccpManagement sccpManagement) {
        this.sccpManagement = sccpManagement;
    }

    public void start() {
        // NOP for now

    }

    public void stop() {
        // NOP for now

    }

    protected void routeMssgFromMtp(SccpAddressedMessageImpl msg) throws IOException {
        // TODO if the local SCCP or node is in an overload condition, SCRC
        // shall inform SCMG

        SccpAddress calledPartyAddress = msg.getCalledPartyAddress();
        RoutingIndicator ri = calledPartyAddress.getAddressIndicator().getRoutingIndicator();
        switch (ri) {
            case ROUTING_BASED_ON_DPC_AND_SSN:
                this.deliverToLocalSubsystem(msg, calledPartyAddress.getSubsystemNumber(), true);
                break;
            case ROUTING_BASED_ON_GLOBAL_TITLE:
                this.translationFunction(msg);
                break;
            default:
                // This can never happen
                logger.error(String.format("Invalid Routing Indicator received for message=%s from MTP3", msg));
                break;
        }
    }

    protected void routeMssgFromSccpUser(SccpAddressedMessageImpl msg) throws IOException {
        this.route(msg);
    }

    /** Sends to MTP. Returns null if sent, otherwise why not. */
    protected ReturnCauseValue send(SccpMessageImpl message) throws IOException {
        LongMessageRule rule = this.sccpStackImpl.router.findLongMessageRule(message.getOutgoingDpc());
        return this.send(message, message.getSls(), rule == null ? LongMessageRuleType.LongMessagesForbidden : rule.getLongMessageRuleType());
    }

    protected ReturnCauseValue sendManagementMessage(SccpDataMessageImpl message) throws Exception {
        return this.send(message, 0, LongMessageRuleType.LongMessagesForbidden);
    }

    private ReturnCauseValue send(SccpMessageImpl message, int sls, LongMessageRuleType longMessageRuleType) throws IOException {
        int dpc = message.getOutgoingDpc();

        Mtp3ServiceAccessPoint sap = this.sccpStackImpl.router.findMtp3ServiceAccessPoint(dpc, sls);
        if (sap == null) {
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("SccpMessage for sending=%s but no matching dpc=%d & sls=%d SAP found", message, dpc, sls));
            }
            return ReturnCauseValue.SCCP_FAILURE;
        }

        Mtp3UserPart mup = this.sccpStackImpl.getMtp3UserPart(sap.getMtp3Id());
        if (mup == null) {
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("SccpMessage for sending=%s but no matching Mtp3UserPart found for Id=%d", message, sap.getMtp3Id()));
            }
            return ReturnCauseValue.SCCP_FAILURE;
        }

        EncodingResultData erd = message.encode(this.sccpStackImpl, longMessageRuleType, mup.getMaxUserDataLength(dpc), logger);
        switch (erd.getEncodingResult()) {
            case Success:
                if (erd.getSolidData() != null) {
                    // nonsegmented data
                    this.sendToMtp3(message, mup, sap, dpc, sls, erd.getSolidData());
                } else {
                    // segmented data, not possible for a management message
                    for (byte[] segment : erd.getSegementedData()) {
                        this.sendToMtp3(message, mup, sap, dpc, sls, segment);
                    }
                }
                return null;

            case ReturnFailure:
                return erd.getReturnCause();

            default:
                String em = String.format("Error %s when encoding a SccpMessage: %s", erd.getEncodingResult(), message);
                logger.warn(em);
                throw new IOException(em);
        }
    }

    private void sendToMtp3(SccpMessageImpl message, Mtp3UserPart mup, Mtp3ServiceAccessPoint sap, int dpc, int sls, byte[] data) throws IOException {
        mup.sendMessage(mup.getMtp3TransferPrimitiveFactory().createMtp3TransferPrimitive(Mtp3._SI_SERVICE_SCCP, sap.getNi(), 0, sap.getOpc(), dpc,
                sls, data));
        this.sccpStackImpl.counters.sent(message.getType());
    }

    /** Global title translation: replaces the called address by a target of the matching rule and routes the message. */
    private void translationFunction(SccpAddressedMessageImpl msg) throws IOException {

        // checking for hop counter
        if (!msg.reduceHopCounter()) {
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("Received SccpMessage for Translation but hop counter violation detected, SccpMessage=%s", msg));
            }
            this.sendSccpError(msg, ReturnCauseValue.HOP_COUNTER_VIOLATION);
            return;
        }

        SccpAddress calledPartyAddress = msg.getCalledPartyAddress();
        Rule rule = this.sccpStackImpl.router.findRule(calledPartyAddress, msg.getIsMtpOriginated());
        if (rule == null) {
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("Received SccpMessage for Translation but no matching Rule found for local routing, SccpMessage=%s", msg));
            }
            // Translation failed return error
            this.sendSccpError(msg, ReturnCauseValue.NO_TRANSLATION_FOR_ADDRESS);
            return;
        }

        SccpAddress target = this.findTarget(msg, rule);
        if (target == null) {
            return; // the error has been sent
        }

        // translate address
        SccpAddress address = rule.translate(calledPartyAddress, target);
        msg.setCalledPartyAddress(address);
        if (logger.isDebugEnabled()) {
            logger.debug(String.format("CalledPartyAddress after translation = %s", address));
        }

        // routing procedures then continue's
        this.route(msg);
    }

    /** The target of the rule that takes this message. If none can, the error is sent to the originator and null is returned. */
    private SccpAddress findTarget(SccpAddressedMessageImpl msg, Rule rule) throws IOException {
        SccpAddress primary = this.sccpStackImpl.router.getPrimaryAddress(rule.getPrimaryAddressId());
        ReturnCauseValue primaryError = this.checkTarget(msg, rule, primary, "primary");
        if (primaryError == ReturnCauseValue.NO_TRANSLATION_FOR_ADDRESS) {
            this.sendSccpError(msg, primaryError);
            return null;
        }

        SccpAddress secondary = null;
        ReturnCauseValue secondaryError = null;
        if (rule.getRuleType() != RuleType.Solitary) {
            secondary = this.sccpStackImpl.router.getBackupAddress(rule.getSecondaryAddressId());
            secondaryError = this.checkTarget(msg, rule, secondary, "secondary");
            if (secondaryError == ReturnCauseValue.NO_TRANSLATION_FOR_ADDRESS) {
                this.sendSccpError(msg, secondaryError);
                return null;
            }
        }

        if (rule.getRuleType() == RuleType.Sgls) {
            return this.findSglsTarget(msg, rule, primary, primaryError, secondary, secondaryError);
        }

        boolean primaryUsable = primaryError == null;
        boolean secondaryUsable = secondary != null && secondaryError == null;
        if (!primaryUsable && !secondaryUsable) {
            // no better one: a target whose SCCP is reported unavailable still gets the message
            primaryUsable = primaryError == ReturnCauseValue.SCCP_FAILURE;
            secondaryUsable = secondaryError == ReturnCauseValue.SCCP_FAILURE;
        }

        if (primaryUsable) {
            if (secondaryUsable && rule.getRuleType() == RuleType.Loadshared) {
                return this.isPrimarySelected(msg, rule) ? primary : secondary;
            }
            return primary;
        }
        if (secondaryUsable) {
            return secondary;
        }
        this.countFailed(primary, secondary, Collections.<Integer>emptyList());
        this.sendSccpError(msg, primaryError);
        return null;
    }

    /** Shares the messages by SLS between primary, secondary and the load share table. */
    private SccpAddress findSglsTarget(SccpAddressedMessageImpl msg, Rule rule, SccpAddress primary, ReturnCauseValue primaryError,
                                       SccpAddress secondary, ReturnCauseValue secondaryError) throws IOException {
        List<SccpAddress> usable = new ArrayList<>();
        List<SccpAddress> withoutSccp = new ArrayList<>(); // their SCCP is reported unavailable
        addTarget(primary, primaryError, usable, withoutSccp);
        addTarget(secondary, secondaryError, usable, withoutSccp);
        for (Integer id : rule.getLoadShareTable()) {
            SccpAddress target = this.sccpStackImpl.router.getBackupAddress(id);
            addTarget(target, this.checkTarget(msg, rule, target, "sgls"), usable, withoutSccp);
        }

        if (usable.isEmpty()) {
            usable = withoutSccp; // no better one, as above
        }
        if (usable.isEmpty()) {
            this.countFailed(primary, secondary, rule.getLoadShareTable());
            this.sendSccpError(msg, ReturnCauseValue.SCCP_FAILURE);
            return null;
        }
        return usable.get(msg.getSls() % usable.size());
    }

    private static void addTarget(SccpAddress target, ReturnCauseValue error, List<SccpAddress> usable, List<SccpAddress> withoutSccp) {
        if (error == null) {
            usable.add(target);
        } else if (error == ReturnCauseValue.SCCP_FAILURE) {
            withoutSccp.add(target);
        }
    }

    /**
     * Why the target can't take the message, null if it can: NO_TRANSLATION_FOR_ADDRESS (not configured correctly),
     * MTP_FAILURE, SUBSYSTEM_FAILURE or SCCP_FAILURE (reported by MTP-STATUS, only looked at when routing on GT).
     */
    private ReturnCauseValue checkTarget(SccpAddressedMessageImpl msg, Rule rule, SccpAddress target, String name) {
        if (target == null) {
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("Received SccpMessage=%s for Translation but no matching %s Address defined for Rule=%s for routing", msg, name, rule));
            }
            return ReturnCauseValue.NO_TRANSLATION_FOR_ADDRESS;
        }
        if (!target.getAddressIndicator().pcPresent()) {
            // destination PC is absent - bad rule
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("Received SccpMessage=%s for Translation but no PC is present for %s Address ", msg, name));
            }
            return ReturnCauseValue.NO_TRANSLATION_FOR_ADDRESS;
        }

        int pc = target.getSignalingPointCode();
        int ssn = target.getSubsystemNumber();
        if (ssn == 0) {
            ssn = msg.getCalledPartyAddress().getSubsystemNumber();
        }

        if (this.sccpStackImpl.router.spcIsLocal(pc)) {
            // destination PC is local
            if (ssn == 1 || this.sccpProviderImpl.getSccpListener(ssn) != null) {
                return null;
            }
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("Received SccpMessage=%s for Translation but no local SSN = %d (pc=%d) is present for %s Address", msg, ssn, pc, name));
            }
            return ReturnCauseValue.SUBSYSTEM_FAILURE;
        }

        // Check if the DPC is prohibited
        RemoteSignalingPointCode remoteSpc = this.sccpStackImpl.getSccpResource().getRemoteSpcByPC(pc);
        if (remoteSpc == null) {
            if (logger.isInfoEnabled()) {
                logger.info(String.format("Received SccpMessage=%s for Translation but no %s Remote Signaling Pointcode = %d resource defined", msg, name, pc));
            }
            return ReturnCauseValue.NO_TRANSLATION_FOR_ADDRESS;
        }
        if (remoteSpc.isRemoteSpcProhibited()) {
            if (logger.isEnabledFor(Level.WARN) && prohibitedSpcLog.allow(remoteSpc.getRemoteSpc())) {
                logger.warn(String.format("Received SccpMessage=%s for Translation but %s Remote Signaling Pointcode = %d is prohibited", msg, name, pc));
            }
            return ReturnCauseValue.MTP_FAILURE;
        }

        if (target.getAddressIndicator().getRoutingIndicator() != RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN) {
            return remoteSpc.isRemoteSccpProhibited() ? ReturnCauseValue.SCCP_FAILURE : null;
        }
        if (ssn == 1) {
            return null;
        }
        RemoteSubSystem remoteSubSystem = this.sccpStackImpl.getSccpResource().getRemoteSsn(pc, ssn);
        if (remoteSubSystem == null) {
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("Received SccpMessage=%s for Translation but no %s Remote SubSystem = %d (dpc=%d) resource defined ", msg, name,
                        ssn, pc));
            }
            return ReturnCauseValue.NO_TRANSLATION_FOR_ADDRESS;
        }
        if (remoteSubSystem.isRemoteSsnProhibited()) {
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("Received SccpMessage=%s for Translation but %s Remote SubSystem = %d (dpc=%d) is prohibited ", msg, name,
                        ssn, pc));
            }
            return ReturnCauseValue.SUBSYSTEM_FAILURE;
        }
        return null;
    }

    private boolean isPrimarySelected(SccpAddressedMessageImpl msg, Rule rule) {
        return msg.getSccpCreatesSls() ? this.sccpStackImpl.newSelector() : this.selectLoadSharingRoute(rule.getLoadSharingAlgorithm(), msg);
    }

    private boolean selectLoadSharingRoute(LoadSharingAlgorithm loadSharingAlgo, SccpAddressedMessageImpl msg) {
        int sls = msg.getSls();
        switch (loadSharingAlgo) {
            case Bit4:
                return (sls & 0x10) == 0;
            case Bit3:
                return (sls & 0x08) == 0;
            case Bit2:
                return (sls & 0x04) == 0;
            case Bit1:
                return (sls & 0x02) == 0;
            case Bit0:
                return (sls & 0x01) == 0;
            default:
                // TODO: implement complicated algorithms for selecting a destination
                // (CallingPartyAddress & SLS depended)
                // Look at Q.715 8.1.3 - active loadsharing
                return true;
        }
    }

    /** A message that found no usable target counts once at each point code of the targets. */
    private void countFailed(SccpAddress primary, SccpAddress secondary, List<Integer> loadShareTable) {
        Set<Integer> pointCodes = new HashSet<>();
        pointCodes.add(primary.getSignalingPointCode());
        if (secondary != null) {
            pointCodes.add(secondary.getSignalingPointCode());
        }
        for (Integer id : loadShareTable) {
            SccpAddress address = this.sccpStackImpl.router.getBackupAddress(id);
            if (address != null) {
                pointCodes.add(address.getSignalingPointCode());
            }
        }
        for (Integer pointCode : pointCodes) {
            RemoteSignalingPointCode remoteSpc = this.sccpStackImpl.getSccpResource().getRemoteSpcByPC(pointCode);
            if (remoteSpc != null) {
                ((RemoteSignalingPointCodeImpl) remoteSpc).messagesFailed.increment();
            }
        }
    }

    /** Routes on the called address, Q.714 2.2.2: to a local subsystem, to the translation function or to MTP. */
    private void route(SccpAddressedMessageImpl msg) throws IOException {
        SccpAddress calledPartyAddress = msg.getCalledPartyAddress();
        boolean pcPresent = calledPartyAddress.getAddressIndicator().pcPresent();

        if (pcPresent && !this.sccpStackImpl.router.spcIsLocal(calledPartyAddress.getSignalingPointCode())) {
            // DPC present but its not local pointcode. This message should be Tx to MTP
            this.routeToRemotePointCode(msg);
        } else if (pcPresent && calledPartyAddress.getSubsystemNumber() > 0) {
            // This message is for local routing.
            // if a non-zero SSN is present but not the GT (case 2 a) of 2.2.2), then the message is passed based on the
            // message type to either connection-oriented control or connectionless control and based on the availability
            // of the subsystem;
            this.deliverToLocalSubsystem(msg, calledPartyAddress.getSubsystemNumber(), false);
        } else if (calledPartyAddress.getGlobalTitle() == null) {
            if (pcPresent) {
                // if an SSN equal to zero is present but not a GT (case 2 d) of 2.2.2), then the address information is
                // incomplete and the message shall be discarded. This abnormality is similar to the one described in
                // 3.8.3.3, item 1) b6.
                logger.error(String.format("Received SCCPMessage=%s for routing, but neither SSN nor GT present", msg));
            } else if (logger.isEnabledFor(Level.WARN)) {
                // No DPC, and no GT. This is insufficient information
                logger.warn(String.format("Received SccpMessage=%s for routing from local SCCP user part but no pointcode and no GT or SSN included", msg));
            }
            this.sendSccpError(msg, ReturnCauseValue.NO_TRANSLATION_FOR_NATURE);
        } else if (calledPartyAddress.isTranslated()) {
            // Called address already translated once. This is loop condition and error
            logger.error(String.format("Dropping message. Received SCCPMessage=%s for routing but CalledPartyAddress is already translated once", msg));
            this.sendSccpError(msg, ReturnCauseValue.SCCP_FAILURE);
        } else {
            // if the GT is present but no SSN or a zero SSN is present (case 2 b) of 2.2.2), then the message is passed to
            // the translation function;
            // If the DPC is not present, (case 3 of 2.2.2), then a global title translation is required before the message
            // can be sent out. Translation results in a DPC and possibly a new SSN or new GT or both.
            this.translationFunction(msg);
        }
    }

    private void routeToRemotePointCode(SccpAddressedMessageImpl msg) throws IOException {
        SccpAddress calledPartyAddress = msg.getCalledPartyAddress();
        int dpc = calledPartyAddress.getSignalingPointCode();
        int ssn = calledPartyAddress.getSubsystemNumber();

        // Check if the DPC is not prohibited
        RemoteSignalingPointCodeImpl remoteSpc = (RemoteSignalingPointCodeImpl) this.sccpStackImpl.getSccpResource().getRemoteSpcByPC(dpc);
        if (remoteSpc == null) {
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("Received SccpMessage=%s for routing but no Remote Signaling Pointcode = %d resource defined ", msg, dpc));
            }
            this.sendSccpError(msg, ReturnCauseValue.SCCP_FAILURE);
            return;
        }
        if (remoteSpc.isRemoteSpcProhibited()) {
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("Received SccpMessage=%s for routing but Remote Signaling Pointcode = %d is prohibited", msg, dpc));
            }
            remoteSpc.messagesFailed.increment();
            this.sendSccpError(msg, ReturnCauseValue.MTP_FAILURE);
            return;
        }

        if (ssn <= 1 && calledPartyAddress.getGlobalTitle() == null) {
            logger.error(String.format("Received SCCPMessage=%s for routing, but no GT is present and SSN = %d can't be routed on", msg, ssn));
            this.sendSccpError(msg, ReturnCauseValue.NO_TRANSLATION_FOR_NATURE);
            return;
        }

        if (ssn > 1 && calledPartyAddress.getAddressIndicator().getRoutingIndicator() == RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN) {
            // if a non-zero SSN is present but not the GT (case 2 a) of 2.2.2), then the called party address provided shall
            // contain this SSN and the routing indicator shall be set to "Route on SSN"; See 2.2.2.1 point 2 of ITU-T Q.714
            // If routing based on SSN, check remote SSN is available
            RemoteSubSystem remoteSsn = this.sccpStackImpl.getSccpResource().getRemoteSsn(dpc, ssn);
            if (remoteSsn == null) {
                if (logger.isEnabledFor(Level.WARN)) {
                    logger.warn(String.format("Received SCCPMessage=%s for routing, but no Remote SubSystem = %d resource defined ", msg, ssn));
                }
                remoteSpc.messagesFailed.increment();
                this.sendSccpError(msg, ReturnCauseValue.SCCP_FAILURE);
                return;
            }
            if (remoteSsn.isRemoteSsnProhibited()) {
                if (logger.isEnabledFor(Level.WARN)) {
                    logger.warn(String.format("Routing of Sccp Message=%s failed as Remote SubSystem = %d is prohibited ", msg, ssn));
                }
                remoteSpc.messagesFailed.increment();
                this.sendSccpError(msg, ReturnCauseValue.SUBSYSTEM_FAILURE);
                return;
            }
        }

        // if the GT is present but no SSN or a zero SSN is present (case 2 b) of 2.2.2), then the DPC identifies where the
        // global title translation occurs. The called party address provided shall contain this GT and the routing
        // indicator shall be set to "Route on GT"; See 2.2.2.1 point 3 of ITU-T Q.714
        this.sendMessageToMtp(msg, remoteSpc);
    }

    /** @param fromMtp the message comes directly from MTP: the SCMG is told if the subsystem is not available, so that it can answer with an SSP */
    private void deliverToLocalSubsystem(SccpAddressedMessageImpl msg, int ssn, boolean fromMtp) throws IOException {
        if (ssn == 1) {
            // This is for management
            if (msg instanceof SccpDataMessage) {
                this.sccpManagement.onManagementMessage((SccpDataMessage) msg);
            }
            return;
        }

        SccpListener listener = this.sccpProviderImpl.getSccpListener(ssn);
        if (listener == null) {
            if (fromMtp) {
                // SCCP user with received SSN is not available - Notify Management
                this.sccpManagement.recdMsgForProhibitedSsn(msg, ssn);
            }
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("Received SccpMessage=%s %s but the SSN is not available for local routing", msg, fromMtp ? "from MTP" : "for routing"));
            }
            this.sendSccpError(msg, ReturnCauseValue.SUBSYSTEM_FAILURE);
            return;
        }

        try {
            // JIC: user may behave bad and throw something here.
            if (msg instanceof SccpDataMessage) {
                if (logger.isDebugEnabled()) {
                    logger.debug(String.format("Local deliver : SCCP Data Message=%s", msg));
                }
                this.deliverMessageToSccpUser(listener, (SccpDataMessage) msg);
            } else if (msg instanceof SccpNoticeMessage) {
                if (logger.isDebugEnabled()) {
                    logger.debug(String.format("Local deliver : SCCP Notice Message=%s", msg));
                }
                listener.onNotice((SccpNoticeMessage) msg);
            } else {
                // TODO: process connection-oriented messages
            }
        } catch (Exception e) {
            if (logger.isEnabledFor(Level.WARN)) {
                logger.warn(String.format("Exception from the listener side when delivering SccpData to ssn=%d: Message=%s", ssn, msg), e);
            }
        }
    }

    private void deliverMessageToSccpUser(SccpListener listener, SccpDataMessage msg) {
        if (msg.getIsMtpOriginated()) {
            listener.onMessage(msg);
        } else {
            // we need to make asynch delivering for local user originated messages
            int seqControl = msg.getSls() & this.sccpStackImpl.slsFilter;
            this.sccpStackImpl.msgDeliveryExecutors[this.sccpStackImpl.slsTable[seqControl]].execute(() -> this.deliverLocalMessage(listener, msg));
        }
    }

    private void deliverLocalMessage(SccpListener listener, SccpDataMessage msg) {
        if (!this.sccpStackImpl.isStarted()) {
            logger.error(String.format("Received SccpDataMessage=%s but SccpStack is not started. Message will be dropped", msg));
            return;
        }
        try {
            listener.onMessage(msg);
        } catch (Exception e) {
            logger.error("Exception while delivering system messages to the SCCP-user: ", e);
        }
    }

    private void sendMessageToMtp(SccpAddressedMessageImpl msg, RemoteSignalingPointCodeImpl remoteSpc) throws IOException {
        if (logger.isDebugEnabled()) {
            logger.debug(String.format("Tx : SCCP Message=%s", msg));
        }
        msg.setOutgoingDpc(msg.getCalledPartyAddress().getSignalingPointCode());

        ReturnCauseValue error;
        boolean sent = false;
        try {
            error = this.send(msg);
            sent = error == null;
        } finally {
            (sent ? remoteSpc.messagesSent : remoteSpc.messagesFailed).increment();
        }
        if (error != null) {
            this.sendSccpError(msg, error);
        }
    }

    protected void sendSccpError(SccpAddressedMessageImpl msg, ReturnCauseValue returnCauseInt) throws IOException {
        this.sccpStackImpl.counters.routingFailure(returnCauseInt);

        // sending only if "ReturnMessageOnError" flag of the origin message
        if (!msg.getReturnMessageOnError())
            return;
        // TODO: Implement return errors for connection-oriented messages
        if (!(msg instanceof SccpDataMessageImpl))
            return;

        // in case we did not consume and this message has arrived from
        // other end.... we have to reply in some way Q.714 4.2 for now
        SccpNoticeMessageImpl notice = this.createNotice((SccpDataMessageImpl) msg, returnCauseInt);
        if (msg.getIsMtpOriginated()) {
            // send to MTP3
            if (logger.isDebugEnabled()) {
                logger.debug(String.format("sendSccpError to a remote user: SCCP Message=%s", msg));
            }
            this.route(notice);
            return;
        }

        // deliver locally
        if (logger.isDebugEnabled()) {
            logger.debug(String.format("sendSccpError to a local user: SCCP Message=%s", msg));
        }
        SccpListener listener = this.sccpProviderImpl.getSccpListener(msg.getOriginLocalSsn());
        if (listener != null) {
            try {
                listener.onNotice(notice);
            } catch (Exception e) {
                if (logger.isEnabledFor(Level.WARN)) {
                    logger.warn(String.format("Exception from the listener side when delivering SccpNotice to ssn=%d: Message=%s", msg.getOriginLocalSsn(), msg), e);
                }
            }
        }
    }

    /** The UDTS, XUDTS or LUDTS that returns the message to its originator. */
    private SccpNoticeMessageImpl createNotice(SccpDataMessageImpl msg, ReturnCauseValue cause) {
        ReturnCause returnCause = ((ParameterFactoryImpl) this.sccpProviderImpl.getParameterFactory()).createReturnCause(cause);
        HopCounter hopCounter = msg.getHopCounter();
        if (hopCounter != null && hopCounter.getValue() <= HopCounter.COUNT_LOW) {
            // Q.713 3.18: 15 to 1; the exhausted counter of a hop counter violation would make the XUDTS invalid
            hopCounter = new HopCounterImpl(HopCounter.COUNT_HIGH);
        }
        return (SccpNoticeMessageImpl) messageFactory.createNoticeMessage(msg.getType(), returnCause, msg.getCallingPartyAddress(),
                msg.getCalledPartyAddress(), msg.getData(), hopCounter, msg.getImportance());
    }
}
