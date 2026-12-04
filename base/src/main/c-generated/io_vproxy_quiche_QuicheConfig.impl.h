#include "io_vproxy_quiche_QuicheConfig.h"

#ifdef __cplusplus
extern "C" {
#endif

JNIEXPORT int JNICALL vpquiche_pni_config_set_application_protos(PNIEnv_int * env, struct quiche_config * self, void * protocols, int32_t off, int32_t len) {
    env->return_ = vpquiche_config_set_application_protos(self, protocols, off, len); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_config_load_cert_chain_from_pem_file(PNIEnv_int * env, struct quiche_config * self, char * path) {
    env->return_ = vpquiche_config_load_cert_chain_from_pem_file(self, path); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_config_load_priv_key_from_pem_file(PNIEnv_int * env, struct quiche_config * self, char * path) {
    env->return_ = vpquiche_config_load_priv_key_from_pem_file(self, path); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_config_load_verify_locations_from_file(PNIEnv_int * env, struct quiche_config * self, char * path) {
    env->return_ = vpquiche_config_load_verify_locations_from_file(self, path); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_config_verify_peer(PNIEnv_void * env, struct quiche_config * self, uint8_t verify) {
    vpquiche_config_verify_peer(self, verify); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_config_apply_transport(PNIEnv_int * env, struct quiche_config * self, struct vpquiche_transport_config * config) {
    env->return_ = vpquiche_config_apply_transport(self, config); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_config_enable_pacing(PNIEnv_void * env, struct quiche_config * self, uint8_t enabled) {
    vpquiche_config_enable_pacing(self, enabled); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_config_enable_dgram(PNIEnv_int * env, struct quiche_config * self, uint8_t enabled, int32_t receiveQueueLength, int32_t sendQueueLength) {
    env->return_ = vpquiche_config_enable_dgram(self, enabled, receiveQueueLength, sendQueueLength); return 0;
}

#ifdef __cplusplus
}
#endif
// metadata.generator-version: pni 22.0.0.17
// sha256:6674ce968665ed63c99c7e637f53d62a2ebfb586f17c047a3d4bcae318d8b093
