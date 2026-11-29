# Galactico: Project Brief

## Overview

Galactico is a project management platform for software teams that connects task tracking with GitHub and Visual Studio Code. It updates task status from commit messages, reducing manual board maintenance.

## Problems Addressed

| Problem | How Galactico Helps |
|---------|---------------------|
| Switching between tools | A VS Code extension brings tasks and Git actions into the editor |
| Outdated task status | Commit messages sent through GitHub webhooks update tasks |
| Uneven task allocation | A scoring service recommends assignees (currently available through the API only) |
| Pipeline setup effort | A generator creates GitHub Actions workflow files |

## Features

| Area | Capabilities |
|------|--------------|
| Planning | Kanban board, sprints, product backlog, story points, activity timeline |
| Teams | GitHub sign-in, Team Lead and Member roles, invitations, team chat |
| Git integration | Commit tracking, commit review, webhook registration, contribution analytics |
| Notifications | In-app, email, and Slack |
| VS Code extension | Task dashboard, structured commits, one-step add, commit and push, pipeline setup |
| CI/CD generator | Workflows for several stacks, including Java, Node.js, Python, Go, and Docker |

## Commit-Based Task Updates

Commit messages follow this format:

```
FeatureCode : description -> GitHubUsername -> status
```

Example:

```
Feature01 : implement login page -> johndoe -> in-progress
```

Accepted statuses are `todo`, `in-progress`, and `done`.

## AI-Assisted Task Assignment

The service ranks team members for a task and records each decision with scores and reasoning. It uses a Qwen model, with a local rule-based scorer as a fallback.

| Factor | Design Weight |
|--------|---------------|
| Performance and velocity | 40% |
| Availability and capacity | 30% |
| Expertise match | 20% |
| Deadline history | 10% |

The web interface and VS Code extension do not yet use this service.

## Architecture

```
Web Browser / VS Code Extension
              │
              ▼
     Spring Boot Application  ◄──►  GitHub (sign-in, webhooks)
              │
              ▼
          PostgreSQL
```

## Technology Stack

| Layer | Technology |
|-------|------------|
| Backend | Java 17, Spring Boot 3.1.5, Spring Security |
| Database | PostgreSQL 16; H2 for tests |
| Web interface | Thymeleaf, JavaScript, CSS |
| Editor extension | TypeScript, VS Code Extension API |
| Authentication | GitHub OAuth2; access tokens for the extension |
| Delivery | Docker Compose, GitHub Actions, Azure App Service |
| Quality | SonarCloud, OWASP Dependency Check |

## Development Status

| Item | Status |
|------|--------|
| Web application and VS Code extension | Implemented |
| Contribution analytics | Implemented |
| AI task assignment | Backend and API implemented; interface integration pending |
| Release | Two commits on `Preview` await merging into `main` |
| Tests | Last available report (2 July 2026): 41 passing; predates the latest commit |

## Next Steps

1. Run the tests on the latest code and merge `Preview` into `main`.
2. Add AI task assignment to the web interface and extension.

## Future Enhancements

- Live board updates through WebSockets
- Sprint completion forecasting
- Task tracking across multiple repositories