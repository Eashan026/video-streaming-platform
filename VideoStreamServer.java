import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/**
 * VideoStreamServer
 * ------------------
 * A dependency-free Java backend for a video streaming platform.
 * Uses only the JDK's built-in com.sun.net.httpserver package,
 * so there is nothing to install beyond a JDK -- just:
 *      javac VideoStreamServer.java
 *      java VideoStreamServer
 *
 * Responsibilities:
 *  1. Serve the static frontend (HTML/CSS/JS) from ../frontend
 *  2. Expose a JSON API for video metadata (GET /api/videos)
 *  3. Accept new video uploads (POST /api/upload) -- parses raw
 *     multipart/form-data by hand (no external library used)
 *  4. Stream video bytes with HTTP Range support (GET /stream/x.mp4)
 *     -- this is what lets the browser seek/scrub through a video
 *     instead of downloading the whole file before playing it.
 */
public class VideoStreamServer {

    static final String FRONTEND_DIR = "../frontend";
    static final String VIDEOS_DIR = "videos";

    // In-memory "database" of video metadata. CopyOnWriteArrayList is
    // used because multiple client threads can read/write concurrently.
    static final List<Map<String, String>> VIDEOS = new CopyOnWriteArrayList<>();

    public static void main(String[] args) throws IOException {
        seedSampleData();

        int port = 8080;
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);

        server.createContext("/api/videos", new VideoListHandler());
        server.createContext("/api/upload", new UploadHandler());
        server.createContext("/stream/", new StreamHandler());
        server.createContext("/", new StaticFileHandler());

        // Thread pool so multiple videos can be streamed to multiple
        // browser tabs at the same time without blocking each other.
        server.setExecutor(Executors.newFixedThreadPool(12));
        server.start();

        System.out.println("StreamHub server running at http://localhost:" + port);
        System.out.println("Put .mp4 files inside the 'videos' folder to test streaming.");
    }

    // Adds two placeholder rows so the UI isn't empty on first run.
    // (Actual playback needs a real .mp4 with a matching filename in /videos)
    static void seedSampleData() {
        VIDEOS.add(newEntry("Welcome to StreamHub", "This is a demo entry. Replace with a real upload.", "sample1.mp4"));
        VIDEOS.add(newEntry("How Video Streaming Works", "Explains byte-range requests and chunked delivery.", "sample2.mp4"));
    }

    static Map<String, String> newEntry(String title, String desc, String filename) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(System.nanoTime()));
        m.put("title", title);
        m.put("description", desc);
        m.put("filename", filename);
        m.put("uploadDate", String.valueOf(System.currentTimeMillis()));
        return m;
    }

    // =========================================================
    //  1. STATIC FILE HANDLER  -- serves index.html, style.css, app.js
    // =========================================================
    static class StaticFileHandler implements HttpHandler {
        public void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/")) path = "/index.html";

            File file = new File(FRONTEND_DIR, path);
            if (!file.exists() || file.isDirectory()) {
                byte[] body = "404 Not Found".getBytes();
                sendResponse(exchange, 404, body, "text/plain");
                return;
            }

            byte[] bytes = Files.readAllBytes(file.toPath());
            sendResponse(exchange, 200, bytes, contentTypeFor(path));
        }
    }

    // =========================================================
    //  2. VIDEO LIST HANDLER -- GET /api/videos -> JSON array
    // =========================================================
    static class VideoListHandler implements HttpHandler {
        public void handle(HttpExchange exchange) throws IOException {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendResponse(exchange, 405, "Method Not Allowed".getBytes(), "text/plain");
                return;
            }
            String json = toJsonArray(VIDEOS);
            sendResponse(exchange, 200, json.getBytes("UTF-8"), "application/json");
        }
    }

    // =========================================================
    //  3. UPLOAD HANDLER -- POST /api/upload (multipart/form-data)
    // =========================================================
    static class UploadHandler implements HttpHandler {
        public void handle(HttpExchange exchange) throws IOException {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendResponse(exchange, 405, "Method Not Allowed".getBytes(), "text/plain");
                return;
            }

            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            if (contentType == null || !contentType.contains("multipart/form-data")) {
                sendResponse(exchange, 400, "Expected multipart/form-data".getBytes(), "text/plain");
                return;
            }

            String boundary = extractBoundary(contentType);
            byte[] body = readAllBytes(exchange.getRequestBody());
            Map<String, byte[]> fileParts = new HashMap<>();
            Map<String, String> textParts = new HashMap<>();
            Map<String, String> fileNames = new HashMap<>();

            parseMultipart(body, boundary, textParts, fileParts, fileNames);

            String title = textParts.getOrDefault("title", "Untitled");
            String description = textParts.getOrDefault("description", "");
            byte[] videoBytes = fileParts.get("video");

            if (videoBytes == null) {
                sendResponse(exchange, 400, "No video file received".getBytes(), "text/plain");
                return;
            }

            // Save the video file to disk with a unique, filesystem-safe name
            String originalName = fileNames.getOrDefault("video", "upload.mp4");
            String safeName = System.currentTimeMillis() + "_" + originalName.replaceAll("[^a-zA-Z0-9._-]", "_");
            File out = new File(VIDEOS_DIR, safeName);
            new File(VIDEOS_DIR).mkdirs();
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(videoBytes);
            }

            VIDEOS.add(0, newEntry(title, description, safeName));

            sendResponse(exchange, 200, "{\"status\":\"ok\"}".getBytes(), "application/json");
        }
    }

    // =========================================================
    //  4. STREAM HANDLER -- GET /stream/<filename>
    //     Supports HTTP Range requests -> HTTP 206 Partial Content
    //     This is the core "streaming" mechanic: instead of sending
    //     the whole file, the server sends only the byte range the
    //     browser asks for, which is how seeking/scrubbing works.
    // =========================================================
    static class StreamHandler implements HttpHandler {
        public void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            String filename = path.substring("/stream/".length());
            File videoFile = new File(VIDEOS_DIR, filename);

            if (!videoFile.exists()) {
                sendResponse(exchange, 404, "Video file not found".getBytes(), "text/plain");
                return;
            }

            long fileLength = videoFile.length();
            String range = exchange.getRequestHeaders().getFirst("Range");

            exchange.getResponseHeaders().add("Content-Type", "video/mp4");
            exchange.getResponseHeaders().add("Accept-Ranges", "bytes");

            if (range == null) {
                // First request usually has no Range header -> send whole file
                exchange.getResponseHeaders().add("Content-Length", String.valueOf(fileLength));
                exchange.sendResponseHeaders(200, fileLength);
                try (OutputStream os = exchange.getResponseBody();
                     FileInputStream fis = new FileInputStream(videoFile)) {
                    copyStream(fis, os, fileLength);
                }
            } else {
                // Example header: "bytes=1048576-"
                long[] bounds = parseRange(range, fileLength);
                long start = bounds[0];
                long end = bounds[1];
                long contentLength = end - start + 1;

                exchange.getResponseHeaders().add("Content-Range", "bytes " + start + "-" + end + "/" + fileLength);
                exchange.getResponseHeaders().add("Content-Length", String.valueOf(contentLength));
                exchange.sendResponseHeaders(206, contentLength); // 206 = Partial Content

                try (RandomAccessFile raf = new RandomAccessFile(videoFile, "r");
                     OutputStream os = exchange.getResponseBody()) {
                    raf.seek(start);
                    byte[] buffer = new byte[8192];
                    long remaining = contentLength;
                    while (remaining > 0) {
                        int read = raf.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (read == -1) break;
                        os.write(buffer, 0, read);
                        remaining -= read;
                    }
                }
            }
        }
    }

    // =========================================================
    //  Helpers
    // =========================================================

    static void sendResponse(HttpExchange exchange, int status, byte[] body, String contentType) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }

    static void copyStream(InputStream in, OutputStream out, long length) throws IOException {
        byte[] buffer = new byte[8192];
        long remaining = length;
        int read;
        while (remaining > 0 && (read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining))) != -1) {
            out.write(buffer, 0, read);
            remaining -= read;
        }
    }

    static String contentTypeFor(String path) {
        if (path.endsWith(".html")) return "text/html";
        if (path.endsWith(".css")) return "text/css";
        if (path.endsWith(".js")) return "application/javascript";
        if (path.endsWith(".json")) return "application/json";
        if (path.endsWith(".mp4")) return "video/mp4";
        if (path.endsWith(".png")) return "image/png";
        if (path.endsWith(".jpg") || path.endsWith(".jpeg")) return "image/jpeg";
        return "application/octet-stream";
    }

    // Parses "bytes=START-END" (END is optional) into [start, end]
    static long[] parseRange(String rangeHeader, long fileLength) {
        String spec = rangeHeader.replace("bytes=", "");
        String[] parts = spec.split("-");
        long start = Long.parseLong(parts[0]);
        long end = (parts.length > 1 && !parts[1].isEmpty()) ? Long.parseLong(parts[1]) : fileLength - 1;
        if (end >= fileLength) end = fileLength - 1;
        return new long[]{start, end};
    }

    static byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = in.read(chunk)) != -1) buffer.write(chunk, 0, read);
        return buffer.toByteArray();
    }

    static String extractBoundary(String contentType) {
        int idx = contentType.indexOf("boundary=");
        String boundary = contentType.substring(idx + "boundary=".length());
        if (boundary.startsWith("\"")) boundary = boundary.substring(1, boundary.length() - 1);
        return "--" + boundary;
    }

    // Hand-written multipart/form-data parser: no external libraries used.
    // Splits the raw request body on the boundary marker, then separates
    // each part's headers (ASCII text) from its raw content (bytes).
    static void parseMultipart(byte[] data, String boundary,
                                Map<String, String> textParts,
                                Map<String, byte[]> fileParts,
                                Map<String, String> fileNames) {
        byte[] boundaryBytes = boundary.getBytes();
        List<Integer> markers = new ArrayList<>();
        int idx = 0;
        while ((idx = indexOf(data, boundaryBytes, idx)) != -1) {
            markers.add(idx);
            idx += boundaryBytes.length;
        }

        for (int i = 0; i < markers.size() - 1; i++) {
            int partStart = markers.get(i) + boundaryBytes.length;
            int partEnd = markers.get(i + 1);
            if (partStart >= partEnd) continue;

            byte[] headerSep = "\r\n\r\n".getBytes();
            int headerEnd = indexOf(data, headerSep, partStart);
            if (headerEnd == -1) continue;

            String headerText = new String(data, partStart, headerEnd - partStart).trim();
            int contentStart = headerEnd + headerSep.length;
            // strip trailing \r\n before the next boundary
            int contentEnd = partEnd - 2;
            if (contentEnd < contentStart) contentEnd = contentStart;

            String name = extractHeaderValue(headerText, "name");
            String filename = extractHeaderValue(headerText, "filename");

            byte[] content = Arrays.copyOfRange(data, contentStart, contentEnd);

            if (filename != null && !filename.isEmpty()) {
                fileParts.put(name, content);
                fileNames.put(name, filename);
            } else {
                textParts.put(name, new String(content, java.nio.charset.StandardCharsets.UTF_8));
            }
        }
    }

    static String extractHeaderValue(String headerText, String key) {
        String marker = key + "=\"";
        int start = headerText.indexOf(marker);
        if (start == -1) return null;
        start += marker.length();
        int end = headerText.indexOf("\"", start);
        return headerText.substring(start, end);
    }

    static int indexOf(byte[] data, byte[] pattern, int from) {
        outer:
        for (int i = from; i <= data.length - pattern.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    // Manual JSON serialization -- avoids needing an external library
    // (Gson/Jackson) since the data shape here is simple and fixed.
    static String toJsonArray(List<Map<String, String>> list) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            Map<String, String> item = list.get(i);
            sb.append("{");
            int f = 0;
            for (Map.Entry<String, String> entry : item.entrySet()) {
                if (f++ > 0) sb.append(",");
                sb.append("\"").append(entry.getKey()).append("\":\"")
                  .append(escapeJson(entry.getValue())).append("\"");
            }
            sb.append("}");
            if (i < list.size() - 1) sb.append(",");
        }
        sb.append("]");
        return sb.toString();
    }

    static String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }
}
