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

1. **固定源码和工具链。** `submodules/quiche` 固定到 `vproxy-tools/quiche` 的 `0.30.1-modified` 分支上的提交，依赖由子模块提交的 `Cargo.lock` 锁定。保留 JDK 22。该 crate 的最低 Rust 版本为 1.88，构建镜像固定一个已验证的具体 Rust 版本，同时提供 C/C++、CMake、Clang/libclang 和目标平台 SDK。直接在子模块中执行 `cargo build --locked --release -p quiche --features ffi`，使用默认 BoringSSL 后端。按目标隔离输出。[上游发布](https://github.com/cloudflare/quiche/releases/tag/0.30.1) · [vproxy 的 quiche 分支](https://github.com/vproxy-tools/quiche/tree/0.30.1-modified)
2. **生成与链接。** 根 `build.gradle` 将 quiche 模板加入 PNI filter；用 `:pni-template:pniGenerate` 和 `:pni-template:pniGenerateGraal` 更新两套 Java/C 输出。构建 shim 时只选对应模式的 generated C，包含同一 gitlink 的头文件，链接 Rust staticlib 和目标所需系统库。Linux/macOS 输出 `libvpquiche`，Windows 输出 `vpquiche.dll`（显式导出 PNI 入口）。Windows Rust、BoringSSL 和 shim 统一使用 MSVC 目标/CRT，Git Bash 作命令入口。构建探针核对 ABI 版本、符号、地址往返、负返回值及 64 位 stream ID；开发库路径和包内加载都要测。沿用 `Utils.loadDynamicLibrary("vpquiche")` 及 PNI 的依赖加载顺序。
3. **对齐 Java 发布物。** 在 `settings.gradle` 和根 `build.gradle` 中移除 `msquic-dummy` 的 include、发布列表和 `:lib/:all` 依赖，删除 dummy 工程。去掉外部 msquic-java template、Java/Graal sourceSets、`msquicGenPath`、旧 filter、`runNative/QuicPoc` 的库路径。修改 `base/src/main/java/module-info.java` 的导出，只公开新的 Java QUIC/H3 API 和使用中的 FD API。更新 `all/.../GraalFeature.java` 的 Feature 与动态资源名，验证 `GenerateModuleInfo`、shadow jar、jlink、native-image 各自的 module graph。classpath 运行沿用 `--enable-native-access=ALL-UNNAMED`，模块路径启动时对实际发起 FFM 调用的模块授予 native access。对依赖旧 Java 导出或 Maven dummy 坐标的下游发布迁移说明。
4. **对齐 native 发布物。** 重写 Makefile 的 `quic/quic-linux/quic-all`、Docker 交叉构建、`native/native-no-docker`、clean 和 jar-with-lib 装包清单。保持 `make quic` 为开发入口，明确依赖 libpni、绑定生成和 shim。按现有加载约定打包 `io/vproxy/libvpquiche-<arch>.so`、`.dylib` 和 `io/vproxy/vpquiche-<arch>.dll`。对现有 Linux/macOS 的 x86_64/aarch64 及 Windows x64 分别产出并实际加载，未验证的组合单独标注。更新 `.github/workflows/ci.yaml` 调用的 `misc/run-tests-in-docker.sh`（当前只构建 vfdposix）、编译镜像及 TeamCity 的 native 制品收集，防止拾取旧目录中的库。
5. **清理源和生成物。** `.gitmodules` 中的 `msquic-java` 是子模块；`submodules/msquic` 则是由 `misc/init.sh` 另行克隆的 `2.4.5-modified`。前者移除 gitlink，后者移除下载/替换/清理脚本与 `.gitignore` 专项规则。删除旧的 `base/src/main/java/io/vproxy/msquic`、`pni-template/.../msquic`、`io_vproxy_msquic_MsQuic.c` 和旧构建脚本内容。按文件清除四棵 generated 树中的旧绑定，并在干净编译目录重新生成公共 Feature。保留 vfd、xdp 和 fubuki 的生成物。
6. **清理 selector 适配。** 删除 `EventLoopGroup.getMsquicRegistration()`、特殊构造器、`EventLoopGroupHolder` 初始化分支及旧注解常量 `AnnotationKeys.EventLoopGroup_UseMsQuic` / `Annotations.EventLoopGroup_UseMsQuic`（旧配置即使残留该失效 annotation 也不再生效）。同时审计 `IEventLoopGroup` 的外部 epfd 入口、before/after poll、`FDSelector.getFiredExtra*`、POSIX AE 和 Windows IOCP 的额外事件结构，先核对其他调用者再删专用路径。**libae 本身也有旧耦合**：更新 `submodules/libae` 的固定提交，移除 `src/msquic_userdata.h` 和 epoll/kqueue 的旧 userdata 分支，保留 vproxy 所需的其他改动；同步核对 Windows PNI 模板的对应布局。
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
| 构建与性能 | JVM 的开发库、jar-with-lib、模块路径与 Graal native-image 均做 QUIC 握手和 H3 冒烟；普通模式在缺少 QUIC 库时也运行。仅记录新后端的握手 P50/P99、单/多流吞吐、CPU、直接/原生内存、DATAGRAM 丢弃及 selector 延迟；不执行旧 MsQuic 性能测试或新旧性能对比。单 owner 的单端口吞吐和无 pacing 平台分别报告，作为是否需要多核路由或更细定时器的依据。macOS 仅验收普通 JDK 22 + quiche，不要求 jlink/native-image。 |

建议新增 `TestQuicheTransport`、`TestQuicheWebSocks`、`TestQuicheHttp3` 等测试类，并注册进 [VSuite.java](../test/src/test/java/io/vproxy/test/VSuite.java)。在专门构建 native 的 CI 作业中，缺库、未运行或跳过互通用例都视为该作业失败。开发与 CI 以 JDK 22 运行；以下是相应批次实现后的验证入口：

Linux / macOS：
```bash
./gradlew --no-daemon :pni-template:pniGenerate :pni-template:pniGenerateGraal
make quic
./gradlew --no-daemon :extended:compileJava :test:compileTestJava
./gradlew --no-daemon :test:runSingleTest -Dcase=io.vproxy.test.cases.TestQuicheTransport
./gradlew --no-daemon :test:runSingleTest -Dcase=io.vproxy.test.cases.TestQuicheWebSocks
./gradlew --no-daemon :test:runSingleTest -Dcase=io.vproxy.test.cases.TestQuicheHttp3
./gradlew --no-daemon :test:runTest
```

Windows（PowerShell）：
```powershell
.\gradlew.bat --no-daemon :pni-template:pniGenerate :pni-template:pniGenerateGraal
.\make.ps1 quic
.\gradlew.bat --no-daemon :extended:compileJava :test:compileTestJava
.\gradlew.bat --no-daemon :test:runSingleTest "-Dcase=io.vproxy.test.cases.TestQuicheTransport"
.\gradlew.bat --no-daemon :test:runSingleTest "-Dcase=io.vproxy.test.cases.TestQuicheWebSocks"
.\gradlew.bat --no-daemon :test:runSingleTest "-Dcase=io.vproxy.test.cases.TestQuicheHttp3"
.\gradlew.bat --no-daemon :test:runTest
```

### 本轮性能记录（2026-12-03）

测试入口为 `TestQuicheTransport.nativePerformance`，实现在 `QuicPerformanceTestSupport`。环境为 Windows 主机上的 WSL Linux、JDK 22、JDK `DatagramFD`、IPv4 loopback；quiche 使用默认 CUBIC，显式关闭 pacing，启用 Retry，单 owner。每次测量都新建客户端和服务端端点。吞吐负载为每条流双向各 2 MiB，校验全部内容及 FIN；正式测量前分别预热单流和四流各一次。握手测量九次，吞吐各测三次，结果包含客户端与服务端在同一线程上的协议处理。

| 项目 | 原始样本 | 汇总 |
| --- | --- | --- |
| 握手 | `[50097800, 13129900, 11304600, 13496200, 10530100, 8565500, 9610600, 9611500, 10692200]` ns | P50 **10.692 ms**，P99 **50.098 ms**（九样本最近秩值，含首次运行离群值） |
| 单流，双向各 2 MiB | `[168.528, 242.296, 149.615]` ms | `[11.867, 8.254, 13.368]` MiB/s（双向有效载荷合计） |
| 四流共用一条连接，每流双向各 2 MiB | `[1601.989, 1610.565, 1670.125]` ms | `[4.994, 4.967, 4.790]` MiB/s（双向有效载荷合计） |

单流对应进程 CPU 时间为 `[170, 530, 120]` ms，四流为 `[1650, 1860, 2030]` ms；此环境的 CPU 计时粒度较粗，不能与墙钟时间作高精度换算。单流 `onePoll()` 总耗时为 `[164.916, 237.367, 146.605]` ms，最大单次耗时为 `[3.552, 15.288, 2.661]` ms；四流分别为 `[1564.327, 1572.349, 1638.989]` ms 和 `[19.271, 18.334, 22.785]` ms。这里包含等待与协议处理，不等同于独立的 selector 调度延迟。

单流直接缓冲区占用差量为 `[218331087, -313875266, 218527812]` 字节，四流为 `[-6948970, -7083305, -35519680]` 字节；单流 RSS 差量为 `[11829248, -36065280, 9658368]` 字节，四流为 `[6635520, 1675264, -1110016]` 字节。这些瞬时差量包含 JVM 缓冲区复用和回收影响，不能当作 native 峰值内存或泄漏结论，仍需专门的生命周期与原生内存测量。

旧 MsQuic 的性能测试与新旧性能对比已按最新验收范围取消。此前的 `ListenerStart failed: 0x5c` 及关闭阻塞仅作为历史现象保留，不再是交付阻塞项，也不再据此推断性能。此前的 2 MiB echo `256.839 ms` 仅为历史参考，不是本轮同负载实测。

复现命令（库路径按开发环境设置，Gradle 必须带 `--no-daemon`）：

```bash
./gradlew --no-daemon :test:runSingleTest \
  -Dcase=io.vproxy.test.cases.TestQuicheTransport -Dmethod=nativePerformance
```

以上测试类、构建产物及结果均属于迁移验收项；独立对端互操作、目标平台运行和发行物验收不能以编译或本项目自互操作结果替代。

### 独立 HTTP/3 互操作记录（2026-12-03）

`misc/quiche/build.sh --interop` 在固定的 quiche 工作区中构建官方 `quiche-client`、`quiche-server` 以及测试专用的 `vproxy-h3-interop`。三个程序都使用 quiche 0.30.1，并通过真实 IPv4 UDP 与 JVM 通信。测试环境为 WSL Linux 和 JDK 22。测试目录按逆序递归清理，进程日志、等待超时和进程终止均有明确处理。

| 对端与方向 | 已执行的场景与结果 |
| --- | --- |
| 官方 `quiche-client` → Java 服务端 | 一条连接上四个并发 POST；每个请求携带 128 KiB 确定性内容、`x-client: official` 和完整 headers。Java 逐字节验证请求，在每个 FINISHED 后返回 200 和 256 KiB 确定性响应，官方客户端的四个响应文件逐字节一致。 |
| Java 客户端 → 官方 `quiche-server` | 一条连接上四个 GET `/stream-bytes/262144`，流 ID 为 0、4、8、12。逐个验证 200、`server: quiche`、content-length、262144 个 `0x57` 及 FIN；Java 客户端启用证书链校验。 |
| Rust Extended CONNECT-UDP 客户端 ↔ Java 服务端 | Java 通过 `createHttp3Session(listener, true)` 开启 Extended CONNECT。65 个合法请求用于把第二条 DATAGRAM 请求分配到流 256；流 0 与 256 双向各传三个 DATAGRAM，覆盖一字节和两字节 Quarter Stream ID，并逐包检查内容、顺序和归属。流 4 在部分 DATA 后由 Rust 以应用错误码 91 取消，Java 验证该真实错误码；客户端发送 GOAWAY 时先刷新控制帧，再关闭 QUIC。最终 65 个响应头、64 个正常 FIN、一个 RESET、每方向六个（合计十二个）DATAGRAM 和 GOAWAY 均通过，Java 活跃请求表归零。 |

普通 GET/POST 不承担 DATAGRAM 语义，符合 RFC 9297 的限制。`H3Session` 默认不改变现有会话的 Extended CONNECT 行为。`drainBody()` 遇到传输 RESET 时通过现有 QUIC 接口读取真实应用错误码，不再硬编码为 16；RESET 同时统一终止请求状态并丢弃其未写数据。

另有 128 个请求按八个一批执行的生命周期回归，逐批确认双方 `activeRequestCount()` 和待写 body 字节数回到零，且调用方持有的已完成 `Request` 仍保留正确的双向 FIN 状态。完整 `TestQuicheHttp3` 实测 **9/9 通过**，覆盖原有内存、流控、真实 IPv4/IPv6、错误 ALPN 及以上独立对端场景。

复现方式（native 头文件或 shim 改动后，Linux/macOS 还需执行 `base/src/main/c/make-vpquiche.sh`，Windows 执行 `.\make.ps1 vpquiche`）：

Linux / macOS：
```bash
bash misc/quiche/build.sh --interop
./gradlew --no-daemon :test:runSingleTest \
  -Dcase=io.vproxy.test.cases.TestQuicheHttp3
```

Windows（PowerShell）：
```powershell
.\make.ps1 quiche-interop
.\gradlew.bat --no-daemon :test:runSingleTest `
  "-Dcase=io.vproxy.test.cases.TestQuicheHttp3"
```

互操作作业使用 `-Dvproxy.test.quiche.required=true`，并用 `-Dvproxy.test.quiche.apps=<release-directory>` 指定上述三个二进制所在目录；缺少二进制时该作业失败而不是跳过。这里不代替 Windows、macOS 或发行包验证。

### 原生平台验证（2026-12-03）

Windows 使用 Rust 1.88.0、`x86_64-pc-windows-msvc` 和统一的 `/MD` CRT 构建了 quiche、BoringSSL 与 `vpquiche.dll`。C 探针实测 ABI 1、quiche 0.30.1、IPv4/IPv6 握手、流半关闭、DATAGRAM 与 HTTP/3 均通过；Java `nativeConfigLifecycle` 和 `nativeConnectionPair` 也已完成实际加载验证。

`vfdwindows.dll` 使用本地 llvm-mingw 严格编译，日志确认 `USING WINDOWS NATIVE FDs Impl`。`nativeRealUdp` 与 `nativeWildcardUdp` 均在 `-Dvfd=windows -Dvproxy.test.quiche.required=true` 下通过，覆盖真实 IPv4/IPv6、通配监听、回包源地址和绑定失败回滚。JDK 后端的 `nativeRealUdp` 对照测试也通过。为达成这些结果，修正了 `AcceptEx` 的动态解析、`WSASendTo` 的 pending 处理、IPv6 地址/端口转换、端口 0 回读以及 UDP ICMP reset 行为。

macOS arm64 已使用 Temurin JDK 22.0.1、Rust 1.88.0 和独立 CMake 3.30.5 完成 `make quic vfdposix` 与 `make quiche-probe`。探针实际验证 ABI 1、quiche 0.30.1、IPv4/IPv6 握手、流半关闭、DATAGRAM 和 HTTP/3。`PosixFDs` 现在先加载 `pni` 再加载 `vfdposix`，修复了 macOS 动态加载时报 `Library not loaded: libpni.dylib` 的问题；该修改后的 Linux POSIX Transport 也复验 **10/10** 通过。普通 JDK 下，JDK FD 与 POSIX/kqueue 的 H3 均为 **9/9、0 跳过**（含三个独立对端），Transport 均为 **10/10**，WebSocks 均为 **3/3**，Nexus 与 POC 均通过。按约定未执行 macOS jlink 或 native-image。旧 MsQuic 性能测试与对比已取消。

### 全套回归与主机限制（2026-12-03）

Windows 的完整 `TestQuicheHttp3` 已用 quiche 官方客户端、服务端和 Extended CONNECT-UDP 测试对端实测 **9 项、0 跳过、0 失败**。`nativeDatagramErrors` 的失败原因是测试推进了 `TestClockFDs` 虚拟时间，而 quiche 使用真实单调时钟，服务端虽已进入 draining，实际却未经过足够的关闭等待时间；并非 DATAGRAM 校验错误。测试的 5000 轮有界等待现在每轮真实等待 1 ms，同时保留原有断言；`H3Session.fail()` 会把 `initiateClose()` 的错误作为 suppressed exception 保留。

Windows `runSuite -Dvproxy.test.quiche.required=true` 在前段回归通过后停在既有的 `TestSSL.sslProxy`，尚未执行到 quiche 测试，不能记为全套通过。该测试的 Vert.x 后端固定绑定 `39999`，主机的 TCP 排除范围为 `39871–40070`；实际没有 `39999` listener，而代理 `19999` 已监听，探测请求因没有可用后端被重置。测试既未等待异步 listen 的结果，也没有响应失败回调和等待上限，因此主测试线程停在 `TestSSL.java:551` 的 `Thread.sleep(1)`。已取消该次无法收敛的套件，没有通过删除断言或跳过 quiche 用例来掩盖失败。

WSL 的 `runTest -Dvproxy.test.quiche.required=true` 中，`runCI` 为 **25 项、16 失败、1 跳过**，`runSuite` 未完成，不能记为全套通过。原始 socket 绑定 `7771–7774` 均返回 `PermissionError(13, 'Permission denied')`，而 `16309` 可正常绑定；Windows `TcpListener` 同样拒绝这些端口，主机保留范围 `7681–7980` 覆盖了它们。这解释了使用这些固定后端端口的 LB、SOCKS5、健康检查及其后续清理失败，但未把这些失败当作迁移回归通过的证据。

POSIX `runPanamaTest` 为 **35 项中 33 通过、2 失败**：`createTapFD` 因没有 TAP 设备返回 `No such file or directory`，`setIpTransparent` 返回 `Protocol not available`。该任务仅覆盖 `TestPanamaGeneralPosix`，不是完整 POSIX 套件。Docker 镜像、插件和交叉构建验证按最新范围暂缓。macOS 普通 JDK 22 + quiche 已完成实测，范围见上节。

### POSIX 回归修复与复验（2026-12-03）

- 非 Windows 的 `finishConnect` 现在通过 `getsockopt(SO_ERROR)` 判断异步连接结果，拒绝连接抛出 `java.net.ConnectException`；`SelectorEventLoop` 在首次连接的同一轮同时收到 READ/WRITE 时先完成 `connected()`。新增真实拒绝连接和同时 READ/WRITE 的回归测试。
- `PosixServerSocketFD` 与 `WindowsServerSocketFD` 在绑定端口 0 后回读内核分配的实际地址。POSIX 的 IPv4/IPv6 原生用例均已通过；Windows 的 TCP 服务端端口 0 也已由 `-Dvfd=windows` 的 `TestProtocols` **8/8** 实测通过。
- `TestTcpLB` 的非回环 IPv4 夹具会实际试绑定，避免选中不可绑定地址。`TestProtocols` 改用端口 0，并在监听启动后从 `lb.servers` 回读端口。Dubbo 2.6.6 会把回环目的地址重写为自动探测的本机地址，测试仅在用例内暂存并恢复其 `LOCAL_ADDRESS` 缓存，实际 RPC 与双后端 5/5 分配断言保持不变。
- 修复后 `TestTcpLB` **15/15**、`TestProtocols` **8/8** 通过；POSIX `runCI` 为 **24 通过、1 跳过、0 失败**，原有跳过为 `channelAndStateAndStatistics`。`changeWeight` 曾在两次 30 秒等待中超时，但原样单测及完整 CI 随后通过，未确认根因，也未修改断言或延长超时。
- 完整 POSIX `runSuite` 最终为 **559 项、557 通过、1 失败、2 跳过**。其中 `TestQuicheTransport` **9/9**、`TestQuicheHttp3` **9/9**（包含三个官方/独立对端场景）、`TestQuicheWebSocks` **2/2**、`TestQuicheNexus` **1/1**、`TestQuichePoc` **1/1**，均无跳过。
- 唯一失败为 `TestAutoProxy.downloadAndParseGfwList`：JDK `HttpsURLConnection` 在下载 GitHub 上的 gfwlist 前连接被拒绝，原样重跑仍失败；同地址 `curl` 也返回 `curl: (7)`，未进入 vproxy 代理路径。两个既有跳过为 `TestHttpClient.simpleClient` 与 `TestSSL.requestSite`。该外部网络故障不计为本地回归通过。
- 标准 `runTest` 已实际执行 clean、编译、`runCI` 和 `runSuite`，日志为 `BUILD FAILED`。其中 CI 为 **24 通过、1 跳过、0 失败**；套件仍为上述 559 项，但新增 `nativeVirtualFDs` 一次 10 秒超时，因此合计 **557 通过、2 失败、2 跳过**。该用例原样复跑通过（8.235 秒），`debug=off` 对照也通过（4.738 秒）；失败现场的事件循环仍在处理流并输出日志。尚未确认时序波动根因，未修改其负载、断言或超时，不能记为完整套件通过。

### 发行物验收记录（2026-12-03）

- Linux 标准 `make image` 已从 clean 开始实际通过：普通 JDK 22 编译、GraalVM CE 22.0.2 native-image 链接、quiche 0.30.1 / Rust 1.88.0、vpxdp、libxdp 与 fubuki 均完成。Graal 构建先显式生成主项目和 vpxdp 的普通/Graal PNI；vpxdp Feature 使用独立类名，主 Feature 加载该类。`base:compileJava` 对 mock `org.graalvm.nativeimage` 模块增加必要的 exports。旧 xdp-tools 在当前 GCC/Clang 下的 const、冗余 `-c` 与缺失 `<limits.h>` 编译错误也已修正。
- 最终 jar 在空 `java.library.path` 下明确输出包内资源 `found` 和 `System.load(...)`。JDK 与 POSIX FD 两种模式均输出 `ARTIFACT_QUICHE_H3_PASS 0.30.1` 和 `ARTIFACT_QUICHE_OFFICIAL_INTEROP_PASS`，实际覆盖 IPv4/IPv6、错误 ALPN、官方 client/server 与 Extended CONNECT-UDP。移除 jar 内 vpquiche 条目后，普通 TCP 代理仍输出 `ARTIFACT_PLAIN_TCP_PASS`。
- 使用同一 jar 和正式 Feature 构建独立 `ArtifactSmoke` native-image，并在 POSIX FD 模式下完成上述真实 H3 与独立对端测试。探针需要像正式 `Main` 一样先通过 `Utils.loadDynamicLibrary("pni")` 加载包内 pni，否则后台线程的 PNI 初始化会走 `System.loadLibrary`；补齐这一初始化后通过。正式 `vproxy` 的 `version` 启动检查也通过。
- jar CRC、quiche/BoringSSL 许可证、所需 Linux 原生库以及旧 MsQuic 条目检查通过。对从最终 jar 解出的 `libvpquiche`、`libvfdposix`、`libpni` 执行 `ldd` 均无缺失项或 MsQuic 依赖，动态符号中无 MsQuic；正式 native 可执行文件也通过了 `ldd`。这不代替其他原生库的加载测试。
- POSIX `:test:runPanamaTest` 最终实测 **37 项、35 通过、2 失败**，新增 `finishConnectReportsConnectionRefused` 与 `serverSocketPortZero` 均通过。两个失败仍为无 TAP 设备的 `createTapFD` 和当前内核不支持的 `setIpTransparent`，不能记为该任务全绿。
- Linux 标准 `make jlink` 已通过；`build/libs/vproxy.jar`、`build/image/lib/vproxy.jar` 与验收副本 SHA-256 完全一致，jlink 启动器的 `version` 检查通过。普通 jar 的模块路径测试也从包内加载 quiche 并输出 `ARTIFACT_MODULE_QUICHE_H3_PASS 0.30.1`，覆盖真实 IPv4/IPv6。测试夹具通过 `--patch-module` 加入，JUnit 可读性仅由临时 `--add-reads` 提供，没有扩大生产模块声明。
- Windows 标准 `make jlink` 已从 clean 开始通过，最终 jar 含 `pni-x86_64.dll`、`vfdwindows-x86_64.dll`、`vpquiche-x86_64.dll` 及 quiche/BoringSSL 许可证，无 MsQuic 条目或旧原生符号。包内 DLL 与原生构建逐字节一致，并已通过 `dumpbin /dependents`；三个 jar 副本的 SHA-256 一致，`vproxy.bat version` 启动检查通过。构建脚本对 MSVC target 显式传递 bindgen/clang-sys 共同支持的 `-target <值>`，H3 第二阶段也单独设置；Windows fubuki 使用 UCRT 和 vcvars 提供的 MSVC `link.exe`，上述原生目标均已实际编译。
- Windows 最终 jar 的 H3 与 native-image 复验见下节；Docker 和 macOS 验收仍是独立项目。以上结果不改变完整 `runTest` 中两个失败的记录。

### Windows 收尾修复与跨平台复验（2026-12-04）

- Windows 的 `ConnectEx` 与 `WSASendTo` 现在把目的地址保存在各自的异步上下文中，不再引用已经离开作用域的栈上 `sockaddr`；同时补查 IPv4/IPv6 `bind` 与地址转换错误。普通 TCP 建连池也曾触发 `ConnectEx 10049`，并非 vpws 独有故障。`finishConnect` 使用 `SO_UPDATE_CONNECT_CONTEXT`，`shutdownOutput` 使用 `SD_SEND`。
- `WindowsNetworkFD` 在接收环读空且已收到 FIN 时保留下一次 readable，使最终 `read()` 返回 `-1`。这修复了完整 echo 后等待 EOF 超时的问题。QUIC raw stream、H3 和 DATAGRAM 仅在实际接受数据或提交 FIN 时请求额外发包，服务端消费可写流通知，消除了空写驱动的额外 flush。
- quiche 虚拟流、混合委托 FD 和 listener 的直接关闭路径都会注销 selector。Nexus 在连接终止后重新计算五秒重连周期，`close()` 取消并清空 timer，避免了关闭后的重复事件忙循环和提前重连。
- H3 的堆 `ByteBuffer` 大于 65535 字节的临时直接缓冲区时，现在仅当本次分片覆盖原缓冲区的全部剩余数据才传递 FIN。旧实现会让 quiche 在第一个临时分片后结束整个本地流，后续写入得到 `FrameUnexpected(-9)`。内存流控用例已扩展为客户端请求和服务端 256 KiB 响应都发生部分写入，并校验双向内容、FIN 和队列归零。官方服务端用例的临时目录清理先关闭目录遍历句柄，并对 Windows 文件锁做五秒有界等待，耗尽后仍抛出原异常。
- 针对 Linux native-image 中间歇出现的随机 QUIC 地址和流状态异常，审计发现临时直接 `ByteBuffer` 可能在 PNI 原生调用期间提前变为不可达。`QuicConfig`、`QuicConnection`（含 `H3Support`）和 `QuicEndpoint` 对传给 quiche 的 ALPN、CID、地址、收发包、流及 DATAGRAM/H3 数据缓冲区增加 `Reference.reachabilityFence`，保证其至少存活到调用结束。包含全部修改类及内部类的 POSIX/JDK 对照连续 **4 轮**、POSIX native-image 连续 **64 轮**均通过真实 H3 与三个独立对端，未再出现随机地址或请求状态错误。移除跟踪后的最终 native-image 又连续 **16 轮**通过相同真实负载；临时地址与 Rust 跟踪已从交付源码移除。

| 环境 | 最终结果 |
| --- | --- |
| Windows IOCP 与 JDK FD | `TestQuicheHttp3` 均为 **9/9、0 跳过**，包含官方 client/server 和 Extended CONNECT-UDP；`TestQuicheTransport` 均为 **10/10**，`TestQuicheWebSocks` 均为 **3/3**。IOCP 的 `TestProtocols` 为 **8/8**。 |
| Windows JDK 关闭路径对照 | `TestQuicheNexus` 与 `TestQuichePoc` 均通过。 |
| WSL POSIX，普通 JDK 22 | `TestQuicheHttp3` **9/9**、`TestQuicheTransport` **10/10**、`TestQuicheWebSocks` **3/3**、`TestQuicheNexus`、`TestQuichePoc` 与 `TestProtocols` **8/8** 均通过，独立 H3 对端无跳过。 |
| Windows 发行物 | 修复后的标准 `make jlink` 已从 clean 通过；jar 与 jlink 内副本哈希相同，所需三个 DLL 与原生构建逐字节一致，CRC、无 MsQuic 条目和 `vproxy.bat version` 检查通过。最终 jar 还在空 `java.library.path` 下通过普通 TCP（移除 quiche 条目）、JDK 与 IOCP 的真实 H3 及三个独立对端冒烟，DLL 的 `dumpbin /dependents` 无 MsQuic 依赖。 |
| Windows native-image | 标准 `make image` 和正式 `vproxy.exe version` 通过。使用同一 Graal jar 构建的独立 `ArtifactSmoke` 在 IOCP 下通过真实 H3、官方 client/server 和 Extended CONNECT-UDP；三个 DLL 均从包内资源实际加载。验收入口与正式 `Main.beforeStart()` 一致，先加载 `pni` 再调用 PNI 的 `GraalUtils.init()`，避免 `PNIRef` 在 native-image 中错误回退到运行期 upcall stub。移除 vpquiche 后的 native-image 普通 TCP 冒烟也已实际构建并运行通过。 |
| Linux 发行物 | 修复后的标准 `make jlink` 已从 clean 通过，jar、jlink 内副本和验收副本的 SHA-256 一致，`vproxy version` 通过。最终 jar 在空 `java.library.path` 下通过移除 vpquiche 后的普通 TCP、JDK 与 POSIX 的真实 H3 及三个独立对端冒烟；模块路径也通过真实 H3。jar CRC、所需原生库、quiche/BoringSSL 许可证、无 MsQuic 条目及 `ldd`/动态符号检查通过。 |

quiche 子模块仍固定为 `7ccccc7b7f4bd4ec6bc70219fdbe491024f5cb0b`，所有临时 C/Rust/Java 地址跟踪均已移除，最终发行库不含这些诊断标记。Linux 标准 `make image`、正式 `vproxy version`、最终 native-image 的真实 H3/独立对端及无 quiche 普通 TCP 均通过。macOS 普通 JDK 22 + quiche 验证已完成，未运行 jlink/native-image；Docker 暂缓，旧 MsQuic 性能测试与对比取消。

### Code Review 问题清单与修复跟踪（2026-12-04）

对 `c7ce2f6e..4915deff` 全部提交进行全量代码审查后，整理出以下已核实问题并按优先级逐项修复：

#### P0（数据丢失 / 死锁 / 内存安全 UB）

- [x] **R1：`QuicheSocketFD` 待写缓冲使用非环形 `SimpleByteArrayChannel` 且忽略 `write()` 返回值**（`QuicheSocketFD.java`）：改为 `ArrayDeque<ByteBuffer>` 有界队列缓冲并严格按实际入队/排空字节维护 `pendingWritingBytes`，避免背压下超过 1 MiB 时静默丢尾与流卡死。已补 `TestQuicheTransport.nativeVirtualFDRegressions`（16 KiB 流窗下持续写入 1.5 MiB）。
- [x] **R2：`QuicheSocketFD.doRead()` 部分读后清空 `readReady` 且将 `QUICHE_ERR_DONE (-1)` 抛为异常**（`QuicheSocketFD.java`、`vpquiche.c/h`、`Quiche.java`、`QuicConnection.java`）：暴露 `vpquiche_conn_stream_readable` 并重新生成 PNI 绑定；`doRead()` 遇 `QUICHE_ERR_DONE` 返回 `0`，部分读后按 `connection.isStreamReadable(streamId)` 保持精确可读状态。已补 4 KiB 部分读回归用例。
- [x] **R3：`QuicheServerSocketFD` 对已关闭的对端流缺少去重与 `STOP_SENDING`**（`QuicheServerSocketFD.java`、`QuicheSocketFD.java`）：优雅关闭对未 EOF 流发送 `Shutdown.READ`（`STOP_SENDING`），并维护 `closedRemoteStreams` 防止在途帧将已关闭流复活为重复 `accept`；同时在 `acceptListener.accept(stream)` 前先 `markReadable()`。已补回归用例。
- [x] **R4：`vpquiche.c` 多处向 Rust FFI / C `memcpy` 传入可能为 `NULL` 的指针**（`vpquiche.c`）：收紧 `vpquiche_buffer`（`buffer != NULL || (off == 0 && len == 0)`），新增 `vpquiche_output` fallback 缓冲避免 `cap == 0` 向 Rust 传 `NULL`；补齐 `vpquiche_make_address`、`vpquiche_connect`、`vpquiche_accept`（`odcid_len == 0 ? NULL : odcid`）、`vpquiche_connection_id_iter_next`（`len > 0` 才 `memcpy`）、`vpquiche_h3_unpack_headers`（`count == 0` 要求 `len == 0` 并传 `&empty_header`）及所有 `config`/`conn`/`h3_config` 入口判空。已在 `vpquiche-probe.c` 增加空指针与零长缓冲断言。
- [x] **R5：`ConfigProcessor.close()` 与 `getQuicheFDs()` 锁序死锁并泄漏原生资源**（`ConfigProcessor.java`）：锁内仅标记 `closed = true` 并摘除 `quicFDs` 表项，锁外再向未关闭的 event loop 调度并等待 `fds.close()`。已补 `TestQuicheWebSocks.configProcessorCloseDoesNotDeadlockWithWorker`。
- [x] **R6：`AESelector.wakeup()` 与 `close()` 竞态导致 `bufferForPipeFD` UAF 及向已关闭/复用 fd 写入**（`AESelector.java`、`SelectorEventLoop.java`）：拆分 `readPipeBuffer` 与 `writePipeBuffer`，引入 `pipeWriteLock` 保护 `wakeup()` 与 `close()` 生命周期；`SelectorEventLoop.close()` 改为先置 `closing` 并 `wakeup()`，由 `loop()` 退出 `onePoll()` 后再关闭 `selector`（`AESelector.select()` 保持完全无锁）。

#### P1（协议正确性 / 性能 / 重入 / 构建与测试有效性）

- [x] **R7：`QuicEndpoint` 与 `QuicConnection` 热路径每包分配 off-heap `DirectByteBuffer`、`O(N)` 扫描与超限静默丢密文包**（`QuicEndpoint.java`、`QuicConnection.java`）：端点复用 `sendScratch` 直接发送快路径，仅在阻塞或 pacing 时按实际包长拷贝入队；`flushPending` 直接接收 `ConnectionEntry` 消除 `O(N)` 扫描；发送前检查待发字节上限不再生成后静默丢弃密文包；连接复用 16 字节 `recvFromAddress`/`recvToAddress`。
- [x] **R8：`H3Session.flushWrites()` 单一全局队列造成 HTTP/3 跨流队头阻塞**（`H3Session.java`）：拆分为 `pendingRequests` + 每流独立 `request.writes` 队列 + `writableRequests` 轮转调度，单流受流控阻塞不影响同连接其他并发流。已补 `TestQuicheHttp3.nativeNoCrossStreamHolBlocking`。
- [x] **R9：`NexusPeer.terminate()` 丢弃 `CONNECTION_CLOSE`、覆盖关闭原因并重入关闭 `QuicEndpoint`；`QuicEndpoint.readable()` 循环未复查 `closed`**（`NexusPeer.java`、`QuicEndpoint.java`）：`readable()` 循环内复查 `!closed`；新增 `QuicEndpoint.flushNow()`；`NexusPeer.terminate()` 先 `initiateClose(0, reason)` 保留真实原因并刷出 `CONNECTION_CLOSE`，主动关闭时同步 `flushNow()+close()`，来自 `onClosed` 回调时经 `nextTick` 延迟关闭 endpoint 避免重入。
- [x] **R10：`QuicheFDs.close()` 先清空 listener 再关 endpoint，未通知活跃流与挂起连接**（`QuicheFDs.java`）：关闭 `transport.endpoint` 前显式遍历 `transport.connections` 调用 `streamServer.closed()`。已补 `nativeVirtualFDRegressions` 回归断言。
- [x] **R11：`QuicConnection` 补全剩余临时 DirectBuffer 的 `reachabilityFence`、修复堆缓冲接收 DATAGRAM 越界与 `isEstablished()` 漏 owner 校验**（`QuicConnection.java`、`QuicEndpoint.java`）：补齐 `send`、`copySourceIds`、`applicationProtocol`、`peerCertificate`、`H3Support.copyHeaders`/`takePriority` 与 `QuicEndpoint.receive` 的 `reachabilityFence`；`receiveDatagramInternal` 按 `readScratch.capacity()` 截断校验；`isEstablished()` 补 owner 线程校验。已补 >64 KiB 堆缓冲 DATAGRAM 回归用例。
- [x] **R12：`TestQuicheNexus` 错 CA 双向认证用例实际未测到服务端拒收不可信客户端证书**（`TestQuicheNexus.java`）：不可信客户端改用独立 CA 签发的 `/ssl/quic-server.crt` 与 `/ssl/quic-server.key` 且信任服务端 `ec.crt`，真正覆盖服务端 mTLS 拒绝路径。
- [x] **R13：构建与 Docker 测试脚本缺陷**（`Makefile`、`misc/run-tests-in-docker.sh`）：修复 macOS `LINUX_ARCH` 惰性求值、`IS_WIN` 兼容 `MSYS`、`QUICHE_LICENSE_TARGET` 遵循 `QUICHE_TARGET`、macOS/Windows `jar-with-lib*` 去除重复 `jar`/`clean-jar` 误删许可证与已打包 `.so`；`run-tests-in-docker.sh` 改用 `cp -a /vproxy-2/. /vproxy/` 并使用 `rustc +"$rust_version"`。
- [x] **R14：`QuicPoc` 逻辑缺陷**（`QuicPoc.java`）：修复回调顺序与零读处理、从客户端流与服务端流读取响应、`nextTick` 延迟关闭 endpoint 及异常路径资源释放。

#### P2（边界条件、兼容性与可维护性）

- [x] **R15：`SelectorEventLoop.doHandling()` 在 `connected()` 后未检查 `isOpen()` / `isRegistered()` 即进入 `readable()`**（`SelectorEventLoop.java`）：在 `connected()` 与 `readable()` 后均复查 `!selector.isOpen() || !channel.isOpen() || !selector.isRegistered(channel)`。已补 `TestConnectionReadBackpressure.removedChannelInConnectedSkipsSameRoundReadable`。
- [x] **R16：`vpquiche_h3_event_headers_has_more_frames` / `_copy_headers` 未先验证事件类型为 `HEADERS`**（`vpquiche.c`、`Quiche.java`）：两函数增加 `QUICHE_H3_EVENT_HEADERS` 类型检查；`Quiche.java` `poll` 改用局部 `quiche_h3_event *ev = NULL` 消除 strict-aliasing 强转并重新生成普通与 Graal PNI 绑定。
- [x] **R17：`make-vpquiche.sh` Linux 隐藏 BoringSSL 静态符号与 macOS 增加 `-install_name @rpath/libvpquiche.dylib`**（`make-vpquiche.sh`）：Linux 链接参数增加 `-Wl,--exclude-libs,ALL`，Darwin 增加 `-install_name @rpath/libvpquiche.dylib`。
- [x] **R18：`QuicheFDs` 构造时机 owner 捕获、`connectOnLoop` 关闭通知、`QuicheListenerServerSocketFD` / `QuicGateway` `onEstablished()` 补调 `streamServer.progress()`、以及 `QuicheServerSocketFD.progress()` 跳过已关闭的挂起委托 FD**（`QuicheFDs.java`、`QuicheListenerServerSocketFD.java`、`QuicheServerSocketFD.java`、`QuicGateway.java`、`TestQuichePoc.java`）：同步补齐 `QuicGateway` `volatile endpoint`、`securityGroup` 校验、`stop()` 10 秒有界等待与 `TestQuichePoc` `finally` 停止 gateway。
- [x] **R19：`WebSocks` / `ProxyNexus` 异常路径资源清理、路径 `~/` 展开与空串校验、通配绑定清理与客户端限制**（`WebSocksQuicHelper.java`、`WebSocksProxyAgent.java`、`WebSocksProxyServer.java`、`ProxyNexus.java`、`NexusPeer.java`、`QuicEndpoint.java`）：按 `QuicNetworkTestSupport.runWildcardBindRollback` 契约保留通配绑定的原子回滚并修复 `closeDatagram == false` 时内部新建 socket 的回滚清理，禁止客户端在通配地址上 `connect()`；补齐各入口原生支持预检、`QuicConfig`/临时证书/ELG 异常清理、`Utils.filename(...)` 展开、空串校验与 `NexusPeer.java:243` 日志拼写修复。
- [x] **R20：兼容与平台小项**（`AnnotationKeys.java`、`Annotations.java`、`EventLoopGroup.java`、`EventLoopGroupHolder.java`、`ConnectionOpts.java`、`ConnectableConnection.java`、`io_vproxy_vfd_windows_GeneralWindows.c`、`IOCPUtils.java`、`WindowsNative.java`、`WindowsDatagramFD.java`、`TestQuicheNexus.java`）：直接删除 `EventLoopGroup_UseMsQuic` 注解常量及相关拦截分支；`DefaultConnectionOpts` 拦截 `setFDs`/`setServerName` 且 `ConnectableConnection.wrap()` 透传 `serverName`；Windows `GetAcceptEx()`/`GetConnectEx()` 判 `INVALID_SOCKET` 并 `closesocket`、`IOCPUtils` 统一无符号 32 位 NTSTATUS 掩码、`WindowsNative.wsaSendTo` 设 `env->return_` 且同步失败释放 `VIOContext`；`TestQuicheNexus` 重连计时起点前移至 `server.shutdown()` 之前。

#### 修复后测试复验记录（2026-12-04）

- **PNI 绑定与 Linux 原生库重建（WSL Ubuntu，JDK 22.0.2）**：
  - `./gradlew --no-daemon :pni-template:pniGenerate :pni-template:pniGenerateGraal`：通过。
  - `make-vpquiche.sh`、`make-general.sh`：通过。`nm -D --defined-only base/src/main/c/libvpquiche.so` 仅导出 **127** 个动态符号，全部为 `vpquiche_*`，**0** 个 `SSL_*` 符号泄漏（验证 R17）。
  - `make-vpquiche-probe.sh`（含新增空指针与零长缓冲用例）：通过（`vpquiche ABI 1, quiche 0.30.1: ... OK`，验证 R4/R16）。
- **WSL POSIX 模式（`-Dvfd=posix -Dvproxy.test.quiche.required=true`）**：
  - `TestConnectionReadBackpressure`：**11/11 通过**（含 `removedChannelInConnectedSkipsSameRoundReadable`）。
  - `TestProtocols`：**8/8 通过**。
  - `TestQuicheTransport`：**11/11 通过**（含 `nativeVirtualFDRegressions` 与 `nativePerformance`；R7 修复后 `single-stream-2MiB` 的 `direct-buffer-delta` 由约 218 MiB 降至约 **134 KiB**，`four-streams-2MiB-each` 约 **521 KiB**）。
  - `TestQuicheHttp3`（内部 7 项，含 `nativeNoCrossStreamHolBlocking`）：**7/7 通过**；其余 3 项外部对端用例（`nativeOfficialClient`、`nativeOfficialServer`、`nativeExtendedConnectDatagram`）因当前 WSL 环境未安装 `cmake` 无法编译 `quiche_apps`，本次未重跑。
  - `TestQuicheWebSocks`：**4/4 通过**（含 `configProcessorCloseDoesNotDeadlockWithWorker`）。
  - `TestQuicheNexus`：**1/1 通过**（含修复后的 mTLS 错 CA 拒绝校验）。
  - `TestQuichePoc`：**1/1 通过**。
- **WSL JDK FD 模式（`-Dvproxy.test.quiche.required=true`）**：
  - `TestQuicheTransport` **11/11**、`TestQuicheWebSocks` **4/4**、`TestQuicheNexus` **1/1**、`TestQuichePoc` **1/1** 全部通过。
- **Windows 本机 JDK 22（非原生 DLL 路径）**：
  - `TestConnectionReadBackpressure`：**11/11 通过**；`TestProtocols`：**8/8 通过**。当前 Windows 宿主机未在 PATH 安装 `gcc`/`cmake`，未重编 Windows 原生 DLL（`vfdwindows.dll` / `vpquiche.dll`）。

### 调整后跨平台全量复验（2026-12-04）

- 本轮在 `origin/quiche` 最终代码上继续修复并复验：`77230f28` 修复干净检出中的 shell 入口；`9a1d5c7c` 修复事件循环关闭时 QUIC endpoint 的 socket 清理；`6a25e621` 将健康检查状态切换改为有界等待；`3ea1ef0a` 在 QUIC POC 写流前完成异步连接；`3376a33c` 等待 HTTP/2 测试服务监听完成并传播客户端错误；`5112548c` 对非阻塞 `accept` 使用五秒有界等待。
- **macOS 普通 JDK 22 + quiche**：标准 `:test:runTest` 从 clean 实际通过。CI 为 **25 项、24 通过、1 跳过、0 失败**；Suite 为 **566 项、564 通过、2 跳过、0 失败**。原有跳过为 `channelAndStateAndStatistics`、`TestSSL.requestSite` 和 `TestHttpClient.simpleClient`。JDK FD 的 Transport **12/12**、H3 **10/10**、WebSocks **4/4**、Nexus **1/1**、POC **1/1** 均通过；H3 包含官方 client/server 和 Extended CONNECT-UDP。修复后的 Panama 连续两次 **37/37** 通过。按约定未运行 jlink/native-image。
- **WSL POSIX**：标准 `:test:runTest` 实际完成，CI 为 **25 项、24 通过、1 跳过、0 失败**；Suite 为 **566 项、561 通过、3 失败、2 跳过**。quiche Transport **12/12**、H3 **10/10**、WebSocks **4/4**、Nexus **1/1**、POC **1/1** 均通过，HTTP/2 监听竞态未再出现。两个 `TestConnectClient` 用例期望连接超时，但当前网络对 `1.1.1.1:22222` 直接返回 `ConnectException: Connection refused`；`TestAutoProxy.downloadAndParseGfwList` 在 JDK HTTPS 下载外部 gfwlist 时同样连接被拒绝。未修改断言掩盖这些网络差异。
- WSL `:test:runPanamaTest` 为 **37 项、36 通过、1 失败**：TAP 本轮通过，`setIpTransparent` 因当前用户没有权限返回 `Operation not permitted`。
- **真实 QUIC 示例**：WSL 与 macOS 均在高位端口 14443 启动 `QuicGatewayPoc`，经真实 QUIC 流访问 TCP 回显后端；客户端收到完整 `hello world`，后端记录 `ECHO_OK 11`，结束后无残留示例进程。
- **Windows 原生组件**：已使用 JDK 22.0.2、Rust 1.88.0、MSVC target 和本地 `libclang` 重建 quiche、PNI、H3 对端、`vpquiche.dll`、`pni.dll`、`vfdwindows.dll`。C 探针实际通过 ABI 1、quiche 0.30.1、IPv4/IPv6 握手、流半关闭、DATAGRAM 和 HTTP/3。
- Windows IOCP 的 `nativeVirtualFDRegressions` 暴露了连接级流控忙循环：quiche 帧日志显示客户端不断重复 `DATA_BLOCKED limit=99385`，服务端持续 ACK，20 秒内可产生约九万个数据报。`QuicheServerSocketFD.progress()` 现在只刷新 quiche 明确报告的 writable 流，不再对所有流无条件重试 `stream_send`；部分写仍按 quiche 的 writable 语义继续。修复后 Windows IOCP Transport **12/12**、H3 **10/10** 通过，临时帧日志与计数诊断均已移除。

### 最终回归补充（2026-12-04）

- `SelectorEventLoop.remove()` 在取消挂起注册时也会执行 `removed` 回调，避免连接残留 event loop 导致 WebSocks 重连时报 `already registered to a event loop`。真实 loopback 回归使用与 JDK socket 匹配的 JDK selector，避免 macOS 混用原生 POSIX selector 和 JDK FD。
- CI 夹具在不支持 `SO_REUSEPORT` 的平台只创建一个 acceptor，兼容 Windows 临时路径和连接拒绝异常文本，并完整保留带空格的 `down-reason`。Windows JDK FD 的完整 `runTest` 在 `d80d4448` 上通过：CI **25 项、24 通过、1 跳过、0 失败**；Suite **567 项、555 通过、12 跳过、0 失败**。十二个 Suite 跳过包括既有的 `TestSSL.requestSite`、`TestHttpClient.simpleClient` 和十个 Windows 平台跳过的 `TestGatewayReadiness` 用例。
- 最新代码上的 Windows IOCP 专项再次完成：Transport **12/12**、H3 **10/10**、WebSocks **4/4**、Nexus **1/1**、POC **1/1**，H3 包含官方 client/server 和 Extended CONNECT-UDP，无跳过。
- Nexus 测试在释放客户端 UDP 端口时采用五秒有界重绑等待，持续占用仍会失败。修复后 WSL JDK FD、Windows IOCP 和 macOS 的 Nexus 均通过；WSL 的 JDK FD POC 也通过。
- macOS LibreSSL 3.3.6 不支持测试原先动态生成 Ed25519 证书的 OpenSSL 命令。`unsupportedPkcs8AlgorithmIsRejected` 改用固定、公开的测试专用 Ed25519 证书及 PKCS#8 密钥，不跳过断言，也不依赖宿主 OpenSSL 是否支持 Ed25519；Windows 和 macOS 的该用例均已通过。
- WSL 在 `6e1a0313` 的完整 `runTest` 中，CI 为 **25 项、24 通过、1 跳过、0 失败**，Suite 为 **567 项、564 通过、2 跳过、1 失败**。唯一失败 `TestHealthCheck.dns` 的日志显示 `8.8.8.8` 未响应而 `8.8.4.4` 正常，未通过修改断言掩盖外部 DNS 差异。WSL Panama 为 **37 项、36 通过、1 失败**，`setIpTransparent` 因普通用户权限返回 `Operation not permitted`；TAP 通过。
- Windows JDK FD、WSL POSIX 和 macOS POSIX 的真实 QUIC 示例均已收到 `hello world`，TCP 回显后端记录 `ECHO_OK 11`，客户端 Gradle 构建正常结束，示例进程无残留。macOS 仍只验收普通 JDK 22 + quiche，不运行 jlink/native-image；旧 MsQuic 性能测试和对比保持取消。
- WSL 的 wildcard 用例还发现 Docker 网桥 `172.17.0.1` 的本机 UDP 通信会被 WSL 改写为 `10.255.255.254`。独立 Python UDP 实验复现了同样的源地址转换，因此不是 quiche 回包源错误。测试现在用独立 UDP 观测值提供 NAT 后的预期源 IP，保留端口、目的地址、流数据和 FIN 断言，并规范化 Windows JDK socket 返回的 IPv4-mapped IPv6 地址。WSL POSIX/JDK FD、Windows IOCP 与 macOS JDK/POSIX 的该用例均通过。当时的 quiche 专用测试镜像也在本轮重试中成功构建。
- WSL 在 `f93e6b2a` 的完整 `runTest` 中，CI **25 项、24 通过、1 跳过、0 失败**；Suite **567 项、563 通过、2 跳过、2 失败**，失败为上述公共 DNS 健康检查和 wildcard 地址转换。wildcard 在 `39b6bccf` 修复并完成 POSIX/JDK FD 专项复验。
- macOS 在 `f93e6b2a` 的完整 `runTest` 中，CI **25 项、24 通过、1 跳过、0 失败**；Suite **567 项、564 通过、2 跳过、1 失败**。唯一失败仍为公共 DNS 健康检查；日志中 `8.8.4.4` 正常成为 UP，而另一节点的响应延迟/丢包导致三秒断言只观察到一次成功。原样单测也失败，未修改该断言。`39b6bccf` 的 JDK/POSIX wildcard 专项均通过。
- Windows 在 `39b6bccf` 的完整 `runTest` 中，CI **25 项、24 通过、1 跳过、0 失败**；Suite **567 项、554 通过、12 跳过、1 失败**。唯一失败同样是公共 DNS 健康检查，本轮两个外部 DNS 均未及时满足健康阈值；所有 quiche 用例通过，未修改该外部网络断言。
- **Docker**：使用当时的 quiche 专用测试镜像，在 privileged、host-network 的持久容器中依次执行 `make clean quiche-probe vfdposix`、构建 H3 互操作程序、运行 `runCI`、`runSuite` 和 `runPanamaTest`。C 探针通过 ABI 1、quiche 0.30.1、IPv4/IPv6、流半关闭、DATAGRAM 和 HTTP/3。CI **25 项、24 通过、1 跳过、0 失败**；Suite **567 项、563 通过、2 跳过、2 失败**；Panama **37/37 通过**。quiche wildcard、官方 H3 client/server、Extended CONNECT-UDP 和 Nexus 均通过。这里记录的是上述实际构建与测试目标，不把外层 `make dockertest` 包装器记为已通过。
- Docker Suite 的两个失败为公共 DNS 健康检查及 `TestCertKey.builtinCaWithJdkTrustStore`。后者的镜像 JDK 信任库只有 **112** 个根证书且不含 `emSign ECC Root CA - G3`，Windows、WSL 和 macOS 的 JDK 信任库均含该根，因此固定公共 CA 链在镜像中无法通过 PKIX 校验。未为消除失败而替换信任库、跳过用例或放宽断言。
- `ed11f9f5` 调整了 `TestPanamaGeneralPosix.setIpTransparent`：非 Linux 平台直接按 JUnit assumption 跳过；Linux 下仅当错误文本包含 `Operation not permitted` 时抛出 `AssumptionViolatedException`，其他异常仍使测试失败。WSL 和 macOS 均为 **37 项、36 通过、1 跳过、0 失败**，且跳过项确为 `setIpTransparent`；privileged Docker 中该项实际 `PASSED`，Panama **37/37 通过、0 跳过**。Docker 复验在容器内重新编译 `libpni`/`libvfdposix`，没有混用 WSL 编译的需要 GLIBC 2.38 的动态库。
