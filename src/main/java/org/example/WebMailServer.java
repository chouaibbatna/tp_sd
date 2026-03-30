package org.example;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpExchange;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;

public class WebMailServer {
    private static final int PORT = 8080;
    private static final String MAILSERVER_DIR = "mailserver";
    private static final String WEBAPP_DIR = "webapp";

    public static void main(String[] args) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);

        // API endpoints
        server.createContext("/api/login", new LoginHandler());
        server.createContext("/api/inbox", new InboxHandler());
        server.createContext("/api/email", new EmailHandler());
        server.createContext("/api/send", new SendHandler());
        server.createContext("/api/delete", new DeleteHandler());

        // Static file server (must be last — catches everything else)
        server.createContext("/", new StaticFileHandler());

        server.setExecutor(null);
        server.start();
        System.out.println("WebMail Server started on http://localhost:" + PORT);
    }

    // ========================== Helpers ==========================

    private static void sendJsonResponse(HttpExchange exchange, int code, String json) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        byte[] bytes = json.getBytes("UTF-8");
        exchange.sendResponseHeaders(code, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.getResponseBody().close();
    }

    private static void handleCors(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
    }

    private static Map<String, String> parseQueryString(String query) {
        Map<String, String> params = new HashMap<>();
        if (query == null || query.isEmpty()) return params;
        for (String pair : query.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2) {
                try {
                    params.put(URLDecoder.decode(kv[0], "UTF-8"), URLDecoder.decode(kv[1], "UTF-8"));
                } catch (UnsupportedEncodingException e) {
                    params.put(kv[0], kv[1]);
                }
            }
        }
        return params;
    }

    private static String readRequestBody(HttpExchange exchange) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(exchange.getRequestBody(), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            sb.append(line);
        }
        return sb.toString();
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    // ========================== LOGIN ==========================

    static class LoginHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            handleCors(exchange);
            if (exchange.getRequestMethod().equalsIgnoreCase("OPTIONS")) {
                exchange.sendResponseHeaders(204, -1);
                return;
            }
            if (!exchange.getRequestMethod().equalsIgnoreCase("POST")) {
                sendJsonResponse(exchange, 405, "{\"error\":\"Method not allowed\"}");
                return;
            }

            String body = readRequestBody(exchange);
            // Simple JSON parsing: {"username":"xxx"}
            String username = extractJsonValue(body, "username");

            if (username == null || username.isEmpty()) {
                sendJsonResponse(exchange, 400, "{\"error\":\"Username required\"}");
                return;
            }

            File userDir = new File(MAILSERVER_DIR + "/" + username);
            if (userDir.exists() && userDir.isDirectory()) {
                sendJsonResponse(exchange, 200, "{\"success\":true,\"username\":\"" + escapeJson(username) + "\"}");
            } else {
                // Auto-create user directory
                userDir.mkdirs();
                sendJsonResponse(exchange, 200, "{\"success\":true,\"username\":\"" + escapeJson(username) + "\",\"created\":true}");
            }
        }
    }

    // ========================== INBOX ==========================

    static class InboxHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            handleCors(exchange);
            if (exchange.getRequestMethod().equalsIgnoreCase("OPTIONS")) {
                exchange.sendResponseHeaders(204, -1);
                return;
            }

            Map<String, String> params = parseQueryString(exchange.getRequestURI().getQuery());
            String username = params.get("user");

            if (username == null || username.isEmpty()) {
                sendJsonResponse(exchange, 400, "{\"error\":\"User parameter required\"}");
                return;
            }

            File userDir = new File(MAILSERVER_DIR + "/" + username);
            if (!userDir.exists() || !userDir.isDirectory()) {
                sendJsonResponse(exchange, 404, "{\"error\":\"User not found\"}");
                return;
            }

            File[] files = userDir.listFiles();
            if (files == null) files = new File[0];

            // Sort by name descending (newest first)
            Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));

            StringBuilder json = new StringBuilder("[");
            for (int i = 0; i < files.length; i++) {
                File f = files[i];
                Map<String, String> headers = parseEmailHeaders(f);

                if (i > 0) json.append(",");
                json.append("{");
                json.append("\"id\":\"").append(escapeJson(f.getName())).append("\",");
                json.append("\"from\":\"").append(escapeJson(headers.getOrDefault("from", "Unknown"))).append("\",");
                json.append("\"to\":\"").append(escapeJson(headers.getOrDefault("to", ""))).append("\",");
                json.append("\"subject\":\"").append(escapeJson(headers.getOrDefault("subject", "(No Subject)"))).append("\",");
                json.append("\"date\":\"").append(escapeJson(headers.getOrDefault("date", ""))).append("\",");
                json.append("\"size\":").append(f.length());
                json.append("}");
            }
            json.append("]");

            sendJsonResponse(exchange, 200, json.toString());
        }
    }

    // ========================== EMAIL (read single) ==========================

    static class EmailHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            handleCors(exchange);
            if (exchange.getRequestMethod().equalsIgnoreCase("OPTIONS")) {
                exchange.sendResponseHeaders(204, -1);
                return;
            }

            Map<String, String> params = parseQueryString(exchange.getRequestURI().getQuery());
            String username = params.get("user");
            String emailId = params.get("id");

            if (username == null || emailId == null) {
                sendJsonResponse(exchange, 400, "{\"error\":\"User and id parameters required\"}");
                return;
            }

            // Security: prevent path traversal
            if (emailId.contains("..") || emailId.contains("/") || emailId.contains("\\")) {
                sendJsonResponse(exchange, 400, "{\"error\":\"Invalid email id\"}");
                return;
            }

            File emailFile = new File(MAILSERVER_DIR + "/" + username + "/" + emailId);
            if (!emailFile.exists()) {
                sendJsonResponse(exchange, 404, "{\"error\":\"Email not found\"}");
                return;
            }

            // Read full email
            Map<String, String> headers = parseEmailHeaders(emailFile);
            String body = readEmailBody(emailFile);

            StringBuilder json = new StringBuilder("{");
            json.append("\"id\":\"").append(escapeJson(emailFile.getName())).append("\",");
            json.append("\"from\":\"").append(escapeJson(headers.getOrDefault("from", "Unknown"))).append("\",");
            json.append("\"to\":\"").append(escapeJson(headers.getOrDefault("to", ""))).append("\",");
            json.append("\"subject\":\"").append(escapeJson(headers.getOrDefault("subject", "(No Subject)"))).append("\",");
            json.append("\"date\":\"").append(escapeJson(headers.getOrDefault("date", ""))).append("\",");
            json.append("\"body\":\"").append(escapeJson(body)).append("\"");
            json.append("}");

            sendJsonResponse(exchange, 200, json.toString());
        }
    }

    // ========================== SEND (via SMTP) ==========================

    static class SendHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            handleCors(exchange);
            if (exchange.getRequestMethod().equalsIgnoreCase("OPTIONS")) {
                exchange.sendResponseHeaders(204, -1);
                return;
            }
            if (!exchange.getRequestMethod().equalsIgnoreCase("POST")) {
                sendJsonResponse(exchange, 405, "{\"error\":\"Method not allowed\"}");
                return;
            }

            String body = readRequestBody(exchange);
            String from = extractJsonValue(body, "from");
            String to = extractJsonValue(body, "to");
            String subject = extractJsonValue(body, "subject");
            String message = extractJsonValue(body, "body");

            if (from == null || to == null || message == null) {
                sendJsonResponse(exchange, 400, "{\"error\":\"from, to, and body are required\"}");
                return;
            }

            // Send via SMTP protocol to our SmtpServer
            try {
                sendViaSmtp(from, to, subject != null ? subject : "", message);
                sendJsonResponse(exchange, 200, "{\"success\":true,\"message\":\"Email sent successfully\"}");
            } catch (Exception e) {
                sendJsonResponse(exchange, 500, "{\"error\":\"Failed to send: " + escapeJson(e.getMessage()) + "\"}");
            }
        }

        private void sendViaSmtp(String from, String to, String subject, String message) throws IOException {
            Socket socket = new Socket("localhost", 2525);
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            PrintWriter out = new PrintWriter(socket.getOutputStream(), true);

            // Read greeting
            String response = in.readLine();
            System.out.println("SMTP: " + response);

            // HELO
            out.println("HELO webmail");
            response = in.readLine();
            System.out.println("SMTP: " + response);

            // MAIL FROM
            out.println("MAIL FROM:<" + from + ">");
            response = in.readLine();
            System.out.println("SMTP: " + response);
            if (!response.startsWith("250")) {
                socket.close();
                throw new IOException("MAIL FROM rejected: " + response);
            }

            // RCPT TO (handle multiple recipients separated by comma)
            String[] recipients = to.split(",");
            for (String recipient : recipients) {
                recipient = recipient.trim();
                out.println("RCPT TO:<" + recipient + ">");
                response = in.readLine();
                System.out.println("SMTP: " + response);
                if (!response.startsWith("250")) {
                    socket.close();
                    throw new IOException("RCPT TO rejected for " + recipient + ": " + response);
                }
            }

            // DATA
            out.println("DATA");
            response = in.readLine();
            System.out.println("SMTP: " + response);

            // Email content with headers
            out.println("Subject: " + subject);
            out.println("");
            out.println(message);
            out.println(".");

            response = in.readLine();
            System.out.println("SMTP: " + response);

            // QUIT
            out.println("QUIT");
            response = in.readLine();
            System.out.println("SMTP: " + response);

            socket.close();
        }
    }

    // ========================== DELETE ==========================

    static class DeleteHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            handleCors(exchange);
            if (exchange.getRequestMethod().equalsIgnoreCase("OPTIONS")) {
                exchange.sendResponseHeaders(204, -1);
                return;
            }

            Map<String, String> params = parseQueryString(exchange.getRequestURI().getQuery());
            String username = params.get("user");
            String emailId = params.get("id");

            if (username == null || emailId == null) {
                sendJsonResponse(exchange, 400, "{\"error\":\"User and id parameters required\"}");
                return;
            }

            if (emailId.contains("..") || emailId.contains("/") || emailId.contains("\\")) {
                sendJsonResponse(exchange, 400, "{\"error\":\"Invalid email id\"}");
                return;
            }

            File emailFile = new File(MAILSERVER_DIR + "/" + username + "/" + emailId);
            if (!emailFile.exists()) {
                sendJsonResponse(exchange, 404, "{\"error\":\"Email not found\"}");
                return;
            }

            if (emailFile.delete()) {
                sendJsonResponse(exchange, 200, "{\"success\":true,\"message\":\"Email deleted\"}");
            } else {
                sendJsonResponse(exchange, 500, "{\"error\":\"Failed to delete email\"}");
            }
        }
    }

    // ========================== Static File Server ==========================

    static class StaticFileHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/")) path = "/index.html";

            // Security: prevent path traversal
            if (path.contains("..")) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }

            File file = new File(WEBAPP_DIR + path);
            if (!file.exists() || file.isDirectory()) {
                // Fallback to index.html for SPA routing
                file = new File(WEBAPP_DIR + "/index.html");
                if (!file.exists()) {
                    String msg = "404 Not Found";
                    exchange.sendResponseHeaders(404, msg.length());
                    exchange.getResponseBody().write(msg.getBytes());
                    exchange.getResponseBody().close();
                    return;
                }
            }

            // Set content type
            String contentType = getContentType(file.getName());
            exchange.getResponseHeaders().set("Content-Type", contentType);

            byte[] bytes = Files.readAllBytes(file.toPath());
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.getResponseBody().close();
        }

        private String getContentType(String filename) {
            if (filename.endsWith(".html")) return "text/html; charset=UTF-8";
            if (filename.endsWith(".css"))  return "text/css; charset=UTF-8";
            if (filename.endsWith(".js"))   return "application/javascript; charset=UTF-8";
            if (filename.endsWith(".json")) return "application/json; charset=UTF-8";
            if (filename.endsWith(".png"))  return "image/png";
            if (filename.endsWith(".jpg") || filename.endsWith(".jpeg")) return "image/jpeg";
            if (filename.endsWith(".svg"))  return "image/svg+xml";
            if (filename.endsWith(".ico"))  return "image/x-icon";
            return "application/octet-stream";
        }
    }

    // ========================== Email Parsing Helpers ==========================

    private static Map<String, String> parseEmailHeaders(File file) {
        Map<String, String> headers = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.trim().isEmpty()) break;
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String key = line.substring(0, colon).trim().toLowerCase();
                    String value = line.substring(colon + 1).trim();
                    headers.put(key, value);
                }
            }
        } catch (IOException e) {
            System.err.println("Error parsing email headers: " + e.getMessage());
        }
        return headers;
    }

    private static String readEmailBody(File file) {
        StringBuilder sb = new StringBuilder();
        boolean pastHeaders = false;
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!pastHeaders) {
                    if (line.trim().isEmpty()) {
                        pastHeaders = true;
                    }
                    continue;
                }
                if (sb.length() > 0) sb.append("\n");
                sb.append(line);
            }
        } catch (IOException e) {
            System.err.println("Error reading email body: " + e.getMessage());
        }
        return sb.toString();
    }

    /**
     * Simple JSON value extractor (no external library needed).
     * Handles: {"key":"value"} patterns.
     */
    private static String extractJsonValue(String json, String key) {
        String search = "\"" + key + "\"";
        int keyIdx = json.indexOf(search);
        if (keyIdx < 0) return null;

        int colonIdx = json.indexOf(':', keyIdx + search.length());
        if (colonIdx < 0) return null;

        // Skip whitespace after colon
        int i = colonIdx + 1;
        while (i < json.length() && json.charAt(i) == ' ') i++;

        if (i >= json.length()) return null;

        if (json.charAt(i) == '"') {
            // String value
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < json.length() && json.charAt(i) != '"') {
                if (json.charAt(i) == '\\' && i + 1 < json.length()) {
                    char next = json.charAt(i + 1);
                    if (next == '"') { sb.append('"'); i += 2; continue; }
                    if (next == '\\') { sb.append('\\'); i += 2; continue; }
                    if (next == 'n') { sb.append('\n'); i += 2; continue; }
                    if (next == 'r') { sb.append('\r'); i += 2; continue; }
                    if (next == 't') { sb.append('\t'); i += 2; continue; }
                }
                sb.append(json.charAt(i));
                i++;
            }
            return sb.toString();
        }

        return null;
    }
}
