#include "io_vproxy_quiche_QuicheH3Event.h"

#ifdef __cplusplus
extern "C" {
#endif

JNIEXPORT int JNICALL vpquiche_pni_h3_event_type(PNIEnv_int * env, struct quiche_h3_event * self) {
    env->return_ = vpquiche_h3_event_type(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_event_reset_error(PNIEnv_long * env, struct quiche_h3_event * self) {
    env->return_ = vpquiche_h3_event_reset_error(self); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_event_headers_has_more_frames(PNIEnv_bool * env, struct quiche_h3_event * self) {
    env->return_ = vpquiche_h3_event_headers_has_more_frames(self) == 1; return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_event_copy_headers(PNIEnv_int * env, struct quiche_h3_event * self, void * out, int32_t off, int32_t cap, int32_t * used) {
    env->return_ = vpquiche_h3_event_copy_headers(self, out, off, cap, used); return 0;
}

#ifdef __cplusplus
}
#endif
// metadata.generator-version: pni 22.0.0.17
// sha256:3162bad9a147decabea9c2d5a09bb078c0c29678a488dd9f15859f65effbcecc
