package io.vproxy.poc;

import io.vproxy.base.component.elgroup.EventLoopGroup;
import io.vproxy.base.quic.QuicConfig;
import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.quic.QuicEndpoint;
import io.vproxy.base.selector.wrap.quic.QuicheServerSocketFD;
import io.vproxy.base.selector.wrap.quic.QuicheSocketFD;
import io.vproxy.base.util.ByteArray;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vfd.IPPort;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public class QuicPoc {
    public static void main(String[] args) throws Exception {
        var eventLoopGroup = new EventLoopGroup("quic");
        eventLoopGroup.add("worker");
        var loop = eventLoopGroup.list().getFirst().getSelectorEventLoop();
        var done = new CompletableFuture<Void>();
        try {
            loop.runOnLoop(() -> {
                QuicConfig config = null;
                QuicEndpoint endpoint = null;
                try {
                    config = new QuicConfig()
                        .setApplicationProtocols(List.of("proto-x"))
                        .setVerifyPeer(false);
                    endpoint = QuicEndpoint.bind(loop, FDProvider.get().getProvided(),
                        new IPPort("127.0.0.1", 0), config, false);
                    config = null;
                    var finalEndpoint = endpoint;
                    var remote = new IPPort("127.0.0.1", Integer.parseInt(System.getenv().getOrDefault("QUIC_PORT", "443")));
                    var connection = finalEndpoint.connect("localhost", remote);
                    var streams = new QuicheServerSocketFD(connection, true);
                    var activeStream = new QuicheSocketFD[1];
                    streams.setAcceptListener(fd -> tryReadAndFinish(fd, finalEndpoint, loop, done));
                    finalEndpoint.setConnectionListener(new QuicEndpoint.ConnectionListener() {
                        @Override
                        public void onProgress(QuicConnection connection) {
                            streams.progress();
                            if (connection.isEstablished() && activeStream[0] == null) {
                                try {
                                    var stream = streams.openSocketFD();
                                    activeStream[0] = stream;
                                    stream.connect(remote);
                                    if (!stream.finishConnect()) {
                                        throw new IllegalStateException("QUIC stream is not connected");
                                    }
                                    var bytes = "hello world".getBytes(StandardCharsets.UTF_8);
                                    var data = ByteBuffer.wrap(bytes);
                                    while (data.hasRemaining()) {
                                        if (stream.write(data) == 0) {
                                            throw new IllegalStateException("QUIC stream cannot accept the demo payload");
                                        }
                                    }
                                    stream.shutdownOutput();
                                } catch (Exception e) {
                                    loop.nextTick(finalEndpoint::close);
                                    done.completeExceptionally(e);
                                }
                            }
                            if (activeStream[0] != null && !done.isDone()) {
                                tryReadAndFinish(activeStream[0], finalEndpoint, loop, done);
                            }
                        }

                        @Override
                        public void onEstablished(QuicConnection connection) {
                        }

                        @Override
                        public void onClosed(QuicConnection connection) {
                            streams.closed();
                            if (!done.isDone()) {
                                done.completeExceptionally(new IllegalStateException("QUIC connection closed before receiving a response"));
                            }
                        }
                    });
                } catch (Exception e) {
                    if (endpoint != null) {
                        endpoint.close();
                    } else if (config != null) {
                        config.close();
                    }
                    done.completeExceptionally(e);
                }
            });
            done.get(65, TimeUnit.SECONDS);
        } finally {
            eventLoopGroup.close();
        }
    }

    private static void tryReadAndFinish(QuicheSocketFD fd, QuicEndpoint endpoint,
                                         io.vproxy.base.selector.SelectorEventLoop loop,
                                         CompletableFuture<Void> done) {
        if (done.isDone()) {
            return;
        }
        try {
            var buffer = ByteBuffer.allocate(65535);
            int count = fd.read(buffer);
            if (count == 0) {
                return;
            }
            if (count > 0) {
                System.out.println(ByteArray.from(java.util.Arrays.copyOf(buffer.array(), count)).hexDump());
            }
            fd.close();
            loop.nextTick(endpoint::close);
            done.complete(null);
        } catch (Exception e) {
            loop.nextTick(endpoint::close);
            done.completeExceptionally(e);
        }
    }
}
