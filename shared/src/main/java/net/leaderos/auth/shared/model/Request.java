package net.leaderos.auth.shared.model;

import lombok.Getter;
import lombok.SneakyThrows;
import net.leaderos.auth.shared.Shared;
import net.leaderos.auth.shared.enums.ErrorCode;
import net.leaderos.auth.shared.model.request.RequestType;
import org.jetbrains.annotations.NotNull;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Request abstracted class
 */
public abstract class Request {

    private static final int CONNECT_TIMEOUT_MILLIS = 10_000;
    private static final int READ_TIMEOUT_MILLIS = 30_000;
    /** Panel answers are small JSON documents; anything larger is refused instead of filling memory. */
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;

    /**
     * body of request
     */
    private String body;

    /**
     * url of request
     */
    private URL url;

    /**
     * key of request
     */
    private String apiKey;

    /**
     * HtmlRequest object
     */
    private HttpURLConnection connection;

    /**
     * Response object
     */
    @Getter
    private Response response;

    /**
     * Request constructor
     *
     * @param api  of request
     * @param body of request
     * @param type of request type (POST or GET)
     * @throws IOException for HttpUrlConnection
     */
    public Request(String api, Map<String, String> body, @NotNull RequestType type) throws IOException {
        this.body = encodeFormData(body);
        this.url = new URL(Shared.getLink() + "/api/" + api);
        this.apiKey = Shared.getApiKey();
        this.connection = (HttpURLConnection) this.url.openConnection();
        this.connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
        this.connection.setReadTimeout(READ_TIMEOUT_MILLIS);
        // Request type selector
        connection.setRequestMethod(type.name().toUpperCase());

        // Request Properties
        this.connection.setRequestProperty("X-Api-Key", this.apiKey);
        this.connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");

        // Writes body if there is any
        if (this.body != null) {
            this.connection.setDoOutput(true); // We will write OutputStream to this request
            try (OutputStreamWriter writer = new OutputStreamWriter(this.connection.getOutputStream(),
                    StandardCharsets.UTF_8)) {
                writer.write(this.body);
            }
        }

        try {
            int responseCode = connection.getResponseCode();
            boolean status = (responseCode == HttpURLConnection.HTTP_CREATED
                    || responseCode == HttpURLConnection.HTTP_ACCEPTED
                    || responseCode == HttpURLConnection.HTTP_OK);

            String responseString = status ? getStream(connection.getInputStream())
                    : getStream(connection.getErrorStream());
            try {
                JSONObject obj = getResponseObj(responseString);
                this.response = new Response(responseCode, status, obj,
                        obj.has("error") ? obj.optEnum(ErrorCode.class, "error", ErrorCode.UNKNOWN_ERROR) : null);

                Shared.getDebugAPI().send("Response Code: " + responseCode, false);
                Shared.getDebugAPI().send("URL: " + this.url, false);
                Shared.getDebugAPI().send(responseString, false);
            } catch (Exception e) {
                // An unreadable answer is an error, never a success.
                this.response = new Response(responseCode, false, new JSONObject(), ErrorCode.UNKNOWN_ERROR);
                Shared.getDebugAPI().send("URL: " + this.url, false);
                Shared.getDebugAPI().send("Unreadable panel response: " + e.getMessage(), true);
            }
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Data encoder for request
     *
     * @param data body
     * @return String value
     */
    private static String encodeFormData(Map<String, String> data) {
        try {
            StringBuilder encodedData = new StringBuilder();
            for (Map.Entry<String, String> entry : data.entrySet()) {
                if (encodedData.length() != 0) {
                    encodedData.append("&");
                }
                encodedData.append(entry.getKey());
                encodedData.append("=");
                encodedData.append(URLEncoder.encode(entry.getValue(), "UTF-8"));
            }
            return encodedData.toString();
        } catch (NullPointerException | UnsupportedEncodingException e) {
            return null;
        }
    }

    /**
     * Gets response of request
     *
     * @return JSONObject of response
     * @throws IOException for reader errors
     */
    private String getStream(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        // The panel answers in UTF-8; the platform charset (e.g. cp1254) would corrupt names.
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (out.size() + read > MAX_RESPONSE_BYTES) {
                    throw new IOException("Panel response larger than " + MAX_RESPONSE_BYTES + " bytes");
                }
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /**
     * Gets response of request
     *
     * @return JSONObject of response
     */
    @SneakyThrows
    private JSONObject getResponseObj(String responseString) {
        JSONObject response;
        try {
            response = new JSONObject(responseString);
        } catch (JSONException jsonException) {
            JSONArray jsonArray = new JSONArray(responseString);
            response = new JSONObject();
            response.put("array", jsonArray);
        }

        return response;
    }

}
