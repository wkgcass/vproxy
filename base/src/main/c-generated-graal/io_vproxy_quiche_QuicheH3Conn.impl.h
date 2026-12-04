#include "io_vproxy_quiche_QuicheH3Conn.h"

#ifdef __cplusplus
extern "C" {
#endif

JNIEXPORT int JNICALL vpquiche_pni_h3_conn_free(PNIEnv_void * env, struct quiche_h3_conn * self) {
    vpquiche_h3_conn_free(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_conn_poll(PNIEnv_long * env, struct quiche_h3_conn * self, struct quiche_conn * quic, int64_t * event) {
    quiche_h3_event *ev = NULL;
    int64_t ret = vpquiche_h3_conn_poll(self, quic, &ev);
    if (event != NULL) {
        *event = (int64_t) (uintptr_t) ev;
    }
    env->return_ = ret;
    return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_send_request_packed(PNIEnv_long * env, struct quiche_h3_conn * self, struct quiche_conn * quic, void * headers, int32_t off, int32_t len, int32_t count, uint8_t fin) {
    env->return_ = vpquiche_h3_send_request_packed(self, quic, headers, off, len, count, fin); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_send_response_packed(PNIEnv_int * env, struct quiche_h3_conn * self, struct quiche_conn * quic, uint64_t streamId, void * headers, int32_t off, int32_t len, int32_t count, uint8_t fin) {
    env->return_ = vpquiche_h3_send_response_packed(self, quic, streamId, headers, off, len, count, fin); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_send_body(PNIEnv_long * env, struct quiche_h3_conn * self, struct quiche_conn * quic, uint64_t streamId, void * body, int32_t off, int32_t len, uint8_t fin) {
    env->return_ = vpquiche_h3_send_body(self, quic, streamId, body, off, len, fin); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_recv_body(PNIEnv_long * env, struct quiche_h3_conn * self, struct quiche_conn * quic, uint64_t streamId, void * out, int32_t off, int32_t cap) {
    env->return_ = vpquiche_h3_recv_body(self, quic, streamId, out, off, cap); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_send_goaway(PNIEnv_int * env, struct quiche_h3_conn * self, struct quiche_conn * quic, uint64_t id) {
    env->return_ = vpquiche_h3_send_goaway(self, quic, id); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_send_priority_update(PNIEnv_int * env, struct quiche_h3_conn * self, struct quiche_conn * quic, uint64_t streamId, uint8_t urgency, uint8_t incremental) {
    env->return_ = vpquiche_h3_send_priority_update(self, quic, streamId, urgency, incremental); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_take_last_priority_update(PNIEnv_int * env, struct quiche_h3_conn * self, uint64_t streamId, void * out, int32_t off, int32_t cap, int32_t * used) {
    env->return_ = vpquiche_h3_take_last_priority_update(self, streamId, out, off, cap, used); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_dgram_enabled_by_peer(PNIEnv_bool * env, struct quiche_h3_conn * self, struct quiche_conn * quic) {
    env->return_ = vpquiche_h3_dgram_enabled_by_peer(self, quic) == 1; return 0;
}

#ifdef __cplusplus
}
#endif
// metadata.generator-version: pni 22.0.0.17
// sha256:c0611d020c06136674d4bfdbf9e08a22e3f0bb32417c0157b646926fb57947ca
