package io.vproxy.quiche;

import io.vproxy.pni.annotation.*;

import java.nio.ByteBuffer;

@SuppressWarnings("unused")
@Downcall
@Include("vpquiche.h")
interface PNIQuicheFunc {
    @Name("vpquiche_abi_version")
    @Style(Styles.critical)
    int abiVersion();

    @Name("vpquiche_version")
    @Style(Styles.critical)
    String version();

    @Name("vpquiche_config_new")
    @Style(Styles.critical)
    @NoAlloc
    PNIQuicheConfig configNew(@Unsigned int version);

    @Name("vpquiche_pni_connect")
    @NoAlloc
    @Impl(c = """
        env->return_ = vpquiche_connect(serverName, scid, scidLen,
            localFamily, localAddress, localAddressLen, localPort, localScope,
            peerFamily, peerAddress, peerAddressLen, peerPort, peerScope, config);
        return 0;
        """)
    PNIQuicheConn connect(String serverName,
                          @Raw ByteBuffer scid, int scidLen,
                          int localFamily, @Raw ByteBuffer localAddress, int localAddressLen, @Unsigned int localPort, @Unsigned int localScope,
                          int peerFamily, @Raw ByteBuffer peerAddress, int peerAddressLen, @Unsigned int peerPort, @Unsigned int peerScope,
                          PNIQuicheConfig config);

    @Name("vpquiche_pni_accept")
    @NoAlloc
    @Impl(c = """
        env->return_ = vpquiche_accept(scid, scidLen, originalDcid, originalDcidLen,
            localFamily, localAddress, localAddressLen, localPort, localScope,
            peerFamily, peerAddress, peerAddressLen, peerPort, peerScope, config);
        return 0;
        """)
    PNIQuicheConn accept(@Raw ByteBuffer scid, int scidLen,
                         @Raw ByteBuffer originalDcid, int originalDcidLen,
                         int localFamily, @Raw ByteBuffer localAddress, int localAddressLen, @Unsigned int localPort, @Unsigned int localScope,
                         int peerFamily, @Raw ByteBuffer peerAddress, int peerAddressLen, @Unsigned int peerPort, @Unsigned int peerScope,
                         PNIQuicheConfig config);

    @Name("vpquiche_h3_config_new")
    @Style(Styles.critical)
    @NoAlloc
    PNIQuicheH3Config h3ConfigNew();

    @Name("vpquiche_pni_header_info")
    @Impl(c = "env->return_ = vpquiche_header_info(packet, off, len, localCidLen, header, token, tokenOff, tokenCap); return 0;")
    int headerInfo(@Raw ByteBuffer packet, int off, int len, int localCidLen,
                   PNIQuicheHeader header, @Raw ByteBuffer token, int tokenOff, int tokenCap);

    @Name("vpquiche_pni_version_is_supported")
    @Impl(c = "env->return_ = vpquiche_version_is_supported(version) ? 1 : 0; return 0;")
    boolean versionIsSupported(@Unsigned int version);

    @Name("vpquiche_pni_negotiate_version")
    @Impl(c = """
        env->return_ = vpquiche_negotiate_version(scid, scidOff, scidLen, dcid, dcidOff, dcidLen, out, outOff, outCap);
        return 0;
        """)
    long negotiateVersion(@Raw ByteBuffer scid, int scidOff, int scidLen,
                          @Raw ByteBuffer dcid, int dcidOff, int dcidLen,
                          @Raw ByteBuffer out, int outOff, int outCap);

    @Name("vpquiche_pni_retry")
    @Impl(c = """
        env->return_ = vpquiche_retry(scid, scidOff, scidLen, dcid, dcidOff, dcidLen,
            newScid, newScidOff, newScidLen, token, tokenOff, tokenLen, version, out, outOff, outCap);
        return 0;
        """)
    long retry(@Raw ByteBuffer scid, int scidOff, int scidLen,
               @Raw ByteBuffer dcid, int dcidOff, int dcidLen,
               @Raw ByteBuffer newScid, int newScidOff, int newScidLen,
               @Raw ByteBuffer token, int tokenOff, int tokenLen,
               @Unsigned int version,
               @Raw ByteBuffer out, int outOff, int outCap);
}

@SuppressWarnings("unused")
@Struct(skip = true, typedef = false)
@Include("vpquiche.h")
@Name("quiche_config")
@PointerOnly
abstract class PNIQuicheConfig {
    @Name("vpquiche_config_free")
    @Style(Styles.critical)
    abstract void free();

    @Name("vpquiche_pni_config_set_application_protos")
    @Impl(c = "env->return_ = vpquiche_config_set_application_protos(self, protocols, off, len); return 0;")
    abstract int setApplicationProtocols(@Raw ByteBuffer protocols, int off, int len);

    @Name("vpquiche_pni_config_load_cert_chain_from_pem_file")
    @Impl(c = "env->return_ = vpquiche_config_load_cert_chain_from_pem_file(self, path); return 0;")
    abstract int loadCertChain(String path);

    @Name("vpquiche_pni_config_load_priv_key_from_pem_file")
    @Impl(c = "env->return_ = vpquiche_config_load_priv_key_from_pem_file(self, path); return 0;")
    abstract int loadPrivateKey(String path);

    @Name("vpquiche_pni_config_load_verify_locations_from_file")
    @Impl(c = "env->return_ = vpquiche_config_load_verify_locations_from_file(self, path); return 0;")
    abstract int loadVerifyLocations(String path);

    @Name("vpquiche_pni_config_verify_peer")
    @Impl(c = "vpquiche_config_verify_peer(self, verify); return 0;")
    abstract void verifyPeer(boolean verify);

    @Name("vpquiche_pni_config_apply_transport")
    @Impl(c = "env->return_ = vpquiche_config_apply_transport(self, config); return 0;")
    abstract int applyTransport(PNIQuicheTransportConfig config);

    @Name("vpquiche_pni_config_enable_pacing")
    @Impl(c = "vpquiche_config_enable_pacing(self, enabled); return 0;")
    abstract void enablePacing(boolean enabled);

    @Name("vpquiche_pni_config_enable_dgram")
    @Impl(c = "env->return_ = vpquiche_config_enable_dgram(self, enabled, receiveQueueLength, sendQueueLength); return 0;")
    abstract int enableDatagram(boolean enabled, int receiveQueueLength, int sendQueueLength);
}

@SuppressWarnings("unused")
@Struct(skip = true, typedef = false)
@AlwaysAligned
@Include("vpquiche.h")
@Name("vpquiche_transport_config")
class PNIQuicheTransportConfig {
    @Unsigned long idleTimeoutMillis;
    @Unsigned long maxData;
    @Unsigned long maxStreamDataBidiLocal;
    @Unsigned long maxStreamDataBidiRemote;
    @Unsigned long maxStreamDataUni;
    @Unsigned long maxStreamsBidi;
    @Unsigned long maxStreamsUni;
    @Unsigned long maxReceiveUdpPayloadSize;
    @Unsigned long maxSendUdpPayloadSize;
    @Unsigned long maxConnectionWindow;
    @Unsigned long maxStreamWindow;
    @Unsigned long activeConnectionIdLimit;
}

@SuppressWarnings("unused")
@Struct(skip = true, typedef = false)
@AlwaysAligned
@Include("vpquiche.h")
@Name("vpquiche_header")
class PNIQuicheHeader {
    @Unsigned int version;
    @Unsigned byte type;
    @Unsigned byte sourceConnectionIdLength;
    @Unsigned byte destinationConnectionIdLength;
    @Len(20) byte[] sourceConnectionId;
    @Len(20) byte[] destinationConnectionId;
    @Unsigned int tokenLength;
}

@SuppressWarnings("unused")
@Struct(skip = true, typedef = false)
@AlwaysAligned
@Include("vpquiche.h")
@Name("vpquiche_send_info")
class PNIQuicheSendInfo {
    @Unsigned byte fromFamily;
    @Len(16) byte[] fromAddress;
    @Unsigned short fromPort;
    @Unsigned int fromScope;
    @Unsigned byte toFamily;
    @Len(16) byte[] toAddress;
    @Unsigned short toPort;
    @Unsigned int toScope;
    @Unsigned long pacingDelayNanos;
}

@SuppressWarnings("unused")
@Struct(skip = true, typedef = false)
@Include("vpquiche.h")
@Name("quiche_connection_id_iter")
@PointerOnly
abstract class PNIQuicheConnectionIdIter {
    @Name("vpquiche_pni_connection_id_iter_next")
    @Impl(c = "env->return_ = vpquiche_connection_id_iter_next(self, out, off, cap); return 0;")
    abstract int next(@Raw ByteBuffer out, int off, int cap);

    @Name("vpquiche_pni_connection_id_iter_free")
    @Impl(c = "vpquiche_connection_id_iter_free(self); return 0;")
    abstract void free();
}

@SuppressWarnings("unused")
@Struct(skip = true, typedef = false)
@Include("vpquiche.h")
@Name("quiche_conn")
@PointerOnly
abstract class PNIQuicheConn {
    @Name("vpquiche_pni_conn_free")
    @Impl(c = "vpquiche_conn_free(self); return 0;")
    abstract void free();

    @Name("vpquiche_pni_conn_recv")
    @Impl(c = """
        env->return_ = vpquiche_conn_recv(self, packet, off, len,
            fromFamily, fromAddress, fromAddressLen, fromPort, fromScope,
            toFamily, toAddress, toAddressLen, toPort, toScope);
        return 0;
        """)
    abstract long receive(@Raw ByteBuffer packet, int off, int len,
                          int fromFamily, @Raw ByteBuffer fromAddress, int fromAddressLen, @Unsigned int fromPort, @Unsigned int fromScope,
                          int toFamily, @Raw ByteBuffer toAddress, int toAddressLen, @Unsigned int toPort, @Unsigned int toScope);

    @Name("vpquiche_pni_conn_send")
    @Impl(c = "env->return_ = vpquiche_conn_send(self, out, off, cap, info); return 0;")
    abstract long send(@Raw ByteBuffer out, int off, int cap, PNIQuicheSendInfo info);

    @Name("vpquiche_pni_conn_timeout_as_nanos")
    @Impl(c = "env->return_ = vpquiche_conn_timeout_as_nanos(self); return 0;")
    abstract long timeoutAsNanos();

    @Name("vpquiche_pni_conn_source_ids")
    @NoAlloc
    @Impl(c = "env->return_ = vpquiche_conn_source_ids(self, retired); return 0;")
    abstract PNIQuicheConnectionIdIter sourceIds(boolean retired);

    @Name("vpquiche_pni_conn_new_scid")
    @Impl(c = "env->return_ = vpquiche_conn_new_scid(self, scid, scidLen, resetToken, resetTokenLen, retireIfNeeded, (uint64_t *) sequence); return 0;")
    abstract int newSourceId(@Raw ByteBuffer scid, int scidLen,
                             @Raw ByteBuffer resetToken, int resetTokenLen,
                             boolean retireIfNeeded, @Raw long[] sequence);

    @Name("vpquiche_pni_conn_scids_left")
    @Impl(c = "env->return_ = vpquiche_conn_scids_left(self); return 0;")
    abstract long sourceIdsLeft();

    @Name("vpquiche_pni_conn_on_timeout")
    @Impl(c = "vpquiche_conn_on_timeout(self); return 0;")
    abstract void onTimeout();

    @Name("vpquiche_pni_conn_is_established")
    @Impl(c = "env->return_ = vpquiche_conn_is_established(self) ? 1 : 0; return 0;")
    abstract boolean isEstablished();

    @Name("vpquiche_pni_conn_is_closed")
    @Impl(c = "env->return_ = vpquiche_conn_is_closed(self) ? 1 : 0; return 0;")
    abstract boolean isClosed();

    @Name("vpquiche_pni_conn_is_draining")
    @Impl(c = "env->return_ = vpquiche_conn_is_draining(self) ? 1 : 0; return 0;")
    abstract boolean isDraining();

    @Name("vpquiche_pni_conn_close")
    @Impl(c = "env->return_ = vpquiche_conn_close(self, application, errorCode, reason, reasonOff, reasonLen); return 0;")
    abstract int close(boolean application, @Unsigned long errorCode, @Raw ByteBuffer reason, int reasonOff, int reasonLen);

    @Name("vpquiche_pni_conn_stream_send")
    @Impl(c = "env->return_ = vpquiche_conn_stream_send(self, streamId, data, off, len, fin, (uint64_t *) errorCode); return 0;")
    abstract long streamSend(@Unsigned long streamId, @Raw ByteBuffer data, int off, int len, boolean fin, @Raw long[] errorCode);

    @Name("vpquiche_pni_conn_stream_recv")
    @Impl(c = "env->return_ = vpquiche_conn_stream_recv(self, streamId, out, off, cap, fin, (uint64_t *) errorCode); return 0;")
    abstract long streamReceive(@Unsigned long streamId, @Raw ByteBuffer out, int off, int cap, @Raw int[] fin, @Raw long[] errorCode);

    @Name("vpquiche_pni_conn_stream_readable")
    @Impl(c = "env->return_ = vpquiche_conn_stream_readable(self, streamId) ? 1 : 0; return 0;")
    abstract boolean isStreamReadable(@Unsigned long streamId);

    @Name("vpquiche_pni_conn_stream_readable_next")
    @Impl(c = "env->return_ = vpquiche_conn_stream_readable_next(self); return 0;")
    abstract long readableStream();

    @Name("vpquiche_pni_conn_stream_writable_next")
    @Impl(c = "env->return_ = vpquiche_conn_stream_writable_next(self); return 0;")
    abstract long writableStream();

    @Name("vpquiche_pni_conn_stream_capacity")
    @Impl(c = "env->return_ = vpquiche_conn_stream_capacity(self, streamId); return 0;")
    abstract long streamCapacity(@Unsigned long streamId);

    @Name("vpquiche_pni_conn_stream_shutdown")
    @Impl(c = "env->return_ = vpquiche_conn_stream_shutdown(self, streamId, direction, errorCode); return 0;")
    abstract int streamShutdown(@Unsigned long streamId, int direction, @Unsigned long errorCode);

    @Name("vpquiche_pni_conn_stream_priority")
    @Impl(c = "env->return_ = vpquiche_conn_stream_priority(self, streamId, urgency, incremental); return 0;")
    abstract int streamPriority(@Unsigned long streamId, @Unsigned byte urgency, boolean incremental);

    @Name("vpquiche_pni_conn_peer_streams_left_bidi")
    @Impl(c = "env->return_ = vpquiche_conn_peer_streams_left_bidi(self); return 0;")
    abstract long peerBidirectionalStreamsLeft();

    @Name("vpquiche_pni_conn_dgram_max_writable_len")
    @Impl(c = "env->return_ = vpquiche_conn_dgram_max_writable_len(self); return 0;")
    abstract long datagramMaxWritableLength();

    @Name("vpquiche_pni_conn_dgram_recv_front_len")
    @Impl(c = "env->return_ = vpquiche_conn_dgram_recv_front_len(self); return 0;")
    abstract long datagramReceiveFrontLength();

    @Name("vpquiche_pni_conn_dgram_recv")
    @Impl(c = "env->return_ = vpquiche_conn_dgram_recv(self, out, off, cap); return 0;")
    abstract long datagramReceive(@Raw ByteBuffer out, int off, int cap);

    @Name("vpquiche_pni_conn_dgram_send")
    @Impl(c = "env->return_ = vpquiche_conn_dgram_send(self, data, off, len); return 0;")
    abstract long datagramSend(@Raw ByteBuffer data, int off, int len);

    @Name("vpquiche_pni_conn_application_proto_copy")
    @Impl(c = "env->return_ = vpquiche_conn_application_proto_copy(self, out, off, cap); return 0;")
    abstract long applicationProtocol(@Raw ByteBuffer out, int off, int cap);

    @Name("vpquiche_pni_conn_peer_cert_len")
    @Impl(c = "env->return_ = vpquiche_conn_peer_cert_len(self); return 0;")
    abstract long peerCertificateLength();

    @Name("vpquiche_pni_conn_peer_cert_copy")
    @Impl(c = "env->return_ = vpquiche_conn_peer_cert_copy(self, out, off, cap); return 0;")
    abstract long peerCertificate(@Raw ByteBuffer out, int off, int cap);

    @Name("vpquiche_pni_conn_send_ack_eliciting")
    @Impl(c = "env->return_ = vpquiche_conn_send_ack_eliciting(self); return 0;")
    abstract long sendAckEliciting();
}

@SuppressWarnings("unused")
@Struct(skip = true, typedef = false)
@Include("vpquiche.h")
@Name("quiche_h3_config")
@PointerOnly
abstract class PNIQuicheH3Config {
    @Name("vpquiche_h3_config_free")
    @Style(Styles.critical)
    abstract void free();

    @Name("vpquiche_pni_h3_config_enable_extended_connect")
    @Impl(c = "vpquiche_h3_config_enable_extended_connect(self, enabled); return 0;")
    abstract void enableExtendedConnect(boolean enabled);

    @Name("vpquiche_pni_h3_config_set_additional_settings")
    @Impl(c = "env->return_ = vpquiche_h3_config_set_additional_settings(self, (const uint64_t *) ids, (const uint64_t *) values, len); return 0;")
    abstract int setAdditionalSettings(@Raw long[] ids, @Raw long[] values, int len);

    @Name("vpquiche_pni_h3_conn_new_with_transport")
    @NoAlloc
    @Impl(c = "env->return_ = vpquiche_h3_conn_new_with_transport(quic, self); return 0;")
    abstract PNIQuicheH3Conn newWithTransport(PNIQuicheConn quic);
}

@SuppressWarnings("unused")
@Struct(skip = true, typedef = false)
@Include("vpquiche.h")
@Name("quiche_h3_event")
@PointerOnly
abstract class PNIQuicheH3Event {
    @Name("vpquiche_pni_h3_event_type")
    @Impl(c = "env->return_ = vpquiche_h3_event_type(self); return 0;")
    abstract int type();

    @Name("vpquiche_pni_h3_event_reset_error")
    @Impl(c = "env->return_ = vpquiche_h3_event_reset_error(self); return 0;")
    abstract long resetError();

    @Name("vpquiche_pni_h3_event_headers_has_more_frames")
    @Impl(c = "env->return_ = vpquiche_h3_event_headers_has_more_frames(self) == 1; return 0;")
    abstract boolean hasMoreFrames();

    @Name("vpquiche_pni_h3_event_copy_headers")
    @Impl(c = "env->return_ = vpquiche_h3_event_copy_headers(self, out, off, cap, used); return 0;")
    abstract int copyHeaders(@Raw ByteBuffer out, int off, int cap, @Raw int[] used);

    @Name("vpquiche_h3_event_free")
    @Style(Styles.critical)
    abstract void free();
}

@SuppressWarnings("unused")
@Struct(skip = true, typedef = false)
@Include("vpquiche.h")
@Name("quiche_h3_conn")
@PointerOnly
abstract class PNIQuicheH3Conn {
    @Name("vpquiche_pni_h3_conn_free")
    @Impl(c = "vpquiche_h3_conn_free(self); return 0;")
    abstract void free();

    @Name("vpquiche_pni_h3_conn_poll")
    @Impl(c = """
        quiche_h3_event *ev = NULL;
        int64_t ret = vpquiche_h3_conn_poll(self, quic, &ev);
        if (event != NULL) {
            *event = (int64_t) (uintptr_t) ev;
        }
        env->return_ = ret;
        return 0;
        """)
    abstract long poll(PNIQuicheConn quic, @Raw long[] event);

    @Name("vpquiche_pni_h3_send_request_packed")
    @Impl(c = "env->return_ = vpquiche_h3_send_request_packed(self, quic, headers, off, len, count, fin); return 0;")
    abstract long sendRequest(PNIQuicheConn quic, @Raw ByteBuffer headers, int off, int len, int count, boolean fin);

    @Name("vpquiche_pni_h3_send_response_packed")
    @Impl(c = "env->return_ = vpquiche_h3_send_response_packed(self, quic, streamId, headers, off, len, count, fin); return 0;")
    abstract int sendResponse(PNIQuicheConn quic, @Unsigned long streamId,
                              @Raw ByteBuffer headers, int off, int len, int count, boolean fin);

    @Name("vpquiche_pni_h3_send_body")
    @Impl(c = "env->return_ = vpquiche_h3_send_body(self, quic, streamId, body, off, len, fin); return 0;")
    abstract long sendBody(PNIQuicheConn quic, @Unsigned long streamId, @Raw ByteBuffer body, int off, int len, boolean fin);

    @Name("vpquiche_pni_h3_recv_body")
    @Impl(c = "env->return_ = vpquiche_h3_recv_body(self, quic, streamId, out, off, cap); return 0;")
    abstract long receiveBody(PNIQuicheConn quic, @Unsigned long streamId, @Raw ByteBuffer out, int off, int cap);

    @Name("vpquiche_pni_h3_send_goaway")
    @Impl(c = "env->return_ = vpquiche_h3_send_goaway(self, quic, id); return 0;")
    abstract int sendGoAway(PNIQuicheConn quic, @Unsigned long id);

    @Name("vpquiche_pni_h3_send_priority_update")
    @Impl(c = "env->return_ = vpquiche_h3_send_priority_update(self, quic, streamId, urgency, incremental); return 0;")
    abstract int sendPriorityUpdate(PNIQuicheConn quic, @Unsigned long streamId, @Unsigned byte urgency, boolean incremental);

    @Name("vpquiche_pni_h3_take_last_priority_update")
    @Impl(c = "env->return_ = vpquiche_h3_take_last_priority_update(self, streamId, out, off, cap, used); return 0;")
    abstract int takeLastPriorityUpdate(@Unsigned long streamId, @Raw ByteBuffer out, int off, int cap, @Raw int[] used);

    @Name("vpquiche_pni_h3_dgram_enabled_by_peer")
    @Impl(c = "env->return_ = vpquiche_h3_dgram_enabled_by_peer(self, quic) == 1; return 0;")
    abstract boolean datagramEnabledByPeer(PNIQuicheConn quic);
}
