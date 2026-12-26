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
package org.mobicents.protocols.ss7.m3ua.impl;

import org.mobicents.protocols.ss7.m3ua.Asp;
import org.mobicents.protocols.ss7.m3ua.ExchangeType;
import org.mobicents.protocols.ss7.m3ua.Functionality;
import org.mobicents.protocols.ss7.m3ua.IPSPType;
import org.mobicents.protocols.ss7.m3ua.impl.fsm.FSM;
import org.mobicents.protocols.ss7.m3ua.message.MessageClass;
import org.mobicents.protocols.ss7.m3ua.message.MessageType;
import org.mobicents.protocols.ss7.m3ua.message.mgmt.Error;
import org.mobicents.protocols.ss7.m3ua.parameter.ErrorCode;
import org.mobicents.protocols.ss7.m3ua.parameter.RoutingContext;
import org.mobicents.protocols.ss7.m3ua.parameter.TrafficModeType;

/**
 *
 * @author amit bhayani
 *
 */
public abstract class MessageHandler {

    protected AspFactoryImpl aspFactoryImpl = null;

    public MessageHandler(AspFactoryImpl aspFactoryImpl) {
        this.aspFactoryImpl = aspFactoryImpl;
    }

    protected void sendError(RoutingContext rc, ErrorCode errorCode) {
        Error error = (Error) this.aspFactoryImpl.messageFactory.createMessage(MessageClass.MANAGEMENT, MessageType.ERROR);
        error.setErrorCode(errorCode);
        if (rc != null) {
            error.setRoutingContext(rc);
        }
        this.aspFactoryImpl.write(error);
    }

    /**
     * Gets the ASP for any ASP Traffic Maintenance, Management, Signalling
     * Network Management and Transfer m3ua message's received which has null
     * Routing Context
     *
     * @return
     */
    protected AspImpl getAspForNullRc() {
        // We know if null RC, ASP cannot be shared and AspFactory will
        // have only one ASP

        if (this.aspFactoryImpl.aspList.size() != 1) {
            // size 0: no ASP available
            // size > 1: ASP cannot be shared under null RC
            if (this.aspFactoryImpl.aspList.size() > 1) {
                // verify that AS to which this ASP is added is also having null
                // RC or this asp is not shared by any other AS in which case we
                // know messages are intended for same AS

                ErrorCode errorCodeObj = this.aspFactoryImpl.parameterFactory
                        .createErrorCode(ErrorCode.Invalid_Routing_Context);
                sendError(null, errorCodeObj);
            }
            return null;
        }

        return (AspImpl) this.aspFactoryImpl.aspList.get(0);
    }

    protected FSM getAspFSMForRxPayload(AspImpl aspImpl) {
        FSM fsm = null;
        if (aspFactoryImpl.getFunctionality() == Functionality.AS
                || (aspFactoryImpl.getFunctionality() == Functionality.SGW && aspFactoryImpl.getExchangeType() == ExchangeType.DE)
                || (aspFactoryImpl.getFunctionality() == Functionality.IPSP && aspFactoryImpl.getExchangeType() == ExchangeType.DE)
                || (aspFactoryImpl.getFunctionality() == Functionality.IPSP
                && aspFactoryImpl.getExchangeType() == ExchangeType.SE && aspFactoryImpl.getIpspType() == IPSPType.CLIENT)) {
            fsm = aspImpl.getLocalFSM();

        } else {
            fsm = aspImpl.getPeerFSM();
        }

        return fsm;
    }

    /**
     * Sends ASP Active, unless the AS is in Override mode and another ASP is active. True if this ASP is to go to
     * ACTIVE_SENT: if the last ASP Active is less than 2 s old, it is sent on the ACTIVE_SENT timeout instead.
     */
    protected boolean activate(AspImpl aspImpl) {
        // If its loadshare, we want to send ASP_ACTIVE else if its
        // Override and there is already one ACTIVE, we leave this one
        // as INACTIVE

        AsImpl asImpl = (AsImpl) aspImpl.getAs();

        // By default we assume Traffic Mode is Loadshare
        if (asImpl.getTrafficModeType() == null || asImpl.getTrafficModeType().getMode() == TrafficModeType.Loadshare) {
            // Activate this ASP
            this.aspFactoryImpl.sendAspActive(asImpl);
            return true;
        } else if (asImpl.getTrafficModeType().getMode() == TrafficModeType.Override) {

            for (Asp asp : asImpl.appServerProcs) {
                AspImpl asptemp = (AspImpl) asp;
                FSM fsm = asptemp.getLocalFSM();
                AspState aspState = AspState.getState(fsm.getState().getName());

                if (!asptemp.getName().equals(aspImpl.getName())
                        && (aspState == AspState.ACTIVE_SENT || aspState == AspState.ACTIVE)) {
                    return false;
                }
            }// for

            this.aspFactoryImpl.sendAspActive(asImpl);
            return true;

        }
        return false;
    }

}
