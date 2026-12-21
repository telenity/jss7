package org.mobicents.protocols.ss7.sccp.impl;

/**
 * Observes SCCP management messages received from the network; see
 * {@link SccpStackImpl#setManagementObserver(SccpManagementObserver)}. Every method defaults to doing nothing, so an
 * observer implements only what it needs and methods can be added later.
 * <p>
 * Methods are called on the MTP delivery thread of the message, after the message is applied: they must return
 * quickly and must not block, or SCCP delivery on that thread waits. An exception thrown is logged and ignored.
 */
public interface SccpManagementObserver {

    /**
     * A subsystem allowed message was received from the network and applied. Not called for a state set any other
     * way, such as on MTP-RESUME or by {@link SccpManagement#allowRemoteSsn(int, int)}.
     *
     * @param affectedPc the affected point code
     * @param affectedSsn the affected subsystem number; 1 means the remote SCCP
     */
    default void onSsa(int affectedPc, int affectedSsn) {
    }
}
