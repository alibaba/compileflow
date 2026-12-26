# CompileFlow website

The project website, documentation and standalone Workbench are built from one repository revision. The Pages repository selects the revision; it does not duplicate source code.

## Build

Use the pinned Node.js and pnpm versions. From the repository root run:

    pnpm --dir compileflow-workbench install --frozen-lockfile
    pnpm --dir website install --frozen-lockfile
    pnpm --dir website exec playwright install chromium
    pnpm --dir compileflow-workbench/web exec playwright install chromium
    pnpm --dir website build:verified
    pnpm --dir website test:e2e

The verified build prepares the documentation once for both the build and Astro checks.
Use `pnpm --dir website check` for a standalone check or `pnpm --dir website build:all` for a full build.

The complete static output is website/dist. Preview it with `pnpm --dir website preview`. The standalone Workbench has no Server or database; the connected distribution remains unchanged.

The existing docs/en and docs/zh trees are authoritative. The build maps document links and renders Mermaid diagrams. Do not edit generated content.

SITE_CHANNEL defaults to preview. Stable requires a clean non-SNAPSHOT source revision and verified release identity. SOURCE_COMMIT, when supplied, must match a clean selected checkout. Browser workspace data stays local; export a backup before changing domains or clearing storage.

## Release boundary

The website CI verifies the complete static output but never publishes it. The
independent Pages repository owns the deployment, selecting a reviewed source
commit through its source lock. A SNAPSHOT is explicitly a preview; changing a
version label alone is not sufficient to publish a stable release. No deployment
credential belongs in this repository.

The standalone smoke tests serve the original Workbench build from `compileflow-workbench/web/dist`.
The website tests above serve the assembled copy in `website/dist`, where Workbench opens directly in the workspace.

    pnpm --dir compileflow-workbench/web exec playwright test --config playwright.standalone.config.ts

The same operations scenarios can run against the published site by setting the site origin.

    COMPILEFLOW_E2E_STATIC_URL=https://compileflow.github.io pnpm --dir compileflow-workbench/web exec playwright test --config playwright.standalone.config.ts standalone.operations.spec.ts

Open `/workbench/#/operate` for the operations sandbox. It simulates releases, execution, recovery, monitoring and logs in page memory. A reload restores the samples without clearing saved workspace drafts. No Workbench Server requests are made.
Connected mode continues to use the existing Workbench Server and APIs.
