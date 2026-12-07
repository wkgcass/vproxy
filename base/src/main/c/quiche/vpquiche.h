#ifndef VPQUICHE_H
#define VPQUICHE_H

#include <stdint.h>
#include "quiche.h"

#ifdef _WIN32
#define VPQUICHE_EXPORT __declspec(dllexport)
#else
#define VPQUICHE_EXPORT __attribute__((visibility("default")))
#endif

#define VPQUICHE_AF_INET 4
#define VPQUICHE_AF_INET6 6
#define VPQUICHE_MAX_ADDRESS_LEN 16
#define VPQUICHE_ERR_INVALID_ARGUMENT (-10000)

#ifdef __cplusplus
extern "C" {
#endif

typedef struct vpquiche_transport_config {
    uint64_t idle_timeout_ms;
    uint64_t max_data;
    uint64_t max_stream_data_bidi_local;
    uint64_t max_stream_data_bidi_remote;
    uint64_t max_stream_data_uni;
    uint64_t max_streams_bidi;
    uint64_t max_streams_uni;
    uint64_t max_recv_udp_payload_size;
    uint64_t max_send_udp_payload_size;
    uint64_t max_connection_window;
    uint64_t max_stream_window;
    uint64_t active_connection_id_limit;
} vpquiche_transport_config;

typedef struct vpquiche_header {
    uint32_t version;
    uint8_t type;
    uint8_t scid_len;
    uint8_t dcid_len;
    uint8_t scid[QUICHE_MAX_CONN_ID_LEN];
    uint8_t dcid[QUICHE_MAX_CONN_ID_LEN];
    uint32_t token_len;
} vpquiche_header;

typedef struct vpquiche_send_info {
    uint8_t from_family;
    uint8_t from_address[VPQUICHE_MAX_ADDRESS_LEN];
    uint16_t from_port;
    uint32_t from_scope;
    uint8_t to_family;
    uint8_t to_address[VPQUICHE_MAX_ADDRESS_LEN];
    uint16_t to_port;
    uint32_t to_scope;
    uint64_t pacing_delay_ns;
} vpquiche_send_info;

VPQUICHE_EXPORT int vpquiche_abi_version(void);
VPQUICHE_EXPORT char *vpquiche_version(void);
VPQUICHE_EXPORT quiche_config *vpquiche_config_new(uint32_t version);
VPQUICHE_EXPORT void vpquiche_config_free(quiche_config *config);
VPQUICHE_EXPORT int vpquiche_config_set_application_protos(quiche_config *config, const uint8_t *protocols, int off, int len);
VPQUICHE_EXPORT int vpquiche_config_load_cert_chain_from_pem_file(quiche_config *config, const char *path);
VPQUICHE_EXPORT int vpquiche_config_load_priv_key_from_pem_file(quiche_config *config, const char *path);
VPQUICHE_EXPORT int vpquiche_config_load_verify_locations_from_file(quiche_config *config, const char *path);
VPQUICHE_EXPORT void vpquiche_config_verify_peer(quiche_config *config, bool verify);
VPQUICHE_EXPORT int vpquiche_config_apply_transport(quiche_config *config, const vpquiche_transport_config *transport);
VPQUICHE_EXPORT void vpquiche_config_enable_pacing(quiche_config *config, bool enabled);
VPQUICHE_EXPORT int vpquiche_config_enable_dgram(quiche_config *config, bool enabled, int recv_queue_len, int send_queue_len);

VPQUICHE_EXPORT int vpquiche_version_is_supported(uint32_t version);
VPQUICHE_EXPORT int vpquiche_header_info(const uint8_t *packet, int off, int len, int local_cid_len,
                                         vpquiche_header *header, uint8_t *token, int token_off, int token_cap);
VPQUICHE_EXPORT quiche_conn *vpquiche_connect(const char *server_name,
                                              const uint8_t *scid, int scid_len,
                                              int local_family, const uint8_t *local_address, int local_address_len, uint32_t local_port, uint32_t local_scope,
                                              int peer_family, const uint8_t *peer_address, int peer_address_len, uint32_t peer_port, uint32_t peer_scope,
                                              quiche_config *config);
VPQUICHE_EXPORT quiche_conn *vpquiche_accept(const uint8_t *scid, int scid_len,
                                             const uint8_t *odcid, int odcid_len,
                                             int local_family, const uint8_t *local_address, int local_address_len, uint32_t local_port, uint32_t local_scope,
                                             int peer_family, const uint8_t *peer_address, int peer_address_len, uint32_t peer_port, uint32_t peer_scope,
                                             quiche_config *config);
VPQUICHE_EXPORT int64_t vpquiche_negotiate_version(const uint8_t *scid, int scid_off, int scid_len,
                                                   const uint8_t *dcid, int dcid_off, int dcid_len,
                                                   uint8_t *out, int out_off, int out_cap);
VPQUICHE_EXPORT int64_t vpquiche_retry(const uint8_t *scid, int scid_off, int scid_len,
                                       const uint8_t *dcid, int dcid_off, int dcid_len,
                                       const uint8_t *new_scid, int new_scid_off, int new_scid_len,
                                       const uint8_t *token, int token_off, int token_len,
                                       uint32_t version, uint8_t *out, int out_off, int out_cap);

VPQUICHE_EXPORT void vpquiche_conn_free(quiche_conn *conn);
VPQUICHE_EXPORT int64_t vpquiche_conn_recv(quiche_conn *conn, uint8_t *packet, int off, int len,
                                           int from_family, const uint8_t *from_address, int from_address_len, uint32_t from_port, uint32_t from_scope,
                                           int to_family, const uint8_t *to_address, int to_address_len, uint32_t to_port, uint32_t to_scope);
VPQUICHE_EXPORT int64_t vpquiche_conn_send(quiche_conn *conn, uint8_t *out, int off, int cap, vpquiche_send_info *info);
VPQUICHE_EXPORT uint64_t vpquiche_conn_timeout_as_nanos(const quiche_conn *conn);
VPQUICHE_EXPORT quiche_connection_id_iter *vpquiche_conn_source_ids(quiche_conn *conn, bool retired);
VPQUICHE_EXPORT int vpquiche_connection_id_iter_next(quiche_connection_id_iter *iter, uint8_t *out, int off, int cap);
VPQUICHE_EXPORT void vpquiche_connection_id_iter_free(quiche_connection_id_iter *iter);
VPQUICHE_EXPORT int vpquiche_conn_new_scid(quiche_conn *conn, const uint8_t *scid, int scid_len,
                                           const uint8_t *reset_token, int reset_token_len,
                                           bool retire_if_needed, uint64_t *sequence);
VPQUICHE_EXPORT uint64_t vpquiche_conn_scids_left(quiche_conn *conn);
VPQUICHE_EXPORT void vpquiche_conn_on_timeout(quiche_conn *conn);
VPQUICHE_EXPORT bool vpquiche_conn_is_established(const quiche_conn *conn);
VPQUICHE_EXPORT bool vpquiche_conn_is_closed(const quiche_conn *conn);
VPQUICHE_EXPORT bool vpquiche_conn_is_draining(const quiche_conn *conn);
VPQUICHE_EXPORT int vpquiche_conn_close(quiche_conn *conn, bool app, uint64_t error_code,
                                        const uint8_t *reason, int reason_off, int reason_len);
VPQUICHE_EXPORT int64_t vpquiche_conn_stream_send(quiche_conn *conn, uint64_t stream_id,
                                                  const uint8_t *data, int off, int len, bool fin, uint64_t *error_code);
VPQUICHE_EXPORT int64_t vpquiche_conn_stream_recv(quiche_conn *conn, uint64_t stream_id,
                                                  uint8_t *out, int off, int cap, int *fin, uint64_t *error_code);
VPQUICHE_EXPORT bool vpquiche_conn_stream_readable(const quiche_conn *conn, uint64_t stream_id);
VPQUICHE_EXPORT int64_t vpquiche_conn_stream_readable_next(quiche_conn *conn);
VPQUICHE_EXPORT int64_t vpquiche_conn_stream_writable_next(quiche_conn *conn);
VPQUICHE_EXPORT int64_t vpquiche_conn_stream_capacity(quiche_conn *conn, uint64_t stream_id);
VPQUICHE_EXPORT int vpquiche_conn_stream_shutdown(quiche_conn *conn, uint64_t stream_id, int direction, uint64_t error_code);
VPQUICHE_EXPORT int vpquiche_conn_stream_priority(quiche_conn *conn, uint64_t stream_id, uint8_t urgency, bool incremental);
VPQUICHE_EXPORT uint64_t vpquiche_conn_peer_streams_left_bidi(const quiche_conn *conn);
VPQUICHE_EXPORT int64_t vpquiche_conn_dgram_max_writable_len(const quiche_conn *conn);
VPQUICHE_EXPORT int64_t vpquiche_conn_dgram_recv_front_len(const quiche_conn *conn);
VPQUICHE_EXPORT int64_t vpquiche_conn_dgram_recv(quiche_conn *conn, uint8_t *out, int off, int cap);
VPQUICHE_EXPORT int64_t vpquiche_conn_dgram_send(quiche_conn *conn, const uint8_t *data, int off, int len);
VPQUICHE_EXPORT int64_t vpquiche_conn_application_proto_copy(const quiche_conn *conn, uint8_t *out, int off, int cap);
VPQUICHE_EXPORT int64_t vpquiche_conn_peer_cert_len(const quiche_conn *conn);
VPQUICHE_EXPORT int64_t vpquiche_conn_peer_cert_copy(const quiche_conn *conn, uint8_t *out, int off, int cap);
VPQUICHE_EXPORT int64_t vpquiche_conn_send_ack_eliciting(quiche_conn *conn);

VPQUICHE_EXPORT quiche_h3_config *vpquiche_h3_config_new(void);
VPQUICHE_EXPORT void vpquiche_h3_config_free(quiche_h3_config *config);
VPQUICHE_EXPORT void vpquiche_h3_config_enable_extended_connect(quiche_h3_config *config, bool enabled);
VPQUICHE_EXPORT int vpquiche_h3_config_set_additional_settings(quiche_h3_config *config,
                                                               const uint64_t *ids, const uint64_t *values, int len);
VPQUICHE_EXPORT quiche_h3_conn *vpquiche_h3_conn_new_with_transport(quiche_conn *conn, quiche_h3_config *config);
VPQUICHE_EXPORT void vpquiche_h3_conn_free(quiche_h3_conn *conn);
VPQUICHE_EXPORT int64_t vpquiche_h3_conn_poll(quiche_h3_conn *conn, quiche_conn *quic, quiche_h3_event **event);
VPQUICHE_EXPORT int vpquiche_h3_event_type(const quiche_h3_event *event);
VPQUICHE_EXPORT uint64_t vpquiche_h3_event_reset_error(const quiche_h3_event *event);
VPQUICHE_EXPORT int vpquiche_h3_event_headers_has_more_frames(const quiche_h3_event *event);
VPQUICHE_EXPORT int vpquiche_h3_event_copy_headers(quiche_h3_event *event, uint8_t *out, int off, int cap, int *used);
VPQUICHE_EXPORT void vpquiche_h3_event_free(quiche_h3_event *event);
VPQUICHE_EXPORT int64_t vpquiche_h3_send_request_packed(quiche_h3_conn *conn, quiche_conn *quic,
                                                        const uint8_t *headers, int off, int len, int count, bool fin);
VPQUICHE_EXPORT int vpquiche_h3_send_response_packed(quiche_h3_conn *conn, quiche_conn *quic, uint64_t stream_id,
                                                     const uint8_t *headers, int off, int len, int count, bool fin);
VPQUICHE_EXPORT int64_t vpquiche_h3_send_body(quiche_h3_conn *conn, quiche_conn *quic, uint64_t stream_id,
                                              const uint8_t *body, int off, int len, bool fin);
VPQUICHE_EXPORT int64_t vpquiche_h3_recv_body(quiche_h3_conn *conn, quiche_conn *quic, uint64_t stream_id,
                                              uint8_t *out, int off, int cap);
VPQUICHE_EXPORT int vpquiche_h3_send_goaway(quiche_h3_conn *conn, quiche_conn *quic, uint64_t id);
VPQUICHE_EXPORT int vpquiche_h3_send_priority_update(quiche_h3_conn *conn, quiche_conn *quic, uint64_t stream_id,
                                                     uint8_t urgency, bool incremental);
VPQUICHE_EXPORT int vpquiche_h3_take_last_priority_update(quiche_h3_conn *conn, uint64_t stream_id,
                                                          uint8_t *out, int off, int cap, int *used);
VPQUICHE_EXPORT int vpquiche_h3_dgram_enabled_by_peer(quiche_h3_conn *conn, quiche_conn *quic);

#ifdef __cplusplus
}
#endif

#endif
