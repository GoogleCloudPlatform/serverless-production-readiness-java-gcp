/*
 * Copyright 2026 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.example.quotes;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.endpoint.web.ExposableWebEndpoint;
import org.springframework.boot.actuate.endpoint.web.WebEndpointsSupplier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "server.address=127.0.0.1"
)
class ActuatorSecurityTest {

  @LocalServerPort
  private int port;

  @Autowired
  private WebEndpointsSupplier webEndpointsSupplier;

  private final HttpClient httpClient = HttpClient.newBuilder()
      .followRedirects(HttpClient.Redirect.NEVER)
      .build();

  private HttpResponse<String> get(String path) throws Exception {
    HttpRequest request = HttpRequest.newBuilder()
        .uri(URI.create("http://127.0.0.1:" + port + path))
        .GET()
        .build();
    return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void onlyHealthAndInfoWebEndpointsAreExposed() {
    Set<String> exposedEndpointIds = webEndpointsSupplier.getEndpoints().stream()
        .map(ExposableWebEndpoint::getEndpointId)
        .map(Object::toString)
        .collect(Collectors.toSet());
    assertThat(exposedEndpointIds).containsExactlyInAnyOrder("health", "info");

    Set<String> exposedRootPaths = webEndpointsSupplier.getEndpoints().stream()
        .map(ExposableWebEndpoint::getRootPath)
        .collect(Collectors.toSet());
    assertThat(exposedRootPaths).containsExactlyInAnyOrder("health", "info");
  }

  @Test
  void startupRedirectsToActuatorHealth() throws Exception {
    HttpResponse<String> response = get("/startup");
    assertThat(response.statusCode()).isBetween(300, 399);
    assertThat(response.headers().firstValue("Location"))
        .isPresent()
        .get()
        .asString()
        .endsWith("/actuator/health");
  }

  @Test
  void healthEndpointIsAccessibleWithoutExposingDetails() throws Exception {
    HttpResponse<String> response = get("/actuator/health");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"status\":\"UP\"");
    assertThat(response.body()).doesNotContain("components");
    assertThat(response.body()).doesNotContain("Custom Health Check");
  }

  @Test
  void healthProbesAreAccessibleWithoutExposingDetails() throws Exception {
    HttpResponse<String> liveness = get("/actuator/health/liveness");
    assertThat(liveness.statusCode()).isEqualTo(200);
    assertThat(liveness.body()).contains("\"status\":\"UP\"");
    assertThat(liveness.body()).doesNotContain("components");

    HttpResponse<String> readiness = get("/actuator/health/readiness");
    assertThat(readiness.statusCode()).isEqualTo(200);
    assertThat(readiness.body()).contains("\"status\":\"UP\"");
    assertThat(readiness.body()).doesNotContain("components");
  }

  @Test
  void infoEndpointIsAccessible() throws Exception {
    HttpResponse<String> response = get("/actuator/info");
    assertThat(response.statusCode()).isEqualTo(200);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "heapdump",
      "env",
      "configprops",
      "threaddump",
      "mappings",
      "beans",
      "conditions",
      "loggers",
      "metrics",
      "prometheus",
      "shutdown"
  })
  void sensitiveAndUnauthenticatedMetricsEndpointsAreNotExposed(String endpointId) throws Exception {
    Set<String> exposedEndpointIds = webEndpointsSupplier.getEndpoints().stream()
        .map(ExposableWebEndpoint::getEndpointId)
        .map(Object::toString)
        .collect(Collectors.toSet());
    assertThat(exposedEndpointIds).doesNotContain(endpointId);

    // Even with Vaadin SPA fallback routing unmatched paths, no actuator payload or secrets are served
    HttpResponse<String> response = get("/actuator/" + endpointId);
    String contentType = response.headers().firstValue("Content-Type").orElse("");
    assertThat(contentType).doesNotContain("application/vnd.spring-boot.actuator");
    assertThat(contentType).doesNotContain("application/octet-stream");
    assertThat(contentType).doesNotContain("text/plain");
    assertThat(response.body()).doesNotContain("propertySources");
    assertThat(response.body()).doesNotContain("test-api-key");
    assertThat(response.body()).doesNotContain("jvm_memory");
  }
}
