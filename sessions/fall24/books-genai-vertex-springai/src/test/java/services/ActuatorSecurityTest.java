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
package services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.endpoint.web.ExposableWebEndpoint;
import org.springframework.boot.actuate.endpoint.web.WebEndpointsSupplier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import services.domain.dao.DataAccess;
import services.orchestration.BooksService;

@ActiveProfiles("test")
@SpringBootTest(
    webEnvironment = WebEnvironment.MOCK,
    properties = {
        "VERTEX_AI_GEMINI_PROJECT_ID=test-project",
        "VERTEX_AI_GEMINI_LOCATION=us-central1",
        "VERTEX_AI_GEMINI_MODEL=gemini-1.5-flash-001",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,org.springframework.cloud.function.web.mvc.ReactorAutoConfiguration"
    }
)
@ContextConfiguration(classes = BookImagesApplication.class)
@AutoConfigureMockMvc
class ActuatorSecurityTest {

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private WebEndpointsSupplier webEndpointsSupplier;

  @MockBean
  private DataAccess dataAccess;

  @MockBean
  private BooksService booksService;

  @Test
  void onlyHealthAndInfoWebEndpointsAreExposed() {
    Set<String> exposedEndpointIds = webEndpointsSupplier.getEndpoints().stream()
        .map(ExposableWebEndpoint::getEndpointId)
        .map(Object::toString)
        .collect(Collectors.toSet());
    assertThat(exposedEndpointIds).containsExactlyInAnyOrder("health", "info");
  }

  @Test
  void healthEndpointIsAccessibleWithoutExposingDetails() throws Exception {
    mockMvc.perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(jsonPath("$.components").doesNotExist())
        .andExpect(content().string(not(containsString("components"))))
        .andExpect(content().string(not(containsString("pword"))));
  }

  @Test
  void healthProbesAreAccessibleWithoutExposingDetails() throws Exception {
    mockMvc.perform(get("/actuator/health/liveness"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(jsonPath("$.components").doesNotExist());

    mockMvc.perform(get("/actuator/health/readiness"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(jsonPath("$.components").doesNotExist());
  }

  @Test
  void infoEndpointIsAccessible() throws Exception {
    mockMvc.perform(get("/actuator/info"))
        .andExpect(status().isOk());
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "/actuator/heapdump",
      "/actuator/env",
      "/actuator/configprops",
      "/actuator/threaddump",
      "/actuator/mappings",
      "/actuator/beans",
      "/actuator/conditions",
      "/actuator/loggers",
      "/actuator/metrics"
  })
  void sensitiveActuatorEndpointsAreNotExposed(String path) throws Exception {
    mockMvc.perform(get(path))
        .andExpect(status().isNotFound());
  }

  @Test
  void shutdownActuatorEndpointIsNotExposed() throws Exception {
    mockMvc.perform(post("/actuator/shutdown"))
        .andExpect(status().isNotFound());
  }
}
