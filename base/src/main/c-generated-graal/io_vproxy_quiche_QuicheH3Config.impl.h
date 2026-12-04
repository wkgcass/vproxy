#include "io_vproxy_quiche_QuicheH3Config.h"

#ifdef __cplusplus
extern "C" {
#endif

JNIEXPORT int JNICALL vpquiche_pni_h3_config_enable_extended_connect(PNIEnv_void * env, struct quiche_h3_config * self, uint8_t enabled) {
    vpquiche_h3_config_enable_extended_connect(self, enabled); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_h3_conn_new_with_transport(PNIEnv_quiche_h3_conn * env, struct quiche_h3_config * self, struct quiche_conn * quic) {
    env->return_ = vpquiche_h3_conn_new_with_transport(quic, self); return 0;
}

#ifdef __cplusplus
}
#endif
// metadata.generator-version: pni 22.0.0.17
// sha256:a9af342ddc575657b17362a7b06c1ead4779876d7d4ea8f6e504ff7e3e009b37
