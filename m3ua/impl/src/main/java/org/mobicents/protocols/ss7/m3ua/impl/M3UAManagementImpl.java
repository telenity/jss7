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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javolution.util.FastList;
import javolution.xml.XMLObjectReader;
import javolution.xml.XMLObjectWriter;
import javolution.xml.stream.XMLStreamException;

import org.apache.log4j.Logger;
import org.mobicents.protocols.api.Association;
import org.mobicents.protocols.api.Management;
import org.mobicents.protocols.ss7.m3ua.As;
import org.mobicents.protocols.ss7.m3ua.Asp;
import org.mobicents.protocols.ss7.m3ua.AspFactory;
import org.mobicents.protocols.ss7.m3ua.ExchangeType;
import org.mobicents.protocols.ss7.m3ua.Functionality;
import org.mobicents.protocols.ss7.m3ua.IPSPType;
import org.mobicents.protocols.ss7.m3ua.M3UACounterProvider;
import org.mobicents.protocols.ss7.m3ua.M3UAManagement;
import org.mobicents.protocols.ss7.m3ua.M3UAManagementEventListener;
import org.mobicents.protocols.ss7.m3ua.RouteKey;
import org.mobicents.protocols.ss7.m3ua.impl.fsm.FSM;
import org.mobicents.protocols.ss7.m3ua.impl.message.MessageFactoryImpl;
import org.mobicents.protocols.ss7.m3ua.impl.oam.M3UAOAMMessages;
import org.mobicents.protocols.ss7.m3ua.impl.parameter.ParameterFactoryImpl;
import org.mobicents.protocols.ss7.m3ua.impl.scheduler.M3UAScheduler;
import org.mobicents.protocols.ss7.m3ua.impl.scheduler.M3UATask;
import org.mobicents.protocols.ss7.m3ua.message.MessageClass;
import org.mobicents.protocols.ss7.m3ua.message.MessageFactory;
import org.mobicents.protocols.ss7.m3ua.message.MessageType;
import org.mobicents.protocols.ss7.m3ua.message.transfer.PayloadData;
import org.mobicents.protocols.ss7.m3ua.parameter.NetworkAppearance;
import org.mobicents.protocols.ss7.m3ua.parameter.ParameterFactory;
import org.mobicents.protocols.ss7.m3ua.parameter.ProtocolData;
import org.mobicents.protocols.ss7.m3ua.parameter.RoutingContext;
import org.mobicents.protocols.ss7.m3ua.parameter.TrafficModeType;
import org.mobicents.protocols.ss7.mtp.Mtp3PausePrimitive;
import org.mobicents.protocols.ss7.mtp.Mtp3Primitive;
import org.mobicents.protocols.ss7.mtp.Mtp3ResumePrimitive;
import org.mobicents.protocols.ss7.mtp.Mtp3StatusPrimitive;
import org.mobicents.protocols.ss7.mtp.Mtp3TransferPrimitive;
import org.mobicents.protocols.ss7.mtp.Mtp3UserPartBaseImpl;

/**
 * @author amit bhayani
 *
 */
public class M3UAManagementImpl extends Mtp3UserPartBaseImpl implements M3UAManagement {
    private static final Logger logger = Logger.getLogger(M3UAManagementImpl.class);
    private static final String AS_LIST = "asList";
    private static final String ASP_FACTORY_LIST = "aspFactoryList";
    private static final String DPC_VS_AS_LIST = "route";

    private static final String M3UA_PERSIST_DIR_KEY = "m3ua.persist.dir";
    private static final String USER_DIR_KEY = "user.dir";
    private static final String PERSIST_FILE_NAME = "m3ua.xml";

    private static final M3UAXMLBinding binding = new M3UAXMLBinding();
    private static final String TAB_INDENT = "\t";
    private static final String CLASS_ATTRIBUTE = "type";

    protected static final int MAX_SEQUENCE_NUMBER = 256;

    protected List<As> appServers = new CopyOnWriteArrayList<>();
    protected List<AspFactory> aspfactories = new CopyOnWriteArrayList<>();

    protected M3UAScheduler m3uaScheduler = new M3UAScheduler();
    protected M3UACounterProviderImpl m3uaCounterProvider;

    private final StringBuilder persistFile = new StringBuilder();

    private final String name;

    private String persistDir = null;

    protected ParameterFactory parameterFactory = new ParameterFactoryImpl();
    protected MessageFactory messageFactory = new MessageFactoryImpl();

    protected Management transportManagement = null;

    private ScheduledExecutorService fsmTicker;

    // ETSI TS 102 142 T10: period of the DAUD audit of destinations reported unavailable (DUNA)
    static final long DAUD_AUDIT_PERIOD = 30000;
    private volatile boolean daudAuditEnabled = false;
    private final M3UATask daudAudit = new M3UATask() {
        private long last = System.currentTimeMillis();

        @Override
        public void tick(long now) {
            if (daudAuditEnabled && now - last >= DAUD_AUDIT_PERIOD) {
                last = now;
                routeManagement.auditUnavailableDestinations();
            }
        }
    };

    protected int maxAsForRoute = 2;

    protected int timeBetweenHeartbeat = 5000; // 5 sec default

    private M3UARouteManagement routeManagement = null;

    private boolean statisticsEnabled = false;

    protected List<M3UAManagementEventListener> managementEventListeners = new CopyOnWriteArrayList<>();

    /**
     * Maximum sequence number received from SCTP user. If SCTP users sends
     * seq number greater than max, packet will be dropped and error message
     * will be logged
     */
    private int maxSequenceNumber = MAX_SEQUENCE_NUMBER;

    public M3UAManagementImpl(String name) {
        this.name = name;
        binding.setClassAttribute(CLASS_ATTRIBUTE);
        binding.setAlias(AspFactoryImpl.class, "aspFactory");
        binding.setAlias(AsImpl.class, "as");
        binding.setAlias(AspImpl.class, "asp");

        this.routeManagement = new M3UARouteManagement(this);
        this.m3uaScheduler.execute(this.daudAudit); // once: the scheduler outlives stop()/start(); it ticks while started
    }

    public String getName() {
        return name;
    }

    public int getMaxSequenceNumber() {
        return maxSequenceNumber;
    }

    /**
     * Set the maximum SLS that can be used by SCTP. Internally SLS vs SCTP
     * Stream Sequence Number is maintained. Stream Seq Number 0 is for
     * management.
     *
     * @param maxSls the maxSls to set
     */
    public void setMaxSequenceNumber(int maxSequenceNumber) {
        if (maxSequenceNumber < 1) {
            maxSequenceNumber = 1;
        }

        if (maxSequenceNumber > MAX_SEQUENCE_NUMBER) {
            maxSequenceNumber = MAX_SEQUENCE_NUMBER;
        }
        this.maxSequenceNumber = maxSequenceNumber;
    }

    public String getPersistDir() {
        return persistDir;
    }

    public void setPersistDir(String persistDir) {
        this.persistDir = persistDir;
    }

    public int getMaxAsForRoute() {
        return maxAsForRoute;
    }

    public void setMaxAsForRoute(int maxAsForRoute) {
        if (maxAsForRoute < 1) {
            maxAsForRoute = 1;
        } else if (maxAsForRoute > 4) {
            maxAsForRoute = 4;
        }

        synchronized (this.routeManagement.routeLock) {
            if (this.maxAsForRoute != maxAsForRoute && !this.routeManagement.route.isEmpty()) {
                if (this.routeManagement.hasBoundAs()) {
                    throw new IllegalStateException("Cannot change maxAsForRoute while routes exist");
                }
                // only keys emptied by removeRoute are left; drop them so new routes get the new size
                this.routeManagement.route.clear();
                this.store();
            }
            this.maxAsForRoute = maxAsForRoute;
            this.refreshAspSlsMasks();
        }
    }

    @Override
    public void setUseLsbForLinksetSelection(boolean useLsbForLinksetSelection) {
        super.setUseLsbForLinksetSelection(useLsbForLinksetSelection);
        this.refreshAspSlsMasks();
    }

    // ASP masks are derived from these settings once per AS; recompute them so they never overlap the AS-selection bits
    private void refreshAspSlsMasks() {
        for (As as : this.appServers) {
            ((AsImpl) as).setM3UAManagement(this);
        }
    }

    public int getHeartbeatTime() {
        return this.timeBetweenHeartbeat;
    }

    public void setHeartbeatTime(int timeBetweenHeartbeat) {
        this.timeBetweenHeartbeat = timeBetweenHeartbeat;
    }

    public void setDaudAuditEnabled(boolean enabled) {
        this.daudAuditEnabled = enabled;
    }

    public boolean isDaudAuditEnabled() {
        return this.daudAuditEnabled;
    }

    public Management getTransportManagement() {
        return transportManagement;
    }

    public void setTransportManagement(Management transportManagement) {
        this.transportManagement = transportManagement;
    }

    public boolean isSctpLibNettySupport() {
        return true;
    }

    public void start() throws Exception {

        if (this.transportManagement == null) {
            throw new NullPointerException("TransportManagement is null");
        }

        if (maxAsForRoute < 1 || maxAsForRoute > 4) {
            throw new Exception("Max AS for a route can be minimum 1 or maximum 4");
        }

        super.start();

        this.persistFile.setLength(0);

        if (persistDir != null) {
            this.persistFile.append(persistDir).append(File.separator).append(this.name).append("_")
                    .append(PERSIST_FILE_NAME);
        } else {
            persistFile.append(System.getProperty(M3UA_PERSIST_DIR_KEY, System.getProperty(USER_DIR_KEY)))
                    .append(File.separator).append(this.name).append("_").append(PERSIST_FILE_NAME);
        }

        logger.info(String.format("M3UA configuration file path %s", persistFile));

        binding.setM3uaManagement(this);

        try {
            this.load();
        } catch (IOException e) {
            logger.warn("Failed to load the SS7 configuration file", e);
        }

        fsmTicker = Executors.newSingleThreadScheduledExecutor();
        fsmTicker.scheduleAtFixedRate(m3uaScheduler, 500, 500, TimeUnit.MILLISECONDS);

        for (M3UAManagementEventListener m3uaManagementEventListener : this.managementEventListeners) {
            try {
                m3uaManagementEventListener.onServiceStarted();
            } catch (Throwable ee) {
                logger.error("Exception while invoking M3UAManagementEventListener.onServiceStarted", ee);
            }
        }

        logger.info("Started M3UAManagement");
    }

    public void stop() throws Exception {
        if (!this.isStarted) {
            logger.warn(String.format("Management=%s is already stopped", this.name));
            return;
        }

        for (M3UAManagementEventListener m3uaManagementEventListener : this.managementEventListeners) {
            try {
                m3uaManagementEventListener.onServiceStopped();
            } catch (Throwable ee) {
                logger.error("Exception while invoking onServiceStopped", ee);
            }
        }

        this.store();

        this.stopFactories();
        super.stop();

        fsmTicker.shutdown();
    }

    @Override
    public boolean isStarted() {
        return this.isStarted;
    }

    @Override
    public void addM3UAManagementEventListener(M3UAManagementEventListener m3uaManagementEventListener) {
        if (!this.managementEventListeners.contains(m3uaManagementEventListener)) {
            this.managementEventListeners.add(m3uaManagementEventListener);
        }
    }

    @Override
    public void removeM3UAManagementEventListener(M3UAManagementEventListener m3uaManagementEventListener) {
        this.managementEventListeners.remove(m3uaManagementEventListener);
    }

    public List<As> getAppServers() {
        return Collections.unmodifiableList(appServers);
    }

    public List<AspFactory> getAspfactories() {
        return Collections.unmodifiableList(aspfactories);
    }

    public Map<RouteKey, As[]> getRoute() {
        return new HashMap<>(this.routeManagement.route);
    }

    public M3UARouteManagement getRouteManagement() {
        return routeManagement;
    }

    protected As getAs(String asName) {
        for (As as : appServers) {
            if (as.getName().equals(asName)) {
                return as;
            }
        }
        return null;
    }

    /**
     * <p>
     * Create new {@link AsImpl}
     * </p>
     * <p>
     * Command is m3ua as create <as-name> <AS | SGW | IPSP> mode <SE | DE>
     * ipspType <client | server > rc <routing-context> traffic-mode <traffic
     * mode> min-asp <minimum asp active for TrafficModeType.Loadshare>
     * network-appearance <network appearance>
     * </p>
     * <p>
     * where mode is optional, by default SE. ipspType should be specified if
     * type is IPSP. rc is optional and traffic-mode is also optional, default is
     * Loadshare
     * </p>
     *
     * @param asName
     * @return
     * @throws Exception
     */
    public As createAs(String asName, Functionality functionality, ExchangeType exchangeType, IPSPType ipspType,
                       RoutingContext rc, TrafficModeType trafficMode, int minAspActiveForLoadbalance, NetworkAppearance na)
            throws Exception {

        As as = this.getAs(asName);
        if (as != null) {
            throw new Exception(String.format(M3UAOAMMessages.CREATE_AS_FAIL_NAME_EXIST, asName));
        }

        // TODO check if RC is already taken?

        if (exchangeType == null) {
            exchangeType = ExchangeType.SE;
        }

        if (functionality == Functionality.IPSP && ipspType == null) {
            ipspType = IPSPType.CLIENT;
        }

        as = new AsImpl(asName, rc, trafficMode, minAspActiveForLoadbalance, functionality, exchangeType, ipspType, na);
        ((AsImpl) as).setM3UAManagement(this);
        FSM localFSM = ((AsImpl) as).getLocalFSM();
        this.m3uaScheduler.execute(localFSM);

        FSM peerFSM = ((AsImpl) as).getPeerFSM();
        this.m3uaScheduler.execute(peerFSM);

        appServers.add(as);

        this.store();

        for (M3UAManagementEventListener m3uaManagementEventListener : this.managementEventListeners) {
            try {
                m3uaManagementEventListener.onAsCreated(as);
            } catch (Throwable ee) {
                logger.error("Exception while invoking onAsCreated", ee);
            }
        }

        return as;
    }

    public AsImpl destroyAs(String asName) throws Exception {
        AsImpl as = (AsImpl) this.getAs(asName);
        if (as == null) {
            throw new Exception(String.format(M3UAOAMMessages.NO_AS_FOUND, asName));
        }

        if (as.appServerProcs.size() != 0) {
            throw new Exception(String.format(M3UAOAMMessages.DESTROY_AS_FAILED_ASP_ASSIGNED, asName));
        }

        RouteKey routeKey = this.routeManagement.findRouteKeyForAs(as);
        if (routeKey != null) {
            throw new Exception(String.format(M3UAOAMMessages.AS_USED_IN_ROUTE_ERROR, asName, routeKey));
        }

        FSM asLocalFSM = as.getLocalFSM();
        if (asLocalFSM != null) {
            asLocalFSM.cancel();
        }

        FSM asPeerFSM = as.getPeerFSM();
        if (asPeerFSM != null) {
            asPeerFSM.cancel();
        }

        appServers.remove(as);

        this.store();

        for (M3UAManagementEventListener m3uaManagementEventListener : this.managementEventListeners) {
            try {
                m3uaManagementEventListener.onAsDestroyed(as);
            } catch (Throwable ee) {
                logger.error("Exception while invoking onAsDestroyed", ee);
            }
        }

        return as;
    }

    /**
     * Create new {@link AspFactoryImpl} without passing optional aspid and heartbeat is false
     *
     * @param aspName
     * @param associationName
     * @return
     * @throws Exception
     */
    public AspFactory createAspFactory(String aspName, String associationName) throws Exception {
        return this.createAspFactory(aspName, associationName, false);
    }

    /**
     * Create new {@link AspFactoryImpl} without passing optional aspid
     *
     * @param aspName
     * @param associationName
     * @return
     * @throws Exception
     */
    public AspFactory createAspFactory(String aspName, String associationName, boolean isHeartBeatEnabled) throws Exception {
        // Skip ids already used, e.g. by factories loaded from the persisted file
        long aspid;
        boolean taken;
        do {
            aspid = AspFactoryImpl.generateId();
            taken = false;
            for (AspFactory aspFactory : aspfactories) {
                if (aspid == ((AspFactoryImpl) aspFactory).getAspid().getAspId()) {
                    taken = true;
                    break;
                }
            }
        } while (taken);
        return this.createAspFactory(aspName, associationName, aspid, isHeartBeatEnabled);
    }

    /**
     * <p>
     * Create new {@link AspFactoryImpl}
     * </p>
     * <p>
     * Command is m3ua asp create <asp-name> <sctp-association> aspid <aspid> heartbeat <true|false>
     * </p>
     * <p>
     * asp-name and sctp-association is mandatory whereas aspid is optional. If
     * aspid is not passed, next available aspid will be used
     * </p>
     *
     * @param aspName
     * @param associationName
     * @param aspid
     * @return
     * @throws Exception
     */
    public AspFactory createAspFactory(String aspName, String associationName, long aspid, boolean isHeartBeatEnabled) throws Exception {
        AspFactoryImpl factory = this.getAspFactory(aspName);

        if (factory != null) {
            throw new Exception(String.format(M3UAOAMMessages.CREATE_ASP_FAIL_NAME_EXIST, aspName));
        }

        Association association = this.transportManagement.getAssociation(associationName);
        if (association == null) {
            throw new Exception(String.format(M3UAOAMMessages.NO_ASSOCIATION_FOUND, associationName));
        }

        if (association.isStarted()) {
            throw new Exception(String.format(M3UAOAMMessages.ASSOCIATION_IS_STARTED, associationName));
        }

        if (association.getAssociationListener() != null) {
            throw new Exception(String.format(M3UAOAMMessages.ASSOCIATION_IS_ASSOCIATED, associationName));
        }

        for (AspFactory aspFactory : aspfactories) {
            AspFactoryImpl aspFactoryImpl = (AspFactoryImpl) aspFactory;
            if (aspid == aspFactoryImpl.getAspid().getAspId()) {
                throw new Exception(String.format(M3UAOAMMessages.ASP_ID_TAKEN, aspid));
            }
        }

        factory = new AspFactoryImpl(aspName, this.getMaxSequenceNumber(), aspid, isHeartBeatEnabled);
        factory.setM3UAManagement(this);
        factory.setAssociation(association);
        factory.setTransportManagement(this.transportManagement);

        aspfactories.add(factory);

        this.store();

        for (M3UAManagementEventListener m3uaManagementEventListener : this.managementEventListeners) {
            try {
                m3uaManagementEventListener.onAspFactoryCreated(factory);
            } catch (Throwable ee) {
                logger.error("Exception while invoking onAspFactoryCreated", ee);
            }
        }

        return factory;
    }

    public AspFactoryImpl destroyAspFactory(String aspName) throws Exception {
        AspFactoryImpl aspFactory = this.getAspFactory(aspName);
        if (aspFactory == null) {
            throw new Exception(String.format(M3UAOAMMessages.NO_ASP_FOUND, aspName));
        }

        if (aspFactory.aspList.size() != 0) {
            throw new Exception("Asp are still assigned to As. Unassign all");
        }
        aspFactory.unsetAssociation();
        this.aspfactories.remove(aspFactory);
        this.store();

        for (M3UAManagementEventListener m3uaManagementEventListener : this.managementEventListeners) {
            try {
                m3uaManagementEventListener.onAspFactoryDestroyed(aspFactory);
            } catch (Throwable ee) {
                logger.error("Exception while invoking onAspFactoryDestroyed", ee);
            }
        }

        return aspFactory;
    }

    /**
     * Associate {@link AspImpl} to {@link AsImpl}
     *
     * @param asName
     * @param aspName
     * @return
     * @throws Exception
     */
    public AspImpl assignAspToAs(String asName, String aspName) throws Exception {
        // check ASP and AS exist with given name
        AsImpl asImpl = (AsImpl) this.getAs(asName);

        if (asImpl == null) {
            throw new Exception(String.format(M3UAOAMMessages.NO_AS_FOUND, asName));
        }

        AspFactoryImpl aspFactory = this.getAspFactory(aspName);

        if (aspFactory == null) {
            throw new Exception(String.format(M3UAOAMMessages.NO_ASP_FOUND, aspName));
        }

        // If ASP already assigned to AS we don't want to re-assign
        for (Asp asp : asImpl.appServerProcs) {
            AspImpl aspImpl = (AspImpl) asp;
            if (aspImpl.getName().equals(aspName)) {
                throw new Exception(String.format(M3UAOAMMessages.ADD_ASP_TO_AS_FAIL_ALREADY_ASSIGNED_TO_THIS_AS,
                        aspName, asName));
            }
        }

        List<Asp> aspImpls = aspFactory.aspList;

        // Checks for RoutingContext. We know that for null RC there will always
        // be a single ASP assigned to AS and ASP cannot be shared
        if (asImpl.getRoutingContext() == null) {
            // If AS has Null RC, this should be the first assignment of ASP to AS
            if (aspImpls.size() != 0) {
                throw new Exception(String.format(M3UAOAMMessages.ADD_ASP_TO_AS_FAIL_ALREADY_ASSIGNED_TO_OTHER_AS,
                        aspName, asName));
            }
        } else if (aspImpls.size() > 0) {
            // RoutingContext is not null, make sure there is no ASP that is
            // assigned to AS with null RC
            Asp asp = aspImpls.get(0);
            if (asp != null && asp.getAs().getRoutingContext() == null) {
                throw new Exception(String.format(
                        M3UAOAMMessages.ADD_ASP_TO_AS_FAIL_ALREADY_ASSIGNED_TO_OTHER_AS_WITH_NULL_RC, aspName, asName));
            }
        }

        if (aspFactory.getFunctionality() != null && aspFactory.getFunctionality() != asImpl.getFunctionality()) {
            throw new Exception(String.format(M3UAOAMMessages.ADD_ASP_TO_AS_FAIL_ALREADY_ASSIGNED_TO_OTHER_AS_TYPE,
                    aspName, asName, aspFactory.getFunctionality()));
        }

        if (aspFactory.getExchangeType() != null && aspFactory.getExchangeType() != asImpl.getExchangeType()) {
            throw new Exception(String.format(
                    M3UAOAMMessages.ADD_ASP_TO_AS_FAIL_ALREADY_ASSIGNED_TO_OTHER_AS_EXCHANGETYPE, aspName, asName,
                    aspFactory.getExchangeType()));
        }

        if (aspFactory.getIpspType() != null && aspFactory.getIpspType() != asImpl.getIpspType()) {
            throw new Exception(String.format(M3UAOAMMessages.ADD_ASP_TO_AS_FAIL_ALREADY_ASSIGNED_TO_OTHER_IPSP_TYPE,
                    aspName, asName, aspFactory.getIpspType()));
        }

        aspFactory.setExchangeType(asImpl.getExchangeType());
        aspFactory.setFunctionality(asImpl.getFunctionality());
        aspFactory.setIpspType(asImpl.getIpspType());

        AspImpl aspImpl = aspFactory.createAsp();
        FSM aspLocalFSM = aspImpl.getLocalFSM();
        m3uaScheduler.execute(aspLocalFSM);

        FSM aspPeerFSM = aspImpl.getPeerFSM();
        m3uaScheduler.execute(aspPeerFSM);
        asImpl.addAppServerProcess(aspImpl);

        this.store();

        for (M3UAManagementEventListener m3uaManagementEventListener : this.managementEventListeners) {
            try {
                m3uaManagementEventListener.onAspAssignedToAs(asImpl, aspImpl);
            } catch (Throwable ee) {
                logger.error("Exception while invoking onAspAssignedToAs", ee);
            }
        }

        return aspImpl;
    }

    public Asp unassignAspFromAs(String asName, String aspName) throws Exception {
        // check ASP and AS exist with given name
        AsImpl asImpl = (AsImpl) this.getAs(asName);

        if (asImpl == null) {
            throw new Exception(String.format(M3UAOAMMessages.NO_AS_FOUND, asName));
        }

        AspImpl aspImpl = asImpl.removeAppServerProcess(aspName);
        aspImpl.getAspFactory().destroyAsp(aspImpl);
        this.store();

        for (M3UAManagementEventListener m3uaManagementEventListener : this.managementEventListeners) {
            try {
                m3uaManagementEventListener.onAspUnassignedFromAs(asImpl, aspImpl);
            } catch (Throwable ee) {
                logger.error("Exception while invoking onAspUnassignedFromAs", ee);
            }
        }

        return aspImpl;
    }

    /**
     * This method should be called by management to start the ASP
     *
     * @param aspName The name of the ASP to be started
     * @throws Exception
     */
    public void startAsp(String aspName) throws Exception {
        AspFactoryImpl aspFactoryImpl = this.getAspFactory(aspName);

        if (aspFactoryImpl == null) {
            throw new Exception(String.format(M3UAOAMMessages.NO_ASP_FOUND, aspName));
        }

        if (aspFactoryImpl.getStatus()) {
            throw new Exception(String.format(M3UAOAMMessages.ASP_ALREADY_STARTED, aspName));
        }

        if (aspFactoryImpl.aspList.size() == 0) {
            throw new Exception(String.format(M3UAOAMMessages.ASP_NOT_ASSIGNED_TO_AS, aspName));
        }

        aspFactoryImpl.start();
        this.store();

        for (M3UAManagementEventListener m3uaManagementEventListener : this.managementEventListeners) {
            try {
                m3uaManagementEventListener.onAspFactoryStarted(aspFactoryImpl);
            } catch (Throwable ee) {
                logger.error("Exception while invoking onAspFactoryStarted", ee);
            }
        }
    }

    /**
     * This method should be called by management to stop the ASP
     *
     * @param aspName The name of the ASP to be stopped
     * @throws Exception
     */
    public void stopAsp(String aspName) throws Exception {

        this.doStopAsp(aspName, true);
    }

    private void doStopAsp(String aspName, boolean needStore) throws Exception {
        AspFactoryImpl aspFactoryImpl = this.getAspFactory(aspName);

        if (aspFactoryImpl == null) {
            throw new Exception(String.format(M3UAOAMMessages.NO_ASP_FOUND, aspName));
        }

        if (!aspFactoryImpl.getStatus()) {
            throw new Exception(String.format(M3UAOAMMessages.ASP_ALREADY_STOPPED, aspName));
        }

        aspFactoryImpl.stop();

        if (needStore)
            this.store();

        // TODO : Should calling
        //  m3uaManagementEventListener.onAspFactoryStopped() be before actual
        //  stop of aspFactory? The problem is ASP_DOWN and AS_INACTIVE callbacks
        //  are before AspFactoryStopped. Is it ok?
        for (M3UAManagementEventListener m3uaManagementEventListener : this.managementEventListeners) {
            try {
                m3uaManagementEventListener.onAspFactoryStopped(aspFactoryImpl);
            } catch (Throwable ee) {
                logger.error("Exception while invoking onAspFactoryStopped", ee);
            }
        }
    }

    public void addRoute(int dpc, int opc, int si, String asName) throws Exception {
        this.routeManagement.addRoute(dpc, opc, si, asName);
    }

    public void removeRoute(int dpc, int opc, int si, String asName) throws Exception {
        this.routeManagement.removeRoute(dpc, opc, si, asName);
    }

    public void removeAllResourses() throws Exception {

        if (!this.isStarted) {
            throw new Exception(String.format("Management=%s not started", this.name));
        }

        if (this.appServers.size() == 0 && this.aspfactories.size() == 0)
            // no resources allocated - nothing to do
            return;

        if (logger.isInfoEnabled()) {
            logger.info(String.format("Removing allocated resources: AppServers=%d, AspFactories=%d",
                    this.appServers.size(), this.aspfactories.size()));
        }

        this.stopFactories();

        // Remove routes
        this.routeManagement.removeAllResourses();

        // Unassign asp from as
        Map<String, List<String>> lstAsAsp = new LinkedHashMap<>(this.appServers.size());

        for (As as : this.appServers) {
            AsImpl asImpl = (AsImpl) as;
            List<String> lstAsps = new ArrayList<>(asImpl.appServerProcs.size());

            for (Asp asp : asImpl.appServerProcs) {
                AspImpl aspImpl = (AspImpl) asp;
                lstAsps.add(aspImpl.getName());
            }
            lstAsAsp.put(asImpl.getName(), lstAsps);
        }

        for (Map.Entry<String, List<String>> e : lstAsAsp.entrySet()) {
            String asName = e.getKey();
            List<String> lstAsps = e.getValue();

            for (String aspName : lstAsps) {
                this.unassignAspFromAs(asName, aspName);
            }

        }

        // Remove all AspFactories
        ArrayList<AspFactory> lstAspFactory = new ArrayList<>();
        for (AspFactory aspFact : this.aspfactories) {
            lstAspFactory.add(aspFact);
        }
        for (AspFactory aspFact : lstAspFactory) {
            this.destroyAspFactory(aspFact.getName());
        }

        // Remove all AppServers
        ArrayList<String> lst = new ArrayList<>();
        for (As asImpl : this.appServers) {
            lst.add(asImpl.getName());
        }
        for (String n : lst) {
            this.destroyAs(n);
        }

        // We store the cleared state
        this.store();

        for (M3UAManagementEventListener m3uaManagementEventListener : this.managementEventListeners) {
            try {
                m3uaManagementEventListener.onRemoveAllResources();
            } catch (Throwable ee) {
                logger.error("Exception while invoking onRemoveAllResources", ee);
            }
        }
    }

    private void stopFactories() throws Exception {
        // Stopping asp factories
        boolean someFactoriesIsStopped = false;
        for (AspFactory aspFact : this.aspfactories) {
            AspFactoryImpl aspFactImpl = (AspFactoryImpl) aspFact;
            if (aspFactImpl.started) {
                someFactoriesIsStopped = true;
                this.doStopAsp(aspFact.getName(), false);
            }
        }
        // waiting 5 seconds till stopping factories
        if (someFactoriesIsStopped) {
            for (int step = 1; step < 50; step++) {
                boolean allStopped = true;
                for (AspFactory aspFact : this.aspfactories) {
                    if (aspFact.getAssociation() != null && aspFact.getAssociation().isConnected()) {
                        allStopped = false;
                        break;
                    }
                }
                if (allStopped)
                    break;

                Thread.sleep(100);
            }
        }
    }

    public void sendTransferMessageToLocalUser(Mtp3TransferPrimitive msg, int seqControl) {
        super.sendTransferMessageToLocalUser(msg, seqControl);
    }

    public void sendPauseMessageToLocalUser(Mtp3PausePrimitive msg) {
        super.sendPauseMessageToLocalUser(msg);
    }

    public void sendResumeMessageToLocalUser(Mtp3ResumePrimitive msg) {
        super.sendResumeMessageToLocalUser(msg);
    }

    public void sendStatusMessageToLocalUser(Mtp3StatusPrimitive msg) {
        super.sendStatusMessageToLocalUser(msg);
    }

    // PAUSE, RESUME and STATUS come from AS state transitions and the route lock: send*MessageToLocalUser, which a
    // subclass may override with slow work, runs on one thread, in order, outside them. ponytail: never shut down, the
    // thread exits after a minute idle.
    private final ThreadPoolExecutor mtpStateDelivery = new ThreadPoolExecutor(1, 1, 60, TimeUnit.SECONDS,
            new LinkedBlockingQueue<Runnable>(), r -> {
                Thread t = new Thread(r, "M3UA-MtpStateDelivery");
                t.setDaemon(true);
                return t;
            });
    {
        mtpStateDelivery.allowCoreThreadTimeOut(true);
    }

    void deliverToLocalUser(Mtp3Primitive msg) {
        mtpStateDelivery.execute(() -> deliverNow(msg));
    }

    void deliverNow(Mtp3Primitive msg) {
        try {
            if (msg instanceof Mtp3PausePrimitive) {
                sendPauseMessageToLocalUser((Mtp3PausePrimitive) msg);
            } else if (msg instanceof Mtp3ResumePrimitive) {
                sendResumeMessageToLocalUser((Mtp3ResumePrimitive) msg);
            } else {
                sendStatusMessageToLocalUser((Mtp3StatusPrimitive) msg);
            }
        } catch (Throwable e) {
            logger.error(String.format("Error while delivering %s to the MTP3 user", msg), e);
        }
    }

    private AspFactoryImpl getAspFactory(String aspName) {
        for (AspFactory aspFactory : aspfactories) {
            AspFactoryImpl aspFactoryImpl = (AspFactoryImpl) aspFactory;
            if (aspFactoryImpl.getName().equals(aspName)) {
                return aspFactoryImpl;
            }
        }
        return null;
    }

    /**
     * Persist
     */
    public void store() {

        try {
            XMLObjectWriter writer = XMLObjectWriter.newInstance(Files.newOutputStream(Paths.get(persistFile.toString())));
            writer.setBinding(binding);
            writer.setIndentation(TAB_INDENT);
            writer.write(new FastList<>(aspfactories), ASP_FACTORY_LIST, FastList.class);
            writer.write(new FastList<>(appServers), AS_LIST, FastList.class);
            writer.write(this.routeManagement.route, DPC_VS_AS_LIST, RouteMap.class);

            writer.close();
        } catch (Exception e) {
            logger.error("Error while persisting the M3UA state in file", e);
        }
    }

    /**
     * Load and create ASPs from persisted file
     *
     * @throws Exception
     */
    public void load() throws IOException {

        XMLObjectReader reader = null;
        try {
            reader = XMLObjectReader.newInstance(Files.newInputStream(Paths.get(persistFile.toString())));

            reader.setBinding(binding);
            FastList<AspFactory> persistedAspFactories = reader.read(ASP_FACTORY_LIST, FastList.class);
            FastList<As> persistedAppServers = reader.read(AS_LIST, FastList.class);
            aspfactories = new CopyOnWriteArrayList<>(persistedAspFactories);
            appServers = new CopyOnWriteArrayList<>(persistedAppServers);
            this.routeManagement.route = reader.read(DPC_VS_AS_LIST, RouteMap.class);

            this.routeManagement.reset();

            // Create Asp's and assign to each of the AS. Schedule the FSM's
            for (As as : appServers) {
                AsImpl asImpl = (AsImpl) as;
                asImpl.setM3UAManagement(this);
                FSM asLocalFSM = asImpl.getLocalFSM();
                m3uaScheduler.execute(asLocalFSM);

                FSM asPeerFSM = asImpl.getPeerFSM();
                m3uaScheduler.execute(asPeerFSM);

                // All the Asp's for this As added in temp list
                List<Asp> tempAsp = new ArrayList<>(asImpl.appServerProcs);

                // Clear Asp's from this As
                asImpl.appServerProcs.clear();

                for (Asp asp : tempAsp) {
                    AspImpl aspImpl = (AspImpl) asp;

                    try {
                        // Now let the Asp's be created from respective AspFactory and added to As
                        this.assignAspToAs(asImpl.getName(), aspImpl.getName());
                    } catch (Exception e) {
                        logger.error("Error while assigning Asp to As on loading from xml file", e);
                    }
                }
            }

            // Set the transportManagement
            for (AspFactory aspFactory : aspfactories) {
                AspFactoryImpl factory = (AspFactoryImpl) aspFactory;
                factory.setTransportManagement(this.transportManagement);
                factory.setM3UAManagement(this);
                try {
                    factory.setAssociation(this.transportManagement.getAssociation(factory.associationName));
                } catch (Throwable e1) {
                    logger.error(String.format("Error setting Association=%s for the AspFactory=%s while loading from XML",
                            factory.associationName, factory.getName()), e1);
                }

                if (factory.getStatus()) {
                    try {
                        factory.start();
                    } catch (Exception e) {
                        logger.error(String.format("Error starting the AspFactory=%s while loading from XML",
                                factory.getName()), e);
                    }
                }
            }

        } catch (XMLStreamException ex) {
            // no-op
        }
    }

    @Override
    public void sendMessage(Mtp3TransferPrimitive mtp3TransferPrimitive) throws IOException {
        ProtocolData data = this.parameterFactory.createProtocolData(mtp3TransferPrimitive.getOpc(),
                mtp3TransferPrimitive.getDpc(), mtp3TransferPrimitive.getSi(), mtp3TransferPrimitive.getNi(),
                mtp3TransferPrimitive.getMp(), mtp3TransferPrimitive.getSls(),
                mtp3TransferPrimitive.getData());

        PayloadData payload = (PayloadData) messageFactory.createMessage(MessageClass.TRANSFER_MESSAGES,
                MessageType.PAYLOAD);
        payload.setData(data);

        AsImpl asImpl = this.routeManagement.getAsForRoute(data.getDpc(), data.getOpc(), data.getSI(), data.getSLS());
        if (asImpl == null) {
            // don't log here as it will be logged in the upper layer
            throw new IOException(String.format("Tx : No AS found for routing message %s", payload));
        }
        payload.setNetworkAppearance(asImpl.getNetworkAppearance());
        payload.setRoutingContext(asImpl.getRoutingContext());
        asImpl.write(payload);
    }

    @Override
    public M3UACounterProvider getCounterProvider() {
        return m3uaCounterProvider;
    }

    public M3UACounterProviderImpl getCounterProviderImpl() {
        return m3uaCounterProvider;
    }

    @Override
    public void setStatisticsEnabled(boolean val) throws Exception {
        if (!this.isStarted)
            throw new Exception("StatisticsEnabled parameter can be updated only when M3UA management is running");

        if (this.m3uaCounterProvider == null)
            this.m3uaCounterProvider = new M3UACounterProviderImpl(this);

        statisticsEnabled = val;
    }

    @Override
    public boolean getStatisticsEnabled() {
        return statisticsEnabled;
    }

}
