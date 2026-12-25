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

package org.mobicents.protocols.ss7.m3ua.impl;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;
import org.mobicents.protocols.api.Association;
import org.mobicents.protocols.api.AssociationListener;
import org.mobicents.protocols.api.AssociationType;
import org.mobicents.protocols.api.IpChannelType;
import org.mobicents.protocols.api.PayloadData;
import org.mobicents.protocols.ss7.m3ua.ExchangeType;
import org.mobicents.protocols.ss7.m3ua.Functionality;
import org.mobicents.protocols.ss7.m3ua.impl.message.MessageFactoryImpl;
import org.mobicents.protocols.ss7.m3ua.impl.message.transfer.PayloadDataImpl;
import org.mobicents.protocols.ss7.m3ua.impl.parameter.ParameterFactoryImpl;
import org.mobicents.protocols.ss7.m3ua.message.M3UAMessage;
import org.mobicents.protocols.ss7.m3ua.message.MessageClass;
import org.mobicents.protocols.ss7.m3ua.message.MessageType;
import org.mobicents.protocols.ss7.m3ua.message.asptm.ASPActiveAck;
import org.mobicents.protocols.ss7.m3ua.parameter.ErrorCode;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.util.ReferenceCountUtil;

public class AspFactoryImplTest {

    @Test
    public void write_sendThrows_releasesByteBuf() {
        TestAssociation association = new TestAssociation(true);
        AspFactoryImpl factory = newFactory(association);

        factory.write(newAspUp());

        assertNotNull(association.byteBuf);
        assertEquals(0, association.byteBuf.refCnt());
    }

    @Test
    public void write_sendSucceeds_keepsByteBufOwnedByAssociation() {
        TestAssociation association = new TestAssociation(false);
        AspFactoryImpl factory = newFactory(association);

        factory.write(newAspUp());

        assertNotNull(association.byteBuf);
        assertEquals(1, association.byteBuf.refCnt());
        ReferenceCountUtil.release(association.byteBuf);
    }

    /** Capture taken 23-07-2024: DATA went out after ASPDN while the ASP still looked ACTIVE to other threads. */
    @Test
    public void stop_takesTheAspOutOfServiceBeforeAspDownIsWritten() throws Exception {
        final String[] stateAtAspDown = new String[1];
        M3UAManagementImpl management = new M3UAManagementImpl("AspFactoryImplTest");
        AsImpl as = new AsImpl("as1", null, null, 1, Functionality.AS, ExchangeType.SE, null, null);
        as.setM3UAManagement(management);
        AspFactoryImpl factory = new AspFactoryImpl() {
            final AspImpl[] asp = new AspImpl[1];

            @Override
            public AspImpl createAsp() {
                return asp[0] = super.createAsp();
            }

            @Override
            protected void write(M3UAMessage message) {
                if (message.getMessageType() == MessageType.ASP_DOWN) {
                    stateAtAspDown[0] = asp[0].getLocalFSM().getState().getName();
                }
            }
        };
        factory.association = new TestAssociation(false);
        factory.setFunctionality(Functionality.AS);
        factory.setM3UAManagement(management);
        factory.started = true;
        AspImpl asp = factory.createAsp();
        asp.setAs(as);
        as.appServerProcs.add(asp);
        asp.getLocalFSM().signal(TransitionState.COMM_UP);
        asp.getLocalFSM().signal(TransitionState.ASP_ACTIVE_SENT);
        asp.getLocalFSM().signal(TransitionState.ASP_ACTIVE_ACK);
        as.getPeerFSM().signal(TransitionState.AS_STATE_CHANGE_ACTIVE);

        factory.stop();

        assertEquals(AspState.DOWN_SENT.toString(), stateAtAspDown[0]);
    }

    /** A message of unknown class or type is dropped and skipped, without an exception, on SCTP and on TCP. */
    @Test
    public void unknownMessagesAreDroppedWithoutException() {
        final java.util.List<M3UAMessage> sent = new java.util.ArrayList<>();
        AspFactoryImpl factory = new AspFactoryImpl() {
            @Override
            protected void write(M3UAMessage message) {
                sent.add(message);
            }
        };
        factory.setM3UAManagement(new M3UAManagementImpl("AspFactoryImplTest"));

        factory.processPayload(IpChannelType.SCTP, header(1, 5, 1));    // class 5 is not M3UA
        factory.processPayload(IpChannelType.SCTP, header(1, 3, 9));    // ASPSM type 9 is not defined
        factory.processPayload(IpChannelType.TCP, header(1, 3, 9));
        assertEquals(0, sent.size());
    }

    /** An 8-byte M3UA common header without parameters. */
    private static ByteBuf header(int version, int messageClass, int messageType) {
        return io.netty.buffer.Unpooled.wrappedBuffer(new byte[]{(byte) version, 0, (byte) messageClass, (byte) messageType, 0, 0, 0, 8});
    }

    /** ASP Active is per Routing Context; a second AS on the association is not throttled. */
    @Test
    public void sendAspActive_throttlesPerAsNotPerAssociation() {
        final java.util.List<Long> sentRcs = new java.util.ArrayList<>();
        M3UAManagementImpl management = new M3UAManagementImpl("AspFactoryImplTest");
        AspFactoryImpl factory = new AspFactoryImpl() {
            @Override
            protected void write(M3UAMessage message) {
                sentRcs.add(((org.mobicents.protocols.ss7.m3ua.message.asptm.ASPActive) message).getRoutingContext()
                        .getRoutingContexts()[0]);
            }
        };
        factory.setM3UAManagement(management);
        AsImpl as1 = new AsImpl("as1", management.parameterFactory.createRoutingContext(new long[]{1}), null, 1,
                Functionality.AS, ExchangeType.SE, null, null);
        AsImpl as2 = new AsImpl("as2", management.parameterFactory.createRoutingContext(new long[]{2}), null, 1,
                Functionality.AS, ExchangeType.SE, null, null);
        as1.setM3UAManagement(management);
        as2.setM3UAManagement(management);

        factory.sendAspActive(as1);
        factory.sendAspActive(as2);
        factory.sendAspActive(as1);                 // retry within 2 s: throttled

        assertEquals(java.util.Arrays.asList(1L, 2L), sentRcs);
    }

    /**
     * RFC 4666 4.4: ASPSM, ASPTM, MGMT and RKM messages SHOULD use sequenced delivery (an ASP Up Ack must not be
     * overtaken by an ERR, an ASP Active Ack not by a NTFY); SSNM (DUNA, DAUD...) may stay unordered. All on stream 0.
     */
    @Test
    public void write_nonTransferMessagesGoOrderedOnStreamZeroExceptSsnm() {
        int[][] ordered = { { MessageClass.ASP_STATE_MAINTENANCE, MessageType.ASP_UP },
                { MessageClass.ASP_STATE_MAINTENANCE, MessageType.ASP_UP_ACK },
                { MessageClass.ASP_TRAFFIC_MAINTENANCE, MessageType.ASP_ACTIVE },
                { MessageClass.ASP_TRAFFIC_MAINTENANCE, MessageType.ASP_ACTIVE_ACK },
                { MessageClass.MANAGEMENT, MessageType.ERROR },
                { MessageClass.ROUTING_KEY_MANAGEMENT, MessageType.REG_REQUEST } };
        for (int[] m : ordered)
            assertSentOnStreamZero(m[0], m[1], false);
        assertSentOnStreamZero(MessageClass.SIGNALING_NETWORK_MANAGEMENT, MessageType.DESTINATION_STATE_AUDIT, true);
    }

    private static void assertSentOnStreamZero(int messageClass, int messageType, boolean unordered) {
        TestAssociation association = new TestAssociation(false);
        M3UAMessage message = new MessageFactoryImpl().createMessage(messageClass, messageType);
        if (message instanceof org.mobicents.protocols.ss7.m3ua.message.mgmt.Error)    // mandatory parameter
            ((org.mobicents.protocols.ss7.m3ua.message.mgmt.Error) message).setErrorCode(
                    new ParameterFactoryImpl().createErrorCode(ErrorCode.Invalid_Routing_Context));
        newFactory(association).write(message);
        String what = "class " + messageClass + " type " + messageType;
        assertEquals(what, unordered, association.payloadData.isUnordered());
        assertEquals(what, 0, association.payloadData.getStreamNumber());
        ReferenceCountUtil.release(association.byteBuf);
    }

    /** ASP Active Ack naming an RC we have no ASP for: ERR Invalid Routing Context back, no NullPointerException. */
    @Test
    public void aspActiveAckWithUnknownRcSendsInvalidRoutingContextError() {
        final List<M3UAMessage> sent = new ArrayList<>();
        AspFactoryImpl factory = new AspFactoryImpl() {
            @Override
            protected void write(M3UAMessage message) {
                sent.add(message);
            }
        };
        factory.association = new TestAssociation(false);
        factory.setFunctionality(Functionality.AS);
        factory.setM3UAManagement(new M3UAManagementImpl("AspFactoryImplTest"));
        factory.started = true;
        ASPActiveAck ack = (ASPActiveAck) new MessageFactoryImpl().createMessage(MessageClass.ASP_TRAFFIC_MAINTENANCE,
                MessageType.ASP_ACTIVE_ACK);
        ack.setRoutingContext(new ParameterFactoryImpl().createRoutingContext(new long[] { 999 }));

        factory.read(ack);

        assertEquals(1, sent.size());
        org.mobicents.protocols.ss7.m3ua.message.mgmt.Error error = (org.mobicents.protocols.ss7.m3ua.message.mgmt.Error) sent.get(0);
        assertEquals(ErrorCode.Invalid_Routing_Context, error.getErrorCode().getCode());
        assertArrayEquals(new long[] { 999 }, error.getRoutingContext().getRoutingContexts());
    }

    @Test
    public void onlyDataMessagesAreCounted() {
        TestAssociation association = new TestAssociation(false);
        AspFactoryImpl factory = new AspFactoryImpl("asp1", 256, 1, false);
        factory.association = association;
        factory.setM3UAManagement(new M3UAManagementImpl("AspFactoryImplTest"));
        factory.setFunctionality(Functionality.AS);
        PayloadDataImpl data = (PayloadDataImpl) new MessageFactoryImpl().createMessage(MessageClass.TRANSFER_MESSAGES,
                MessageType.PAYLOAD);
        data.setData(new ParameterFactoryImpl().createProtocolData(1, 2, 3, 2, 0, 0, new byte[] { 1 }));

        factory.write(newAspUp());
        ReferenceCountUtil.release(association.byteBuf);
        assertEquals(0, factory.getDataSent());
        factory.write(data);
        ReferenceCountUtil.release(association.byteBuf);
        assertEquals(1, factory.getDataSent());
        assertEquals(0, factory.getDataReceived());

        factory.read(data);
        assertEquals(1, factory.getDataReceived());
        assertEquals(1, factory.getDataSent());

        factory.association = new TestAssociation(true); // a send that fails is not counted
        factory.write(data);
        assertEquals(1, factory.getDataSent());
    }

    /**
     * Field captures: SGs send BEAT mostly without parameters, some with Heartbeat Data. RFC 4666 3.5.6: the BEAT ACK
     * returns the data unchanged.
     */
    @Test
    public void heartbeatIsAnsweredWithItsOwnData() {
        assertBeatAck(new byte[] { 1, 0, 3, 6, 0, 0, 0, 8 }, new byte[] { 1, 0, 3, 3, 0, 0, 0, 8 });
        assertBeatAck(new byte[] { 1, 0, 3, 6, 0, 0, 0, 16, 0, 9, 0, 8, 1, 2, 3, 4 },
                new byte[] { 1, 0, 3, 3, 0, 0, 0, 16, 0, 9, 0, 8, 1, 2, 3, 4 });
    }

    private static void assertBeatAck(byte[] expected, byte[] beat) {
        TestAssociation association = new TestAssociation(false);
        newFactory(association).processPayload(IpChannelType.SCTP, Unpooled.wrappedBuffer(beat));
        assertNotNull("no answer to the BEAT", association.byteBuf);
        assertArrayEquals(expected, io.netty.buffer.ByteBufUtil.getBytes(association.byteBuf));
        ReferenceCountUtil.release(association.byteBuf);
    }

    private static AspFactoryImpl newFactory(TestAssociation association) {
        AspFactoryImpl factory = new AspFactoryImpl();
        factory.association = association;
        factory.setM3UAManagement(new M3UAManagementImpl("AspFactoryImplTest"));
        return factory;
    }

    private static M3UAMessage newAspUp() {
        return new MessageFactoryImpl().createMessage(MessageClass.ASP_STATE_MAINTENANCE, MessageType.ASP_UP);
    }

    private static final class TestAssociation implements Association {
        private final boolean failSend;
        private ByteBuf byteBuf;
        private PayloadData payloadData;

        private TestAssociation(boolean failSend) {
            this.failSend = failSend;
        }

        @Override
        public void send(PayloadData payloadData) throws Exception {
            this.byteBuf = payloadData.getByteBuf();
            this.payloadData = payloadData;
            if (failSend) {
                throw new Exception("send failed");
            }
        }

        @Override
        public ByteBufAllocator getByteBufAllocator() throws Exception {
            return UnpooledByteBufAllocator.DEFAULT;
        }

        @Override
        public IpChannelType getIpChannelType() {
            return null;
        }

        @Override
        public AssociationType getAssociationType() {
            return null;
        }

        @Override
        public String getName() {
            return "test-association";
        }

        @Override
        public boolean isStarted() {
            return true;
        }

        @Override
        public boolean isConnected() {
            return true;
        }

        @Override
        public boolean isUp() {
            return true;
        }

        @Override
        public AssociationListener getAssociationListener() {
            return null;
        }

        @Override
        public void setAssociationListener(AssociationListener associationListener) {
        }

        @Override
        public String getHostAddress() {
            return null;
        }

        @Override
        public int getHostPort() {
            return 0;
        }

        @Override
        public String getPeerAddress() {
            return null;
        }

        @Override
        public int getPeerPort() {
            return 0;
        }

        @Override
        public String getServerName() {
            return null;
        }

        @Override
        public String[] getExtraHostAddresses() {
            return null;
        }

        @Override
        public void acceptAnonymousAssociation(AssociationListener associationListener) throws Exception {
        }

        @Override
        public void rejectAnonymousAssociation() {
        }

        @Override
        public void stopAnonymousAssociation() throws Exception {
        }
    }
}
