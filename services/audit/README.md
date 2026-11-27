# Audit Service - JIT and Native Java Build & Deployment to Cloud Run

# Build

### Create a Spring Boot Application
```
# clone the repo
git clone https://github.com/GoogleCloudPlatform/serverless-production-readiness-java-gcp.git
cd services/audit
```

### Validate that you have Java 21 and Maven installed
```shell
java -version
```

### Validate that GraalVM for Java is installed if building native images
```shell
java -version

# should indicate this or later version
java version "21" 2023-09-19
Java(TM) SE Runtime Environment Oracle GraalVM 21+35.1 (build 21+35-jvmci-23.1-b15)
Java HotSpot(TM) 64-Bit Server VM Oracle GraalVM 21+35.1 (build 21+35-jvmci-23.1-b15, mixed mode, sharing)
```

### Validate that the starter app is good to go
```
./mvnw package spring-boot:run
```

From a terminal window, test the app
```
curl localhost:8084/start

# Output
Hello from your local environment!
```

### Start your app with AOT enabled
```shell
java -Dspring.aot.enabled=true -jar target/audit-1.0.0.jar
```

### Build a JIT and Native Java application image
```
./mvnw package -DskipTests 

./mvnw native:compile -Pnative -DskipTests
```

### Start your app with AOT enabled
```shell
java -Dspring.aot.enabled -jar target/audit-1.0.0.jar
```
### Build a JIT Docker image with Dockerfiles
```shell
# build an image with jlink
docker build . -f ./containerize/Dockerfile-jlink -t audit-jlink

# build an image with a fat JAR
docker build -f ./containerize/Dockerfile-fatjar -t audit-fatjar .

# build an image with custom layers
docker build -f ./containerize/Dockerfile-custom -t audit-custom .
```
### Build a JIT and Native Java Docker Image with Buildpacks
```
./mvnw spring-boot:build-image -Dspring-boot.build-image.imageName=audit

./mvnw spring-boot:build-image  -DskipTests -Pnative -Dspring-boot.build-image.imageName=audit-native
```

### Test the locally built images on the local machine
```shell
docker run --rm -p 8080:8084 audit

docker run --rm -p 8080:8084 audit-native
```

### Build, test with CloudBuild in Cloud Build
```shell
gcloud builds submit  --machine-type E2-HIGHCPU-32

gcloud builds submit  --machine-type E2-HIGHCPU-32 --config cloudbuild-native.yaml
```

#Deploy
### Tag and push images to a registry
If you have built the image locally, tag it first and push to a container registry
```shell
# tag the image
export PROJECT_ID=$(gcloud config list --format 'value(core.project)')
echo   $PROJECT_ID

# tag and push JIT image
docker tag audit gcr.io/${PROJECT_ID}/audit
docker push gcr.io/${PROJECT_ID}/audit

# tag and push Native image
docker tag audit-native gcr.io/${PROJECT_ID}/audit-native
docker push gcr.io/${PROJECT_ID}/audit-native
```

### Deploy Docker images to Cloud Run

Check existing deployed Cloud Run Services
```shell
export PROJECT_ID=$(gcloud config list --format 'value(core.project)')
echo   $PROJECT_ID

gcloud run services list
```

### Security & Authentication Configuration

The Audit service enforces **fail-closed Google OIDC Bearer token verification** on `POST /` in addition to Cloud Run IAM authentication (`--no-allow-unauthenticated`). Every event delivery must present a valid RS256 Google OIDC ID token whose `aud` matches `AUDIT_OIDC_AUDIENCE`, whose `email_verified` claim is `true`, and whose `email` matches `AUDIT_ALLOWED_SERVICE_ACCOUNTS`. If either setting is omitted or blank, `POST /` rejects all requests fail-closed with HTTP `503 Service Unavailable`.

Create (or choose) a dedicated service account for Eventarc / Pub/Sub push deliveries and grant it `roles/run.invoker` on the deployed Cloud Run service (never grant `allUsers`):

```shell
export PROJECT_ID=$(gcloud config list --format 'value(core.project)')
export REGION=us-central1
export AUDIT_PUSH_SA="audit-event-invoker@${PROJECT_ID}.iam.gserviceaccount.com"

gcloud iam service-accounts create audit-event-invoker \
     --display-name="Audit Eventarc/PubSub Push Invoker"
```

Deploy the Audit JIT image (with Cloud Run IAM authentication required):
```shell
# First deploy the service privately (--no-allow-unauthenticated)
gcloud run deploy audit \
     --image gcr.io/${PROJECT_ID}/audit \
     --region ${REGION} \
     --memory 2Gi \
     --no-allow-unauthenticated

# Capture the service URL and configure OIDC verification env vars
export AUDIT_URL=$(gcloud run services describe audit --region ${REGION} --format='value(status.url)')
gcloud run services update audit \
     --region ${REGION} \
     --set-env-vars "AUDIT_OIDC_AUDIENCE=${AUDIT_URL},AUDIT_ALLOWED_SERVICE_ACCOUNTS=${AUDIT_PUSH_SA}"

# Grant roles/run.invoker only to the Eventarc/PubSub push service account
gcloud run services add-iam-policy-binding audit \
     --region ${REGION} \
     --member="serviceAccount:${AUDIT_PUSH_SA}" \
     --role="roles/run.invoker"
```

Deploy the Audit Native Java image (with Cloud Run IAM authentication required):
```shell
gcloud run deploy audit-native \
     --image gcr.io/${PROJECT_ID}/audit-native \
     --region ${REGION} \
     --memory 2Gi \
     --no-allow-unauthenticated

export AUDIT_NATIVE_URL=$(gcloud run services describe audit-native --region ${REGION} --format='value(status.url)')
gcloud run services update audit-native \
     --region ${REGION} \
     --set-env-vars "AUDIT_OIDC_AUDIENCE=${AUDIT_NATIVE_URL},AUDIT_ALLOWED_SERVICE_ACCOUNTS=${AUDIT_PUSH_SA}"

gcloud run services add-iam-policy-binding audit-native \
     --region ${REGION} \
     --member="serviceAccount:${AUDIT_PUSH_SA}" \
     --role="roles/run.invoker"
```

Optional per-caller rate-limiting environment variables:
* `AUDIT_RATE_LIMIT_MAX_REQUESTS` (default: `60`) — maximum requests allowed per verified service account per window
* `AUDIT_RATE_LIMIT_WINDOW_SECONDS` (default: `60`) — rate-limit window duration in seconds

### Testing the Audit app

Start the containerized app locally (pass `AUDIT_OIDC_AUDIENCE` and `AUDIT_ALLOWED_SERVICE_ACCOUNTS` to enable authenticated `POST /` testing):
```shell
# validate that app has started
curl http://localhost:8080/start

# send an authenticated CloudEvent with a valid Google OIDC identity token
export AUDIT_AUDIENCE="http://localhost:8080"
export TOKEN=$(gcloud auth print-identity-token --audiences="${AUDIT_AUDIENCE}")

curl --location 'http://localhost:8080/' \
--header "Authorization: Bearer ${TOKEN}" \
--header 'ce-id: test-id' \
--header 'ce-source: test-source' \
--header 'ce-type: test-type' \
--header 'ce-specversion: 1.0' \
--header 'ce-subject: test-subject' \
--header 'Content-Type: application/json' \
--data '{
    "message": {
        "quoteId": "1fdcc71b-42d9-4a98-aa64-941aae4957f1",
        "quote": "test quote",
        "author": "anonymous",
        "book": "new book"
    }
}'
```

Test Audit application in Cloud Run using an OIDC identity token for an authorized invoker service account (or [HTTPie](https://httpie.io/)):
```shell
# find the Audit URL if you have not noted it
gcloud run services list | grep audit
export AUDIT_URL=$(gcloud run services describe audit --region ${REGION} --format='value(status.url)')

# Mint an OIDC identity token scoped to the Audit service audience
TOKEN=$(gcloud auth print-identity-token --audiences="${AUDIT_URL}")

# Validate that the app passes start-up check
curl -H "Authorization: Bearer ${TOKEN}" "${AUDIT_URL}/start"
# Or with HTTPie:
http -A bearer -a "${TOKEN}" "${AUDIT_URL}/start"

# Send an authenticated CloudEvent
curl -H "Authorization: Bearer ${TOKEN}" \
--header 'ce-id: test-id' \
--header 'ce-source: test-source' \
--header 'ce-type: test-type' \
--header 'ce-specversion: 1.0' \
--header 'ce-subject: test-subject' \
--header 'Content-Type: application/json' \
--data '{
    "message": {
        "quoteId": "1fdcc71b-42d9-4a98-aa64-941aae4957f1",
        "quote": "test quote",
        "author": "anonymous",
        "book": "new book"
    }
}' -X POST "${AUDIT_URL}/"
```
