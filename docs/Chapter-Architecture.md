# Architecture

jSS7 is a Java implementation of the SS7 protocol stack above the transport layer. This fork, maintained by Telenity, is derived from Mobicents/RestComm jSS7 2.0.0.CR2 and keeps the SIGTRAN path only: **SCTP → M3UA → SCCP → TCAP**. Hardware MTP2/MTP3 boards, linksets, ISUP, the JBoss service wrapper and the simulator are removed.

## Contents

- [SS7 in brief](#ss7-in-brief)
- [Layers and modules](#layers-and-modules)
- [Wiring the stack](#wiring-the-stack)
- [Management](#management)
- [Persistence](#persistence)
- [Counters](#counters)
- [Performance and tuning](#performance-and-tuning)
- [Building](#building)

## SS7 in brief

SS7 (Signaling System No. 7) is the ITU-T family of protocols that telephone networks use to set up, control and tear down calls and to carry non-call-related transactions such as mobile location updates and USSD. Its levels map loosely onto the OSI model:

<img src="images/ss7-fig3.gif" width="420" alt="SS7 stack overview" />

| SS7 level | Purpose | jSS7 |
|-----------|---------|------|
| MTP1, MTP2 | Physical and link layer over TDM | Not included; replaced by IP transport |
| MTP3 | Network layer: point codes, routing, link management | Provided over IP by **M3UA** (RFC 4666) on top of **SCTP** (RFC 4960) |
| SCCP | Global title translation, subsystem addressing, connectionless transfer | **sccp** module |
| TCAP | Transactions and dialogs between applications, ASN.1 components | **tcap** module |
| MAP, CAP, INAP | Application protocols | Built by users on top of TCAP |

## Layers and modules

```
 +-----------------------------------------+
 |  Application (MAP / CAP / your code)    |
 +-----------------------------------------+
 |  tcap        Dialogs, components, ASN.1 |   tcap-api, tcap-impl, asn
 +-----------------------------------------+
 |  sccp        GTT, routing, SCMG         |   sccp-api, sccp-impl
 +-----------------------------------------+
 |  m3ua        AS/ASP, routes, MTP3 user  |   m3ua/api, m3ua/impl  (implements mtp-api Mtp3UserPart)
 +-----------------------------------------+
 |  sctp        Netty SCTP / TCP transport |   sctp-api, sctp-impl
 +-----------------------------------------+
```

| Module | Content |
|--------|---------|
| `sctp` | `Management` API and the Netty 4 implementation `NettySctpManagementImpl`. Servers and associations; SCTP multi-homing and a TCP fallback for environments without kernel SCTP. |
| `mtp` | `Mtp3UserPart` API shared by any MTP3 provider, plus base classes. M3UA is the only provider in this fork. |
| `m3ua` | `M3UAManagementImpl` implements `Mtp3UserPart`. Application servers, ASPs, routes, the ASP/AS state machines and heartbeat. |
| `sccp` | `SccpStackImpl` with the router (rules, primary and backup addresses, service access points, destinations) and resources (remote point codes and subsystems). Connectionless classes 0 and 1, UDT / XUDT / LUDT with segmentation. |
| `asn` | ASN.1 BER encoder and decoder used by TCAP. |
| `tcap` | `TCAPStackImpl`, dialogs, invoke and result components, timers. |
| `management` | `shell-server-api`: the `ShellExecutor` interface that the `sctp`, `m3ua` and `sccp` commands implement. See the [Shell Command Reference](Chapter-Shell.md). |

Each layer exposes a provider object to the layer above and receives its transport from the layer below. Nothing is looked up through JNDI or a container; the objects are created and wired in plain Java.

## Wiring the stack

The minimal bootstrap creates the four layers bottom-up and starts them in the same order. The names given to the management objects are also the names of their persistence files.

```java
// 1. SCTP transport
NettySctpManagementImpl sctp = new NettySctpManagementImpl("sctp");
sctp.setPersistDir(persistDir);
sctp.start();

// 2. M3UA on top of SCTP; it is the MTP3 provider for SCCP
M3UAManagementImpl m3ua = new M3UAManagementImpl("m3ua");
m3ua.setPersistDir(persistDir);
m3ua.setTransportManagement(sctp);
m3ua.start();

// 3. SCCP; the id passed to setMtp3UserPart is the <mtp3-id> used by "sccp sap create"
SccpStackImpl sccp = new SccpStackImpl("sccp");
sccp.setPersistDir(persistDir);
sccp.setMtp3UserPart(1, m3ua);
sccp.start();

// 4. TCAP bound to local subsystem 8
TCAPStackImpl tcap = new TCAPStackImpl(sccp.getSccpProvider(), 8);
tcap.start();
```

Configuration of associations, application servers, routes, SCCP addresses and rules is done either through the management APIs on these objects or through the shell commands, which call the same APIs. Once persisted, the configuration is reloaded on the next `start()`.

Stop in reverse order: `tcap.stop()`, `sccp.stop()`, `m3ua.stop()`, `sctp.stop()`.

## Management

Every management object implements `ShellExecutor` from `management/shell-server-api`. A host application collects the executors and dispatches a command line to the one whose `handles(String)` accepts the first word:

```java
SCTPShellExecutor sctpExec = new SCTPShellExecutor();
sctpExec.setSctpManagement(sctp);
M3UAShellExecutor m3uaExec = new M3UAShellExecutor();
m3uaExec.setM3uaManagement(m3ua);
SccpExecutor sccpExec = new SccpExecutor();
sccpExec.setSccpStack(sccp);
List<ShellExecutor> executors = Arrays.asList(sctpExec, m3uaExec, sccpExec);

String run(String line) {
    String[] args = line.trim().split("\\s+");
    for (ShellExecutor e : executors) {
        if (e.handles(args[0])) return e.execute(args);
    }
    return "Invalid Command";
}
```

The full command set is documented in the [Shell Command Reference](Chapter-Shell.md).

## Persistence

Each management object writes its configuration as an XML file in its persist directory and reads it back on start:

| Object | File | System property for the directory |
|--------|------|-----------------------------------|
| `NettySctpManagementImpl` | `<name>_sctp.xml` | `sctp.persist.dir` |
| `M3UAManagementImpl` | `<name>_m3ua.xml` | `m3ua.persist.dir` |
| `SccpStackImpl` router | `sccprouter.xml` | `sccprouter.persist.dir` |
| `SccpStackImpl` resources | `sccpresource.xml` | `sccpresource.persist.dir` |

If `setPersistDir` is not called, each component reads its own system property from the table and falls back to `user.dir`.

## Counters

Each layer keeps a small set of counters for traffic and for the reasons traffic fails. They are always on; there is nothing to configure or start. Except for `getPendingWriteBytes()`, which is a current level, every value only grows from the creation of its object on and is never reset. A reader keeps its last reading and takes the difference, so several readers can work at different intervals. Values are kept in memory only: a process restart starts them from zero.

The stack only counts. Sampling, storing and exporting the values is left to the host application. The SCTP, M3UA and SCCP counters can also be read from the shell with `sctp association stats`, `m3ua asp stats`, `sccp stats` and `sccp rsp stats`, see [Chapter-Shell.md](Chapter-Shell.md#show-association-counters). There is no shell command for TCAP.

```java
AspFactory asp = m3ua.getAspfactories().get(0);
long dataSent = asp.getDataSent();
long downs = asp.getAssociation().getDownCount();

SccpCounters sccpCounters = sccp.getCounters();
long noRule = sccpCounters.getRoutingFailures(ReturnCauseValue.NO_TRANSLATION_FOR_ADDRESS);
long udtsSent = sccpCounters.getSent(SccpMessage.MESSAGE_TYPE_UDTS);

TcapCounters tcapCounters = tcap.getCounters();
long outgoingDialogs = tcapCounters.getSent(0x62);         // TC-BEGIN
long unknownTid = tcapCounters.getPAbortsReceived(PAbortCauseType.UnrecognizedTxID);
```

The last column gives the ITU-T Q.752 (06/97) measurement a counter corresponds to. The set is a selection, not a full Q.752 implementation, and Q.752 details such as the failure cause per destination and the report of the first event are not provided.

**SCTP and M3UA**, per association:

| Counter | Counts | Q.752 |
|---------|--------|-------|
| `AspFactory.getDataSent()`, `getDataReceived()` | M3UA DATA messages; management and heartbeat messages are not included | - |
| `Association.getDownCount()` | Changes from up to down, a deliberate stop included | - |
| `Association.getPendingWriteBytes()` | Estimated bytes accepted for sending and not yet handed to the operating system, whose socket buffer is not included. A fixed overhead for each message (96 bytes by default) is part of it. 0 while down. A value that stays high means the peer or the network does not keep up. | - |

**SCCP**, per stack, `SccpStackImpl.getCounters()`:

| Counter | Counts | Q.752 |
|---------|--------|-------|
| `getRoutingFailures(cause)` | Messages that could not be routed or delivered, by return cause, whether or not they asked for their return. A local SSN without a listener is `SUBSYSTEM_FAILURE`. | 7.1 to 7.7, 7.9, 7.13 |
| `getSyntaxErrors()` | Received messages that could not be decoded, unknown message types included | 7.8 |
| `getReassemblyFailures()` | Reassembly timer expiries, and segments that are out of sequence, a repeated first segment, or without a reassembly in progress | 7.10, 7.11 |
| `getSent(type)`, `getReceived(type)` | Messages exchanged with MTP by message type; each segment counts | 9 bis.1 to 9 bis.4, 9 bis.13 to 9 bis.20 |

> [!NOTE]
> One lost segment can count as more than one reassembly failure, because the segments after it find no reassembly in progress. A timer expiry or an out-of-sequence segment also adds to `getRoutingFailures(ERR_IN_MSG_TRANSPORT)`, so do not add the two counters up.

**SCCP**, per remote signaling point (`sccp rsp`), `SccpResource.getRemoteSpcs()`:

| Counter | Counts | Q.752 |
|---------|--------|-------|
| `getMessagesSent()` | Messages handed to MTP for this point code. A segmented message counts once; SCCP management messages do not count. | - |
| `getMessagesFailed()` | Messages for this point code that were dropped or returned, because it or its subsystem was not available or sending failed. The cause is only in `getRoutingFailures(cause)`; when MTP refuses the message with an exception, for example because M3UA has no AS for the route, no cause is counted. | - |
| `getNoticesReceived()` | UDTS, XUDTS and LUDTS messages received from this point code; each segment counts | - |

With a mated STP pair these show which STP has the problem. When one STP returns the traffic, its `getNoticesReceived()` rises. When one STP is lost and the rule has the other as a second address, the traffic moves there: the lost one is prohibited (`isRemoteSpcProhibited()`) and its `getMessagesSent()` stops rising, but nothing has failed. `getMessagesFailed()` rises when there is no other address or sending fails; a message that finds no address of its rule available counts once at each of their point codes. A message without a matching rule has no point code and is only in `getRoutingFailures(cause)`. When the STP translates the global title, the final destination is not visible here: only the STP is.

**TCAP**, per stack (one local subsystem), `TCAPStackImpl.getCounters()`:

| Counter | Counts | Q.752 |
|---------|--------|-------|
| `getSent(octet)`, `getReceived(octet)` | TCAP messages by type, the first octet: `0x61` UNI, `0x62` BEGIN, `0x64` END, `0x65` CONTINUE, `0x67` ABORT. BEGIN gives the outgoing and incoming dialogs. Received malformed messages are included. | 13.1, 13.2 |
| `getPAbortsSent(cause)` | ABORT messages sent with a P-Abort cause. The one that ends a timed out dialog has none, see `getDialogTimeouts()`. | 14.4 |
| `getPAbortsReceived(cause)` | Provider aborts received for an open dialog, by the cause the TC user gets. `AbnormalDialogue`, `NoCommonDialoguePortion` and `NoReasonGiven` are derived from the dialogue portion. | 14.1, 14.10 |
| `getUserAbortsSent()`, `getUserAbortsReceived()` | Dialogs aborted by the local or the remote TC user. The sent count includes dialogs the peer has not answered yet, for which no ABORT is required. It excludes failed attempts to send an ABORT. | - |
| `getInvokeTimeouts()` | Class 1 invokes that got no answer in time; for the other classes no answer is a normal outcome | 14.7 |
| `getDialogTimeouts()` | Dialogs ended by the dialog idle timer; not counted when the application extends the dialog with `keepAlive()`, or ends or aborts it itself in `onDialogTimeout` | - |

Q.752 asks for 5-minute intervals for most of the traffic and TC measurements above and 30-minute intervals for network planning. For the SCCP failures it uses "first and interval": the first event is reported at once, the later ones only as a count at the end of the interval. Sampling every 5 minutes covers these; longer periods are sums of the samples.

## Performance and tuning

### Socket buffers

jSS7 sets no `SO_RCVBUF` / `SO_SNDBUF` on SCTP associations, so the kernel defaults apply. At high TPS these buffers, not CPU, are the first limit.

| Setting | Recommendation |
|---------|----------------|
| `net.core.rmem_default`, `net.core.wmem_default` | 4 MB (`4194304`) was enough in the lab: with the common default `212992` a lab SGW dropped SCTP DATA chunks and retransmitted under load; with 4 MB the same load ran clean. |
| `net.core.rmem_max`, `net.core.wmem_max` | At least the default values above. |

> [!NOTE]
> Linux starts an SCTP association with an advertised receive window of half the socket receive buffer, so a window of `106496` goes with `rmem_default=212992`. Check the buffer itself with the sysctls below.

Checking a running host:

```
sysctl net.core.rmem_default net.core.wmem_default net.core.rmem_max net.core.wmem_max
nstat -az | grep -E 'SctpInDataChunkDiscards|SctpT3RtxExpireds'
```

A rising `SctpInDataChunkDiscards` under load is a signal to investigate. The counter also counts other discards (duplicate TSNs, invalid streams), so on its own it does not prove the receive buffer is too small.

### SCTP streams

SCTP delivers in order within a stream only, so a lost packet holds back the later messages of its own stream and no other. M3UA sends DATA on streams 1..n-1 (stream 0 carries management, RFC 4666) and maps each SLS to one stream. More streams in use means a loss stalls a smaller share of the traffic.

Stream counts are not negotiated. Each side offers its outbound count (OS) and its inbound limit (MIS) in INIT / INIT-ACK, and each direction uses min(sender OS, receiver MIS) (RFC 9260 5.1.1). jSS7 builds its SLS table from the outbound count of the association, min(own OS, peer MIS); the inbound count plays no part.

| Setting | Default | Recommendation |
|---------|---------|----------------|
| `NettySctpManagementImpl.setInitMaxOutStreams` | `0`: kernel default, 10 on Linux (9 data streams) | `17`: one stream for each ITU SLS 0..15. STPs seen in deployment captures answer INIT with OS=17 and accept at most 17 inbound streams, so a larger value buys nothing there. |
| `NettySctpManagementImpl.setInitMaxInStreams` | `0`: kernel default, accepts any peer OS | Keep `0`. |

Set both before `start()`. The values apply to associations and servers started afterwards and are not persisted.

```java
NettySctpManagementImpl sctp = new NettySctpManagementImpl("sctp");
sctp.setInitMaxOutStreams(17);
sctp.setPersistDir(persistDir);
sctp.start();
```

The SLS range limits what the stream count can do. SCCP class 0 traffic has SLS 0..15 (SCCP's `slsFilter`); class 1 uses TCAP's `maxSeqControl` (ITU: 15). Load sharing then splits the SLS values over the associations. With two SGPs each association sees 8 values, which fit in the kernel default. With one association, or with a split that leaves SLS values 9 apart on the same association (SLS 0 and 9 both map to stream 1 when there are 9 data streams), the default puts two SLS values on one stream.

### SCTP timers

Linux starts every association with timer values meant for the open Internet: a retransmission timeout (RTO) of at least 1 s that backs off up to 60 s, and a heartbeat every 30 s. A lost packet that fast retransmit does not recover then waits at least 1 s, and every message behind it on the same stream waits with it; a failed peer can take minutes to be declared down. Signalling networks are engineered LANs or metro links with round trips of a few milliseconds, so much shorter timers are safe there (RFC 4166).

jSS7 recommends:

| sysctl | Linux default | jSS7 recommendation | Why |
|--------|---------------|---------------------|-----|
| `net.sctp.rto_min` | 1000 ms | 300 ms | Above a peer's delayed SACK (200 ms on a default Linux peer) plus the round trip, so late acknowledgements do not cause retransmissions. |
| `net.sctp.rto_initial` | 3000 ms | 500 ms | Used before the first round trip is measured, for INIT and the first DATA. |
| `net.sctp.rto_max` | 60000 ms | 1000 ms | Caps the back-off, so a burst of losses stalls a stream for at most 1 s at a time. |
| `net.sctp.hb_interval` | 30000 ms | 1000 ms | Detects a failed idle path, such as the standby path of a multi-homed association, within seconds. Heartbeats go out only on paths without data. |
| `net.sctp.sack_timeout` | 200 ms | 50 ms | Acknowledges a lone message sooner, so a peer with a short RTO does not retransmit it needlessly. |
| `net.sctp.prsctp_enable` | 1 | 0 | Stops advertising partial reliability (RFC 3758) in INIT. jSS7 never abandons a message, so nothing is lost; with 0 a peer cannot skip messages with FORWARD-TSN either, and peers that reject an INIT carrying the Forward-TSN-Supported parameter accept the association. |
| `net.sctp.path_max_retrans` | 5 | 5 (default) | With the RTO values above a path is declared failed after about 5 s without acknowledgement. |
| `net.sctp.association_max_retrans` | 10 | 10 (default) | The association is declared failed after about 10 s; keep it at least `path_max_retrans` × the number of paths. |

`SCTP_NODELAY` needs no setting: jSS7 always sets it, so messages are sent at once instead of waiting to fill a packet.

jSS7 cannot set the timers itself, since the JDK SCTP API has no option for them. Set them on the host, where they apply to associations created afterwards:

```
cat > /etc/sysctl.d/90-sctp.conf <<EOF
net.sctp.rto_min = 300
net.sctp.rto_initial = 500
net.sctp.rto_max = 1000
net.sctp.hb_interval = 1000
net.sctp.sack_timeout = 50
net.sctp.prsctp_enable = 0
EOF
sysctl --system
```

> [!NOTE]
> The `net.sctp` sysctls are per network namespace. In a container set them inside the container's namespace; in Kubernetes they are unsafe sysctls, which the kubelet must allow (`--allowed-unsafe-sysctls='net.sctp.*'`) before a pod can set them in `securityContext.sysctls`.

> [!WARNING]
> These values assume round trips well below 100 ms. On a longer path raise `rto_min` to at least the peer's delayed SACK time plus 1.2 × the round trip, and `rto_max` to about three times `rto_min`.

## Building

Java 8 or newer and Maven 3 are required.

```
mvn install
```

runs every module's tests and installs the jars. Documentation PDFs are not part of the default build; they are produced with `mvn -Pdocs -pl docs package`.
