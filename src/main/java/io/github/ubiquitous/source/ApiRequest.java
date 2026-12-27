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

/** 원본 서비스의 API에 요청을 보내는 공통 코드. IDE의 프록시와 인증서 설정을 따른다. 백그라운드에서 부른다. */
public final class ApiRequest {

    /** 오류 응답도 예외 없이 돌려주므로 status를 확인해야 한다. */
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

    /** authorization은 Authorization 머리글의 값이다. body가 있으면 builder를 POST나 PUT으로 만들어 넘긴다. */
    public static Response send(RequestBuilder builder, @Nullable String authorization, @Nullable String body) throws IOException {
        // 다른 주소로 옮겨 가면 로그인 정보도 그곳으로 보내게 된다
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
        // 오류의 본문은 따로 읽어야 한다
        try (InputStream body = connection.getErrorStream()) {
            return new Response(status, body == null ? "" : new String(body.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    public static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** 주소의 쿼리와 폼 본문에 쓰는 형식. */
    public static String form(Map<String, String> values) {
        return values.entrySet().stream().map(entry -> entry.getKey() + "=" + encode(entry.getValue())).collect(Collectors.joining("&"));
    }
}
