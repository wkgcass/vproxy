#include "io_vproxy_quiche_QuicheH3Config.h"

#ifdef __cplusplus
extern "C" {
#endif

JNIEXPORT int JNICALL vpquiche_pni_h3_config_enable_extended_connect(PNIEnv_void * env, struct quiche_h3_config * self, uint8_t enabled) {
    vpquiche_h3_config_enable_extended_connect(self, enabled); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_config_set_additional_settings(PNIEnv_int * env, struct quiche_h3_config * self, int64_t * ids, int64_t * values, int32_t len) {
    env->return_ = vpquiche_h3_config_set_additional_settings(self, (const uint64_t *) ids, (const uint64_t *) values, len); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_conn_new_with_transport(PNIEnv_quiche_h3_conn * env, struct quiche_h3_config * self, struct quiche_conn * quic) {
    env->return_ = vpquiche_h3_conn_new_with_transport(quic, self); return 0;
}

#ifdef __cplusplus
}
#endif
// metadata.generator-version: pni 22.0.0.17
// sha256:d74bc9785d8ecad2b23ba51e53164cde8d852e75f437c9ed8cdbb6ff13c328a2
