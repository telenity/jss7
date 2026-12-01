/*
 * JBoss, Home of Professional Open Source
 * Copyright 2011, Red Hat, Inc. and individual contributors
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
import java.io.Serializable;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.mobicents.protocols.ss7.sccp.SccpListener;
import org.mobicents.protocols.ss7.sccp.SccpProvider;
import org.mobicents.protocols.ss7.sccp.impl.message.MessageFactoryImpl;
import org.mobicents.protocols.ss7.sccp.impl.message.SccpDataMessageImpl;
import org.mobicents.protocols.ss7.sccp.impl.parameter.ParameterFactoryImpl;
import org.mobicents.protocols.ss7.sccp.message.MessageFactory;
import org.mobicents.protocols.ss7.sccp.message.SccpDataMessage;
import org.mobicents.protocols.ss7.sccp.parameter.ParameterFactory;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;

/**
 *
 * @author Oleg Kulikov
 * @author baranowb
 */
public class SccpProviderImpl implements SccpProvider, Serializable {
    private static final Logger logger = Logger.getLogger(SccpProviderImpl.class);

    private transient SccpStackImpl stack;
    protected Map<Integer, SccpListener> ssnToListener = new ConcurrentHashMap<>();

    private MessageFactoryImpl messageFactory;
    private ParameterFactoryImpl parameterFactory;

    SccpProviderImpl(SccpStackImpl stack) {
        this.stack = stack;
        this.messageFactory = stack.messageFactory;
        this.parameterFactory = new ParameterFactoryImpl();
    }

    public MessageFactory getMessageFactory() {
        return messageFactory;
    }

    public ParameterFactory getParameterFactory() {
        return parameterFactory;
    }

    public void registerSccpListener(int ssn, SccpListener listener) {
        synchronized (this) {
            SccpListener existingListener = ssnToListener.get(ssn);
            if (existingListener != null) {
                if (logger.isEnabledFor(Level.WARN)) {
                    logger.warn(String.format("Registering SccpListener=%s for already existing SccpListener=%s for SSN=%d", listener, existingListener, ssn));
                }
            }
            ssnToListener.put(ssn, listener);

            // Q.714 5.3.3: the broadcast follows a change of the subsystem status
            if (existingListener == null) {
                this.stack.broadcastChangedSsnState(ssn, true);
            }
        }
    }

    public void deregisterSccpListener(int ssn) {
        synchronized (this) {
            SccpListener existingListener = ssnToListener.remove(ssn);
            if (existingListener == null) {
                if (logger.isEnabledFor(Level.WARN)) {
                    logger.warn(String.format("No existing SccpListener=%s for SSN=%d", existingListener, ssn));
                }
                // Q.714 5.3.2: no change of the subsystem status, no broadcast
                return;
            }
            this.stack.broadcastChangedSsnState(ssn, false);
        }
    }

    protected SccpListener getSccpListener(int ssn) {
        return ssnToListener.get(ssn);
    }

    protected Map<Integer, SccpListener> getAllSccpListeners() {
        return ssnToListener;
    }

    public void send(SccpDataMessage message) throws IOException {

        SccpDataMessageImpl msg = ((SccpDataMessageImpl) message);
        stack.send(msg);
    }

    public int getMaxUserDataLength(SccpAddress calledPartyAddress, SccpAddress callingPartyAddress) {
        return this.stack.getMaxUserDataLength(calledPartyAddress, callingPartyAddress);
    }
}
