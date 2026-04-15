package mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Oracle 11g MCP Server (stdio transport, JDBC thin mode)
 *
 * @author yaoyuquan
 */
public class OracleMcpServer {

    private static final String JDBC_URL = System.getenv().get("ORACLE_URL");
    private static final String DB_USER = System.getenv().get("ORACLE_USER");
    private static final String DB_PASSWORD = System.getenv().get("ORACLE_PASSWORD");

    private static final ObjectMapper JSON = new ObjectMapper();
    private static PrintStream OUT;

    public static void main(String[] args) throws Exception {
        // 重定向 stdout，防止 JDBC 日志污染 MCP 协议流
        OUT = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        System.setOut(new PrintStream(System.err, true, StandardCharsets.UTF_8));

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            try {
                JsonNode req = JSON.readTree(line);
                String response = handle(req);
                if (response != null) {
                    OUT.println(response);
                    OUT.flush();
                }
            } catch (Exception e) {
                sendError(null, -32700, "Parse error: " + e.getMessage());
            }
        }
    }

    private static String handle(JsonNode req) throws Exception {
        String id = req.has("id") ? req.get("id").toString() : "null";
        String method = req.path("method").asText();
        JsonNode params = req.path("params");

        return switch (method) {
            case "initialize" -> buildResult(id, buildInitResult());
            case "notifications/initialized" ->
                // 无需响应
                    null;
            case "tools/list" -> buildResult(id, buildToolsList());
            case "tools/call" -> handleToolCall(id, params);
            default -> buildError(id, -32601, "Method not found: " + method);
        };
    }

    // ── initialize 响应 ────────────────────────────────────────────────────────

    private static ObjectNode buildInitResult() {
        ObjectNode result = JSON.createObjectNode();
        result.put("protocolVersion", "2024-11-05");
        ObjectNode info = result.putObject("serverInfo");
        info.put("name", "oracle-db");
        info.put("version", "1.0.0");
        result.putObject("capabilities").putObject("tools");
        return result;
    }

    // ── tools/list 响应 ────────────────────────────────────────────────────────

    private static ObjectNode buildToolsList() {
        ObjectNode result = JSON.createObjectNode();
        ArrayNode tools = result.putArray("tools");
        tools.add(buildTool("query",
                "执行 SELECT 查询并返回结果",
                toolSchema(
                        new String[]{"sql", "max_rows"},
                        new String[]{"要执行的 SELECT 语句", "最多返回行数，默认 200"},
                        new String[]{"string", "integer"},
                        new String[]{"sql"})));
        tools.add(buildTool("execute",
                "执行 INSERT / UPDATE / DELETE / DDL 语句",
                toolSchema(
                        new String[]{"sql"},
                        new String[]{"要执行的 DML 或 DDL 语句"},
                        new String[]{"string"},
                        new String[]{"sql"})));
        tools.add(buildTool("list_tables",
                "列出当前用户或指定 owner 下的所有表",
                toolSchema(
                        new String[]{"owner"},
                        new String[]{"表所属 schema，为空则查当前用户"},
                        new String[]{"string"},
                        new String[]{})));
        tools.add(buildTool("describe_table",
                "查看表结构（列名、类型、主键、注释）",
                toolSchema(
                        new String[]{"table_name", "owner"},
                        new String[]{"表名", "表所属 schema，为空则查当前用户"},
                        new String[]{"string", "string"},
                        new String[]{"table_name"})));
        return result;
    }

    private static ObjectNode buildTool(String name, String description, ObjectNode schema) {
        ObjectNode tool = JSON.createObjectNode();
        tool.put("name", name);
        tool.put("description", description);
        tool.set("inputSchema", schema);
        return tool;
    }

    private static ObjectNode toolSchema(String[] names, String[] descs, String[] types, String[] required) {
        ObjectNode schema = JSON.createObjectNode();
        schema.put("type", "object");
        ObjectNode props = schema.putObject("properties");
        for (int i = 0; i < names.length; i++) {
            ObjectNode prop = props.putObject(names[i]);
            prop.put("type", types[i]);
            prop.put("description", descs[i]);
        }
        ArrayNode req = schema.putArray("required");
        for (String r : required) {
            req.add(r);
        }
        return schema;
    }

    // ── tools/call 处理 ────────────────────────────────────────────────────────

    private static String handleToolCall(String id, JsonNode params) {
        String toolName = params.path("name").asText();
        JsonNode args = params.path("arguments");
        try {
            String text;
            switch (toolName) {
                case "query":
                    text = doQuery(args.path("sql").asText(), args.path("max_rows").asInt(200));
                    break;
                case "execute":
                    text = doExecute(args.path("sql").asText());
                    break;
                case "list_tables":
                    text = doListTables(args.path("owner").asText());
                    break;
                case "describe_table":
                    text = doDescribeTable(args.path("table_name").asText(), args.path("owner").asText());
                    break;
                default:
                    return buildError(id, -32602, "Unknown tool: " + toolName);
            }
            return buildTextResult(id, text);
        } catch (Exception e) {
            return buildTextResult(id, "ERROR: " + e.getMessage());
        }
    }

    // ── 数据库操作 ─────────────────────────────────────────────────────────────

    private static Connection getConnection() throws SQLException {
        return DriverManager.getConnection(JDBC_URL, DB_USER, DB_PASSWORD);
    }

    private static String doQuery(String sql, int maxRows) throws Exception {
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.setMaxRows(maxRows);
            try (ResultSet rs = stmt.executeQuery(sql)) {
                ResultSetMetaData meta = rs.getMetaData();
                int colCount = meta.getColumnCount();
                List<String> columns = new ArrayList<>();
                for (int i = 1; i <= colCount; i++) {
                    columns.add(meta.getColumnName(i));
                }
                List<List<String>> rows = new ArrayList<>();
                while (rs.next()) {
                    List<String> row = new ArrayList<>();
                    for (int i = 1; i <= colCount; i++) {
                        Object val = rs.getObject(i);
                        row.add(val == null ? null : val.toString());
                    }
                    rows.add(row);
                }
                ObjectNode result = JSON.createObjectNode();
                ArrayNode colsNode = result.putArray("columns");
                columns.forEach(colsNode::add);
                ArrayNode rowsNode = result.putArray("rows");
                for (List<String> row : rows) {
                    ArrayNode rowNode = rowsNode.addArray();
                    row.forEach(rowNode::add);
                }
                result.put("row_count", rows.size());
                return JSON.writeValueAsString(result);
            }
        }
    }

    private static String doExecute(String sql) throws Exception {
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement()) {
            int affected = stmt.executeUpdate(sql);
            ObjectNode result = JSON.createObjectNode();
            result.put("affected_rows", affected);
            result.put("status", "OK");
            return JSON.writeValueAsString(result);
        }
    }

    private static String doListTables(String owner) throws Exception {
        String sql;
        Object[] bindParams;
        if (owner != null && !owner.isEmpty()) {
            sql = "SELECT TABLE_NAME FROM ALL_TABLES WHERE OWNER = ? ORDER BY TABLE_NAME";
            bindParams = new Object[]{owner.toUpperCase()};
        } else {
            sql = "SELECT TABLE_NAME FROM USER_TABLES ORDER BY TABLE_NAME";
            bindParams = new Object[]{};
        }
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < bindParams.length; i++) {
                ps.setObject(i + 1, bindParams[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                List<String> tables = new ArrayList<>();
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
                ObjectNode result = JSON.createObjectNode();
                ArrayNode tablesNode = result.putArray("tables");
                tables.forEach(tablesNode::add);
                result.put("count", tables.size());
                return JSON.writeValueAsString(result);
            }
        }
    }

    private static String doDescribeTable(String tableName, String owner) throws Exception {
        String ownerClause = (owner != null && !owner.isEmpty())
                ? " AND OWNER = '" + owner.toUpperCase() + "'"
                : "";

        String colSql = "SELECT COLUMN_NAME, DATA_TYPE, DATA_LENGTH, DATA_PRECISION, DATA_SCALE, NULLABLE" +
                " FROM ALL_COLUMNS WHERE TABLE_NAME = ?" + ownerClause + " ORDER BY COLUMN_ID";
        String commentSql = "SELECT COLUMN_NAME, COMMENTS FROM ALL_COL_COMMENTS" +
                " WHERE TABLE_NAME = ?" + ownerClause;
        String pkSql = "SELECT cols.COLUMN_NAME FROM ALL_CONSTRAINTS cons" +
                " JOIN ALL_CONS_COLUMNS cols ON cons.CONSTRAINT_NAME = cols.CONSTRAINT_NAME" +
                " WHERE cons.CONSTRAINT_TYPE = 'P' AND cons.TABLE_NAME = ?";

        try (Connection conn = getConnection()) {
            // 列注释
            java.util.Map<String, String> comments = new java.util.HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(commentSql)) {
                ps.setString(1, tableName.toUpperCase());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        comments.put(rs.getString(1), rs.getString(2));
                    }
                }
            }
            // 主键列
            java.util.Set<String> pkCols = new java.util.HashSet<>();
            try (PreparedStatement ps = conn.prepareStatement(pkSql)) {
                ps.setString(1, tableName.toUpperCase());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        pkCols.add(rs.getString(1));
                    }
                }
            }
            // 列信息
            List<ObjectNode> columns = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(colSql)) {
                ps.setString(1, tableName.toUpperCase());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String colName = rs.getString(1);
                        ObjectNode col = JSON.createObjectNode();
                        col.put("name", colName);
                        col.put("type", rs.getString(2));
                        col.put("length", rs.getInt(3));
                        col.put("precision", rs.getString(4));
                        col.put("scale", rs.getString(5));
                        col.put("nullable", "Y".equals(rs.getString(6)));
                        col.put("primary_key", pkCols.contains(colName));
                        col.put("comment", comments.getOrDefault(colName, ""));
                        columns.add(col);
                    }
                }
            }
            ObjectNode result = JSON.createObjectNode();
            result.put("table", tableName.toUpperCase());
            ArrayNode colsNode = result.putArray("columns");
            columns.forEach(colsNode::add);
            return JSON.writeValueAsString(result);
        }
    }

    // ── JSON-RPC 工具方法 ──────────────────────────────────────────────────────

    private static String buildResult(String id, ObjectNode result) throws Exception {
        ObjectNode resp = JSON.createObjectNode();
        resp.put("jsonrpc", "2.0");
        resp.set("id", JSON.readTree(id));
        resp.set("result", result);
        return JSON.writeValueAsString(resp);
    }

    private static String buildTextResult(String id, String text) {
        try {
            ObjectNode result = JSON.createObjectNode();
            ArrayNode content = result.putArray("content");
            ObjectNode item = content.addObject();
            item.put("type", "text");
            item.put("text", text);
            return buildResult(id, result);
        } catch (Exception e) {
            return buildError(id, -32603, e.getMessage());
        }
    }

    private static String buildError(String id, int code, String message) {
        try {
            ObjectNode resp = JSON.createObjectNode();
            resp.put("jsonrpc", "2.0");
            resp.set("id", JSON.readTree(id));
            ObjectNode err = resp.putObject("error");
            err.put("code", code);
            err.put("message", message);
            return JSON.writeValueAsString(resp);
        } catch (Exception e) {
            return "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32603,\"message\":\"Internal error\"}}";
        }
    }

    private static void sendError(String id, int code, String message) {
        OUT.println(buildError(id == null ? "null" : id, code, message));
        OUT.flush();
    }
}
