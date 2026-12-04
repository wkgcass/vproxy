#include "io_vproxy_quiche_QuicheFunc.h"

#ifdef __cplusplus
extern "C" {
#endif

JNIEXPORT int JNICALL vpquiche_pni_connect(PNIEnv_quiche_conn * env, char * serverName, void * scid, int32_t scidLen, int32_t localFamily, void * localAddress, int32_t localAddressLen, uint32_t localPort, uint32_t localScope, int32_t peerFamily, void * peerAddress, int32_t peerAddressLen, uint32_t peerPort, uint32_t peerScope, struct quiche_config * config) {
    env->return_ = vpquiche_connect(serverName, scid, scidLen,
        localFamily, localAddress, localAddressLen, localPort, localScope,
        peerFamily, peerAddress, peerAddressLen, peerPort, peerScope, config);
    return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_accept(PNIEnv_quiche_conn * env, void * scid, int32_t scidLen, void * originalDcid, int32_t originalDcidLen, int32_t localFamily, void * localAddress, int32_t localAddressLen, uint32_t localPort, uint32_t localScope, int32_t peerFamily, void * peerAddress, int32_t peerAddressLen, uint32_t peerPort, uint32_t peerScope, struct quiche_config * config) {
    env->return_ = vpquiche_accept(scid, scidLen, originalDcid, originalDcidLen,
        localFamily, localAddress, localAddressLen, localPort, localScope,
        peerFamily, peerAddress, peerAddressLen, peerPort, peerScope, config);
    return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_header_info(PNIEnv_int * env, void * packet, int32_t off, int32_t len, int32_t localCidLen, struct vpquiche_header * header, void * token, int32_t tokenOff, int32_t tokenCap) {
    env->return_ = vpquiche_header_info(packet, off, len, localCidLen, header, token, tokenOff, tokenCap); return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_version_is_supported(PNIEnv_bool * env, uint32_t version) {
    env->return_ = vpquiche_version_is_supported(version) ? 1 : 0; return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_negotiate_version(PNIEnv_long * env, void * scid, int32_t scidOff, int32_t scidLen, void * dcid, int32_t dcidOff, int32_t dcidLen, void * out, int32_t outOff, int32_t outCap) {
    env->return_ = vpquiche_negotiate_version(scid, scidOff, scidLen, dcid, dcidOff, dcidLen, out, outOff, outCap);
    return 0;
}

JNIEXPORT int JNICALL vpquiche_pni_retry(PNIEnv_long * env, void * scid, int32_t scidOff, int32_t scidLen, void * dcid, int32_t dcidOff, int32_t dcidLen, void * newScid, int32_t newScidOff, int32_t newScidLen, void * token, int32_t tokenOff, int32_t tokenLen, uint32_t version, void * out, int32_t outOff, int32_t outCap) {
    env->return_ = vpquiche_retry(scid, scidOff, scidLen, dcid, dcidOff, dcidLen,
        newScid, newScidOff, newScidLen, token, tokenOff, tokenLen, version, out, outOff, outCap);
    return 0;
}

#ifdef __cplusplus
}
#endif
// metadata.generator-version: pni 22.0.0.17
// sha256:1b1eb8ceea31d6b6b2de77e6c697ba6ca194ec790533fe7608d11c4471fc204c
