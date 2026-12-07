#include "vpquiche.h"

#include <limits.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <winsock2.h>
#include <ws2tcpip.h>
#else
#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <time.h>
#endif

#define VPQUICHE_ABI_VERSION 1

static int vpquiche_buffer(const void *buffer, int off, int len) {
    if (off < 0 || len < 0 || INT_MAX - off < len) {
        return 0;
    }
    return buffer != NULL || (off == 0 && len == 0);
}

static const uint8_t *vpquiche_input(const uint8_t *buffer, int off, int len) {
    static const uint8_t empty[1] = {0};
    if (!vpquiche_buffer(buffer, off, len)) {
        return NULL;
    }
    if (len == 0) {
        return empty;
    }
    return buffer + off;
}

static uint8_t *vpquiche_output(uint8_t *buffer, int off, int cap, uint8_t *fallback) {
    if (!vpquiche_buffer(buffer, off, cap)) {
        return NULL;
    }
    if (cap == 0) {
        return fallback;
    }
    return buffer + off;
}

static int vpquiche_make_address(int family, const uint8_t *address, int address_len,
                                 uint16_t port, uint32_t scope,
                                 struct sockaddr_storage *storage, socklen_t *storage_len) {
    if (address == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    memset(storage, 0, sizeof(*storage));
    if (family == VPQUICHE_AF_INET && address_len == 4) {
        struct sockaddr_in *addr = (struct sockaddr_in *) storage;
        addr->sin_family = AF_INET;
        addr->sin_port = htons(port);
        memcpy(&addr->sin_addr, address, 4);
        *storage_len = sizeof(*addr);
        return 0;
    }
    if (family == VPQUICHE_AF_INET6 && address_len == 16) {
        struct sockaddr_in6 *addr = (struct sockaddr_in6 *) storage;
        addr->sin6_family = AF_INET6;
        addr->sin6_port = htons(port);
        addr->sin6_scope_id = scope;
        memcpy(&addr->sin6_addr, address, 16);
        *storage_len = sizeof(*addr);
        return 0;
    }
    return VPQUICHE_ERR_INVALID_ARGUMENT;
}

static int vpquiche_read_address(const struct sockaddr_storage *storage, socklen_t storage_len,
                                 uint8_t *family, uint8_t *address, uint16_t *port, uint32_t *scope) {
    if (storage->ss_family == AF_INET && storage_len >= (socklen_t) sizeof(struct sockaddr_in)) {
        const struct sockaddr_in *addr = (const struct sockaddr_in *) storage;
        *family = VPQUICHE_AF_INET;
        memcpy(address, &addr->sin_addr, 4);
        memset(address + 4, 0, VPQUICHE_MAX_ADDRESS_LEN - 4);
        *port = ntohs(addr->sin_port);
        *scope = 0;
        return 0;
    }
    if (storage->ss_family == AF_INET6 && storage_len >= (socklen_t) sizeof(struct sockaddr_in6)) {
        const struct sockaddr_in6 *addr = (const struct sockaddr_in6 *) storage;
        *family = VPQUICHE_AF_INET6;
        memcpy(address, &addr->sin6_addr, 16);
        *port = ntohs(addr->sin6_port);
        *scope = addr->sin6_scope_id;
        return 0;
    }
    return VPQUICHE_ERR_INVALID_ARGUMENT;
}

static uint64_t vpquiche_pacing_delay(const struct timespec *at) {
#ifdef __linux__
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) {
        return 0;
    }
    if (at->tv_sec < now.tv_sec ||
        (at->tv_sec == now.tv_sec && at->tv_nsec <= now.tv_nsec)) {
        return 0;
    }
    uint64_t sec = (uint64_t) (at->tv_sec - now.tv_sec);
    int64_t nanos = at->tv_nsec - now.tv_nsec;
    if (nanos < 0) {
        sec--;
        nanos += 1000000000;
    }
    if (sec > UINT64_MAX / 1000000000ULL) {
        return UINT64_MAX;
    }
    uint64_t delay = sec * 1000000000ULL + (uint64_t) nanos;
    if (delay < (uint64_t) nanos) {
        return UINT64_MAX;
    }
    return delay;
#else
    (void) at;
    return 0;
#endif
}

int vpquiche_abi_version(void) {
    return VPQUICHE_ABI_VERSION;
}

char *vpquiche_version(void) {
    return (char *) quiche_version();
}

quiche_config *vpquiche_config_new(uint32_t version) {
    return quiche_config_new(version);
}

void vpquiche_config_free(quiche_config *config) {
    if (config != NULL) {
        quiche_config_free(config);
    }
}

int vpquiche_config_set_application_protos(quiche_config *config, const uint8_t *protocols, int off, int len) {
    const uint8_t *p = vpquiche_input(protocols, off, len);
    if (config == NULL || p == NULL || len == 0) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_config_set_application_protos(config, p, (size_t) len);
}

int vpquiche_config_load_cert_chain_from_pem_file(quiche_config *config, const char *path) {
    if (config == NULL || path == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_config_load_cert_chain_from_pem_file(config, path);
}

int vpquiche_config_load_priv_key_from_pem_file(quiche_config *config, const char *path) {
    if (config == NULL || path == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_config_load_priv_key_from_pem_file(config, path);
}

int vpquiche_config_load_verify_locations_from_file(quiche_config *config, const char *path) {
    if (config == NULL || path == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_config_load_verify_locations_from_file(config, path);
}

void vpquiche_config_verify_peer(quiche_config *config, bool verify) {
    if (config == NULL) {
        return;
    }
    quiche_config_verify_peer(config, verify);
}

int vpquiche_config_apply_transport(quiche_config *config, const vpquiche_transport_config *transport) {
    if (config == NULL || transport == NULL ||
        transport->max_recv_udp_payload_size > SIZE_MAX ||
        transport->max_send_udp_payload_size > SIZE_MAX) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    quiche_config_set_max_idle_timeout(config, transport->idle_timeout_ms);
    quiche_config_set_initial_max_data(config, transport->max_data);
    quiche_config_set_initial_max_stream_data_bidi_local(config, transport->max_stream_data_bidi_local);
    quiche_config_set_initial_max_stream_data_bidi_remote(config, transport->max_stream_data_bidi_remote);
    quiche_config_set_initial_max_stream_data_uni(config, transport->max_stream_data_uni);
    quiche_config_set_initial_max_streams_bidi(config, transport->max_streams_bidi);
    quiche_config_set_initial_max_streams_uni(config, transport->max_streams_uni);
    quiche_config_set_max_recv_udp_payload_size(config, (size_t) transport->max_recv_udp_payload_size);
    quiche_config_set_max_send_udp_payload_size(config, (size_t) transport->max_send_udp_payload_size);
    quiche_config_set_max_connection_window(config, transport->max_connection_window);
    quiche_config_set_max_stream_window(config, transport->max_stream_window);
    quiche_config_set_active_connection_id_limit(config, transport->active_connection_id_limit);
    return 0;
}

void vpquiche_config_enable_pacing(quiche_config *config, bool enabled) {
    if (config == NULL) {
        return;
    }
    quiche_config_enable_pacing(config, enabled);
}

int vpquiche_config_enable_dgram(quiche_config *config, bool enabled, int recv_queue_len, int send_queue_len) {
    if (config == NULL || recv_queue_len < 0 || send_queue_len < 0) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    quiche_config_enable_dgram(config, enabled, (size_t) recv_queue_len, (size_t) send_queue_len);
    return 0;
}

int vpquiche_version_is_supported(uint32_t version) {
    return quiche_version_is_supported(version) ? 1 : 0;
}

int vpquiche_header_info(const uint8_t *packet, int off, int len, int local_cid_len,
                         vpquiche_header *header, uint8_t *token, int token_off, int token_cap) {
    const uint8_t *p = vpquiche_input(packet, off, len);
    if (p == NULL || header == NULL || local_cid_len < 0 ||
        local_cid_len > QUICHE_MAX_CONN_ID_LEN ||
        !vpquiche_buffer(token, token_off, token_cap)) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    memset(header, 0, sizeof(*header));
    uint8_t scid[QUICHE_MAX_CONN_ID_LEN] = {0};
    uint8_t dcid[QUICHE_MAX_CONN_ID_LEN] = {0};
    size_t scid_len = sizeof(scid);
    size_t dcid_len = sizeof(dcid);
    size_t token_len = (size_t) token_cap;
    uint8_t empty_token[1] = {0};
    uint8_t *token_out = token_cap == 0 ? empty_token : token + token_off;
    int ret = quiche_header_info(p, (size_t) len, (size_t) local_cid_len,
                                 &header->version, &header->type,
                                 scid, &scid_len, dcid, &dcid_len,
                                 token_out, &token_len);
    if (ret < 0) {
        return ret;
    }
    if (scid_len > sizeof(scid) || dcid_len > sizeof(dcid) ||
        token_len > (size_t) token_cap || token_len > UINT32_MAX) {
        return QUICHE_ERR_BUFFER_TOO_SHORT;
    }
    header->scid_len = (uint8_t) scid_len;
    header->dcid_len = (uint8_t) dcid_len;
    header->token_len = (uint32_t) token_len;
    memcpy(header->scid, scid, scid_len);
    memcpy(header->dcid, dcid, dcid_len);
    return 0;
}

quiche_conn *vpquiche_connect(const char *server_name,
                              const uint8_t *scid, int scid_len,
                              int local_family, const uint8_t *local_address, int local_address_len, uint32_t local_port, uint32_t local_scope,
                              int peer_family, const uint8_t *peer_address, int peer_address_len, uint32_t peer_port, uint32_t peer_scope,
                              quiche_config *config) {
    struct sockaddr_storage local;
    struct sockaddr_storage peer;
    socklen_t local_len;
    socklen_t peer_len;
    if (scid == NULL || scid_len <= 0 || scid_len > QUICHE_MAX_CONN_ID_LEN || config == NULL ||
        local_port > UINT16_MAX || peer_port > UINT16_MAX ||
        vpquiche_make_address(local_family, local_address, local_address_len, (uint16_t) local_port, local_scope, &local, &local_len) < 0 ||
        vpquiche_make_address(peer_family, peer_address, peer_address_len, (uint16_t) peer_port, peer_scope, &peer, &peer_len) < 0) {
        return NULL;
    }
    return quiche_connect(server_name, scid, (size_t) scid_len,
                          (struct sockaddr *) &local, local_len,
                          (struct sockaddr *) &peer, peer_len, config);
}

quiche_conn *vpquiche_accept(const uint8_t *scid, int scid_len,
                             const uint8_t *odcid, int odcid_len,
                             int local_family, const uint8_t *local_address, int local_address_len, uint32_t local_port, uint32_t local_scope,
                             int peer_family, const uint8_t *peer_address, int peer_address_len, uint32_t peer_port, uint32_t peer_scope,
                             quiche_config *config) {
    struct sockaddr_storage local;
    struct sockaddr_storage peer;
    socklen_t local_len;
    socklen_t peer_len;
    if (scid == NULL || scid_len <= 0 || scid_len > QUICHE_MAX_CONN_ID_LEN || config == NULL ||
        local_port > UINT16_MAX || peer_port > UINT16_MAX ||
        odcid_len < 0 || odcid_len > QUICHE_MAX_CONN_ID_LEN ||
        (odcid_len > 0 && odcid == NULL) ||
        vpquiche_make_address(local_family, local_address, local_address_len, (uint16_t) local_port, local_scope, &local, &local_len) < 0 ||
        vpquiche_make_address(peer_family, peer_address, peer_address_len, (uint16_t) peer_port, peer_scope, &peer, &peer_len) < 0) {
        return NULL;
    }
    return quiche_accept(scid, (size_t) scid_len, odcid_len == 0 ? NULL : odcid, (size_t) odcid_len,
                         (struct sockaddr *) &local, local_len,
                         (struct sockaddr *) &peer, peer_len, config);
}

int64_t vpquiche_negotiate_version(const uint8_t *scid, int scid_off, int scid_len,
                                   const uint8_t *dcid, int dcid_off, int dcid_len,
                                   uint8_t *out, int out_off, int out_cap) {
    uint8_t empty[1] = {0};
    const uint8_t *s = vpquiche_input(scid, scid_off, scid_len);
    const uint8_t *d = vpquiche_input(dcid, dcid_off, dcid_len);
    uint8_t *o = vpquiche_output(out, out_off, out_cap, empty);
    if (s == NULL || d == NULL || o == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_negotiate_version(s, (size_t) scid_len, d, (size_t) dcid_len,
                                    o, (size_t) out_cap);
}

int64_t vpquiche_retry(const uint8_t *scid, int scid_off, int scid_len,
                       const uint8_t *dcid, int dcid_off, int dcid_len,
                       const uint8_t *new_scid, int new_scid_off, int new_scid_len,
                       const uint8_t *token, int token_off, int token_len,
                       uint32_t version, uint8_t *out, int out_off, int out_cap) {
    uint8_t empty[1] = {0};
    const uint8_t *s = vpquiche_input(scid, scid_off, scid_len);
    const uint8_t *d = vpquiche_input(dcid, dcid_off, dcid_len);
    const uint8_t *n = vpquiche_input(new_scid, new_scid_off, new_scid_len);
    const uint8_t *t = vpquiche_input(token, token_off, token_len);
    uint8_t *o = vpquiche_output(out, out_off, out_cap, empty);
    if (s == NULL || d == NULL || n == NULL || t == NULL || o == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_retry(s, (size_t) scid_len, d, (size_t) dcid_len,
                        n, (size_t) new_scid_len, t, (size_t) token_len,
                        version, o, (size_t) out_cap);
}

void vpquiche_conn_free(quiche_conn *conn) {
    if (conn != NULL) {
        quiche_conn_free(conn);
    }
}

int64_t vpquiche_conn_recv(quiche_conn *conn, uint8_t *packet, int off, int len,
                           int from_family, const uint8_t *from_address, int from_address_len, uint32_t from_port, uint32_t from_scope,
                           int to_family, const uint8_t *to_address, int to_address_len, uint32_t to_port, uint32_t to_scope) {
    uint8_t empty[1] = {0};
    uint8_t *p = vpquiche_output(packet, off, len, empty);
    struct sockaddr_storage from;
    struct sockaddr_storage to;
    quiche_recv_info info;
    if (conn == NULL || p == NULL ||
        from_port > UINT16_MAX || to_port > UINT16_MAX ||
        vpquiche_make_address(from_family, from_address, from_address_len, (uint16_t) from_port, from_scope, &from, &info.from_len) < 0 ||
        vpquiche_make_address(to_family, to_address, to_address_len, (uint16_t) to_port, to_scope, &to, &info.to_len) < 0) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    info.from = (struct sockaddr *) &from;
    info.to = (struct sockaddr *) &to;
    return quiche_conn_recv(conn, p, (size_t) len, &info);
}

int64_t vpquiche_conn_send(quiche_conn *conn, uint8_t *out, int off, int cap, vpquiche_send_info *info) {
    uint8_t empty[1] = {0};
    uint8_t *o = vpquiche_output(out, off, cap, empty);
    if (conn == NULL || info == NULL || o == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    memset(info, 0, sizeof(*info));
    quiche_send_info raw;
    memset(&raw, 0, sizeof(raw));
    ssize_t sent = quiche_conn_send(conn, o, (size_t) cap, &raw);
    if (sent < 0) {
        return sent;
    }
    int ret = vpquiche_read_address(&raw.from, raw.from_len,
                                    &info->from_family, info->from_address, &info->from_port, &info->from_scope);
    if (ret < 0) {
        return ret;
    }
    ret = vpquiche_read_address(&raw.to, raw.to_len,
                                &info->to_family, info->to_address, &info->to_port, &info->to_scope);
    if (ret < 0) {
        return ret;
    }
    info->pacing_delay_ns = vpquiche_pacing_delay(&raw.at);
    return sent;
}

uint64_t vpquiche_conn_timeout_as_nanos(const quiche_conn *conn) {
    if (conn == NULL) {
        return UINT64_MAX;
    }
    return quiche_conn_timeout_as_nanos(conn);
}

quiche_connection_id_iter *vpquiche_conn_source_ids(quiche_conn *conn, bool retired) {
    if (conn == NULL) {
        return NULL;
    }
    return retired ? quiche_conn_retired_scid_iter(conn) : quiche_conn_source_ids(conn);
}

int vpquiche_connection_id_iter_next(quiche_connection_id_iter *iter, uint8_t *out, int off, int cap) {
    const uint8_t *id = NULL;
    size_t len = 0;
    if (iter == NULL || !vpquiche_buffer(out, off, cap)) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    if (!quiche_connection_id_iter_next(iter, &id, &len)) {
        return QUICHE_ERR_DONE;
    }
    if (len > (size_t) cap) {
        return QUICHE_ERR_BUFFER_TOO_SHORT;
    }
    if (len > 0) {
        memcpy(out + off, id, len);
    }
    return (int) len;
}

void vpquiche_connection_id_iter_free(quiche_connection_id_iter *iter) {
    if (iter != NULL) {
        quiche_connection_id_iter_free(iter);
    }
}

int vpquiche_conn_new_scid(quiche_conn *conn, const uint8_t *scid, int scid_len,
                           const uint8_t *reset_token, int reset_token_len,
                           bool retire_if_needed, uint64_t *sequence) {
    if (conn == NULL || scid_len <= 0 || scid_len > QUICHE_MAX_CONN_ID_LEN ||
        reset_token_len != 16 || !vpquiche_buffer(scid, 0, scid_len) ||
        !vpquiche_buffer(reset_token, 0, reset_token_len) || sequence == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_conn_new_scid(conn, scid, (size_t) scid_len,
                                reset_token, retire_if_needed, sequence);
}

uint64_t vpquiche_conn_scids_left(quiche_conn *conn) {
    if (conn == NULL) {
        return 0;
    }
    return quiche_conn_scids_left(conn);
}

void vpquiche_conn_on_timeout(quiche_conn *conn) {
    if (conn == NULL) {
        return;
    }
    quiche_conn_on_timeout(conn);
}

bool vpquiche_conn_is_established(const quiche_conn *conn) {
    if (conn == NULL) {
        return false;
    }
    return quiche_conn_is_established(conn);
}

bool vpquiche_conn_is_closed(const quiche_conn *conn) {
    if (conn == NULL) {
        return true;
    }
    return quiche_conn_is_closed(conn);
}

bool vpquiche_conn_is_draining(const quiche_conn *conn) {
    if (conn == NULL) {
        return false;
    }
    return quiche_conn_is_draining(conn);
}

int vpquiche_conn_close(quiche_conn *conn, bool app, uint64_t error_code,
                        const uint8_t *reason, int reason_off, int reason_len) {
    const uint8_t *r = vpquiche_input(reason, reason_off, reason_len);
    if (conn == NULL || r == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_conn_close(conn, app, error_code, r, (size_t) reason_len);
}

int64_t vpquiche_conn_stream_send(quiche_conn *conn, uint64_t stream_id,
                                  const uint8_t *data, int off, int len, bool fin, uint64_t *error_code) {
    const uint8_t *p = vpquiche_input(data, off, len);
    if (conn == NULL || p == NULL || error_code == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_conn_stream_send(conn, stream_id, p, (size_t) len, fin, error_code);
}

int64_t vpquiche_conn_stream_recv(quiche_conn *conn, uint64_t stream_id,
                                  uint8_t *out, int off, int cap, int *fin, uint64_t *error_code) {
    uint8_t empty[1] = {0};
    uint8_t *o = vpquiche_output(out, off, cap, empty);
    if (conn == NULL || fin == NULL || error_code == NULL || o == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    bool stream_fin = false;
    ssize_t received = quiche_conn_stream_recv(conn, stream_id, o, (size_t) cap, &stream_fin, error_code);
    *fin = stream_fin ? 1 : 0;
    return received;
}

bool vpquiche_conn_stream_readable(const quiche_conn *conn, uint64_t stream_id) {
    if (conn == NULL) {
        return false;
    }
    return quiche_conn_stream_readable(conn, stream_id);
}

int64_t vpquiche_conn_stream_readable_next(quiche_conn *conn) {
    if (conn == NULL) {
        return QUICHE_ERR_DONE;
    }
    return quiche_conn_stream_readable_next(conn);
}

int64_t vpquiche_conn_stream_writable_next(quiche_conn *conn) {
    if (conn == NULL) {
        return QUICHE_ERR_DONE;
    }
    return quiche_conn_stream_writable_next(conn);
}

int64_t vpquiche_conn_stream_capacity(quiche_conn *conn, uint64_t stream_id) {
    if (conn == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_conn_stream_capacity(conn, stream_id);
}

int vpquiche_conn_stream_shutdown(quiche_conn *conn, uint64_t stream_id, int direction, uint64_t error_code) {
    if (conn == NULL || (direction != QUICHE_SHUTDOWN_READ && direction != QUICHE_SHUTDOWN_WRITE)) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_conn_stream_shutdown(conn, stream_id, (enum quiche_shutdown) direction, error_code);
}

int vpquiche_conn_stream_priority(quiche_conn *conn, uint64_t stream_id, uint8_t urgency, bool incremental) {
    if (conn == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_conn_stream_priority(conn, stream_id, urgency, incremental);
}

uint64_t vpquiche_conn_peer_streams_left_bidi(const quiche_conn *conn) {
    if (conn == NULL) {
        return 0;
    }
    return quiche_conn_peer_streams_left_bidi(conn);
}

int64_t vpquiche_conn_dgram_max_writable_len(const quiche_conn *conn) {
    if (conn == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_conn_dgram_max_writable_len(conn);
}

int64_t vpquiche_conn_dgram_recv_front_len(const quiche_conn *conn) {
    if (conn == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_conn_dgram_recv_front_len(conn);
}

int64_t vpquiche_conn_dgram_recv(quiche_conn *conn, uint8_t *out, int off, int cap) {
    uint8_t empty[1] = {0};
    uint8_t *o = vpquiche_output(out, off, cap, empty);
    if (conn == NULL || o == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_conn_dgram_recv(conn, o, (size_t) cap);
}

int64_t vpquiche_conn_dgram_send(quiche_conn *conn, const uint8_t *data, int off, int len) {
    const uint8_t *p = vpquiche_input(data, off, len);
    if (conn == NULL || p == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_conn_dgram_send(conn, p, (size_t) len);
}

static int64_t vpquiche_copy_borrowed(const uint8_t *data, size_t len, uint8_t *out, int off, int cap) {
    if (!vpquiche_buffer(out, off, cap) || len > INT64_MAX) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    if (len > (size_t) cap) {
        return QUICHE_ERR_BUFFER_TOO_SHORT;
    }
    if (len > 0) {
        memcpy(out + off, data, len);
    }
    return (int64_t) len;
}

int64_t vpquiche_conn_application_proto_copy(const quiche_conn *conn, uint8_t *out, int off, int cap) {
    if (conn == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    const uint8_t *protocol = NULL;
    size_t len = 0;
    quiche_conn_application_proto(conn, &protocol, &len);
    return vpquiche_copy_borrowed(protocol, len, out, off, cap);
}

int64_t vpquiche_conn_peer_cert_len(const quiche_conn *conn) {
    if (conn == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    const uint8_t *cert = NULL;
    size_t len = 0;
    quiche_conn_peer_cert(conn, &cert, &len);
    if (len > INT64_MAX) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return (int64_t) len;
}

int64_t vpquiche_conn_peer_cert_copy(const quiche_conn *conn, uint8_t *out, int off, int cap) {
    if (conn == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    const uint8_t *cert = NULL;
    size_t len = 0;
    quiche_conn_peer_cert(conn, &cert, &len);
    return vpquiche_copy_borrowed(cert, len, out, off, cap);
}

int64_t vpquiche_conn_send_ack_eliciting(quiche_conn *conn) {
    if (conn == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_conn_send_ack_eliciting(conn);
}

quiche_h3_config *vpquiche_h3_config_new(void) {
    return quiche_h3_config_new();
}

void vpquiche_h3_config_free(quiche_h3_config *config) {
    if (config != NULL) {
        quiche_h3_config_free(config);
    }
}

void vpquiche_h3_config_enable_extended_connect(quiche_h3_config *config, bool enabled) {
    if (config == NULL) {
        return;
    }
    quiche_h3_config_enable_extended_connect(config, enabled);
}

int vpquiche_h3_config_set_additional_settings(quiche_h3_config *config,
                                               const uint64_t *ids, const uint64_t *values, int len) {
    if (config == NULL || len < 0 || (len > 0 && (ids == NULL || values == NULL))) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_h3_config_set_additional_settings(config, ids, values, (size_t) len);
}

quiche_h3_conn *vpquiche_h3_conn_new_with_transport(quiche_conn *conn, quiche_h3_config *config) {
    if (conn == NULL || config == NULL) {
        return NULL;
    }
    return quiche_h3_conn_new_with_transport(conn, config);
}

void vpquiche_h3_conn_free(quiche_h3_conn *conn) {
    if (conn != NULL) {
        quiche_h3_conn_free(conn);
    }
}

int64_t vpquiche_h3_conn_poll(quiche_h3_conn *conn, quiche_conn *quic, quiche_h3_event **event) {
    if (conn == NULL || quic == NULL || event == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    *event = NULL;
    return quiche_h3_conn_poll(conn, quic, event);
}

int vpquiche_h3_event_type(const quiche_h3_event *event) {
    if (event == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_h3_event_type((quiche_h3_event *) event);
}

uint64_t vpquiche_h3_event_reset_error(const quiche_h3_event *event) {
    if (event == NULL) {
        return 0;
    }
    return quiche_h3_event_reset_error(event);
}

int vpquiche_h3_event_headers_has_more_frames(const quiche_h3_event *event) {
    if (event == NULL || quiche_h3_event_type((quiche_h3_event *) event) != QUICHE_H3_EVENT_HEADERS) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_h3_event_headers_has_more_frames((quiche_h3_event *) event) ? 1 : 0;
}

typedef struct vpquiche_h3_header_copy {
    uint8_t *out;
    int off;
    int cap;
    int used;
    int count;
} vpquiche_h3_header_copy;

static int vpquiche_h3_copy_header(uint8_t *name, size_t name_len,
                                   uint8_t *value, size_t value_len, void *argp) {
    vpquiche_h3_header_copy *copy = argp;
    if (name_len > UINT32_MAX || value_len > UINT32_MAX || copy->count == INT_MAX) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    if (name_len > SIZE_MAX - value_len || name_len + value_len > SIZE_MAX - 8) {
        return QUICHE_ERR_BUFFER_TOO_SHORT;
    }
    size_t required = 8 + name_len + value_len;
    if (required > (size_t) (copy->cap - copy->used)) {
        return QUICHE_ERR_BUFFER_TOO_SHORT;
    }
    uint8_t *out = copy->out + copy->off + copy->used;
    uint32_t n = (uint32_t) name_len;
    uint32_t v = (uint32_t) value_len;
    out[0] = (uint8_t) (n >> 24);
    out[1] = (uint8_t) (n >> 16);
    out[2] = (uint8_t) (n >> 8);
    out[3] = (uint8_t) n;
    out[4] = (uint8_t) (v >> 24);
    out[5] = (uint8_t) (v >> 16);
    out[6] = (uint8_t) (v >> 8);
    out[7] = (uint8_t) v;
    memcpy(out + 8, name, name_len);
    memcpy(out + 8 + name_len, value, value_len);
    copy->used += (int) required;
    copy->count++;
    return 0;
}

int vpquiche_h3_event_copy_headers(quiche_h3_event *event, uint8_t *out, int off, int cap, int *used) {
    if (event == NULL || used == NULL || !vpquiche_buffer(out, off, cap) ||
        quiche_h3_event_type(event) != QUICHE_H3_EVENT_HEADERS) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    vpquiche_h3_header_copy copy = {out, off, cap, 0, 0};
    int ret = quiche_h3_event_for_each_header(event, vpquiche_h3_copy_header, &copy);
    if (ret != 0) {
        return ret;
    }
    *used = copy.used;
    return copy.count;
}

void vpquiche_h3_event_free(quiche_h3_event *event) {
    if (event != NULL) {
        quiche_h3_event_free(event);
    }
}

static int vpquiche_h3_unpack_headers(const uint8_t *packed, int off, int len, int count,
                                      quiche_h3_header **headers_out) {
    if (headers_out == NULL || !vpquiche_buffer(packed, off, len) || count < 0) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    *headers_out = NULL;
    if (count == 0) {
        return len == 0 ? 0 : VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    quiche_h3_header *headers = calloc((size_t) count, sizeof(*headers));
    if (headers == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    int pos = 0;
    for (int i = 0; i < count; ++i) {
        if (pos > len || len - pos < 8) {
            free(headers);
            return VPQUICHE_ERR_INVALID_ARGUMENT;
        }
        const uint8_t *input = packed + off + pos;
        uint32_t name_len = ((uint32_t) input[0] << 24) | ((uint32_t) input[1] << 16) |
                            ((uint32_t) input[2] << 8) | input[3];
        uint32_t value_len = ((uint32_t) input[4] << 24) | ((uint32_t) input[5] << 16) |
                             ((uint32_t) input[6] << 8) | input[7];
        pos += 8;
        if (name_len > (uint32_t) (len - pos)) {
            free(headers);
            return VPQUICHE_ERR_INVALID_ARGUMENT;
        }
        headers[i].name = packed + off + pos;
        headers[i].name_len = name_len;
        pos += (int) name_len;
        if (value_len > (uint32_t) (len - pos)) {
            free(headers);
            return VPQUICHE_ERR_INVALID_ARGUMENT;
        }
        headers[i].value = packed + off + pos;
        headers[i].value_len = value_len;
        pos += (int) value_len;
    }
    if (pos != len) {
        free(headers);
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    *headers_out = headers;
    return 0;
}

int64_t vpquiche_h3_send_request_packed(quiche_h3_conn *conn, quiche_conn *quic,
                                        const uint8_t *packed, int off, int len, int count, bool fin) {
    if (conn == NULL || quic == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    quiche_h3_header empty_header = {0};
    quiche_h3_header *headers = NULL;
    int ret = vpquiche_h3_unpack_headers(packed, off, len, count, &headers);
    if (ret != 0) {
        return ret;
    }
    int64_t result = quiche_h3_send_request(conn, quic, count == 0 ? &empty_header : headers, (size_t) count, fin);
    free(headers);
    return result;
}

int vpquiche_h3_send_response_packed(quiche_h3_conn *conn, quiche_conn *quic, uint64_t stream_id,
                                     const uint8_t *packed, int off, int len, int count, bool fin) {
    if (conn == NULL || quic == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    quiche_h3_header empty_header = {0};
    quiche_h3_header *headers = NULL;
    int ret = vpquiche_h3_unpack_headers(packed, off, len, count, &headers);
    if (ret != 0) {
        return ret;
    }
    int result = quiche_h3_send_response(conn, quic, stream_id, count == 0 ? &empty_header : headers, (size_t) count, fin);
    free(headers);
    return result;
}

int64_t vpquiche_h3_send_body(quiche_h3_conn *conn, quiche_conn *quic, uint64_t stream_id,
                              const uint8_t *body, int off, int len, bool fin) {
    const uint8_t *p = vpquiche_input(body, off, len);
    if (conn == NULL || quic == NULL || p == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_h3_send_body(conn, quic, stream_id, p, (size_t) len, fin);
}

int64_t vpquiche_h3_recv_body(quiche_h3_conn *conn, quiche_conn *quic, uint64_t stream_id,
                              uint8_t *out, int off, int cap) {
    uint8_t empty[1] = {0};
    uint8_t *o = vpquiche_output(out, off, cap, empty);
    if (conn == NULL || quic == NULL || o == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_h3_recv_body(conn, quic, stream_id, o, (size_t) cap);
}

int vpquiche_h3_send_goaway(quiche_h3_conn *conn, quiche_conn *quic, uint64_t id) {
    if (conn == NULL || quic == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_h3_send_goaway(conn, quic, id);
}

int vpquiche_h3_send_priority_update(quiche_h3_conn *conn, quiche_conn *quic, uint64_t stream_id,
                                     uint8_t urgency, bool incremental) {
    if (conn == NULL || quic == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    quiche_h3_priority priority = {urgency, incremental};
    return quiche_h3_send_priority_update_for_request(conn, quic, stream_id, &priority);
}

typedef struct vpquiche_h3_priority_copy {
    uint8_t *out;
    int off;
    int cap;
    int used;
} vpquiche_h3_priority_copy;

static int vpquiche_h3_copy_priority(uint8_t *priority, uint64_t len, void *argp) {
    vpquiche_h3_priority_copy *copy = argp;
    if (len > INT_MAX || len > (uint64_t) copy->cap) {
        return QUICHE_ERR_BUFFER_TOO_SHORT;
    }
    if (len > 0) {
        memcpy(copy->out + copy->off, priority, (size_t) len);
    }
    copy->used = (int) len;
    return 0;
}

int vpquiche_h3_take_last_priority_update(quiche_h3_conn *conn, uint64_t stream_id,
                                          uint8_t *out, int off, int cap, int *used) {
    if (conn == NULL || used == NULL || !vpquiche_buffer(out, off, cap)) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    vpquiche_h3_priority_copy copy = {out, off, cap, 0};
    int ret = quiche_h3_take_last_priority_update(conn, stream_id, vpquiche_h3_copy_priority, &copy);
    if (ret != 0) {
        return ret;
    }
    *used = copy.used;
    return 0;
}

int vpquiche_h3_dgram_enabled_by_peer(quiche_h3_conn *conn, quiche_conn *quic) {
    if (conn == NULL || quic == NULL) {
        return VPQUICHE_ERR_INVALID_ARGUMENT;
    }
    return quiche_h3_dgram_enabled_by_peer(conn, quic) ? 1 : 0;
}
