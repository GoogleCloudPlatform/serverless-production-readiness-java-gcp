package com.example.quotes.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class QuoteLLMInVertexServiceTest {

  @Test
  void getOauth2Token_doesNotPrintValidTokenToStdoutOrStderr() throws IOException {
    String secretToken = "dummy-oauth2-test-secret-access-token-valid-12345";
    Date futureExpiry = Date.from(Instant.now().plusSeconds(3600));
    GoogleCredentials credentials = GoogleCredentials.create(new AccessToken(secretToken, futureExpiry));

    PrintStream originalOut = System.out;
    PrintStream originalErr = System.err;
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();
    try {
      System.setOut(new PrintStream(outBuffer, true, StandardCharsets.UTF_8));
      System.setErr(new PrintStream(errBuffer, true, StandardCharsets.UTF_8));

      String token = QuoteLLMInVertexService.getOauth2Token(credentials);

      assertEquals(secretToken, token);
    } finally {
      System.setOut(originalOut);
      System.setErr(originalErr);
    }

    String stdout = outBuffer.toString(StandardCharsets.UTF_8);
    String stderr = errBuffer.toString(StandardCharsets.UTF_8);
    assertFalse(stdout.contains(secretToken), "stdout must never contain OAuth2 access token");
    assertFalse(stderr.contains(secretToken), "stderr must never contain OAuth2 access token");
    assertTrue(stdout.isEmpty(), "getOauth2Token should not print anything to stdout");
    assertTrue(stderr.isEmpty(), "getOauth2Token should not print anything to stderr");
  }

  @Test
  void getOauth2Token_refreshesExpiredTokenWithoutPrintingToStdoutOrStderr() throws IOException {
    String expiredTokenValue = "dummy-oauth2-test-expired-secret-token-old-11111";
    String refreshedTokenValue = "dummy-oauth2-test-refreshed-secret-token-new-99999";
    Date pastExpiry = Date.from(Instant.now().minusSeconds(3600));
    Date futureExpiry = Date.from(Instant.now().plusSeconds(3600));
    AtomicBoolean refreshed = new AtomicBoolean(false);

    GoogleCredentials credentials = new GoogleCredentials(new AccessToken(expiredTokenValue, pastExpiry)) {
      @Override
      public AccessToken refreshAccessToken() {
        refreshed.set(true);
        return new AccessToken(refreshedTokenValue, futureExpiry);
      }
    };

    PrintStream originalOut = System.out;
    PrintStream originalErr = System.err;
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();
    try {
      System.setOut(new PrintStream(outBuffer, true, StandardCharsets.UTF_8));
      System.setErr(new PrintStream(errBuffer, true, StandardCharsets.UTF_8));

      String token = QuoteLLMInVertexService.getOauth2Token(credentials);

      assertTrue(refreshed.get(), "Expired credentials should be refreshed");
      assertEquals(refreshedTokenValue, token);
    } finally {
      System.setOut(originalOut);
      System.setErr(originalErr);
    }

    String stdout = outBuffer.toString(StandardCharsets.UTF_8);
    String stderr = errBuffer.toString(StandardCharsets.UTF_8);
    assertFalse(stdout.contains(expiredTokenValue), "stdout must never contain expired token");
    assertFalse(stdout.contains(refreshedTokenValue), "stdout must never contain refreshed token");
    assertFalse(stderr.contains(expiredTokenValue), "stderr must never contain expired token");
    assertFalse(stderr.contains(refreshedTokenValue), "stderr must never contain refreshed token");
  }

  @Test
  void getOauth2Token_throwsWhenCredentialsReturnNullToken() {
    GoogleCredentials emptyCredentials = new GoogleCredentials() {
      @Override
      public void refreshIfExpired() {
        // Simulate credentials that remain without a token after refresh check
      }
    };

    assertThrows(IOException.class, () -> QuoteLLMInVertexService.getOauth2Token(emptyCredentials));
  }

  @Test
  void findRandomQuote_usesBearerTokenWithoutPrintingIt() throws Exception {
    String secretToken = "dummy-oauth2-test-e2e-vertex-secret-token-77777";
    Date futureExpiry = Date.from(Instant.now().plusSeconds(3600));
    GoogleCredentials stubCredentials = GoogleCredentials.create(new AccessToken(secretToken, futureExpiry));
    AtomicReference<String> receivedAuthHeader = new AtomicReference<>();

    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/v1/chat/completions", exchange -> {
      receivedAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
      String responseBody = """
          {
            "id": "chatcmpl-test",
            "object": "chat.completion",
            "created": 1700000000,
            "model": "google/gemini-2.0-flash",
            "choices": [{
              "index": 0,
              "message": {
                "role": "assistant",
                "content": "```json\\n{\\"author\\":\\"Mark Twain\\",\\"quote\\":\\"Test quote\\",\\"book\\":\\"Test book\\"}\\n```"
              },
              "finish_reason": "stop"
            }]
          }
          """;
      byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, bytes.length);
      try (OutputStream os = exchange.getResponseBody()) {
        os.write(bytes);
      }
    });
    server.start();

    PrintStream originalOut = System.out;
    PrintStream originalErr = System.err;
    ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
    ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();
    try {
      MockEnvironment env = new MockEnvironment()
          .withProperty("spring.ai.openai.vertex.ai.chat.base-url", "http://127.0.0.1:" + server.getAddress().getPort())
          .withProperty("spring.ai.openai.vertex.ai.chat.completions-path", "/v1/chat/completions")
          .withProperty("spring.ai.openai.vertex.ai.chat.options.model", "google/gemini-2.0-flash");

      QuoteLLMInVertexService service = new QuoteLLMInVertexService(env) {
        @Override
        GoogleCredentials loadApplicationDefaultCredentials() {
          return stubCredentials;
        }
      };

      System.setOut(new PrintStream(outBuffer, true, StandardCharsets.UTF_8));
      System.setErr(new PrintStream(errBuffer, true, StandardCharsets.UTF_8));

      Quote quote = service.findRandomQuote();

      assertEquals("Mark Twain", quote.getAuthor());
      assertEquals("Test quote", quote.getQuote());
      assertEquals("Test book", quote.getBook());
      assertEquals("Bearer " + secretToken, receivedAuthHeader.get());
    } finally {
      System.setOut(originalOut);
      System.setErr(originalErr);
      server.stop(0);
    }

    String stdout = outBuffer.toString(StandardCharsets.UTF_8);
    String stderr = errBuffer.toString(StandardCharsets.UTF_8);
    assertFalse(stdout.contains(secretToken), "stdout must never contain OAuth2 access token");
    assertFalse(stderr.contains(secretToken), "stderr must never contain OAuth2 access token");
    assertFalse(stdout.contains("Access Token"), "stdout must not print Access Token message");
  }
}
