package com.ndai.staff.recruitment;

import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.Json;
import com.ndai.staff.common.RateLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

/** Abuse controls for the no-login careers routes (spec 6.5): rate limits, captcha, virus scan. */
@Component
class PublicGuards {

    private static final Logger log = LoggerFactory.getLogger(PublicGuards.class);

    private final RateLimiter limiter;
    private final String turnstileSecret;
    private final String clamHost;
    private final int clamPort;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    PublicGuards(RateLimiter limiter, @Value("${app.careers.turnstile-secret:}") String turnstileSecret,
                 @Value("${app.careers.clamav-host:}") String clamHost, @Value("${app.careers.clamav-port:3310}") int clamPort) {
        this.limiter = limiter;
        this.turnstileSecret = turnstileSecret;
        this.clamHost = clamHost;
        this.clamPort = clamPort;
    }

    boolean captchaRequired() {
        return !turnstileSecret.isBlank();
    }

    /** 30 job reads a minute per IP. */
    void read(String ip) {
        limiter.check("careers-read:" + ip, 30, Duration.ofMinutes(1));
    }

    /** 5 submissions an hour per IP, 3 a day per email across the org. */
    void submit(String ip, String orgId, String email) {
        limiter.check("careers-submit:" + ip, 5, Duration.ofHours(1));
        limiter.check("careers-email:" + orgId + ":" + email.toLowerCase(Locale.ROOT), 3, Duration.ofDays(1));
    }

    /** Uploads: 30 an hour per IP (a form has at most 6 files). */
    void upload(String ip) {
        limiter.check("careers-upload:" + ip, 30, Duration.ofHours(1));
    }

    /** Token actions (status, withdraw, offers): 60 a minute per IP. */
    void token(String ip) {
        limiter.check("careers-token:" + ip, 60, Duration.ofMinutes(1));
    }

    /** Cloudflare Turnstile. Skipped when no secret is configured (local development). */
    void captcha(String token, String ip) {
        if (!captchaRequired()) return;
        if (token == null || token.isBlank()) throw captchaFailed();
        String form = "secret=" + enc(turnstileSecret) + "&response=" + enc(token) + "&remoteip=" + enc(ip);
        try {
            HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create("https://challenges.cloudflare.com/turnstile/v0/siteverify"))
                    .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
            Map<String, Object> body = Json.read(res.body(), new TypeReference<Map<String, Object>>() {
            });
            if (!Boolean.TRUE.equals(body.get("success"))) throw captchaFailed();
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Turnstile check failed: {}", e.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CAPTCHA_UNAVAILABLE", "We couldn't check the captcha. Try again.");
        }
    }

    /** clamd INSTREAM scan. Skipped when CLAMAV_HOST isn't set; fails closed when it is set but unreachable. */
    void scan(byte[] bytes) {
        if (clamHost.isBlank()) return;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(clamHost, clamPort), 5000);
            socket.setSoTimeout(30_000);
            OutputStream out = socket.getOutputStream();
            DataOutputStream data = new DataOutputStream(out);
            data.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            for (int i = 0; i < bytes.length; i += 8192) {
                int n = Math.min(8192, bytes.length - i);
                data.writeInt(n);
                data.write(bytes, i, n);
            }
            data.writeInt(0);
            data.flush();
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream reply = new ByteArrayOutputStream();
            int b;
            while ((b = in.read()) > 0) reply.write(b);
            String result = reply.toString(StandardCharsets.US_ASCII);
            if (result.contains("FOUND")) {
                throw ApiException.unprocessable("FILE_INFECTED", "This file looks infected, so we can't accept it. Upload a clean copy.");
            }
            if (!result.contains("OK")) throw new IllegalStateException("clamd said: " + result);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Virus scan unavailable: {}", e.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SCAN_UNAVAILABLE", "We couldn't check this file right now. Try again shortly.");
        }
    }

    private static ApiException captchaFailed() {
        return ApiException.badRequest("Please complete the captcha and try again");
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }
}
