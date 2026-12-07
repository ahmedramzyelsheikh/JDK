# 28 · CI/CD and cloud deployment

> Getting code from a pull request to production safely, many times a day. Continuous integration,
> delivery and deployment; **GitHub Actions** (workflows, jobs, caching, secrets, environments,
> permissions); build once and promote; versioning; **supply-chain security**; cloud deployment
> models (VMs, PaaS, containers, **Kubernetes**, serverless) and the **twelve-factor app**; Kubernetes
> essentials for a Spring developer (probes, resources, graceful shutdown); **deployment strategies**
> (rolling, blue-green, canary, feature flags) and zero-downtime database changes; infrastructure as
> code and GitOps; DORA metrics. Practical: a deployable service plus Kubernetes manifests and
> workflows that are **tested against the application**.

---

## 1. CI, continuous delivery, continuous deployment

```mermaid
flowchart LR
    PR[Pull request] --> B[Build + unit tests]
    B --> IT[Integration tests<br/>Testcontainers]
    IT --> Q[Static analysis<br/>dependency + image scan]
    Q --> IMG[Build image once<br/>tag = version / commit]
    IMG --> STG[Deploy to staging<br/>smoke tests]
    STG -->|continuous delivery:<br/>a human approves| PROD[Deploy to production]
    STG -.continuous deployment:<br/>automatic.-> PROD
    PROD --> MON[Monitor + roll back<br/>topic 27]
```

| Practice | Means | Requires |
|----------|-------|----------|
| **Continuous integration** | everyone merges small changes to the main branch at least daily; every change is built and tested automatically | fast, reliable tests (topics 13, 23), trunk-based development (topic 11) |
| **Continuous delivery** | every green build *can* go to production with one click | automated deployment, environments, versioned artifacts |
| **Continuous deployment** | every green build *does* go to production, no human step | very good tests, monitoring, fast rollback, feature flags |

The goal is not tools but **small, frequent, low-risk releases**: a 20-line change is easy to review, test, deploy and
undo; a 3-month release is none of these.

## 2. GitHub Actions

```mermaid
flowchart TB
    E[Event: push, pull_request, tag,<br/>schedule, workflow_dispatch] --> W[Workflow<br/>.github/workflows/ci.yml]
    W --> J1[Job: test<br/>runs-on: ubuntu-latest]
    W --> J2[Job: image<br/>needs: test]
    J1 --> S1[step: uses actions/checkout]
    J1 --> S2[step: uses actions/setup-java]
    J1 --> S3[step: run ./mvnw verify]
    J2 --> S4[step: docker/build-push-action]
```

| Concept | Meaning |
|---------|---------|
| Workflow | a YAML file in `.github/workflows/`, triggered by **events** (`on:`) |
| Job | runs on a fresh **runner** VM; jobs run in parallel unless `needs:` orders them |
| Step | a shell command (`run:`) or a reusable **action** (`uses: owner/repo@version`) |
| Matrix | the same job for several values (`java: [21, 25]`, `os: [ubuntu, windows]`) |
| Cache | `actions/setup-java` with `cache: maven` keeps `~/.m2` between runs |
| Artifacts | files kept after a run (test reports, jars): `actions/upload-artifact` |
| Secrets / variables | encrypted per repository, organisation or **environment**; masked in logs |
| Environments | `staging`, `production` with their own secrets, **required reviewers** and wait timers |
| `permissions` | what the automatic `GITHUB_TOKEN` may do; set `contents: read` and widen per job |
| `concurrency` | cancel outdated builds of a branch; serialise deployments |
| Reusable workflows / composite actions | share pipeline logic between repositories |

This repository's own pipeline is [`.github/workflows/build.yml`](../../.github/workflows/build.yml): it builds the
starter project and every practical on each push and pull request. The practical adds a full delivery pipeline.

| Tool | Notes |
|------|-------|
| **GitHub Actions** | built into GitHub, huge marketplace of actions |
| GitLab CI | `.gitlab-ci.yml`, built into GitLab, strong self-hosted story |
| Jenkins | self-hosted, plugins, `Jenkinsfile` pipelines; common in older enterprises |
| Azure DevOps Pipelines, CircleCI, Bitbucket Pipelines, TeamCity | similar concepts |

## 3. Build once, promote everywhere

* Build the artifact (jar → container image) **once**, in CI, and deploy *the same image* to staging and production.
  Rebuilding per environment means production runs something that was never tested.
* Only **configuration** differs between environments, never the artifact (twelve-factor, section 6).
* Tag images immutably: `1.4.2` (release), `sha-3f9c2e1` (commit). Never deploy `:latest`: you can't tell what runs or
  roll back to it.
* The running service should report what it is: build version and commit in `/actuator/info` (practical:
  `/api/release`, from the `build-info` goal and `git-commit-id-maven-plugin`).

**Versioning**: semantic versioning `MAJOR.MINOR.PATCH` for libraries and public APIs; for services a build number or
commit is often enough. Release by pushing a Git tag `v1.4.2` (topic 11); the pipeline builds `:1.4.2`. Maven's
CI-friendly `${revision}` property avoids editing `pom.xml` for each release.

## 4. Supply-chain security

Your build pulls code from thousands of people. Attacks target that path: compromised dependencies, compromised
actions, leaked tokens.

| Risk | Defence |
|------|---------|
| Outdated dependencies with known CVEs | **Dependabot** / Renovate PRs, OWASP Dependency-Check, `mvn versions:display-dependency-updates` |
| Vulnerable base image | small images (JRE, distroless), rebuild often, scan with **Trivy** / Grype / Docker Scout |
| A third-party action changes under you | pin actions to a **full commit SHA** (at least a version tag), never `@main` |
| Over-powerful `GITHUB_TOKEN` | top-level `permissions: contents: read`, widen per job |
| **Script injection** | never write `${{ github.event.* }}`, `${{ inputs.* }}` or secrets inside `run:`; pass them as `env:` |
| Secrets in the repository | secret scanning + push protection, `.gitignore`, external secret managers |
| Unknown image contents / origin | **SBOM** (software bill of materials), signed provenance (SLSA), image signing with cosign |
| Pull requests from forks | `pull_request` runs without secrets; be careful with `pull_request_target` |

## 5. Where to run it: cloud deployment models

```mermaid
flowchart LR
    A[More control<br/>more work] --- VM[VMs<br/>EC2 · Azure VM · Compute Engine]
    VM --- K8S[Kubernetes<br/>EKS · AKS · GKE]
    K8S --- CAAS[Container platforms<br/>Cloud Run · ECS Fargate ·<br/>Azure Container Apps]
    CAAS --- PAAS[PaaS<br/>Elastic Beanstalk · App Service ·<br/>Heroku · Render · Fly.io]
    PAAS --- FN[Functions<br/>Lambda · Azure Functions ·<br/>Cloud Functions]
    FN --- B[Less control<br/>less work]
```

| Model | You manage | Good for | Java notes |
|-------|-----------|----------|------------|
| VMs (IaaS) | OS, patches, JVM, scaling | legacy, special needs | systemd service running the jar |
| **Kubernetes** | manifests, cluster add-ons (managed control plane) | many services, one platform team | the most common target for Spring Boot services |
| Container platforms | an image + a few settings | most services without a platform team | scale to zero; mind JVM start time |
| PaaS | the app | small teams, simple apps | push a jar or image |
| Functions (serverless) | a function | event handlers, spiky low traffic | cold starts: use GraalVM native image, CRaC or SnapStart; Spring Cloud Function |

Every cloud also offers **managed services**: use the managed PostgreSQL (RDS, Cloud SQL, Azure Database), Redis,
Kafka and object storage (S3) instead of running them yourself. Under the **shared responsibility model** the provider
secures the infrastructure; you still secure your code, configuration, identities and data.

## 6. The twelve-factor app

| Factor | Rule | In Spring Boot |
|--------|------|----------------|
| Codebase | one repo per app, many deploys | one artifact, many environments |
| Dependencies | declared and isolated | `pom.xml`, the fat jar / image |
| **Config** | in the environment, not the code | env vars bind to properties: `APP_REGION` → `app.region`; `@ConfigurationProperties` + `@Validated` |
| Backing services | attached resources, swapped by config | `SPRING_DATASOURCE_URL` |
| Build, release, run | strictly separate stages | CI builds the image; deployment adds config |
| **Processes** | stateless, share-nothing | sessions in Redis or JWTs, no local files |
| Port binding | the app is self-contained and exports a port | embedded Tomcat on 8080 |
| Concurrency | scale out by processes | more replicas, HPA |
| **Disposability** | fast start, graceful shutdown | `server.shutdown=graceful`, probes, small images |
| Dev/prod parity | keep environments similar | Testcontainers, Docker Compose (topics 23, 24) |
| **Logs** | event streams to stdout | structured JSON logs (topic 27) |
| Admin processes | one-off tasks as separate processes | Flyway migrations, Kubernetes Jobs |

## 7. Kubernetes essentials for a Spring developer

```mermaid
flowchart LR
    U[Users] --> ING[Ingress / Gateway API<br/>TLS, host and path routing]
    ING --> SVC[Service release-demo<br/>stable DNS, load balancing]
    SVC --> P1[Pod]
    SVC --> P2[Pod]
    SVC --> P3[Pod]
    D[Deployment<br/>replicas: 3, rolling update] --> RS[ReplicaSet] --> P1 & P2 & P3
    CM[ConfigMap / Secret] -.env vars.-> P1
    HPA[HorizontalPodAutoscaler] -.scales.-> D
    PDB[PodDisruptionBudget] -.limits evictions.-> P1
```

| Object | Purpose |
|--------|---------|
| Pod | one or more containers scheduled together; disposable |
| **Deployment** | desired state (image, replicas) + rolling updates and `rollout undo` |
| **Service** | stable name and virtual IP over the **ready** pods |
| Ingress / Gateway API | HTTP(S) entry from outside the cluster |
| ConfigMap / **Secret** | configuration as env vars or files (Secrets are only base64: encrypt at rest, restrict access, or sync from Vault / a cloud secret manager) |
| HPA | adds or removes pods based on CPU, memory or custom metrics |
| PodDisruptionBudget | how many pods may be down during node drains and upgrades |
| Namespace | separates teams and environments |
| Job / CronJob | run-to-completion tasks |

**Probes** (topic 27): `startupProbe` gives the JVM time to start; `livenessProbe` failing restarts the container;
`readinessProbe` failing removes the pod from the Service. Spring Boot exposes `/actuator/health/liveness` and
`/readiness`. They switch on automatically **only when Boot detects Kubernetes**; set
`management.endpoint.health.probes.enabled=true` so they exist everywhere (the practical's test would catch it).

**Resources**: set CPU and memory **requests** (scheduling) and a memory **limit** (equal to the request). The JVM
sizes its heap from the limit (`-XX:MaxRAMPercentage=75`, topic 24). CPU limits cause throttling; many teams set only a
CPU request.

### Graceful shutdown timeline

```mermaid
sequenceDiagram
    participant K as Kubernetes
    participant P as Pod (Spring Boot)
    participant LB as Service / load balancer
    K->>P: pod marked Terminating
    K->>LB: remove pod from endpoints (takes a moment to spread)
    K->>P: run preStop hook (sleep 5 s)
    K->>P: SIGTERM
    P->>P: stop accepting requests, finish in-flight ones<br/>(server.shutdown=graceful, up to 20 s)
    P-->>K: process exits
    Note over K,P: terminationGracePeriodSeconds (40 s) → SIGKILL if still running
```

## 8. Deployment strategies

| Strategy | How | Rollback | Cost / risk |
|----------|-----|----------|-------------|
| Recreate | stop all old, start new | redeploy old | downtime |
| **Rolling** (Kubernetes default) | replace pods a few at a time | `kubectl rollout undo` | old and new run side by side for a while |
| **Blue-green** | start the full new version beside the old, switch traffic at once | switch back | double capacity during the switch |
| **Canary** | send 1% → 10% → 50% → 100% of traffic to the new version while watching metrics | route back to stable | needs traffic splitting (service mesh, Argo Rollouts, Flagger, gateway) |
| **Feature flags** | deploy code switched off, turn it on per user/percentage by config | flip the flag | flag debt: remove flags after rollout |
| Dark launch / shadowing | new code receives a copy of traffic, results discarded | – | double load |

**Deploy ≠ release**: deploying puts code on servers; releasing exposes it to users. Feature flags separate the two
(practical: `FeatureFlags`, a stable percentage rollout). Tools: Unleash, Flagsmith, LaunchDarkly, OpenFeature (the
vendor-neutral API).

### Zero-downtime database changes

During a rolling deployment, old and new code run **at the same time against the same database**. Every schema
change must work with both: the **expand / contract** pattern (topic 18).

1. **Expand**: add the new column/table (nullable or with a default); deploy code that writes both old and new.
2. **Migrate**: backfill existing rows in batches.
3. Switch reads to the new structure.
4. **Contract**: in a *later* release, stop writing the old column and drop it.

Never rename or drop a column in the same release as the code that stops using it.

## 9. Infrastructure as code and GitOps

* **Infrastructure as code**: clusters, databases, networks and permissions described in versioned files, reviewed in
  pull requests, applied by a pipeline. Terraform / OpenTofu (multi-cloud), Pulumi (in Java and others),
  CloudFormation / CDK (AWS), Bicep (Azure).
* **Packaging Kubernetes manifests**: Helm charts (templates + values per environment) or Kustomize (base + overlays).
* **GitOps**: the desired state of each environment lives in Git; an agent in the cluster (**Argo CD**, Flux)
  continuously applies it. Deploying = merging a PR that changes the image tag; rollback = reverting it; drift is
  corrected automatically. CI pushes images; it doesn't need cluster credentials.

## 10. Measuring delivery: DORA metrics

| Metric | Elite teams |
|--------|-------------|
| Deployment frequency | on demand, many per day |
| Lead time for changes (commit → production) | less than a day |
| Change failure rate | low (a small share of deployments need a fix) |
| Time to restore service | less than an hour |

Speed and stability go **together**: small, frequent changes are both faster and safer.

---

## 11. Corner cases and pitfalls

* Tests that pass locally and fail in CI: time zones, locale, file path separators, test order, ports, Docker
  availability. Make tests hermetic (topic 13) and use Testcontainers (topic 23).
* Flaky tests destroy trust in CI: quarantine and fix them, don't just re-run.
* `runAsNonRoot: true` with an image whose `USER` is a *name* fails to start ("cannot verify user is non-root"): set a
  numeric `runAsUser` or a numeric `USER` in the Dockerfile.
* `readOnlyRootFilesystem: true` breaks Tomcat unless `/tmp` is a writable volume.
* Environment variables can't express every property name: dashes and map keys get lost (`APP_ROLLOUT_BETACHECKOUT`
  binds the key `betacheckout`). Use simple keys, `SPRING_APPLICATION_JSON` or a mounted config file.
* `terminationGracePeriodSeconds` shorter than preStop + Spring's shutdown phase → in-flight requests are cut off.
* Liveness probes that check the database → restart storms when the database is slow (topic 27).
* A rollback of the code does **not** roll back a database migration: migrations must be backward compatible.
* YAML: `on:` parses as the boolean `true` in YAML 1.1 parsers; `no`, `yes`, `off` and version numbers like `3.10`
  are not strings unless quoted.
* Secrets in workflow logs: anything derived from a secret (e.g. base64 of it) is not masked automatically.

## 12. Packages / tools and why

| Tool | Why |
|------|-----|
| `spring-boot-maven-plugin` `build-info` goal | version, artifact and build time in `/actuator/info` and a `BuildProperties` bean |
| `io.github.git-commit-id:git-commit-id-maven-plugin` | `git.properties` → which commit is running (`GitProperties`) |
| `spring-boot-starter-validation` | `@Validated` configuration properties: fail fast on bad config |
| GitHub Actions: `actions/checkout`, `actions/setup-java`, `docker/build-push-action`, `docker/metadata-action` | build, test, image tags, push |
| Dependabot / Renovate | automatic dependency update PRs |
| Trivy, Grype, OWASP Dependency-Check | vulnerability scanning of images and dependencies |
| `kubectl`, Helm, Kustomize | apply and package Kubernetes manifests |
| kind, minikube, k3d | a local Kubernetes cluster for practice |
| kubeconform, kube-linter, Checkov | validate and lint manifests in CI |
| Argo CD, Flux | GitOps continuous deployment |
| Terraform / OpenTofu | infrastructure as code |
| Jib, Cloud Native Buildpacks (`spring-boot:build-image`) | images without a Dockerfile (topic 24) |

---

## 13. Practical

```
practical/
  release-demo/            Spring Boot service (Maven module)
  k8s/                     deployment, service, configmap, hpa, pdb
  github/workflows/        ci.yml (test → image to GHCR), deploy.yml (staging → approval → production)
  github/dependabot.yml    weekly dependency, action and base-image updates
```

The workflows live under `practical/github/` so they don't run in this repository; copy them to `.github/` to use
them.

| Test | Shows |
|------|-------|
| `FeatureFlagsTest` | 0% = nobody, 100% = everybody; 10% ≈ 1 000 of 10 000 users; every replica gives a user the same answer; raising the percentage only **adds** users; features pick independent users |
| `ConfigurationTest` | relaxed binding (`prod` → `PROD`); missing value, unknown environment and rollout > 100 **stop startup** |
| `ReleaseEndpointTest` | `/api/release` reports version, commit, environment, region; `/actuator/info` has build details; the flag picks the checkout variant per user |
| `KubernetesManifestTest` | every probe path returns 200 from the real app; named port used by probes and Service; ConfigMap variables bind to the app's properties; preStop + Spring shutdown fit in the grace period; rolling update, PDB and HPA keep capacity; non-root numeric user, read-only root with `/tmp`, memory request = limit, no `:latest` |
| `WorkflowPolicyTest` | read-only token by default; every action pinned; no untrusted `${{ }}` in scripts; every job has a timeout; image only after tests; production only after staging, behind an environment, never cancelled |

```bash
./mvnw -f topics/pom.xml -pl 28-cicd-cloud/practical/release-demo verify     # no Docker or cluster needed

# optional: run it on a local cluster (kind + Docker)
docker build -f topics/24-docker/practical/Dockerfile --build-arg MODULE=28-cicd-cloud/practical/release-demo \
  -t ghcr.io/your-org/release-demo:1.0.0 .
kind create cluster && kind load docker-image ghcr.io/your-org/release-demo:1.0.0
kubectl apply -f topics/28-cicd-cloud/practical/k8s/
kubectl rollout status deployment/release-demo
kubectl port-forward service/release-demo 8080:80 &
curl localhost:8080/api/release
```

## 14. Interview questions

1. Continuous integration vs continuous delivery vs continuous deployment?
2. Walk through the pipeline you would build for a Spring Boot service.
3. Why build the artifact once? Why not deploy `:latest`?
4. How do you keep secrets safe in a pipeline? What is script injection in GitHub Actions?
5. What are the twelve factors that matter most for a containerised Spring Boot app?
6. Liveness vs readiness vs startup probe? What happens to in-flight requests during a rolling update?
7. Rolling vs blue-green vs canary? Where do feature flags fit?
8. How do you change a database column without downtime?
9. What is GitOps? How is it different from `kubectl apply` in a pipeline?
10. What are the DORA metrics?

## Exercises

- [ ] Copy `ci.yml` into a test repository, push, and pull the image from GHCR.
- [ ] Pin every action in `ci.yml` to a full commit SHA and let Dependabot keep them updated.
- [ ] Add a Trivy scan step that fails the build on CRITICAL vulnerabilities.
- [ ] Add a matrix to this repository's `build.yml` that also tests on Java 25.
- [ ] Turn `k8s/` into a Kustomize base with `staging` and `production` overlays (replicas, `APP_ENVIRONMENT`).
- [ ] Deploy to kind, then roll out a new image and watch `kubectl get pods -w`; break the readiness probe and
      watch the rollout stop.
- [ ] Rename a column of the topic 23 inventory service with expand/contract Flyway migrations over two releases.
