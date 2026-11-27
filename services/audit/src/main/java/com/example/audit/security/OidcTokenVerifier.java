/*
 * Copyright 2023 Google LLC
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
package com.example.audit.security;

/**
 * Verifies inbound Google OIDC Bearer tokens from Pub/Sub push or Eventarc deliveries.
 */
public interface OidcTokenVerifier {

  /**
   * Verifies the Authorization header and returns the authenticated, authorized principal.
   *
   * @param authorizationHeader raw value of the HTTP Authorization header
   * @return the verified caller principal
   * @throws OidcAuthenticationException with HTTP 503 if server auth config is missing, HTTP 401
   *     if the token is missing/malformed/invalid/expired, or HTTP 403 if the principal is not
   *     verified or not authorized
   */
  VerifiedPrincipal verify(String authorizationHeader);
}
