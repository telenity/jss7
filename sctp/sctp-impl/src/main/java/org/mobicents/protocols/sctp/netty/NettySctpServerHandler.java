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

package org.mobicents.protocols.sctp.netty;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.sctp.SctpChannel;

import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import org.apache.log4j.Logger;
import org.mobicents.protocols.api.Association;
import org.mobicents.protocols.api.AssociationType;
import org.mobicents.protocols.api.IpChannelType;

/**
 * @author <a href="mailto:amit.bhayani@telestax.com">Amit Bhayani</a>
 *
 */
public class NettySctpServerHandler extends NettySctpChannelInboundHandlerAdapter {

    protected static final Logger logger = Logger.getLogger(NettySctpServerHandler.class);

    private final NettyServerImpl serverImpl;
    private final NettySctpManagementImpl managementImpl;

    /**
     *
     */
    public NettySctpServerHandler(NettyServerImpl serverImpl, NettySctpManagementImpl managementImpl) {
        this.serverImpl = serverImpl;
        this.managementImpl = managementImpl;
    }

    @Override
    public void channelUnregistered(final ChannelHandlerContext ctx) throws Exception {
        logger.warn(String.format("ChannelUnregistered event: association=%s", association));
        // a channel that is already inactive when it closes (e.g. after a peer abort) never fires channelInactive;
        // without this the association stays "up" and the next incoming COMM_UP is swallowed as a duplicate.
        // Only if this channel still owns the association: after a fast peer reconnect it belongs to the new channel.
        if (association != null) {
            this.association.channelClosed(this);
        }
    }

    @Override
    public void channelRegistered(ChannelHandlerContext ctx) throws Exception {
        if (logger.isDebugEnabled()) {
            logger.debug(String.format("channelRegistered event: association=%s", this.association));
        }

        Channel channel = ctx.channel();
        InetSocketAddress sockAdd = ((InetSocketAddress) channel.remoteAddress());
        if (sockAdd == null) {
            // the peer's association already ended before the accepted channel was registered: nothing to bind
            logger.warn("Accepted channel has no peer address, its association is already gone: closing it");
            channel.close();
            return;
        }
        String host = sockAdd.getAddress().getHostAddress();
        int port = sockAdd.getPort();

        // a multi-homed SCTP peer has several addresses and remoteAddress() is any one of them
        Set<String> peerHosts = new HashSet<>();
        peerHosts.add(host);
        if (channel instanceof SctpChannel) {
            for (InetSocketAddress address : ((SctpChannel) channel).allRemoteAddresses()) {
                peerHosts.add(address.getAddress().getHostAddress());
            }
        }

        boolean provisioned = false;

        if (logger.isDebugEnabled()) {
            logger.debug(String.format("Received connect request from peer host=%s port=%d", host, port));
        }

        // the address reported first is looked up alone first: with one association per address of the same peer, the
        // others must not take its connection
        NettyAssociationImpl provisionedAssociation = findAssociation(Collections.singleton(host), port);
        if (provisionedAssociation == null) {
            provisionedAssociation = findAssociation(peerHosts, port);
        }

        if (provisionedAssociation != null) {
            provisioned = true;

            if (!provisionedAssociation.isStarted()) {
                logger.error(String.format(
                        "Received connect request for Association=%s but not started yet. Dropping the connection!",
                        provisionedAssociation.getName()));
                channel.close();
                return;
            }

            this.association = provisionedAssociation;
            this.channel = channel;
            this.ctx = ctx;
            this.association.setChannelHandler(this);

            if (logger.isInfoEnabled()) {
                logger.info(String.format("Connected %s", association));
            }

            if (association.getIpChannelType() == IpChannelType.TCP) {
                this.association.markAssociationUp(1, 1);
            }
        }

        if (!provisioned && serverImpl.isAcceptAnonymousConnections() && this.managementImpl.getServerListener() != null) {
            // the server accepts anonymous connections

            // checking for limit of concurrent connections
            if (serverImpl.getMaxConcurrentConnectionsCount() > 0
                    && serverImpl.anonymAssociations.size() >= serverImpl.getMaxConcurrentConnectionsCount()) {
                logger.warn(String.format(
                        "Incoming anonymous connection is rejected because of too many active connections to Server=%s",
                        serverImpl));
                channel.close();
                return;
            }

            provisioned = true;

            NettyAssociationImpl anonymAssociation = new NettyAssociationImpl(host, port, serverImpl.getName(),
                    serverImpl.getIpChannelType(), serverImpl);
            anonymAssociation.setManagement(this.managementImpl);

            try {
                this.managementImpl.getServerListener().onNewRemoteConnection(serverImpl, anonymAssociation);
            } catch (Throwable e) {
                logger.warn(String.format("Exception when invoking ServerListener.onNewRemoteConnection() Ass=%s",
                        anonymAssociation), e);
                channel.close();
                return;
            }

            if (!anonymAssociation.isStarted()) {
                // connection is rejected
                logger.info(String.format("Rejected anonymous %s", anonymAssociation));
                channel.close();
                return;
            }

            this.association = anonymAssociation;
            this.channel = channel;
            this.ctx = ctx;
            this.association.setChannelHandler(this);

            if (logger.isInfoEnabled()) {
                logger.info(String.format("Accepted anonymous %s", anonymAssociation));
            }

            if (association.getIpChannelType() == IpChannelType.TCP) {
                this.association.markAssociationUp(1, 1);
            }
        }

        if (!provisioned) {
            // There is no corresponding Associate provisioned. Lets close the
            // channel here
            logger.warn(String.format("Received connect request from non provisioned %s:%d address. Closing Channel", peerHosts,
                    port));
            ctx.close();
        }
    }

    // the association of this server provisioned with the peer port and one of the peer addresses, null if none
    private NettyAssociationImpl findAssociation(Set<String> peerHosts, int peerPort) {
        for (Association entry : this.managementImpl.associations.values()) {
            NettyAssociationImpl association = (NettyAssociationImpl) entry;
            if (serverImpl.getName().equals(association.getServerName())
                    && association.getAssociationType() == AssociationType.SERVER
                    && peerPort == association.getPeerPort()
                    && (peerHosts.contains(association.getPeerAddress())
                    || (association.secondaryHostAddress != null && peerHosts.contains(association.secondaryHostAddress)))) {
                return association;
            }
        }
        return null;
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) {
        if (logger.isDebugEnabled()) {
            logger.debug("channelActive event: association=" + this.association);
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        // Close the connection when an exception is raised.
        logger.error("Exception Caught for Association: " + (this.association == null ? null : this.association.getName()),
                cause);
        ctx.close();
    }

}
