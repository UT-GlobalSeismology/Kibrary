package io.github.kensuke1984.kibrary.entrance;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Class for managing access tokens used to download data from EarthScope.
 * <p>
 * The refresh token is read from environment variable ES_OAUTH2__REFRESH_TOKEN,
 * and access tokens are obtained from it (and refreshed before they expire) at login.earthscope.org.
 * The refresh token can be prepared as follows:
 * <ol>
 * <li> Create an account at https://www.earthscope.org/user. </li>
 * <li> Install earthscope-cli (pip install earthscope-cli) and run "es login". </li>
 * <li> Save the refresh token to a file readable only by yourself, without showing it on the terminal:
 * "(umask 077; es user get-refresh-token {@literal >} /path/to/kibrary_refresh_token)". </li>
 * <li> Set the environment variable in your shell configuration:
 * "export ES_OAUTH2__REFRESH_TOKEN="$(cat /path/to/kibrary_refresh_token)"". </li>
 * </ol>
 * If the refresh token is rejected (e.g. invalid_grant), unset the environment variable, redo the above steps from "es login",
 * and restart the program.
 * <p>
 * When a new refresh token is returned from the token endpoint, it replaces the old one only in memory.
 * After restarting the program, the value of the environment variable is used again.
 * <p>
 * Tokens, request bodies, and response bodies are never output.
 * Tokens are sent only to HTTPS URLs of earthscope.org or its subdomains.
 *
 * @since 2026/10/19
 * @author AI by otsuru
 */
class EarthScopeTokenManager {

    /**
     * Name of environment variable to set the refresh token. This is the same as that used in the official EarthScope SDK.
     */
    static final String REFRESH_TOKEN_ENV = "ES_OAUTH2__REFRESH_TOKEN";
    private static final String TOKEN_URL = "https://login.earthscope.org/oauth/token";
    /**
     * Public client ID used in the official EarthScope SDK.
     */
    private static final String CLIENT_ID = "b9DtAFBd6QvMg761vI3YhYquNZbJX5G0";
    /**
     * [ms] Timeout for connecting and reading in token requests.
     */
    private static final int TIMEOUT = 30_000;
    /**
     * [byte] Maximum size of response to read from the token endpoint.
     */
    private static final int MAX_RESPONSE_SIZE = 64 * 1024;
    /**
     * [s] Lifetime of access token to assume when it is not given in the response.
     */
    private static final long DEFAULT_EXPIRES_IN = 3600;
    /**
     * [s] Maximum margin before expiration to refresh the access token.
     */
    private static final long MAX_REFRESH_MARGIN = 3600;
    /**
     * OAuth error codes that may be shown in messages.
     */
    private static final List<String> REPORTABLE_ERRORS = Arrays.asList("invalid_grant", "invalid_request", "invalid_client",
            "unauthorized_client", "unsupported_grant_type", "invalid_scope", "access_denied");

    private static String refreshToken;
    private static String accessToken;
    /**
     * Time when the access token expires.
     */
    private static Instant expiresAt;
    /**
     * [s] Margin before expiration to refresh the access token.
     */
    private static long refreshMargin;

    private EarthScopeTokenManager() {}

    /**
     * Checks whether the refresh token is set in the environment variable.
     * @return (boolean) Whether the refresh token is set.
     */
    static boolean isConfigured() {
        String value = System.getenv(REFRESH_TOKEN_ENV);
        return value != null && !value.trim().isEmpty();
    }

    /**
     * Checks whether a URL is allowed to receive tokens.
     * Only HTTPS URLs of earthscope.org or its subdomains are allowed.
     * @param url (URL) URL to check.
     * @return (boolean) Whether tokens may be sent to the URL.
     */
    static boolean isTokenRecipient(URL url) {
        if (!"https".equalsIgnoreCase(url.getProtocol())) return false;
        String host = url.getHost().toLowerCase(Locale.ROOT);
        return host.equals("earthscope.org") || host.endsWith(".earthscope.org");
    }

    /**
     * Returns a valid access token, refreshing it if it is close to expiration.
     * If the refresh fails temporarily (e.g. timeout, HTTP 429, 5xx), the current access token is returned as long as it has not expired.
     * @return (String) Access token.
     * @throws EarthScopeAuthenticationException if the refresh token is not set or is rejected.
     * @throws IOException if the access token cannot be obtained due to other reasons.
     */
    static synchronized String getAccessToken() throws IOException {
        Instant now = Instant.now();
        if (accessToken != null && now.isBefore(expiresAt.minusSeconds(refreshMargin))) return accessToken;

        try {
            refresh();
        } catch (EarthScopeAuthenticationException e) {
            throw e;
        } catch (IOException e) {
            // when refresh fails temporarily, use the current access token if it has not expired yet
            if (accessToken != null && now.isBefore(expiresAt)) {
                System.err.println("  ! Failed to refresh EarthScope access token (" + e.getClass().getSimpleName() + ": " + e.getMessage()
                        + "). Using the current one, which is still valid.");
                return accessToken;
            }
            throw e;
        }
        return accessToken;
    }

    /**
     * Discards the current access token so that a new one will be obtained next time.
     * This is used when the access token is rejected.
     */
    static synchronized void invalidate() {
        accessToken = null;
    }

    /**
     * Obtains a new access token using the refresh token.
     * @throws EarthScopeAuthenticationException if the refresh token is not set or is rejected.
     * @throws IOException if the access token cannot be obtained due to other reasons.
     */
    private static void refresh() throws IOException {
        if (refreshToken == null) {
            String value = System.getenv(REFRESH_TOKEN_ENV);
            if (value == null || value.trim().isEmpty())
                throw new EarthScopeAuthenticationException("Environment variable " + REFRESH_TOKEN_ENV + " is not set.");
            if (!isValidToken(value.trim()))
                throw new EarthScopeAuthenticationException("Environment variable " + REFRESH_TOKEN_ENV + " contains invalid characters.");
            refreshToken = value.trim();
        }

        String requestBody = "grant_type=refresh_token"
                + "&client_id=" + URLEncoder.encode(CLIENT_ID, "UTF-8")
                + "&refresh_token=" + URLEncoder.encode(refreshToken, "UTF-8");

        HttpURLConnection connection = (HttpURLConnection) new URL(TOKEN_URL).openConnection();
        try {
            // send only to the fixed URL, without following redirects
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(TIMEOUT);
            connection.setReadTimeout(TIMEOUT);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            connection.setRequestProperty("Accept", "application/json");
            try (OutputStream outputStream = connection.getOutputStream()) {
                outputStream.write(requestBody.getBytes(StandardCharsets.UTF_8));
            }

            int code = connection.getResponseCode();
            if (code == HttpURLConnection.HTTP_OK) {
                String response;
                try (InputStream inputStream = connection.getInputStream()) {
                    response = readLimited(inputStream);
                }

                String newAccessToken = extractString(response, "access_token");
                if (!isValidToken(newAccessToken))
                    throw new IOException("Response from EarthScope token endpoint does not contain a valid access token.");
                String newRefreshToken = extractString(response, "refresh_token");
                if (newRefreshToken != null && !isValidToken(newRefreshToken))
                    throw new IOException("Response from EarthScope token endpoint contains an invalid refresh token.");
                long expiresIn = extractPositiveLong(response, "expires_in");
                if (expiresIn <= 0 || expiresIn > Integer.MAX_VALUE) expiresIn = DEFAULT_EXPIRES_IN;

                if (newRefreshToken != null) refreshToken = newRefreshToken;
                accessToken = newAccessToken;
                expiresAt = Instant.now().plusSeconds(expiresIn);
                refreshMargin = Math.min(MAX_REFRESH_MARGIN, expiresIn / 2);

            } else if (code == HttpURLConnection.HTTP_BAD_REQUEST || code == HttpURLConnection.HTTP_UNAUTHORIZED
                    || code == HttpURLConnection.HTTP_FORBIDDEN) {
                // read only the OAuth error code, and show it only if it is a known one
                String error = null;
                try (InputStream errorStream = connection.getErrorStream()) {
                    if (errorStream != null) error = extractString(readLimited(errorStream), "error");
                } catch (IOException e) {
                    // the error code is used only for the message, so ignore failures here
                }
                String message = "EarthScope rejected the refresh token (HTTP " + code
                        + (REPORTABLE_ERRORS.contains(error) ? ", " + error : "") + ").";
                message += " Obtain a new refresh token (es login; es user get-refresh-token), reset " + REFRESH_TOKEN_ENV
                        + ", and restart.";
                throw new EarthScopeAuthenticationException(message);

            } else {
                throw new IOException("EarthScope token endpoint returned HTTP " + code + ".");
            }
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Reads an input stream as a UTF-8 string, up to {@link #MAX_RESPONSE_SIZE} bytes.
     * @param inputStream (InputStream) Stream to read.
     * @return (String) Content of the stream.
     * @throws IOException if the content is too large or reading fails.
     */
    private static String readLimited(InputStream inputStream) throws IOException {
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = inputStream.read(buffer)) != -1) {
            if (outputStream.size() + n > MAX_RESPONSE_SIZE)
                throw new IOException("Response from EarthScope token endpoint is too large.");
            outputStream.write(buffer, 0, n);
        }
        return new String(outputStream.toByteArray(), StandardCharsets.UTF_8);
    }

    /**
     * Extracts the first string value for a key in a JSON text. JSON escapes in the value are restored.
     * @param json (String) JSON text.
     * @param key (String) Key to search for.
     * @return (String) The value, or null if not found or not a valid string.
     */
    private static String extractString(String json, String key) {
        Matcher matcher = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        if (!matcher.find()) return null;
        return unescapeJson(matcher.group(1));
    }

    /**
     * Extracts the first non-negative integer value for a key in a JSON text.
     * @param json (String) JSON text.
     * @param key (String) Key to search for.
     * @return (long) The value, or -1 if not found or not a valid integer.
     */
    private static long extractPositiveLong(String json, String key) {
        Matcher matcher = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(\\d+)").matcher(json);
        if (!matcher.find()) return -1;
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Restores escape sequences in a JSON string value.
     * @param escaped (String) Content of a JSON string, without the surrounding quotes.
     * @return (String) Unescaped string, or null if an invalid escape sequence is included.
     */
    private static String unescapeJson(String escaped) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < escaped.length(); i++) {
            char c = escaped.charAt(i);
            if (c != '\\') {
                builder.append(c);
                continue;
            }
            i++;
            if (i >= escaped.length()) return null;
            char e = escaped.charAt(i);
            switch (e) {
            case '"':
            case '\\':
            case '/':
                builder.append(e);
                break;
            case 'b':
                builder.append('\b');
                break;
            case 'f':
                builder.append('\f');
                break;
            case 'n':
                builder.append('\n');
                break;
            case 'r':
                builder.append('\r');
                break;
            case 't':
                builder.append('\t');
                break;
            case 'u':
                if (i + 4 >= escaped.length()) return null;
                try {
                    builder.append((char) Integer.parseInt(escaped.substring(i + 1, i + 5), 16));
                } catch (NumberFormatException ex) {
                    return null;
                }
                i += 4;
                break;
            default:
                return null;
            }
        }
        return builder.toString();
    }

    /**
     * Checks whether a token is non-empty and consists only of printable ASCII characters without spaces,
     * so that it can be safely put in an HTTP header.
     * @param token (String) Token to check.
     * @return (boolean) Whether the token is valid.
     */
    private static boolean isValidToken(String token) {
        if (token == null || token.isEmpty()) return false;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c <= 0x20 || c >= 0x7f) return false;
        }
        return true;
    }

}
