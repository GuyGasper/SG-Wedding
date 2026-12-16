# Sarah & Guy — October 2, 2027

Wedding homepage for Sarah Eisenman and Guy Gasper, with a small Java verification API. React uses a sage/ivory invitation design inspired by the supplied Minted reference. Navigation includes Home and Wedding Party. The hero uses the supplied engagement photo; see `frontend/ASSETS.md`.

## Local development

Requires Java 21, Maven 3.9+, Node 24, and Docker. Java tests start disposable PostgreSQL 16 containers with Testcontainers; they need a working Docker daemon. Production credentials are never needed for tests.

```sh
mvn -f backend/pom.xml verify
docker compose up -d --wait database
# These credentials are for the disposable local database only.
export JDBC_URL='jdbc:postgresql://localhost:5433/sg_wedding'
export DB_USERNAME=sg_wedding
export DB_PASSWORD=local-wedding-only
java -jar backend/target/app.jar
# In another terminal:
cd frontend
npm ci
npm run dev -- --port 5174
```

Vite forwards relative `/api` requests to the API on port 8080. The verification endpoint is `/api/status`. Internal probes are `/health/live` and `/health/ready`; readiness requires both application availability and a working database connection. Liveness remains independent of PostgreSQL. The homepage does not display technical API status.

## Containers and checks

Install the Personal OS style pre-push check once per checkout (on Windows, use Ubuntu WSL with Docker Desktop integration):

```sh
bash scripts/install-git-hooks.sh
```

The hook verifies the exact commits being pushed, even with uncommitted edits.
It runs Java/PostgreSQL tests, release-tool tests, container builds (including the
React type check and build), container smoke checks, and desktop/mobile Playwright
tests. A failure blocks the push and retains a temporary directory with logs and
test reports. Each run uses its own Compose project, database, and dynamically
assigned ports, leaving your running local app and guest feature flags untouched.
Requires Bash, Git, Python 3, Docker with its local socket, and a current Docker
Compose release; Java, Maven, Node, and browser dependencies run in containers.
The first run may take longer while downloading images and dependencies.
Run the same checks against your current files with `bash scripts/verify-local.sh`.
Local checks build for the Docker server's native architecture; CI still verifies
ARM64 images before publishing. Reinstall the hook after cloning a new checkout.

```sh
# On x86-64 Windows/WSL, build native local images without ARM emulation.
export COMPOSE_FILE=compose.yaml:compose.ci.yaml:compose.local.yaml
docker compose build
bash scripts/test-containers.sh
cd frontend
npx playwright install --with-deps chromium
PLAYWRIGHT_BASE_URL=http://127.0.0.1:8088 npm run test:e2e
```

Compose starts a local PostgreSQL database with a named volume and loopback-only port 5433. Its checked-in passwords are local fixtures, unrelated to production. `docker compose down` keeps local data; add `--volumes` only to reset that disposable database. The image build packages the API; `mvn verify` separately runs the database integration tests before CI builds either image.

Production and CI images target Linux ARM64. The optional `compose.local.yaml` overlay builds native AMD64 images for x86-64 Windows/WSL; omit that overlay to verify ARM64 images. Java runs as 10001:10001 and Nginx as 101:101, with read-only filesystems and writable `/tmp`. Local frontend: http://localhost:8088. The API is internal except for a loopback-only port in `compose.ci.yaml`.

## Invitation groups and RSVPs

The `wedding` schema includes invitation groups, individual invitees, one RSVP
per group with shared dietary notes and song requests, and individual attendance
decisions. See [the schema and transaction examples](docs/invitations-and-rsvps.md).
Flyway installs the tables when an API image containing the migration is deployed.
Use `python3 scripts/load-invitees.py /path/to/guest-list.csv --dry-run` to validate
the guest spreadsheet; `--output-sql .local/guest-list-load.sql` prepares a
transactional import for Bastion. [CSV loading instructions](docs/invitations-and-rsvps.md#load-the-invitation-csv)
cover optional members 5/6 and safe repeat imports.

The RSVP API supports private invitation codes, separate attendance for the
welcome party and ceremony/reception, shared dietary notes, and Spotify song
search. The guest-facing tab is controlled by `RSVP_UI_ENABLED` and defaults off.
See [RSVP setup and launch instructions](docs/rsvp-operations.md) for invitation
codes, backend Spotify credentials, the local preview, and enabling the tab later.

The Registry page links to our hosted gift list on The Knot. Its separate
`REGISTRY_UI_ENABLED` flag defaults off, and `THE_KNOT_REGISTRY_URL` configures the
public guest link at runtime. See [registry setup and local preview](docs/registry.md).
Keep the live page hidden until the gift list is ready.

Before invitations launch, GitHub deployments explicitly set both
`RSVP_UI_ENABLED=false` and `REGISTRY_UI_ENABLED=false` on the API, overriding
any old Kubernetes values. HTTPS verification checks both flags on both domains.
Local Compose opt-ins are not published. Update this release policy deliberately
when launching the guest features; subsequent releases currently reset them off.

## GitHub CI/CD

The workflow verifies Java, builds React, runs restricted ARM64 containers, checks desktop/mobile layout and `/api` routing, and exports the tested images. Its separate `production` job publishes those same images without rebuilding, tagging with the full commit SHA and recording immutable OCIR digests in a release artifact. A following deployment job promotes those digests to the existing wedding workloads and verifies HTTPS.

Configure this repository's GitHub `production` environment:

| Setting | Type |
| --- | --- |
| `OCIR_REGISTRY` (`iad.ocir.io`) | Variable |
| `OCIR_NAMESPACE` (tenancy namespace) | Variable |
| `OCIR_USERNAME` (full registry username) | Secret |
| `OCIR_AUTH_TOKEN` | Secret |
| `OCI_REGION` (`us-ashburn-1`) | Variable |
| `OKE_CLUSTER_ID` (existing shared cluster) | Variable |
| `OKE_ENDPOINT_NSG_ID` (optional; existing shared API endpoint NSG) | Variable |
| `OCI_TENANCY_OCID` | Secret |
| `OCI_USER_OCID` | Secret |
| `OCI_FINGERPRINT` | Secret |
| `OCI_PRIVATE_KEY` (OCI API signing key) | Secret |

Destinations: `<registry>/<namespace>/sg-wedding/api` and `sg-wedding/frontend`. Main pushes build, verify, publish, and deploy automatically. To deploy manually, open **Actions → CI / CD → Run workflow**, select `main`, and enable both **Publish** and **Deploy**. Enable only **Publish** for a publishing check without deployment. With Publish disabled, the deployment job is skipped even if Deploy is selected. Pull requests verify without publishing or deploying.

The deploy job follows the Personal OS pattern: check that the release is still the current main commit; configure short-lived local credential files on the runner; discover the API endpoint NSG from the selected cluster (or validate `OKE_ENDPOINT_NSG_ID`); allow only that runner's public IPv4 `/32` on TCP 6443; connect with an explicit kubeconfig/context; validate the release artifact and both Kubernetes image patches before changing anything; roll out the API before the frontend; then verify both HTTPS hostnames, the photo/fonts/build assets, SPA routing, and `/api/status`. CI uses a short smoke load; the full 10/20-user performance check remains available through `scripts/smoke-test.sh`.

The deployment job reuses the existing load balancer, TLS secret, pull secret, resources, and namespace. It updates the named API/frontend container images and wires the API to the required `database-credentials` Secret and its read-only CA mount. The frontend never receives database credentials. Before any update it validates the database Secret, including `sslmode=verify-full`, then server-side dry-runs both patches. It saves the previous images and HTTPS report as an artifact and restores the previous images when a rollout or HTTPS check fails, without overwriting external changes. Rollback restores images while retaining the database Secret reference and CA mount. Schema migrations are not reversed by an image rollback, so future migrations must remain compatible with the previous API version. It always attempts removal of its own temporary API rule and local credential files. Any abandoned narrow rules belonging to this repository are pruned on the next deployment after their one-hour lease expires. A failed cleanup step needs attention; runner crashes cannot guarantee immediate cleanup.

The OCI identity needs cluster access, Kubernetes RBAC for the wedding deployments/service and read access to the wedding `database-credentials` Secret, and permissions to inspect/manage the selected API NSG's security rules. These are separate from OCIR publishing credentials. Deployment secrets are scoped to this repository's `production` environment. GitHub cannot copy another repository's encrypted secret values; configure the authorized identity from its original credential source.

Neither CI/CD nor publishing changes DNS or applies Terraform. The live apex and `www` records now point to `129.158.40.64`; the retained placeholder remains available for rollback.

Every release and image rollback explicitly sets `nodeSelector.workload=sg-wedding`
on both app deployments. Releases reconcile placement even when image digests are
unchanged and verify the selector after each rollout before reporting success.
Personal OS enforces `workload=personal-os` in its own release script. Keep these
values aligned with the infrastructure manifests and worker labels so one app
cannot consume the other's rollout capacity.

## PostgreSQL

The API uses the private shared PostgreSQL VM's `sg_wedding` database as the ordinary `sg_wedding` login. Install `database-credentials` in the `sg-wedding` namespace using `OCI-Infrastructure/scripts/install-postgres-secrets.py` before deploying this version. Production database passwords must stay out of GitHub variables and this repository.

| Secret key | Purpose |
| --- | --- |
| `JDBC_URL` | Private JDBC URL with `sslmode=verify-full&sslrootcert=/etc/database/root.crt` |
| `DB_USERNAME` | `sg_wedding` |
| `DB_PASSWORD` | Generated application-role password |
| `DB_SSL_ROOT_CERT` | Trusted PostgreSQL CA, mounted as `/etc/database/root.crt` |

At startup Flyway creates and migrates the application-owned `wedding` schema, then the API becomes ready. Missing credentials, failed TLS verification, or a failed migration prevent startup. Existing `public.infrastructure_restore_probe` is preserved; it belongs to infrastructure's backup checks. The first migration establishes the schema and migration history; guest/RSVP tables can be added with their corresponding features. Connections use `wedding` as their default schema and a pool capped at five connections per API replica.

Add future migrations under `backend/src/main/resources/db/migration` as `V2__description.sql`, `V3__description.sql`, and so on. Never edit an applied migration or enable Flyway clean/baseline against production. Migrations run automatically during the normal API rollout. Database outages remove the API from readiness while leaving liveness healthy; readiness recovers when PostgreSQL returns. Backups and restores stay managed by shared infrastructure.

## Kubernetes deployment

Infrastructure and base manifests remain in `../OCI-Infrastructure`; follow its `docs/sg-wedding.md`. Select the shared cluster kubeconfig and context explicitly. Supply `DOCKER_CONFIG_JSON`, `TLS_CERT_FILE`, `TLS_KEY_FILE`, and `.local/release.json` with `api_image` and `frontend_image` digest references. Optionally supply `TERRAFORM_OUTPUT_JSON` with verified wedding ingress subnet/NSG outputs.

```sh
export KUBECONFIG=/path/to/kubeconfig
export KUBE_CONTEXT="$(kubectl config current-context)"
export DOCKER_CONFIG_JSON=/secure/path/ocir-pull.json
export TLS_CERT_FILE=/secure/path/fullchain.pem
export TLS_KEY_FILE=/secure/path/private.key
bash scripts/deploy.sh
bash scripts/smoke-test.sh <wedding-load-balancer-ip>
```

The script validates the certificate for both hostnames and matches its private key, bootstraps namespace-local secrets, renders a local overlay, runs server-side dry-run, deploys the API before rolling the frontend, and waits for both rollouts. Nginx preserves `/api`, compresses text assets, and caches static assets.

The HTTPS verification script connects directly to the new IP using the real hostnames for SNI and certificate validation. It checks both domains, assets, SPA fallback, API success/404, and 30-second loads at 10 and 20 concurrent users. It saves `.local/https-verification.json` and fails on request errors or a full-page p95 above 10 seconds. It never disables TLS validation.

Do not change DNS until pre-cutover verification passes. Keep the existing placeholder and its infrastructure until the app works through normal DNS on both domains. Save previous DNS records for rollback. Cleanup is a separate change.

TLS certificates must be renewed before expiration; the currently available certificate expires February 15, 2027, before the wedding.
