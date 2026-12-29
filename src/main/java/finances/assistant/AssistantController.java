package finances.assistant;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.boot.info.BuildProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The connection an AI assistant uses: the Model Context Protocol (MCP) over HTTP at {@code POST /mcp}, one JSON-RPC message a request and one JSON answer.
 * It speaks revision 2026-07-28, which has no session, and the revisions before it that begin with {@code initialize}, so that current and older clients
 * both work. While the access is off the address does not exist; without the right key nothing is read, the body included. The same-origin and the
 * own-address filters stand in front of it as in front of every page. Nothing of a request or an answer is logged (hard rule 11). See docs/decisions/ai-assistant.md.
 */
@RestController
class AssistantController {

    /** The revision without a session: every request names it. */
    static final String CURRENT = "2026-07-28";
    /** The revisions that begin with a handshake, newest first. */
    static final List<String> EARLIER = List.of("2025-11-25", "2025-06-18", "2025-03-26");
    private static final List<String> SUPPORTED = List.of(CURRENT, "2025-11-25", "2025-06-18", "2025-03-26");
    private static final String META = "io.modelcontextprotocol/";
    static final int MAX_BODY = 1_000_000;

    private static final int PARSE_ERROR = -32700;
    private static final int INVALID_REQUEST = -32600;
    private static final int METHOD_NOT_FOUND = -32601;
    private static final int INVALID_PARAMS = -32602;
    private static final int HEADER_MISMATCH = -32020;
    private static final int UNSUPPORTED_VERSION = -32022;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AssistantAccess access;
    private final AssistantTools tools;
    private final BuildProperties build;

    AssistantController(AssistantAccess access, AssistantTools tools, BuildProperties build) {
        this.access = access;
        this.tools = tools;
        this.build = build;
    }

    @PostMapping("/mcp")
    ResponseEntity<String> message(HttpServletRequest request) throws IOException {
        if (access.level().isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Optional<AssistantAccess.Level> level = access.levelOf(bearer(request.getHeader("Authorization")));
        if (level.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).header("WWW-Authenticate", "Bearer").build();
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) {
            return error(HttpStatus.CONTENT_TOO_LARGE, null, INVALID_REQUEST, "The request is too large.");
        }
        JsonNode message;
        try {
            message = JSON.readTree(body);
        } catch (JacksonException e) {
            return error(HttpStatus.BAD_REQUEST, null, PARSE_ERROR, "This is not JSON.");
        }
        if (!message.isObject() || !message.path("method").isString()) {
            return error(HttpStatus.BAD_REQUEST, null, INVALID_REQUEST, "Send one JSON-RPC request.");
        }
        JsonNode id = message.get("id");
        if (id == null) {
            return ResponseEntity.accepted().build(); // a notification: there is none this side has to act on
        }
        if (!id.isString() && !id.isIntegralNumber()) {
            return error(HttpStatus.BAD_REQUEST, null, INVALID_REQUEST, "The id must be a text or a whole number.");
        }
        return answer(request, message.get("method").stringValue(), message.path("params"), id, level.get());
    }

    private ResponseEntity<String> answer(HttpServletRequest request, String method, JsonNode params, JsonNode id, AssistantAccess.Level level) {
        String header = request.getHeader("MCP-Protocol-Version");
        JsonNode meta = params.path("_meta");
        String named = meta.path(META + "protocolVersion").isString() ? meta.get(META + "protocolVersion").stringValue() : null;
        boolean earlier = named == null && (header == null || EARLIER.contains(header));
        if (!earlier) {
            Optional<ResponseEntity<String>> wrong = wrong(request, method, params, id, header, named);
            if (wrong.isPresent()) {
                return wrong.get();
            }
        }
        switch (method) {
            case "initialize" -> {
                if (!earlier) {
                    break;
                }
                String asked = params.path("protocolVersion").isString() ? params.get("protocolVersion").stringValue() : "";
                ObjectNode result = described();
                result.put("protocolVersion", EARLIER.contains(asked) ? asked : EARLIER.getFirst());
                result.set("serverInfo", server());
                return result(id, result, true);
            }
            case "ping" -> {
                if (earlier) {
                    return result(id, JSON.createObjectNode(), true);
                }
            }
            case "server/discover" -> {
                ObjectNode result = described();
                SUPPORTED.forEach(result.putArray("supportedVersions")::add);
                return result(id, forEveryUse(result), earlier);
            }
            case "tools/list" -> {
                ObjectNode result = JSON.createObjectNode();
                AssistantTools.list(level).forEach(result.putArray("tools")::add);
                return result(id, earlier ? result : forEveryUse(result), earlier);
            }
            case "tools/call" -> {
                String name = params.path("name").isString() ? params.get("name").stringValue() : "";
                Optional<AssistantTools.Result> done = tools.call(name, params.get("arguments"), level);
                if (done.isEmpty()) {
                    return error(HttpStatus.OK, id, INVALID_PARAMS, "Unknown tool, or one that needs 'read and edit' in the app's Settings.");
                }
                ObjectNode result = JSON.createObjectNode();
                result.putArray("content").addObject().put("type", "text").put("text", done.get().text());
                result.put("isError", done.get().refused());
                return result(id, result, earlier);
            }
            default -> {
                // answered below
            }
        }
        return error(earlier ? HttpStatus.OK : HttpStatus.NOT_FOUND, id, METHOD_NOT_FOUND, "There is no such method.");
    }

    /** What revision 2026-07-28 wants refused: a version this side does not speak, a missing field, and headers that do not say what the body says. */
    private static Optional<ResponseEntity<String>> wrong(HttpServletRequest request, String method, JsonNode params, JsonNode id, String header, String named) {
        String asked = named == null ? header : named;
        if (!CURRENT.equals(asked)) {
            ObjectNode data = JSON.createObjectNode().put("requested", asked);
            SUPPORTED.forEach(data.putArray("supported")::add);
            return Optional.of(error(HttpStatus.BAD_REQUEST, id, UNSUPPORTED_VERSION, "Unsupported protocol version", data));
        }
        if (named == null || !params.path("_meta").path(META + "clientCapabilities").isObject()) {
            return Optional.of(error(HttpStatus.BAD_REQUEST, id, INVALID_PARAMS, "A required field of _meta is missing."));
        }
        String name = params.path("name").isString() ? params.get("name").stringValue() : null;
        if (!named.equals(header) || !method.equals(request.getHeader("Mcp-Method"))
                || method.equals("tools/call") && (name == null || !name.equals(plain(request.getHeader("Mcp-Name"))))) {
            return Optional.of(error(HttpStatus.BAD_REQUEST, id, HEADER_MISMATCH, "Header mismatch: MCP-Protocol-Version, Mcp-Method and Mcp-Name must say what the body says."));
        }
        return Optional.empty();
    }

    /** A header value, taken out of the wrapping the protocol uses for what is not plain ASCII. */
    private static String plain(String header) {
        if (header == null || !header.startsWith("=?base64?") || !header.endsWith("?=") || header.length() < 11) {
            return header;
        }
        try {
            return new String(Base64.getDecoder().decode(header.substring(9, header.length() - 2)), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String bearer(String authorization) {
        return authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7) ? authorization.substring(7).strip() : null;
    }

    private static ObjectNode described() {
        ObjectNode result = JSON.createObjectNode();
        result.putObject("capabilities").putObject("tools");
        result.put("instructions", AssistantTools.instructions());
        return result;
    }

    /** Not to be kept: the owner may change the level at any moment. */
    private static ObjectNode forEveryUse(ObjectNode result) {
        return result.put("ttlMs", 0).put("cacheScope", "private");
    }

    private ObjectNode server() {
        return JSON.createObjectNode().put("name", "finances-dashboard").put("version", build.getVersion());
    }

    private ResponseEntity<String> result(JsonNode id, ObjectNode result, boolean earlier) {
        if (!earlier) {
            result.put("resultType", "complete");
            result.putObject("_meta").set(META + "serverInfo", server());
        }
        ObjectNode answer = JSON.createObjectNode().put("jsonrpc", "2.0");
        answer.set("id", id);
        answer.set("result", result);
        return json(HttpStatus.OK, answer);
    }

    private static ResponseEntity<String> error(HttpStatus status, JsonNode id, int code, String message) {
        return error(status, id, code, message, null);
    }

    private static ResponseEntity<String> error(HttpStatus status, JsonNode id, int code, String message, JsonNode data) {
        ObjectNode answer = JSON.createObjectNode().put("jsonrpc", "2.0");
        answer.set("id", id == null ? JSON.nullNode() : id);
        ObjectNode error = answer.putObject("error").put("code", code).put("message", message);
        if (data != null) {
            error.set("data", data);
        }
        return json(status, answer);
    }

    private static ResponseEntity<String> json(HttpStatus status, ObjectNode answer) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).header("Cache-Control", "no-store").body(JSON.writeValueAsString(answer));
    }
}
