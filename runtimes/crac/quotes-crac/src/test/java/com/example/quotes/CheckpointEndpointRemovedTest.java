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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Controller;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class CheckpointEndpointRemovedTest {

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private ApplicationContext applicationContext;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping handlerMapping;

  @Test
  void postCheckpointEndpointIsNotExposed() throws Exception {
    mockMvc.perform(post("/checkpoint"))
        .andExpect(status().isNotFound());
  }

  @Test
  void getCheckpointEndpointIsNotExposed() throws Exception {
    mockMvc.perform(get("/checkpoint"))
        .andExpect(status().isNotFound());
  }

  @Test
  void noCheckpointHandlerMappingOrControllerBeanExists() {
    Set<String> mappedPatterns = handlerMapping.getHandlerMethods().keySet().stream()
        .flatMap(info -> info.getPatternValues().stream())
        .map(pattern -> pattern.toLowerCase(Locale.ROOT))
        .collect(Collectors.toSet());
    assertThat(mappedPatterns).noneMatch(pattern -> pattern.contains("checkpoint"));

    boolean hasCheckpointControllerBean = applicationContext
        .getBeansWithAnnotation(Controller.class)
        .entrySet()
        .stream()
        .anyMatch(entry ->
            entry.getKey().toLowerCase(Locale.ROOT).contains("checkpoint")
                || entry.getValue().getClass().getName().toLowerCase(Locale.ROOT).contains("checkpoint"));
    assertThat(hasCheckpointControllerBean).isFalse();

    assertThatThrownBy(() -> Class.forName("com.example.quotes.web.CheckpointController"))
        .isInstanceOf(ClassNotFoundException.class);
  }

  @Test
  void cracApiRemainsAvailableForBuildTimeCheckpointing() throws Exception {
    assertThat(Class.forName("org.crac.Core")).isNotNull();
  }

  @Test
  void applicationAndHealthEndpointsRemainAccessible() throws Exception {
    mockMvc.perform(get("/start"))
        .andExpect(status().isOk());

    mockMvc.perform(get("/hello"))
        .andExpect(status().isOk());

    mockMvc.perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));
  }
}
