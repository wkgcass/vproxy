# VSwitch 集成 WebTransport L2 接入设计方案

## 1. 背景与目标

在 `../unkernel-server-transport` 中，已验证通过 HTTP/3 WebTransport 承载 L2 以太网帧的完整链路（支持浏览器及 Node.js CLI，如 `node --experimental-wasm-jspi js/cli.ts --net-wt ...`）：

- 客户端 `WebTransportNetDevice`（`js/core/net-webtransport.ts`）不做协议栈解析，将 guest Linux（`kwnet`）发出的原始以太网帧通过 HTTP/3 WebTransport 的**不可靠、无重传 QUIC DATAGRAM**发往服务端。guest 侧保持默认 `1500` MTU 并关闭 TSO/GSO 卸载，常规小包及经 vproxy 双向 MSS 钳制的 TCP 流量走 `0x00` 单片直达，超过单条 QUIC DATAGRAM 的大帧（如 1500 MTU 非 TCP 包）自动使用私有 `0x01` 头做均衡 2 分片传输（不触碰 IP 分片）；
- 由于 `unkernel` 已支持命令行直接启动运行，vproxy **不再提供静态文件托管（webroot）**，仅专注于纯二层报文传输，因此将该资源命名为 **`web-transport`（简称 `wt`）**，并将其作为 `Switch` 的直接子资源管理（与 `tap`、`tun`、`fubuki`、`xdp`、`vlan-adaptor` 同级）。

核心需求如下：

1. 支持在 `Switch` 下添加、查询、删除 `web-transport`（简称 `wt`）对象，并通过 `vrf` 参数指定每个会话自动创建的 `ProgramIface` 归属的虚拟网络（VRF）。
2. 每个 `web-transport` 绑定一个 UDP `IPPort` 作为 HTTP/3 监听端口，仅处理 WebTransport Extended CONNECT（默认路径 `/net`）与 HTTP/3 DATAGRAM 收发包，非 WebTransport HTTP 请求返回 `405 Method Not Allowed`。
3. 每有一个 WebTransport 会话初始化完成，自动在 `Switch` 中插入一个归属于指定 `vrf` 的 `ProgramIface`（`program:wt:<alias>:<seq>`），与该 WebTransport 会话建立 **1:1 双向转发绑定**（对端入包注入 `ProgramIface` 进入 VSwitch；VSwitch 发往该 `ProgramIface` 的出包转发到对应 WebTransport 会话）。
4. 当 WebTransport 正常关闭、流被 reset、底层 QUIC 连接断开/超时、或手动 `remove iface` / `remove wt` / `Switch.destroy()` 时，自动移除对应的 `ProgramIface`、清理所有 VRF 的 MAC 表项，并**级联删除挂在该 `ProgramIface` 下的全部子接口**（例如 `VLanAdaptorIface` `vlan.<id>@program:wt:<alias>:<seq>`）。
5. 提供完整的 CLI 命令、证书引用保护与配置持久化能力（支持 `vrf`、`bind`、`cert-key` 及可选 `timeout`）。

---

## 2. 总体架构与职责映射

### 2.1 从 `unkernel-server-transport` 到 vproxy VSwitch 的映射

| `unkernel-server-transport` 原组件 | vproxy 对应组件与演进 |
| --- | --- |
| `server/bridge.go`（`l2Bridge` 二层学习网桥） | 复用 vproxy `Switch` + `VirtualNetwork`（`MacTable`、`EthernetInput`、`UnicastInput`、`BroadcastOutput`、`FloodOutput`） |
| `server/tap_linux.go`（独立 TAP 口） | 复用 vproxy 现有 `TapIface` / `TunIface` / `XDPIface` / `RemoteSwitchIface` / `Fubuki` / `VLanAdaptorIface` / 合成 `IPMac` 等任意接口 |
| `server/main.go`（`webtransport-go` + `http3.Server`） | `io.vproxy.vswitch.webtransport.WebTransport`，基于 `QuicEndpoint` + `H3Session` 承载纯 HTTP/3 WebTransport 数据面（无静态文件托管） |
| `bridgePort`（每个客户端会话一个网桥端口） | 自动插入的 `ProgramIface`（`program:wt:<alias>:<seq>`），与 `WebTransportSession` 1:1 绑定，支持挂载 `VLanAdaptorIface` 等子接口 |
| `server/chunk.go`（QUIC DATAGRAM 无重传分片/重组） | 精简为 `WebTransportDatagramCodec`：保留不透明 L2 私有头格式，`0x00` 单片直通 + `0x01` 均衡 2 分片/重组（支持 1500 MTU 大帧与 IPv6，不碰 IP 分片）；配合通用 `IfaceParams.maxMss` 双向钳制 TCP SYN/SYN-ACK，使 TCP 流量无需分片 |
| `server/checksum.go`（`kwnet` HW_CSUM 补齐 + TSO 分段） | **不重新实现**：HW_CSUM 补齐复用 vproxy 已有 `csumRecalc` 机制（`CSumRecalcType.all` + 各 Packet 类既有算法）；TSO/GSO 特性在 guest 侧关闭，由 guest 自行拆包，服务端不做分段 |

### 2.2 数据流与控制流总览

```mermaid
flowchart LR
    subgraph Client["WebTransport 客户端 (Unkernel CLI / 浏览器)"]
        Kwnet["Linux kwnet (L2 帧)"]
        WTClient["WebTransportNetDevice (0x00 单帧 / 0x01 2分片)"]
        Kwnet <--> WTClient
    end

    subgraph VProxy["vproxy Switch EventLoop (单线程数据面)"]
        UDP["QuicEndpoint (UDP bind IPPort, ALPN=h3)"]
        H3["WebTransportH3Conn (H3Session)"]
        WT["WebTransportSession (1:1 会话)"]
        Codec["WebTransportDatagramCodec (0x00/0x01 2分片) + csumRecalc=all"]
        PIface["ProgramIface (program:wt:alias:seq, vrf=N, mtu=1500, max-mss=1080)"]
        VlanSub["子接口 (如 vlan.10@program:wt:alias:seq)"]
        SW["Switch NodeGraph + VirtualNetwork (VRF)"]
        Other["同 Switch 接口 (其他 WT ProgramIface / TapIface / TunIface / 合成 IP)"]

        UDP <--> H3
        H3 <-->|Extended CONNECT /net + H3 DATAGRAM| WT
        WT <--> Codec
        Codec <--> PIface
        PIface -.->|级联生命周期| VlanSub
        PIface <--> SW
        VlanSub <--> SW
        SW <--> Other
    end

    WTClient <-->|"QUIC DATAGRAM (无重传)"| UDP
```

---

## 3. 基础层能力（`:base` 与 `quiche`）

vproxy 基于 `submodules/quiche`（`0.30.1-modified` 分支）与 [QuicEndpoint.java](../base/src/main/java/io/vproxy/base/quic/QuicEndpoint.java)、[QuicConnection.java](../base/src/main/java/io/vproxy/base/quic/QuicConnection.java)、[H3Session.java](../base/src/main/java/io/vproxy/base/quic/h3/H3Session.java) 提供了完整的 HTTP/3 WebTransport 底座：

### 3.1 Quiche HTTP/3 `SETTINGS` 扩展

客户端发起 WebTransport 前会检查服务端 HTTP/3 `SETTINGS` 帧是否宣告支持 WebTransport，服务端下发以下组合：

| Setting 名称 | ID | 值 | 适用规范 / 客户端 |
| --- | --- | --- | --- |
| `SETTINGS_ENABLE_CONNECT_PROTOCOL` | `0x08` | `1` | RFC 9220（`enable_extended_connect(true)`） |
| `SETTINGS_H3_DATAGRAM` / `00` | `0x33` / `0x276` | `1` | RFC 9297（开启 `enable_dgram` 后 quiche 自动发送） |
| `SETTINGS_ENABLE_WEBTRANSPORT` | `0x2b603742` | `1` | `draft-ietf-webtrans-http3-02`（Chromium / Node `@fails-components/webtransport` / Firefox） |
| `SETTINGS_WEBTRANSPORT_MAX_SESSIONS` | `0xc671706a` | `64` | `draft-ietf-webtrans-http3-07+`（单连接最大会话数） |

该能力通过 `submodules/quiche` 导出的 `quiche_h3_config_set_additional_settings`、`vpquiche_h3_config_set_additional_settings`、`PNIQuicheH3Config` 及 `QuicConnection.createHttp3Session(listener, H3ConfigOptions)` 暴露。

### 3.2 QUIC 连接级 Keepalive（`send_ack_eliciting`）

guest 空闲时可能长时间不发送 L2 帧。通过 `vpquiche_conn_send_ack_eliciting` / `QuicConnection.sendAckEliciting()` 在存在活跃 WebTransport 会话期间按 `keepAliveMs`（默认 15s）主动发送 QUIC PING：

- 对端存活时维持 NAT 映射与空闲会话不断开；
- 对端异常崩溃或静默断网时，通过 PTO 或 `idleTimeoutMs` 快速收敛断连并清理 `ProgramIface`。

### 3.3 `H3Session` 与 QUIC 传输参数

- `H3Session.maxDatagramPayloadLength(long streamId)`：读取 `quiche_conn_dgram_max_writable_len()` 并扣除 Quarter Stream ID varint 长度，供发送侧准确计算单条 DATAGRAM 可用负载；
- `WebTransport` 构造 `QuicConfig` 时显式配置 `idleTimeoutMillis`（默认 60s）、`maxStreamsBidi = 128`、`maxStreamsUni = 100`、`maxData = 16 MiB`、`maxStreamData = 4 MiB`、`enableDatagram(512, 512)`，并启用 Retry（`true`）。

---

## 4. VSwitch 与 `ProgramIface` 集成设计（`:core`）

### 4.1 `Switch` 直接持有 `WebTransport` 对象

`web-transport` 挂在 `Switch` 子层级（与 `tap`、`tun`、`fubuki`、`xdp`、`vlan-adaptor` 对齐），不再归属于某个 `VirtualNetwork` 对象，而是通过 `vrf` 参数指定其创建的 `ProgramIface` 所绑定的 VRF ID：

在 [Switch.java](../core/src/main/java/io/vproxy/vswitch/Switch.java) 中维护：

- `private final Map<String, WebTransport> webTransports = new LinkedHashMap<>();`（按 `alias` 唯一索引）
- 对外方法：
  - `public WebTransport addWebTransport(String alias, int vrf, IPPort bindAddress, CertKey certKey, WebTransportOptions options) throws AlreadyExistException, XException`
  - `public void delWebTransport(String alias) throws NotFoundException`
  - `public WebTransport getWebTransport(String alias) throws NotFoundException`
  - `public List<WebTransport> getWebTransports()`
- `Switch.stop()` 在 `cancelEventLoop()` 之前调用 `stopWebTransports()`，统一销毁全部 `WebTransport` 对象并级联移除其会话 `ProgramIface` 及子接口。

约束校验：
- 同一 `Switch` 内 `alias` 不可重复（抛 `AlreadyExistException("web-transport", alias)`）；
- UDP `bindAddress` 已被占用时，由 `QuicEndpoint.bind` 抛出异常并清理 `QuicConfig`，不留半初始化状态；
- `QuicConfig.isNativeSupported()` 为 `false` 时抛出明确异常提示缺少 `vpquiche` 原生库；
- `Switch` 未绑定运行中的 `SelectorEventLoop` 时拒绝添加；
- `vrf` 参数与 `add tap` / `add tun` / `add xdp` 保持一致，允许按整数 VRF ID 配置，数据面按 `pkb.vrf` 动态查表转发。

### 4.2 线程模型与无死锁设计

- `WebTransport` 的 `QuicEndpoint` 直接绑定在 `Switch` 的 `SelectorEventLoop`（`switchLoop`）上（使用宿主 `FDProvider.get().getProvided()`）；
- **零跨线程拷贝与零锁数据面**：WebTransport 收到 DATAGRAM → `WebTransportDatagramCodec`（`0x00` 单片直通 / `0x01` 2 分片重组）→ 注入 `ProgramIface`（`csumRecalc=all`、入/出向双向 `max-mss` 钳制）→ `Switch` NodeGraph 转发 → 发送到目标 `TapIface` / `VLanAdaptorIface` / 其他会话的 `ProgramIface` → 编码并写回 `H3Session.trySendDatagram`，全链路在同一 `switchLoop` 线程内同步完成；
- **循环内无阻塞复用既有 API**：`Switch.blockAndAddPersistentIface` 在当前线程已是 `switchLoop` 时直接同步注册网口，不创建 `BlockCallback` 也不阻塞；`Switch.addProgramIface(String alias, int vrf, ProgramIface.Factory factory)` 允许传入 `(alias, vrf) -> new XxxProgramIface(...)` 工厂，`WebTransportSession.attach()` 直接通过 `(alias, vrf) -> new WebTransportIface(alias, vrf, this)` 挂载；
- **控制面安全跨线程**：CLI 执行 `add web-transport` / `remove web-transport` 时，通过 `BlockCallback` + `switchLoop.runOnLoop(...)` 将 `QuicEndpoint.bind` / `WebTransport.destroy` 投递到 `switchLoop` 同步等待完成；若调用方已在 `switchLoop` 或 `loop.isClosed()`（如 `EventLoopGroup.close()`），则直接同步执行。

### 4.3 `WebTransportIface`（`extends ProgramIface`）与子接口级联删除

在 [ProgramIface.java](../core/src/main/java/io/vproxy/vswitch/iface/ProgramIface.java) 与 [WebTransportIface.java](../core/src/main/java/io/vproxy/vswitch/webtransport/WebTransportIface.java) 中：

1. **轻量基类扩展**：`ProgramIface` 统一改为按 `int vrf` 构造（不再强绑 `VirtualNetwork`，与 `TapIface`/`TunIface` 一致），提供函数式接口 `ProgramIface.Factory`（`(alias, vrf) -> ProgramIface`）与 `protected ProgramIface(String alias, int vrf, boolean initReceiveQueue)`（子类传 `false` 不分配无用的 `receivedPackets` 队列）；`Switch.addProgramIface(alias, vrf)` 一行委托给 `addProgramIface(alias, vrf, ProgramIface::new)`。
2. **专用子类 `WebTransportIface extends ProgramIface`**：
   - `sendPacket(PacketBuffer pkb)` 直接调用 `session.sendToPeer(pkb)`（无 `volatile` / 回调分发开销）；
   - `destroy()` 直接通知 `session.onIfaceDestroyed()`（在运维手动 `remove iface` 时反向关闭 WebTransport 流）；
   - 预缓存 `name()`（`program:wt:<wtAlias>:<sessionSeq>`）与 `toStringExtra()`（`,vrf:<vrf>`），并复用 `WebTransport` 单线程 `switchLoop` 上的 `rxScratch` / `txScratch` 缓冲区（对齐 `TapIface` 零每包数组分配模式）。
3. **命名约定**：
   - 会话 `WebTransportIface` 的 `alias` 为 `wt:<wtAlias>:<sessionSeq>`，`name()` 返回 `program:wt:<wtAlias>:<sessionSeq>`，`toStringExtra()` 返回 `,vrf:<vrf>`；
   - `Shutdown.switchInterfaceRequiresSaving(iface)` 对 `ProgramIface`（含 `WebTransportIface`）返回 `false`（连带挂在它上面的 `VLanAdaptorIface` 也不会写入 `vproxy.last`）。
4. **子接口级联删除保证**：
   - 当 `ProgramIface` 被移除时（无论来自客户端关闭/超时触发的 `triggerDownOnLoop()` → `Switch.utilRemoveIface(iface)`，还是 CLI `remove iface` 触发的 `Switch.delIface()` → `utilRemoveIface(iface)`，抑或 `remove wt` / `Switch.stop()`）：
     1. `Switch.utilRemoveIface(programIface)` 从 `ifaces` 移除该接口、取消其 `IfaceTimer`、对 `Switch` 内**所有 VRF** 的 `macTable` 执行 `disconnect(programIface)`，并调用 `programIface.destroy()`；
     2. `ProgramIface.destroy()` 调用 `super.destroy()`（`Iface.destroy()`），遍历 `new ArrayList<>(vlanIfaces.values())` 逐一调用 `vlan.destroy()`；
     3. 每个 `VLanAdaptorIface.destroy()` 将自身从父接口 `vlanIfaces` 移除后调用 `callback.alertDeviceDown(this)` → `Switch.utilRemoveIface(vlan)`，从 `ifaces` 移除该子接口、取消其 timer、清理所有 VRF（包括 VLAN 子接口所属的另一 VRF）中的 MAC 表项，并通知 `IfaceWatcher`；
     4. 作为通用兜底，`Switch.utilRemoveIface(iface)` 在 `iface.destroy()` 之后还会扫描 `ifaces` 中所有 `sub instanceof SubIface s && s.getParentIface() == iface` 的剩余子接口并递归调用 `utilRemoveIface(sub)`，确保任何实现 `SubIface` 的子接口都不会残留。

---

## 5. `io.vproxy.vswitch.webtransport` 模块详细设计

在 `:core` 模块提供包 `io.vproxy.vswitch.webtransport`（并在 `core/src/main/java/module-info.java` 导出），包含以下 5 个核心类：

| 类名 | 职责 |
| --- | --- |
| `WebTransport` | 挂在 `Switch` 下的主对象；管理 `vrf`、绑定地址、证书加载与临时文件清理、`QuicEndpoint`、全部连接与活跃 WebTransport 会话表 |
| `WebTransportOptions` | 可选调优参数（`wtPath` 默认 `"/net"`、`idleTimeoutMs` 默认 `60_000`、`keepAliveMs` 默认 `15_000`、`maxDatagramPayload` 默认 `1180`、`maxSessions` 默认 `256`、`mtu` 默认 `1500`、`maxMss` 默认 `0` 自动按 `maxDatagramPayload - 100` 推导） |
| `WebTransportH3Conn` | 单条 `QuicConnection` 上的 HTTP/3 调度器；仅接受 WebTransport Extended CONNECT（其他方法返回 `405`），分发 DATAGRAM/Capsule，驱动连接级 keepalive |
| `WebTransportSession` | 单个 WebTransport 会话与单个 `WebTransportIface`（`program:wt:<alias>:<seq>`）的 1:1 绑定对象；管理收发包转发、Capsule 处理与幂等生命周期清理 |
| `WebTransportIface` | `ProgramIface` 轻量子类；不分配接收队列，复用 `WebTransport` 单线程 RX/TX 缓冲区，直接将出向包和销毁事件路由至所属 `WebTransportSession` |
| `WebTransportDatagramCodec` | 私有头不透明 L2 帧编解码器：小帧与 TCP 走 `0x00` 单片，超单条 DATAGRAM 的大帧（最高 1500 MTU）自动均衡拆为 2 片 `0x01` 并在对端无重传重组 |

### 5.1 WebTransport 握手与会话生命周期（1:1 `ProgramIface`）

```mermaid
sequenceDiagram
    participant C as 客户端 (Unkernel CLI / 浏览器)
    participant H3 as WebTransportH3Conn (H3Session)
    participant WT as WebTransportSession
    participant SW as Switch / VirtualNetwork

    C->>H3: QUIC + TLS 1.3 (ALPN=h3, max_datagram_frame_size)
    H3-->>C: HTTP/3 SETTINGS (0x08=1, 0x33=1, 0x2b603742=1, 0xc671706a=64)
    C->>H3: HEADERS (stream S): :method=CONNECT, :protocol=webtransport, :path=/net
    H3->>H3: 校验 path、会话上限、peer datagram 能力
    H3-->>C: HEADERS (stream S, fin=false): :status=200 [, sec-webtransport-http3-draft=draft02]
    H3->>H3: enableDatagram(S, true)
    H3->>WT: 创建 WebTransportSession(streamId=S)
    WT->>SW: addProgramIface("wt:wt0:1", vrf=N, (a, v) -> new WebTransportIface(a, v, this))
    Note over WT,SW: WebTransport 初始化完成，1:1 ProgramIface 就绪

    loop L2 双向收发 (无重传)
        C->>H3: QUIC DATAGRAM [QuarterStreamId(S/4)][0x00 frame / 0x01 chunk]
        H3->>WT: EventType.DATAGRAM(S, payload)
        WT->>WT: WebTransportDatagramCodec 解码/2分片重组
        WT->>SW: programIface.injectEtherFrameOnLoop(frame)（csumRecalc=all）
        SW-->>WT: programIface.sendPacket(pkb)
        WT->>WT: pkb.pkt.getRawPacket(0)（自动补齐校验和）-> 0x00 / 0x01 编码
        WT->>H3: trySendDatagram(S, dgram)
        H3-->>C: QUIC DATAGRAM [QuarterStreamId(S/4)][dgram]
    end

    alt 客户端关闭 / FIN / RESET / CLOSE Capsule / QUIC 超时
        C--xH3: FIN / RESET / idle_timeout 触发 onClosed
        H3->>WT: close(reason, false)
        WT->>SW: programIface.triggerDownOnLoop() -> utilRemoveIface
        Note over SW: 移除 ProgramIface + 级联删除 VLAN 等子接口 + 清理全 VRF MacTable
    else 运维手动 remove iface / remove wt / Switch.destroy
        SW->>WT: programIface.destroy() -> 级联销毁子接口 -> onDestroy()
        WT->>H3: disableDatagram(S) + 发送 CLOSE Capsule/FIN 或 reset(S)
    end
```

#### 握手与关闭校验清单

1. **请求识别**：
   - 仅接受 `:method = CONNECT` 且 `:protocol = webtransport`，其他 HTTP/3 请求（如 `GET` / `HEAD` / `POST`）统一返回 `405 Method Not Allowed`（`fin = true`）；
   - `:path` 去除 `?query` 后必须匹配 `wtPath`（默认 `"/net"`），不匹配返回 `404`；
   - 活跃会话数达到单连接上限（`64`）或 `maxSessions`（默认 `256`）返回 `503`；
   - 对端未开启 HTTP/3 DATAGRAM 返回 `400`。
2. **Draft 兼容头**：若请求携带 `sec-webtransport-http3-draft02`，响应附带 `sec-webtransport-http3-draft: draft02`，并以 `fin = false` 保持 CONNECT 流打开。
3. **CONNECT 流上的 Capsule 处理**：按 RFC 9297 解析变长 `[type(varint)][len(varint)][value]`；收到 `CLOSE_WEBTRANSPORT_SESSION`（`0x2843`）立即关闭会话；单会话 Capsule 缓存上限 4 KiB。
4. **断开与超时全路径收敛**：所有终止路径均汇入幂等的 `WebTransportSession.close(String reason, boolean fromIfaceDestroy)`，确保 `ProgramIface`、挂在其上的所有 `SubIface`（如 `VLanAdaptorIface`）以及所有 VRF 中相关 MAC 表项同步清理。

---

### 5.2 二层数据包格式、双向 `max-mss` 与 `kwnet` 卸载处理

#### 5.2.1 无重传 DATAGRAM 私有封装：`0x00` 单帧 + `0x01` 自动 2 分片

HTTP/3 DATAGRAM（RFC 9297）剥离外层 Quarter Stream ID varint 前缀后，客户端 `WebTransportNetDevice` 与服务端 `WebTransportDatagramCodec` 之间采用不透明 L2 私有协议头（绝不触碰 IP 头与 IP 分片，真实 IP 分片原样透传）：

1. **单片包（`0x00`，头长 1 字节）** — 用于所有满足 `1 + frame.length <= effectiveMax` 的帧（含全部经 `max-mss` 钳制的 TCP 流量）：

```text
 0      1                                              N
+------+------------------------------------------------+
| 0x00 |            raw L2 Ethernet frame ...           |
+------+------------------------------------------------+
```

2. **2 分片包（`0x01`，头长 5 字节）** — 用于超出单条 QUIC DATAGRAM 的大帧（如 1500 MTU 的非 TCP 帧 `1514B`，满足 `frame.length <= 2 * (effectiveMax - 5)`），发送侧自动均衡切分为 2 片（例如 `757B + 757B`，每片带 5B 头共 `762B`）：

```text
 0      1          2          3          4          5                    M
+------+----------+----------+----------+----------+---------------------+
| 0x01 | frameId (u16 BE)    | chunkIdx | total    |   frame slice ...   |
+------+----------+----------+----------+----------+---------------------+
```

- **重组护栏（无重传）**：单会话最多缓存 `MAX_REASM_ENTRIES = 64` 个未完成 `frameId`（超限按 FIFO 淘汰最旧项），单条未完成项超时 `REASM_TTL_MS = 250ms` 自动丢弃，重组总长度上限 `MAX_REASM_FRAME_SIZE = 2048B`；非 `0x00`/`0x01`、非法 `totalChunks != 2` 或超长帧直接丢弃并累加 `rxDrops`。
- **出向发送策略**：取 `effectiveMax = Math.min(wt.options.maxDatagramPayload, h3Session.maxDatagramPayloadLength(streamId))`，超过 2 片上限或 `trySendDatagram` 返回非 `QUEUED` 时立即丢弃并累加 `txDrops` 与 `iface.statistics.txErr`；返回 `CLOSED` 时关闭会话。

#### 5.2.2 通用接口 `max-mss` 双向 TCP SYN 钳制

- `IfaceParams.maxMss`（默认 `0` 禁用，范围 `0..65535`）对所有 `Iface` 通用；
- `SwitchUtils.checkAndUpdateMss(PacketBuffer, Iface)` 同时考虑 `baseMTU` 与 `maxMss` 取较小值，在 `Switch` 入向与出向双向钳制 IPv4/IPv6 TCP `SYN` / `SYN-ACK`；
- `WebTransportSession.attach()` 自动设置会话 `ProgramIface` 的 `baseMTU = 1500`、`maxMss = Math.max(536, effectiveMax - 100)`（默认 `1080`）、`csumRecalc = all`，使 IPv4/IPv6 TCP 报文始终落在单个 `0x00` QUIC DATAGRAM 内直达，无需分片；
- 同时支持在 `add switch`、`update switch`、`update iface` 中显式配置 `max-mss <0..65535>`。

#### 5.2.3 入向 `kwnet` 硬件卸载与出向序列化

- 会话 `ProgramIface` 设置 `csumRecalc = CSumRecalcType.all`，入向部分校验和帧由 vproxy 既有 `Packet` 校验和算法在出向 `getRawPacket(0)` 时自动补齐；
- guest 侧关闭 TSO/GSO，服务端不做分段；
- 出向发往对端时通过 `pkb.pkt.getRawPacket(0)` 序列化完整以太网帧（含 `VLanAdaptorIface` 打上的 802.1Q VLAN Tag）。

---

## 6. 命令行与配置持久化设计（`:app`）

### 6.1 资源层次与命令语法

在 `ResourceType.java` 中定义 `wt("web-transport")`，挂在 `ResRelation(ResourceType.sw)` 下（与 `tap`、`tun`、`fubuki`、`xdp`、`vlan-adaptor`、`umem` 同级）：

#### 完整命令清单

1. **添加 `web-transport` 到指定 `Switch`**：
   ```bash
   add web-transport <alias> to switch <sw> vrf <vrf> bind <ip:port> cert-key <ck> [timeout <ms>]
   # 简写示例：
   add wt wt0 to sw sw0 vrf 1 bind 0.0.0.0:4433 ck ck0
   ```
   校验规则（`ModuleCommands.kt` + `WebTransportHandle`）：
   - `vrf`（必填）：经 `VrfParamHandle.check(it)` 校验为合法整数，表示自动创建的 `ProgramIface` 所属 VRF；
   - `bind`（必填）：解析合法 UDP `IPPort`（不允许 `sock:` UDS 路径，端口范围 `1..65535`，支持 IPv4、IPv6 及 `0.0.0.0` / `::` 通配绑定）；
   - `cert-key`（必填）：从 `Application.get().certKeyHolder.get(ckName)` 获取已存在的 `CertKey`；
   - `timeout`（可选）：正整数毫秒，默认 `60000`，最小 `5000`。

2. **列出 `Switch` 内的 `web-transport` 名称**：
   ```bash
   list web-transport in switch <sw>
   # 简写：ls wt in sw sw0
   ```
   输出示例：
   ```text
   wt0
   ```

3. **列出 `Switch` 内 `web-transport` 详细信息**：
   ```bash
   list-detail web-transport in switch <sw>
   # 简写：ll wt in sw sw0
   ```
   输出示例：
   ```text
   wt0 -> vrf 1 bind 0.0.0.0:4433 cert-key ck0 wt-path /net timeout 60000 sessions 2
   ```

4. **从 `Switch` 中移除 `web-transport`**：
   ```bash
   remove web-transport <alias> from switch <sw>
   # 简写：rm wt wt0 from sw sw0
   ```
   行为：停止 HTTP/3 监听，关闭全部活跃 WebTransport 会话，并自动移除所有由该 `web-transport` 创建的 `ProgramIface` 及其子接口。

5. **查看、配置子接口与踢出单个会话**：
   ```bash
   list-detail iface in switch sw0
   # 示例输出包含：
   # program:wt:wt0:1 -> program:wt:wt0:1,vrf:1 index 3 mtu 1500 max-mss 1080 flood allow csum-recalc all enabled ...

   # 可为会话 ProgramIface 添加 VLAN 子接口（父接口删除时会自动级联删除）：
   add vlan 10@program:wt:wt0:1 to switch sw0 vrf 2

   # 手动踢掉某个会话（同时级联删除 vlan.10@program:wt:wt0:1 并关闭客户端流）：
   remove iface program:wt:wt0:1 from switch sw0
   ```

### 6.2 证书引用保护与配置持久化

1. **`CertKeyHandle.preRemoveCheck(Command cmd)`**：
   - 遍历 `Application.get().switchHolder` → 每个 `Switch.getWebTransports()`，若存在引用待删除 `cert-key` 的 `web-transport`，拒绝删除并抛出 `XException("cert-key <name> is used by web-transport <alias> in switch <sw>")`。
2. **`Shutdown.currentConfig()` 配置保存与恢复**：
   - 在每个 `Switch` 的 VRF 块之后输出 `web-transport` 重建命令：
     ```java
     for (var wt : sw.getWebTransports()) {
         if (!certKeyNames.contains(wt.certKey.alias)) {
             Logger.warn(LogType.IMPROPER_USE, "the cert-key " + wt.certKey.alias + " already removed");
             continue;
         }
         cmd = "add web-transport " + jsonstr(wt.alias)
             + " to switch " + jsonstr(sw.alias)
             + " vrf " + wt.vrf
             + " bind " + wt.bindAddress.formatToIPPortString()
             + " cert-key " + jsonstr(wt.certKey.alias);
         if (wt.options.idleTimeoutMs != WebTransportOptions.DEFAULT_IDLE_TIMEOUT_MS) {
             cmd += " timeout " + wt.options.idleTimeoutMs;
         }
         commands.add(cmd);
     }
     ```
   - `ProgramIface` 及挂载其上的 `VLanAdaptorIface` 均不被 `switchInterfaceRequiresSaving` 保存，避免重启后残留失效的动态会话接口。
3. **`HelpCommand.java`**：
   - 注册 `ResMan.wt("web-transport", "wt", ...)`，提供 `man web-transport` / `man wt` 完整用法与示例。

---

## 7. 证书加载与资源生命周期矩阵

1. **`CertKey` 到 `QuicConfig` 的安全桥接**：
   - 调用 `certKey.ensureCertKeyFile()` 获取 `(certFilePath, keyFilePath)` 加载到 `QuicConfig`，若为新生成的临时文件，在 `finally` 中立即删除，不留私钥残留。
2. **级联清理矩阵**：

| 触发事件 | 清理动作 |
| --- | --- |
| 客户端关闭 WebTransport（FIN / CLOSE Capsule / RESET） | 移除对应的 `ProgramIface`，**级联删除其所有子接口（如 `VLanAdaptorIface`）**，全 VRF `MacTable` 立即删除相关 MAC 记录 |
| 客户端静默断网 / 进程被杀 | Keepalive PING 触发 PTO 失败或 `idleTimeoutMs` 到期 → `QuicEndpoint.onClosed` → 关闭该连接上所有 `WebTransportSession`，移除 `ProgramIface` 及子接口 |
| 运维手动 `remove iface program:wt:...` | `Switch.utilRemoveIface` 移除父接口并**级联销毁全部子接口**，`ProgramIface.destroy()` 回调关闭对应 WebTransport CONNECT 流 |
| `remove web-transport <alias> from switch <sw>` | 关闭该 `WebTransport` 下全部会话（移除全部 `ProgramIface` 及其子接口），关闭 `QuicEndpoint` 与 `QuicConfig` |
| `Switch.stop()` / `Switch.destroy()` | 在 `cancelEventLoop()` 前销毁全部 `WebTransport`（释放 UDP 端口与所有会话接口及子接口） |

---

## 8. 模块与文件清单

| 模块 | 文件 | 说明 |
| --- | --- | --- |
| `submodules/quiche` | `quiche/src/h3/ffi.rs`、`quiche/include/quiche.h` | 导出 `quiche_h3_config_set_additional_settings` C FFI（`0.30.1-modified` 分支） |
| `:pni-template` | `pni-template/src/main/java/io/vproxy/quiche/Quiche.java` | `setAdditionalSettings` 与 `sendAckEliciting` PNI 绑定 |
| `:base` | `base/src/main/c/quiche/vpquiche.{h,c}` + generated/graal、`QuicConnection.java`、`H3Session.java` | C shim、`H3ConfigOptions`、`sendAckEliciting()`、`maxDatagramPayloadLength(streamId)` |
| `:core` | `IfaceParams.java`、`ProgramIface.java`、`VLanAdaptorIface.java`、`Switch.java`、`SwitchUtils.java` | 通用 `maxMss`、按 `vrf` 构造 `ProgramIface`、非阻塞 `Handler`/`injectEtherFrameOnLoop`/`triggerDownOnLoop`、`Switch` 管理 `webTransports`、子接口级联删除 |
| `:core` | `core/src/main/java/io/vproxy/vswitch/webtransport/*` | `WebTransport`、`WebTransportOptions`、`WebTransportH3Conn`、`WebTransportSession`、`WebTransportDatagramCodec` |
| `:core` | `core/src/main/java/module-info.java` | 导出 `io.vproxy.vswitch.webtransport` |
| `:app` | `ResourceType.java`、`Param.java`、`MaxMssHandle.java`、`IfaceParamsHandleHelper.java`、`WebTransportHandle.java`、`ModuleCommands.kt`、`CertKeyHandle.java`、`Shutdown.java`、`HelpCommand.java` | 注册 `web-transport`（`wt`）命令、`vrf`/`bind`/`max-mss` 参数、证书引用保护、持久化与手册 |
| `:test` | `TestWebTransportUnit.java`、`TestWebTransportVSwitch.java`、`TestCommand.java`、`TestSwitch.java`、`VSuite.java` | 编解码/参数校验单测、VSwitch + Quiche 集成测试（含 VLAN 子接口级联删除）、CLI 语法单测 |

---

## 9. 自动化测试与真实 CLI 联调指南

### 9.1 自动化测试矩阵

| 类别 | 覆盖用例 |
| --- | --- |
| DATAGRAM 编解码与参数校验（`TestWebTransportUnit`） | 单帧 `0x00` 编解码、1500 MTU（`1514B`）均衡 2 分片 `0x01` 乱序/重复片/TTL 超时重组、非法 `total != 2` 与超 2 片大帧丢弃、`WebTransportHandle` 的 `bind`/`timeout` 校验 |
| VSwitch + H3 集成测试（`TestWebTransportVSwitch`） | 非 WebTransport `GET` 返回 `405`、错误路径返回 `404`；双会话创建 `program:wt:wt0:1`/`2` 与 ARP/L2 转发；`csumRecalc=all`/`baseMTU=1500`/`maxMss=1080` 与部分校验和补齐；双向 IPv4/IPv6 TCP SYN/SYN-ACK MSS 钳制；1514B 双向 2 分片收发；**挂载 `VLanAdaptorIface` 后经客户端 FIN、手动 `delIface`、`delWebTransport`、QUIC idle 超时全部路径级联删除子接口并清理多 VRF MAC 表**；`EventLoopGroup.close()` 无死锁销毁 |
| CLI 语法测试（`TestCommand`） | `add/list/list-detail/remove web-transport`（含 `wt` 简写、`vrf` 参数），拒绝已移除的 `path` 参数，`max-mss` 参数保存/恢复 |

### 9.2 WSL2（`Ubuntu-WSL2`）TAP + 真实 CLI 联调示例

1. 在 `Ubuntu-WSL2` 中启动带 root 权限的 `vproxy`（加载容器/WSL 内编译的 `libvfdposix.so` 与 `libvpquiche.so`）：

```bash
# 启动 vproxy（交互式控制台或配合 resp-controller）
sudo java -Dvfd=posix -Djava.library.path=/path/to/native -jar build/libs/vproxy.jar
```

2. 在 vproxy CLI 中配置证书、Switch、VRF、TAP 与 `web-transport`：

```bash
# 1. 添加证书
add cert-key wt-cert cert /tmp/wt-cert.pem key /tmp/wt-key.pem

# 2. 创建 switch 与 vrf
add switch sw0
add vrf 1 to switch sw0 v4network 10.10.0.0/24 v6network fd00:10:10::/64

# 3. 添加宿主机 TAP 接口（post-script 配置 10.10.0.1/24 与 fd00:10:10::1/64 并 up）
add tap kwtap0 to switch sw0 vrf 1 post-script /tmp/setup-kwtap0.sh

# 4. 在 switch 下添加 web-transport，指定接入到 vrf 1
add wt wt0 to sw sw0 vrf 1 bind 0.0.0.0:4433 ck wt-cert

# 5. 查看状态
ls wt in sw sw0
ll wt in sw sw0
ll iface in sw sw0
```

3. 使用 `unkernel` Node.js CLI 直连 vproxy 的 HTTP/3 WebTransport 端口：

```bash
node --experimental-wasm-jspi js/cli.ts \
  --net-wt https://<wsl2-ip>:4433/net \
  --net-wt-insecure \
  --user root --mem 512
```

4. 在 guest Linux 终端内配置 IP 并验证连通性：

```bash
ip link set eth0 up
ip addr add 10.10.0.2/24 dev eth0
ip -6 addr add fd00:10:10::2/64 dev eth0
ping -c 3 10.10.0.1
ping -c 3 -s 1472 -M do 10.10.0.1
ping -6 -c 3 fd00:10:10::1
```

5. 在 vproxy CLI 中验证动态 `ProgramIface` 与 VLAN 子接口级联删除：

```bash
ll iface in sw sw0
# 出现 program:wt:wt0:1,vrf:1 ... mtu 1500 max-mss 1080 ...

add vrf 2 to switch sw0 v4network 10.20.0.0/24
add vlan 10@program:wt:wt0:1 to switch sw0 vrf 2
ll iface in sw sw0
# 同时出现 program:wt:wt0:1 与 vlan.10@program:wt:wt0:1

# 在 guest 中执行 poweroff 退出后，再次查看：
ll iface in sw sw0
# program:wt:wt0:1 与 vlan.10@program:wt:wt0:1 均已自动移除
```
