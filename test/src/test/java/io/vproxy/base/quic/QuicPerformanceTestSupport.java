package io.vproxy.base.quic;

import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.vfd.FDs;
import io.vproxy.vfd.IPPort;

import java.io.IOException;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public final class QuicPerformanceTestSupport {
    private static final int PAYLOAD_SIZE = 2 * 1024 * 1024;

    private QuicPerformanceTestSupport() {
    }

    public static void run(Path directory, FDs fds) throws Exception {
        var handshakes = new ArrayList<Long>();
        for (int i = 0; i < 9; ++i) {
            try (var ignored = new Connection(directory, fds, 0)) {
                handshakes.add(ignored.handshakeNanos);
            }
        }
        printSamples("handshake-nanos", handshakes);
        try (var ignored = new Connection(directory, fds, 1);
             var ignored2 = new Connection(directory, fds, 4)) {
        }
        var single = new ArrayList<Measurement>();
        var multiple = new ArrayList<Measurement>();
        for (int i = 0; i < 3; ++i) {
            try (var connection = new Connection(directory, fds, 1)) {
                single.add(connection.measurement);
            }
        }
        for (int i = 0; i < 3; ++i) {
            try (var connection = new Connection(directory, fds, 4)) {
                multiple.add(connection.measurement);
            }
        }
        printMeasurements("single-stream-2MiB", single);
        printMeasurements("four-streams-2MiB-each", multiple);
    }

    private static void printSamples(String name, List<Long> samples) {
        var sorted = samples.stream().mapToLong(Long::longValue).sorted().toArray();
        long p50 = sorted[(int) Math.ceil(sorted.length * 0.50) - 1];
        long p99 = sorted[(int) Math.ceil(sorted.length * 0.99) - 1];
        System.out.printf(Locale.ROOT,
            "quiche-benchmark %s=%s p50=%.3fms p99=%.3fms%n",
            name, samples, p50 / 1_000_000.0, p99 / 1_000_000.0);
    }

    private static void printMeasurements(String name, List<Measurement> measurements) {
        System.out.printf(Locale.ROOT, "quiche-benchmark %s wall-ms=%s cpu-ms=%s%n", name,
            measurements.stream().map(m -> String.format(Locale.ROOT, "%.3f", m.nanos / 1_000_000.0)).toList(),
            measurements.stream().map(m -> String.format(Locale.ROOT, "%.3f", m.cpuNanos / 1_000_000.0)).toList());
        for (var measurement : measurements) {
            System.out.printf(Locale.ROOT,
                "quiche-benchmark %s throughput=%.3fMiB/s rss-delta=%d direct-buffer-delta=%d " +
                    "poll-count=%d one-poll-max=%.3fms one-poll-total=%.3fms%n",
                name, 2.0 * measurement.streams / (measurement.nanos / 1_000_000_000.0),
                measurement.rssDelta, measurement.directBufferDelta, measurement.pollCount,
                measurement.maxPollNanos / 1_000_000.0, measurement.pollNanos / 1_000_000.0);
        }
    }

    private static final class Connection implements AutoCloseable {
        private final SelectorEventLoop loop;
        private final List<QuicEndpoint> endpoints = new ArrayList<>();
        private final QuicEndpoint server;
        private final QuicEndpoint client;
        private final QuicConnection clientConnection;
        private final QuicConnection serverConnection;
        private final long handshakeNanos;
        private final Measurement measurement;

        Connection(Path directory, FDs fds, int streams) throws Exception {
            loop = SelectorEventLoop.open(fds);
            loop.setBeforePoll(() -> 10);
            try {
                server = QuicNetworkTestSupport.bind(loop, fds, new IPPort("127.0.0.1", 0), directory, true, endpoints);
                client = QuicNetworkTestSupport.bind(loop, fds, new IPPort("127.0.0.1", 0), directory, false, endpoints);
                long started = System.nanoTime();
                clientConnection = client.connect("localhost", server.getLocalAddress());
                drive(() -> clientConnection.isEstablished() && serverConnectionRef != null);
                handshakeNanos = System.nanoTime() - started;
                serverConnection = serverConnectionRef;
                assertNotNull(serverConnection);
                if (streams == 0) {
                    measurement = null;
                    return;
                }
                var payload = new byte[PAYLOAD_SIZE];
                for (int i = 0; i < payload.length; ++i) {
                    payload[i] = (byte) (i * 31 + 7);
                }
                var clientStreams = new ArrayList<Stream>();
                var serverStreams = new ArrayList<Stream>();
                for (int i = 0; i < streams; ++i) {
                    clientStreams.add(new Stream(i * 4L));
                    serverStreams.add(new Stream(i * 4L));
                }
                long rss = rssBytes();
                long direct = directBufferBytes();
                long cpu = processCpuNanos();
                driverPollCount = 0;
                driverPollNanos = 0;
                driverMaxPollNanos = 0;
                long echoStarted = System.nanoTime();
                drive(() -> {
                    for (var stream : clientStreams) {
                        send(clientConnection, stream, payload);
                    }
                    for (var stream : serverStreams) {
                        if (!stream.requestFin) {
                            receive(serverConnection, stream);
                            if (stream.requestFin) {
                                stream.input.flip();
                            }
                        } else {
                            send(serverConnection, stream, stream.input);
                        }
                    }
                    for (var stream : clientStreams) {
                        receive(clientConnection, stream);
                    }
                    return clientStreams.stream().allMatch(s -> s.responseFin);
                });
                long elapsed = System.nanoTime() - echoStarted;
                for (var stream : clientStreams) {
                    assertTrue(stream.requestFin);
                    assertTrue(stream.outputShutdown);
                    assertEquals(PAYLOAD_SIZE, stream.input.position());
                    stream.input.flip();
                    assertEquals(ByteBuffer.wrap(payload), stream.input);
                }
                measurement = new Measurement(elapsed, processCpuNanos() - cpu, rssBytes() - rss,
                    directBufferBytes() - direct, driverPollCount, driverMaxPollNanos, driverPollNanos, streams);
            } catch (Throwable t) {
                close();
                throw t;
            }
        }

        private void send(QuicConnection connection, Stream stream, byte[] payload) {
            if (stream.output == null) {
                stream.output = ByteBuffer.wrap(payload);
            }
            send(connection, stream, stream.output);
        }

        private void send(QuicConnection connection, Stream stream, ByteBuffer output) {
            while (output.hasRemaining() && !stream.outputShutdown) {
                var write = connection.sendStream(stream.id, output, true);
                long result = write.result();
                if (result == -1) {
                    break;
                }
                if (result < 0) {
                    throw new AssertionError("stream send failed: " + write + " on stream " + stream.id +
                        ", streamsLeft=" + connection.peerBidirectionalStreamsLeft() +
                        ", capacity=" + connection.streamCapacity(stream.id) +
                        ", remaining=" + output.remaining() + ", established=" + connection.isEstablished());
                }
                if (result == 0) {
                    break;
                }
            }
            if (!output.hasRemaining()) {
                stream.outputShutdown = true;
                if (connection == clientConnection) {
                    stream.requestFin = true;
                }
            }
        }

        private void receive(QuicConnection connection, Stream stream) {
            if (stream.responseFin && connection == clientConnection || stream.requestFin && connection == serverConnection) {
                return;
            }
            while (connection.readableStream() == stream.id) {
                var result = connection.receiveStream(stream.id, stream.input);
                if (result.result() < 0) {
                    throw new AssertionError("stream receive failed: " + result + " on stream " + stream.id);
                }
                if (result.fin()) {
                    assertEquals(PAYLOAD_SIZE, stream.input.position());
                    if (connection == clientConnection) {
                        stream.responseFin = true;
                    } else {
                        stream.requestFin = true;
                    }
                    break;
                }
                if (result.result() == 0) {
                    break;
                }
            }
        }

        private int driverPollCount;
        private long driverPollNanos;
        private long driverMaxPollNanos;

        private void drive(BooleanSupplier condition) throws IOException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!condition.getAsBoolean()) {
                if (System.nanoTime() >= deadline) {
                    throw new AssertionError("QUIC benchmark did not complete; server failure=" + server.getFailure());
                }
                assertNull(server.getFailure());
                assertNull(client.getFailure());
                long started = System.nanoTime();
                loop.onePoll();
                long elapsed = System.nanoTime() - started;
                ++driverPollCount;
                driverPollNanos += elapsed;
                driverMaxPollNanos = Math.max(driverMaxPollNanos, elapsed);
                var accepted = server.acceptConnection();
                if (accepted != null) {
                    serverConnectionRef = accepted;
                }
            }
        }

        private QuicConnection serverConnectionRef;

        @Override
        public void close() throws Exception {
            for (int i = endpoints.size() - 1; i >= 0; --i) {
                endpoints.get(i).close();
            }
            loop.close();
        }
    }

    private static final class Stream {
        final long id;
        final ByteBuffer input = ByteBuffer.allocateDirect(PAYLOAD_SIZE + 1);
        ByteBuffer output;
        boolean requestFin;
        boolean responseFin;
        boolean outputShutdown;

        Stream(long id) {
            this.id = id;
        }
    }

    private record Measurement(long nanos, long cpuNanos, long rssDelta, long directBufferDelta,
                               int pollCount, long maxPollNanos, long pollNanos, int streams) {
    }

    private static long processCpuNanos() {
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean bean) {
            return bean.getProcessCpuTime();
        }
        return -1;
    }

    private static long directBufferBytes() {
        return ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
            .filter(pool -> pool.getName().equals("direct")).mapToLong(BufferPoolMXBean::getMemoryUsed).sum();
    }

    private static long rssBytes() {
        var status = Path.of("/proc/self/status");
        if (!Files.isRegularFile(status)) {
            return 0;
        }
        try {
            for (var line : Files.readAllLines(status)) {
                if (line.startsWith("VmRSS:")) {
                    return Long.parseLong(line.substring(6).replace("kB", "").trim()) * 1024;
                }
            }
        } catch (IOException | NumberFormatException ignored) {
        }
        return 0;
    }
}
