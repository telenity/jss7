package org.mobicents.protocols.sctp.netty;

import io.netty.channel.sctp.nio.NioSctpChannel;

import java.io.IOException;

import com.sun.nio.sctp.SctpStandardSocketOptions;

/**
 * A client SCTP channel that can be closed with an ABORT instead of a graceful SHUTDOWN. Netty's SCTP channel config does
 * not pass SO_LINGER through, so it is set on the JDK channel directly.
 */
public class AbortableNioSctpChannel extends NioSctpChannel {

    /**
     * SO_LINGER=0: the next close sends ABORT and frees the local port at once, instead of a SHUTDOWN that a dead peer
     * never answers (the port then stays bound until the retransmissions run out).
     */
    void setLingerZero() throws IOException {
        javaChannel().setOption(SctpStandardSocketOptions.SO_LINGER, 0);
    }
}
