package org.mobicents.protocols.ss7.m3ua.impl;

import static org.junit.Assert.assertArrayEquals;

import java.lang.reflect.Field;

import org.junit.Test;

/** Data goes on streams 1..(outbound - 1); the peer's outbound count (our inbound) must not shrink that range. */
public class AspFactorySlsTableTest {

    @Test
    public void spreadsOverAllOutboundStreamsWhateverThePeerOpens() throws Exception {
        // we got 32 outbound, the peer opened only 3 towards us: still streams 1..31
        assertArrayEquals(new int[] { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16 }, slsTable(3, 32, 16));
        assertArrayEquals(new int[] { 1, 2, 3, 1, 2, 3, 1, 2 }, slsTable(32, 4, 8));
    }

    @Test
    public void singleOutboundStreamCarriesEverythingOnStreamZero() throws Exception {
        assertArrayEquals(new int[] { 0, 0, 0, 0 }, slsTable(32, 1, 4));
    }

    private static int[] slsTable(int inbound, int outbound, int maxSequenceNumber) throws Exception {
        AspFactoryImpl factory = new AspFactoryImpl("asp", maxSequenceNumber, 1, false);
        factory.onCommunicationUp(null, inbound, outbound);
        Field f = AspFactoryImpl.class.getDeclaredField("slsTable");
        f.setAccessible(true);
        return (int[]) f.get(factory);
    }
}
