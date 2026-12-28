package io.github.ubiquitous.source;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.util.io.HttpRequests;
import com.intellij.util.io.RequestBuilder;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Shared code for requests to the APIs of glossary sources. Follows the IDE's proxy and certificate settings. Call this
 * in the background.
 */
public final class ApiRequest {

    /** Error responses are returned without an exception, so check {@code status}. */
    public record Response(int status, String body) {

        public JsonObject json() throws IOException {
            try {
                return JsonParser.parseString(body).getAsJsonObject();
            } catch (JsonParseException | IllegalStateException e) {
                throw new IOException(e.getMessage(), e);
            }
        }
    }

    private ApiRequest() {
    }

    /**
     * {@code authorization} is the value of the Authorization header. With a {@code body}, pass a POST or PUT builder.
     */
    public static Response send(RequestBuilder builder, @Nullable String authorization, @Nullable String body) throws IOException {
        // Following a redirect would send the credentials there too
        return builder.followRedirects(authorization == null).throwStatusCodeException(false).gzip(false)
                .tuner(connection -> {
                    if (authorization != null) connection.setRequestProperty("Authorization", authorization);
                })
                .connect(request -> {
                    if (body != null) request.write(body);
                    return read(request);
                });
    }

    private static Response read(HttpRequests.Request request) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) request.getConnection();
        int status = connection.getResponseCode();
        if (status < 400) return new Response(status, request.readString());
        // The body of an error must be read separately
        try (InputStream body = connection.getErrorStream()) {
            return new Response(status, body == null ? "" : new String(body.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    public static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** The format of URL queries and form bodies. */
    public static String form(Map<String, String> values) {
        return values.entrySet().stream().map(entry -> entry.getKey() + "=" + encode(entry.getValue())).collect(Collectors.joining("&"));
    }
}
