# AGENTS.md

## 构建与测试

- 需要 JDK 22（`sourceCompatibility = 22`）。
- Windows 上建议在 Git Bash 中执行 `./gradlew`。
- 构建脚本区分平台：Linux/macOS 使用 `Makefile`，Windows 使用根目录 `make.ps1`；修改构建脚本时，`Makefile` 和 `make.ps1` 要同步修改。

### 必须使用 --no-daemon

本机环境下 gradle daemon 会卡死（症状：构建长时间无输出、不结束）。
所有 gradle 命令都加 `--no-daemon`。如果已经卡住，先执行 `./gradlew --stop`
停掉 daemon，再用 `--no-daemon` 重跑。参考耗时：增量编译 + 单测约 15~40 秒，
超过 5 分钟无输出即可判定为卡死。

### 编译

```bash
# 编译某个模块（base / core / extended / lib / app ...）
./gradlew --no-daemon :extended:compileJava

# 编译测试代码（会连带编译所有依赖模块）
./gradlew --no-daemon :test:compileTestJava
```

### 跑测试

```bash
# 跑单个测试类
./gradlew --no-daemon :test:runSingleTest -Dcase=io.vproxy.test.cases.TestSwitch

# 只跑单个方法（可选）
./gradlew --no-daemon :test:runSingleTest -Dcase=io.vproxy.test.cases.TestSwitch -Dmethod=transparentIpRange

# 跑全部测试（runTest 会先 clean，较慢；也可单独跑 runSuite 或 runCI）
./gradlew --no-daemon :test:runTest
```

注意：

- 不要用 `./gradlew :test:test --tests Xxx`。`test` 任务的 filter 固定为
  `io.vproxy.test.VSuite` 和 `io.vproxy.ci.CI`，`--tests` 与它冲突会报
  "No tests found for given includes"，单测请用上面的 `runSingleTest`。
- 新增测试类需要注册进 `test/src/test/java/io/vproxy/test/VSuite.java`，
  否则 `runSuite` / `runTest` 不会执行它。

### Docker 测试

- 测试所需的动态链接库必须在 Docker 测试环境内重新构建，不得直接复用宿主或 WSL 编译的 `.so`。
  挂载源码后，应在容器自己的文件系统中构建并加载这些库，防止宿主 glibc 版本与镜像不匹配，
  例如出现 `version 'GLIBC_2.38' not found`。
- 所有 Docker 测试容器启动时都必须带 `--privileged`，包括运行单测、CI/Suite 和 Panama 的容器，
  以覆盖 `IP_TRANSPARENT`、TAP 等需要额外权限的用例。

## WSL2 DNS

- 在 WSL2 中，如果 `ping github.com` 显示解析地址为 `127.*`，用 `sudo` 编辑 `/etc/resolv.conf`，将 DNS 服务器设为 `nameserver 8.8.8.8`，然后重新检查域名解析。
- WSL1 和 Windows 本地沿用各自的 DNS 配置。
