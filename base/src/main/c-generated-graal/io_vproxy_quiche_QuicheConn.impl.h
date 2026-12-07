#include "io_vproxy_quiche_QuicheConn.h"

#ifdef __cplusplus
extern "C" {
#endif

JNIEXPORT int JNICALL vpquiche_pni_conn_free(PNIEnv_void * env, struct quiche_conn * self) {
    vpquiche_conn_free(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_recv(PNIEnv_long * env, struct quiche_conn * self, void * packet, int32_t off, int32_t len, int32_t fromFamily, void * fromAddress, int32_t fromAddressLen, uint32_t fromPort, uint32_t fromScope, int32_t toFamily, void * toAddress, int32_t toAddressLen, uint32_t toPort, uint32_t toScope) {
    env->return_ = vpquiche_conn_recv(self, packet, off, len,
        fromFamily, fromAddress, fromAddressLen, fromPort, fromScope,
        toFamily, toAddress, toAddressLen, toPort, toScope);
    return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_send(PNIEnv_long * env, struct quiche_conn * self, void * out, int32_t off, int32_t cap, struct vpquiche_send_info * info) {
    env->return_ = vpquiche_conn_send(self, out, off, cap, info); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_timeout_as_nanos(PNIEnv_long * env, struct quiche_conn * self) {
    env->return_ = vpquiche_conn_timeout_as_nanos(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_source_ids(PNIEnv_quiche_connection_id_iter * env, struct quiche_conn * self, uint8_t retired) {
    env->return_ = vpquiche_conn_source_ids(self, retired); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_new_scid(PNIEnv_int * env, struct quiche_conn * self, void * scid, int32_t scidLen, void * resetToken, int32_t resetTokenLen, uint8_t retireIfNeeded, int64_t * sequence) {
    env->return_ = vpquiche_conn_new_scid(self, scid, scidLen, resetToken, resetTokenLen, retireIfNeeded, (uint64_t *) sequence); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_scids_left(PNIEnv_long * env, struct quiche_conn * self) {
    env->return_ = vpquiche_conn_scids_left(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_on_timeout(PNIEnv_void * env, struct quiche_conn * self) {
    vpquiche_conn_on_timeout(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_is_established(PNIEnv_bool * env, struct quiche_conn * self) {
    env->return_ = vpquiche_conn_is_established(self) ? 1 : 0; return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_is_closed(PNIEnv_bool * env, struct quiche_conn * self) {
    env->return_ = vpquiche_conn_is_closed(self) ? 1 : 0; return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_is_draining(PNIEnv_bool * env, struct quiche_conn * self) {
    env->return_ = vpquiche_conn_is_draining(self) ? 1 : 0; return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_close(PNIEnv_int * env, struct quiche_conn * self, uint8_t application, uint64_t errorCode, void * reason, int32_t reasonOff, int32_t reasonLen) {
    env->return_ = vpquiche_conn_close(self, application, errorCode, reason, reasonOff, reasonLen); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_stream_send(PNIEnv_long * env, struct quiche_conn * self, uint64_t streamId, void * data, int32_t off, int32_t len, uint8_t fin, int64_t * errorCode) {
    env->return_ = vpquiche_conn_stream_send(self, streamId, data, off, len, fin, (uint64_t *) errorCode); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_stream_recv(PNIEnv_long * env, struct quiche_conn * self, uint64_t streamId, void * out, int32_t off, int32_t cap, int32_t * fin, int64_t * errorCode) {
    env->return_ = vpquiche_conn_stream_recv(self, streamId, out, off, cap, fin, (uint64_t *) errorCode); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_stream_readable(PNIEnv_bool * env, struct quiche_conn * self, uint64_t streamId) {
    env->return_ = vpquiche_conn_stream_readable(self, streamId) ? 1 : 0; return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_stream_readable_next(PNIEnv_long * env, struct quiche_conn * self) {
    env->return_ = vpquiche_conn_stream_readable_next(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_stream_writable_next(PNIEnv_long * env, struct quiche_conn * self) {
    env->return_ = vpquiche_conn_stream_writable_next(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_stream_capacity(PNIEnv_long * env, struct quiche_conn * self, uint64_t streamId) {
    env->return_ = vpquiche_conn_stream_capacity(self, streamId); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_stream_shutdown(PNIEnv_int * env, struct quiche_conn * self, uint64_t streamId, int32_t direction, uint64_t errorCode) {
    env->return_ = vpquiche_conn_stream_shutdown(self, streamId, direction, errorCode); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_stream_priority(PNIEnv_int * env, struct quiche_conn * self, uint64_t streamId, uint8_t urgency, uint8_t incremental) {
    env->return_ = vpquiche_conn_stream_priority(self, streamId, urgency, incremental); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_peer_streams_left_bidi(PNIEnv_long * env, struct quiche_conn * self) {
    env->return_ = vpquiche_conn_peer_streams_left_bidi(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_dgram_max_writable_len(PNIEnv_long * env, struct quiche_conn * self) {
    env->return_ = vpquiche_conn_dgram_max_writable_len(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_dgram_recv_front_len(PNIEnv_long * env, struct quiche_conn * self) {
    env->return_ = vpquiche_conn_dgram_recv_front_len(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_dgram_recv(PNIEnv_long * env, struct quiche_conn * self, void * out, int32_t off, int32_t cap) {
    env->return_ = vpquiche_conn_dgram_recv(self, out, off, cap); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_dgram_send(PNIEnv_long * env, struct quiche_conn * self, void * data, int32_t off, int32_t len) {
    env->return_ = vpquiche_conn_dgram_send(self, data, off, len); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_application_proto_copy(PNIEnv_long * env, struct quiche_conn * self, void * out, int32_t off, int32_t cap) {
    env->return_ = vpquiche_conn_application_proto_copy(self, out, off, cap); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_peer_cert_len(PNIEnv_long * env, struct quiche_conn * self) {
    env->return_ = vpquiche_conn_peer_cert_len(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_peer_cert_copy(PNIEnv_long * env, struct quiche_conn * self, void * out, int32_t off, int32_t cap) {
    env->return_ = vpquiche_conn_peer_cert_copy(self, out, off, cap); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_conn_send_ack_eliciting(PNIEnv_long * env, struct quiche_conn * self) {
    env->return_ = vpquiche_conn_send_ack_eliciting(self); return 0;
}

#ifdef __cplusplus
}
#endif
// metadata.generator-version: pni 22.0.0.17
// sha256:d9ee95df710493b330e8909a6b41b7773cd621eb7639f11f47554edf0d7d7dab
