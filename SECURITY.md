# Security policy

## Reporting a vulnerability

Please **do not open a public issue** for security problems. Use GitHub's private vulnerability reporting
("Security" tab -> "Report a vulnerability") of this repository. Include the affected version, a description and,
if possible, steps to reproduce. You can expect an acknowledgement within a few working days.

## Scope and hardening notes

* The tool needs access to the Docker API to start throwaway Postgres containers. Access to the Docker socket is
  equivalent to root on the host: run the tool only where that is acceptable (see the README).
* Backups may contain sensitive data. They are written to owner-only temporary files, bind-mounted read-only into a
  container with a random password, and deleted afterwards. Containers are never published beyond `127.0.0.1`.
* Tokens, passwords and signed URLs are never logged; webhook URLs are read from environment variables.
