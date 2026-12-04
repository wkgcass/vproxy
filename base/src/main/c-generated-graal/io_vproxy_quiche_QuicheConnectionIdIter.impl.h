#include "io_vproxy_quiche_QuicheConnectionIdIter.h"

#ifdef __cplusplus
extern "C" {
#endif

JNIEXPORT int JNICALL vpquiche_pni_connection_id_iter_next(PNIEnv_int * env, struct quiche_connection_id_iter * self, void * out, int32_t off, int32_t cap) {
    env->return_ = vpquiche_connection_id_iter_next(self, out, off, cap); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_connection_id_iter_free(PNIEnv_void * env, struct quiche_connection_id_iter * self) {
    vpquiche_connection_id_iter_free(self); return 0;
}

#ifdef __cplusplus
}
#endif
// metadata.generator-version: pni 22.0.0.17
// sha256:f4d61fea7ac3acd0d674e9e760e1f3a6ee83ba75b640b33e289437ca6c5d86df
