package io.vproxy.base;

import io.vproxy.pni.*;
import io.vproxy.pni.hack.*;
import io.vproxy.pni.graal.*;
import io.vproxy.r.org.graalvm.nativeimage.*;
import java.lang.foreign.*;
import java.nio.ByteBuffer;
import org.graalvm.nativeimage.*;
import org.graalvm.nativeimage.hosted.*;

public class NativeAccessGraalFeature implements org.graalvm.nativeimage.hosted.Feature {
    @Override
    public void duringSetup(DuringSetupAccess access) {
        /* PNIFunc & PNIRef & GraalThread */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(void.class, MemorySegment.class), PanamaHack.getCriticalOption());
        RuntimeClassInitialization.initializeAtBuildTime(GraalPNIFunc.class);
        RuntimeClassInitialization.initializeAtBuildTime(GraalPNIRef.class);
        RuntimeClassInitialization.initializeAtBuildTime(PanamaHack.class);
        RuntimeClassInitialization.initializeAtBuildTime(GetSetUtf8String.implClass());
        RuntimeClassInitialization.initializeAtBuildTime(VarHandleW.implClass());
        /* ImageInfo */
        RuntimeClassInitialization.initializeAtRunTime(ImageInfoDelegate.class);
        for (var m : ImageInfo.class.getMethods()) {
            RuntimeReflection.register(m);
        }

        /* fubuki_start */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(MemoryLayout.class /* io.vproxy.fubuki.FubukiHandle.LAYOUT.getClass() */, MemoryLayout.class /* io.vproxy.fubuki.FubukiStartOptions.LAYOUT.getClass() */ /* opts */, int.class /* version */, String.class /* errorMsg */));

        /* fubuki_block_on */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(int.class, MemorySegment.class /* self */, String.class /* errorMsg */));

        /* if_to_fubuki */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(void.class, MemorySegment.class /* self */, MemorySegment.class /* data */, long.class /* len */), PanamaHack.getCriticalOption());

        /* fubuki_stop */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(void.class, MemorySegment.class /* self */));

        /* graal upcall for io.vproxy.fubuki.FubukiUpcall */
        RuntimeClassInitialization.initializeAtBuildTime(io.vproxy.fubuki.FubukiUpcall.class);
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(void.class, MemorySegment.class, MemorySegment.class, MemorySegment.class), PanamaHack.getCriticalOption());

        /* vpquiche_config_free */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(void.class, MemorySegment.class /* self */));

        /* vpquiche_pni_config_set_application_protos */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, ByteBuffer.class /* protocols */, int.class /* off */, int.class /* len */));

        /* vpquiche_pni_config_load_cert_chain_from_pem_file */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, String.class /* path */));

        /* vpquiche_pni_config_load_priv_key_from_pem_file */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, String.class /* path */));

        /* vpquiche_pni_config_load_verify_locations_from_file */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, String.class /* path */));

        /* vpquiche_pni_config_verify_peer */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, boolean.class /* verify */));

        /* vpquiche_pni_config_apply_transport */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, MemoryLayout.class /* io.vproxy.quiche.QuicheTransportConfig.LAYOUT.getClass() */ /* config */));

        /* vpquiche_pni_config_enable_pacing */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, boolean.class /* enabled */));

        /* vpquiche_pni_config_enable_dgram */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, boolean.class /* enabled */, int.class /* receiveQueueLength */, int.class /* sendQueueLength */));

        /* vpquiche_pni_conn_free */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_recv */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, ByteBuffer.class /* packet */, int.class /* off */, int.class /* len */, int.class /* fromFamily */, ByteBuffer.class /* fromAddress */, int.class /* fromAddressLen */, int.class /* fromPort */, int.class /* fromScope */, int.class /* toFamily */, ByteBuffer.class /* toAddress */, int.class /* toAddressLen */, int.class /* toPort */, int.class /* toScope */));

        /* vpquiche_pni_conn_send */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */, MemoryLayout.class /* io.vproxy.quiche.QuicheSendInfo.LAYOUT.getClass() */ /* info */));

        /* vpquiche_pni_conn_timeout_as_nanos */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_source_ids */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, boolean.class /* retired */));

        /* vpquiche_pni_conn_new_scid */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, ByteBuffer.class /* scid */, int.class /* scidLen */, ByteBuffer.class /* resetToken */, int.class /* resetTokenLen */, boolean.class /* retireIfNeeded */, MemorySegment.class /* sequence */));

        /* vpquiche_pni_conn_scids_left */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_on_timeout */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_is_established */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_is_closed */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_is_draining */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_close */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, boolean.class /* application */, long.class /* errorCode */, ByteBuffer.class /* reason */, int.class /* reasonOff */, int.class /* reasonLen */));

        /* vpquiche_pni_conn_stream_send */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, long.class /* streamId */, ByteBuffer.class /* data */, int.class /* off */, int.class /* len */, boolean.class /* fin */, MemorySegment.class /* errorCode */));

        /* vpquiche_pni_conn_stream_recv */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, long.class /* streamId */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */, MemorySegment.class /* fin */, MemorySegment.class /* errorCode */));

        /* vpquiche_pni_conn_stream_readable */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, long.class /* streamId */));

        /* vpquiche_pni_conn_stream_readable_next */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_stream_writable_next */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_stream_capacity */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, long.class /* streamId */));

        /* vpquiche_pni_conn_stream_shutdown */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, long.class /* streamId */, int.class /* direction */, long.class /* errorCode */));

        /* vpquiche_pni_conn_stream_priority */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, long.class /* streamId */, byte.class /* urgency */, boolean.class /* incremental */));

        /* vpquiche_pni_conn_peer_streams_left_bidi */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_dgram_max_writable_len */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_dgram_recv_front_len */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_dgram_recv */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */));

        /* vpquiche_pni_conn_dgram_send */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, ByteBuffer.class /* data */, int.class /* off */, int.class /* len */));

        /* vpquiche_pni_conn_application_proto_copy */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */));

        /* vpquiche_pni_conn_peer_cert_len */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_conn_peer_cert_copy */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */));

        /* vpquiche_pni_conn_send_ack_eliciting */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_connection_id_iter_next */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */));

        /* vpquiche_pni_connection_id_iter_free */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_abi_version */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(int.class));

        /* vpquiche_version */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(String.class));

        /* vpquiche_config_new */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(MemoryLayout.class /* io.vproxy.quiche.QuicheConfig.LAYOUT.getClass() */, int.class /* version */));

        /* vpquiche_pni_connect */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(String.class /* serverName */, ByteBuffer.class /* scid */, int.class /* scidLen */, int.class /* localFamily */, ByteBuffer.class /* localAddress */, int.class /* localAddressLen */, int.class /* localPort */, int.class /* localScope */, int.class /* peerFamily */, ByteBuffer.class /* peerAddress */, int.class /* peerAddressLen */, int.class /* peerPort */, int.class /* peerScope */, MemoryLayout.class /* io.vproxy.quiche.QuicheConfig.LAYOUT.getClass() */ /* config */));

        /* vpquiche_pni_accept */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(ByteBuffer.class /* scid */, int.class /* scidLen */, ByteBuffer.class /* originalDcid */, int.class /* originalDcidLen */, int.class /* localFamily */, ByteBuffer.class /* localAddress */, int.class /* localAddressLen */, int.class /* localPort */, int.class /* localScope */, int.class /* peerFamily */, ByteBuffer.class /* peerAddress */, int.class /* peerAddressLen */, int.class /* peerPort */, int.class /* peerScope */, MemoryLayout.class /* io.vproxy.quiche.QuicheConfig.LAYOUT.getClass() */ /* config */));

        /* vpquiche_h3_config_new */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(MemoryLayout.class /* io.vproxy.quiche.QuicheH3Config.LAYOUT.getClass() */));

        /* vpquiche_pni_header_info */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(ByteBuffer.class /* packet */, int.class /* off */, int.class /* len */, int.class /* localCidLen */, MemoryLayout.class /* io.vproxy.quiche.QuicheHeader.LAYOUT.getClass() */ /* header */, ByteBuffer.class /* token */, int.class /* tokenOff */, int.class /* tokenCap */));

        /* vpquiche_pni_version_is_supported */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* version */));

        /* vpquiche_pni_negotiate_version */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(ByteBuffer.class /* scid */, int.class /* scidOff */, int.class /* scidLen */, ByteBuffer.class /* dcid */, int.class /* dcidOff */, int.class /* dcidLen */, ByteBuffer.class /* out */, int.class /* outOff */, int.class /* outCap */));

        /* vpquiche_pni_retry */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(ByteBuffer.class /* scid */, int.class /* scidOff */, int.class /* scidLen */, ByteBuffer.class /* dcid */, int.class /* dcidOff */, int.class /* dcidLen */, ByteBuffer.class /* newScid */, int.class /* newScidOff */, int.class /* newScidLen */, ByteBuffer.class /* token */, int.class /* tokenOff */, int.class /* tokenLen */, int.class /* version */, ByteBuffer.class /* out */, int.class /* outOff */, int.class /* outCap */));

        /* vpquiche_h3_config_free */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(void.class, MemorySegment.class /* self */));

        /* vpquiche_pni_h3_config_enable_extended_connect */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, boolean.class /* enabled */));

        /* vpquiche_pni_h3_config_set_additional_settings */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, MemorySegment.class /* ids */, MemorySegment.class /* values */, int.class /* len */));

        /* vpquiche_pni_h3_conn_new_with_transport */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, MemoryLayout.class /* io.vproxy.quiche.QuicheConn.LAYOUT.getClass() */ /* quic */));

        /* vpquiche_pni_h3_conn_free */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_h3_conn_poll */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, MemoryLayout.class /* io.vproxy.quiche.QuicheConn.LAYOUT.getClass() */ /* quic */, MemorySegment.class /* event */));

        /* vpquiche_pni_h3_send_request_packed */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, MemoryLayout.class /* io.vproxy.quiche.QuicheConn.LAYOUT.getClass() */ /* quic */, ByteBuffer.class /* headers */, int.class /* off */, int.class /* len */, int.class /* count */, boolean.class /* fin */));

        /* vpquiche_pni_h3_send_response_packed */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, MemoryLayout.class /* io.vproxy.quiche.QuicheConn.LAYOUT.getClass() */ /* quic */, long.class /* streamId */, ByteBuffer.class /* headers */, int.class /* off */, int.class /* len */, int.class /* count */, boolean.class /* fin */));

        /* vpquiche_pni_h3_send_body */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, MemoryLayout.class /* io.vproxy.quiche.QuicheConn.LAYOUT.getClass() */ /* quic */, long.class /* streamId */, ByteBuffer.class /* body */, int.class /* off */, int.class /* len */, boolean.class /* fin */));

        /* vpquiche_pni_h3_recv_body */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, MemoryLayout.class /* io.vproxy.quiche.QuicheConn.LAYOUT.getClass() */ /* quic */, long.class /* streamId */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */));

        /* vpquiche_pni_h3_send_goaway */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, MemoryLayout.class /* io.vproxy.quiche.QuicheConn.LAYOUT.getClass() */ /* quic */, long.class /* id */));

        /* vpquiche_pni_h3_send_priority_update */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, MemoryLayout.class /* io.vproxy.quiche.QuicheConn.LAYOUT.getClass() */ /* quic */, long.class /* streamId */, byte.class /* urgency */, boolean.class /* incremental */));

        /* vpquiche_pni_h3_take_last_priority_update */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, long.class /* streamId */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */, MemorySegment.class /* used */));

        /* vpquiche_pni_h3_dgram_enabled_by_peer */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, MemoryLayout.class /* io.vproxy.quiche.QuicheConn.LAYOUT.getClass() */ /* quic */));

        /* vpquiche_pni_h3_event_type */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_h3_event_reset_error */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_h3_event_headers_has_more_frames */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */));

        /* vpquiche_pni_h3_event_copy_headers */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* self */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */, MemorySegment.class /* used */));

        /* vpquiche_h3_event_free */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildCriticalFunctionDescriptor(void.class, MemorySegment.class /* self */));

        /* Java_io_vproxy_vfd_posix_PosixNative_aeReadable */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(), PanamaHack.getCriticalOption());

        /* Java_io_vproxy_vfd_posix_PosixNative_aeWritable */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(), PanamaHack.getCriticalOption());

        /* Java_io_vproxy_vfd_posix_PosixNative_openPipe */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(PNIBuf.class /* fds */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_aeCreateEventLoop */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* setsize */, int.class /* epfd */, boolean.class /* preferPoll */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_aeGetFired */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(long.class /* ae */), PanamaHack.getCriticalOption());

        /* Java_io_vproxy_vfd_posix_PosixNative_aeApiPoll */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(long.class /* ae */, long.class /* wait */));
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_aeApiPollNow */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(long.class /* ae */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_aeCreateFileEvent */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(long.class /* ae */, int.class /* fd */, int.class /* mask */), PanamaHack.getCriticalOption());

        /* Java_io_vproxy_vfd_posix_PosixNative_aeUpdateFileEvent */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(long.class /* ae */, int.class /* fd */, int.class /* mask */), PanamaHack.getCriticalOption());

        /* Java_io_vproxy_vfd_posix_PosixNative_aeDeleteFileEvent */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(long.class /* ae */, int.class /* fd */), PanamaHack.getCriticalOption());

        /* Java_io_vproxy_vfd_posix_PosixNative_aeDeleteEventLoop */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(long.class /* ae */), PanamaHack.getCriticalOption());

        /* Java_io_vproxy_vfd_posix_PosixNative_setBlocking */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, boolean.class /* v */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_setSoLinger */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, int.class /* v */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_setReusePort */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, boolean.class /* v */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_setRcvBuf */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, int.class /* buflen */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_setTcpNoDelay */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, boolean.class /* v */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_setBroadcast */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, boolean.class /* v */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_setIpTransparent */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, boolean.class /* v */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_close */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_createIPv4TcpFD */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_createIPv6TcpFD */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_createIPv4UdpFD */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_createIPv6UdpFD */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_createUnixDomainSocketFD */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_bindIPv4 */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, int.class /* addrHostOrder */, int.class /* port */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_bindIPv6 */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, String.class /* fullAddr */, int.class /* port */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_bindUnixDomainSocket */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, String.class /* path */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_accept */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_connectIPv4 */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, int.class /* addrHostOrder */, int.class /* port */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_connectIPv6 */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, String.class /* fullAddr */, int.class /* port */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_connectUDS */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, String.class /* sock */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_finishConnect */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_shutdownOutput */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_getIPv4Local */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, MemorySegment.class /* return */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_getIPv6Local */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, MemorySegment.class /* return */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_getIPv4Remote */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, MemorySegment.class /* return */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_getIPv6Remote */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, MemorySegment.class /* return */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_getUDSLocal */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, MemorySegment.class /* return */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_getUDSRemote */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, MemorySegment.class /* return */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_read */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, ByteBuffer.class /* directBuffer */, int.class /* off */, int.class /* len */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_readBlocking */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, ByteBuffer.class /* directBuffer */, int.class /* off */, int.class /* len */));
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_write */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, ByteBuffer.class /* directBuffer */, int.class /* off */, int.class /* len */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_sendtoIPv4 */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, ByteBuffer.class /* directBuffer */, int.class /* off */, int.class /* len */, int.class /* addrHostOrder */, int.class /* port */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_sendtoIPv6 */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, ByteBuffer.class /* directBuffer */, int.class /* off */, int.class /* len */, String.class /* fullAddr */, int.class /* port */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_recvfromIPv4 */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, ByteBuffer.class /* directBuffer */, int.class /* off */, int.class /* len */, MemorySegment.class /* return */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_recvfromIPv6 */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(int.class /* fd */, ByteBuffer.class /* directBuffer */, int.class /* off */, int.class /* len */, MemorySegment.class /* return */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_currentTimeMillis */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(), PanamaHack.getCriticalOption());

        /* Java_io_vproxy_vfd_posix_PosixNative_tapNonBlockingSupported */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_tunNonBlockingSupported */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_createTapFD */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(String.class /* dev */, boolean.class /* isTun */, MemorySegment.class /* return */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_posix_PosixNative_setCoreAffinityForCurrentThread */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(long.class /* mask */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_IOCP_getQueuedCompletionStatusEx */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.HANDLE.LAYOUT.getClass() */ /* handle */, MemorySegment.class /* completionPortEntries */, int.class /* count */, int.class /* milliseconds */, boolean.class /* alertable */));
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_IOCP_createIoCompletionPort */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.SOCKET.LAYOUT.getClass() */ /* fileHandle */, MemoryLayout.class /* io.vproxy.vfd.windows.HANDLE.LAYOUT.getClass() */ /* existingCompletionPort */, MemorySegment.class /* completionKey */, int.class /* numberOfConcurrentThreads */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_IOCP_postQueuedCompletionStatus */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.HANDLE.LAYOUT.getClass() */ /* completionPort */, int.class /* numberOfBytesTransferred */, MemorySegment.class /* completionKey */, MemoryLayout.class /* io.vproxy.vfd.windows.Overlapped.LAYOUT.getClass() */ /* overlapped */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_tapNonBlockingSupported */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_createTapHandle */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(String.class /* dev */));
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_closeHandle */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.SOCKET.LAYOUT.getClass() */ /* handle */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_cancelIo */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.SOCKET.LAYOUT.getClass() */ /* handle */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_acceptEx */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.SOCKET.LAYOUT.getClass() */ /* listenSocket */, MemoryLayout.class /* io.vproxy.vfd.windows.VIOContext.LAYOUT.getClass() */ /* socketContext */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_updateAcceptContext */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.SOCKET.LAYOUT.getClass() */ /* listenSocket */, MemoryLayout.class /* io.vproxy.vfd.windows.SOCKET.LAYOUT.getClass() */ /* accepted */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_updateConnectContext */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.SOCKET.LAYOUT.getClass() */ /* socket */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_tcpConnect */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.VIOContext.LAYOUT.getClass() */ /* ctx */, boolean.class /* v4 */, MemoryLayout.class /* io.vproxy.vfd.posix.SocketAddressUnion.LAYOUT.getClass() */ /* addr */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_wsaRecv */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.VIOContext.LAYOUT.getClass() */ /* ctx */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_wsaRecvFrom */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.VIOContext.LAYOUT.getClass() */ /* ctx */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_readFile */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.VIOContext.LAYOUT.getClass() */ /* ctx */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_wsaSend */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.VIOContext.LAYOUT.getClass() */ /* ctx */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_wsaSendTo */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.VIOContext.LAYOUT.getClass() */ /* ctx */, boolean.class /* v4 */, MemoryLayout.class /* io.vproxy.vfd.posix.SocketAddressUnion.LAYOUT.getClass() */ /* addr */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_wsaSendDisconnect */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.SOCKET.LAYOUT.getClass() */ /* socket */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_shutdownOutput */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.SOCKET.LAYOUT.getClass() */ /* socket */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_writeFile */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemoryLayout.class /* io.vproxy.vfd.windows.VIOContext.LAYOUT.getClass() */ /* ctx */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }

        /* Java_io_vproxy_vfd_windows_WindowsNative_convertAddress */
        RuntimeForeignAccess.registerForDowncall(PanamaUtils.buildFunctionDescriptor(MemorySegment.class /* sockaddr */, boolean.class /* v4 */, MemoryLayout.class /* io.vproxy.vfd.posix.SocketAddressUnion.LAYOUT.getClass() */ /* addr */), PanamaHack.getCriticalOption());
        RuntimeReflection.registerAllConstructors(java.io.IOException.class);
        for (var CONS : java.io.IOException.class.getConstructors()) {
            RuntimeReflection.register(CONS);
        }
    }
}
// metadata.generator-version: pni 22.0.0.20
// sha256:3eb0a7fbcb269874dc2b0e3f414de296e87197eb7d760134bf007398d51599ae
