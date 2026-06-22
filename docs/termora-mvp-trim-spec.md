# Termora MVP 裁剪与编译规格

## 目标

基于 Termora 2.x 构建面向 Haven 多端方案的桌面端基础版本。首轮工作覆盖技术方案中的 D1 和 D2：恢复可重复编译，并将默认产品能力聚焦到 SSH、SFTP、SMB 和后续统一同步所需的基础模块。

## 保留能力

- SSH 终端、主机树、分组、标签和 Key Manager。
- SFTP 文件浏览、上传、下载和远程文件编辑。
- 本地文件侧传输能力。
- SMB、WebDAV、Sync 和 SFTP Editor 系统插件。
- 外部插件加载机制，供保留的系统插件运行。

## 默认不启用能力

- 内部协议与入口：RDP、Telnet、WSL、本地终端。
- 内置插件：VNC、Serial、FTP、S3、OSS、COS、OBS、Geo、Customize Background、Migration。
- 插件市场和 Termora 自有账号同步入口。
- GPU/服务器监控等浮动高级工具。

未启用模块的源码暂不删除，避免扩大改动面，并便于后续按需恢复。

## 构建与版本

- JDK：25，由 Gradle toolchain 自动发现或下载。
- 编译：`./gradlew build --console=plain`
- 运行：`./gradlew run`
- 应用语义版本继续读取 `VERSION`。
- 独立编译版本读取 `BUILD_VERSION`，必须为四位数字。
- 每个修改 commit 将 `BUILD_VERSION` 加 1。

## 验证策略

- Gradle 全量 `build` 成功。
- 根项目和保留插件使用同一 Java 25 toolchain。
- 构建产物只包含白名单系统插件。
- 内部插件列表不再注册非 MVP 协议、插件市场、账号同步和高级浮动工具。
- SSH、SFTP、主机管理、标签和 Key Manager 的既有代码与测试保持不变。

## 边界

- 始终执行：修改后测试、编译、检查差异、递增编译版本并提交。
- 需要品牌资料后再做：应用名称、图标、包标识和官网链接替换。
- 本阶段不做：Vault 数据模型、加密协议、OneDrive Provider、多端冲突合并。
- 不删除未启用模块源码，不修改 Termora 本地数据结构。

## 完成标准

1. macOS 当前环境可完成全量编译。
2. 默认构建只打包 SSH/SFTP/SMB/WebDAV/Sync/Editor 所需模块。
3. 非 MVP 内部协议和产品入口不会被注册。
4. 编译版本可从根 JAR Manifest 中读取。
5. 工作树干净，所有修改均有 commit。
