package services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class SummarizationTokenTest {

    @Test
    void getToken_doesNotPrintValidTokenToStdoutOrStderr() throws IOException {
        String secretToken = "dummy-oauth2-test-secret-access-token-summarization";
        Date futureExpiry = Date.from(Instant.now().plusSeconds(3600));
        GoogleCredentials credentials = GoogleCredentials.create(new AccessToken(secretToken, futureExpiry));

        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(outBuffer, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(errBuffer, true, StandardCharsets.UTF_8));

            String token = SummarizationTests.getToken(credentials);

            assertEquals(secretToken, token);
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }

        String stdout = outBuffer.toString(StandardCharsets.UTF_8);
        String stderr = errBuffer.toString(StandardCharsets.UTF_8);
        assertFalse(stdout.contains(secretToken), "stdout must never contain OAuth2 access token");
        assertFalse(stderr.contains(secretToken), "stderr must never contain OAuth2 access token");
        assertTrue(stdout.isEmpty(), "getToken should not write to stdout");
        assertTrue(stderr.isEmpty(), "getToken should not write to stderr");
    }

    @Test
    void getToken_refreshesExpiredTokenWithoutPrinting() throws IOException {
        String expiredToken = "dummy-oauth2-test-expired-summarization-token";
        String refreshedToken = "dummy-oauth2-test-refreshed-summarization-token";
        AtomicBoolean refreshed = new AtomicBoolean(false);
        GoogleCredentials credentials = new GoogleCredentials(
                new AccessToken(expiredToken, Date.from(Instant.now().minusSeconds(3600)))) {
            @Override
            public AccessToken refreshAccessToken() {
                refreshed.set(true);
                return new AccessToken(refreshedToken, Date.from(Instant.now().plusSeconds(3600)));
            }
        };

        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(outBuffer, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(errBuffer, true, StandardCharsets.UTF_8));

            String token = SummarizationTests.getToken(credentials);

            assertTrue(refreshed.get());
            assertEquals(refreshedToken, token);
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }

        String stdout = outBuffer.toString(StandardCharsets.UTF_8);
        String stderr = errBuffer.toString(StandardCharsets.UTF_8);
        assertFalse(stdout.contains(expiredToken));
        assertFalse(stdout.contains(refreshedToken));
        assertFalse(stderr.contains(expiredToken));
        assertFalse(stderr.contains(refreshedToken));
    }

    @Test
    void getToken_throwsWhenTokenUnavailable() {
        GoogleCredentials emptyCredentials = new GoogleCredentials() {
            @Override
            public void refreshIfExpired() {
                // Simulate credentials that remain without a token after refresh check
            }
        };

        assertThrows(IOException.class, () -> SummarizationTests.getToken(emptyCredentials));
    }
}
