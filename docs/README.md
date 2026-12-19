# Documentation map

Use the documentation site for user workflows, repository guides for engineering and operations, and source/tests for exact current behavior. Numbered design documents are not a chronological tutorial or a promise that every proposed feature is implemented.

## Users and authors

| Task | 中文 | English |
| --- | --- | --- |
| Install and use your first skill | [快速开始](dshhub/quickstart.md) | [Quick Start](dshhub/en/quickstart.md) |
| CLI authentication, install, upgrade and sync | [CLI](dshhub/guide/cli.md) | [CLI](dshhub/en/guide/cli.md) |
| Install and use a versioned collection | [技能套装](dshhub/guide/skill-suites.md) | [Skill Suites](dshhub/en/guide/skill-suites.md) |
| Upload a collection and member packages | [Bundle 导入](dshhub/guide/suite-bundle.md) | [Bundle import](dshhub/en/guide/suite-bundle.md) |
| Publish skills and track versions | [发布](dshhub/guide/skill-publish.md) | [Publishing](dshhub/en/guide/skill-publish.md) |
| Manage access and review | [命名空间](dshhub/guide/namespace.md) · [审核](dshhub/guide/review.md) | [Namespaces](dshhub/en/guide/namespace.md) · [Review](dshhub/en/guide/review.md) |
| Troubleshoot | [FAQ](dshhub/faq.md) | [FAQ](dshhub/en/faq.md) |

## Operators

- [Docker deployment and upgrades](dshhub/en/guide/deployment.md) / [中文](dshhub/guide/deployment.md)
- [Kubernetes](dshhub/en/guide/kubernetes.md) / [中文](dshhub/guide/kubernetes.md)
- [Optional frontend analytics](dshhub/en/guide/frontend-analytics.md) / [前端动作统计](dshhub/guide/frontend-analytics.md)
- [Deployment reference](09-deployment.md), [object storage](object-storage.md), [SMTP and password reset](19-smtp-password-reset-email-setup.md)
- [Security scanning](security-scanning.md), [observability](observability-developer-guide.md), [private SSO integration](12-private-sso-integration-playbook.md)

## Contributors and integrators

- [Contributing](../CONTRIBUTING.md), [development workflow](dev-workflow.md), [engineering specs](../.trellis/spec/index.md)
- [System architecture](01-system-architecture.md), [domain model](02-domain-model.md), [API design](06-api-design.md)
- [Skill package protocol](07-skill-protocol.md), [lifecycle contract](14-skill-lifecycle.md), [Suite semantics](25-skill-suites.md), [authoring drafts](27-authoring-drafts.md)
- [Plugin build gate and publish](28-plugin-build-and-publish.md) — 构建门禁（lockfile / 入口）/ 受理 / 扫描 / 代发的边界
- [Runtime integration](dshhub/en/guide/runtime-integration.md), [OpenClaw](openclaw-integration-en.md), [Hermes](hermes-integration-en.md), [DeepSeek Harness](dsh-integration-en.md)

## Plans and historical evidence

Roadmaps, files titled `plan`, dated design proposals, research under `research/`, and test reports record decisions or evidence at a point in time. Check their implementation status against current code before treating them as supported features. Examples include the [delivery roadmap](10-delivery-roadmap.md), [starter skills plan](21-official-starter-skills-plan.md), and [observability construction plan](2026-07-31-observability-construction-plan.md).

For documentation changes, update both language journeys and navigation, verify commands against the source, then run `npm ci` and `npm run build` from `docs/dshhub`. A documentation build checks rendering and links, not deployment or live registry behavior.
