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

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class ActuatorSecurityTest {

  @Autowired
  private MockMvc mockMvc;

  @Test
  void startupRedirectsToActuatorHealth() throws Exception {
    mockMvc.perform(get("/startup"))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("/actuator/health"));
  }

  @Test
  void healthEndpointIsAccessibleWithoutExposingDetails() throws Exception {
    mockMvc.perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(jsonPath("$.components").doesNotExist())
        .andExpect(content().string(not(containsString("Custom Health Check"))));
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
