# CompileFlow website

The project website, documentation and standalone Workbench are built from one repository revision. The Pages repository selects the revision; it does not duplicate source code.

## Build

Install the pinned Node.js and pnpm versions, then install both lockfiles in compileflow-workbench and website. From website run:

    pnpm exec playwright install chromium
    pnpm check
    pnpm build:all
    pnpm verify
    pnpm test:e2e

The complete static output is website/dist. Preview it with pnpm preview. The standalone Workbench has no Server or database; the connected distribution remains unchanged.

The existing docs/en and docs/zh trees are authoritative. The build maps document links and renders Mermaid diagrams. Do not edit generated content.

SITE_CHANNEL defaults to preview. Stable requires a clean non-SNAPSHOT source revision and verified release identity. SOURCE_COMMIT, when supplied, must match the selected checkout. Browser workspace data stays local; export a backup before changing domains or clearing storage.

## Release boundary

The website CI verifies the complete static output but never publishes it. The
independent Pages repository owns the deployment, selecting a reviewed source
commit through its source lock. A SNAPSHOT is explicitly a preview; changing a
version label alone is not sufficient to publish a stable release. No deployment
credential belongs in this repository.

To run the production Workbench smoke test after building the site:

    cd ../compileflow-workbench/web
    pnpm exec playwright test --config playwright.standalone.config.ts

The standalone mode intentionally excludes all server-backed Operate routes.
Connected mode continues to use the existing Workbench Server and APIs.
