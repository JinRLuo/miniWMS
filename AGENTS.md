# Public repository

This repository is public. Keep documentation focused on product behavior, local
development and reusable deployment instructions.

- Do not add production server IPs, SSH aliases, network inventories, credential
  locations, backup destinations, certificate records or deployment history to
  tracked documentation or infrastructure templates.
- Use placeholders or environment variables for environment-specific deployment
  settings. Keep rendered configurations and operational notes in private storage;
  `deploy/private/` is ignored by Git for local use.
- When changing proxy configuration, verify client IP trust boundaries and both
  proxied and direct access. Preserve a rollback path before updating live servers.
