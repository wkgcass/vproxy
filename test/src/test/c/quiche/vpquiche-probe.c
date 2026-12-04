#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "vpquiche.h"

#define PACKET_CAP 65535
#define TOKEN_CAP 512

struct endpoint {
    quiche_config *config;
    quiche_conn *conn;
    int family;
    const uint8_t *address;
    int address_len;
    uint16_t port;
};

#define CHECK(expr) do { \
    if (!(expr)) { \
        fprintf(stderr, "check failed at line %d: %s\n", __LINE__, #expr); \
        return -1; \
    } \
} while (0)

static int check_native(const char *operation, int64_t ret) {
    if (ret < 0) {
        fprintf(stderr, "%s failed: %" PRId64 "\n", operation, ret);
        return -1;
    }
    return 0;
}

static int pump(struct endpoint *source, struct endpoint *destination,
                const uint8_t *server_scid, size_t server_scid_len) {
    uint8_t packet[PACKET_CAP];
    uint8_t token[TOKEN_CAP];
    vpquiche_send_info send_info;
    vpquiche_header header;
    for (int i = 0; i < 128; ++i) {
        int64_t sent = vpquiche_conn_send(source->conn, packet, 0, sizeof(packet), &send_info);
        if (sent == QUICHE_ERR_DONE) {
            return 0;
        }
        if (check_native("conn_send", sent) < 0 || sent == 0) {
            return -1;
        }
        CHECK(send_info.from_family == source->family);
        CHECK(send_info.to_family == destination->family);
        CHECK(send_info.from_port == source->port);
        CHECK(send_info.to_port == destination->port);
        CHECK(memcmp(send_info.from_address, source->address, source->address_len) == 0);
        CHECK(memcmp(send_info.to_address, destination->address, destination->address_len) == 0);

        if (destination->conn == NULL) {
            CHECK(vpquiche_header_info(packet, 0, (int) sent, (int) server_scid_len,
                                       &header, token, 0, sizeof(token)) == 0);
            CHECK(header.version == QUICHE_PROTOCOL_VERSION);
            CHECK(header.dcid_len > 0);
            destination->conn = vpquiche_accept(server_scid, (int) server_scid_len,
                                                header.dcid, header.dcid_len,
                                                send_info.to_family, send_info.to_address, destination->address_len,
                                                send_info.to_port, send_info.to_scope,
                                                send_info.from_family, send_info.from_address, source->address_len,
                                                send_info.from_port, send_info.from_scope,
                                                destination->config);
            CHECK(destination->conn != NULL);
        }
        int64_t received = vpquiche_conn_recv(destination->conn, packet, 0, (int) sent,
                                              send_info.from_family, send_info.from_address, source->address_len,
                                              send_info.from_port, send_info.from_scope,
                                              send_info.to_family, send_info.to_address, destination->address_len,
                                              send_info.to_port, send_info.to_scope);
        if (check_native("conn_recv", received) < 0 || received != sent) {
            return -1;
        }
    }
    fprintf(stderr, "packet pump exceeded its budget\n");
    return -1;
}

static int run_handshake(const char *cert_path, const char *key_path, int family) {
    static const uint8_t alpn[] = {9, 'q', 'u', 'i', 'c', '-', 't', 'e', 's', 't'};
    static const uint8_t client_scid[] = {0, 1, 2, 3, 4, 5, 6, 7};
    static const uint8_t server_scid[] = {8, 9, 10, 11, 12, 13, 14, 15};
    static const uint8_t ipv4[] = {127, 0, 0, 1};
    static const uint8_t ipv6[] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1};
    const uint8_t *address = family == VPQUICHE_AF_INET ? ipv4 : ipv6;
    int address_len = family == VPQUICHE_AF_INET ? 4 : 16;
    struct endpoint client = {NULL, NULL, family, address, address_len, 12345};
    struct endpoint server = {NULL, NULL, family, address, address_len, 443};
    vpquiche_transport_config transport = {
        .idle_timeout_ms = 90000,
        .max_data = 10 * 1024 * 1024,
        .max_stream_data_bidi_local = 1024 * 1024,
        .max_stream_data_bidi_remote = 1024 * 1024,
        .max_stream_data_uni = 1024 * 1024,
        .max_streams_bidi = 128,
        .max_streams_uni = 3,
        .max_recv_udp_payload_size = PACKET_CAP,
        .max_send_udp_payload_size = 1452,
        .max_connection_window = 15 * 1024 * 1024,
        .max_stream_window = 6 * 1024 * 1024,
        .active_connection_id_limit = 4,
    };
    uint8_t packet[PACKET_CAP];
    uint8_t response[PACKET_CAP];
    uint64_t error_code = 0;
    int fin = 0;
    int result = -1;

    client.config = vpquiche_config_new(QUICHE_PROTOCOL_VERSION);
    server.config = vpquiche_config_new(QUICHE_PROTOCOL_VERSION);
    CHECK(client.config != NULL && server.config != NULL);
    CHECK(vpquiche_config_set_application_protos(client.config, alpn, 0, sizeof(alpn)) == 0);
    CHECK(vpquiche_config_set_application_protos(server.config, alpn, 0, sizeof(alpn)) == 0);
    CHECK(vpquiche_config_apply_transport(client.config, &transport) == 0);
    CHECK(vpquiche_config_apply_transport(server.config, &transport) == 0);
    CHECK(vpquiche_config_enable_dgram(client.config, true, 16, 16) == 0);
    CHECK(vpquiche_config_enable_dgram(server.config, true, 16, 16) == 0);
    vpquiche_config_verify_peer(client.config, false);
    vpquiche_config_verify_peer(server.config, false);
    CHECK(vpquiche_config_load_cert_chain_from_pem_file(server.config, cert_path) == 0);
    CHECK(vpquiche_config_load_priv_key_from_pem_file(server.config, key_path) == 0);

    CHECK(vpquiche_connect("localhost", client_scid, sizeof(client_scid),
                           family, address, address_len, 65536, 0,
                           family, address, address_len, server.port, 0,
                           client.config) == NULL);
    CHECK(vpquiche_conn_recv(NULL, packet, 0, 0,
                             family, address, address_len, 65536, 0,
                             family, address, address_len, server.port, 0) == VPQUICHE_ERR_INVALID_ARGUMENT);

    client.conn = vpquiche_connect("localhost", client_scid, sizeof(client_scid),
                                   family, address, address_len, client.port, 0,
                                   family, address, address_len, server.port, 0,
                                   client.config);
    CHECK(client.conn != NULL);
    packet[0] = 0;
    CHECK(vpquiche_header_info(packet, 0, 1, sizeof(server_scid),
                               &(vpquiche_header) {0}, response, 0, 0) < 0);

    for (int i = 0; i < 128; ++i) {
        CHECK(pump(&client, &server, server_scid, sizeof(server_scid)) == 0);
        if (i == 0) {
            CHECK(vpquiche_conn_timeout_as_nanos(client.conn) != UINT64_MAX);
        }
        CHECK(pump(&server, &client, server_scid, sizeof(server_scid)) == 0);
        if (vpquiche_conn_is_established(client.conn) && vpquiche_conn_is_established(server.conn)) {
            break;
        }
    }
    CHECK(vpquiche_conn_is_established(client.conn));
    CHECK(vpquiche_conn_is_established(server.conn));
    CHECK(vpquiche_conn_application_proto_copy(client.conn, packet, 0, sizeof(packet)) == 9);
    CHECK(memcmp(packet, alpn + 1, 9) == 0);
    CHECK(vpquiche_conn_peer_cert_copy(client.conn, packet, 0, sizeof(packet)) > 0);

    static const uint8_t request[] = {'h', 'e', 'l', 'l', 'o'};
    CHECK(vpquiche_conn_stream_send(client.conn, 0, request, 0, sizeof(request), true, &error_code) == sizeof(request));
    CHECK(vpquiche_conn_stream_send(client.conn, 0x4000000000000000ULL,
                                    request, 0, sizeof(request), false, &error_code) < 0);
    CHECK(pump(&client, &server, server_scid, sizeof(server_scid)) == 0);
    CHECK(vpquiche_conn_stream_readable_next(server.conn) == 0);
    CHECK(vpquiche_conn_stream_recv(server.conn, 0, packet, 0, sizeof(packet), &fin, &error_code) == sizeof(request));
    CHECK(fin == 1);
    CHECK(memcmp(packet, request, sizeof(request)) == 0);

    static const uint8_t reply[] = {'w', 'o', 'r', 'l', 'd'};
    CHECK(vpquiche_conn_stream_send(server.conn, 0, reply, 0, sizeof(reply), true, &error_code) == sizeof(reply));
    CHECK(pump(&server, &client, server_scid, sizeof(server_scid)) == 0);
    CHECK(vpquiche_conn_stream_readable_next(client.conn) == 0);
    CHECK(vpquiche_conn_stream_recv(client.conn, 0, response, 0, sizeof(response), &fin, &error_code) == sizeof(reply));
    CHECK(fin == 1);
    CHECK(memcmp(response, reply, sizeof(reply)) == 0);

    CHECK(vpquiche_conn_dgram_max_writable_len(client.conn) > 0);
    const uint8_t datagram = 42;
    CHECK(vpquiche_conn_dgram_send(client.conn, &datagram, 0, 1) == 1);
    CHECK(vpquiche_conn_dgram_send(client.conn, &datagram, 0, 0) == 0);
    CHECK(pump(&client, &server, server_scid, sizeof(server_scid)) == 0);
    CHECK(vpquiche_conn_dgram_recv_front_len(server.conn) == 1);
    CHECK(vpquiche_conn_dgram_recv(server.conn, response, 0, sizeof(response)) == 1);
    CHECK(response[0] == datagram);
    CHECK(vpquiche_conn_dgram_recv_front_len(server.conn) == 0);
    CHECK(vpquiche_conn_dgram_recv(server.conn, response, 0, 0) == 0);

    CHECK(vpquiche_conn_close(client.conn, true, 0, NULL, 0, 0) == 0);
    CHECK(pump(&client, &server, server_scid, sizeof(server_scid)) == 0);
    CHECK(vpquiche_conn_is_draining(client.conn));
    result = 0;

    vpquiche_conn_free(client.conn);
    vpquiche_conn_free(server.conn);
    vpquiche_config_free(client.config);
    vpquiche_config_free(server.config);
    return result;
}

static int pack_h3_headers(uint8_t *out, size_t cap, const quiche_h3_header *headers, size_t count, int *used) {
    size_t pos = 0;
    for (size_t i = 0; i < count; ++i) {
        if (headers[i].name_len > UINT32_MAX || headers[i].value_len > UINT32_MAX) {
            return -1;
        }
        size_t required = 8 + headers[i].name_len + headers[i].value_len;
        if (pos > cap || required > cap - pos) {
            return -1;
        }
        uint32_t name_len = (uint32_t) headers[i].name_len;
        uint32_t value_len = (uint32_t) headers[i].value_len;
        for (int j = 0; j < 4; ++j) {
            out[pos + (size_t) j] = (uint8_t) (name_len >> (24 - j * 8));
            out[pos + 4 + (size_t) j] = (uint8_t) (value_len >> (24 - j * 8));
        }
        pos += 8;
        memcpy(out + pos, headers[i].name, name_len);
        pos += name_len;
        memcpy(out + pos, headers[i].value, value_len);
        pos += value_len;
    }
    *used = (int) pos;
    return 0;
}

static int poll_h3(quiche_h3_conn *h3, quiche_conn *quic, int header_count,
                   const uint8_t *body, size_t body_len, uint8_t *received_body,
                   size_t body_cap, int *body_used, int *done) {
    CHECK(body_len <= body_cap);
    quiche_h3_event *event = NULL;
    int64_t stream_id = vpquiche_h3_conn_poll(h3, quic, &event);
    if (stream_id == QUICHE_H3_ERR_DONE) {
        CHECK(event == NULL);
        return 0;
    }
    CHECK(stream_id == 0 && event != NULL);
    int type = vpquiche_h3_event_type(event);
    if (type == QUICHE_H3_EVENT_HEADERS) {
        uint8_t headers[2048];
        int used = 0;
        CHECK(vpquiche_h3_event_copy_headers(event, headers, 0, sizeof(headers), &used) == header_count);
        CHECK(used > 0);
        CHECK(vpquiche_h3_event_headers_has_more_frames(event) == (body_len != 0));
    } else if (type == QUICHE_H3_EVENT_DATA) {
        CHECK(*body_used >= 0 && (size_t) *body_used <= body_len);
        int64_t received = vpquiche_h3_recv_body(h3, quic, (uint64_t) stream_id,
            received_body + *body_used, 0, (int) (body_len - (size_t) *body_used));
        CHECK(received >= 0 && received <= (int64_t) (body_len - (size_t) *body_used));
        *body_used += (int) received;
    } else if (type == QUICHE_H3_EVENT_FINISHED) {
        CHECK((size_t) *body_used == body_len);
        CHECK(memcmp(received_body, body, body_len) == 0);
        *done = 1;
    } else {
        CHECK(0);
    }
    vpquiche_h3_event_free(event);
    return 0;
}

static int run_http3(const char *cert_path, const char *key_path) {
    static const uint8_t alpn[] = {2, 'h', '3'};
    static const uint8_t client_scid[] = {0, 1, 2, 3, 4, 5, 6, 7};
    static const uint8_t server_scid[] = {8, 9, 10, 11, 12, 13, 14, 15};
    static const uint8_t address[] = {127, 0, 0, 1};
    static const uint8_t request_body[] = {'h', '3', '-', 'r', 'e', 'q', 'u', 'e', 's', 't'};
    static const uint8_t response_body[] = {'h', '3', '-', 'r', 'e', 's', 'p', 'o', 'n', 's', 'e'};
    struct endpoint client = {NULL, NULL, VPQUICHE_AF_INET, address, sizeof(address), 12345};
    struct endpoint server = {NULL, NULL, VPQUICHE_AF_INET, address, sizeof(address), 443};
    const int family = VPQUICHE_AF_INET;
    const int address_len = (int) sizeof(address);
    uint8_t packet[PACKET_CAP];
    vpquiche_transport_config transport = {
        .idle_timeout_ms = 90000,
        .max_data = 10 * 1024 * 1024,
        .max_stream_data_bidi_local = 1024 * 1024,
        .max_stream_data_bidi_remote = 1024 * 1024,
        .max_stream_data_uni = 1024 * 1024,
        .max_streams_bidi = 128,
        .max_streams_uni = 3,
        .max_recv_udp_payload_size = PACKET_CAP,
        .max_send_udp_payload_size = 1452,
        .max_connection_window = 15 * 1024 * 1024,
        .max_stream_window = 6 * 1024 * 1024,
        .active_connection_id_limit = 4,
    };
    client.config = vpquiche_config_new(QUICHE_PROTOCOL_VERSION);
    server.config = vpquiche_config_new(QUICHE_PROTOCOL_VERSION);
    CHECK(client.config != NULL && server.config != NULL);
    for (int i = 0; i < 2; ++i) {
        struct endpoint *endpoint = i == 0 ? &client : &server;
        CHECK(vpquiche_config_set_application_protos(endpoint->config, alpn, 0, sizeof(alpn)) == 0);
        CHECK(vpquiche_config_apply_transport(endpoint->config, &transport) == 0);
        CHECK(vpquiche_config_enable_dgram(endpoint->config, true, 16, 16) == 0);
        vpquiche_config_verify_peer(endpoint->config, false);
    }
    CHECK(vpquiche_config_load_cert_chain_from_pem_file(server.config, cert_path) == 0);
    CHECK(vpquiche_config_load_priv_key_from_pem_file(server.config, key_path) == 0);
    CHECK(vpquiche_connect("localhost", client_scid, sizeof(client_scid),
                           family, address, address_len, 65536, 0,
                           family, address, address_len, server.port, 0,
                           client.config) == NULL);
    CHECK(vpquiche_conn_recv(NULL, packet, 0, 0,
                             family, address, address_len, 65536, 0,
                             family, address, address_len, server.port, 0) == VPQUICHE_ERR_INVALID_ARGUMENT);

    client.conn = vpquiche_connect("localhost", client_scid, sizeof(client_scid),
        VPQUICHE_AF_INET, address, sizeof(address), client.port, 0,
        VPQUICHE_AF_INET, address, sizeof(address), server.port, 0, client.config);
    CHECK(client.conn != NULL);
    for (int i = 0; i < 128; ++i) {
        CHECK(pump(&client, &server, server_scid, sizeof(server_scid)) == 0);
        CHECK(pump(&server, &client, server_scid, sizeof(server_scid)) == 0);
        if (vpquiche_conn_is_established(client.conn) && vpquiche_conn_is_established(server.conn)) {
            break;
        }
    }
    CHECK(vpquiche_conn_is_established(client.conn) && vpquiche_conn_is_established(server.conn));
    quiche_h3_config *client_config = vpquiche_h3_config_new();
    quiche_h3_config *server_config = vpquiche_h3_config_new();
    CHECK(client_config != NULL && server_config != NULL);
    quiche_h3_conn *client_h3 = vpquiche_h3_conn_new_with_transport(client.conn, client_config);
    quiche_h3_conn *server_h3 = vpquiche_h3_conn_new_with_transport(server.conn, server_config);
    CHECK(client_h3 != NULL && server_h3 != NULL);

    quiche_h3_header request_headers[] = {
        {(const uint8_t *) ":method", 7, (const uint8_t *) "POST", 4},
        {(const uint8_t *) ":scheme", 7, (const uint8_t *) "https", 5},
        {(const uint8_t *) ":authority", 10, (const uint8_t *) "localhost", 9},
        {(const uint8_t *) ":path", 5, (const uint8_t *) "/echo", 5},
    };
    uint8_t packed[2048];
    int packed_len = 0;
    CHECK(pack_h3_headers(packed, sizeof(packed), request_headers, 4, &packed_len) == 0);
    CHECK(vpquiche_h3_send_request_packed(client_h3, client.conn, packed, 0, packed_len, 4, false) == 0);
    int sent = 0;
    while ((size_t) sent < sizeof(request_body)) {
        int remaining = (int) sizeof(request_body) - sent;
        int chunk = remaining < 3 ? remaining : 3;
        int64_t n = vpquiche_h3_send_body(client_h3, client.conn, 0,
            request_body, sent, chunk, sent + chunk == (int) sizeof(request_body));
        CHECK(n >= 0 && n <= chunk);
        sent += (int) n;
        if (n < chunk) {
            CHECK(pump(&client, &server, server_scid, sizeof(server_scid)) == 0);
            CHECK(pump(&server, &client, server_scid, sizeof(server_scid)) == 0);
        }
    }
    uint8_t server_body[2048];
    int server_body_used = 0;
    int request_done = 0;
    for (int i = 0; i < 64 && !request_done; ++i) {
        CHECK(pump(&client, &server, server_scid, sizeof(server_scid)) == 0);
        CHECK(pump(&server, &client, server_scid, sizeof(server_scid)) == 0);
        CHECK(poll_h3(server_h3, server.conn, 4, request_body, sizeof(request_body),
            server_body, sizeof(server_body), &server_body_used, &request_done) == 0);
    }
    CHECK(request_done);

    CHECK(vpquiche_h3_send_priority_update(client_h3, client.conn, 0, 1, true) == 0);
    CHECK(pump(&client, &server, server_scid, sizeof(server_scid)) == 0);
    quiche_h3_event *priority_event = NULL;
    CHECK(vpquiche_h3_conn_poll(server_h3, server.conn, &priority_event) == 0);
    CHECK(priority_event != NULL && vpquiche_h3_event_type(priority_event) == QUICHE_H3_EVENT_PRIORITY_UPDATE);
    uint8_t priority[64];
    int priority_used = 0;
    CHECK(vpquiche_h3_take_last_priority_update(server_h3, 0, priority, 0, sizeof(priority), &priority_used) == 0);
    CHECK(priority_used == 5 && memcmp(priority, "u=1,i", 5) == 0);
    vpquiche_h3_event_free(priority_event);

    quiche_h3_header response_headers[] = {
        {(const uint8_t *) ":status", 7, (const uint8_t *) "200", 3},
        {(const uint8_t *) "content-length", 14, (const uint8_t *) "11", 2},
    };
    CHECK(pack_h3_headers(packed, sizeof(packed), response_headers, 2, &packed_len) == 0);
    CHECK(vpquiche_h3_send_response_packed(server_h3, server.conn, 0, packed, 0, packed_len, 2, false) == 0);
    CHECK(vpquiche_h3_send_body(server_h3, server.conn, 0, response_body, 0, sizeof(response_body), true) == sizeof(response_body));
    uint8_t client_body[2048];
    int client_body_used = 0;
    int response_done = 0;
    for (int i = 0; i < 64 && !response_done; ++i) {
        CHECK(pump(&server, &client, server_scid, sizeof(server_scid)) == 0);
        CHECK(pump(&client, &server, server_scid, sizeof(server_scid)) == 0);
        CHECK(poll_h3(client_h3, client.conn, 2, response_body, sizeof(response_body),
            client_body, sizeof(client_body), &client_body_used, &response_done) == 0);
    }
    CHECK(response_done);
    CHECK(vpquiche_h3_dgram_enabled_by_peer(client_h3, client.conn) == 1);
    CHECK(vpquiche_h3_dgram_enabled_by_peer(server_h3, server.conn) == 1);
    const uint8_t datagram[] = {0, 42};
    CHECK(vpquiche_conn_dgram_send(client.conn, datagram, 0, sizeof(datagram)) == sizeof(datagram));
    CHECK(pump(&client, &server, server_scid, sizeof(server_scid)) == 0);
    uint8_t received_datagram[8];
    CHECK(vpquiche_conn_dgram_recv(server.conn, received_datagram, 0, sizeof(received_datagram)) == sizeof(datagram));
    CHECK(memcmp(received_datagram, datagram, sizeof(datagram)) == 0);

    CHECK(pack_h3_headers(packed, sizeof(packed), request_headers, 4, &packed_len) == 0);
    CHECK(vpquiche_h3_send_request_packed(client_h3, client.conn, packed, 0, packed_len, 4, false) == 4);
    CHECK(pump(&client, &server, server_scid, sizeof(server_scid)) == 0);
    quiche_h3_event *request_event = NULL;
    CHECK(vpquiche_h3_conn_poll(server_h3, server.conn, &request_event) == 4);
    CHECK(request_event != NULL && vpquiche_h3_event_type(request_event) == QUICHE_H3_EVENT_HEADERS);
    vpquiche_h3_event_free(request_event);
    CHECK(vpquiche_conn_stream_shutdown(client.conn, 4, 1, 77) == 0);
    CHECK(pump(&client, &server, server_scid, sizeof(server_scid)) == 0);
    quiche_h3_event *reset_event = NULL;
    CHECK(vpquiche_h3_conn_poll(server_h3, server.conn, &reset_event) == 4);
    CHECK(reset_event != NULL && vpquiche_h3_event_type(reset_event) == QUICHE_H3_EVENT_RESET);
    CHECK(vpquiche_h3_event_reset_error(reset_event) == 77);
    vpquiche_h3_event_free(reset_event);

    CHECK(vpquiche_h3_send_goaway(server_h3, server.conn, 0) == 0);
    CHECK(pump(&server, &client, server_scid, sizeof(server_scid)) == 0);
    quiche_h3_event *event = NULL;
    CHECK(vpquiche_h3_conn_poll(client_h3, client.conn, &event) == 0);
    CHECK(event != NULL && vpquiche_h3_event_type(event) == QUICHE_H3_EVENT_GOAWAY);
    vpquiche_h3_event_free(event);

    vpquiche_h3_conn_free(client_h3);
    vpquiche_h3_conn_free(server_h3);
    vpquiche_h3_config_free(client_config);
    vpquiche_h3_config_free(server_config);
    vpquiche_conn_free(client.conn);
    vpquiche_conn_free(server.conn);
    vpquiche_config_free(client.config);
    vpquiche_config_free(server.config);
    return 0;
}

int main(int argc, char **argv) {
    if (vpquiche_abi_version() != 1) {
        fprintf(stderr, "unexpected vpquiche ABI: %d\n", vpquiche_abi_version());
        return 1;
    }
    const char *version = vpquiche_version();
    if (version == NULL || strcmp(version, "0.30.1") != 0) {
        fprintf(stderr, "unexpected quiche version: %s\n", version == NULL ? "null" : version);
        return 1;
    }
    if (!vpquiche_version_is_supported(QUICHE_PROTOCOL_VERSION) ||
        vpquiche_version_is_supported(0x0a0a0a0a)) {
        fprintf(stderr, "unexpected version support result\n");
        return 1;
    }
    quiche_config *config = vpquiche_config_new(QUICHE_PROTOCOL_VERSION);
    if (config == NULL) {
        fprintf(stderr, "quiche_config_new returned null\n");
        return 1;
    }
    vpquiche_config_free(config);
    vpquiche_config_free(NULL);
    vpquiche_config_verify_peer(NULL, true);
    vpquiche_config_enable_pacing(NULL, false);
    vpquiche_h3_config_enable_extended_connect(NULL, true);
    if (!vpquiche_conn_is_closed(NULL) ||
        vpquiche_conn_is_established(NULL) ||
        vpquiche_conn_is_draining(NULL) ||
        vpquiche_conn_stream_readable(NULL, 0) ||
        vpquiche_conn_timeout_as_nanos(NULL) != UINT64_MAX ||
        vpquiche_conn_stream_readable_next(NULL) != QUICHE_ERR_DONE ||
        vpquiche_conn_stream_writable_next(NULL) != QUICHE_ERR_DONE ||
        vpquiche_conn_stream_capacity(NULL, 0) != VPQUICHE_ERR_INVALID_ARGUMENT ||
        vpquiche_conn_dgram_max_writable_len(NULL) != VPQUICHE_ERR_INVALID_ARGUMENT ||
        vpquiche_conn_dgram_recv_front_len(NULL) != VPQUICHE_ERR_INVALID_ARGUMENT ||
        vpquiche_conn_application_proto_copy(NULL, NULL, 0, 0) != VPQUICHE_ERR_INVALID_ARGUMENT ||
        vpquiche_conn_peer_cert_len(NULL) != VPQUICHE_ERR_INVALID_ARGUMENT ||
        vpquiche_conn_peer_cert_copy(NULL, NULL, 0, 0) != VPQUICHE_ERR_INVALID_ARGUMENT ||
        vpquiche_h3_event_headers_has_more_frames(NULL) != VPQUICHE_ERR_INVALID_ARGUMENT ||
        vpquiche_h3_event_copy_headers(NULL, NULL, 0, 0, NULL) != VPQUICHE_ERR_INVALID_ARGUMENT ||
        vpquiche_connect("localhost", NULL, 8, VPQUICHE_AF_INET, NULL, 4, 1, 0, VPQUICHE_AF_INET, NULL, 4, 2, 0, NULL) != NULL ||
        vpquiche_accept(NULL, 8, NULL, 0, VPQUICHE_AF_INET, NULL, 4, 1, 0, VPQUICHE_AF_INET, NULL, 4, 2, 0, NULL) != NULL) {
        fprintf(stderr, "null-pointer safety checks failed\n");
        return 1;
    }

    if (argc != 3) {
        fprintf(stderr, "usage: %s CERTIFICATE.pem PRIVATE_KEY.pem\n", argv[0]);
        return 1;
    }
    if (run_handshake(argv[1], argv[2], VPQUICHE_AF_INET) < 0 ||
        run_handshake(argv[1], argv[2], VPQUICHE_AF_INET6) < 0 ||
        run_http3(argv[1], argv[2]) < 0) {
        return 1;
    }
    printf("vpquiche ABI 1, quiche %s: config, IPv4/IPv6 handshake, stream half-close, DATAGRAM, HTTP/3 OK\n", version);
    return 0;
}
