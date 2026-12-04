package io.vproxy.vfd.windows;

import io.vproxy.pni.PNIRef;
import io.vproxy.pni.annotation.*;
import io.vproxy.vfd.posix.PNISocketAddressUnion;

import java.io.IOException;
import java.lang.foreign.MemorySegment;

@Downcall
interface PNIWindowsNative {
    boolean tapNonBlockingSupported() throws IOException;

    @NoAlloc
    PNIHANDLE createTapHandle(String dev) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            BOOL status = CloseHandle(handle);
            if (!status) {
                return throwIOExceptionBasedOnErrno(env);
            }
            return 0;
            """
    )
    void closeHandle(@NativeType("HANDLE") PNISOCKET handle) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            BOOL ok = CancelIo(handle);
            if (!ok) {
                return throwIOExceptionBasedOnErrno(env);
            }
            return 0;
            """
    )
    void cancelIo(@NativeType("HANDLE") PNISOCKET handle) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            int dummy;
            BOOL ok = GetAcceptEx()(
                listenSocket,
                socketContext->socket,
                socketContext->buffers[0].buf,
                0,
                sizeof(SOCKADDR_IN)+16,
                sizeof(SOCKADDR_IN)+16,
                (LPDWORD)&dummy,
                (LPWSAOVERLAPPED)&socketContext->overlapped
            );
            if (!ok) {
                if (WSAGetLastError() == WSA_IO_PENDING) {
                    env->return_ = 0;
                    return 0;
                }
                return throwIOExceptionBasedOnErrno(env);
            }
            env->return_ = 1;
            return 0;
            """
    )
    boolean acceptEx(@NativeType("SOCKET") PNISOCKET listenSocket, PNIVIOContext socketContext) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            int ret = setsockopt(accepted, SOL_SOCKET, SO_UPDATE_ACCEPT_CONTEXT,
                                 (char*)&listenSocket, sizeof(SOCKET));
            if (ret < 0) {
                return throwIOExceptionBasedOnErrno(env);
            }
            return 0;
            """
    )
    void updateAcceptContext(@NativeType("SOCKET") PNISOCKET listenSocket, @NativeType("SOCKET") PNISOCKET accepted) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            int ret = setsockopt(socket, SOL_SOCKET, SO_UPDATE_CONNECT_CONTEXT, NULL, 0);
            if (ret == SOCKET_ERROR) {
                SetLastError(WSAGetLastError());
                return throwIOExceptionBasedOnErrno(env);
            }
            return 0;
            """
    )
    void updateConnectContext(@NativeType("SOCKET") PNISOCKET socket) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            v_sockaddr* name = (v_sockaddr*)&ctx->addr;
            int nameSize;
            if (v4) {
                v_sockaddr_in v4name;
                j2cSockAddrIPv4(&v4name, 0, 0);
                if (v_bind(ctx->socket, (v_sockaddr*)&v4name, sizeof(v4name)) < 0) {
                    return throwIOExceptionBasedOnErrno(env);
                }

                j2cSockAddrIPv4((v_sockaddr_in*)name, addr->v4.ip, addr->v4.port);
                nameSize = sizeof(v_sockaddr_in);
            } else {
                v_sockaddr_in6 v6name;
                j2cSockAddrIPv6(&v6name, "::", 0);
                if (v_bind(ctx->socket, (v_sockaddr*)&v6name, sizeof(v6name)) < 0) {
                    return throwIOExceptionBasedOnErrno(env);
                }

                if (j2cSockAddrIPv6((v_sockaddr_in6*)name, addr->v6.ip, addr->v6.port) != 0) {
                    return throwIOExceptionBasedOnErrno(env);
                }
                nameSize = sizeof(v_sockaddr_in6);
            }

            BOOL ok = GetConnectEx()(
                ctx->socket,
                name,
                nameSize,
                NULL,
                0,
                NULL,
                (LPOVERLAPPED)&ctx->overlapped
            );
            if (!ok) {
                int error = WSAGetLastError();
                if (error == WSA_IO_PENDING) {
                    env->return_ = 0;
                    return 0;
                }
                SetLastError(error);
                return throwIOExceptionBasedOnErrno(env);
            }
            env->return_ = 1;
            return 0;
            """
    )
    boolean tcpConnect(PNIVIOContext ctx, boolean v4, PNISocketAddressUnion addr) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            int nRcv = 0;
            int zeroflags = 0;
            int ret = WSARecv(
                ctx->socket,
                ctx->buffers, ctx->bufferCount,
                (LPDWORD)&nRcv, (LPDWORD)&zeroflags,
                (LPWSAOVERLAPPED)&ctx->overlapped, NULL
            );
            if (ret < 0) {
                if (WSAGetLastError() == WSA_IO_PENDING) {
                    env->return_ = -1;
                    return 0;
                }
                return throwIOExceptionBasedOnErrno(env);
            }
            env->return_ = nRcv;
            return 0;
            """
    )
    int wsaRecv(PNIVIOContext ctx) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            int nRcv = 0;
            int zeroflags = 0;
            int ret = WSARecvFrom(
                ctx->socket,
                ctx->buffers, ctx->bufferCount,
                (LPDWORD)&nRcv, (LPDWORD)&zeroflags,
                (v_sockaddr*)&ctx->addr, &ctx->addrLen,
                (LPWSAOVERLAPPED)&ctx->overlapped, NULL
            );
            if (ret < 0) {
                if (WSAGetLastError() == WSA_IO_PENDING) {
                    env->return_ = -1;
                    return 0;
                }
                return throwIOExceptionBasedOnErrno(env);
            }
            env->return_ = nRcv;
            return 0;
            """
    )
    int wsaRecvFrom(PNIVIOContext ctx) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            int nRead = 0;
            int zeroflags = 0;
            BOOL ok = ReadFile(
                (HANDLE)ctx->socket,
                ctx->buffers[0].buf, ctx->buffers[0].len,
                (LPDWORD)&nRead,
                (LPOVERLAPPED)&ctx->overlapped
            );
            if (!ok) {
                if (GetLastError() == ERROR_IO_PENDING) {
                    env->return_ = -1;
                    return 0;
                }
                return throwIOExceptionBasedOnErrno(env);
            }
            env->return_ = nRead;
            return 0;
            """
    )
    int readFile(PNIVIOContext ctx) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            int nSent = 0;
            int ret = WSASend(
                ctx->socket,
                ctx->buffers, ctx->bufferCount, (LPDWORD)&nSent, 0,
                (LPWSAOVERLAPPED)&ctx->overlapped, NULL
            );
            if (ret < 0) {
                if (WSAGetLastError() == WSA_IO_PENDING) {
                    env->return_ = -1;
                    return 0;
                }
                return throwIOExceptionBasedOnErrno(env);
            }
            env->return_ = nSent;
            return 0;
            """
    )
    int wsaSend(PNIVIOContext ctx) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            v_sockaddr* name = (v_sockaddr*)&ctx->addr;
            int nameSize;
            if (v4) {
                j2cSockAddrIPv4((v_sockaddr_in*)name, addr->v4.ip, addr->v4.port);
                nameSize = sizeof(v_sockaddr_in);
            } else {
                if (j2cSockAddrIPv6((v_sockaddr_in6*)name, addr->v6.ip, addr->v6.port) != 0) {
                    return throwIOExceptionBasedOnErrno(env);
                }
                nameSize = sizeof(v_sockaddr_in6);
            }

            int nSent = 0;
            int err = WSASendTo(
                ctx->socket,
                ctx->buffers, ctx->bufferCount, (LPDWORD)&nSent, 0,
                name, nameSize, &ctx->overlapped, NULL
            );
            if (err < 0) {
                if (WSAGetLastError() == WSA_IO_PENDING) {
                    env->return_ = 0;
                    return 0;
                }
                char message[256];
                _snprintf(message, sizeof(message),
                          "WSASendTo failed: error=%d, socket=%llu, family=%d, address_length=%d, v4=%u",
                          WSAGetLastError(), (unsigned long long)ctx->socket,
                          (int)name->sa_family, nameSize, (unsigned)v4);
                message[sizeof(message) - 1] = 0;
                return throwIOException(env, message);
            }
            env->return_ = nSent;
            return 0;
            """
    )
    int wsaSendTo(PNIVIOContext ctx, boolean v4, PNISocketAddressUnion addr) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            WSABUF buf;
            buf.len = 0;
            int err = WSASendDisconnect(socket, &buf);
            if (err < 0) {
                return throwIOExceptionBasedOnErrno(env);
            }
            return 0;
            """
    )
    void wsaSendDisconnect(@NativeType("SOCKET") PNISOCKET socket) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            int err = shutdown(socket, SD_SEND);
            if (err == SOCKET_ERROR) {
                SetLastError(WSAGetLastError());
                return throwIOExceptionBasedOnErrno(env);
            }
            return 0;
            """
    )
    void shutdownOutput(@NativeType("SOCKET") PNISOCKET socket) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            int nWrote = 0;
            int ret = WriteFile(
                (HANDLE)ctx->socket,
                ctx->buffers[0].buf, ctx->buffers[0].len,
                (LPDWORD)&nWrote,
                (LPOVERLAPPED)&ctx->overlapped
            );
            if (ret < 0) {
                if (GetLastError() == ERROR_IO_PENDING) {
                    env->return_ = -1;
                    return 0;
                }
                return throwIOExceptionBasedOnErrno(env);
            }
            env->return_ = nWrote;
            return 0;
            """
    )
    int writeFile(PNIVIOContext ctx) throws IOException;

    @LinkerOption.Critical
    @Impl(
        c = """
            if (v4) {
                formatSocketAddressIPv4(sockaddr, &addr->v4);
            } else {
                if (formatSocketAddressIPv6(env, sockaddr, &addr->v6) == NULL) {
                    return -1;
                }
            }
            return 0;
            """
    )
    void convertAddress(MemorySegment sockaddr, boolean v4, PNISocketAddressUnion addr)
        throws IOException;
}

@Struct(skip = true)
@Include("ws2def.h")
class PNIWSABUF {
    @Unsigned
    int len;
    MemorySegment buf;
}

@Struct(skip = true, typedef = false)
@Name("sockaddr_storage")
@Include("ws2def.h")
class PNISockaddrStorage {
    short family;
    @Len(6)
    byte[] pad1;
    long align;
    @Len(112)
    byte[] pad2;
}

@Struct
class PNIVIOContext {
    MemorySegment ptr;
    PNIOverlapped overlapped;
    int ctxType;

    // ref
    PNIRef<?> ref;

    // for io operations
    @Pointer
    @NativeType("SOCKET")
    PNISOCKET socket;
    int ioType;
    @Len(2)
    PNIWSABUF[] buffers;
    int bufferCount;

    // for address manipulation
    PNISockaddrStorage addr;
    int addrLen;
}
