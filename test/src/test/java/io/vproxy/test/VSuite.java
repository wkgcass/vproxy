package io.vproxy.test;

import io.vproxy.test.cases.*;
import io.vproxy.vproxyx.websocks.uot.*;
import io.vproxy.vswitch.iface.*;
import org.junit.runner.RunWith;
import org.junit.runners.Suite;

@RunWith(Suite.class)
@Suite.SuiteClasses({
    BeforeAll.class,

    TestTcpLB.class,
    TestIpParser.class,
    TestNetMask.class,
    TestTimer.class,
    TestResolver.class,
    TestSocks5.class,
    TestConnectClient.class,
    TestSSL.class,
    TestCertKey.class,
    TestProtocols.class,
    TestHttp1Processor.class,
    TestHttp2Decoder.class,
    TestHealthCheck.class,
    TestPacket.class,
    TestPcap.class,
    TestRouteTable.class,
    TestTCP.class,
    TestTcpReset.class,
    TestRingBufferHandlerLifecycle.class,
    TestPerformanceRegressions.class,
    TestDatagramDeferredConfig.class,
    TestQuicheTransport.class,
    TestQuicheHttp3.class,
    TestQuicheWebSocks.class,
    TestQuicheNexus.class,
    TestQuichePoc.class,
    TestDirectBufferCacheLifecycle.class,
    TestConnectionReadBackpressure.class,
    TestHttpParserLimits.class,
    TestHttpErrorLifecycle.class,
    TestWebSocketUpgradeHeaders.class,
    TestHttpServer.class,
    TestHttpClient.class,
    TestNetServerClient.class,
    TestPrometheus.class,
    TestPromise.class,
    TestUtilities.class,
    TestByteArrayBuilder.class,
    TestSwitch.class,
    TestWebTransportUnit.class,
    TestWebTransportVSwitch.class,
    TestXdpPacketCopy.class,
    TestGatewayReadiness.class,
    TestFlowParser.class,
    TestFlowGen.class,
    TestVPWSAgentConfig.class,
    TestH2StreamedEcho.class,
    TestArqStreamedLifecycle.class,
    TestDirectRelayAllocation.class,
    TestRelayConnectLifecycle.class,
    TestAgentConnectLifecycle.class,
    TestConnectionPoolLifecycle.class,
    TestAutoProxy.class,
    TestUtils.class,
    TestCommand.class,
    TestIssues.class,

    AfterAll.class
})
public class VSuite {
}
