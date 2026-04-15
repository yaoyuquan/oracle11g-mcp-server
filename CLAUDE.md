# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## 项目概述

Oracle 11g MCP Server —— 通过 **MCP 协议（stdio transport / JSON-RPC 2.0）** 将 Oracle 数据库能力暴露给 AI 客户端（如 Claude）。使用 JDBC thin 模式连接，无需安装 Oracle Client。

## 常用命令

```bash
# 编译并打包为可执行 fat jar
mvn package -DskipTests

# 运行（需提前设置环境变量）
ORACLE_URL=jdbc:oracle:thin:@host:1521:SID \
ORACLE_USER=your_user \
ORACLE_PASSWORD=your_pass \
java -jar target/oracle11g-mcp-server-1.0.0.jar
```

## 架构说明

整个服务是**单文件应用**：`src/main/java/mcp/OracleMcpServer.java`，无框架依赖。

### 启动与 I/O 重定向

`main()` 启动时将真正的 `stdout` 保存为 `OUT`，再把 `System.out` 重定向到 `stderr`，确保 JDBC 驱动的日志不会污染 MCP 协议的 JSON 流。MCP 消息从 `stdin` 逐行读取，响应写入 `OUT`。

### MCP 协议处理流程

```
stdin (一行一个 JSON-RPC 请求)
  └─ handle()          # 按 method 分发
       ├─ initialize   → buildInitResult()
       ├─ tools/list   → buildToolsList()
       └─ tools/call   → handleToolCall()
                              ├─ query         → doQuery()
                              ├─ execute       → doExecute()
                              ├─ list_tables   → doListTables()
                              └─ describe_table → doDescribeTable()
```

### 已暴露的 MCP Tools

| Tool | 说明 | 必填参数 |
|---|---|---|
| `query` | 执行 SELECT，返回列名+行数据 | `sql`（`max_rows` 默认 200）|
| `execute` | 执行 DML/DDL，返回影响行数 | `sql` |
| `list_tables` | 列出表名 | 无（`owner` 可选）|
| `describe_table` | 查询列结构、主键、注释 | `table_name`（`owner` 可选）|

### 数据库连接

每次工具调用均通过 `getConnection()` 新建连接，**无连接池**。连接参数完全由环境变量控制：

| 环境变量 | 说明 |
|---|---|
| `ORACLE_URL` | JDBC URL，如 `jdbc:oracle:thin:@host:1521:SID` |
| `ORACLE_USER` | 数据库用户名 |
| `ORACLE_PASSWORD` | 数据库密码 |

### 依赖

- `ojdbc8 21.9.0.0` — Oracle JDBC 驱动
- `jackson-databind 2.17.0` — JSON 序列化/反序列化
- 打包方式：`maven-shade-plugin`，主类 `mcp.OracleMcpServer`