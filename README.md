# oracle11g-mcp-server

将 Oracle 数据库能力通过 [MCP 协议](https://modelcontextprotocol.io) 暴露给 AI 客户端（如 Claude Desktop）。使用 JDBC thin 模式连接，**无需安装 Oracle Client**，支持 Oracle 11g 及以上版本。

## 功能

| Tool | 说明 |
|---|---|
| `query` | 执行 SELECT 查询，返回列名与行数据（默认最多 200 行） |
| `execute` | 执行 INSERT / UPDATE / DELETE / DDL，返回影响行数 |
| `list_tables` | 列出当前用户或指定 schema 下的所有表 |
| `describe_table` | 查看表结构，包含列名、类型、是否主键、字段注释 |

## 环境要求

- Java 21+
- Maven 3.6+
- 可访问的 Oracle 数据库实例

## 快速开始

### 1. 打包

```bash
mvn package -DskipTests
```

打包产物：`target/oracle11g-mcp-server-1.0.0.jar`

### 2. 配置 Claude Desktop

编辑 Claude Desktop 配置文件：

- **macOS**: `~/Library/Application Support/Claude/claude_desktop_config.json`
- **Windows**: `%APPDATA%\Claude\claude_desktop_config.json`

```json
{
  "mcpServers": {
    "oracle-db": {
      "command": "java",
      "args": ["-jar", "/path/to/oracle11g-mcp-server-1.0.0.jar"],
      "env": {
        "ORACLE_URL": "jdbc:oracle:thin:@host:1521:SID",
        "ORACLE_USER": "your_user",
        "ORACLE_PASSWORD": "your_password"
      }
    }
  }
}
```

### 3. 重启 Claude Desktop

重启后在对话中即可直接操作 Oracle 数据库。

## 环境变量

| 变量 | 说明 | 示例 |
|---|---|---|
| `ORACLE_URL` | JDBC 连接串 | `jdbc:oracle:thin:@192.168.1.1:1521:ORCL` |
| `ORACLE_USER` | 数据库用户名 | `scott` |
| `ORACLE_PASSWORD` | 数据库密码 | `tiger` |

## 本地运行（调试）

```bash
ORACLE_URL=jdbc:oracle:thin:@host:1521:SID \
ORACLE_USER=your_user \
ORACLE_PASSWORD=your_pass \
java -jar target/oracle11g-mcp-server-1.0.0.jar
```

服务启动后从 `stdin` 读取 JSON-RPC 请求，响应写入 `stdout`。JDBC 日志输出到 `stderr`，不会污染协议流。

## 技术实现

- **传输协议**: stdio（标准输入/输出）
- **协议版本**: MCP 2024-11-05
- **JDBC 驱动**: ojdbc8 21.9.0.0（兼容 Oracle 11g+）
- **连接方式**: 每次请求新建连接，无连接池