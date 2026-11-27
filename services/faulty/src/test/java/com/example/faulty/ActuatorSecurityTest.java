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
package com.example.faulty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class ActuatorSecurityTest {

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private Environment environment;

  @Test
  void managementConfigurationRestrictsActuatorExposure() {
    assertThat(environment.getProperty("management.endpoints.enabled-by-default")).isEqualTo("false");
    assertThat(environment.getProperty("management.endpoints.web.exposure.include")).isEqualTo("health,info");
    assertThat(environment.getProperty("management.endpoint.health.enabled")).isEqualTo("true");
    assertThat(environment.getProperty("management.endpoint.health.show-details")).isEqualTo("never");
    assertThat(environment.getProperty("management.endpoint.health.probes.enabled")).isEqualTo("true");
    assertThat(environment.getProperty("management.endpoint.info.enabled")).isEqualTo("true");
    assertThat(environment.getProperty("management.endpoint.heapdump.enabled")).isEqualTo("false");
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "/actuator/heapdump",
      "/actuator/env",
      "/actuator/configprops",
      "/actuator/threaddump",
      "/actuator/mappings",
      "/actuator/beans",
      "/actuator/conditions"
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
