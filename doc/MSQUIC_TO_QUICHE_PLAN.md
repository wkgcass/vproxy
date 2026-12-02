# 从 MsQuic 迁移到 quiche

建议由 **vproxy 持有 UDP 端口、线程和定时器，quiche 持有每条 QUIC 连接的协议状态**。每个端点绑定一个由 `VProxyThread` 驱动的 `SelectorEventLoop`。vpws 继续从 `NetEventLoop` 使用可读写的虚拟流 FD。标准 HTTP/3 作为 `base` 的独立会话 API 交付，可供后续模块直接调用。

本方案基于 vproxy 提交 `7f133d42`，以 Cloudflare quiche **0.30.1** 的公开 C ABI 为设计基线。上游把网络 I/O 和定时调度交给调用方。“零系统调用”的验收范围应定为 **协议引擎不自行打开网络 socket、收发 UDP、轮询或创建网络 worker**。系统时钟、TLS 熵源、加载动态库、读取证书以及 vproxy 的宿主网络 FD 仍可能访问操作系统。使用虚拟 DatagramFD 时，QUIC 包可以完全留在 vproxy 网络栈中。[quiche 的 I/O 模型](https://docs.quic.tech/quiche/) · [固定版本 C 头文件](https://github.com/cloudflare/quiche/blob/0.30.1/quiche/include/quiche.h)

## 1. 现有代码决定了哪些兼容边界

| 入口 | 当前行为 | 迁移动作 |
| --- | --- | --- |
| [EventLoopGroup](../base/src/main/java/io/vproxy/base/component/elgroup/EventLoopGroup.java)、[MsQuicModUpcallImpl](../base/src/main/java/io/vproxy/msquic/MsQuicModUpcallImpl.java) | registration 创建 worker，回调把原生事件队列接到 selector 的 before/after poll。初始化限制 POSIX/Windows FD 实现。 | 改走普通 `EventLoopGroup.add` 和 `EventLoopWrapper.loop`。端点只依赖可注册的 DatagramFD。 |
| [QuicFDs 及虚拟 FD](../base/src/main/java/io/vproxy/base/selector/wrap/quic) | 客户端按目标 `IPPort` 缓存连接，每次 `openSocketFD/connect` 打开一条流。listener 将多条连接上的入站流汇入一个 accept 队列。另有“单条连接作为流 listener”的 `QuicServerSocketFD`。 | 保留这两种 accept 语义，替换连接缓存和流实现。公开的 registration、configuration、stream 指针及相关构造器需要做源代码级迁移。 |
| [WebSocksQuicHelper](../extended/src/main/java/io/vproxy/vproxyx/websocks/WebSocksQuicHelper.java)、[Agent connector](../extended/src/main/java/io/vproxy/vproxyx/websocks/WebSocksProxyAgentConnectorProvider.java)、[Server](../extended/src/main/java/io/vproxy/vproxyx/WebSocksProxyServer.java) | ALPN 是 `h3`，流内运行现有 WebSocks Upgrade、认证及代理握手。Server 通过 `noSSLConnGen.apply(true)` 标记传输已加密。 | 优先保持线上协议及配置可用。标准 H3 与此监听地址分开，见第 5 节。 |
| [ProxyNexus](../extended/src/main/java/io/vproxy/vproxyx/ProxyNexus.java)、[nexus 包](../extended/src/main/java/io/vproxy/vproxyx/nexus) | 直接操作 listener、connection、stream 和证书，使用 `proxy-nexus` ALPN、双向认证、控制流优先级、断线重连及可选本地源端口。 | 暴露连接级 Java API，供 Nexus 打开和接收流。只重写 vpws 的 FD 包装仍会留下生产依赖。 |
| [QuicPoc、QuicGateway、QuicGatewayPoc](../test/src/test/java/io/vproxy/poc) | 客户端 POC 直接调原生 API，gateway 为每条已接受的连接创建一个能 accept 流的 ServerSock。 | 用新 API 改写 POC，保留逐连接代理的能力。对外行为另以自动化用例验收。 |

## 2. 项目结构与原生边界

沿用现有 `:base`、`:pni-template`、`:extended`、`:test` 的依赖方向。下表中的新包和类名均为建议命名。

| 建议位置 | 职责 |
| --- | --- |
| `submodules/quiche/` | 上游源码与同版本 `quiche/include/quiche.h`，用 gitlink 锁定提交。 |
| `pni-template/src/main/java/io/vproxy/quiche/`、`base/src/main/c/quiche/` | PNI 模板及薄 C 封装。封装平台地址、时间、header 遍历和错误码。C 层只做 ABI 转换。 |
| `base/src/main/{generated,c-generated,generated-graal,c-generated-graal}/` | 沿用两套 PNI 生成目标，更新生成的 `NativeAccessGraalFeature`。模板和 shim 是修改入口。 |
| `base/src/main/java/io/vproxy/base/quic/` | `QuicEndpoint` 持有 UDP FD 和 CID 表。`QuicConnection` 提供建流、入站流、连接关闭和 DATAGRAM。`QuicConfig` 描述 ALPN、证书和传输限制。native handle 对调用者不可见。 |
| `base/src/main/java/io/vproxy/base/selector/wrap/quic/` | `QuicFDs` 及现有四种 FD 的适配层。复用 `AbstractBaseVirtualSocketFD`、`AbstractBaseVirtualServerSocketFD`、delegate 及虚拟 selector 的就绪通知。 |
| `base/src/main/java/io/vproxy/base/quic/h3/` | `H3Session`、请求流、请求关联的 DATAGRAM。客户端和服务端均可独立创建，依赖 QUIC 层。 |
| `extended/.../websocks/`、`extended/.../nexus/`、`test/src/test/java/` | 业务配置与接线、互通测试、故障注入及 POC。HTTP/3 的测试端点放在 test。 |

**复用仓库已有的 panama-native-interface。** 根 `build.gradle` 已引入 JDK 22 的 `pni-exec-jdk22`、`pni-api-jdk22` 及 Graal 变体，版本为 `22.0.0.20`。建议生成 FFM downcall，调用一个静态链接 quiche 的 `vpquiche` 动态库。该库用固定宽度字段传递地址族、地址字节、端口、IPv6 scope、长度与相对延迟，内部用目标平台头文件构造 sockaddr。这样 Java 无需假定 Windows 的 `long`、Darwin 的 sockaddr 或 Linux 的 timespec 布局。协议与 TLS 调用使用普通 downcall，避免把耗时握手标记为 critical。禁止 JNI 方法、JNIEnv 和原生线程回调 Java。

最小绑定面按使用者实现并测试。

| 使用者 | 关键 C API 与责任 |
| --- | --- |
| 配置与建连 | `quiche_version`、`quiche_config_new/free`、设置 ALPN/流控/TLS/DATAGRAM、`quiche_header_info`、`quiche_version_is_supported`、`quiche_negotiate_version`、`quiche_retry`、`quiche_connect/accept`。ALPN 按长度前缀字节串编码。 |
| 网络循环 | `quiche_conn_recv/send`、`quiche_conn_timeout_as_nanos/on_timeout`、连接和路径状态、CID 注册与退役、`quiche_conn_close/free`。区分每个调用的 DONE、流级异常、包丢弃和连接终止。 |
| 流 | `quiche_conn_readable/writable`、`quiche_conn_stream_recv/send/capacity/shutdown/priority`、对端开流额度。绑定 FIN、RESET/STOP 的应用错误码与 iterator 的释放。 |
| H3 与 DATAGRAM | `quiche_h3_conn_new_with_transport/poll`、事件释放、请求/响应头和 body、GOAWAY、`quiche_h3_dgram_enabled_by_peer` 及 `quiche_conn_dgram_*`。头部遍历在 shim 内同步复制到有大小上限的调用方缓冲，避免长期保存回调或 Rust 借出的指针。 |

原生对象生命周期与库加载约束：
- **配置隔离**：原生配置在发布给端点前完成证书加载，每个 owner 持有独立配置实例。
- **内存与释放**：以 `AutoCloseable` 管理 native 对象；临时 out 参数与地址使用调用内的 confined arena，端点复用直接包缓冲。迭代器、H3 event、对端证书、协商 ALPN 的借用数据必须在下次推进或 free 前消费或复制。失败路径按分配逆序释放。
- **延迟加载**：库加载器校验 shim ABI 和 quiche 版本，延迟到首次启用 QUIC；纯 TCP 启动不依赖原生包。[仓库 PNI 配置](../build.gradle) · [quiche C ABI](https://github.com/cloudflare/quiche/blob/0.30.1/quiche/include/quiche.h)

## 3. SelectorEventLoop 如何驱动传输

`SelectorEventLoop.add` 可对任意 FD 注册 `Handler`，还能修改读写兴趣、调度 timer 和执行 `nextTick`。`NetEventLoop` 已经在这个 selector 上为 `Connection/ServerSock` 提供 RingBuffer、连接超时与代理回调。UDP 层需要保留每个包的边界、源地址、本地目的地址和发送时间，因此直接注册 `Handler<DatagramFD>`。vpws 和 Nexus 的流仍由同一个 selector 上的 NetEventLoop 消费。[SelectorEventLoop](../base/src/main/java/io/vproxy/base/selector/SelectorEventLoop.java) · [NetEventLoop](../base/src/main/java/io/vproxy/base/connection/NetEventLoop.java) · [EventLoopWrapper](../base/src/main/java/io/vproxy/base/component/elgroup/EventLoopWrapper.java)

### 线程和 UDP 地址

- **端点初始化与关闭**：创建端点时显式传入 owner 和底层 `FDs` 或已绑定的 `DatagramFD`，明确关停时谁负责 close。必须使用底层 provider 的 `openDatagramFD()`，避免调用流适配器 `QuicFDs.openDatagramFD()`。先绑定、设为非阻塞并完成注册，再向调用方报告监听成功；初始化任一步失败，撤销已完成的步骤。
- **单线程所有权（owner）**：owner 是普通 `EventLoopWrapper.loop()` 用 `VProxyThread.create` 启动的线程。一个 UDP FD 只注册到一个 selector；CID 表、连接、H3 和 timer 均在 owner 上变更。外部命令用 `runOnLoop` 投递，缓冲随命令移交或复制。一次驱动中的应用回调只排队，使用 `nextTick` 合并后续推进，避免同步重入 FFM。
- **首版单端口单 owner 模型**：一个服务监听端口由一个 owner 收包、计算协议并处理对应虚拟流。vpws 该 listener 的 accept loop 和 handle loop 均固定到此 owner；客户端按业务 loop 建端点/复用连接。多监听地址可显式分配到不同 loop。这限制了单监听端口的并行度，但消除了首次迁移对跨线程虚拟 FD 和 `SO_REUSEPORT` 的依赖。若后续基准要求多核扩展，再按 CID 分发到固定 owner，并由 UDP 所属 loop 发送。
- **UDP 地址与缓冲**：`DatagramFD.receive(ByteBuffer)` 只给对端地址，`send(ByteBuffer, IPPort)` 只指定对端。绑定具体地址时用 FD 的实际本地地址/端口填写 `quiche_recv_info.to`，按 `send_info.from/to` 选择对应 FD。客户端按路由选择可用本地 IP（虚拟网络由其 provider 选），验证端口 0 绑定后取回实际端口（Windows 当前缓存传给 bind 的地址，需补实际端口回读）。缓冲大小按可接收的完整 UDP 报文配置，另行校验 QUIC 长度，避免截断或 Windows 因接收缓冲过小持续返回 null。
- **通配监听（发布条件）**：保留 vpws 的通配监听是发布条件，禁止将 `0.0.0.0` 或 `::` 当作实际收包目的地址。
  - POSIX / Windows：在 `DatagramFD` 层增加可选的本地目的地址接收和指定源地址发送能力，由 provider 实现 packet-info；现有方法继续可用。
  - 无 packet-info 能力的 JDK provider：将通配监听映射到逐本地地址绑定的 FD，统一端口和 CID 表，跟踪地址增删、处理双栈重复及绑定失败；端口 0 先绑定一项，再用分配的端口绑定其余项。
  - VSwitch：`bind` 已拒绝 any 地址，按虚拟网络的具体 IP 绑定。不能正确表达路径时，返回可诊断的绑定错误。[DatagramFD 契约](../base/src/main/java/io/vproxy/vfd/AbstractDatagramFD.java) · [Windows 实现](../base/src/main/java/io/vproxy/vfd/windows/WindowsDatagramFD.java) · [虚拟交换机实现](../core/src/main/java/io/vproxy/vswitch/stack/fd/VSwitchDatagramFD.java)

### 每次推进的顺序

1. **收包与路由**：readable 时逐报文读到 `receive == null` 或本轮预算用尽。
   - **CID 解析与匹配**：由 `quiche_header_info` 解析 DCID；本地签发固定长度 CID 以解析短头。已知 CID 找到原连接，地址变化仍交由同一连接做路径验证。
   - **建连、版本协商与 Retry**：服务端只为有效 Initial 创建状态，对符合条件的不支持版本回复版本协商。建议首版采用 Retry：生成有完整性保护、绑定客户端地址、有效期、原始 DCID 与 Retry SCID 的 token；验证后把 Retry SCID 作本地 SCID，原始 DCID 作 `quiche_accept` 的 ODCID，然后将该 Initial 喂给新连接。重复 Initial 复用连接。
   - **防滥用与表维护**：限制未验证请求的应答大小、速率及半开连接数。管理所有有效本地 SCID 的路由，签发/退役/关闭同步更新表。客户端创建连接后立即驱动首次发包。
2. **推进连接和应用**：对每个收到的 UDP payload 调 `quiche_conn_recv`，传真实 from/to。只有握手成功、ALPN 和应用要求的身份校验完成，才发布连接。
   - 原始 QUIC 模式：通知就绪流并取 DATAGRAM。
   - H3 模式：由 H3 独占流解析并读取请求关联的 DATAGRAM。
   - 触发 flush：应用写流、发送 DATAGRAM、消费缓冲释放流控额度、关闭、timeout 都要触发后续 flush。
3. **发包与背压**：在公平预算内循环 `quiche_conn_send` 至 DONE。
   - 每个正长度结果连同 from/to 和 pacing 截止时间作为完整 UDP 报文交给 `DatagramFD`。
   - **背压与短写**：若 `send` 返回 0，保留**同一份已生成的密文**，等 FD writable 再尝试发送。UDP 短写作为端点 I/O 异常处理，不得把余下字节另发一包。仅在 FD 被阻塞时订阅 writable，排空即撤销。
   - **队列与轮转**：pacing 等待走 timer。限制待发密文的包数/字节数，达到上限先停取 `conn_send`；各连接轮转，预算用尽后排下一轮。释放/复用缓冲前确认 provider 已消费或复制。
4. **超时与 pacing**：每次状态变化后重算 `quiche_conn_timeout_as_nanos`（`UINT64_MAX` 表示无 timer，0 表示已到期）。
   - 每端点维护下一批协议超时与待发包的最早期限，一个可取消的 `TimerEvent` 唤醒 owner。按单调时钟复核，协议超时才调 `quiche_conn_on_timeout`，随后再 flush。
   - selector 的 `delay(int)` 以毫秒计，对正延迟向上取整并限幅，过期用一次合并的 `nextTick`；代次号屏蔽旧 timer。
   - **平台差异**：Linux 的 `send_info.at` 在 shim 内按同一原生单调时钟换算相对延迟，禁止直接与 Java 时间戳相减。0.30.1 的 macOS/Windows FFI 将 `at` 填零，首版在这些平台显式关闭 quiche pacing 并限制每轮突发包数，记录吞吐和抖动。[固定版本的时间转换](https://github.com/cloudflare/quiche/blob/0.30.1/quiche/src/ffi.rs)
5. **关停**：拒绝新请求并移出可复用连接池，已有连接执行 close、flush 和 draining，继续按需保留 CID 和定时器，直到 `quiche_conn_is_closed` 或端点强制关闭期限。
   - 以连接实例身份删除缓存项，避免旧关闭回调移除新连接。
   - 在 owner 上依次清除：挂起操作 → 虚拟 FD → H3 event/session → QUIC handle → timer/CID 表 → UDP 注册，最后关闭自有 FD、配置及 arena。
   - loop 停止前执行端点关停；删除失败、注册途中关闭和重复 close 均需可收敛。

## 4. 让 QUIC 流继续表现为 vproxy FD

| 操作 | 对外行为与实现要点 |
| --- | --- |
| `connect/finishConnect` | `QuicDelegateSocketFD` 按 owner、远端、本地绑定、SNI/身份、ALPN、TLS 配置复用连接。同一 key 在握手期间合并请求；握手完成且对端双向流额度可用时分配本端合法 stream ID（客户端从 0、服务端从 1，每次加 4）。唤醒 connect/writable。等待者取消、握手超时、连接关闭都只完成一次。 |
| `accept` | 首次观察到对端双向流的可读数据或 FIN 时创建虚拟 FD，入队一次。listener 的 accept 队列非空即可读，空队列返回 null。普通 vpws listener 汇集流；Nexus 和 gateway 先接受连接，再接收该连接内的流。 |
| `read/write` | 用 stream recv/send 的实际字节数移动 ByteBuffer position。流控受限或本轮无数据返回 0；数据和 FIN 同到时先交付数据，读尽后返回 -1。发送方只观察“quiche 已接受的字节”。当连接或流额度恢复时重新置 writable，消除持续空唤醒。保存 stream ID 和错误码，流 reset/stop 按方向通知，不连带关闭兄弟流。 |
| `shutdownOutput/close` | 已接收的写入按顺序提交后发送 FIN，包括零字节 FIN；阻塞时保留待提交状态。半关闭后继续读取。主动中止分别使用 stream shutdown 的读/写方向。异常、EOF 和连接关闭唤醒等待中的虚拟 FD，清理 delegate 与 selector 兴趣。 |

传输参数必须显式指定，包括连接窗口、双向流两端窗口、单向流窗口、双/单向流额度、最大 UDP payload 和 idle timeout：
- **兼容基线**：现有 helper 使用 90 秒 idle timeout（Nexus 为 120 秒）；旧 `MsQuicUtils.newSettings` 还设置 BBR、32767 个双/单向流上限和服务端 resumption/0-RTT。
- **首版策略**：以原 idle timeout 为兼容值，窗口与流数按内存预算测试，拥塞控制记录算法及基准结果。首版业务数据在 1-RTT 后放行，重连采用完整握手，避免代理认证和非幂等请求被早期数据重放；重连延迟另行单列评估。

## 5. 迁移 vpws 与 ProxyNexus

**vpws 升级顺序。** 保留 `websocks:quic://`、`agent.quic.enabled/cacerts`、现有校验开关、服务端 `quic [quic-listen ...] certpem ... keypem ...` 及现有配置互斥检查。首版保持 vpws 专用 UDP 监听的历史 ALPN `h3`，在该监听上只启用原始 WebSocks 流。真正的 HTTP/3 使用另一个 UDP 端点并协商标准 `h3`。两者不可在同一套地址和 ALPN 上靠首包内容猜测。未来若需同端口，先让两端支持 vpws 私有 ALPN（建议 `vpws/1`），等旧端退出，再把该端口的 `h3` 分配给 HTTP/3。

- **vpws Agent**：改用已有的普通 worker 创建循环，遵守现有 worker 数设置。重写 `WebSocksQuicHelper` 生成客户端/服务端配置。在 `ConfigProcessor`、`SharedData` 和 `CommonProcess.makeRawConnection(loop,...)` 中按实际业务 loop 获取 `QuicFDs`；保留现有 connector、RingBuffer、Upgrade/认证和 QUIC 不走空闲 WebSocks 连接池的逻辑。传入配置中的原始 hostname 作为 SNI 与证书校验身份，把解析的 IP 仅作传输地址；IP 字面量按 IP SAN 校验。系统信任根与指定 CA 的行为需要在各发布平台实测，缺失信任根时报告配置错误。
- **vpws Server**：保留 PEM 链文件顺序、私钥和 UDP 端口（默认同 TCP 端口）。由实际端点 bind 报告冲突，移除使用默认 provider 的 `ServerSock.checkBindUDP` 预探测。保留 `ServerSock.create(..., quicFDs)` 的流监听入口。将 QUIC listener 的 owner 随 server 一起保存，替换当前对该 listener 使用 `worker.next()` 分配 accept/handle 的逻辑；保持已经加密的连接分支。旧 Agent ↔ 新 Server、新 Agent ↔ 旧 Server 均以真实代理请求验收。
- **ProxyNexus**：`ProxyNexus/NexusContext` 使用同 loop 的客户端和服务端端点替换 registration/configuration。`NexusPeer` 保留指定本地 UDP 端口与 5 秒重连、连接身份比对及旧连接清理。`NexusQuicListenerCallback` 替换为 owner 上的连接事件。`StreamHandlers.kt` 从流取得所属 Java 连接并创建双向流。`NexusUtils` 用 `quiche_conn_stream_priority` 将控制流设为高于代理流的 urgency，显式保留双方发起控制流的顺序和 10 秒控制流超时。
- **Nexus 双向认证（单独验收）**：客户端加载自己的 PEM 链/私钥和验证根；服务端设置验证根并验证对端证书。0.30.1 的 `verify_peer(true)` 在服务端仍允许客户端不提供证书，故还须在握手完成时检查 `quiche_conn_peer_cert` 非空，缺证书立即关闭；在此之前禁止创建 peer、流或交付应用数据。若须在 TLS 握手层直接拒绝匿名客户端，用 shim 配置同一 BoringSSL 后端的强制客户端证书模式，并验证所有权。未带证书、错误 CA、有效证书三种情况均要覆盖。[quiche 的服务器证书验证语义](https://github.com/cloudflare/quiche/blob/0.30.1/quiche/src/lib.rs)

## 6. 标准 HTTP/3 与不重传 DATAGRAM

**HTTP/3 API。** 为 H3 端点设置标准 ALPN、非零流控和至少三个对端可开的单向流名额，容纳控制流和 QPACK。握手验证后通过 `quiche_h3_conn_new_with_transport` 建会话，只有 H3 层读写其协议流。对外提供发请求/响应头、增量 body、FIN、reset、GOAWAY 和请求完成事件。每次收包或恢复应用读取后 poll 至 H3 DONE 或预算上限，对 HEADERS 复制后释放 event，对 DATA 调 `quiche_h3_recv_body` 排至 DONE；应用背压时记住流并主动恢复读取。处理 FINISHED、RESET、GOAWAY、PRIORITY_UPDATE。写头阻塞和 body 部分写均保存进度，恢复时继续，避免重复发头。用独立 H3 客户端与服务端测试夹具交付此能力。[H3 C API](https://github.com/cloudflare/quiche/blob/0.30.1/quiche/include/quiche.h) · [RFC 9114](https://www.rfc-editor.org/rfc/rfc9114.html)

| 契约 | 原始 QUIC DATAGRAM | HTTP/3 Datagram |
| --- | --- | --- |
| 调用与归属 | `QuicConnection.trySendDatagram(payload)` 和按包接收的事件；一条消息对应一个 DATAGRAM。 | `H3Session.trySendDatagram(requestId, payload)` 和该请求上的接收事件。H3 会话独占 transport DATAGRAM 消费者，避免队列被两层竞争读取。 |
| 能力协商 | 双端按需调用 `quiche_config_enable_dgram` 设置有界收发队列；发送前据对端 transport parameter 与 `quiche_conn_dgram_max_writable_len` 判断可用性和当前上限。 | 创建 H3 前开启 transport DATAGRAM，0.30.1 据此生成本地 H3_DATAGRAM setting。双方均已发送/收到值 1，且 `quiche_h3_dgram_enabled_by_peer(h3, conn)` 成立后发送。请求必须明确定义 DATAGRAM 语义且发送侧仍开放。扩展 CONNECT 另行协商。 |
| 编码与分发 | `quiche_conn_dgram_send/recv`；`recv_front_len` 探测单个包长度，保留空 payload 的消息边界。 | 在 transport payload 前加 QUIC varint 编码的 Quarter Stream ID（客户端发起的双向请求流 ID 除以 4）。可用负载上限扣除该前缀。扩展自己的 Context ID 属于扩展 payload。0.30.1 的 H3 poll 没有 DATAGRAM event；用 transport 接收后校验前缀并按请求分发。 |
| 流量和错误 | 返回“已入队 / 暂阻塞 / 超长 / 未协商 / 已关闭”等明确结果。检查队列包数并限制字节数，不分片、不走 stream，不在应用层重传。quiche 负责拥塞控制；本地入队成功不等于对端收到。 | 收到已关闭接收侧或尚未创建请求的包直接丢弃，避免无限缓存。前缀截断或 Quarter Stream ID 超过合法上限按 H3_DATAGRAM_ERROR 关闭连接；已知请求没有 DATAGRAM 语义则以该错误中止请求。仅使用不可靠传输，不回退到可靠 Capsule。 |

连接级与请求级 API 都允许丢失和乱序，队列满时通知调用方或按事先声明的接收策略丢包，并分别统计未协商、超长、队列溢出和实际收发。下层 UDP 发送暂阻塞时暂存尚未交给 UDP 的密文，与丢包后的协议重传有不同的生命周期。[RFC 9221](https://www.rfc-editor.org/rfc/rfc9221.html) · [RFC 9297 §2](https://www.rfc-editor.org/rfc/rfc9297.html#section-2) · [quiche H3 设置实现](https://github.com/cloudflare/quiche/blob/0.30.1/quiche/src/h3/mod.rs)

## 7. 构建、打包和删除旧依赖

1. **固定源码和工具链。** 将 `submodules/quiche` 固定在 `7ccccc7b7f4bd4ec6bc70219fdbe491024f5cb0b`（0.30.1）。保留 JDK 22；该 crate 的最低 Rust 版本为 1.88，构建镜像固定一个已验证的具体 Rust 版本，同时提供 C/C++、CMake、Clang/libclang 和目标平台 SDK。选默认 BoringSSL 后端和 `ffi` feature，只构建 `quiche` 包。该 tag 根目录没有受版本控制的 Cargo.lock，首次在固定 gitlink 的 workspace 解析并评审依赖，把 lockfile 纳入 vproxy 的构建输入，构建脚本复制到暂存的 workspace 根。之后在该目录执行 `cargo build --locked --release -p quiche --features ffi`。按目标隔离输出，收录 quiche 与 TLS 依赖许可证。[上游发布](https://github.com/cloudflare/quiche/releases/tag/0.30.1) · [Cargo 配置](https://github.com/cloudflare/quiche/blob/0.30.1/quiche/Cargo.toml)
2. **生成与链接。** 根 `build.gradle` 将 quiche 模板加入 PNI filter；用 `:pni-template:pniGenerate` 和 `:pni-template:pniGenerateGraal` 更新两套 Java/C 输出。构建 shim 时只选对应模式的 generated C，包含同一 gitlink 的头文件，链接 Rust staticlib 和目标所需系统库。Linux/macOS 输出 `libvpquiche`，Windows 输出 `vpquiche.dll`（显式导出 PNI 入口）。Windows Rust、BoringSSL 和 shim 统一使用 MSVC 目标/CRT，Git Bash 作命令入口。构建探针核对 ABI 版本、符号、地址往返、负返回值及 64 位 stream ID；开发库路径和包内加载都要测。沿用 `Utils.loadDynamicLibrary("vpquiche")` 及 PNI 的依赖加载顺序。
3. **对齐 Java 发布物。** 在 `settings.gradle` 和根 `build.gradle` 中移除 `msquic-dummy` 的 include、发布列表和 `:lib/:all` 依赖，删除 dummy 工程。去掉外部 msquic-java template、Java/Graal sourceSets、`msquicGenPath`、旧 filter、`runNative/QuicPoc` 的库路径。修改 `base/src/main/java/module-info.java` 的导出，只公开新的 Java QUIC/H3 API 和使用中的 FD API。更新 `all/.../GraalFeature.java` 的 Feature 与动态资源名，验证 `GenerateModuleInfo`、shadow jar、jlink、native-image 各自的 module graph。classpath 运行沿用 `--enable-native-access=ALL-UNNAMED`，模块路径启动时对实际发起 FFM 调用的模块授予 native access。对依赖旧 Java 导出或 Maven dummy 坐标的下游发布迁移说明。
4. **对齐 native 发布物。** 重写 Makefile 的 `quic/quic-linux/quic-all`、Docker 交叉构建、`native/native-no-docker`、clean 和 jar-with-lib 装包清单。保持 `make quic` 为开发入口，明确依赖 libpni、绑定生成和 shim。按现有加载约定打包 `io/vproxy/libvpquiche-<arch>.so`、`.dylib` 和 `io/vproxy/vpquiche-<arch>.dll`。对现有 Linux/macOS 的 x86_64/aarch64 及 Windows x64 分别产出并实际加载，未验证的组合单独标注。更新 `.github/workflows/ci.yaml` 调用的 `misc/run-tests-in-docker.sh`（当前只构建 vfdposix）、编译镜像及 TeamCity 的 native 制品收集，防止拾取旧目录中的库。
5. **清理源和生成物。** `.gitmodules` 中的 `msquic-java` 是子模块；`submodules/msquic` 则是由 `misc/init.sh` 另行克隆的 `2.4.5-modified`。前者移除 gitlink，后者移除下载/替换/清理脚本与 `.gitignore` 专项规则。删除旧的 `base/src/main/java/io/vproxy/msquic`、`pni-template/.../msquic`、`io_vproxy_msquic_MsQuic.c` 和旧构建脚本内容。按文件清除四棵 generated 树中的旧绑定，并在干净编译目录重新生成公共 Feature。保留 vfd、xdp 和 fubuki 的生成物。
6. **清理 selector 适配。** 删除 `EventLoopGroup.getMsquicRegistration()`、特殊构造器及 `EventLoopGroupHolder` 初始化分支。旧配置键 `vproxy/event-loop-group-use-msquic` 若为 true，读配置时明确提示替换为普通 group 加显式指定的 worker loops；不得静默产生零 worker 的组。新配置不再序列化该键。同时审计 `IEventLoopGroup` 的外部 epfd 入口、before/after poll、`FDSelector.getFiredExtra*`、POSIX AE 和 Windows IOCP 的额外事件结构，先核对其他调用者再删专用路径。**libae 本身也有旧耦合**：更新 `submodules/libae` 的固定提交，移除 `src/msquic_userdata.h` 和 epoll/kqueue 的旧 userdata 分支，保留 vproxy 所需的其他改动；同步核对 Windows PNI 模板的对应布局。
7. **检查最终发行包。** 在全新 checkout 中拉取依赖、生成、编译和打包。扫描 tracked 运行时代码/脚本、子模块与 jar/jlink/native 资源，检查平台动态依赖（`ldd`、`otool -L`、`dumpbin /dependents`），确保不会加载或分发 `msquic`、`msquic-java` 或 legacy worker 符号。迁移说明和配置诊断可保留历史名称。Netty adaptor 的 native QUIC 是外部测试依赖，核验它的依赖范围，不把它引入生产作 JNI 后端。更新示例配置中的平台说明与 native 库错误提示。[Makefile](../Makefile) · [初始化脚本](../misc/init.sh) · [CI 测试入口](../misc/run-tests-in-docker.sh)

## 8. 分批交付与验证

| 批次 | 实施内容 | 合入或切换条件 |
| --- | --- | --- |
| A　先建立基线 | 记录当前 vpws 和 Nexus 的握手、流数、证书、半关闭、重连、吞吐和内存，保存已发布的旧二进制作为互通对端。加入新 PNI 绑定、native 构建和加载探针。 | 各目标平台能调用版本函数、创建/释放配置；新库缺失时普通 TCP 正常启动，显式启用 QUIC 有清晰错误。 |
| B　交付原始 QUIC | 端点、CID、timer、UDP 背压、基本流、双向 QUIC DATAGRAM；先用注入的内存 FD，再进真实网络和 VSwitch。 | 一对端点可完成握手、多流双向传输、DATAGRAM 丢包及优雅/强制关闭。所有 native 操作命中预期 owner。 |
| C　替换调用方 | 切换 vpws Agent/Server、Nexus、三个 POC 及应用 event-loop 配置。 | 新旧 vpws 双向互通，Nexus 双向证书/控制/转发通过，非 QUIC 路径及通配地址回归通过。 |
| D　交付独立 H3 | 请求/响应 API、H3 控制流、流背压、请求级 DATAGRAM；可与 C 在 B 的连接 API 上独立开发。 | 标准 H3 实现与本项目双向互通，多个请求共用连接且 DATAGRAM 投递到正确请求。 |
| E　移除旧后端 | 删除旧依赖、特殊事件循环、构建/发布残留并更新文档。 | 在没有旧子模块、缓存库或旧 jar 的环境完成全量测试和制品验收。生产制品只含 quiche 后端；滚动升级遇到阻断时回退上一发行包。 |

### 自动化测试矩阵

| 范围 | 场景与可观察结果 |
| --- | --- |
| UDP 和时钟 | 给两个真实 quiche 连接注入成对内存 DatagramFD，按包记录/延迟/乱序/丢弃，模拟 send 返回 0、writable 恢复和单轮预算耗尽。验证密文原样发送一次、无短写拼接、无 busy loop、旧 timer 不触碰已释放 handle。调度器的时间计算可用假时钟单测；原生 PTO 用真实单调时间和有界等待，丢弃首个 Initial 后让 timer 单独推动握手。 |
| CID 与地址 | 两个以上客户端共用一个端口，交错 Initial、Retry、重复 Initial、短头和 CID 退役；端口重绑定后的路径由同一连接验证。对无效 token、未知 CID、无效包只观察规定的丢弃/关闭。分别跑 IPv4、IPv6、通配监听接收发往两个本地地址的数据并从正确 IP 回包、客户端端口 0 和 Nexus 固定端口。 |
| 流与虚拟 selector | 单连接多次 `connect/accept`，一次握手、多条独立流。压低窗口/流额度制造部分写和延后可写，测试首次 FIN 无数据、数据后 FIN、半关闭后反向响应、RESET/STOP、握手取消、旧连接关闭与同 key 重连。断言 position、EOF/异常、accept 次数、就绪撤销及兄弟流完整性。 |
| vpws / Nexus | 新↔新、旧 Agent→新 Server、新 Agent→旧 Server，通过本地 SOCKS5 发起到受控 echo/HTTP 后端的真实请求；覆盖 Upgrade、认证拒绝、域名/SNI、默认及自定义 CA、错误名称、并发流、重启重连和独立 quic-listen。Nexus 跑两个节点双向控制流、代理流、断线恢复、源端口、缺证书/错 CA/正确证书。并行跑 TCP/WebSocks、KCP 现有回归。 |
| QUIC DATAGRAM | 原始连接双向发送有 ID 的消息和空消息，测刚好达到上限、超一字节、队列满、对端关闭 DATAGRAM。握手后隔离一个只携带测试 DATAGRAM 的出站数据包并丢弃，确认后续 ID 可达，在多次 PTO 与后续流量后丢失 ID 仍未交付；同条件丢失的可靠流数据最终完整抵达。可通过测试端帧日志确认确实丢了目标包。 |
| 标准 H3 | 独立 H3 客户端对测试服务端、测试客户端对独立 H3 服务端各跑一次请求和响应（例如支持 HTTP/3 的 curl 作客户端）。覆盖并发请求、headers/body、部分写、GOAWAY、取消和错误 ALPN。普通 HTTP GET/POST 只测 HTTP 消息。 |
| H3 Datagram | 与支持 RFC 9297 的对端在两个显式支持 DATAGRAM 的请求上双向交换（可用 CONNECT-UDP 测试对端/夹具，Context ID 由夹具处理）。使用不同 varint 长度的请求标识；注入丢失和乱序，断言不串请求、不重传。覆盖仅 transport 开启、H3 settings 尚未到达、已关闭请求、无语义请求、截断/溢出的 Quarter Stream ID。验证返回状态及流级/连接级错误。 |
| 平台、线程与资源 | 跑 JDK DatagramFD、Linux POSIX、macOS kqueue、Windows IOCP、VSwitch 具体 IP。记录 owner、FD register/remove 和调用线程；连续启停、失败重试、大量流后确认 CID/timer/队列/arena/FD 回到基线。Linux 用系统调用跟踪配合调用栈、线程快照和计数型 FD，分别核验 OS FD 与虚拟 FD 的 UDP 流向。日志区分地址、超时、ALPN、TLS、流控及队列丢弃。 |
| 构建与性能 | JVM 的开发库、jar-with-lib、模块路径与 Graal native-image 均做 QUIC 握手和 H3 冒烟；普通模式在缺少 QUIC 库时也运行。相同负载下与 A 比较握手 P50/P99、单/多流吞吐、CPU、直接/原生内存、DATAGRAM 丢弃及 selector 延迟。单 owner 的单端口吞吐和无 pacing 平台分别报告，作为是否需要多核路由或更细定时器的依据。 |

建议新增 `TestQuicheTransport`、`TestQuicheWebSocks`、`TestQuicheHttp3` 等测试类，并注册进 [VSuite.java](../test/src/test/java/io/vproxy/test/VSuite.java)。在专门构建 native 的 CI 作业中，缺库、未运行或跳过互通用例都视为该作业失败。开发与 CI 以 JDK 22 运行；以下是相应批次实现后的验证入口，Windows 使用 Git Bash。

```bash
./gradlew --no-daemon :pni-template:pniGenerate :pni-template:pniGenerateGraal
make quic
./gradlew --no-daemon :extended:compileJava :test:compileTestJava
./gradlew --no-daemon :test:runSingleTest -Dcase=io.vproxy.test.cases.TestQuicheTransport
./gradlew --no-daemon :test:runSingleTest -Dcase=io.vproxy.test.cases.TestQuicheWebSocks
./gradlew --no-daemon :test:runSingleTest -Dcase=io.vproxy.test.cases.TestQuicheHttp3
./gradlew --no-daemon :test:runTest
```

以上测试类、构建产物及结果均属于迁移验收项。本次提交范围为设计文档。
